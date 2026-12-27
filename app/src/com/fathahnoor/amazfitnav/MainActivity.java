package com.fathahnoor.amazfitnav;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Diagnostics + switches. No external dependencies: builds fully offline. */
public class MainActivity extends Activity {

    private static final String SPLASH_TEXT = "original code : fathahnoor, mod : sekenmen";
    private static final String PROMO_URL = "https://s.shopee.co.id/1BOtoX5t5P";
    private static final int MAX_CLIPBOARD_CHARS = 60_000;
    private static boolean splashShown = false;

    private boolean darkMode = false;
    private TextView status;
    private TextView dump;
    private View mainMenuView;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            if (status != null) render();
            ui.postDelayed(this, 700);
        }
    };

    private boolean isSystemDarkMode() {
        int nightMode = getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK;
        return nightMode == Configuration.UI_MODE_NIGHT_YES;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        darkMode = isSystemDarkMode();
        setTheme(darkMode
                ? android.R.style.Theme_DeviceDefault_NoActionBar
                : android.R.style.Theme_DeviceDefault_Light_NoActionBar);
        super.onCreate(savedInstanceState);

        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 42);
        }
        NavState.ensureLoaded(this);
        Republisher.ensureChannels(this);

        if (handleReplay(getIntent())) {
            return;
        }

        mainMenuView = buildMainMenu();

        if (!splashShown) {
            splashShown = true;
            showSplashScreen();
        } else {
            setContentView(mainMenuView);
        }
    }

    private void showSplashScreen() {
        float density = getResources().getDisplayMetrics().density;
        LinearLayout splash = new LinearLayout(this);
        splash.setOrientation(LinearLayout.VERTICAL);
        splash.setGravity(Gravity.CENTER);
        splash.setBackgroundColor(darkMode ? 0xFF121212 : Color.WHITE);
        int pad = Math.round(24 * density);
        splash.setPadding(pad, pad, pad, pad);

        ImageView icon = new ImageView(this);
        icon.setImageResource(R.drawable.ic_app);
        int iconSize = Math.round(120 * density);
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(iconSize, iconSize);
        iconLp.bottomMargin = Math.round(20 * density);
        icon.setLayoutParams(iconLp);
        splash.addView(icon);

        TextView credit = new TextView(this);
        credit.setTextSize(14f);
        credit.setTextColor(darkMode ? 0xFFE0E0E0 : Color.DKGRAY);
        credit.setTypeface(Typeface.MONOSPACE);
        credit.setGravity(Gravity.CENTER);
        splash.addView(credit);

        setContentView(splash);

        final int[] idx = {0};
        final Runnable typer = new Runnable() {
            @Override public void run() {
                if (isFinishing() || isDestroyed()) return;
                if (idx[0] <= SPLASH_TEXT.length()) {
                    String cursor = (idx[0] < SPLASH_TEXT.length()) ? "_" : "";
                    credit.setText(SPLASH_TEXT.substring(0, idx[0]) + cursor);
                    idx[0]++;
                    ui.postDelayed(this, 55L);
                } else {
                    ui.postDelayed(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        setContentView(mainMenuView);
                        render();
                        openPromoLink();
                    }, 700L);
                }
            }
        };
        ui.postDelayed(typer, 250L);
    }

    private void openPromoLink() {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(PROMO_URL));
            startActivity(intent);
        } catch (Throwable ignored) {
        }
    }

    private View buildMainMenu() {
        float density = getResources().getDisplayMetrics().density;
        int pad = Math.round(12 * density);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(darkMode ? 0xFF121212 : Color.WHITE);
        scroll.setClipToPadding(false);
        scroll.setOnApplyWindowInsetsListener((v, insets) -> {
            int top, bottom, left, right;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets sys = insets.getInsets(
                        android.view.WindowInsets.Type.systemBars());
                top = sys.top;
                bottom = sys.bottom;
                left = sys.left;
                right = sys.right;
            } else {
                top = insets.getSystemWindowInsetTop();
                bottom = insets.getSystemWindowInsetBottom();
                left = insets.getSystemWindowInsetLeft();
                right = insets.getSystemWindowInsetRight();
            }
            v.setPadding(left, top, right, bottom);
            return insets;
        });

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);
        scroll.addView(root);

        root.addView(heading("Watch Maps"));
        root.addView(caption("Mirrors Google Maps turn-by-turn to your smartwatch."));

        status = new TextView(this);
        status.setTextSize(12.5f);
        status.setTextColor(darkMode ? 0xFFE0E0E0 : 0xFF222222);
        status.setPadding(0, Math.round(8 * density), 0, Math.round(10 * density));
        root.addView(status);

        // Baris 1 (3 kolom)
        root.addView(buttonRow(
                gridButton("1. Access\nNotif", v -> {
                    startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
                    NavState.lastEvent = "opened notification-access settings";
                }),
                gridButton("2. Send\nProbe", v -> {
                    NavListenerService.probe(this, "Turn right onto Jl. Sudirman", "200m");
                    NavState.lastEvent = "probe posted";
                }),
                gridButton("2b. Cycle\nArrows", v -> {
                    demoArrows();
                    NavState.lastEvent = "cycling maneuver arrows on the watch";
                })
        ));

        // Baris 2 (3 kolom)
        root.addView(buttonRow(
                gridButton("3. Media\nBridge", v -> {
                    NavState.mediaBridgeOn = !NavState.mediaBridgeOn;
                    if (!NavState.mediaBridgeOn) MediaBridge.stop();
                    NavState.lastEvent = "media bridge " + (NavState.mediaBridgeOn ? "on" : "off");
                }),
                gridButton("4. Phone\nSound", v ->
                        NavState.loudChannel = !NavState.loudChannel),
                gridButton("5. Clear\nNotif", v -> {
                    Republisher.cancel(this);
                    NavState.lastEvent = "mirrored notification cleared";
                })
        ));

        // Baris 3 (3 kolom)
        root.addView(buttonRow(
                gridButton("6. Test\n3s Delay", v -> {
                    for (int s = 3; s >= 1; s--) {
                        final int left = s;
                        ui.postDelayed(() -> Toast
                                .makeText(this, "Notification in " + left + "...", Toast.LENGTH_SHORT)
                                .show(), (3 - s) * 1000L);
                    }
                    ui.postDelayed(() -> NavListenerService.probe(this,
                            "Turn right onto Jl. Sudirman", "200m"), 3000L);
                    NavState.lastEvent = "3s warning test fired";
                }),
                gridButton("7. Test\nStyle", v -> showTestStyleDialog()),
                gridButton("8. Style\nSettings", v -> showSelectStyleDialog())
        ));

        // Baris 4 (3 kolom): Export, Copy & Clear rawDump log
        root.addView(buttonRow(
                gridButton("9. Export\nLog", v -> exportRawLog()),
                gridButton("10. Copy\nLog", v -> copyRawLog()),
                gridButton("11. Clear\nLog", v -> confirmClearLog())
        ));

        dump = new TextView(this);
        dump.setTextSize(10.5f);
        dump.setTextColor(darkMode ? 0xFF9E9E9E : Color.DKGRAY);
        dump.setPadding(0, pad, 0, 0);
        root.addView(dump);

        return scroll;
    }

    private void exportRawLog() {
        new Thread(() -> {
            String content = NavState.readAllLogs(this);
            if (content.trim().isEmpty()) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    Toast.makeText(this, "Belum ada rawDump yang terekam", Toast.LENGTH_SHORT).show();
                });
                return;
            }

            String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
            String fileName = "watchmaps_rawdump_" + stamp + ".txt";
            String savedLocation;
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ContentValues values = new ContentValues();
                    values.put(MediaStore.Downloads.DISPLAY_NAME, fileName);
                    values.put(MediaStore.Downloads.MIME_TYPE, "text/plain");
                    values.put(MediaStore.Downloads.RELATIVE_PATH,
                            Environment.DIRECTORY_DOWNLOADS + "/WatchMaps");
                    Uri uri = getContentResolver().insert(
                            MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                    if (uri == null) {
                        throw new Exception("Gagal membuat file di Downloads");
                    }
                    try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                        if (os == null) throw new Exception("OutputStream tidak tersedia");
                        os.write(content.getBytes(StandardCharsets.UTF_8));
                    }
                    savedLocation = "Downloads/WatchMaps/" + fileName;
                } else {
                    File base = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                    File dir = new File(base, "WatchMaps");
                    if (!dir.exists()) dir.mkdirs();
                    File outFile = new File(dir, fileName);
                    try (FileOutputStream fos = new FileOutputStream(outFile)) {
                        fos.write(content.getBytes(StandardCharsets.UTF_8));
                    }
                    savedLocation = outFile.getAbsolutePath();
                }

                final String finalPath = savedLocation;
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    NavState.lastEvent = "log saved: " + fileName;
                    Toast.makeText(this, "Tersimpan di " + finalPath, Toast.LENGTH_LONG).show();
                    render();
                });
            } catch (Throwable t) {
                final String err = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    NavState.lastEvent = "export log failed: " + err;
                    Toast.makeText(this, "Gagal simpan log: " + err, Toast.LENGTH_LONG).show();
                    render();
                });
            }
        }).start();
    }

    private void copyRawLog() {
        new Thread(() -> {
            String content = NavState.readAllLogs(this);
            if (content.trim().isEmpty()) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    Toast.makeText(this, "Belum ada rawDump yang terekam", Toast.LENGTH_SHORT).show();
                });
                return;
            }
            boolean trimmed = false;
            String clipText = content;
            if (clipText.length() > MAX_CLIPBOARD_CHARS) {
                clipText = "...[dipotong, menampilkan bagian terbaru]...\n"
                        + clipText.substring(clipText.length() - MAX_CLIPBOARD_CHARS);
                trimmed = true;
            }
            final String finalText = clipText;
            final boolean wasTrimmed = trimmed;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                try {
                    ClipboardManager cm = getSystemService(ClipboardManager.class);
                    if (cm == null) throw new Exception("ClipboardManager kosong");
                    cm.setPrimaryClip(ClipData.newPlainText("WatchMaps rawDump", finalText));
                    NavState.lastEvent = "log copied (" + finalText.length() + " chars)";
                    Toast.makeText(this,
                            wasTrimmed ? "Log terbaru disalin (sebagian dipotong)" : "Log disalin ke clipboard",
                            Toast.LENGTH_SHORT).show();
                    render();
                } catch (Throwable t) {
                    Toast.makeText(this, "Gagal menyalin log", Toast.LENGTH_SHORT).show();
                }
            });
        }).start();
    }

    private void confirmClearLog() {
        new AlertDialog.Builder(this)
                .setTitle("Hapus riwayat rawDump?")
                .setMessage("Semua catatan rawDump yang tersimpan di aplikasi akan dihapus.")
                .setPositiveButton("Hapus", (d, w) -> {
                    NavState.clearLogs(this);
                    NavState.lastEvent = "rawDump log cleared";
                    Toast.makeText(this, "Log dihapus", Toast.LENGTH_SHORT).show();
                    render();
                })
                .setNegativeButton("Batal", null)
                .show();
    }

    private LinearLayout buttonRow(Button b1, Button b2, Button b3) {
        float density = getResources().getDisplayMetrics().density;
        int gap = Math.round(6 * density);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = gap;
        row.setLayoutParams(rowLp);

        Button[] cols = {b1, b2, b3};
        for (int i = 0; i < cols.length; i++) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            if (i > 0) lp.leftMargin = gap;
            cols[i].setLayoutParams(lp);
            row.addView(cols[i]);
        }
        return row;
    }

    private Button gridButton(String text, View.OnClickListener l) {
        float density = getResources().getDisplayMetrics().density;
        int padH = Math.round(4 * density);
        int padV = Math.round(10 * density);

        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(12f);
        b.setGravity(Gravity.CENTER);
        b.setPadding(padH, padV, padH, padV);
        b.setMinHeight(Math.round(52 * density));
        b.setMinimumHeight(Math.round(52 * density));
        b.setOnClickListener(l);
        return b;
    }

    private void showTestStyleDialog() {
        String[] options = {
                "a. Tes Basic (huruf saja)",
                "b. Tes ASCII 1 baris (===>, <===)",
                "c. Tes Arrow Unicode (panah biasa)",
                "d. Tes Redmi Watch 3 (\u2191 \u2190 \u2192 \u2193 \u25b2)",
                "e. Tes Arrow & Emoji (+ warna)",
                "f. Tes Progress Bar & Dot-Matrix",
                "g. Tes Dot-Matrix (Panah 5 Baris)"
        };
        new AlertDialog.Builder(this)
                .setTitle("Test notification style")
                .setItems(options, (dialog, which) -> {
                    Toast.makeText(this, "Mengirim tes dalam 3 detik...", Toast.LENGTH_SHORT).show();
                    if (which == 0) {
                        ui.postDelayed(() -> Republisher.publishRaw(this,
                                "Tes Tipe A (Basic)",
                                "ID: LURUS KIRI KANAN PUTAR SAMPAI\nEN: STRAIGHT LEFT RIGHT U-TURN ARRIVED"),
                                3000L);
                        NavState.lastEvent = "test Tipe A fired";
                    } else if (which == 1) {
                        ui.postDelayed(() -> Republisher.publishRaw(this,
                                "Tes Tipe B (ASCII 1 Baris)",
                                "A: ^^^ <=== ===>\nB: <\\\\ //>\nC: <--U ( O ) [FINISH]"),
                                3000L);
                        NavState.lastEvent = "test Tipe B fired";
                    } else if (which == 2) {
                        ui.postDelayed(() -> Republisher.publishRaw(this,
                                "Tes Tipe C (Arrow Unicode)",
                                "A: \u2190 \u2192 \u2191 \u2193 B: \u2197 \u2196 \u2198 \u2199 C: \u21b0 \u21b1 \u21aa \u21a9 D: \u2b06 \u2b05 \u27a1 E: \u25c0 \u25b6 \u25b2 \u25bc"),
                                3000L);
                        NavState.lastEvent = "test Tipe C fired";
                    } else if (which == 3) {
                        ui.postDelayed(() -> Republisher.publishRaw(this,
                                "Tes Redmi Watch 3",
                                "A: \u2191 \u2190 \u2192 \u2193\nB: \u2191\u2190 \u2191\u2192\nC: (O) \u25b2"),
                                3000L);
                        NavState.lastEvent = "test Redmi Watch 3 fired";
                    } else if (which == 4) {
                        ui.postDelayed(() -> Republisher.publishRaw(this,
                                "Tes Tipe E (Arrow & Emoji)",
                                "A: \u2190 \u2192 \u2191 \u2193 D: \u2b06 \u2b05 \u27a1\n"
                                        + "Emoji: \u27a1\ufe0f \u2b05\ufe0f \u2b06\ufe0f \u2197\ufe0f \u21a9\ufe0f \ud83d\udd04 \ud83c\udfc1\n"
                                        + "Warna: \ud83d\udfe2 \ud83d\udfe9 \u2705 \ud83d\udfe5 \ud83d\udfe1"),
                                3000L);
                        NavState.lastEvent = "test Tipe E fired";
                    } else if (which == 5) {
                        ui.postDelayed(() -> Republisher.publishRaw(this,
                                "Tes Bar & Dot",
                                "A: \u2588\u2588\u2588\u2591\u2591\u2591 \u2593\u2592\n"
                                        + "B: \u25a0\u25a0\u25a0\u25a1\u25a1 \u25aa\u25ab\n"
                                        + "C: \u25cf\u25cf\u25cf\u25cb\u25cb \u2022\u00b7\n"
                                        + "D: \u2501\u2501\u2501\u2500\u2500\u2500 \u2550\u2550\n"
                                        + "E: \u28ff\u28f7\u2807\n"
                                        + "F: [====----]"),
                                3000L);
                        NavState.lastEvent = "test Bar & Dot fired";
                    } else {
                        ui.postDelayed(() -> Republisher.publishRaw(this,
                                "\u2192 200m (Dot-Matrix)",
                                Maneuver.Kind.RIGHT.dotMatrixArt + "\n\u25cf\u25cf\u25cf\u25cb\u25cb\u25cb Sudirman"),
                                3000L);
                        NavState.lastEvent = "test Dot-Matrix fired";
                    }
                })
                .setNegativeButton("Batal", null)
                .show();
    }

    private void showSelectStyleDialog() {
        String[] options = {
                "Tipe A: Basic (LURUS / STRAIGHT)",
                "Tipe B: ASCII 1 baris (^^^, <===, ===>)",
                "Tipe C: Arrow Unicode (\u2b06 \u2b05 \u27a1 \u2b07)",
                "Tipe D: Redmi Watch 3 (\u2191 \u2190 \u2192 \u2193 \u25b2)",
                "Tipe E: Arrow & Emoji (\u2b06\ufe0f \u2b05\ufe0f \u27a1\ufe0f \u21a9\ufe0f \ud83c\udfc1)",
                "Tipe F: Dot-Matrix (Panah Titik Multi-Baris)"
        };

        float density = getResources().getDisplayMetrics().density;
        int pad = Math.round(16 * density);

        ScrollView dialogScroll = new ScrollView(this);
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(pad, pad / 2, pad, 0);
        dialogScroll.addView(container);

        RadioGroup group = new RadioGroup(this);
        for (int i = 0; i < options.length; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(1000 + i);
            rb.setText(options[i]);
            rb.setPadding(Math.round(6 * density), Math.round(8 * density), 0, Math.round(8 * density));
            group.addView(rb);
        }
        group.check(1000 + NavState.notificationStyle);
        container.addView(group);

        View divider = new View(this);
        divider.setBackgroundColor(darkMode ? 0xFF444444 : 0xFFCCCCCC);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Math.round(1 * density)));
        divLp.topMargin = Math.round(10 * density);
        divLp.bottomMargin = Math.round(10 * density);
        divider.setLayoutParams(divLp);
        container.addView(divider);

        CheckBox cbProgressBar = new CheckBox(this);
        cbProgressBar.setText("Tampilkan Progress Bar (\u25cf\u25cf\u25cf\u25cb\u25cb\u25cb)");
        cbProgressBar.setChecked(NavState.progressBarEnabled);
        container.addView(cbProgressBar);

        CheckBox cbDoubleRight = new CheckBox(this);
        cbDoubleRight.setText("Getar 2x untuk Kanan / Putar Balik / Bundaran (satuan meter)");
        cbDoubleRight.setChecked(NavState.doubleAlertRight);
        container.addView(cbDoubleRight);

        LinearLayout delayRow = new LinearLayout(this);
        delayRow.setOrientation(LinearLayout.HORIZONTAL);
        delayRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = Math.round(8 * density);
        delayRow.setLayoutParams(rowLp);

        TextView delayLabel = new TextView(this);
        delayLabel.setText("Jeda notif ke-2 (detik): ");
        delayLabel.setTextSize(14f);
        delayLabel.setTextColor(darkMode ? 0xFFE0E0E0 : 0xFF222222);
        delayRow.addView(delayLabel);

        EditText etDelay = new EditText(this);
        etDelay.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        etDelay.setText(formatSeconds(NavState.doubleAlertDelayMs));
        etDelay.setHint("1.8");
        etDelay.setEnabled(NavState.doubleAlertRight);
        etDelay.setLayoutParams(new LinearLayout.LayoutParams(
                Math.round(80 * density), ViewGroup.LayoutParams.WRAP_CONTENT));
        delayRow.addView(etDelay);

        container.addView(delayRow);

        cbDoubleRight.setOnCheckedChangeListener((btn, isChecked) -> etDelay.setEnabled(isChecked));

        new AlertDialog.Builder(this)
                .setTitle("Setting notification style")
                .setView(dialogScroll)
                .setPositiveButton("Simpan", (dialog, which) -> {
                    int checkedId = group.getCheckedRadioButtonId();
                    int chosenStyle = (checkedId >= 1000 && checkedId < 1000 + options.length)
                            ? (checkedId - 1000) : NavState.notificationStyle;
                    NavState.setStyle(this, chosenStyle);
                    NavState.setProgressBarEnabled(this, cbProgressBar.isChecked());
                    NavState.setDoubleAlertRight(this, cbDoubleRight.isChecked());

                    long delayMs = NavState.doubleAlertDelayMs;
                    String rawDelay = etDelay.getText().toString().trim().replace(",", ".");
                    if (!rawDelay.isEmpty()) {
                        try {
                            double sec = Double.parseDouble(rawDelay);
                            delayMs = Math.round(sec * 1000.0);
                        } catch (NumberFormatException ignored) {
                        }
                    }
                    NavState.setDoubleAlertDelayMs(this, delayMs);

                    NavState.lastEvent = "style=" + NavState.styleName()
                            + ", bar=" + (NavState.progressBarEnabled ? "ON" : "OFF")
                            + ", 2xRight=" + (NavState.doubleAlertRight
                            ? ("ON (" + formatSeconds(NavState.doubleAlertDelayMs) + "s)") : "OFF");
                    Toast.makeText(this, "Tersimpan: " + NavState.styleName(), Toast.LENGTH_SHORT).show();
                    render();
                })
                .setNegativeButton("Batal", null)
                .show();
    }

    private static String formatSeconds(long ms) {
        if (ms % 1000L == 0L) {
            return String.valueOf(ms / 1000L);
        }
        return String.format(Locale.US, "%.1f", ms / 1000.0);
    }

    private static String formatBytes(long bytes) {
        if (bytes >= 1024L) {
            return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        }
        return bytes + " B";
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleReplay(intent);
    }

    private boolean handleReplay(Intent i) {
        if (i == null) return false;
        String instruction = i.getStringExtra("replay");
        if (instruction == null) return false;
        String distance = i.getStringExtra("distance");
        NavState.loudChannel = i.getBooleanExtra("loud", false);
        android.util.Log.i("AmazfitNav", "replay: " + instruction + " / " + distance
                + " loud=" + NavState.loudChannel);
        try {
            NavListenerService.probe(this, instruction, distance == null ? "" : distance);
        } finally {
            i.removeExtra("replay");
            finish();
        }
        return true;
    }

    @Override
    protected void onResume() {
        super.onResume();
        ui.post(refresh);
    }

    @Override
    protected void onPause() {
        super.onPause();
        ui.removeCallbacks(refresh);
    }

    private void render() {
        String listener = isListenerEnabled() ? "GRANTED" : "NOT granted";
        AudioManager am = getSystemService(AudioManager.class);
        boolean music = am != null && am.isMusicActive();
        long logBytes = NavState.getLogSizeBytes(this);

        StringBuilder sb = new StringBuilder();
        sb.append("notification access : ").append(listener).append('\n');
        sb.append("listener connected  : ").append(NavState.listenerConnected).append('\n');
        sb.append("notification style  : ").append(NavState.styleName()).append('\n');
        sb.append("progress bar        : ").append(NavState.progressBarEnabled ? "ON" : "OFF").append('\n');
        sb.append("getar 2x kanan      : ").append(NavState.doubleAlertRight
                ? ("ON (" + formatSeconds(NavState.doubleAlertDelayMs) + " dtk)") : "OFF").append('\n');
        sb.append("rawdump log         : ").append(NavState.logCount)
                .append(" sesi ini (").append(formatBytes(logBytes)).append(")\n");
        sb.append("isMusicActive()     : ").append(music).append('\n');
        sb.append("media bridge        : ").append(NavState.mediaBridgeOn ? "on" : "off").append('\n');
        sb.append("phone sound         : ").append(NavState.loudChannel ? "on" : "off").append('\n');
        sb.append("published           : ").append(NavState.published).append('\n');
        sb.append("last event          : ").append(NavState.lastEvent).append('\n');
        sb.append('\n');
        sb.append("resolved kind       : ").append(orDash(NavState.resolvedKindName))
                .append(" (").append(orDash(NavState.kindSource)).append(")\n");
        sb.append("icon detect         : ").append(orDash(NavState.iconDebug)).append('\n');
        sb.append("maps instruction    : ").append(orDash(NavState.instruction)).append('\n');
        sb.append("distance            : ").append(orDash(NavState.distance)).append('\n');
        sb.append("eta                 : ").append(orDash(NavState.eta));
        status.setText(sb.toString());

        String d = NavState.rawDump;
        if (d != null && !d.isEmpty()) {
            dump.setText(d.length() > 4000 ? d.substring(0, 4000) + "\n..." : d);
        }
    }

    private void demoArrows() {
        String[][] demo = {
                {"Turn right onto Jl. Sudirman", "200 m", "right"},
                {"Turn left onto Jl. Thamrin", "150 m", "left"},
                {"Turn slightly right onto Jl. Imam Bonjol", "90 m", "slight right"},
                {"Turn slightly left onto Jl. Diponegoro", "60 m", "slight left"},
                {"Make a U-turn", "40 m", "u-turn"},
                {"At the roundabout, take the 2nd exit", "120 m", "roundabout"},
                {"Continue straight on Jl. Gatot Subroto", "800 m", "straight"},
                {"You have arrived at your destination", "", "arrive"},
        };
        for (int i = 0; i < demo.length; i++) {
            final String instruction = demo[i][0];
            final String distance = demo[i][1];
            ui.postDelayed(() -> NavListenerService.probe(this, instruction, distance),
                    i * 12_000L);
        }
    }

    private static String orDash(String s) {
        return s == null || s.isEmpty() ? "\u2014" : s;
    }

    private boolean isListenerEnabled() {
        String flat = Settings.Secure.getString(getContentResolver(),
                "enabled_notification_listeners");
        return flat != null && flat.contains(getPackageName());
    }

    private TextView heading(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(20f);
        tv.setTextColor(darkMode ? Color.WHITE : 0xFF111111);
        tv.setGravity(Gravity.START);
        return tv;
    }

    private TextView caption(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(11.5f);
        tv.setTextColor(darkMode ? 0xFFB0B0B0 : 0xFF555555);
        return tv;
    }
}