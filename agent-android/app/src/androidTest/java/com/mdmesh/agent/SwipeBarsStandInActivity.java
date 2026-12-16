package com.mdmesh.agent;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;

/**
 * Another app for KioskSwipeBarsTest to pin: full screen with the system bars hidden, as #374's reporter's app is. It
 * paints itself magenta while Android tells it the bars are hidden and green once they show, so a screenshot says
 * what the app saw. EXTRA_BEHAVIOR "default" asks for BEHAVIOR_DEFAULT (a swipe shows the bars and they stay);
 * anything else for BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE (they show over the app for a moment, and the app isn't told).
 *
 * Java, and framework APIs only (Android 11+): it runs in the test package's own process, where the agent's libraries
 * (AndroidX, the Kotlin runtime) aren't on the class path.
 */
public class SwipeBarsStandInActivity extends Activity {
    static final String EXTRA_BEHAVIOR = "behavior";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        View screen = new View(this);
        screen.setBackgroundColor(Color.MAGENTA);
        screen.setOnApplyWindowInsetsListener((view, insets) -> {
            boolean shown = insets.isVisible(WindowInsets.Type.statusBars())
                    || insets.isVisible(WindowInsets.Type.navigationBars());
            view.setBackgroundColor(shown ? Color.GREEN : Color.MAGENTA);
            return insets;
        });
        setContentView(screen);
        getWindow().setDecorFitsSystemWindows(false);
        getWindow().getAttributes().layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        hideBars(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        hideBars(intent);
    }

    private void hideBars(Intent intent) {
        WindowInsetsController bars = getWindow().getInsetsController();
        bars.setSystemBarsBehavior("default".equals(intent.getStringExtra(EXTRA_BEHAVIOR))
                ? WindowInsetsController.BEHAVIOR_DEFAULT
                : WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        bars.hide(WindowInsets.Type.systemBars());
    }
}
