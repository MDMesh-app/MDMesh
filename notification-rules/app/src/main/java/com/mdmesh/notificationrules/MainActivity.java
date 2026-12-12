package com.mdmesh.notificationrules;

import android.Manifest;
import android.app.NotificationManager;
import android.app.NotificationChannel;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.media.RingtoneManager;
import android.media.Ringtone;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.graphics.Typeface;
import android.content.res.Configuration;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.*;
import android.text.InputFilter;
import android.text.InputType;
import android.text.method.DigitsKeyListener;
import org.json.JSONArray;
import org.json.JSONObject;
import java.text.DateFormat;
import java.util.Date;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import androidx.appcompat.app.AppCompatActivity;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.textfield.MaterialAutoCompleteTextView;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import com.google.android.material.textview.MaterialTextView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

public final class MainActivity extends AppCompatActivity {
    static final String EXTRA_OPEN_RULE_ID = "rule_id";
    static final String EXTRA_STOP_SIGNAL = "stop_signal";

    private enum Screen { HOME, RULES, EVENTS, HISTORY, EDIT, TRIGGER, ACTIONS }

    private Store store;
    private LinearLayout page;
    private Uri chosenSound;
    private TextView soundLabel;
    private static final String[] MATCH_TYPES = {"contains", "exact", "starts", "ends"};
    private static final class SourceAppOption {
        final String packageName;
        final String label;
        SourceAppOption(String packageName, String label) { this.packageName = packageName; this.label = label; }
    }
    private SoundPlayer previewPlayer;
    private int BACKGROUND;
    private int INK;
    private int MUTED;
    private Screen screen = Screen.HOME;
    private JSONObject draft;
    private JSONObject originalRule;
    private JSONObject sampleEvent;
    private int ruleIndex = -1;
    private EditText draftName;
    private java.util.function.Consumer<Bundle> saveForm;
    private Bundle restoredForm;
    private boolean duplicateKeywordError;
    private LinearLayout rootContainer;
    private ScrollView pageScroll;
    private String pendingNotificationRuleId;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        BACKGROUND = colorFromAttr(com.google.android.material.R.attr.colorSurface);
        INK = colorFromAttr(com.google.android.material.R.attr.colorOnSurface);
        MUTED = colorFromAttr(com.google.android.material.R.attr.colorOnSurfaceVariant);
        getWindow().setStatusBarColor(BACKGROUND); getWindow().setNavigationBarColor(BACKGROUND);
        getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        boolean lightTheme = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) != Configuration.UI_MODE_NIGHT_YES;
        int systemUi = View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
        if (lightTheme) systemUi |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        if (Build.VERSION.SDK_INT >= 30) getWindow().setDecorFitsSystemWindows(false);
        else getWindow().getDecorView().setSystemUiVisibility(systemUi);
        if (Build.VERSION.SDK_INT >= 30) getWindow().getDecorView().setSystemUiVisibility(systemUi);
        store = new Store(this); previewPlayer = new SoundPlayer(this);
        boolean restored = restoreEditor(state);
        if (!handleNotificationIntent(getIntent()) && !restored) showHome();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (!handleNotificationIntent(intent) && homeVisible) showHome();
    }

    private boolean handleNotificationIntent(Intent intent) {
        if (intent == null) return false;
        if (!intent.hasExtra(EXTRA_OPEN_RULE_ID)) return false;
        String ruleId = intent.getStringExtra(EXTRA_OPEN_RULE_ID);
        if (intent.getBooleanExtra(EXTRA_STOP_SIGNAL, false)) NotificationMonitor.stopSignalForRule(this, ruleId);
        openRuleFromNotification(ruleId == null ? "" : ruleId);
        return true;
    }

    private void openRuleFromNotification(String ruleId) {
        if (ruleId.trim().isEmpty()) { showHome(); return; }
        if (draft != null && (hasEditorChanges() || hasPendingEditorFormChanges())) {
            pendingNotificationRuleId = ruleId;
            new MaterialAlertDialogBuilder(this).setMessage(R.string.discard_rule_confirm)
                    .setNegativeButton(R.string.continue_editing, (dialog, which) -> pendingNotificationRuleId = null)
                    .setPositiveButton(R.string.close, (dialog, which) -> {
                        previewPlayer.stop(); draft = null;
                        String requestedRuleId = pendingNotificationRuleId;
                        pendingNotificationRuleId = null;
                        openRuleById(requestedRuleId);
                    }).show();
            return;
        }
        openRuleById(ruleId);
    }

    private void openRuleById(String ruleId) {
        if (ruleId == null || !store.rulesReadable()) {
            showHome(); toast(getString(R.string.rules_unreadable)); return;
        }
        List<Rule> rules = store.readRules();
        for (int i = 0; i < rules.size(); i++) {
            Rule rule = rules.get(i);
            if (rule.id().equals(ruleId)) { editRule(rule, i, null); return; }
        }
        showHome(); toast(getString(R.string.rule_not_found));
    }
    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        if (draft == null) return;
        if (screen == Screen.EDIT && draftName != null) putDraft("name", draftName.getText().toString());
        state.putString("draft", draft.toString());
        if (originalRule != null) state.putString("originalRule", originalRule.toString());
        if (sampleEvent != null) state.putString("sampleEvent", sampleEvent.toString());
        state.putInt("ruleIndex", ruleIndex); state.putString("editorScreen", screen.name());
        if (chosenSound != null) state.putString("chosenSound", chosenSound.toString());
        if (saveForm != null) { Bundle form = new Bundle(); saveForm.accept(form); state.putBundle("editorForm", form); }
    }
    private boolean restoreEditor(Bundle state) {
        if (state == null || !state.containsKey("draft")) return false;
        try {
            draft = new JSONObject(state.getString("draft"));
            originalRule = state.containsKey("originalRule") ? new JSONObject(state.getString("originalRule")) : null;
            sampleEvent = state.containsKey("sampleEvent") ? new JSONObject(state.getString("sampleEvent")) : null;
            ruleIndex = state.getInt("ruleIndex", -1);
            String uri = state.getString("chosenSound"); chosenSound = uri == null ? null : Uri.parse(uri);
            restoredForm = state.getBundle("editorForm");
            Screen previousScreen;
            String savedScreen = state.getString("editorScreen", Screen.EDIT.name());
            try { previousScreen = savedScreen == null ? Screen.EDIT : Screen.valueOf(savedScreen); }
            catch (IllegalArgumentException e) { previousScreen = Screen.EDIT; }
            if (previousScreen == Screen.TRIGGER) showTriggerEditor();
            else if (previousScreen == Screen.ACTIONS) showActionsEditor();
            else showRuleEditor();
            return true;
        } catch (Exception e) { draft = null; return false; }
    }
    @Override protected void onStop() { previewPlayer.stop(); super.onStop(); }
    @Override protected void onResume() { super.onResume(); if (page != null && homeVisible) showHome(); }
    private boolean homeVisible;
    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private int colorFromAttr(int attr) { TypedValue value = new TypedValue(); getTheme().resolveAttribute(attr, value, true); return value.data; }
    private void layout(String title, boolean home) {
        saveForm = null;
        homeVisible = home;
        if (home) screen = Screen.HOME;
        LinearLayout root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL); root.setBackgroundColor(BACKGROUND);
        rootContainer = root;
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            int top, bottom, left, right;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets safe = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                top = safe.top; bottom = Math.max(safe.bottom, insets.getInsets(WindowInsets.Type.ime()).bottom); left = safe.left; right = safe.right;
            } else { top = insets.getSystemWindowInsetTop(); bottom = insets.getSystemWindowInsetBottom(); left = insets.getSystemWindowInsetLeft(); right = insets.getSystemWindowInsetRight(); }
            view.setPadding(left, top, right, bottom);
            return insets;
        });
        ScrollView scroll = new ScrollView(this);
        pageScroll = scroll;
        scroll.setFillViewport(true); scroll.setClipToPadding(false);
        page = new LinearLayout(this); page.setOrientation(LinearLayout.VERTICAL); page.setPadding(dp(20), dp(20), dp(20), dp(32));
        scroll.addView(page); root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1)); setContentView(root); root.requestApplyInsets();
        MaterialTextView heading = new MaterialTextView(this); heading.setText(title); heading.setTextColor(INK); heading.setTypeface(Typeface.DEFAULT, Typeface.BOLD); heading.setTextSize(26); heading.setPadding(0, dp(2), 0, dp(14)); page.addView(heading);
    }
    private void beginIndependentListScroll() {
        LinearLayout fixedContent = page;
        ScrollView fixedScroll = pageScroll;
        fixedContent.setPadding(dp(20), dp(20), dp(20), dp(8));
        fixedScroll.removeView(fixedContent);
        rootContainer.removeView(fixedScroll);

        fixedScroll.setFillViewport(false);
        fixedScroll.addView(fixedContent);
        // Keep the toolbar and controls visible even before the first height calculation runs.
        rootContainer.addView(fixedScroll, new LinearLayout.LayoutParams(-1, -2));

        ScrollView listScroll = new ScrollView(this);
        listScroll.setFillViewport(false);
        listScroll.setClipToPadding(false);
        LinearLayout listContent = new LinearLayout(this);
        listContent.setOrientation(LinearLayout.VERTICAL);
        listContent.setPadding(dp(20), dp(4), dp(20), dp(20));
        listScroll.addView(listContent);
        rootContainer.addView(listScroll, new LinearLayout.LayoutParams(-1, 0, 1));
        page = listContent;
        pageScroll = listScroll;
        Runnable resizeFixedScroll = () -> {
            int availableWidth = rootContainer.getWidth() - rootContainer.getPaddingLeft() - rootContainer.getPaddingRight();
            int availableHeight = rootContainer.getHeight() - rootContainer.getPaddingTop() - rootContainer.getPaddingBottom();
            if (availableWidth <= 0 || availableHeight <= 0) return;
            fixedContent.measure(View.MeasureSpec.makeMeasureSpec(availableWidth, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            int minimumListHeight = Math.min(dp(160), availableHeight / 3);
            int maxFixedHeight = Math.min(Math.round(availableHeight * 0.48f), availableHeight - minimumListHeight);
            int fixedHeight = Math.min(fixedContent.getMeasuredHeight(), Math.max(0, maxFixedHeight));
            LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) fixedScroll.getLayoutParams();
            if (params.height != fixedHeight) {
                params.height = fixedHeight;
                fixedScroll.setLayoutParams(params);
            }
        };
        rootContainer.addOnLayoutChangeListener((view, left, top, right, bottom,
                                                  oldLeft, oldTop, oldRight, oldBottom) -> resizeFixedScroll.run());
        fixedScroll.addOnLayoutChangeListener((view, left, top, right, bottom,
                                               oldLeft, oldTop, oldRight, oldBottom) -> resizeFixedScroll.run());
        rootContainer.post(resizeFixedScroll);
    }
    private void backNavigation(Runnable action) {
        backNavigation(action, null);
    }
    private void backNavigation(Runnable action, Runnable clearAction) {
        if (page == null || page.getChildCount() == 0) return;
        View heading = page.getChildAt(0);
        page.removeViewAt(0);
        heading.setPadding(0, 0, 0, 0);
        LinearLayout toolbar = new LinearLayout(this);
        toolbar.setOrientation(LinearLayout.HORIZONTAL); toolbar.setGravity(Gravity.CENTER_VERTICAL);
        MaterialButton back = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        back.setIconResource(R.drawable.ic_arrow_back); back.setIconSize(dp(20));
        back.setIconTint(android.content.res.ColorStateList.valueOf(INK));
        back.setIconGravity(MaterialButton.ICON_GRAVITY_TEXT_START); back.setIconPadding(0);
        back.setCornerRadius(dp(16)); back.setInsetTop(0); back.setInsetBottom(0);
        back.setContentDescription(getString(R.string.back)); back.setMinWidth(dp(48)); back.setMinHeight(dp(48));
        back.setPadding(0, 0, 0, 0);
        toolbar.addView(back, new LinearLayout.LayoutParams(dp(48), dp(48)));
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(0, -2, 1);
        titleParams.setMarginStart(dp(12));
        if (clearAction != null) titleParams.setMarginEnd(dp(8));
        toolbar.addView(heading, titleParams);
        if (clearAction != null) {
            MaterialButton clear = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
            clear.setIconResource(R.drawable.ic_delete); clear.setIconSize(dp(20));
            clear.setIconTint(android.content.res.ColorStateList.valueOf(INK));
            clear.setIconGravity(MaterialButton.ICON_GRAVITY_TEXT_START); clear.setIconPadding(0);
            clear.setCornerRadius(dp(16)); clear.setInsetTop(0); clear.setInsetBottom(0);
            clear.setContentDescription(getString(R.string.clear)); clear.setMinWidth(dp(48)); clear.setMinHeight(dp(48));
            clear.setPadding(0, 0, 0, 0);
            toolbar.addView(clear, new LinearLayout.LayoutParams(dp(48), dp(48)));
            clear.setOnClickListener(v -> clearAction.run());
        }
        page.addView(toolbar, 0); back.setOnClickListener(v -> action.run());
    }
    private TextView text(String value) { TextView t = new MaterialTextView(this); t.setText(value); t.setTextColor(MUTED); t.setTextSize(15); t.setLineSpacing(dp(3), 1); t.setPadding(0, dp(8), 0, dp(12)); page.addView(t); return t; }
    private void sectionHeading(String value) {
        MaterialTextView heading = new MaterialTextView(this);
        heading.setText(value); heading.setTextColor(INK); heading.setTextSize(18);
        heading.setTypeface(Typeface.DEFAULT, Typeface.BOLD); heading.setPadding(0, dp(18), 0, dp(4));
        if (Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        page.addView(heading);
    }
    private void button(String title, Runnable action) { button(title, action, 0); }
    private void button(String title, Runnable action, int icon) {
        boolean primary = title.equals(getString(R.string.add_rule)) || title.equals(getString(R.string.save)) || title.equals(getString(R.string.done));
        int style = primary ? com.google.android.material.R.attr.materialButtonStyle : com.google.android.material.R.attr.materialButtonOutlinedStyle;
        MaterialButton b = new MaterialButton(this, null, style); b.setText(title); b.setAllCaps(false); b.setTextSize(15);
        b.setTypeface(Typeface.DEFAULT, Typeface.BOLD); b.setGravity(Gravity.CENTER); b.setMinHeight(dp(48));
        b.setCornerRadius(dp(14)); b.setPadding(dp(12), dp(4), dp(12), dp(4));
        styleButton(b, icon);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2); p.setMargins(0, dp(2), 0, dp(4)); page.addView(b, p); b.setOnClickListener(v -> action.run());
    }
    private void buttonRow(String firstTitle, Runnable firstAction, String secondTitle, Runnable secondAction) {
        LinearLayout row = new LinearLayout(this); row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(-1, -2); rowParams.setMargins(0, dp(4), 0, dp(6));
        page.addView(row, rowParams);
        String[] titles = {firstTitle, secondTitle}; Runnable[] actions = {firstAction, secondAction};
        for (int i = 0; i < titles.length; i++) {
            MaterialButton b = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
            b.setText(titles[i]); b.setAllCaps(false); b.setTextSize(14); b.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            b.setGravity(Gravity.CENTER); b.setMinHeight(dp(48)); b.setCornerRadius(dp(14));
            b.setPadding(dp(6), dp(4), dp(6), dp(4));
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -2, 1); if (i == 0) p.setMarginEnd(dp(8));
            row.addView(b, p); final Runnable action = actions[i]; b.setOnClickListener(v -> action.run());
        }
    }
    private void styleButton(MaterialButton button, int icon) {
        if (icon == 0) return;
        button.setIconResource(icon); button.setIconSize(dp(18)); button.setIconPadding(dp(8));
        button.setIconGravity(MaterialButton.ICON_GRAVITY_TEXT_START);
        button.setIconTint(button.getTextColors());
    }
    private void card(String title, String detail, Runnable action) {
        MaterialCardView box = new MaterialCardView(this);
        box.setCardBackgroundColor(colorFromAttr(com.google.android.material.R.attr.colorSurfaceContainerLow));
        box.setStrokeColor(colorFromAttr(com.google.android.material.R.attr.colorOutlineVariant)); box.setStrokeWidth(dp(1));
        box.setClickable(action != null); box.setFocusable(action != null);
        LinearLayout content = new LinearLayout(this); content.setOrientation(LinearLayout.VERTICAL); content.setPadding(dp(16), dp(14), dp(16), dp(14));
        MaterialTextView top = new MaterialTextView(this); top.setText(title); top.setTextColor(INK); top.setTextSize(16); top.setTypeface(Typeface.DEFAULT, Typeface.BOLD); content.addView(top);
        if (detail != null && !detail.isEmpty()) { MaterialTextView sub = new MaterialTextView(this); sub.setText(detail); sub.setTextColor(MUTED); sub.setTextSize(14); sub.setPadding(0, dp(5), 0, 0); sub.setLineSpacing(dp(2), 1); content.addView(sub); }
        box.addView(content);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2); p.setMargins(0, dp(4), 0, dp(6)); page.addView(box, p);
        if (action != null) box.setOnClickListener(v -> action.run());
    }
    private void menuCard(String title, String detail, Runnable action, int iconRes, int containerAttr, int iconAttr) {
        MaterialCardView box = new MaterialCardView(this);
        box.setCardBackgroundColor(colorFromAttr(com.google.android.material.R.attr.colorSurfaceContainerLow));
        box.setStrokeColor(colorFromAttr(com.google.android.material.R.attr.colorOutlineVariant)); box.setStrokeWidth(dp(1));
        box.setClickable(action != null); box.setFocusable(action != null);
        LinearLayout row = new LinearLayout(this); row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL); row.setPadding(dp(16), dp(14), dp(16), dp(14));
        android.widget.FrameLayout marker = new android.widget.FrameLayout(this);
        marker.setBackground(makeRoundBackground(colorFromAttr(containerAttr), dp(14)));
        ImageView icon = new ImageView(this); icon.setImageResource(iconRes);
        icon.setImageTintList(android.content.res.ColorStateList.valueOf(colorFromAttr(iconAttr)));
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        android.widget.FrameLayout.LayoutParams iconParams = new android.widget.FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER);
        marker.addView(icon, iconParams);
        LinearLayout.LayoutParams markerParams = new LinearLayout.LayoutParams(dp(48), dp(48));
        markerParams.setMarginEnd(dp(16)); row.addView(marker, markerParams);
        LinearLayout labels = new LinearLayout(this); labels.setOrientation(LinearLayout.VERTICAL);
        MaterialTextView top = new MaterialTextView(this); top.setText(title); top.setTextColor(INK); top.setTextSize(16); top.setTypeface(Typeface.DEFAULT, Typeface.BOLD); labels.addView(top);
        if (detail != null && !detail.isEmpty()) { MaterialTextView sub = new MaterialTextView(this); sub.setText(detail); sub.setTextColor(MUTED); sub.setTextSize(14); sub.setPadding(0, dp(5), 0, 0); sub.setLineSpacing(dp(2), 1); labels.addView(sub); }
        row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1)); box.addView(row);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2); params.setMargins(0, dp(4), 0, dp(6)); page.addView(box, params);
        if (action != null) box.setOnClickListener(v -> action.run());
    }
    private android.graphics.drawable.GradientDrawable makeRoundBackground(int color, int radius) {
        android.graphics.drawable.GradientDrawable background = new android.graphics.drawable.GradientDrawable();
        background.setColor(color); background.setCornerRadius(radius); return background;
    }
    private void ruleCard(String title, String name, String detail, String ruleId, String keyword,
                          boolean enabled, Runnable action) {
        MaterialCardView box = new MaterialCardView(this);
        box.setCardBackgroundColor(colorFromAttr(com.google.android.material.R.attr.colorSurfaceContainerLow));
        box.setStrokeColor(colorFromAttr(com.google.android.material.R.attr.colorOutlineVariant)); box.setStrokeWidth(dp(1));
        box.setClickable(true); box.setFocusable(true);
        LinearLayout row = new LinearLayout(this); row.setOrientation(LinearLayout.HORIZONTAL);
        View marker = new View(this);
        marker.setBackground(ruleMarkerBackground(enabled));
        LinearLayout.LayoutParams markerParams = new LinearLayout.LayoutParams(dp(4), dp(48));
        markerParams.setMarginEnd(dp(12)); row.addView(marker, markerParams);
        LinearLayout labels = new LinearLayout(this); labels.setOrientation(LinearLayout.VERTICAL);
        LinearLayout header = new LinearLayout(this); header.setOrientation(LinearLayout.HORIZONTAL); header.setGravity(Gravity.CENTER_VERTICAL);
        MaterialTextView top = new MaterialTextView(this); top.setText(title); top.setTextColor(INK); top.setTextSize(16); top.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        header.addView(top, new LinearLayout.LayoutParams(0, -2, 1));
        MaterialSwitch enabledSwitch = new MaterialSwitch(this); enabledSwitch.setChecked(enabled); enabledSwitch.setMinHeight(dp(48));
        enabledSwitch.setContentDescription(getString(R.string.rule_toggle_accessibility, name));
        header.addView(enabledSwitch, new LinearLayout.LayoutParams(-2, dp(48)));
        ImageButton more = new ImageButton(this); more.setImageResource(R.drawable.ic_more_vert);
        more.setImageTintList(android.content.res.ColorStateList.valueOf(MUTED));
        more.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(colorFromAttr(android.R.attr.colorControlHighlight)),
                null, makeRoundBackground(android.graphics.Color.WHITE, dp(24))));
        more.setContentDescription(getString(R.string.rule_more_actions, name));
        more.setMinimumWidth(dp(48)); more.setMinimumHeight(dp(48)); more.setPadding(dp(12), dp(12), dp(12), dp(12));
        more.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        header.addView(more, new LinearLayout.LayoutParams(dp(48), dp(48)));
        labels.addView(header);
        if (detail != null && !detail.isEmpty()) { MaterialTextView sub = new MaterialTextView(this); sub.setText(detail); sub.setTextColor(MUTED); sub.setTextSize(14); sub.setPadding(0, dp(5), 0, 0); sub.setLineSpacing(dp(2), 1); labels.addView(sub); }
        row.setPadding(dp(12), dp(14), dp(16), dp(14)); row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1)); box.addView(row);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2); params.setMargins(0, dp(4), 0, dp(6)); page.addView(box, params);
        box.setOnClickListener(v -> action.run());
        more.setOnClickListener(v -> showRuleCardMenu(more, ruleId, name, keyword));
        enabledSwitch.setOnCheckedChangeListener((button, checked) ->
                updateRuleEnabled(enabledSwitch, marker, ruleId, name, keyword, checked));
    }
    private void updateRuleEnabled(MaterialSwitch enabledSwitch, View marker, String ruleId,
                                   String name, String keyword, boolean enabled) {
        try {
            if (!store.setRuleEnabled(ruleId, name, keyword, enabled)) {
                showRules(); toast(getString(R.string.rule_not_found)); return;
            }
            marker.setBackground(ruleMarkerBackground(enabled));
        } catch (IllegalStateException e) {
            enabledSwitch.setOnCheckedChangeListener(null); enabledSwitch.setChecked(!enabled);
            enabledSwitch.setOnCheckedChangeListener((button, checked) ->
                    updateRuleEnabled(enabledSwitch, marker, ruleId, name, keyword, checked));
            toast(getString(R.string.rules_unreadable));
        }
    }
    private android.graphics.drawable.Drawable ruleMarkerBackground(boolean enabled) {
        return makeRoundBackground(colorFromAttr(enabled
                ? com.google.android.material.R.attr.colorPrimaryContainer
                : com.google.android.material.R.attr.colorOutline), dp(2));
    }
    private void showRuleCardMenu(View anchor, String ruleId, String name, String keyword) {
        android.widget.PopupMenu menu = new android.widget.PopupMenu(this, anchor);
        menu.getMenu().add(R.string.delete_rule).setOnMenuItemClickListener(item -> {
            confirmDeleteRule(ruleId, name, keyword); return true;
        });
        menu.show();
    }
    private EditText input(LinearLayout parent, String hint, String value, int maxLength) {
        return input(parent, hint, value, maxLength, true, R.string.input_limit_reached, true);
    }
    private EditText input(LinearLayout parent, String hint, String value, int maxLength, boolean singleLine) {
        return input(parent, hint, value, maxLength, singleLine, R.string.input_limit_reached, true);
    }
    private EditText input(LinearLayout parent, String hint, String value, int maxLength,
                           boolean singleLine, int limitError) {
        return input(parent, hint, value, maxLength, singleLine, limitError, true);
    }
    private EditText input(LinearLayout parent, String hint, String value, int maxLength,
                           boolean singleLine, int limitError, boolean showCharacterCount) {
        TextInputLayout field = new TextInputLayout(this);
        field.setHint(hint);
        if (showCharacterCount) field.setHelperText(getString(R.string.character_count, 0, maxLength));
        TextInputEditText editText = new TextInputEditText(field.getContext());
        editText.setTag(field);
        editText.setSingleLine(singleLine);
        if (!singleLine) {
            editText.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
            editText.setMinLines(2);
            editText.setMaxLines(3);
            editText.setGravity(Gravity.TOP | Gravity.START);
        }
        editText.setFilters(new InputFilter[]{codePointLimit(maxLength, field, limitError)});
        editText.setText(value);
        if (showCharacterCount) field.setHelperText(getString(R.string.character_count,
                value.codePointCount(0, value.length()), maxLength));
        editText.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (showCharacterCount) field.setHelperText(getString(R.string.character_count,
                        Character.codePointCount(s, 0, s.length()), maxLength));
                if (field.getError() != null) field.setError(null);
            }
            @Override public void afterTextChanged(android.text.Editable s) { }
        });
        field.addView(editText, new TextInputLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2); params.setMargins(0, dp(6), 0, dp(4));
        parent.addView(field, params);
        return editText;
    }
    private EditText numericInput(LinearLayout parent, String hint, String value, int maxLength) {
        EditText field = input(parent, hint, value, maxLength, true,
                R.string.input_limit_reached, false);
        field.setInputType(InputType.TYPE_CLASS_NUMBER);
        field.setKeyListener(DigitsKeyListener.getInstance("0123456789"));
        return field;
    }
    private void setInputError(EditText field, CharSequence error) {
        Object tag = field.getTag();
        if (tag instanceof TextInputLayout) ((TextInputLayout) tag).setError(error);
    }
    private InputFilter codePointLimit(int maxLength, TextInputLayout field, int errorResource) {
        return (source, start, end, dest, dstart, dend) -> {
            int prefix = Character.codePointCount(dest, 0, dstart);
            int suffix = Character.codePointCount(dest, dend, dest.length());
            int allowed = maxLength - prefix - suffix;
            int inserted = Character.codePointCount(source, start, end);
            if (inserted <= allowed) return null;
            field.setError(getString(errorResource, maxLength));
            return "";
        };
    }
    private MaterialAutoCompleteTextView styledDropdown(LinearLayout parent, String hint, String[] options) {
        TextInputLayout container = new TextInputLayout(this, null,
                com.google.android.material.R.attr.textInputOutlinedExposedDropdownMenuStyle);
        container.setHint(hint);
        container.setEndIconMode(TextInputLayout.END_ICON_DROPDOWN_MENU);
        MaterialAutoCompleteTextView menu = new MaterialAutoCompleteTextView(container.getContext());
        menu.setInputType(InputType.TYPE_NULL);
        menu.setSimpleItems(options);
        if (options.length > 0) menu.setText(options[0], false);
        container.addView(menu, new TextInputLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.setMargins(0, dp(6), 0, dp(4)); parent.addView(container, params);
        return menu;
    }
    private int selectedIndex(MaterialAutoCompleteTextView menu, String[] options) {
        String selected = menu.getText().toString();
        for (int i = 0; i < options.length; i++) if (options[i].equals(selected)) return i;
        return 0;
    }
    private int[] cooldownValues() {
        int count = RuleLimits.MAX_COOLDOWN_SECONDS / RuleLimits.COOLDOWN_STEP_SECONDS + 1;
        int[] values = new int[count];
        for (int i = 0; i < count; i++) values[i] = i * RuleLimits.COOLDOWN_STEP_SECONDS;
        return values;
    }
    private String[] cooldownLabels(int[] values) {
        String[] labels = new String[values.length];
        for (int i = 0; i < values.length; i++) {
            labels[i] = values[i] == 0 ? getString(R.string.cooldown_no_delay)
                    : getString(R.string.cooldown_value, values[i]);
        }
        return labels;
    }
    private int cooldownIndex(int[] values, int seconds) {
        for (int i = 0; i < values.length; i++) if (values[i] == seconds) return i;
        return 0;
    }
    private int restoredCooldown(String value, int fallback) {
        try {
            int seconds = Integer.parseInt(value);
            return RuleLimits.isValidCooldown(seconds) ? seconds : fallback;
        } catch (NumberFormatException e) { return fallback; }
    }
    private void select(MaterialAutoCompleteTextView menu, String[] options, int index) {
        menu.setText(options[Math.max(0, Math.min(options.length - 1, index))], false);
    }
    private List<SourceAppOption> sourceAppOptions(String selectedPackage) {
        PackageManager manager = getPackageManager();
        Intent launcherIntent = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        Map<String, String> labelsByPackage = new HashMap<>();
        for (ResolveInfo result : manager.queryIntentActivities(launcherIntent, 0)) {
            if (result.activityInfo == null) continue;
            String packageName = result.activityInfo.packageName;
            if (packageName == null || packageName.equals(getPackageName()) || labelsByPackage.containsKey(packageName)) continue;
            String label;
            try { label = manager.getApplicationLabel(manager.getApplicationInfo(packageName, 0)).toString().trim(); }
            catch (PackageManager.NameNotFoundException | RuntimeException e) { label = ""; }
            labelsByPackage.put(packageName, label.isEmpty() ? packageName : label);
        }
        List<SourceAppOption> installed = new ArrayList<>();
        for (Map.Entry<String, String> app : labelsByPackage.entrySet())
            installed.add(new SourceAppOption(app.getKey(), app.getValue()));
        Collections.sort(installed, Comparator.comparing((SourceAppOption app) -> app.label, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(app -> app.packageName));

        Map<String, Integer> labelCounts = new HashMap<>();
        for (SourceAppOption app : installed) {
            String key = app.label.toLowerCase(Locale.ROOT);
            labelCounts.put(key, labelCounts.getOrDefault(key, 0) + 1);
        }
        List<SourceAppOption> options = new ArrayList<>();
        options.add(new SourceAppOption("", getString(R.string.source_app_all)));
        options.add(new SourceAppOption("android", getString(R.string.source_app_android)));
        boolean selectedPackageFound = selectedPackage == null || selectedPackage.isEmpty()
                || selectedPackage.equals("android");
        for (SourceAppOption app : installed) {
            String label = labelCounts.get(app.label.toLowerCase(Locale.ROOT)) > 1
                    ? app.label + " (" + app.packageName + ")" : app.label;
            options.add(new SourceAppOption(app.packageName, label));
            if (app.packageName.equals(selectedPackage)) selectedPackageFound = true;
        }
        if (!selectedPackageFound)
            options.add(new SourceAppOption(selectedPackage, getString(R.string.source_app_unavailable, selectedPackage)));
        return options;
    }
    private String[] sourceAppLabels(List<SourceAppOption> options) {
        String[] labels = new String[options.size()];
        for (int i = 0; i < options.size(); i++) labels[i] = options.get(i).label;
        return labels;
    }
    private int sourceAppIndex(List<SourceAppOption> options, String packageName) {
        for (int i = 0; i < options.size(); i++) if (options.get(i).packageName.equals(packageName)) return i;
        return 0;
    }
    private MaterialCheckBox check(LinearLayout parent, String title, boolean value) {
        MaterialCheckBox control = new MaterialCheckBox(this);
        control.setText(title); control.setMinHeight(dp(48)); control.setChecked(value); parent.addView(control);
        return control;
    }
    private MaterialSwitch actionSwitch(LinearLayout parent, String title, boolean value) {
        MaterialSwitch control = new MaterialSwitch(this);
        control.setText(title); control.setMinHeight(dp(56)); control.setPadding(dp(4), dp(4), dp(4), dp(4));
        control.setChecked(value); parent.addView(control);
        return control;
    }

    private void showHome() {
        layout(getString(R.string.app_name), true);
        NotificationManager manager = getSystemService(NotificationManager.class);
        boolean granted = RestoreListenerReceiver.hasListenerAccess(this, new ComponentName(this, NotificationMonitor.class));
        boolean ready = granted && NotificationMonitor.connected;
        card(getString(ready ? R.string.home_monitoring_on : R.string.home_setup_required), getString(R.string.home_status,
                getString(granted ? R.string.status_granted : R.string.status_not_granted),
                getString(NotificationMonitor.connected ? R.string.status_connected : R.string.status_disconnected),
                getString(manager.areNotificationsEnabled() ? R.string.status_enabled : R.string.status_disabled)), null);
        if (store.rulesReadable()) {
            int enabledRules = 0;
            for (Rule rule : store.readRules()) if (rule.enabled()) enabledRules++;
            text(getString(R.string.home_enabled_rules, enabledRules));
        } else {
            text(getString(R.string.rules_unreadable));
        }
        if (!granted) button(getString(R.string.grant_listener_access), () -> {
            Intent i = new Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS);
            i.putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, new ComponentName(this, NotificationMonitor.class).flattenToString());
            try { startActivity(i); } catch (Exception e) { startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)); }
        });
        if (!manager.areNotificationsEnabled()) button(getString(R.string.grant_app_notifications), () -> {
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 2);
            else { Intent i = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS); i.putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()); startActivity(i); }
        });
        text(getString(R.string.section_management));
        menuCard(getString(R.string.home_rules), getString(R.string.home_rules_summary), this::showRules,
                android.R.drawable.ic_menu_manage, com.google.android.material.R.attr.colorPrimaryContainer,
                com.google.android.material.R.attr.colorOnPrimaryContainer);
        menuCard(getString(R.string.home_history), getString(R.string.home_history_summary), this::showHistory,
                android.R.drawable.ic_menu_recent_history, com.google.android.material.R.attr.colorPrimaryContainer,
                com.google.android.material.R.attr.colorOnPrimaryContainer);
        menuCard(getString(R.string.home_diagnostics), getString(R.string.home_diagnostics_summary), this::showEvents,
                android.R.drawable.ic_menu_search, com.google.android.material.R.attr.colorPrimaryContainer,
                com.google.android.material.R.attr.colorOnPrimaryContainer);
        button(getString(R.string.stop_signal), () -> NotificationMonitor.stopSignal(this), android.R.drawable.ic_media_pause);
        if (!granted) button(getString(R.string.listener_access_help), () -> new MaterialAlertDialogBuilder(this).setTitle(R.string.listener_access_title).setMessage(R.string.listener_access_help_text).setPositiveButton(R.string.ok, null).show());
        TextView version = new MaterialTextView(this);
        version.setText(getString(R.string.version_label, BuildConfig.VERSION_NAME));
        version.setTextColor(MUTED); version.setTextSize(12); version.setGravity(Gravity.CENTER);
        version.setPadding(0, dp(16), 0, dp(4)); page.addView(version);
    }
    private void showRules() {
        screen = Screen.RULES;
        layout(getString(R.string.rules_title), false);
        backNavigation(this::showHome);
        if (!store.rulesReadable()) { text(getString(R.string.rules_unreadable)); return; }
        button(getString(R.string.add_rule), () -> editRule(null, -1, null), android.R.drawable.ic_input_add);
        buttonRow(getString(R.string.export_rules), this::exportRules, getString(R.string.import_rules), this::importRules);
        text(getString(R.string.import_rules_help));
        List<Rule> rules = store.readRules();
        if (rules.isEmpty()) text(getString(R.string.no_rules));
        for (int i = 0; i < rules.size(); i++) {
            Rule rule = rules.get(i);
            try { RuleChannels.syncExisting(this, rule.toJson()); }
            catch (Exception e) { android.util.Log.w("NotificationRules", "Cannot update channel name", e); }
            final int index = i;
            String[] modes = {Rule.MODE_ALL, Rule.MODE_CHANGED, Rule.MODE_NEW};
            String[] modeLabels = getResources().getStringArray(R.array.trigger_modes);
            int modeIndex = 0;
            for (int j = 0; j < modes.length; j++) if (modes[j].equals(rule.mode())) modeIndex = j;
            String actions = rule.sound() ? getString(R.string.play_sound) : "";
            if (rule.vibrate()) actions = appendSummary(actions, getString(R.string.vibrate));
            if (rule.show()) actions = appendSummary(actions, getString(R.string.show_notification));
            if (actions.isEmpty()) actions = getString(R.string.no_rule_actions);
            String details = matchLabel(rule.matchType()) + ": " + rule.keyword()
                    + "\n" + modeLabels[modeIndex] + " · " + getString(R.string.rule_cooldown_summary, rule.cooldown())
                    + "\n" + actions;
            if (!rule.sourcePackage().isEmpty())
                details += "\n" + getString(R.string.rule_source_app_summary, sourceAppLabel(rule.sourcePackage()));
            String ruleName = rule.name();
            ruleCard(ruleName + "  ›", ruleName, details, rule.id(),
                    rule.keyword(), rule.enabled(), () -> editRule(rule, index, null));
        }
    }
    private String appendSummary(String current, String value) {
        return current.isEmpty() ? value : current + " · " + value;
    }
    private String sourceAppLabel(String packageName) {
        if (packageName.equals("android")) return getString(R.string.source_app_android);
        try { return getPackageManager().getApplicationInfo(packageName, 0).loadLabel(getPackageManager()).toString(); }
        catch (PackageManager.NameNotFoundException | RuntimeException e) { return packageName; }
    }
    private void showEvents() {
        screen = Screen.EVENTS;
        layout(getString(R.string.diagnostics_title), false);
        backNavigation(this::showHome, () -> confirmClear(R.string.clear_events_title, R.string.clear_events_message, () -> { store.write("events", new JSONArray()); showEvents(); }));
        MaterialCheckBox enabled = check(page, getString(R.string.save_recent_notifications), store.diagnostic());
        enabled.setOnCheckedChangeListener((v, checked) -> { store.diagnostic(checked); showEvents(); });
        text(getString(R.string.diagnostics_privacy));
        button(getString(R.string.refresh), this::showEvents, android.R.drawable.ic_popup_sync);
        beginIndependentListScroll();
        JSONArray events = store.read("events");
        for (int i = 0; i < events.length(); i++) {
            JSONObject item = events.optJSONObject(i); if (item == null) continue;
            String event = item.optString("event");
            String eventLabel = getString(event.equals("new") ? R.string.event_new : event.equals("changed") ? R.string.event_changed : R.string.event_updated);
            String timestamp = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(new Date(item.optLong("time")));
            card(getString(R.string.event_card_title, eventLabel, timestamp), item.optString("package") + " / " + item.optString("channelName") + "\n" + item.optString("text"), () -> {
                String details = getString(R.string.package_label, item.optString("package")) + "\n" + getString(R.string.channel_label, item.optString("channelName")) + "\n" + getString(R.string.channel_id_label, item.optString("channel")) + "\n\n" + item.optString("text");
                new MaterialAlertDialogBuilder(this).setTitle(R.string.notification_title).setMessage(details)
                    .setPositiveButton(R.string.create_rule, (d, w) -> editRule(null, -1, item)).setNegativeButton(R.string.close, null).show();
            });
        }
    }
    private void showHistory() {
        screen = Screen.HISTORY;
        layout(getString(R.string.history_title), false);
        backNavigation(this::showHome, () -> confirmClear(R.string.clear_history_title, R.string.clear_history_message, () -> { store.write("history", new JSONArray()); showHistory(); }));
        button(getString(R.string.refresh), this::showHistory, android.R.drawable.ic_popup_sync);
        beginIndependentListScroll();
        JSONArray entries = store.read("history");
        if (entries.length() == 0) text(getString(R.string.history_empty));
        for (int i = 0; i < entries.length(); i++) { JSONObject item = entries.optJSONObject(i); if (item != null) card(item.optString("name"), DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(new Date(item.optLong("time"))) + "\n" + item.optString("result"), null); }
    }
    private void confirmClear(int title, int message, Runnable clear) {
        new MaterialAlertDialogBuilder(this).setTitle(title).setMessage(message)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.clear, (dialog, which) -> clear.run()).show();
    }
    private void confirmDeleteRule(String ruleId, String name, String keyword) {
        new MaterialAlertDialogBuilder(this).setTitle(R.string.delete_rule)
                .setMessage(getString(R.string.delete_named_rule_confirm, name))
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.delete_rule, (dialog, which) -> {
                    try {
                        if (!store.deleteRule(ruleId, name, keyword)) {
                            showRules(); toast(getString(R.string.rule_not_found)); return;
                        }
                        previewPlayer.stop(); draft = null; showRules();
                    } catch (IllegalStateException e) { toast(getString(R.string.rules_unreadable)); }
                }).show();
    }
    private void editRule(Rule existing, int index, JSONObject sample) {
        if (!store.rulesReadable()) { toast(getString(R.string.rules_unreadable)); return; }
        try {
            originalRule = existing == null ? null : existing.toJson();
            draft = existing == null ? new JSONObject() : existing.toJson();
            sampleEvent = sample;
            ruleIndex = index;
            chosenSound = draft.optString("soundUri").isEmpty() ? null : Uri.parse(draft.optString("soundUri"));
            showRuleEditor();
        } catch (Exception e) { toast(getString(R.string.open_rule_failed)); }
    }

    private void showRuleEditor() {
        previewPlayer.stop();
        screen = Screen.EDIT;
        layout(getString(ruleIndex < 0 ? R.string.new_rule : R.string.rule_title), false);
        backNavigation(this::discardEditor);
        MaterialSwitch enabled = actionSwitch(page, getString(R.string.rule_enabled_switch), draft.optBoolean("enabled", true));
        enabled.setOnCheckedChangeListener((v, checked) -> putDraft("enabled", checked));
        draftName = input(page, getString(R.string.rule_name_hint), draft.optString("name"),
                RuleLimits.MAX_NAME_LENGTH, true, R.string.rule_name_too_long);
        String keyword = draft.optString("keyword");
        card(getString(R.string.trigger_section), keyword.isEmpty() ? getString(R.string.choose_condition) : matchLabel(draft.optString("matchType", "contains")) + ": " + keyword, () -> {
            putDraft("name", draftName.getText().toString()); showTriggerEditor();
        });
        StringBuilder actions = new StringBuilder();
        if (draft.optBoolean("sound", true)) actions.append(getString(R.string.action_sound));
        if (draft.optBoolean("vibrate", true)) { if (actions.length() > 0) actions.append(" · "); actions.append(getString(R.string.action_vibration)); }
        if (draft.optBoolean("show", true)) { if (actions.length() > 0) actions.append(" · "); actions.append(getString(R.string.action_notification)); }
        card(getString(R.string.actions_section), actions.length() == 0 ? getString(R.string.choose_action) : actions.toString(), () -> {
            putDraft("name", draftName.getText().toString()); showActionsEditor();
        });
        button(getString(R.string.save), () -> {
            String name = draftName.getText().toString().trim();
            if (name.isEmpty()) { setInputError(draftName, getString(R.string.enter_rule_name)); draftName.requestFocus(); return; }
            if (name.codePointCount(0, name.length()) > RuleLimits.MAX_NAME_LENGTH) {
                setInputError(draftName, getString(R.string.rule_name_too_long, RuleLimits.MAX_NAME_LENGTH)); draftName.requestFocus(); return;
            }
            if (draft.optString("keyword").trim().isEmpty()) { toast(getString(R.string.enter_trigger_text)); return; }
            if (!draft.optBoolean("sound", true) && !draft.optBoolean("vibrate", true) && !draft.optBoolean("show", true)) { toast(getString(R.string.choose_action)); return; }
            try {
                boolean channelChanged = originalRule == null || originalRule.optBoolean("vibrate", true) != draft.optBoolean("vibrate", true);
                int revision = originalRule == null ? 1 : originalRule.optInt("revision", 1) + (channelChanged ? 1 : 0);
                draft.put("id", draft.optString("id", UUID.randomUUID().toString())).put("name", name).put("revision", revision);
                List<Rule> rules = store.readRules();
                int existingIndex = -1;
                String originalId = originalRule == null ? "" : originalRule.optString("id");
                for (int i = 0; i < rules.size(); i++) {
                    Rule rule = rules.get(i);
                    if (rule.id().equals(originalId)) existingIndex = i;
                }
                if (originalRule != null && existingIndex < 0) {
                    showRules(); toast(getString(R.string.rule_not_found)); return;
                }
                if (DuplicateRuleText.existsForRules(rules, draft.optString("keyword"), existingIndex)) {
                    duplicateKeywordError = true;
                    showTriggerEditor();
                    return;
                }
                Rule updatedRule = Rule.fromJson(draft);
                if (existingIndex < 0) rules.add(updatedRule); else rules.set(existingIndex, updatedRule);
                store.writeRules(rules);
                JSONObject savedRule = updatedRule.toJson();
                boolean channelUpdated = true;
                try {
                    if (updatedRule.show()) RuleChannels.ensure(this, savedRule);
                    else RuleChannels.syncExisting(this, savedRule);
                } catch (RuntimeException e) {
                    channelUpdated = false;
                    android.util.Log.w("NotificationRules", "Cannot update rule channel", e);
                }
                draft = null; showRules();
                if (!channelUpdated) toast(getString(R.string.rule_save_channel_failed));
            } catch (Exception e) { toast(getString(store.rulesReadable() ? R.string.rule_save_failed : R.string.rules_unreadable)); }
        }, android.R.drawable.ic_menu_save);
        button(getString(R.string.cancel), this::discardEditor);
        if (ruleIndex >= 0) button(getString(R.string.delete_rule), () -> confirmDeleteRule(
                originalRule.optString("id", ""), originalRule.optString("name"), originalRule.optString("keyword")));
    }

    private void showTriggerEditor() {
        screen = Screen.TRIGGER;
        layout(getString(R.string.trigger_title), false);
        backNavigation(this::showRuleEditor);
        if (sampleEvent != null) card(getString(R.string.sample_notification), sampleEvent.optString("text"), null);
        String selectedSourcePackage = draft.optString("sourcePackage", "");
        List<SourceAppOption> sourceApps = sourceAppOptions(selectedSourcePackage);
        String[] sourceLabels = sourceAppLabels(sourceApps);
        MaterialAutoCompleteTextView sourceApp = styledDropdown(page, getString(R.string.source_app), sourceLabels);
        select(sourceApp, sourceLabels, sourceAppIndex(sourceApps, selectedSourcePackage));
        text(getString(R.string.source_app_help));
        String[] matchLabels = getResources().getStringArray(R.array.match_labels);
        MaterialAutoCompleteTextView matchType = styledDropdown(page, getString(R.string.search_method), matchLabels);
        for (int i = 0; i < MATCH_TYPES.length; i++) if (MATCH_TYPES[i].equals(draft.optString("matchType", "contains"))) select(matchType, matchLabels, i);
        EditText keyword = input(page, getString(R.string.search_text_hint), draft.optString("keyword"),
                RuleLimits.MAX_KEYWORD_LENGTH, true, R.string.search_text_too_long);
        TextView duplicateError = text(duplicateKeywordError ? getString(R.string.duplicate_rule_text) : "");
        duplicateError.setVisibility(duplicateKeywordError ? View.VISIBLE : View.GONE);
        keyword.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (duplicateKeywordError) { duplicateKeywordError = false; duplicateError.setVisibility(View.GONE); }
            }
            @Override public void afterTextChanged(android.text.Editable s) { }
        });
        text(getString(R.string.search_fields_help));
        text(getString(R.string.when_to_trigger));
        String[] labels = getResources().getStringArray(R.array.trigger_modes);
        String[] modes = {Rule.MODE_ALL, Rule.MODE_CHANGED, Rule.MODE_NEW};
        MaterialAutoCompleteTextView mode = styledDropdown(page, getString(R.string.when_to_trigger), labels);
        for (int i = 0; i < modes.length; i++) if (modes[i].equals(draft.optString("mode", Rule.DEFAULT_MODE))) select(mode, labels, i);
        text(getString(R.string.same_text_updates_help));
        int savedCooldown = draft.optInt("cooldown", 10);
        if (restoredForm != null)
            savedCooldown = restoredCooldown(restoredForm.getString("cooldown", String.valueOf(savedCooldown)), savedCooldown);
        int[] cooldownValues = cooldownValues();
        String[] cooldownOptions = cooldownLabels(cooldownValues);
        MaterialAutoCompleteTextView cooldown = styledDropdown(page, getString(R.string.cooldown_hint), cooldownOptions);
        select(cooldown, cooldownOptions, cooldownIndex(cooldownValues, savedCooldown));
        text(getString(R.string.cooldown_zero_help));
        if (restoredForm != null) {
            keyword.setText(restoredForm.getString("keyword", keyword.getText().toString()));
            select(sourceApp, sourceLabels, sourceAppIndex(sourceApps,
                    restoredForm.getString("sourcePackage", selectedSourcePackage)));
            select(matchType, matchLabels, restoredForm.getInt("matchType", selectedIndex(matchType, matchLabels)));
            select(mode, labels, restoredForm.getInt("mode", selectedIndex(mode, labels))); restoredForm = null;
        }
        saveForm = form -> {
            form.putString("sourcePackage", sourceApps.get(selectedIndex(sourceApp, sourceLabels)).packageName);
            form.putString("keyword", keyword.getText().toString());
            form.putString("cooldown", String.valueOf(cooldownValues[selectedIndex(cooldown, cooldownOptions)]));
            form.putInt("matchType", selectedIndex(matchType, matchLabels)); form.putInt("mode", selectedIndex(mode, labels));
        };
        button(getString(R.string.done), () -> {
            String value = keyword.getText().toString().trim();
            if (value.isEmpty()) { setInputError(keyword, getString(R.string.enter_search_text)); keyword.requestFocus(); return; }
            if (value.codePointCount(0, value.length()) > RuleLimits.MAX_KEYWORD_LENGTH) {
                setInputError(keyword, getString(R.string.search_text_too_long, RuleLimits.MAX_KEYWORD_LENGTH)); keyword.requestFocus(); return;
            }
            int seconds = cooldownValues[selectedIndex(cooldown, cooldownOptions)];
            putDraft("sourcePackage", sourceApps.get(selectedIndex(sourceApp, sourceLabels)).packageName);
            putDraft("keyword", value); putDraft("matchType", MATCH_TYPES[selectedIndex(matchType, matchLabels)]); putDraft("mode", modes[selectedIndex(mode, labels)]); putDraft("cooldown", seconds);
            showRuleEditor();
        }, R.drawable.ic_done);
        button(getString(R.string.cancel), this::showRuleEditor);
    }

    private void showActionsEditor() {
        screen = Screen.ACTIONS;
        layout(getString(R.string.actions_title), false);
        backNavigation(this::showRuleEditor);
        sectionHeading(getString(R.string.actions_settings_section));
        MaterialSwitch sound = actionSwitch(page, getString(R.string.play_sound), draft.optBoolean("sound", true));
        MaterialSwitch vibration = actionSwitch(page, getString(R.string.vibrate), draft.optBoolean("vibrate", true));
        MaterialSwitch show = actionSwitch(page, getString(R.string.show_notification), draft.optBoolean("show", true));
        EditText message = input(page, getString(R.string.notification_text_hint),
                draft.optString("message", getString(R.string.default_match_message)),
                RuleLimits.MAX_MESSAGE_LENGTH, false, R.string.notification_text_too_long);
        soundLabel = text(soundDescription(chosenSound));
        soundLabel.setContentDescription(getString(R.string.selected_sound_accessibility, soundLabel.getText()));
        button(getString(R.string.choose_sound), () -> {
            Intent intent = new Intent(RingtoneManager.ACTION_RINGTONE_PICKER);
            intent.putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_NOTIFICATION);
            intent.putExtra(RingtoneManager.EXTRA_RINGTONE_DEFAULT_URI, Settings.System.DEFAULT_NOTIFICATION_URI);
            intent.putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true);
            intent.putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false);
            intent.putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, chosenSound == null ? Settings.System.DEFAULT_NOTIFICATION_URI : chosenSound);
            startActivityForResult(intent, 4);
        });
        EditText duration = numericInput(page, getString(R.string.duration_hint), String.valueOf(SignalDuration.clamp(draft.optInt("soundDuration", SignalDuration.DEFAULT_SECONDS))), 3);
        text(getString(R.string.signal_duration_help));
        if (restoredForm != null) {
            sound.setChecked(restoredForm.getBoolean("sound", sound.isChecked())); vibration.setChecked(restoredForm.getBoolean("vibration", vibration.isChecked())); show.setChecked(restoredForm.getBoolean("show", show.isChecked()));
            message.setText(restoredForm.getString("message", message.getText().toString())); duration.setText(restoredForm.getString("duration", duration.getText().toString())); restoredForm = null;
        }
        saveForm = form -> { form.putBoolean("sound", sound.isChecked()); form.putBoolean("vibration", vibration.isChecked()); form.putBoolean("show", show.isChecked()); form.putString("message", message.getText().toString()); form.putString("duration", duration.getText().toString()); };
        sectionHeading(getString(R.string.actions_tests_section));
        button(getString(R.string.test_vibration), () -> {
            try {
                int seconds = Integer.parseInt(duration.getText().toString());
                if (!SignalDuration.isValid(seconds)) throw new NumberFormatException();
                toast(VibrationAction.play(this, seconds));
            } catch (NumberFormatException e) { toast(getString(R.string.test_duration_invalid)); }
        });
        button(getString(R.string.test_notification), () -> previewNotification(message.getText().toString()));
        button(getString(R.string.test_sound), () -> {
            try {
                int seconds = Integer.parseInt(duration.getText().toString());
                if (!SignalDuration.isValid(seconds)) throw new NumberFormatException();
                AudioManager audio = getSystemService(AudioManager.class);
                NotificationManager nm = getSystemService(NotificationManager.class);
                if (audio.getRingerMode() != AudioManager.RINGER_MODE_NORMAL || audio.getStreamVolume(AudioManager.STREAM_NOTIFICATION) == 0 || nm.getCurrentInterruptionFilter() != NotificationManager.INTERRUPTION_FILTER_ALL) { toast(getString(R.string.sound_settings_check)); return; }
                JSONObject preview = new JSONObject().put("soundUri", chosenSound == null ? "" : chosenSound.toString()).put("soundDuration", seconds);
                previewPlayer.play(preview, this::toast);
            } catch (Exception e) { toast(getString(R.string.test_duration_invalid)); }
        });
        button(getString(R.string.stop_sound), () -> previewPlayer.stop());
        if (originalRule != null) {
            String channelId = RuleChannels.id(originalRule);
            NotificationManager nm = getSystemService(NotificationManager.class);
            NotificationChannel channel = nm.getNotificationChannel(channelId);
            if (channel != null) {
                sectionHeading(getString(R.string.actions_system_section));
                text(getString(R.string.channel_importance, channel.getImportance()));
                button(getString(R.string.configure_notification_channel), () -> { Intent i = new Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS); i.putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()); i.putExtra(Settings.EXTRA_CHANNEL_ID, channelId); startActivity(i); });
            }
        }
        sectionHeading(getString(R.string.actions_finish_section));
        button(getString(R.string.done), () -> {
            if (!sound.isChecked() && !vibration.isChecked() && !show.isChecked()) { toast(getString(R.string.choose_action)); return; }
            int seconds;
            try { seconds = Integer.parseInt(duration.getText().toString()); if (!SignalDuration.isValid(seconds)) throw new NumberFormatException(); }
            catch (NumberFormatException e) { setInputError(duration, getString(R.string.test_duration_invalid)); duration.requestFocus(); return; }
            putDraft("sound", sound.isChecked()); putDraft("vibrate", vibration.isChecked()); putDraft("show", show.isChecked());
            putDraft("message", message.getText().toString()); putDraft("soundUri", chosenSound == null ? "" : chosenSound.toString()); putDraft("soundDuration", seconds);
            showRuleEditor();
        }, R.drawable.ic_done);
        button(getString(R.string.cancel), () -> { chosenSound = draft.optString("soundUri").isEmpty() ? null : Uri.parse(draft.optString("soundUri")); showRuleEditor(); });
    }

    private void putDraft(String key, Object value) { try { draft.put(key, value); } catch (Exception e) { throw new IllegalStateException(e); } }
    private boolean hasEditorChanges() {
        if (draft == null) return false;
        String currentName = draftName == null ? draft.optString("name") : draftName.getText().toString().trim();
        if (originalRule == null) {
            return !currentName.isEmpty() || !draft.optString("keyword").trim().isEmpty()
                    || !draft.optString("sourcePackage", "").isEmpty()
                    || !draft.optString("matchType", "contains").equals("contains")
                    || !draft.optString("mode", Rule.DEFAULT_MODE).equals(Rule.DEFAULT_MODE)
                    || draft.optInt("cooldown", 10) != 10
                    || !draft.optBoolean("enabled", true)
                    || !draft.optBoolean("sound", true)
                    || !draft.optBoolean("vibrate", true)
                    || !draft.optBoolean("show", true)
                    || !draft.optString("message", getString(R.string.default_match_message)).equals(getString(R.string.default_match_message))
                    || !draft.optString("soundUri", "").isEmpty()
                    || draft.optInt("soundDuration", SignalDuration.DEFAULT_SECONDS) != SignalDuration.DEFAULT_SECONDS;
        }
        if (!currentName.equals(originalRule.optString("name").trim())) return true;
        return !draft.optString("keyword").equals(originalRule.optString("keyword"))
                || !draft.optString("sourcePackage", "").equals(originalRule.optString("sourcePackage", ""))
                || !draft.optString("matchType", "contains").equals(originalRule.optString("matchType", "contains"))
                || !draft.optString("mode", Rule.DEFAULT_MODE).equals(originalRule.optString("mode", Rule.DEFAULT_MODE))
                || draft.optInt("cooldown", 10) != originalRule.optInt("cooldown", 10)
                || draft.optBoolean("enabled", true) != originalRule.optBoolean("enabled", true)
                || draft.optBoolean("sound", true) != originalRule.optBoolean("sound", true)
                || draft.optBoolean("vibrate", true) != originalRule.optBoolean("vibrate", true)
                || draft.optBoolean("show", true) != originalRule.optBoolean("show", true)
                || !draft.optString("message", getString(R.string.default_match_message)).equals(originalRule.optString("message", getString(R.string.default_match_message)))
                || !draft.optString("soundUri", "").equals(originalRule.optString("soundUri", ""))
                || draft.optInt("soundDuration", SignalDuration.DEFAULT_SECONDS) != originalRule.optInt("soundDuration", SignalDuration.DEFAULT_SECONDS);
    }
    private boolean hasPendingEditorFormChanges() {
        if (saveForm == null || draft == null) return false;
        Bundle form = new Bundle(); saveForm.accept(form);
        if (screen == Screen.TRIGGER) {
            String[] modes = {Rule.MODE_ALL, Rule.MODE_CHANGED, Rule.MODE_NEW};
            int matchIndex = form.getInt("matchType", -1), modeIndex = form.getInt("mode", -1);
            if (!form.getString("sourcePackage", "").equals(draft.optString("sourcePackage", ""))) return true;
            if (!form.getString("keyword", "").trim().equals(draft.optString("keyword").trim())) return true;
            if (matchIndex < 0 || matchIndex >= MATCH_TYPES.length || !MATCH_TYPES[matchIndex].equals(draft.optString("matchType", "contains"))) return true;
            if (modeIndex < 0 || modeIndex >= modes.length || !modes[modeIndex].equals(draft.optString("mode", Rule.DEFAULT_MODE))) return true;
            try { if (Integer.parseInt(form.getString("cooldown", "")) != draft.optInt("cooldown", 10)) return true; }
            catch (NumberFormatException e) { return true; }
        } else if (screen == Screen.ACTIONS) {
            if (form.getBoolean("sound", true) != draft.optBoolean("sound", true)
                    || form.getBoolean("vibration", true) != draft.optBoolean("vibrate", true)
                    || form.getBoolean("show", true) != draft.optBoolean("show", true)
                    || !form.getString("message", "").equals(draft.optString("message", getString(R.string.default_match_message)))) return true;
            try { if (Integer.parseInt(form.getString("duration", "")) != draft.optInt("soundDuration", SignalDuration.DEFAULT_SECONDS)) return true; }
            catch (NumberFormatException e) { return true; }
            String draftSound = draft.optString("soundUri", "");
            if (!(chosenSound == null ? "" : chosenSound.toString()).equals(draftSound)) return true;
        }
        return false;
    }
    private void discardEditor() {
        if (!hasEditorChanges()) { previewPlayer.stop(); draft = null; showRules(); return; }
        new MaterialAlertDialogBuilder(this).setMessage(R.string.discard_rule_confirm).setNegativeButton(R.string.continue_editing, null)
                .setPositiveButton(R.string.close, (dialog, which) -> { previewPlayer.stop(); draft = null; showRules(); }).show();
    }
    private String soundDescription(Uri sound) {
        if (sound == null || Settings.System.DEFAULT_NOTIFICATION_URI.equals(sound)) return getString(R.string.sound_system);
        try {
            Ringtone ringtone = RingtoneManager.getRingtone(this, sound);
            if (ringtone != null) return getString(R.string.sound_selected, ringtone.getTitle(this));
        } catch (RuntimeException e) { android.util.Log.w("NotificationRules", "Cannot read ringtone title", e); }
        return getString(R.string.sound_custom);
    }
    private void previewNotification(String message) {
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (!manager.areNotificationsEnabled()) { toast(getString(R.string.allow_notifications_toast)); return; }
        String id = "notification_preview";
        NotificationChannel channel = new NotificationChannel(id, getString(R.string.preview_channel), NotificationManager.IMPORTANCE_DEFAULT);
        channel.setSound(null, null); channel.enableVibration(false); manager.createNotificationChannel(channel);
        NotificationChannel actual = manager.getNotificationChannel(id);
        if (actual == null || actual.getImportance() == NotificationManager.IMPORTANCE_NONE) { toast(getString(R.string.preview_channel_disabled)); return; }
        try {
            android.app.Notification notification = new android.app.Notification.Builder(this, id)
                    .setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle(getString(R.string.preview_channel))
                    .setContentText(message.isEmpty() ? getString(R.string.default_match_message) : message).setAutoCancel(true).build();
            manager.notify("notification-preview", 1, notification);
            toast(getString(R.string.preview_sent));
        } catch (SecurityException e) { toast(getString(R.string.notification_permission_denied)); }
    }
    private void exportRules() {
        if (!store.rulesReadable()) { toast(getString(R.string.rules_unreadable)); return; }
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/json");
        intent.putExtra(Intent.EXTRA_TITLE, "notify-rules.json");
        try { startActivityForResult(intent, 5); } catch (RuntimeException e) { toast(getString(R.string.backup_failed)); }
    }
    private void importRules() {
        if (!store.rulesReadable() || !store.readRules().isEmpty()) { toast(getString(R.string.import_requires_empty)); return; }
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/json");
        try { startActivityForResult(intent, 6); } catch (RuntimeException e) { toast(getString(R.string.backup_failed)); }
    }
    private void writeBackup(Uri uri) {
        new Thread(() -> {
            try {
                if (!store.rulesReadable()) throw new IllegalStateException();
                byte[] bytes = RuleBackup.export(store.readRules()).getBytes(StandardCharsets.UTF_8);
                if (bytes.length > RuleBackup.MAX_BYTES) throw new IllegalStateException();
                try (OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
                    if (out == null) throw new IllegalStateException();
                    out.write(bytes);
                }
                runOnUiThread(() -> toast(getString(R.string.export_done)));
            } catch (Exception e) { runOnUiThread(() -> toast(getString(R.string.backup_failed))); }
        }).start();
    }
    private void readBackup(Uri uri) {
        new Thread(() -> {
            try {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                try (InputStream in = getContentResolver().openInputStream(uri)) {
                    if (in == null) throw new IllegalStateException();
                    byte[] buffer = new byte[8192]; int count;
                    while ((count = in.read(buffer)) != -1) {
                        if (bytes.size() + count > RuleBackup.MAX_BYTES) throw new IllegalStateException();
                        bytes.write(buffer, 0, count);
                    }
                }
                String text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes.toByteArray())).toString();
                List<Rule> rules = RuleBackup.parse(text);
                runOnUiThread(() -> { if (isFinishing() || isDestroyed()) return;
                    new MaterialAlertDialogBuilder(this).setMessage(getString(R.string.import_confirm, rules.size()))
                        .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.import_rules, (dialog, which) -> {
                            try { store.importRulesIntoEmpty(rules); toast(getString(R.string.import_done)); showRules(); }
                            catch (IllegalStateException e) { toast(getString(R.string.import_requires_empty)); }
                        }).show(); });
            } catch (Exception e) { runOnUiThread(() -> toast(getString(R.string.backup_failed))); }
        }).start();
    }
    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null) return;
        if (requestCode == 4) {
            chosenSound = data.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI);
            if (soundLabel != null) {
                soundLabel.setText(soundDescription(chosenSound));
                soundLabel.setContentDescription(getString(R.string.selected_sound_accessibility, soundLabel.getText()));
            }
        }
        else if (data.getData() != null && requestCode == 5) writeBackup(data.getData());
        else if (data.getData() != null && requestCode == 6) readBackup(data.getData());
    }
    @Override public void onBackPressed() {
        if (screen == Screen.TRIGGER) showRuleEditor();
        else if (screen == Screen.ACTIONS) { chosenSound = draft.optString("soundUri").isEmpty() ? null : Uri.parse(draft.optString("soundUri")); showRuleEditor(); }
        else if (screen == Screen.EDIT) discardEditor();
        else if (screen != Screen.HOME) showHome(); else super.onBackPressed();
    }
    private String matchLabel(String value) { String[] labels = getResources().getStringArray(R.array.match_labels); for (int i = 0; i < MATCH_TYPES.length; i++) if (MATCH_TYPES[i].equals(value)) return labels[i]; return getString(R.string.unknown_match_method); }
    private void toast(String message) { Toast.makeText(this, message, Toast.LENGTH_LONG).show(); }
}
