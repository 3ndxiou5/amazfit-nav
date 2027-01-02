package com.fathahnoor.amazfitnav;

import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import java.util.Locale;

/**
 * Watches the notification stream for Google Maps' navigation notification and
 * republishes each new instruction as an ordinary notification (and, optionally,
 * as fake media metadata) so Mi Fitness / Zepp can push it to the watch.
 */
public class NavListenerService extends NotificationListenerService {

    private static final String TAG = "AmazfitNav";
    private static final int[] ALERT_THRESHOLDS = {150};

    private String lastTurnKey = "";
    private String lastBody = "";
    private int lastLevel = -2;
    private int lastGoodMeters = -1;

    @Override
    public void onCreate() {
        super.onCreate();
        Republisher.ensureChannels(this);
    }

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        NavState.listenerConnected = true;
        NavState.lastEvent = "listener connected";
        Log.i(TAG, "listener connected");

        try {
            StatusBarNotification[] active = getActiveNotifications();
            if (active != null) {
                for (StatusBarNotification sbn : active) {
                    if (MapsParser.isMapsNavigation(sbn)) onNotificationPosted(sbn);
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "could not read active notifications", t);
        }
    }

    @Override
    public void onListenerDisconnected() {
        super.onListenerDisconnected();
        NavState.listenerConnected = false;
        NavState.lastEvent = "listener disconnected";
        Log.w(TAG, "listener disconnected");
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (!MapsParser.isMapsNavigation(sbn)) return;

        MapsParser.NavInfo info = MapsParser.parse(this, sbn);
        Maneuver.Kind kind = info.resolvedKind();
        String turnKey = kind.name() + "|" + info.instruction;

        // Selalu perbarui snapshot terbaru agar ikon & extras selalu sinkron
        boolean dumpChanged = !turnKey.equals(lastTurnKey) || NavState.rawDump.isEmpty();
        NavState.rawDump = info.dump;
        NavState.instruction = info.instruction;
        NavState.distance = info.distance;
        NavState.eta = info.eta;
        NavState.resolvedKindName = kind.name();
        NavState.kindSource = info.kindSource;
        NavState.iconDebug = info.iconDebug;
        NavState.lastUpdate = System.currentTimeMillis();

        if (dumpChanged) {
            Log.i(TAG, "maps nav extras:\n" + info.dump);
        }

        String instLower = info.instruction.toLowerCase(Locale.ROOT);
        if (instLower.startsWith("starting") || instLower.startsWith("rerouting")) {
            NavState.recordRawLog(this, "skip-starting", kind.name(), info.kindSource,
                    info.instruction, info.distance, info.eta, info.iconDebug, info.dump);
            return;
        }
        if (kind == Maneuver.Kind.ARRIVE && !"icon".equals(info.kindSource)) {
            int rem = info.totalRemainingMeters >= 0
                    ? info.totalRemainingMeters
                    : info.distanceToTurnMeters;
            if (rem < 0 || rem > 80) {
                NavState.recordRawLog(this, "skip-arrive-far", kind.name(), info.kindSource,
                        info.instruction, info.distance, info.eta, info.iconDebug, info.dump);
                return;
            }
        }


        boolean turnChanged = !turnKey.equals(lastTurnKey);
        int meters = info.distanceToTurnMeters;

        if (!turnChanged && lastGoodMeters > 0 && meters >= 0) {
            boolean implausible = meters < lastGoodMeters / 4
                    || meters > lastGoodMeters + 150;
            if (implausible) {
                NavState.recordRawLog(this, "skip-implausible", kind.name(), info.kindSource,
                        info.instruction, info.distance, info.eta, info.iconDebug, info.dump);
                return;
            }
        }

        int level = levelFor(meters);
        boolean closer = level > lastLevel;
        boolean bodyChanged = !info.watchBody().equals(lastBody);

        boolean shouldPublish = turnChanged || closer;
        if (!shouldPublish && !bodyChanged) {
            NavState.recordRawLog(this, "skip-unchanged", kind.name(), info.kindSource,
                    info.instruction, info.distance, info.eta, info.iconDebug, info.dump);
            return;
        }

        boolean sent = Republisher.publish(this, info, true, NavState.loudChannel);
        if (NavState.mediaBridgeOn) MediaBridge.publish(this, info);

        NavState.recordRawLog(this, sent ? "publish" : "skip-throttle",
                kind.name(), info.kindSource,
                info.instruction, info.distance, info.eta, info.iconDebug, info.dump);

        Log.i(TAG, (sent ? "published" : "throttled") + ": \"" + info.oneLine()
                + "\" kind=" + kind.name() + "(" + info.kindSource + ") level="
                + lastLevel + "->" + level);
        lastTurnKey = turnKey;
        lastBody = info.watchBody();
        lastLevel = level;
        if (meters > 10) lastGoodMeters = meters;
    }

    private static int levelFor(int meters) {
        if (meters < 0) return -1;
        int level = 0;
        for (int threshold : ALERT_THRESHOLDS) {
            if (meters <= threshold) level++;
        }
        return level;
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        if (!MapsParser.isMapsNavigation(sbn)) return;
        Republisher.cancel(this);
        MediaBridge.stop();
        lastTurnKey = "";
        lastBody = "";
        lastLevel = -2;
        lastGoodMeters = -1;
        NavState.instruction = "";
        NavState.distance = "";
        NavState.eta = "";
        NavState.resolvedKindName = "";
        NavState.kindSource = "";
        NavState.iconDebug = "";
        NavState.lastEvent = "navigation ended";
        Log.i(TAG, "navigation ended, mirrored notification cleared");
    }

    public static void probe(android.content.Context ctx, String instruction, String distance) {
        MapsParser.NavInfo info = new MapsParser.NavInfo();
        info.instruction = instruction;
        info.distance = distance;
        Republisher.publish(ctx, info, true, NavState.loudChannel, true);
    }
}
