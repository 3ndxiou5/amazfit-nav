package com.fathahnoor.amazfitnav;

import android.app.Notification;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.os.Bundle;
import android.service.notification.StatusBarNotification;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Understands Google Maps' turn-by-turn notification across Android 10-16.
 *
 * - Android 16 (Live Updates): shortCriticalText / progressSegments carries distance,
 *                              title=instruction, text=empty, subText=ETA.
 * - Android 10-15 (Classic):   title=distance ("200 m"), text=road/maneuver,
 *                              subText="13 min · 4.6 km · 11:55 ETA".
 * - Icon-only fallback:        renders largeIcon to a 32x32 1-bit grid (majority vote from
 *                              96x96) and classifies enclosed holes, open-arch U-turns,
 *                              merges, and body/top centroid shifts, with iconKey caching.
 */
public final class MapsParser {

    public static final String MAPS_PKG = "com.google.android.apps.maps";
    public static final String NAV_CHANNEL = "1_foreground_1";

    private static final Pattern INLINE_DISTANCE = Pattern.compile(
            "^([0-9][0-9.,]*\\s*(?:km|m|mi|ft|yd))\\s*(?:\u00b7|\u2022|\\||-|–|—)?\\s*(.*)$",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern DISTANCE_TOKEN = Pattern.compile(
            "([0-9]+(?:[.,][0-9]+)?)\\s*(km|m|mi|ft|yd)\\b",
            Pattern.CASE_INSENSITIVE
    );

    private static final String EXTRA_PROGRESS_SEGMENTS = "android.progressSegments";
    private static final String EXTRA_SEGMENT_NAME = "android.progressSegment.name";
    private static final String EXTRA_SHORT_CRITICAL_TEXT = "android.shortCriticalText";

    private static final int ICON_PX = 96;
    private static final int GRID_SIZE = 32;
    private static final int MIN_PIXELS = 16;
    private static final int MIN_HOLE_PIXELS = 12;
    private static final double BODY_SHIFT_THRESHOLD = 1.8;
    private static final double BODY_SHIFT_SOFT = 1.2;
    private static final double TOP_SHIFT_THRESHOLD = 2.2;

    // Single-entry cache so identical 1 s Google Maps ticks skip BFS/topology work
    private static final Object ICON_CACHE_LOCK = new Object();
    private static String cachedIconKey = "";
    private static Maneuver.Kind cachedIconKind = null;
    private static String cachedIconDebug = "";
    private static String cachedIconArt = "";

    public static final class NavInfo {
        public String instruction = "";
        public String distance = "";
        public String eta = "";
        public String dump = "";
        public int distanceToTurnMeters = -1;
        public int totalRemainingMeters = -1;

        public Maneuver.Kind textKind = null;
        public Maneuver.Kind iconKind = null;
        public String kindSource = "fallback";
        public String iconKey = "";
        public String iconDebug = "";
        public String iconArt = "";

        public Maneuver.Kind resolvedKind() {
            if (textKind == Maneuver.Kind.ARRIVE) {
                return textKind;
            }
            if (textKind != null && textKind != Maneuver.Kind.STRAIGHT) {
                return textKind;
            }
            if (iconKind != null) {
                return iconKind;
            }
            if (textKind != null) {
                return textKind;
            }
            Maneuver.Kind fallback = Maneuver.ofOrNull(instruction);
            return fallback != null ? fallback : Maneuver.Kind.STRAIGHT;
        }

        public String watchBody() {
            String d = distance.isEmpty() && distanceToTurnMeters >= 0
                    ? prettyDistance(distanceToTurnMeters) : distance;
            if (!d.isEmpty() && !eta.isEmpty()) return d + "  \u00b7  " + eta;
            if (!d.isEmpty()) return d;
            return eta;
        }

        public String oneLine() {
            if (instruction.isEmpty()) return "";
            String b = watchBody();
            return b.isEmpty() ? instruction : b + " \u00b7 " + instruction;
        }
    }

    private MapsParser() {}

    public static boolean isMapsNavigation(StatusBarNotification sbn) {
        if (sbn == null || !MAPS_PKG.equals(sbn.getPackageName())) return false;
        Notification n = sbn.getNotification();
        if (n == null) return false;

        String ch = n.getChannelId();
        if (NAV_CHANNEL.equals(ch)) return true;
        if (Notification.CATEGORY_NAVIGATION.equals(n.category)) return true;
        if (ch != null && ch.toLowerCase(Locale.ROOT).contains("nav")) return true;

        if (n.extras != null) {
            Bundle e = n.extras;
            String sub = text(e.getCharSequence(Notification.EXTRA_SUB_TEXT));
            if (countDottedParts(sub) >= 3) return true;

            boolean isOngoing = (n.flags & Notification.FLAG_ONGOING_EVENT) != 0
                    || (n.flags & Notification.FLAG_FOREGROUND_SERVICE) != 0;
            if (isOngoing) {
                if (e.getInt(Notification.EXTRA_PROGRESS_MAX, 0) > 0) return true;
                String title = text(e.getCharSequence(Notification.EXTRA_TITLE));
                String plain = text(e.getCharSequence(Notification.EXTRA_TEXT));
                String big = text(e.getCharSequence(Notification.EXTRA_BIG_TEXT));
                String combined = (title + " " + plain + " " + big + " " + sub).toLowerCase(Locale.ROOT);
                if (looksLikeDistance(combined)) return true;
                if (combined.contains("mnt") || combined.contains("min")
                        || combined.contains("tiba") || combined.contains("arrive")
                        || combined.contains("eta")) {
                    return true;
                }
            }
        }
        return false;
    }

    public static NavInfo parse(StatusBarNotification sbn) {
        return parse(null, sbn);
    }

    public static NavInfo parse(Context ctx, StatusBarNotification sbn) {
        Notification n = sbn.getNotification();
        NavInfo info = new NavInfo();
        if (n == null) return info;

        Bundle e = n.extras != null ? n.extras : new Bundle();

        String title = text(e.getCharSequence(Notification.EXTRA_TITLE));
        if (title.isEmpty()) title = text(e.getCharSequence(Notification.EXTRA_TITLE_BIG));

        String plain = text(e.getCharSequence(Notification.EXTRA_TEXT));
        String big = text(e.getCharSequence(Notification.EXTRA_BIG_TEXT));
        String allLines = joinTextLines(e);
        String line0 = firstTextLine(e);
        String ticker = text(n.tickerText);
        String segName = segmentName(e);
        String chip = text(e.getCharSequence(EXTRA_SHORT_CRITICAL_TEXT));

        String body = !plain.isEmpty() ? plain : (!big.isEmpty() ? big : line0);

        String sub = text(e.getCharSequence(Notification.EXTRA_SUB_TEXT));
        if (sub.isEmpty()) sub = text(e.getCharSequence(Notification.EXTRA_INFO_TEXT));

        info.instruction = title;
        info.eta = sub;

        // 0. Layout Live Update Android 16+: EXTRA_TEXT kosong, jarak ada di chip atau awal title
        if (plain.isEmpty() && !chip.isEmpty()) {
            info.distance = compactDistanceToken(chip);
            info.distanceToTurnMeters = metersFrom(chip);
            Matcher inlineTitle = INLINE_DISTANCE.matcher(title);
            if (inlineTitle.matches() && !inlineTitle.group(2).trim().isEmpty()) {
                info.instruction = inlineTitle.group(2).trim();
            }
        } else {
            // 1. Cek jika title memuat jarak di depan, mis. "600 m · Jl. ..." atau hanya "600 m"
            Matcher inlineTitle = INLINE_DISTANCE.matcher(title);
            if (inlineTitle.matches()) {
                info.distance = compactDistanceToken(inlineTitle.group(1));
                info.distanceToTurnMeters = metersFrom(inlineTitle.group(1));
                String rest = inlineTitle.group(2).trim();
                if (!rest.isEmpty()) {
                    info.instruction = rest;
                } else if (!body.isEmpty()) {
                    info.instruction = body;
                    body = "";
                }
            }
        }

        // 2. Jalur Android 16: progressSegments
        int progress = e.getInt(Notification.EXTRA_PROGRESS, 0);
        int progressMax = e.getInt(Notification.EXTRA_PROGRESS_MAX, 0);

        int legLength = firstSegmentLength(e);
        if (legLength > 0 && info.distanceToTurnMeters < 0) {
            int covered = (progress > 0 && progress < legLength) ? progress : 0;
            info.distanceToTurnMeters = legLength - covered;
        }
        if (progressMax > 0) {
            int remaining = progressMax - progress;
            if (remaining > 0) info.totalRemainingMeters = remaining;
        }

        // 3. Fallback Android 10-15: jarak ada di EXTRA_TEXT / EXTRA_BIG_TEXT
        if (!body.isEmpty() && info.distance.isEmpty()) {
            Matcher inlineBody = INLINE_DISTANCE.matcher(body);
            if (inlineBody.matches()) {
                info.distance = compactDistanceToken(inlineBody.group(1));
                if (info.distanceToTurnMeters < 0) {
                    info.distanceToTurnMeters = metersFrom(inlineBody.group(1));
                }
                String rest = inlineBody.group(2).trim();
                if (info.instruction.isEmpty() && !rest.isEmpty()) {
                    info.instruction = rest;
                }
            } else if (looksLikeDistance(body)) {
                String tok = extractDistanceToken(body);
                if (!tok.isEmpty()) {
                    info.distance = tok;
                    if (info.distanceToTurnMeters < 0) {
                        info.distanceToTurnMeters = metersFrom(tok);
                    }
                }
            } else if (info.instruction.isEmpty()) {
                info.instruction = body;
            }
        }

        // 4. Fallback tambahan untuk instruksi
        if (info.instruction.isEmpty()) {
            if (!big.isEmpty()) info.instruction = big;
            else if (!body.isEmpty()) info.instruction = body;
            else if (!segName.isEmpty()) info.instruction = segName;
            else if (!sub.isEmpty()) info.instruction = sub;
        }

        // 5. Fallback jarak dari subText (mis. ketika title kosong di dekat manuver)
        if (info.distance.isEmpty() && !sub.isEmpty() && looksLikeDistance(sub)) {
            String tok = extractDistanceToken(sub);
            if (!tok.isEmpty()) {
                info.distance = tok;
                if (info.distanceToTurnMeters < 0) info.distanceToTurnMeters = metersFrom(tok);
            }
        }

        // 6. Format jarak dari meter jika masih kosong
        if (info.distance.isEmpty() && info.distanceToTurnMeters >= 0) {
            info.distance = prettyDistance(info.distanceToTurnMeters);
        } else if (info.distance.isEmpty() && info.totalRemainingMeters > 0) {
            info.distance = prettyDistance(info.totalRemainingMeters);
        }

        // 7. Cari kata arah eksplisit di instruction, lalu pindai field teks cadangan
        Maneuver.Kind fromInst = Maneuver.ofOrNull(info.instruction);
        if (fromInst != null) {
            info.textKind = fromInst;
            info.kindSource = "text";
        } else {
            String[] extrasCandidates = {big, plain, allLines, title, ticker, segName};
            for (String cand : extrasCandidates) {
                if (cand == null || cand.isEmpty()) continue;
                Maneuver.Kind found = Maneuver.ofOrNull(cand);
                if (found != null) {
                    info.textKind = found;
                    info.kindSource = "text-extra";
                    break;
                }
            }
        }

        // 8. Fallback bitmap largeIcon (grid 32x32 1-bit + topologi lubang/arch/shift)
        if (ctx != null && (info.textKind == null || info.textKind == Maneuver.Kind.STRAIGHT)) {
            info.iconKind = detectArrowFromIcon(ctx, n, e, info);
            if (info.iconKind != null) {
                info.kindSource = "icon";
            }
        } else if (ctx != null) {
            info.iconDebug = (n.getLargeIcon() != null ? "present(skipped-text-turn)" : "none");
        }

        if (info.textKind == null && info.iconKind == null) {
            info.kindSource = "fallback-straight";
        }

        info.dump = dumpHeader(n, info, ticker, segName, chip) + dumpExtras(e);
        return info;
    }

    private static String dumpHeader(Notification n, NavInfo info,
                                     String ticker, String segName, String chip) {
        StringBuilder sb = new StringBuilder();
        sb.append("_channelId = ").append(n.getChannelId()).append('\n');
        sb.append("_category = ").append(n.category).append('\n');
        sb.append("_flags = 0x").append(Integer.toHexString(n.flags)).append('\n');
        sb.append("_hasLargeIcon = ").append(n.getLargeIcon() != null).append('\n');
        sb.append("_hasSmallIcon = ").append(n.getSmallIcon() != null).append('\n');
        if (!chip.isEmpty()) sb.append("_chip = ").append(chip).append('\n');
        if (!ticker.isEmpty()) sb.append("_tickerText = ").append(ticker).append('\n');
        if (!segName.isEmpty()) sb.append("_segmentName = ").append(segName).append('\n');
        sb.append("_resolvedKind = ").append(info.resolvedKind().name()).append('\n');
        sb.append("_kindSource = ").append(info.kindSource).append('\n');
        if (!info.iconKey.isEmpty()) sb.append("_iconKey = ").append(info.iconKey).append('\n');
        if (!info.iconDebug.isEmpty()) sb.append("_iconDebug = ").append(info.iconDebug).append('\n');
        if (!info.iconArt.isEmpty()) {
            sb.append("_iconArt =\n");
            for (String line : info.iconArt.split("\n")) {
                sb.append("    ").append(line).append('\n');
            }
        }
        return sb.toString();
    }

    @SuppressWarnings("deprecation")
    private static Maneuver.Kind detectArrowFromIcon(Context ctx, Notification n,
                                                     Bundle e, NavInfo info) {
        Bitmap bmp = null;
        boolean recycle = false;
        try {
            Icon large = n.getLargeIcon();
            Object rawFallback = null;
            if (large == null && e != null) {
                rawFallback = getParcelableCompat(e, Notification.EXTRA_LARGE_ICON_BIG);
                if (rawFallback == null) {
                    rawFallback = getParcelableCompat(e, Notification.EXTRA_LARGE_ICON);
                }
                if (rawFallback instanceof Icon) {
                    large = (Icon) rawFallback;
                }
            }

            if (large != null) {
                Drawable d = large.loadDrawable(ctx);
                if (d == null) {
                    info.iconDebug = "loadDrawable=null type=" + large.getType();
                    return null;
                }
                bmp = drawToSquareBitmap(d, ICON_PX);
                recycle = true;
            } else if (rawFallback instanceof Bitmap) {
                Bitmap src = (Bitmap) rawFallback;
                if (src.isRecycled()) {
                    info.iconDebug = "src-recycled";
                    return null;
                }
                bmp = Bitmap.createScaledBitmap(src, ICON_PX, ICON_PX, true);
                recycle = (bmp != src);
            } else {
                info.iconDebug = "no-large-icon";
                return null;
            }

            return classifyArrowBitmap(bmp, info);
        } catch (Throwable t) {
            info.iconDebug = "err=" + t.getClass().getSimpleName() + ":" + t.getMessage();
            return null;
        } finally {
            if (recycle && bmp != null && !bmp.isRecycled()) {
                bmp.recycle();
            }
        }
    }

    private static Bitmap drawToSquareBitmap(Drawable d, int size) {
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        int iw = d.getIntrinsicWidth();
        int ih = d.getIntrinsicHeight();
        if (iw > 0 && ih > 0 && iw != ih) {
            float scale = Math.min((float) size / iw, (float) size / ih);
            int dw = Math.max(1, Math.round(iw * scale));
            int dh = Math.max(1, Math.round(ih * scale));
            int left = (size - dw) / 2;
            int top = (size - dh) / 2;
            d.setBounds(left, top, left + dw, top + dh);
        } else {
            d.setBounds(0, 0, size, size);
        }
        d.draw(c);
        return bmp;
    }

    private static Maneuver.Kind classifyArrowBitmap(Bitmap bmp, NavInfo info) {
        int s = bmp.getWidth();
        int h = bmp.getHeight();
        int[] px = new int[s * h];
        bmp.getPixels(px, 0, s, 0, 0, s, h);

        int borderTotal = 0;
        int borderTransparent = 0;
        Map<Integer, Integer> borderColorBins = new HashMap<>();
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < s; x++) {
                if (x == 0 || x == s - 1 || y == 0 || y == h - 1) {
                    borderTotal++;
                    int c = px[y * s + x];
                    if (Color.alpha(c) < 64) {
                        borderTransparent++;
                    } else {
                        int key = quantizeRgb(c);
                        borderColorBins.put(key, borderColorBins.getOrDefault(key, 0) + 1);
                    }
                }
            }
        }

