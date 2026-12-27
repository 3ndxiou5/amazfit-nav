package com.fathahnoor.amazfitnav;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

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

    private static final String LOG_FILE = "rawdump_log.txt";
    private static final String LOG_PREV_FILE = "rawdump_log.prev.txt";
    private static final long MAX_LOG_BYTES = 256L * 1024L;
    private static final int MAX_DUMP_CHARS = 3500;
    private static final long MIN_DIST_ONLY_LOG_INTERVAL_MS = 20_000L;
    private static final Object LOG_LOCK = new Object();
    private static String lastStateSig = "";
    private static String lastDistVal = "";
    private static long lastLogTimeMs = 0L;

    public static volatile boolean listenerConnected = false;
    public static volatile String instruction = "";
    public static volatile String distance = "";
    public static volatile String eta = "";
    public static volatile String resolvedKindName = "";
    public static volatile String kindSource = "";
    public static volatile String iconDebug = "";
    public static volatile String rawDump = "";
    public static volatile long lastUpdate = 0L;
    public static volatile int published = 0;
    public static volatile int logCount = 0;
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

    /** Append a deduplicated rawDump entry to internal rotating log files. */
    public static void recordRawLog(Context ctx, String eventTag, String kindName,
                                    String sourceName, String instructionText,
                                    String distanceText, String etaText,
                                    String iconDebugText, String dumpText) {
        if (ctx == null) return;
        String ev = safe(eventTag);
        String k = safe(kindName);
        String src = safe(sourceName);
        String inst = safe(instructionText);
        String dist = safe(distanceText);
        String etaVal = safe(etaText);
        String icDbg = safe(iconDebugText);
        String dump = safe(dumpText);
        if (inst.isEmpty() && dist.isEmpty() && dump.isEmpty()) return;

        // Kelompokkan skip-throttle & skip-unchanged agar pergantian keduanya tiap detik tidak memenuhi log
        String evBucket = ("skip-throttle".equals(ev) || "skip-unchanged".equals(ev))
                ? "skip-dup" : ev;
        String keysSig = extractKeysSignature(dump);
        String stateSig = evBucket + "|" + k + "|" + src + "|" + inst + "|" + icDbg + "|" + keysSig;
        long now = System.currentTimeMillis();

        synchronized (LOG_LOCK) {
            boolean stateChanged = !stateSig.equals(lastStateSig);
            boolean forcePublish = ev.startsWith("publish");
            boolean isDupSkip = "skip-dup".equals(evBucket);
            boolean distChangedSlow = !isDupSkip && !dist.equals(lastDistVal)
                    && (now - lastLogTimeMs) >= MIN_DIST_ONLY_LOG_INTERVAL_MS;

            if (!stateChanged && !forcePublish && !distChangedSlow) {
                return;
            }
            // Abaikan skip-dup yang hanya berbeda bucket setelah publish pada belokan yang sama
            if (isDupSkip && lastStateSig.startsWith("publish|" + k + "|" + src + "|" + inst + "|" + icDbg + "|")) {
                return;
            }

            lastStateSig = stateSig;
            lastDistVal = dist;
            lastLogTimeMs = now;

            try {
                File dir = ctx.getApplicationContext().getFilesDir();
                File current = new File(dir, LOG_FILE);
                File prev = new File(dir, LOG_PREV_FILE);

                if (current.exists() && current.length() >= MAX_LOG_BYTES) {
                    if (prev.exists()) prev.delete();
                    current.renameTo(prev);
                }

                String trimmedDump = dump.length() > MAX_DUMP_CHARS
                        ? dump.substring(0, MAX_DUMP_CHARS) + "\n...(truncated)"
                        : dump;

                String ts = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                        .format(new Date(now));
                StringBuilder entry = new StringBuilder();
                entry.append("=== [").append(ts).append("] ")
                        .append("event=").append(ev)
                        .append(" | kind=").append(k)
                        .append(" (").append(src).append(')')
                        .append(" | style=").append(styleName())
                        .append(" ===\n");
                entry.append("instruction: ").append(inst).append('\n');
                entry.append("distance   : ").append(dist).append('\n');
                entry.append("eta        : ").append(etaVal).append('\n');
                entry.append("iconDebug  : ").append(icDbg.isEmpty() ? "(none)" : icDbg).append('\n');
                entry.append("rawDump    :\n");
                entry.append(trimmedDump.isEmpty() ? "(kosong)" : trimmedDump).append("\n\n");

                try (FileOutputStream fos = new FileOutputStream(current, true)) {
                    fos.write(entry.toString().getBytes(StandardCharsets.UTF_8));
                }
                logCount++;
            } catch (Throwable ignored) {
            }
        }
    }

    public static String readAllLogs(Context ctx) {
        if (ctx == null) return "";
        synchronized (LOG_LOCK) {
            File dir = ctx.getApplicationContext().getFilesDir();
            String prevText = readFileUtf8(new File(dir, LOG_PREV_FILE));
            String currText = readFileUtf8(new File(dir, LOG_FILE));
            String combined = prevText + currText;
            if (!combined.trim().isEmpty()) {
                return combined;
            }
        }
        String dump = safe(rawDump);
        String inst = safe(instruction);
        if (!dump.isEmpty() || !inst.isEmpty()) {
            String ts = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                    .format(new Date());
            return "=== [" + ts + "] snapshot memori saat ini ===\n"
                    + "kind       : " + safe(resolvedKindName) + " (" + safe(kindSource) + ")\n"
                    + "instruction: " + inst + "\n"
                    + "distance   : " + safe(distance) + "\n"
                    + "eta        : " + safe(eta) + "\n"
                    + "iconDebug  : " + safe(iconDebug) + "\n"
                    + "rawDump    :\n" + (dump.isEmpty() ? "(kosong)" : dump) + "\n";
        }
        return "";
    }

    public static void clearLogs(Context ctx) {
        if (ctx == null) return;
        synchronized (LOG_LOCK) {
            File dir = ctx.getApplicationContext().getFilesDir();
            File prev = new File(dir, LOG_PREV_FILE);
            File curr = new File(dir, LOG_FILE);
            if (prev.exists()) prev.delete();
            if (curr.exists()) curr.delete();
            lastStateSig = "";
            lastDistVal = "";
            lastLogTimeMs = 0L;
            logCount = 0;
        }
    }

    public static long getLogSizeBytes(Context ctx) {
        if (ctx == null) return 0L;
        synchronized (LOG_LOCK) {
            File dir = ctx.getApplicationContext().getFilesDir();
            File prev = new File(dir, LOG_PREV_FILE);
            File curr = new File(dir, LOG_FILE);
            long total = 0L;
            if (prev.exists()) total += prev.length();
            if (curr.exists()) total += curr.length();
            return total;
        }
    }

    private static String extractKeysSignature(String dump) {
        if (dump == null || dump.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        String[] lines = dump.split("\n");
        for (String line : lines) {
            if (line.startsWith(" ")) continue;
            int eq = line.indexOf(" = ");
            if (eq > 0) {
                String k = line.substring(0, eq).trim();
                if (!k.equals("_iconDebug") && !k.equals("_iconArt")
                        && !k.equals("_resolvedKind") && !k.equals("_kindSource")
                        && !k.equals("android.progress")) {
                    sb.append(k).append(',');
                }
            }
        }
        return sb.toString();
    }

    private static String readFileUtf8(File f) {
        if (f == null || !f.exists() || f.length() == 0L) return "";
        try (FileInputStream fis = new FileInputStream(f);
             ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = fis.read(buf)) != -1) {
                bos.write(buf, 0, n);
            }
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }
}
