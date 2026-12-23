package com.fathahnoor.amazfitnav;

import android.app.Notification;
import android.os.Bundle;
import android.service.notification.StatusBarNotification;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Understands Google Maps' turn-by-turn notification across Android 10-16.
 *
 * - Android 16 (Live Updates): progressSegments carries distance, title=maneuver, subText=ETA.
 * - Android 10-15 (Classic):   title may be distance-only ("200 m") with street/maneuver in
 *                              text/bigText/textLines, or combined ("200 m · Jl. ...").
 */
public final class MapsParser {

    public static final String MAPS_PKG = "com.google.android.apps.maps";
    /** Maps' navigation channel on newer builds. */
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

    public static final class NavInfo {
        public String instruction = "";
        public String distance = "";
        public String eta = "";
        public String dump = "";
        /** Distance to the next maneuver (current leg remainder), meters; -1 unknown. */
        public int distanceToTurnMeters = -1;
        /** Distance still to go on the whole route, meters; -1 unknown. */
        public int totalRemainingMeters = -1;

        /** What the watch should show as the second line. */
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

        // 1. Android 16 / Standard Navigation signals
        String ch = n.getChannelId();
        if (NAV_CHANNEL.equals(ch)) return true;
        if (Notification.CATEGORY_NAVIGATION.equals(n.category)) return true;

        // 2. Fallback Android 10-15: channel name mengandung "nav"
        if (ch != null && ch.toLowerCase(Locale.ROOT).contains("nav")) return true;

        // 3. Fallback Android 10-15: notifikasi ongoing Maps yang berisi jarak / ETA / progress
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
        Notification n = sbn.getNotification();
        NavInfo info = new NavInfo();
        if (n == null) return info;

        Bundle e = n.extras != null ? n.extras : new Bundle();

        String title = text(e.getCharSequence(Notification.EXTRA_TITLE));
        if (title.isEmpty()) title = text(e.getCharSequence(Notification.EXTRA_TITLE_BIG));

        String plain = text(e.getCharSequence(Notification.EXTRA_TEXT));
        String big = text(e.getCharSequence(Notification.EXTRA_BIG_TEXT));
        String line0 = firstTextLine(e);
        String body = !plain.isEmpty() ? plain : (!big.isEmpty() ? big : line0);

        String sub = text(e.getCharSequence(Notification.EXTRA_SUB_TEXT));
        if (sub.isEmpty()) sub = text(e.getCharSequence(Notification.EXTRA_INFO_TEXT));

        info.instruction = title;
        info.eta = sub;

        // 1. Cek jika title memuat jarak di depan, mis. "200 m · Jl. Pemuda" atau hanya "200 m" (Android 10-15)
        Matcher inlineTitle = INLINE_DISTANCE.matcher(title);
        if (inlineTitle.matches()) {
            info.distance = compactDistanceToken(inlineTitle.group(1));
            info.distanceToTurnMeters = metersFrom(inlineTitle.group(1));
            String rest = inlineTitle.group(2).trim();
            if (!rest.isEmpty()) {
                info.instruction = rest;
            } else if (!body.isEmpty()) {
                // Title cuma berisi jarak ("200 m"), jadi instruksi/nama jalan ada di EXTRA_TEXT / BIG_TEXT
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

        // 4. Fallback tambahan: jika instruksi masih kosong, pakai body atau subText
        if (info.instruction.isEmpty()) {
            if (!body.isEmpty()) info.instruction = body;
            else if (!sub.isEmpty()) info.instruction = sub;
        }

        // 5. Fallback jarak dari subText (jika Maps menaruh "200 m · 5 mnt" di subText)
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

        info.dump = dumpExtras(e);
        return info;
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
        return (m.group(1) + m.group(2)).replace(" ", "");
    }

    private static String compactDistanceToken(String raw) {
        return raw == null ? "" : raw.replace(" ", "");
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
        return cs == null ? "" : cs.toString().replace('\n', ' ').trim();
    }

    public static String dumpExtras(Bundle e) {
        StringBuilder sb = new StringBuilder();
        Set<String> keys = e.keySet();
        List<String> sorted = new ArrayList<>(keys);
        java.util.Collections.sort(sorted);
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
