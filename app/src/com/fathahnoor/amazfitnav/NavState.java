package com.fathahnoor.amazfitnav;

import android.content.Context;
import android.content.SharedPreferences;

/** Shared, lock-free snapshot of what the bridge is seeing and doing. */
public final class NavState {
    public static final int STYLE_BASIC      = 0; // Tipe A: Huruf saja (auto ID/EN)
    public static final int STYLE_ASCII_1    = 1; // Tipe B: ASCII 1 baris
    public static final int STYLE_ARROW      = 2; // Tipe C: Panah Unicode asli
    public static final int STYLE_REDMI      = 3; // Tipe D: Redmi Watch 3 (Grup A fix)
    public static final int STYLE_EMOJI      = 4; // Tipe E: Panah & Emoji
    public static final int STYLE_DOT_MATRIX = 5; // Tipe F: Dot-Matrix multi-baris

    public static final long DEFAULT_DOUBLE_DELAY_MS = 1_800L;

    private static final String PREFS = "amazfitnav_prefs";
    private static final String KEY_STYLE = "notification_style";
    private static final String KEY_DOUBLE_RIGHT = "double_alert_right";
    private static final String KEY_DOUBLE_DELAY_MS = "double_alert_delay_ms";
    private static final String KEY_PROGRESS_BAR = "progress_bar_enabled";
    private static volatile boolean loaded = false;

    public static volatile boolean listenerConnected = false;
    public static volatile String instruction = "";
    public static volatile String distance = "";
    public static volatile String eta = "";
    public static volatile String rawDump = "";
    public static volatile long lastUpdate = 0L;
    public static volatile int published = 0;
    public static volatile String lastEvent = "(idle)";
    public static volatile boolean mediaBridgeOn = false;
    public static volatile boolean loudChannel = false;
    public static volatile int notificationStyle = STYLE_REDMI;
    public static volatile boolean doubleAlertRight = true;
    public static volatile long doubleAlertDelayMs = DEFAULT_DOUBLE_DELAY_MS;
    public static volatile boolean progressBarEnabled = true;

    private NavState() {}

    public static void ensureLoaded(Context ctx) {
        if (loaded || ctx == null) return;
        SharedPreferences sp = ctx.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        notificationStyle = sp.getInt(KEY_STYLE, STYLE_REDMI);
        doubleAlertRight = sp.getBoolean(KEY_DOUBLE_RIGHT, true);
        doubleAlertDelayMs = sp.getLong(KEY_DOUBLE_DELAY_MS, DEFAULT_DOUBLE_DELAY_MS);
        progressBarEnabled = sp.getBoolean(KEY_PROGRESS_BAR, true);
        loaded = true;
    }

    public static void setStyle(Context ctx, int style) {
        notificationStyle = style;
        loaded = true;
        if (ctx != null) {
            ctx.getApplicationContext()
                    .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .putInt(KEY_STYLE, style)
                    .apply();
        }
    }

    public static void setDoubleAlertRight(Context ctx, boolean enabled) {
        doubleAlertRight = enabled;
        loaded = true;
        if (ctx != null) {
            ctx.getApplicationContext()
                    .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean(KEY_DOUBLE_RIGHT, enabled)
                    .apply();
        }
    }

    public static void setDoubleAlertDelayMs(Context ctx, long delayMs) {
        long clamped = Math.max(500L, Math.min(30_000L, delayMs));
        doubleAlertDelayMs = clamped;
        loaded = true;
        if (ctx != null) {
            ctx.getApplicationContext()
                    .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .putLong(KEY_DOUBLE_DELAY_MS, clamped)
                    .apply();
        }
    }

    public static void setProgressBarEnabled(Context ctx, boolean enabled) {
        progressBarEnabled = enabled;
        loaded = true;
        if (ctx != null) {
            ctx.getApplicationContext()
                    .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean(KEY_PROGRESS_BAR, enabled)
                    .apply();
        }
    }

    public static String styleName() {
        switch (notificationStyle) {
            case STYLE_BASIC:      return "Tipe A (Basic / Huruf)";
            case STYLE_ASCII_1:    return "Tipe B (ASCII 1 Baris)";
            case STYLE_ARROW:      return "Tipe C (Arrow Unicode)";
            case STYLE_REDMI:      return "Tipe D (Redmi Watch 3)";
            case STYLE_EMOJI:      return "Tipe E (Arrow & Emoji)";
            case STYLE_DOT_MATRIX: return "Tipe F (Dot-Matrix)";
            default:               return "Tipe D (Redmi Watch 3)";
        }
    }
}
