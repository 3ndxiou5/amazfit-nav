package com.fathahnoor.amazfitnav;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.media.AudioAttributes;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;

/** Re-emits Maps navigation as an ordinary notification. */
public final class Republisher {

    public static final int NOTIFICATION_ID = 1001;
    public static final String NOTIFICATION_TAG = "nav";

    static final String CHANNEL_RIDE = "nav_ride_v3";
    static final long[] BUZZ = {0, 300, 150, 300};
    static final String CHANNEL_LOUD = "nav_loud";

    private static String lastTag = null;
    private static int seq = 0;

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
        int style = NavState.notificationStyle;
        String glyph = kind.glyphFor(style);
        String road = shortRoad(info.instruction, kind);
        String destText = (style == NavState.STYLE_BASIC || style == NavState.STYLE_ASCII_1 || style == NavState.STYLE_ASCII_3)
                ? "Tujuan" : "destination";

        String title;
        String body;

        if (style == NavState.STYLE_ASCII_3) {
            // Judul pakai arah singkat + jarak, ASCII 3 baris ditaruh di body di atas nama jalan
            title = info.distance.isEmpty()
                    ? kind.basicGlyph
                    : kind.basicGlyph + " " + info.distance;
            body = glyph + "\n" + ((kind == Maneuver.Kind.ARRIVE) ? destText : road);
        } else {
            if (info.distance.isEmpty()) {
                title = (style == NavState.STYLE_BASIC || style == NavState.STYLE_ASCII_1)
                        ? glyph
                        : (glyph + " " + kind.label);
            } else {
                title = glyph + " " + info.distance;
            }
            body = (kind == Maneuver.Kind.ARRIVE) ? destText : road;
        }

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

        String tag = "nav-" + (++seq);
        if (probe) {
            nm.notify("probe-" + seq, NOTIFICATION_ID + 7, b.build());
            if (alert) buzz(ctx);
            NavState.published++;
            NavState.lastEvent = "probe #" + NavState.published;
            return;
        }
        nm.notify(tag, NOTIFICATION_ID, b.build());
        if (lastTag != null && !lastTag.equals(tag)) {
            nm.cancel(lastTag, NOTIFICATION_ID);
        }
        lastTag = tag;

        if (alert) buzz(ctx);
        NavState.published++;
        NavState.lastEvent = "published #" + NavState.published + (alert ? " (alert)" : "");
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
        String lower = s.toLowerCase(java.util.Locale.ROOT);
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
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        if (nm == null) return;
        nm.cancel(NOTIFICATION_TAG, NOTIFICATION_ID);
        if (lastTag != null) nm.cancel(lastTag, NOTIFICATION_ID);
        lastTag = null;
    }
}
