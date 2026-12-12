package com.mdmesh.notificationrules;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.Vibrator;
import org.json.JSONObject;

/** Owns the single rule signal shared by notification actions and the in-app stop button. */
final class ActiveSignalController {
    private static ActiveSignalController instance;

    static synchronized ActiveSignalController get(Context context) {
        if (instance == null) instance = new ActiveSignalController(context.getApplicationContext());
        return instance;
    }

    private final Context context;
    private final SoundPlayer soundPlayer;
    private final Vibrator vibrator;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable timeout = this::stop;
    private final SignalNotificationOwner notificationOwner = new SignalNotificationOwner();

    private ActiveSignalController(Context context) {
        this.context = context;
        soundPlayer = new SoundPlayer(context);
        vibrator = (Vibrator) context.getSystemService(Context.VIBRATOR_SERVICE);
    }

    synchronized void apply(JSONObject rule, boolean soundAllowed, Integer notificationId, java.util.function.Consumer<String> result) {
        stop();
        notificationOwner.set(notificationId, rule.optString("id", null));
        int duration = SignalDuration.clamp(rule.optInt("soundDuration", SignalDuration.DEFAULT_SECONDS));
        handler.postDelayed(timeout, duration * 1000L);
        if (rule.optBoolean("vibrate", true)) result.accept(VibrationAction.play(context, duration));
        if (rule.optBoolean("sound", true)) {
            if (soundAllowed) soundPlayer.play(rule, result);
            else result.accept(context.getString(R.string.sound_skipped));
        }
    }

    synchronized void stop() {
        notificationOwner.clear();
        handler.removeCallbacks(timeout);
        soundPlayer.stop();
        if (vibrator != null) vibrator.cancel();
    }

    synchronized void stopIfNotification(String tag, int id) {
        if (notificationOwner.matches(tag, id)) stop();
    }

    synchronized void stopIfRule(String ruleId) {
        if (notificationOwner.matchesRule(ruleId)) stop();
    }

    static void stop(Context context) { get(context).stop(); }
}
