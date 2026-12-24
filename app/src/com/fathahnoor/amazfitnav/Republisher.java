package com.fathahnoor.amazfitnav;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.media.AudioAttributes;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;

import java.util.Locale;

/** Re-emits Maps navigation as an ordinary notification with smart throttling, progress bar & 2x right-turn alert. */
public final class Republisher {

    public static final int NOTIFICATION_ID = 1001;
    public static final String NOTIFICATION_TAG = "nav";

    static final String CHANNEL_RIDE = "nav_ride_v3";
    static final long[] BUZZ = {0, 300, 150, 300};
    static final String CHANNEL_LOUD = "nav_loud";

    private static final long MIN_UNKNOWN_COOLDOWN_MS = 60_000L; // 1 menit untuk jarak tidak terbaca / sangat dekat
    private static final int PROGRESS_BAR_SLOTS = 6;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static Runnable pendingSecondAlert = null;

    private static String lastTag = null;
    private static String lastSecondTag = null;
    private static int seq = 0;

    // State filter anti-spam & progress bar
    private static Maneuver.Kind lastKind = null;
    private static String lastRoad = "";
    private static int lastNotifiedMeters = -1;
    private static int legStartMeters = -1;
    private static long lastNotifiedTimeMs = 0L;

    private Republisher() {}

    public static void ensureChannels(Context ctx) {
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        if (nm == null) return;

        NotificationChannel ride = new NotificationChannel(
                CHANNEL_RIDE, "Navigation alerts", NotificationManager.IMPORTANCE_HIGH);
        ride.setDescription("Turn-by-turn instructions mirrored from Google Maps");
        ride.setSound(null, null);
        ride.enableVibration(true);
        ride.setVibrationPattern(BUZZ);
        ride.setShowBadge(false);
        ride.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        nm.createNotificationChannel(ride);

        NotificationChannel loud = new NotificationChannel(
                CHANNEL_LOUD, "Navigation (sound)", NotificationManager.IMPORTANCE_HIGH);
        loud.setDescription("Same as silent, but audible on the phone");
        loud.enableVibration(true);
        loud.setShowBadge(false);
        loud.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        nm.createNotificationChannel(loud);
    }

    public static void publish(Context ctx, MapsParser.NavInfo info,
                               boolean alert, boolean loud) {
        publish(ctx, info, alert, loud, false);
    }

    public static void publish(Context ctx, MapsParser.NavInfo info,
                               boolean alert, boolean loud, boolean probe) {
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        if (nm == null) return;
        ensureChannels(ctx);
        NavState.ensureLoaded(ctx);

        Maneuver.Kind kind = Maneuver.of(info.instruction);
        boolean isId = Maneuver.isIndonesian(info.instruction);
        int style = NavState.notificationStyle;
        String glyph = kind.glyphFor(style, isId);
        String road = shortRoad(info.instruction, kind);
        String destText = isId ? "Tujuan" : "Destination";
        int currentMeters = resolveMeters(info);
        long now = System.currentTimeMillis();

        // Terapkan filter anti-spam untuk navigasi nyata (bukan tombol tes/probe)
        if (!probe) {
            if (!shouldNotifyWatch(kind, road, currentMeters, now)) {
                NavState.lastEvent = "skip (" + kind.name() + " " + info.distance + ")";
                return;
            }
            boolean sameDirection = (lastKind == kind) && road.equalsIgnoreCase(lastRoad);
            if (!sameDirection || legStartMeters <= 0 || currentMeters > legStartMeters) {
                legStartMeters = currentMeters;
            }
            lastKind = kind;
            lastRoad = road;
            lastNotifiedMeters = currentMeters;
            lastNotifiedTimeMs = now;
            alert = true;
        }

        String title;
        if (info.distance.isEmpty()) {
            title = (style == NavState.STYLE_BASIC || style == NavState.STYLE_ASCII_1)
                    ? glyph
                    : (glyph + " " + kind.label);
        } else {
            title = glyph + " " + info.distance;
        }

        String baseRoad = (kind == Maneuver.Kind.ARRIVE) ? destText : road;
        String progressBar = buildProgressBar(kind, currentMeters, probe);
        String roadWithBar = progressBar.isEmpty() ? baseRoad : (progressBar + " " + baseRoad);
        String body = (style == NavState.STYLE_DOT_MATRIX)
                ? (kind.dotMatrixArt + "\n" + roadWithBar)
                : roadWithBar;

        boolean sendTwice = NavState.doubleAlertRight
                && isDoubleAlertManeuver(kind)
                && isMeterUnit(info, currentMeters);

        cancelPendingSecondAlert();
        postNotification(ctx, nm, kind, title, body, alert, loud, probe, false);

        if (sendTwice) {
            final Context appCtx = ctx.getApplicationContext();
            final boolean finalAlert = alert;
            final String title2 = title + " !!";
            final String body2 = body + " (2/2)";
            final long delayMs = Math.max(500L, NavState.doubleAlertDelayMs);
            pendingSecondAlert = () -> {
                NotificationManager nm2 = appCtx.getSystemService(NotificationManager.class);
                if (nm2 != null) {
                    postNotification(appCtx, nm2, kind, title2, body2, finalAlert, loud, probe, true);
                }
            };
            MAIN.postDelayed(pendingSecondAlert, delayMs);
        }
    }

