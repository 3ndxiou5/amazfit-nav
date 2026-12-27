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

import java.util.ArrayDeque;
import java.util.ArrayList;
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
 * - Android 16 (Live Updates): progressSegments carries distance, title=maneuver, subText=ETA.
 * - Android 10-15 (Classic):   title may be distance-only ("200 m") with street/maneuver in
 *                              text/bigText/textLines, or combined ("200 m · Jl. ...").
 * - Icon-only fallback:        when no text carries a turn word, reads the maneuver arrow
 *                              from Notification.getLargeIcon().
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
    private static final int ICON_SAMPLE_SIZE = 48;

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
        public String iconDebug = "";
        public String iconArt = "";

        public Maneuver.Kind resolvedKind() {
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

        boolean isOngoing = (n.flags & Notification.FLAG_ONGOING_EVENT) != 0
                || (n.flags & Notification.FLAG_FOREGROUND_SERVICE) != 0;
        if (isOngoing && n.extras != null) {
            Bundle e = n.extras;
            if (e.getInt(Notification.EXTRA_PROGRESS_MAX, 0) > 0) return true;
            String title = text(e.getCharSequence(Notification.EXTRA_TITLE));
            String plain = text(e.getCharSequence(Notification.EXTRA_TEXT));
            String big = text(e.getCharSequence(Notification.EXTRA_BIG_TEXT));
            String sub = text(e.getCharSequence(Notification.EXTRA_SUB_TEXT));
            String combined = (title + " " + plain + " " + big + " " + sub).toLowerCase(Locale.ROOT);
            if (looksLikeDistance(combined)) return true;
            if (combined.contains("mnt") || combined.contains("min")
                    || combined.contains("tiba") || combined.contains("arrive")
                    || combined.contains("eta")) {
                return true;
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

        String body = !plain.isEmpty() ? plain : (!big.isEmpty() ? big : line0);

        String sub = text(e.getCharSequence(Notification.EXTRA_SUB_TEXT));
        if (sub.isEmpty()) sub = text(e.getCharSequence(Notification.EXTRA_INFO_TEXT));

        info.instruction = title;
        info.eta = sub;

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

        // 5. Fallback jarak dari subText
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

        // 7. Cari kata arah di instruction utama, lalu pindai seluruh field teks cadangan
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

        // 8. Fallback bitmap largeIcon jika teks tidak menyebut arah belok / hanya "straight"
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

        info.dump = dumpHeader(n, info, ticker, segName) + dumpExtras(e);
        return info;
    }

    private static String dumpHeader(Notification n, NavInfo info, String ticker, String segName) {
        StringBuilder sb = new StringBuilder();
        sb.append("_channelId = ").append(n.getChannelId()).append('\n');
        sb.append("_category = ").append(n.category).append('\n');
        sb.append("_flags = 0x").append(Integer.toHexString(n.flags)).append('\n');
        sb.append("_hasLargeIcon = ").append(n.getLargeIcon() != null).append('\n');
        sb.append("_hasSmallIcon = ").append(n.getSmallIcon() != null).append('\n');
        if (!ticker.isEmpty()) sb.append("_tickerText = ").append(ticker).append('\n');
        if (!segName.isEmpty()) sb.append("_segmentName = ").append(segName).append('\n');
        sb.append("_resolvedKind = ").append(info.resolvedKind().name()).append('\n');
        sb.append("_kindSource = ").append(info.kindSource).append('\n');
        if (!info.iconDebug.isEmpty()) {
            sb.append("_iconDebug = ").append(info.iconDebug).append('\n');
        }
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
                bmp = drawToSquareBitmap(d, ICON_SAMPLE_SIZE);
                recycle = true;
            } else if (rawFallback instanceof Bitmap) {
                Bitmap src = (Bitmap) rawFallback;
                if (src.isRecycled()) {
                    info.iconDebug = "src-recycled";
                    return null;
                }
                bmp = Bitmap.createScaledBitmap(src, ICON_SAMPLE_SIZE, ICON_SAMPLE_SIZE, true);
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

    /**
     * Heuristic classifier for maneuver arrow icons (transparent bg, opaque rounded
     * square, or badge), using enclosed-hole topology plus centroid/run geometry.
     */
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

        boolean[] fg = new boolean[s * h];
        int fgCount = 0;
        String mode;

        if (borderTransparent >= borderTotal * 0.45f) {
            int oMinX = s, oMinY = h, oMaxX = -1, oMaxY = -1, oCount = 0;
            Map<Integer, Integer> opaqueBins = new HashMap<>();
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < s; x++) {
                    int c = px[y * s + x];
                    if (Color.alpha(c) >= 128) {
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
                    if (Color.alpha(c) >= 128 && colorDistSq(c, domColor) > 70 * 70) {
                        fg[i] = true;
                        fgCount++;
                    }
                }
            } else {
                mode = "alpha";
                for (int i = 0; i < px.length; i++) {
                    if (Color.alpha(px[i]) >= 128) {
                        fg[i] = true;
                        fgCount++;
                    }
                }
            }
        } else {
            mode = "opaque";
            int bgColor = dominantColor(borderColorBins);
            int opaqueTotal = 0;
            for (int c : px) if (Color.alpha(c) >= 128) opaqueTotal++;
            int nearBg = countNearColor(px, bgColor);
            float bgFrac = nearBg / (float) Math.max(1, opaqueTotal);
            if (bgFrac < 0.45f) {
                info.iconDebug = String.format(Locale.US, "mode=opaque-noisy bgFrac=%.2f", bgFrac);
                return null;
            }
            for (int i = 0; i < px.length; i++) {
                int c = px[i];
                if (Color.alpha(c) >= 128 && colorDistSq(c, bgColor) > 70 * 70) {
                    fg[i] = true;
                    fgCount++;
                }
            }
        }

        int minX = s, minY = h, maxX = -1, maxY = -1;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < s; x++) {
                if (fg[y * s + x]) {
                    if (x < minX) minX = x;
                    if (x > maxX) maxX = x;
                    if (y < minY) minY = y;
                    if (y > maxY) maxY = y;
                }
            }
        }

        int bw = maxX - minX + 1;
        int bh = maxY - minY + 1;
        if (bw < 8 || bh < 8 || fgCount == 0) {
            info.iconDebug = String.format(Locale.US, "mode=%s too-small bw=%d bh=%d fg=%d",
                    mode, bw, bh, fgCount);
            return null;
        }

        float fill = fgCount / (float) (bw * bh);
        float aspect = bw / (float) bh;
        if (fill < 0.08f || fill > 0.72f || aspect < 0.25f || aspect > 3.5f) {
            info.iconDebug = String.format(Locale.US, "mode=%s reject fill=%.2f asp=%.2f",
                    mode, fill, aspect);
            return null;
        }

        double topXSum = 0, botXSum = 0, leftTipYSum = 0, rightTipYSum = 0;
        int topCnt = 0, botCnt = 0, leftTipCnt = 0, rightTipCnt = 0;
        int leftMass = 0, rightMass = 0;
        float denomX = Math.max(1f, bw - 1f);
        float denomY = Math.max(1f, bh - 1f);

        for (int y = minY; y <= maxY; y++) {
            float ny = (y - minY) / denomY;
            for (int x = minX; x <= maxX; x++) {
                if (!fg[y * s + x]) continue;
                float nx = (x - minX) / denomX;
                if (ny <= 0.40f) { topXSum += nx; topCnt++; }
                if (ny >= 0.65f) { botXSum += nx; botCnt++; }
                if (nx <= 0.16f) { leftTipYSum += ny; leftTipCnt++; }
                if (nx >= 0.84f) { rightTipYSum += ny; rightTipCnt++; }
                if (nx < 0.45f) leftMass++;
                if (nx > 0.55f) rightMass++;
            }
        }

        float topX = topCnt > 0 ? (float) (topXSum / topCnt) : 0.5f;
        float botX = botCnt > 0 ? (float) (botXSum / botCnt) : 0.5f;
        float shift = topX - botX;
        float leftTipY = leftTipCnt > 0 ? (float) (leftTipYSum / leftTipCnt) : 0.5f;
        float rightTipY = rightTipCnt > 0 ? (float) (rightTipYSum / rightTipCnt) : 0.5f;
        float lrBias = (rightMass - leftMass) / (float) fgCount;

        int minGap = Math.max(2, Math.round(bw * 0.10f));
        float midR2 = fractionRowsWithRuns(fg, s, minX, maxX, minY, maxY, 0.35f, 0.62f, minGap, 2);
        float botR2 = fractionRowsWithRuns(fg, s, minX, maxX, minY, maxY, 0.68f, 0.90f, minGap, 2);
        float botR1 = fractionRowsWithOneRun(fg, s, minX, maxX, minY, maxY, 0.78f, 0.96f);
        int holes = countEnclosedHoles(fg, s, h, minX, maxX, minY, maxY);

        Maneuver.Kind detected = null;
        if (botR2 >= 0.40f && holes == 0 && Math.abs(shift) < 0.22f
                && Math.abs(topX - 0.5f) < 0.28f) {
            detected = Maneuver.Kind.UTURN;
        } else if ((holes >= 1 && botR1 >= 0.45f)
                || (midR2 >= 0.50f && botR1 >= 0.55f && botR2 < 0.35f
                    && botX >= 0.22f && botX <= 0.78f
                    && Math.abs(shift) < 0.28f && Math.abs(topX - 0.5f) < 0.25f)) {
            detected = Maneuver.Kind.ROUNDABOUT;
        } else if (shift <= -0.10f) {
            detected = (leftTipY < 0.26f) ? Maneuver.Kind.SLIGHT_LEFT : Maneuver.Kind.LEFT;
        } else if (shift >= 0.10f) {
            detected = (rightTipY < 0.26f) ? Maneuver.Kind.SLIGHT_RIGHT : Maneuver.Kind.RIGHT;
        } else if (bw > bh * 1.25f && Math.abs(lrBias) > 0.12f) {
            detected = (lrBias < 0f) ? Maneuver.Kind.LEFT : Maneuver.Kind.RIGHT;
        } else if (Math.abs(shift) < 0.10f && Math.abs(topX - 0.5f) < 0.15f
                && Math.abs(botX - 0.5f) < 0.15f) {
            detected = Maneuver.Kind.STRAIGHT;
        }

        info.iconDebug = String.format(Locale.US,
                "mode=%s fill=%.2f topX=%.2f botX=%.2f sh=%.2f lY=%.2f rY=%.2f bR2=%.2f mR2=%.2f bR1=%.2f holes=%d bias=%.2f -> %s",
                mode, fill, topX, botX, shift, leftTipY, rightTipY, botR2, midR2, botR1, holes, lrBias,
                detected == null ? "null" : detected.name());
        info.iconArt = buildIconAscii(fg, s, minX, maxX, minY, maxY);
        return detected;
    }

    private static int countEnclosedHoles(boolean[] fg, int w, int h,
                                          int minX, int maxX, int minY, int maxY) {
        boolean[] visited = new boolean[w * h];
        ArrayDeque<Integer> q = new ArrayDeque<>();

        for (int x = 0; x < w; x++) {
            enqueueIfBg(fg, visited, q, x, 0, w, h);
            enqueueIfBg(fg, visited, q, x, h - 1, w, h);
        }
        for (int y = 1; y < h - 1; y++) {
            enqueueIfBg(fg, visited, q, 0, y, w, h);
            enqueueIfBg(fg, visited, q, w - 1, y, w, h);
        }
        floodFill(fg, visited, q, w, h);

        int holes = 0;
        int minHolePixels = Math.max(6, Math.round((maxX - minX + 1) * (maxY - minY + 1) * 0.01f));
        for (int y = minY; y <= maxY; y++) {
            for (int x = minX; x <= maxX; x++) {
                int idx = y * w + x;
                if (!fg[idx] && !visited[idx]) {
                    visited[idx] = true;
                    q.add(idx);
                    int area = floodFill(fg, visited, q, w, h);
                    if (area >= minHolePixels) holes++;
                }
            }
        }
        return holes;
    }

    private static void enqueueIfBg(boolean[] fg, boolean[] visited, ArrayDeque<Integer> q,
                                    int x, int y, int w, int h) {
        int idx = y * w + x;
        if (!fg[idx] && !visited[idx]) {
            visited[idx] = true;
            q.add(idx);
        }
    }

    private static int floodFill(boolean[] fg, boolean[] visited, ArrayDeque<Integer> q,
                                 int w, int h) {
        int count = 0;
        while (!q.isEmpty()) {
            int idx = q.poll();
            count++;
            int x = idx % w;
            int y = idx / w;
            if (x > 0)     enqueueIfBg(fg, visited, q, x - 1, y, w, h);
            if (x < w - 1) enqueueIfBg(fg, visited, q, x + 1, y, w, h);
            if (y > 0)     enqueueIfBg(fg, visited, q, x, y - 1, w, h);
            if (y < h - 1) enqueueIfBg(fg, visited, q, x, y + 1, w, h);
        }
        return count;
    }

    private static String buildIconAscii(boolean[] fg, int s,
                                         int minX, int maxX, int minY, int maxY) {
        int cols = 12;
        int rows = 10;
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
                        if (fg[y * s + x]) on++;
                    }
                }
                sb.append(on * 2 >= tot ? '#' : '.');
            }
        }
        return sb.toString();
    }

    private static float fractionRowsWithRuns(boolean[] fg, int stride, int minX, int maxX,
                                              int minY, int maxY, float yFrom, float yTo,
                                              int minGap, int neededRuns) {
        int bh = Math.max(1, maxY - minY);
        int rStart = minY + Math.round(bh * yFrom);
        int rEnd = minY + Math.round(bh * yTo);
        int total = 0, matched = 0;
        for (int y = rStart; y <= rEnd; y++) {
            total++;
            int runs = 0;
            boolean inRun = false;
            int gap = minGap;
            for (int x = minX; x <= maxX; x++) {
                if (fg[y * stride + x]) {
                    if (!inRun && gap >= minGap) {
                        runs++;
                        inRun = true;
                    } else if (!inRun) {
                        inRun = true;
                    }
                    gap = 0;
                } else {
                    inRun = false;
                    gap++;
                }
            }
            if (runs >= neededRuns) matched++;
        }
        return total > 0 ? matched / (float) total : 0f;
    }

    private static float fractionRowsWithOneRun(boolean[] fg, int stride, int minX, int maxX,
                                                int minY, int maxY, float yFrom, float yTo) {
        int bh = Math.max(1, maxY - minY);
        int rStart = minY + Math.round(bh * yFrom);
        int rEnd = minY + Math.round(bh * yTo);
        int total = 0, matched = 0;
        for (int y = rStart; y <= rEnd; y++) {
            total++;
            int runs = 0;
            boolean prev = false;
            for (int x = minX; x <= maxX; x++) {
                boolean cur = fg[y * stride + x];
                if (cur && !prev) runs++;
                prev = cur;
            }
            if (runs == 1) matched++;
        }
        return total > 0 ? matched / (float) total : 0f;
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
            if (Color.alpha(c) < 128) continue;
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