        boolean[] fg96 = new boolean[s * h];
        String mode;
        if (borderTransparent >= borderTotal * 0.45f) {
            int oMinX = s, oMinY = h, oMaxX = -1, oMaxY = -1, oCount = 0;
            Map<Integer, Integer> opaqueBins = new HashMap<>();
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < s; x++) {
                    int c = px[y * s + x];
                    if (Color.alpha(c) > 127) {
                        oCount++;
                        if (x < oMinX) oMinX = x;
                        if (x > oMaxX) oMaxX = x;
                        if (y < oMinY) oMinY = y;
                        if (y > oMaxY) oMaxY = y;
                        int key = quantizeRgb(c);
                        opaqueBins.put(key, opaqueBins.getOrDefault(key, 0) + 1);
                    }
                }
            }
            if (oCount == 0) {
                info.iconDebug = "empty-alpha";
                return null;
            }
            int obw = oMaxX - oMinX + 1;
            int obh = oMaxY - oMinY + 1;
            float alphaFill = oCount / (float) Math.max(1, obw * obh);
            int domColor = dominantColor(opaqueBins);
            int nearDom = countNearColor(px, domColor);
            float domFrac = nearDom / (float) Math.max(1, oCount);

            if (alphaFill >= 0.55f && domFrac >= 0.45f && domFrac < 0.92f) {
                mode = "badge";
                for (int i = 0; i < px.length; i++) {
                    int c = px[i];
                    if (Color.alpha(c) > 127 && colorDistSq(c, domColor) > 70 * 70) {
                        fg96[i] = true;
                    }
                }
            } else {
                mode = "alpha";
                for (int i = 0; i < px.length; i++) {
                    if (Color.alpha(px[i]) > 127) {
                        fg96[i] = true;
                    }
                }
            }
        } else {
            mode = "opaque";
            int bgColor = dominantColor(borderColorBins);
            int opaqueTotal = 0;
            for (int c : px) if (Color.alpha(c) > 127) opaqueTotal++;
            int nearBg = countNearColor(px, bgColor);
            float bgFrac = nearBg / (float) Math.max(1, opaqueTotal);
            if (bgFrac < 0.45f) {
                info.iconDebug = String.format(Locale.US, "mode=opaque-noisy bgFrac=%.2f", bgFrac);
                return null;
            }
            for (int i = 0; i < px.length; i++) {
                int c = px[i];
                if (Color.alpha(c) > 127 && colorDistSq(c, bgColor) > 70 * 70) {
                    fg96[i] = true;
                }
            }
        }

        // Downsample 96x96 -> 32x32 1-bit grid via 3x3 majority vote (mirrors MapsNavigation.kt)
        boolean[] grid = new boolean[GRID_SIZE * GRID_SIZE];
        int cellX = s / GRID_SIZE;
        int cellY = h / GRID_SIZE;
        int cellArea = Math.max(1, cellX * cellY);
        for (int gy = 0; gy < GRID_SIZE; gy++) {
            for (int gx = 0; gx < GRID_SIZE; gx++) {
                int on = 0;
                int yStart = gy * cellY;
                int xStart = gx * cellX;
                for (int y = yStart; y < yStart + cellY && y < h; y++) {
                    for (int x = xStart; x < xStart + cellX && x < s; x++) {
                        if (fg96[y * s + x]) on++;
                    }
                }
                grid[gy * GRID_SIZE + gx] = (on * 2 >= cellArea);
            }
        }

        String key = mode + ":" + Integer.toHexString(Arrays.hashCode(grid));
        info.iconKey = key;

        synchronized (ICON_CACHE_LOCK) {
            if (key.equals(cachedIconKey)) {
                info.iconDebug = cachedIconDebug + " [cache]";
                info.iconArt = cachedIconArt;
                return cachedIconKind;
            }
        }

        Maneuver.Kind detected = classifyGrid32(grid, mode, info);
        synchronized (ICON_CACHE_LOCK) {
            cachedIconKey = key;
            cachedIconKind = detected;
            cachedIconDebug = info.iconDebug;
            cachedIconArt = info.iconArt;
        }
        return detected;
    }

    /**
     * Ported from OpenMemeBand's NavigationVibration.classifyIconGrid with adaptations for
     * SLIGHT_LEFT/SLIGHT_RIGHT, ROUNDABOUT, and slanted open-arch U-turns.
     */
    private static Maneuver.Kind classifyGrid32(boolean[] pixels, String mode, NavInfo info) {
        int minX = GRID_SIZE, maxX = -1, minY = GRID_SIZE, maxY = -1, totalOn = 0;
        for (int y = 0; y < GRID_SIZE; y++) {
            int rowOff = y * GRID_SIZE;
            for (int x = 0; x < GRID_SIZE; x++) {
                if (pixels[rowOff + x]) {
                    totalOn++;
                    if (x < minX) minX = x;
                    if (x > maxX) maxX = x;
                    if (y < minY) minY = y;
                    if (y > maxY) maxY = y;
                }
            }
        }
        int width = maxX - minX + 1;
        int height = maxY - minY + 1;
        if (totalOn < MIN_PIXELS || width < 4 || height < 8) {
            info.iconDebug = String.format(Locale.US, "mode=%s too-small on=%d w=%d h=%d",
                    mode, totalOn, width, height);
            return null;
        }

        @SuppressWarnings("unchecked")
        List<int[]>[] runsByRow = new ArrayList[GRID_SIZE];
        for (int y = 0; y < GRID_SIZE; y++) {
            runsByRow[y] = rowRuns(pixels, y, minX, maxX);
        }

        HoleInfo hole = findEnclosedHole(pixels);
        String art = buildIconAscii(pixels, minX, maxX, minY, maxY);
        info.iconArt = art;

                // 1. Ikon dengan lubang tertutup: pin tujuan (ARRIVE), bundaran (ROUNDABOUT), atau UTURN
        if (hole.count >= MIN_HOLE_PIXELS) {
            double holeCx = (double) hole.sumX / hole.count;
            int belowStart = Math.min(maxY, hole.maxY + 3);
            int belowSplitRows = 0;
            for (int y = belowStart; y <= maxY; y++) {
                if (hasInteriorSplit(runsByRow[y], minX, maxX)) belowSplitRows++;
            }
            double reachDiff = (maxX - holeCx) - (holeCx - minX);
            Maneuver.Kind kind;
            if (hole.count >= 60 && holeCx < 12.5 && reachDiff >= 8.0) {
                // Pin lokasi di kiri atas + tanda finis di kanan bawah (alpha:7ae7e12f)
                kind = Maneuver.Kind.ARRIVE;
            } else if (hole.count < 45 && belowSplitRows >= 4 && Math.abs(reachDiff) < 4.0) {
                kind = Maneuver.Kind.UTURN;
            } else {
                kind = Maneuver.Kind.ROUNDABOUT;
            }
            info.iconDebug = String.format(Locale.US,
                    "mode=%s px=%d w=%d h=%d hole=%d hCx=%.1f bSplit=%d rDiff=%.1f -> %s",
                    mode, totalOn, width, height, hole.count, holeCx, belowSplitRows, reachDiff, kind.name());
            return kind;
        }


        // 2. U-turn: jembatan lengkung atas + 2 kaki paralel tengah-bawah + celah bawah terbuka
        StringBuilder archNote = new StringBuilder();
        if (isOpenArchUTurn(pixels, runsByRow, minX, maxX, minY, maxY, archNote)) {
            info.iconDebug = String.format(Locale.US,
                    "mode=%s px=%d w=%d h=%d hole=0 arch(%s) -> UTURN",
                    mode, totalOn, width, height, archNote.toString());
            return Maneuver.Kind.UTURN;
        }

        // 3. Penjaga ikon merge (2 jalur bawah menyatu jadi 1 batang sempit di atas)
        int bottomStart = Math.max(minY, maxY - Math.max(2, (int) (height * 0.20)));
        int bodyEnd = Math.min(maxY, minY + (int) (height * 0.75));
        int topEnd = Math.min(maxY, minY + (int) (height * 0.45));

        int bottomSplitRows = 0;
        int bottomRowCount = maxY - bottomStart + 1;
        for (int y = bottomStart; y <= maxY; y++) {
            if (hasInteriorSplit(runsByRow[y], minX, maxX)) bottomSplitRows++;
        }
        if (bottomSplitRows * 2 > bottomRowCount) {
            int[] topBounds = xBounds(pixels, minY, topEnd);
            int topWidth = topBounds[1] - topBounds[0] + 1;
            if (topBounds[1] >= topBounds[0] && topWidth <= width * 0.65) {
                info.iconDebug = String.format(Locale.US,
                        "mode=%s px=%d w=%d h=%d hole=0 merge(bSplit=%d/%d topW=%d) -> STRAIGHT",
                        mode, totalOn, width, height, bottomSplitRows, bottomRowCount, topWidth);
                return Maneuver.Kind.STRAIGHT;
            }
        }

        // 4. Panah arah: bandingkan pusat massa tubuh atas & puncak dengan batang bawah
        Double bottomCxObj = centroidX(pixels, bottomStart, maxY);
        Double bodyCxObj = centroidX(pixels, minY, bodyEnd);
        if (bottomCxObj == null || bodyCxObj == null) {
            info.iconDebug = "mode=" + mode + " empty-centroid";
            return null;
        }
        Double topCxObj = centroidX(pixels, minY, topEnd);
        double bottomCx = bottomCxObj;
        double bodyCx = bodyCxObj;
        double topCx = topCxObj != null ? topCxObj : bodyCx;

        double bodyShift = bodyCx - bottomCx;
        double topShift = topCx - bottomCx;

        // Tinggi rata-rata ujung kiri/kanan (0=atas, 1=bawah) untuk membedakan serong vs belok 90°
        double denomX = Math.max(1.0, width - 1.0);
        double denomY = Math.max(1.0, height - 1.0);
        double leftTipYSum = 0, rightTipYSum = 0;
        int leftTipCnt = 0, rightTipCnt = 0;
        for (int y = minY; y <= maxY; y++) {
            double ny = (y - minY) / denomY;
            int rowOff = y * GRID_SIZE;
            for (int x = minX; x <= maxX; x++) {
                if (!pixels[rowOff + x]) continue;
                double nx = (x - minX) / denomX;
                if (nx <= 0.16) { leftTipYSum += ny; leftTipCnt++; }
                if (nx >= 0.84) { rightTipYSum += ny; rightTipCnt++; }
            }
        }
        double leftTipY = leftTipCnt > 0 ? leftTipYSum / leftTipCnt : 0.5;
        double rightTipY = rightTipCnt > 0 ? rightTipYSum / rightTipCnt : 0.5;

        Maneuver.Kind detected;
        if (bodyShift >= BODY_SHIFT_THRESHOLD
                || (bodyShift >= BODY_SHIFT_SOFT && topShift >= TOP_SHIFT_THRESHOLD)) {
            detected = (rightTipY < 0.26) ? Maneuver.Kind.SLIGHT_RIGHT : Maneuver.Kind.RIGHT;
        } else if (bodyShift <= -BODY_SHIFT_THRESHOLD
                || (bodyShift <= -BODY_SHIFT_SOFT && topShift <= -TOP_SHIFT_THRESHOLD)) {
            detected = (leftTipY < 0.26) ? Maneuver.Kind.SLIGHT_LEFT : Maneuver.Kind.LEFT;
        } else {
            detected = Maneuver.Kind.STRAIGHT;
        }

        info.iconDebug = String.format(Locale.US,
                "mode=%s px=%d w=%d h=%d hole=0 bSh=%.2f tSh=%.2f lY=%.2f rY=%.2f arch(%s) -> %s",
                mode, totalOn, width, height, bodyShift, topShift, leftTipY, rightTipY,
                archNote.toString(), detected.name());
        return detected;
    }

    private static final class HoleInfo {
        final int count;
        final int sumX;
        final int maxY;
        HoleInfo(int count, int sumX, int maxY) {
            this.count = count;
            this.sumX = sumX;
            this.maxY = maxY;
        }
    }

    /** 4-connected BFS dari bingkai padding 1 piksel di luar grid 32x32. */
    private static HoleInfo findEnclosedHole(boolean[] pixels) {
        int pad = GRID_SIZE + 2;
        boolean[] visited = new boolean[pad * pad];
        int[] queue = new int[pad * pad];
        int head = 0, tail = 0;
        visited[0] = true;
        queue[tail++] = 0;

        int[] dx = {1, -1, 0, 0};
        int[] dy = {0, 0, 1, -1};
        while (head < tail) {
            int cur = queue[head++];
            int py = cur / pad;
            int px = cur % pad;
            for (int d = 0; d < 4; d++) {
                int nx = px + dx[d];
                int ny = py + dy[d];
                if (nx < 0 || nx >= pad || ny < 0 || ny >= pad) continue;
                int idx = ny * pad + nx;
                if (visited[idx]) continue;
                int gx = nx - 1;
                int gy = ny - 1;
                if (gx >= 0 && gx < GRID_SIZE && gy >= 0 && gy < GRID_SIZE
                        && pixels[gy * GRID_SIZE + gx]) {
                    continue;
                }
                visited[idx] = true;
                queue[tail++] = idx;
            }
        }

        int count = 0, sumX = 0, maxY = -1;
        for (int y = 0; y < GRID_SIZE; y++) {
            for (int x = 0; x < GRID_SIZE; x++) {
                if (!pixels[y * GRID_SIZE + x] && !visited[(y + 1) * pad + (x + 1)]) {
                    count++;
                    sumX += x;
                    if (y > maxY) maxY = y;
                }
            }
        }
        return new HoleInfo(count, sumX, maxY);
    }

    private static boolean isOpenArchUTurn(boolean[] pixels, List<int[]>[] runsByRow,
                                           int minX, int maxX, int minY, int maxY,
                                           StringBuilder note) {
        int width = maxX - minX + 1;
        int height = maxY - minY + 1;

        int legStart = minY + (int) (height * 0.25);
        int legEnd = maxY - (int) (height * 0.10);
        if (legEnd < legStart) {
            note.append("short");
            return false;
        }

        int splitCount = 0, firstSplitY = -1, lastSplitY = -1;
        int gapStartSum = 0, gapEndSum = 0;
        for (int y = legStart; y <= legEnd; y++) {
            List<int[]> runs = runsByRow[y];
            if (runs.size() < 2) continue;
            int bestGapWidth = 0, bestStart = -1, bestEnd = -1;
            for (int i = 0; i < runs.size() - 1; i++) {
                int gs = runs.get(i)[1] + 1;
                int ge = runs.get(i + 1)[0] - 1;
                int gw = ge - gs + 1;
                double mid = (gs + ge) / 2.0;
                if (gw > bestGapWidth && mid >= minX + width * 0.18 && mid <= maxX - width * 0.18) {
                    bestGapWidth = gw;
                    bestStart = gs;
                    bestEnd = ge;
                }
            }
            if (bestGapWidth >= 2) {
                if (firstSplitY < 0) firstSplitY = y;
                splitCount++;
                lastSplitY = y;
                gapStartSum += bestStart;
                gapEndSum += bestEnd;
            }
        }

        float midSplitFrac = fractionRowsSplit(runsByRow, minX, maxX, minY, maxY, 0.35f, 0.62f);
        float botSplitFrac = fractionRowsSplit(runsByRow, minX, maxX, minY, maxY, 0.68f, 0.90f);
        int minSplitRows = Math.max(4, (int) (height * 0.22));
        if (splitCount < minSplitRows || lastSplitY < minY + (int) (height * 0.62)
                || midSplitFrac < 0.45f || botSplitFrac < 0.35f) {
            note.append(String.format(Locale.US, "no:sp=%d,lY=%d,m=%.2f,b=%.2f",
                    splitCount, lastSplitY, midSplitFrac, botSplitFrac));
            return false;
        }

        int avgGapStart = gapStartSum / splitCount;
        int avgGapEnd = gapEndSum / splitCount;
        double gapMid = (avgGapStart + avgGapEnd) / 2.0;

        int archEnd = Math.max(minY, firstSplitY - 1);
        boolean hasBridge = false;
        for (int y = minY; y <= archEnd; y++) {
            List<int[]> runs = runsByRow[y];
            if (runs.size() == 1) {
                int[] r = runs.get(0);
                if (r[0] < gapMid && r[1] > gapMid && (r[1] - r[0] + 1) >= width * 0.35) {
                    hasBridge = true;
                    break;
                }
            }
        }
        if (!hasBridge) {
            note.append("no:bridge");
            return false;
        }

        int crestEnd = Math.min(maxY, minY + Math.max(2, (int) (height * 0.20)));
        int[] crestBounds = xBounds(pixels, minY, crestEnd);
        Double crestCxObj = centroidX(pixels, minY, crestEnd);
        if (crestCxObj == null || crestBounds[0] >= gapMid || crestBounds[1] <= gapMid) {
            note.append("no:crest-span");
            return false;
        }
        double crestOff = Math.abs(crestCxObj - gapMid) / width;
        // Dilonggarkan dari 0.16 (OpenMemeBand) ke 0.30 untuk menampung U-turn miring (log 21:23:42)
        if (crestOff > 0.30) {
            note.append(String.format(Locale.US, "no:cOff=%.2f", crestOff));
            return false;
        }

        int checkStartY = (firstSplitY + lastSplitY) / 2;
        for (int x = avgGapStart; x <= avgGapEnd; x++) {
            boolean openToBottom = true;
            for (int y = checkStartY; y <= maxY; y++) {
                if (pixels[y * GRID_SIZE + x]) {
                    openToBottom = false;
                    break;
                }
            }
            if (openToBottom) {
                note.append(String.format(Locale.US, "ok:sp=%d,m=%.2f,b=%.2f,cOff=%.2f",
                        splitCount, midSplitFrac, botSplitFrac, crestOff));
                return true;
            }
        }
        note.append("no:closed-bot");
        return false;
    }

    private static List<int[]> rowRuns(boolean[] pixels, int y, int minX, int maxX) {
        List<int[]> runs = new ArrayList<>(3);
        int rowOff = y * GRID_SIZE;
        int start = -1;
        for (int x = minX; x <= maxX; x++) {
            if (pixels[rowOff + x]) {
                if (start < 0) start = x;
            } else if (start >= 0) {
                runs.add(new int[]{start, x - 1});
                start = -1;
            }
        }
        if (start >= 0) runs.add(new int[]{start, maxX});
        return runs;
    }

    private static boolean hasInteriorSplit(List<int[]> runs, int minX, int maxX) {
        if (runs.size() < 2) return false;
        int width = maxX - minX + 1;
        double lo = minX + width * 0.18;
        double hi = maxX - width * 0.18;
        for (int i = 0; i < runs.size() - 1; i++) {
            int gapStart = runs.get(i)[1] + 1;
            int gapEnd = runs.get(i + 1)[0] - 1;
            int gapWidth = gapEnd - gapStart + 1;
            double gapMid = (gapStart + gapEnd) / 2.0;
            if (gapWidth >= 2 && gapMid >= lo && gapMid <= hi) return true;
        }
        return false;
    }

    private static float fractionRowsSplit(List<int[]>[] runsByRow, int minX, int maxX,
                                           int minY, int maxY, float yFrom, float yTo) {
        int bh = Math.max(1, maxY - minY);
        int rStart = Math.max(minY, minY + Math.round(bh * yFrom));
        int rEnd = Math.min(maxY, minY + Math.round(bh * yTo));
        int total = 0, matched = 0;
        for (int y = rStart; y <= rEnd; y++) {
            total++;
            if (hasInteriorSplit(runsByRow[y], minX, maxX)) matched++;
        }
        return total > 0 ? matched / (float) total : 0f;
    }

    private static Double centroidX(boolean[] pixels, int yStart, int yEnd) {
        long sumX = 0;
        int count = 0;
        for (int y = yStart; y <= yEnd; y++) {
            int rowOff = y * GRID_SIZE;
            for (int x = 0; x < GRID_SIZE; x++) {
                if (pixels[rowOff + x]) {
                    sumX += x;
                    count++;
                }
            }
        }
        return count == 0 ? null : (double) sumX / count;
    }

    private static int[] xBounds(boolean[] pixels, int yStart, int yEnd) {
        int lo = GRID_SIZE, hi = -1;
        for (int y = yStart; y <= yEnd; y++) {
            int rowOff = y * GRID_SIZE;
            for (int x = 0; x < GRID_SIZE; x++) {
                if (pixels[rowOff + x]) {
                    if (x < lo) lo = x;
                    if (x > hi) hi = x;
                }
            }
        }
        return new int[]{lo, hi};
    }

    private static String buildIconAscii(boolean[] pixels, int minX, int maxX, int minY, int maxY) {
        int cols = 12, rows = 10;
        int bw = Math.max(1, maxX - minX + 1);
        int bh = Math.max(1, maxY - minY + 1);
        StringBuilder sb = new StringBuilder();
        for (int r = 0; r < rows; r++) {
            if (r > 0) sb.append('\n');
            int y0 = minY + (r * bh) / rows;
            int y1 = Math.max(y0, minY + ((r + 1) * bh) / rows - 1);
            for (int c = 0; c < cols; c++) {
                int x0 = minX + (c * bw) / cols;
                int x1 = Math.max(x0, minX + ((c + 1) * bw) / cols - 1);
                int on = 0, tot = 0;
                for (int y = y0; y <= Math.min(y1, maxY); y++) {
                    for (int x = x0; x <= Math.min(x1, maxX); x++) {
                        tot++;
                        if (pixels[y * GRID_SIZE + x]) on++;
                    }
                }
                sb.append(on * 2 >= tot ? '#' : '.');
            }
        }
        return sb.toString();
    }

    private static int quantizeRgb(int c) {
        int r = (Color.red(c) & 0xF0);
        int g = (Color.green(c) & 0xF0);
        int b = (Color.blue(c) & 0xF0);
        return (r << 16) | (g << 8) | b;
    }

    private static int dominantColor(Map<Integer, Integer> bins) {
        int bestKey = 0, bestCount = -1;
        for (Map.Entry<Integer, Integer> en : bins.entrySet()) {
            if (en.getValue() > bestCount) {
                bestCount = en.getValue();
                bestKey = en.getKey();
            }
        }
        return Color.rgb((bestKey >> 16) & 0xFF, (bestKey >> 8) & 0xFF, bestKey & 0xFF);
    }

    private static int countNearColor(int[] px, int target) {
        int count = 0;
        for (int c : px) {
            if (Color.alpha(c) <= 127) continue;
            if (colorDistSq(c, target) <= 55 * 55) count++;
        }
        return count;
    }

    private static int colorDistSq(int a, int b) {
        int dr = Color.red(a) - Color.red(b);
        int dg = Color.green(a) - Color.green(b);
        int db = Color.blue(a) - Color.blue(b);
        return dr * dr + dg * dg + db * db;
    }

    private static int countDottedParts(String sub) {
        if (sub == null || sub.isEmpty()) return 0;
        int count = 0;
        for (String p : sub.split("\u00b7")) {
            if (!p.trim().isEmpty()) count++;
        }
        return count;
    }

    @SuppressWarnings("deprecation")
    private static Object getParcelableCompat(Bundle e, String key) {
        try {
            return e.getParcelable(key);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String firstTextLine(Bundle e) {
        try {
            CharSequence[] lines = e.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
            if (lines != null) {
                for (CharSequence cs : lines) {
                    String s = text(cs);
                    if (!s.isEmpty()) return s;
                }
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    private static String joinTextLines(Bundle e) {
        try {
            CharSequence[] lines = e.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
            if (lines == null || lines.length == 0) return "";
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < Math.min(lines.length, 4); i++) {
                String s = text(lines[i]);
                if (!s.isEmpty()) {
                    if (sb.length() > 0) sb.append(" | ");
                    sb.append(s);
                }
            }
            return sb.toString();
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static int firstSegmentLength(Bundle e) {
        try {
            ArrayList<?> segs = e.getParcelableArrayList(EXTRA_PROGRESS_SEGMENTS);
            if (segs == null || segs.isEmpty()) return -1;
            Object first = segs.get(0);
            if (first instanceof Bundle) {
                int len = ((Bundle) first).getInt("length", -1);
                return len > 0 && len < 5_000_000 ? len : -1;
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    private static boolean looksLikeDistance(String s) {
        if (s == null || s.isEmpty()) return false;
        return DISTANCE_TOKEN.matcher(s).find();
    }

    private static String extractDistanceToken(String s) {
        Matcher m = DISTANCE_TOKEN.matcher(s);
        if (!m.find()) return "";
        return (m.group(1) + m.group(2)).replaceAll("\\s+", "");
    }

    private static String compactDistanceToken(String raw) {
        return raw == null ? "" : raw.replaceAll("\\s+", "");
    }

    private static int metersFrom(String s) {
        try {
            String t = s.trim().toLowerCase(Locale.ROOT).replace(",", ".");
            Matcher m = DISTANCE_TOKEN.matcher(t);
            if (!m.find()) return -1;
            double v = Double.parseDouble(m.group(1));
            switch (m.group(2).toLowerCase(Locale.ROOT)) {
                case "km": return (int) Math.round(v * 1000);
                case "mi": return (int) Math.round(v * 1609.34);
                case "ft": return (int) Math.round(v * 0.3048);
                case "yd": return (int) Math.round(v * 0.9144);
                default:   return (int) Math.round(v);
            }
        } catch (Throwable ignored) {
            return -1;
        }
    }

    public static String prettyDistance(int meters) {
        if (meters < 0) return "";
        if (meters < 1000) {
            int rounded = meters <= 50 ? meters : (meters / 10) * 10;
            return rounded + "m";
        }
        if (meters >= 10_000) {
            return Math.round(meters / 1000.0) + "km";
        }
        return String.format(Locale.US, "%.1fkm", meters / 1000.0);
    }

    private static String text(CharSequence cs) {
        if (cs == null) return "";
        return cs.toString()
                .replace('\u00a0', ' ')
                .replace('\u202f', ' ')
                .replace('\n', ' ')
                .trim();
    }

    public static String dumpExtras(Bundle e) {
        StringBuilder sb = new StringBuilder();
        Set<String> keys = e.keySet();
        List<String> sorted = new ArrayList<>(keys);
        Collections.sort(sorted);
        for (String k : sorted) {
            if ("android.reduced.images".equals(k)) continue;
            Object v = e.get(k);
            sb.append(k).append(" = ");
            if (v instanceof Object[]) {
                Object[] arr = (Object[]) v;
                sb.append('[').append(arr.length).append(" items]");
                for (int i = 0; i < Math.min(arr.length, 4); i++) {
                    sb.append("\n    #").append(i).append(' ').append(bundleToText(arr[i]));
                }
            } else if (v instanceof List) {
                List<?> list = (List<?>) v;
                sb.append('[').append(list.size()).append(" items]");
                for (int i = 0; i < Math.min(list.size(), 4); i++) {
                    sb.append("\n    #").append(i).append(' ').append(bundleToText(list.get(i)));
                }
            } else {
                sb.append(v);
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    private static String bundleToText(Object o) {
        if (o instanceof Bundle) {
            Bundle b = (Bundle) o;
            StringBuilder sb = new StringBuilder("{");
            for (String k : b.keySet()) {
                Object v = b.get(k);
                String name = k.replace("android.progressSegment.", "");
                sb.append(name).append('=').append(v).append(", ");
            }
            if (sb.length() > 1) sb.setLength(sb.length() - 2);
            return sb.append('}').toString();
        }
        return String.valueOf(o);
    }

    public static String segmentName(Bundle e) {
        try {
            ArrayList<?> segs = e.getParcelableArrayList(EXTRA_PROGRESS_SEGMENTS);
            if (segs == null || segs.isEmpty()) return "";
            Object first = segs.get(0);
            if (first instanceof Bundle) {
                Object name = ((Bundle) first).get(EXTRA_SEGMENT_NAME);
                return name == null ? "" : name.toString();
            }
        } catch (Throwable ignored) {
        }
        return "";
    }
}