    private static String buildProgressBar(Maneuver.Kind kind, int currentMeters, boolean probe) {
        if (!NavState.progressBarEnabled || kind == Maneuver.Kind.ARRIVE) return "";
        if (probe) {
            return formatDots(3); // preview 50% (●●●○○○) saat tes/probe
        }
        if (currentMeters < 0 || legStartMeters <= 0) return "";
        double progress = 1.0 - ((double) currentMeters / (double) legStartMeters);
        if (progress < 0.0) progress = 0.0;
        if (progress > 1.0) progress = 1.0;
        int filled = Math.max(1, Math.min(PROGRESS_BAR_SLOTS,
                (int) Math.round(progress * PROGRESS_BAR_SLOTS)));
        return formatDots(filled);
    }

    private static String formatDots(int filled) {
        StringBuilder sb = new StringBuilder(PROGRESS_BAR_SLOTS);
        for (int i = 0; i < PROGRESS_BAR_SLOTS; i++) {
            sb.append(i < filled ? '\u25cf' : '\u25cb'); // ● dan ○
        }
        return sb.toString();
    }

    private static void postNotification(Context ctx, NotificationManager nm,
                                         Maneuver.Kind kind, String title, String body,
                                         boolean alert, boolean loud, boolean probe,
                                         boolean isSecond) {
        Notification.Builder b = new Notification.Builder(ctx, loud ? CHANNEL_LOUD : CHANNEL_RIDE)
                .setSmallIcon(kind.iconRes)
                .setLargeIcon(renderArrow(ctx, kind.iconRes))
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(new Notification.BigTextStyle().bigText(body))
                .setCategory(Notification.CATEGORY_NAVIGATION)
                .setColor(0xFF00FF00)
                .setAutoCancel(true)
                .setShowWhen(false)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setVibrate(alert ? BUZZ : null)
                .setOnlyAlertOnce(!alert);

        String tag = (isSecond ? "nav2-" : "nav-") + (++seq);
        if (probe) {
            int probeId = isSecond ? (NOTIFICATION_ID + 8) : (NOTIFICATION_ID + 7);
            nm.notify("probe-" + seq, probeId, b.build());
            if (alert) buzz(ctx);
            NavState.published++;
            NavState.lastEvent = "probe #" + NavState.published + (isSecond ? " (2x)" : "");
            return;
        }

        int notifId = isSecond ? (NOTIFICATION_ID + 1) : NOTIFICATION_ID;
        nm.notify(tag, notifId, b.build());

        if (!isSecond) {
            if (lastTag != null && !lastTag.equals(tag)) {
                nm.cancel(lastTag, NOTIFICATION_ID);
            }
            if (lastSecondTag != null) {
                nm.cancel(lastSecondTag, NOTIFICATION_ID + 1);
                lastSecondTag = null;
            }
            lastTag = tag;
        } else {
            if (lastSecondTag != null && !lastSecondTag.equals(tag)) {
                nm.cancel(lastSecondTag, NOTIFICATION_ID + 1);
            }
            lastSecondTag = tag;
        }

        if (alert) buzz(ctx);
        NavState.published++;
        NavState.lastEvent = "published #" + NavState.published + (isSecond ? " (2x)" : " (alert)");
    }

    private static boolean shouldNotifyWatch(Maneuver.Kind kind, String road,
                                             int currentMeters, long now) {
        if (lastKind == null) return true;

        boolean sameDirection = (kind == lastKind) && road.equalsIgnoreCase(lastRoad);
        if (!sameDirection) return true;

        if (kind == Maneuver.Kind.STRAIGHT && currentMeters >= 1000) {
            return false;
        }

        if (currentMeters < 0 || lastNotifiedMeters <= 0) {
            return (now - lastNotifiedTimeMs) >= MIN_UNKNOWN_COOLDOWN_MS;
        }

        if (currentMeters >= lastNotifiedMeters) {
            return false;
        }

        if (lastNotifiedMeters <= 25) {
            return (now - lastNotifiedTimeMs) >= MIN_UNKNOWN_COOLDOWN_MS;
        }

        if (lastNotifiedMeters > 1000) {
            int nextKmThreshold = ((lastNotifiedMeters - 1) / 1000) * 1000;
            return currentMeters <= nextKmThreshold;
        }

        int halfThreshold = lastNotifiedMeters / 2;
        return currentMeters <= halfThreshold;
    }

    private static boolean isDoubleAlertManeuver(Maneuver.Kind kind) {
        return kind == Maneuver.Kind.RIGHT
                || kind == Maneuver.Kind.SLIGHT_RIGHT
                || kind == Maneuver.Kind.UTURN
                || kind == Maneuver.Kind.ROUNDABOUT;
    }

    private static boolean isMeterUnit(MapsParser.NavInfo info, int meters) {
        if (meters >= 0) {
            return meters < 1000;
        }
        String d = info.distance == null ? "" : info.distance.toLowerCase(Locale.ROOT);
        return d.contains("m") && !d.contains("km") && !d.contains("mi");
    }

    private static int resolveMeters(MapsParser.NavInfo info) {
        if (info.distanceToTurnMeters >= 0) return info.distanceToTurnMeters;
        if (info.distance == null || info.distance.isEmpty()) return -1;
        try {
            String t = info.distance.trim().toLowerCase(Locale.ROOT).replace(",", ".");
            String num = t.replaceAll("[^0-9.]", "");
            if (num.isEmpty()) return -1;
            double v = Double.parseDouble(num);
            if (t.contains("km")) return (int) Math.round(v * 1000);
            if (t.contains("mi")) return (int) Math.round(v * 1609.34);
            if (t.contains("ft")) return (int) Math.round(v * 0.3048);
            if (t.contains("yd")) return (int) Math.round(v * 0.9144);
            if (t.contains("m"))  return (int) Math.round(v);
        } catch (Throwable ignored) {
        }
        return -1;
    }

    private static void cancelPendingSecondAlert() {
        if (pendingSecondAlert != null) {
            MAIN.removeCallbacks(pendingSecondAlert);
            pendingSecondAlert = null;
        }
    }

    static void buzz(Context ctx) {
        Vibrator v = ctx.getSystemService(Vibrator.class);
        if (v == null || !v.hasVibrator()) return;
        AudioAttributes attr = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION).build();
        v.vibrate(VibrationEffect.createWaveform(BUZZ, -1), attr);
    }

    static String shortRoad(String instruction, Maneuver.Kind kind) {
        if (instruction == null || instruction.isEmpty()) return "Google Maps";
        String s = instruction.trim();
        String[] markers = {" onto ", " toward ", " towards ", " on ", " ke ", " menuju "};
        String lower = s.toLowerCase(Locale.ROOT);
        for (String m : markers) {
            int i = lower.lastIndexOf(m);
            if (i >= 0 && i + m.length() < s.length()) {
                s = s.substring(i + m.length()).trim();
                break;
            }
        }
        s = s.replaceFirst("(?i)^(jl\\.?|jalan)\\s+", "");
        return truncate(s, 24);
    }

    private static String truncate(String s, int max) {
        if (s.length() <= max) return s;
        int cut = s.lastIndexOf(' ', max);
        if (cut < 8) cut = max;
        return s.substring(0, cut).trim() + "\u2026";
    }

    private static Bitmap renderArrow(Context ctx, int iconRes) {
        try {
            Drawable d = ctx.getDrawable(iconRes);
            if (d == null) return null;
            int size = 192;
            Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bmp);
            d.setBounds(0, 0, size, size);
            d.draw(c);
            return bmp;
        } catch (Throwable t) {
            return null;
        }
    }

    /** Untouched text, for glyph/colour probes: no trimming, no formatting. */
    public static void publishRaw(Context ctx, String title, String text) {
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        if (nm == null) return;
        ensureChannels(ctx);
        Notification n = new Notification.Builder(ctx, CHANNEL_RIDE)
                .setSmallIcon(android.R.drawable.ic_dialog_map)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .setColor(0xFF00FF00)
                .build();
        nm.notify("probe-raw-" + (++seq), NOTIFICATION_ID + 9, n);
        NavState.lastEvent = "raw probe: " + title;
    }

    public static void cancel(Context ctx) {
        cancelPendingSecondAlert();
        lastKind = null;
        lastRoad = "";
        lastNotifiedMeters = -1;
        legStartMeters = -1;
        lastNotifiedTimeMs = 0L;

        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        if (nm == null) return;
        nm.cancel(NOTIFICATION_TAG, NOTIFICATION_ID);
        if (lastTag != null) nm.cancel(lastTag, NOTIFICATION_ID);
        if (lastSecondTag != null) nm.cancel(lastSecondTag, NOTIFICATION_ID + 1);
        lastTag = null;
        lastSecondTag = null;
    }
}
