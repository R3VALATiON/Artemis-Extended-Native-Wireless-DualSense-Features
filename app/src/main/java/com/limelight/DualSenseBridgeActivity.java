package com.limelight;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.AdapterView;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.widget.ImageViewCompat;
import androidx.core.widget.TextViewCompat;

import com.example.usbbtonandroid.DualSenseInput;
import com.example.usbbtonandroid.hci.HciUsbController;
import com.google.android.material.color.MaterialColors;
import com.limelight.dualsense.DualSenseBridge;
import com.limelight.dualsense.DualSenseBridgeCompanion;
import com.limelight.dualsense.DualSenseAudioBridge;
import com.limelight.dualsense.DualSenseBluetoothMicrophoneTest;
import com.limelight.dualsense.usb.DualSenseHapticsTransports;
import com.limelight.dualsense.usb.DualSenseWiredOutput;
import com.limelight.dualsense.DirectDualSenseBt;
import com.limelight.dualsense.DirectDualSenseBtLocalHaptics;
import com.limelight.dualsense.DirectDualSenseBtTriggerTest;
import com.limelight.binding.input.driver.DualSenseController;
import com.limelight.utils.UiHelper;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/** Bluetooth-settings style UI for the process-wide experimental HCI bridge. */
public class DualSenseBridgeActivity extends AppCompatActivity {
    private int colorSurface;
    private int colorCard;
    private int colorCardBorder;
    private int colorPrimary;
    private int colorOnPrimary;
    private int colorTonalButton;
    private int colorOnTonalButton;
    private int colorIconButton;
    private int colorOnSurface;
    private int colorTextSecondary;
    private int colorConnected;
    private int colorGroupBg;
    private int colorGroupBorder;
    private int colorPillBg;
    private int colorPillFg;
    private int colorRipple;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private LinearLayout deviceContainer;
    private LinearLayout diagnosticsPanel;
    private LinearLayout toolsPanel;
    private LinearLayout microphoneTestPanel;
    private LinearLayout wiredDiagnosticsPanel;
    private LinearLayout companionTriggerLab;
    private TextView directBtStatusTitle;
    private TextView directBtStatusDetails;
    private TextView directBtResult;
    private TextView directBtTriggerLive;
    private final Set<Integer> directBtButtonsDown = new HashSet<>();
    private float directBtLeftX, directBtLeftY, directBtRightX, directBtRightY;
    private float directBtLeftTrigger, directBtRightTrigger;
    private Spinner companionTriggerModeSpinner;
    private Spinner companionTriggerTargetSpinner;
    private SeekBar companionTriggerStartBar;
    private SeekBar companionTriggerWallBar;
    private SeekBar companionTriggerForceBar;
    private TextView companionTriggerLabStatus;
    private SeekBar companionFrequencyBar;
    private SeekBar companionAmplitudeBar;
    private TextView companionFrequencyLabel;
    private TextView companionAmplitudeLabel;
    private TextView wiredStatusTitle;
    private TextView wiredBatteryView;
    private TextView usbBridgeStatus;
    private Button usbBridgePermissionButton;
    private Button usbBridgeRumbleButton;
    private Button wiredInputTestButton;
    private Switch wiredInputTestSwitch;
    private Switch wiredTriggerTestSwitch;
    private Spinner wiredTriggerModeSpinner;
    private Spinner wiredTriggerTargetSpinner;
    private Switch directBtTriggerTestSwitch;
    private Switch directBtInputTestSwitch;
    private Spinner directBtTriggerModeSpinner;
    private Spinner directBtTriggerTargetSpinner;
    private TextView wiredInputStatus;
    private TextView wiredDiagnosticsView;
    private ScrollView wiredDiagnosticsScroll;
    private boolean wiredInputTestActive;
    private boolean directBtInputTestActive;
    private final AtomicBoolean directBtProbeInFlight = new AtomicBoolean(false);
    private volatile boolean directBtAvailable;
    private TextView statusTitle;
    private TextView statusDetails;
    private TextView batteryView;
    private TextView inputView;
    private TextView logView;
    private ScrollView pageScroll;
    private ScrollView logScroll;
    private TextView microphoneTestStatus;
    private Button microphoneRecordButton;
    private Button microphonePlaybackButton;
    private Button microphoneMonitorButton;
    private int red;
    private int green = 80;
    private int blue = 255;
    private String lastDeviceSignature = "";
    private String lastUsbBridgeSignature = "";
    private final Runnable refreshRunnable = this::refresh;

    private final DualSenseBridge.StateListener stateListener =
            () -> {
                mainHandler.removeCallbacks(refreshRunnable);
                mainHandler.postDelayed(refreshRunnable, 250);
            };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        UiHelper.setLocale(this);
        resolveThemeColors();
        setTitle(R.string.dualsense_bridge_title);
        setContentView(buildContent());
        DualSenseBridge.initialize(this);
        DualSenseBridge.addStateListener(stateListener);
        refresh();
    }

    private void resolveThemeColors() {
        colorSurface = MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorSurface, 0xFF101318);
        colorCard = MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorSurfaceContainer, 0xFF1C212A);
        colorCardBorder = MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorOutlineVariant, 0xFF363E4D);
        colorPrimary = MaterialColors.getColor(
                this, androidx.appcompat.R.attr.colorPrimary, 0xFFA8C7FA);
        colorOnPrimary = MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorOnPrimary, 0xFF062E6F);
        colorTonalButton = MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorSecondaryContainer, 0xFF1E3A52);
        colorOnTonalButton = MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorOnSecondaryContainer, 0xFFD9F1FF);
        colorIconButton = MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorSurfaceContainerHigh, 0xFF262C37);
        colorOnSurface = MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorOnSurface, 0xFFE3E8F1);
        colorTextSecondary = MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorOnSurfaceVariant, 0xFFB8C1D1);
        colorConnected = ContextCompat.getColor(this, R.color.m3_success);
        colorGroupBg = MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorSurfaceContainerLow, 0xFF171B22);
        colorGroupBorder = MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorOutlineVariant, 0xFF363E4D);
        colorPillBg = MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorPrimaryContainer, 0xFF1B3B73);
        colorPillFg = MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorOnPrimaryContainer, 0xFFD3E3FD);
        colorRipple = MaterialColors.getColor(
                this, androidx.appcompat.R.attr.colorControlHighlight, 0x26A8C7FA);
    }

    @Override
    protected void onDestroy() {
        DualSenseBridge.removeStateListener(stateListener);
        mainHandler.removeCallbacks(refreshRunnable);
        DualSenseBluetoothMicrophoneTest.stop();
        super.onDestroy();
    }

    @Override protected void onResume() {
        super.onResume();
        if (statusTitle != null) refresh();
    }

    private View buildContent() {
        pageScroll = new ScrollView(this);
        pageScroll.setFillViewport(true);
        pageScroll.setBackgroundColor(colorSurface);
        LinearLayout root = vertical();
        final int padH = dp(18);
        final int padTop = dp(16);
        final int padBottom = dp(32);
        root.setPadding(padH, padTop, padH, padBottom);
        root.setBackgroundColor(colorSurface);
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, windowInsets) -> {
            Insets bars = windowInsets.getInsets(
                    WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            v.setPadding(padH + bars.left, padTop + bars.top, padH + bars.right, padBottom + bars.bottom);
            return windowInsets;
        });
        pageScroll.addView(root);
        ViewCompat.requestApplyInsets(root);

        LinearLayout header = horizontal();
        header.setGravity(Gravity.CENTER_VERTICAL);
        ImageButton back = iconButton(R.drawable.ic_arrow_back,
                getString(android.R.string.cancel), v -> finish());
        LinearLayout.LayoutParams backParams = new LinearLayout.LayoutParams(dp(48), dp(48));
        backParams.setMargins(0, 0, dp(10), 0);
        back.setLayoutParams(backParams);
        header.addView(back);
        LinearLayout heading = vertical();
        TextView title = text(getString(R.string.dualsense_bridge_title), 24, colorOnSurface);
        TextViewCompat.setTextAppearance(title, R.style.TextAppearance_Artemis_HeadlineSmall);
        title.setTextColor(colorOnSurface);
        heading.addView(title);
        heading.addView(text(getString(R.string.dualsense_bridge_subtitle), 13, colorTextSecondary));
        header.addView(heading, weighted());
        header.addView(iconButton(android.R.drawable.ic_menu_manage,
                getString(R.string.dualsense_bridge_tools), v -> togglePanel(toolsPanel)));
        header.addView(iconButton(android.R.drawable.ic_menu_info_details,
                getString(R.string.dualsense_bridge_diagnostics), v -> {
                    togglePanel(diagnosticsPanel);
                    if (diagnosticsPanel.getVisibility() == View.VISIBLE) {
                        logView.setText("DualSense audio / HD haptics\n" +
                                DualSenseAudioBridge.diagnostics() + "\n\n" +
                                DualSenseBridge.getLog());
                    }
                }));
        root.addView(header, match(dp(8)));

        TextView beta = pill("BETA");
        root.addView(beta, wrapStart());

        LinearLayout usbBridge = card();
        usbBridge.addView(panelHeaderWithDiagnostics("DualSense wired USB controllers",
                "Test a USB-connected controller or DS5 Bridge adapter", usbBridge,
                v -> toggleWiredDiagnostics()));
        LinearLayout wiredStateRow = horizontal();
        wiredStateRow.setGravity(Gravity.CENTER_VERTICAL);
        wiredStateRow.setPadding(0, dp(8), 0, dp(2));
        TextView wiredControllerIcon = text("ðŸŽ®", 30, colorOnSurface);
        wiredControllerIcon.setGravity(Gravity.CENTER);
        wiredStateRow.addView(wiredControllerIcon, new LinearLayout.LayoutParams(dp(52), dp(52)));
        LinearLayout wiredStateTexts = vertical();
        wiredStatusTitle = text("No wired DualSense connected", 18, colorOnSurface);
        wiredStatusTitle.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        usbBridgeStatus = text("", 13, colorTextSecondary);
        usbBridgeStatus.setPadding(0, dp(3), 0, 0);
        wiredStateTexts.addView(wiredStatusTitle);
        wiredStateTexts.addView(usbBridgeStatus);
        wiredStateRow.addView(wiredStateTexts, weighted());
        wiredBatteryView = pill("--%");
        wiredBatteryView.setVisibility(View.GONE);
        wiredStateRow.addView(wiredBatteryView);
        usbBridge.addView(wiredStateRow);
        TextView usbBridgeHint = text(
                "Connect by USB, or use a DS5 Bridge adapter. No Bluetooth adapter is needed.",
                12, colorTextSecondary);
        usbBridgeHint.setPadding(0, dp(2), 0, dp(4));
        usbBridge.addView(usbBridgeHint);
        LinearLayout usbBody = contentColumn();
        usbBridge.addView(usbBody);
        LinearLayout usbBridgeActions = horizontal();
        usbBridgeActions.addView(actionButton("Refresh", false, view -> refresh()), weightedWithMargin());
        usbBridgePermissionButton = actionButton("USB access", false, view -> {
            DualSenseWiredOutput.requestUsbPermissionIfNeeded();
            mainHandler.postDelayed(this::refresh, 500);
        });
        usbBridgeActions.addView(usbBridgePermissionButton, weightedWithMargin());
        usbBody.addView(usbBridgeActions);
        usbBridgeRumbleButton = actionButton("Test wired rumble", true,
                view -> testWiredRumble());
        usbBody.addView(usbBridgeRumbleButton, match(dp(4)));
        LinearLayout wiredMotorTests = horizontal();
        wiredMotorTests.addView(actionButton("Left motor only", false,
                view -> testWiredMotor(true)), weightedWithMargin());
        wiredMotorTests.addView(actionButton("Right motor only", false,
                view -> testWiredMotor(false)), weightedWithMargin());
        usbBody.addView(wiredMotorTests, match(dp(2)));
        LinearLayout wiredHapticsGroup = outlinedGroup();
        TextView companionHapticsTitle = text("Full-band haptics", 15, colorOnSurface);
        companionHapticsTitle.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        companionHapticsTitle.setPadding(0, 0, 0, dp(4));
        wiredHapticsGroup.addView(companionHapticsTitle);
        companionFrequencyLabel = text("Frequency: 180 Hz", 13, colorOnSurface);
        wiredHapticsGroup.addView(companionFrequencyLabel);
        companionFrequencyBar = slider(360, 140, progress ->
                companionFrequencyLabel.setText("Frequency: " + (progress + 40) + " Hz"));
        wiredHapticsGroup.addView(companionFrequencyBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        companionAmplitudeLabel = text("Amplitude: 85%", 13, colorOnSurface);
        companionAmplitudeLabel.setPadding(0, dp(4), 0, 0);
        wiredHapticsGroup.addView(companionAmplitudeLabel);
        companionAmplitudeBar = slider(95, 80, progress ->
                companionAmplitudeLabel.setText("Amplitude: " + (progress + 5) + "%"));
        wiredHapticsGroup.addView(companionAmplitudeBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        wiredHapticsGroup.addView(centeredActionButton("Test full-band haptics", true,
                () -> startCompanionHapticsTest()));
        usbBody.addView(wiredHapticsGroup, match(dp(6)));
        LinearLayout wiredTriggerGroup = outlinedGroup();
        LinearLayout wiredTriggerDependents = vertical();
        wiredTriggerDependents.setPadding(0, dp(4), 0, 0);
        wiredTriggerTestSwitch = addSwitchRow(wiredTriggerGroup, "Adaptive trigger test",
                "Test how L2 and R2 feel with a manual effect", false, (button, checked) ->
                        {
                            setDependentGroupEnabled(wiredTriggerDependents, checked);
                            setWiredCompanionTriggerTest(checked);
                        });
        wiredTriggerModeSpinner = spinner(new String[]{"Feedback", "Weapon", "Vibration"});
        wiredTriggerTargetSpinner = spinner(new String[]{"Both triggers", "L2 only", "R2 only"});
        wiredTriggerDependents.addView(selectRow("Effect", wiredTriggerModeSpinner));
        wiredTriggerDependents.addView(selectRow("Apply to", wiredTriggerTargetSpinner));
        AdapterView.OnItemSelectedListener wiredTriggerListener = new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (wiredTriggerTestSwitch != null && wiredTriggerTestSwitch.isChecked()) {
                    setWiredCompanionTriggerTest(true);
                }
            }
            @Override public void onNothingSelected(AdapterView<?> parent) { }
        };
        wiredTriggerModeSpinner.setOnItemSelectedListener(wiredTriggerListener);
        wiredTriggerTargetSpinner.setOnItemSelectedListener(wiredTriggerListener);
        wiredTriggerGroup.addView(wiredTriggerDependents);
        setDependentGroupEnabled(wiredTriggerDependents, false);
        usbBody.addView(wiredTriggerGroup, match(dp(6)));
        LinearLayout wiredInputGroup = outlinedGroup();
        wiredInputTestSwitch = addSwitchRow(wiredInputGroup, "Controller input test",
                "Show live sticks, triggers and buttons below", false, (button, checked) -> {
                    wiredInputTestActive = checked;
                    wiredInputStatus.setText(checked ?
                            "Input test active: move sticks/triggers and press controller buttons." :
                            "Controller input test is off.");
                });
        wiredInputStatus = text("Controller input test is off.", 13, colorTextSecondary);
        wiredInputStatus.setPadding(0, dp(4), 0, 0);
        wiredInputGroup.addView(wiredInputStatus);
        usbBody.addView(wiredInputGroup, match(dp(6)));
        root.addView(usbBridge, match(dp(12)));

        wiredDiagnosticsPanel = card();
        wiredDiagnosticsPanel.setVisibility(View.GONE);
        wiredDiagnosticsPanel.addView(panelHeader("Wired USB connection diagnostics",
                "Android USB state, HID transport counters and recent events", wiredDiagnosticsPanel));
        wiredDiagnosticsView = text("", 11, colorTextSecondary);
        wiredDiagnosticsView.setTypeface(Typeface.MONOSPACE);
        wiredDiagnosticsView.setTextIsSelectable(true);
        wiredDiagnosticsView.setPadding(0, dp(8), 0, dp(8));
        wiredDiagnosticsScroll = new ScrollView(this);
        wiredDiagnosticsScroll.setFillViewport(true);
        wiredDiagnosticsScroll.setNestedScrollingEnabled(true);
        wiredDiagnosticsScroll.addView(wiredDiagnosticsView, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));
        wiredDiagnosticsPanel.addView(wiredDiagnosticsScroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(240)));
        root.addView(wiredDiagnosticsPanel, match(dp(8)));

        LinearLayout directBt = card();
        directBt.addView(panelHeader("DualSense direct Bluetooth controllers",
                "Use haptics and adaptive triggers with a controller paired to Bluetooth", directBt));
        LinearLayout directBtStateRow = horizontal();
        directBtStateRow.setGravity(Gravity.CENTER_VERTICAL);
        directBtStateRow.setPadding(0, dp(8), 0, dp(2));
        TextView directBtIcon = text("ðŸŽ®", 30, colorOnSurface);
        directBtIcon.setGravity(Gravity.CENTER);
        directBtStateRow.addView(directBtIcon, new LinearLayout.LayoutParams(dp(52), dp(52)));
        LinearLayout directBtTexts = vertical();
        directBtStatusTitle = text("No direct Bluetooth DualSense connected", 18, colorOnSurface);
        directBtStatusTitle.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        directBtStatusDetails = text("", 13, colorTextSecondary);
        directBtStatusDetails.setPadding(0, dp(3), 0, 0);
        directBtTexts.addView(directBtStatusTitle);
        directBtTexts.addView(directBtStatusDetails);
        directBtStateRow.addView(directBtTexts, weighted());
        directBt.addView(directBtStateRow);
        TextView directBtHint = text("Pair the controller with Android Bluetooth. No Pico or USB adapter is needed.",
                12, colorTextSecondary);
        directBtHint.setPadding(0, dp(2), 0, dp(4));
        directBt.addView(directBtHint);
        LinearLayout directBtBody = contentColumn();
        directBt.addView(directBtBody);
        LinearLayout directHapticsGroup = outlinedGroup();
        TextView directHapticsTitle = text("Full-band haptics", 15, colorOnSurface);
        directHapticsTitle.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        directHapticsTitle.setPadding(0, 0, 0, dp(2));
        directHapticsGroup.addView(directHapticsTitle);
        directHapticsGroup.addView(centeredActionButton("Test full-band haptics", true,
                () -> startDirectBtHapticsTest()));
        directBtBody.addView(directHapticsGroup, match(dp(6)));
        LinearLayout directTriggerGroup = outlinedGroup();
        LinearLayout directTriggerDependents = vertical();
        directTriggerDependents.setPadding(0, dp(4), 0, 0);
        directBtTriggerTestSwitch = addSwitchRow(directTriggerGroup, "Adaptive trigger test",
                "Test how L2 and R2 feel with a manual effect", false, (button, checked) ->
                        {
                            setDependentGroupEnabled(directTriggerDependents, checked);
                            setDirectBtTriggerTest(checked);
                        });
        directBtTriggerModeSpinner = spinner(new String[]{"Feedback", "Weapon", "Vibration"});
        directBtTriggerTargetSpinner = spinner(new String[]{"Both triggers", "L2 only", "R2 only"});
        directTriggerDependents.addView(selectRow("Effect", directBtTriggerModeSpinner));
        directTriggerDependents.addView(selectRow("Apply to", directBtTriggerTargetSpinner));
        AdapterView.OnItemSelectedListener directBtTriggerListener = new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (directBtTriggerTestSwitch != null && directBtTriggerTestSwitch.isChecked()) {
                    setDirectBtTriggerTest(true);
                }
            }
            @Override public void onNothingSelected(AdapterView<?> parent) { }
        };
        directBtTriggerModeSpinner.setOnItemSelectedListener(directBtTriggerListener);
        directBtTriggerTargetSpinner.setOnItemSelectedListener(directBtTriggerListener);
        directTriggerGroup.addView(directTriggerDependents);
        setDependentGroupEnabled(directTriggerDependents, false);
        directBtBody.addView(directTriggerGroup, match(dp(6)));
        directBtResult = text("Direct Bluetooth test path idle.", 13, colorTextSecondary);
        directBtResult.setPadding(0, dp(4), 0, dp(2));
        directBtBody.addView(directBtResult);
        LinearLayout directInputGroup = outlinedGroup();
        LinearLayout directLiveDependents = vertical();
        directLiveDependents.setPadding(0, dp(4), 0, 0);
        directBtTriggerLive = text("Live controls: move sticks/triggers or press buttons\n" +
                "Sticks L 0.00,0.00 | R 0.00,0.00\n" +
                "Triggers L2 0.00 (0/255) | R2 0.00 (0/255)\nButtons none", 14, colorOnSurface);
        directBtTriggerLive.setTypeface(Typeface.MONOSPACE);
        directBtTriggerLive.setPadding(0, dp(4), 0, dp(2));
        directLiveDependents.addView(directBtTriggerLive);
        directBtInputTestSwitch = addSwitchRow(directInputGroup, "Controller input test",
                "Show live sticks, triggers and buttons below", false, (button, checked) -> {
                    directBtInputTestActive = checked;
                    setDependentGroupEnabled(directLiveDependents, checked);
                    if (!checked) {
                        directBtButtonsDown.clear();
                        directBtLeftX = directBtLeftY = directBtRightX = directBtRightY = 0f;
                        directBtLeftTrigger = directBtRightTrigger = 0f;
                        refreshDirectBtLiveText();
                    }
                });
        directInputGroup.addView(directLiveDependents);
        setDependentGroupEnabled(directLiveDependents, false);
        directBtBody.addView(directInputGroup, match(dp(6)));
        root.addView(directBt, match(dp(12)));

        LinearLayout connection = card();
        LinearLayout stateRow = horizontal();
        stateRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView controllerIcon = text("ðŸŽ®", 30, colorOnSurface);
        controllerIcon.setGravity(Gravity.CENTER);
        stateRow.addView(controllerIcon, new LinearLayout.LayoutParams(dp(52), dp(52)));
        LinearLayout stateTexts = vertical();
        statusTitle = text(getString(R.string.dualsense_bridge_not_connected), 18, colorOnSurface);
        statusTitle.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        statusDetails = text("", 13, colorTextSecondary);
        statusDetails.setPadding(0, dp(3), 0, 0);
        stateTexts.addView(statusTitle);
        stateTexts.addView(statusDetails);
        stateRow.addView(stateTexts, weighted());
        batteryView = pill("--%");
        stateRow.addView(batteryView);
        connection.addView(stateRow);

        LinearLayout batteryLedRow = horizontal();
        batteryLedRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout batteryLedText = vertical();
        TextView batteryLedTitle = text(getString(R.string.dualsense_bridge_battery_led),
                15, colorOnSurface);
        batteryLedTitle.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        batteryLedText.addView(batteryLedTitle);
        batteryLedText.addView(text(getString(R.string.dualsense_bridge_battery_led_summary),
                12, colorTextSecondary));
        batteryLedRow.addView(batteryLedText, weighted());
        Switch batteryLedSwitch = new Switch(this);
        batteryLedSwitch.setContentDescription(getString(R.string.dualsense_bridge_battery_led));
        batteryLedSwitch.setChecked(DualSenseBridge.isBatteryLedEnabled(this));
        batteryLedSwitch.setOnCheckedChangeListener((button, checked) ->
                DualSenseBridge.setBatteryLedEnabled(checked));
        batteryLedRow.addView(batteryLedSwitch);
        batteryLedRow.setPadding(0, dp(12), 0, dp(2));
        connection.addView(batteryLedRow);

        LinearLayout lowBatteryRow = horizontal();
        lowBatteryRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout lowBatteryText = vertical();
        TextView lowBatteryTitle = text(getString(R.string.dualsense_bridge_low_battery_blink),
                15, colorOnSurface);
        lowBatteryTitle.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        lowBatteryText.addView(lowBatteryTitle);
        lowBatteryText.addView(text(getString(R.string.dualsense_bridge_low_battery_blink_summary),
                12, colorTextSecondary));
        lowBatteryRow.addView(lowBatteryText, weighted());
        Switch lowBatterySwitch = new Switch(this);
        lowBatterySwitch.setContentDescription(
                getString(R.string.dualsense_bridge_low_battery_blink));
        lowBatterySwitch.setChecked(DualSenseBridge.isLowBatteryBlinkEnabled(this));
        lowBatterySwitch.setOnCheckedChangeListener((button, checked) ->
                DualSenseBridge.setLowBatteryBlinkEnabled(checked));
        lowBatteryRow.addView(lowBatterySwitch);
        lowBatteryRow.setPadding(0, dp(12), 0, dp(2));
        connection.addView(lowBatteryRow);

        String[] hciProfiles = {
                "Auto (recommended)",
                "Profile 1 Â· Generic HCI",
                "Profile 2 Â· CSR HCI (0A12:0001)",
                "Profile 3 Â· Realtek HCI (0BDA:A760)"
        };
        Spinner hciProfile = spinner(hciProfiles);
        int requestedProfile = DualSenseBridge.requestedHciProfile();
        hciProfile.setSelection(requestedProfile >= 0 && requestedProfile < hciProfiles.length ?
                requestedProfile : DualSenseBridge.HCI_PROFILE_AUTO);
        final boolean[] bindingHciProfile = {true};
        hciProfile.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View view,
                                                 int position, long id) {
                if (bindingHciProfile[0]) {
                    bindingHciProfile[0] = false;
                    return;
                }
                if (position != DualSenseBridge.requestedHciProfile()) {
                    DualSenseBridge.setHciProfile(DualSenseBridgeActivity.this, position);
                }
            }

            @Override public void onNothingSelected(AdapterView<?> parent) { }
        });
        connection.addView(labelled("Bluetooth adapter profile", hciProfile));
        TextView profileHint = text("Profiles 2 and 3 are isolated from the proven Generic HCI path. " +
                "Auto selects the matching profile only for its known adapter.", 12, colorTextSecondary);
        profileHint.setPadding(0, dp(1), 0, dp(6));
        connection.addView(profileHint);

        Button scan = responsiveActionButton(getString(R.string.dualsense_bridge_scan), true,
                () -> DualSenseBridge.scan(this));
        scan.setCompoundDrawablesWithIntrinsicBounds(android.R.drawable.ic_menu_search, 0, 0, 0);
        scan.setCompoundDrawablePadding(dp(9));
        connection.addView(scan, match(dp(14)));

        LinearLayout secondaryActions = horizontal();
        secondaryActions.addView(responsiveActionButton(
                getString(R.string.dualsense_bridge_reset_adapter), false,
                () -> DualSenseBridge.reset(this)), weightedWithMargin());
        secondaryActions.addView(responsiveActionButton(
                getString(R.string.dualsense_bridge_disconnect), false,
                DualSenseBridge::disconnectBridge), weightedWithMargin());
        connection.addView(secondaryActions);
        root.addView(connection, match(dp(12)));

        root.addView(sectionTitle(getString(R.string.dualsense_bridge_devices_title),
                getString(R.string.dualsense_bridge_devices_summary)));
        deviceContainer = vertical();
        root.addView(deviceContainer);

        LinearLayout microphoneTestLauncher = horizontal();
        microphoneTestLauncher.setGravity(Gravity.CENTER_VERTICAL);
        TextView microphoneTestHint = text("DualSense Bluetooth microphone diagnostic", 13,
                colorTextSecondary);
        microphoneTestLauncher.addView(microphoneTestHint, weighted());
        microphoneTestLauncher.addView(iconButton(android.R.drawable.ic_btn_speak_now,
                "Open DualSense microphone test", v -> togglePanel(microphoneTestPanel)));
        root.addView(microphoneTestLauncher, match(dp(4)));

        microphoneTestPanel = buildMicrophoneTestPanel();
        microphoneTestPanel.setVisibility(View.GONE);
        root.addView(microphoneTestPanel, match(dp(8)));

        diagnosticsPanel = card();
        diagnosticsPanel.setVisibility(View.GONE);
        diagnosticsPanel.addView(panelHeader(getString(R.string.dualsense_bridge_diagnostics),
                getString(R.string.dualsense_bridge_diagnostics_summary), diagnosticsPanel));
        inputView = text("", 13, colorOnSurface);
        inputView.setPadding(0, dp(8), 0, dp(12));
        diagnosticsPanel.addView(inputView);
        logView = text("", 11, colorTextSecondary);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setTextIsSelectable(true);
        logScroll = new ScrollView(this);
        logScroll.setFillViewport(true);
        logScroll.setNestedScrollingEnabled(true);
        logScroll.addView(logView, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT,
                ScrollView.LayoutParams.WRAP_CONTENT));
        diagnosticsPanel.addView(logScroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(220)));
        root.addView(diagnosticsPanel, match(dp(12)));

        toolsPanel = buildToolsPanel();
        toolsPanel.setVisibility(View.GONE);
        root.addView(toolsPanel, match(dp(12)));
        return pageScroll;
    }

    private LinearLayout buildCompanionTriggerLab() {
        LinearLayout panel = card();
        panel.addView(panelHeader("Companion adaptive trigger lab",
                "Custom adaptive-trigger effects via the DS5_Bridge companion", panel));
        TextView description = text("Start is the trigger-travel position. Wall is the wall position for weapon " +
                "effects or frequency for vibration. Force is the effect strength. Preview lasts 2.5 seconds; " +
                "Apply persists until reset or a game overrides it.", 13, colorTextSecondary);
        description.setPadding(0, dp(8), 0, dp(4));
        panel.addView(description);
        companionTriggerModeSpinner = spinner(new String[]{"Feedback", "Weapon", "Vibration"});
        panel.addView(labelled("Effect mode", companionTriggerModeSpinner));
        companionTriggerTargetSpinner = spinner(new String[]{"Both triggers (L2 + R2)", "L2 only", "R2 only"});
        panel.addView(labelled("Target", companionTriggerTargetSpinner));
        TextView startLabel = text("Start position: 25%", 13, colorOnSurface);
        panel.addView(startLabel);
        companionTriggerStartBar = slider(100, 25, progress ->
                startLabel.setText("Start position: " + progress + "%"));
        panel.addView(companionTriggerStartBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView wallLabel = text("Wall / frequency: 70%", 13, colorOnSurface);
        wallLabel.setPadding(0, dp(4), 0, 0);
        panel.addView(wallLabel);
        companionTriggerWallBar = slider(100, 70, progress ->
                wallLabel.setText("Wall / frequency: " + progress + "%"));
        panel.addView(companionTriggerWallBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView forceLabel = text("Force / strength: 80%", 13, colorOnSurface);
        forceLabel.setPadding(0, dp(4), 0, 0);
        panel.addView(forceLabel);
        companionTriggerForceBar = slider(100, 80, progress ->
                forceLabel.setText("Force / strength: " + progress + "%"));
        panel.addView(companionTriggerForceBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout actions = horizontal();
        actions.addView(actionButton("Preview custom effect (2.5 s)", false,
                view -> startCompanionCustomTrigger(true)), weightedWithMargin());
        actions.addView(actionButton("Apply custom effect", false,
                view -> startCompanionCustomTrigger(false)), weightedWithMargin());
        panel.addView(actions, match(dp(4)));
        companionTriggerLabStatus = text("Custom trigger lab idle.", 13, colorTextSecondary);
        companionTriggerLabStatus.setPadding(0, dp(4), 0, 0);
        panel.addView(companionTriggerLabStatus);
        return panel;
    }

    private LinearLayout buildMicrophoneTestPanel() {
        LinearLayout panel = card();
        panel.addView(panelHeader("Bluetooth microphone test",
                "Local recording only. It does not send audio to the host.", panel));
        TextView description = text("Records the raw DualSense Bluetooth microphone, " +
                "decodes it locally, then plays it through this phone's media output. " +
                "Live monitor bypasses recording and host forwarding.",
                13, colorTextSecondary);
        description.setPadding(0, dp(8), 0, dp(5));
        panel.addView(description);

        microphoneTestStatus = text("Idle", 13, colorOnSurface);
        microphoneTestStatus.setPadding(0, dp(6), 0, dp(4));
        panel.addView(microphoneTestStatus);

        LinearLayout actions = horizontal();
        microphoneRecordButton = actionButton("Start recording", true, view -> {
            if (DualSenseBluetoothMicrophoneTest.isRecording()) {
                DualSenseBluetoothMicrophoneTest.stopRecording();
            } else {
                DualSenseBluetoothMicrophoneTest.startRecording();
            }
            refreshMicrophoneTest();
        });
        actions.addView(microphoneRecordButton, weightedWithMargin());
        microphonePlaybackButton = actionButton("Play on phone", false, view -> {
            DualSenseBluetoothMicrophoneTest.playRecording(this);
            refreshMicrophoneTest();
        });
        actions.addView(microphonePlaybackButton, weightedWithMargin());
        panel.addView(actions, match(dp(4)));
        microphoneMonitorButton = actionButton("Start live monitor", false, view -> {
            if (DualSenseBluetoothMicrophoneTest.isLiveMonitoring()) {
                DualSenseBluetoothMicrophoneTest.stopLiveMonitor();
            } else {
                DualSenseBluetoothMicrophoneTest.startLiveMonitor(this);
            }
            refreshMicrophoneTest();
        });
        panel.addView(microphoneMonitorButton, match(dp(4)));
        Button clear = actionButton("Clear recording", false, view -> {
            DualSenseBluetoothMicrophoneTest.clear();
            refreshMicrophoneTest();
        });
        panel.addView(clear, match(dp(4)));
        return panel;
    }

    private LinearLayout buildToolsPanel() {
        LinearLayout output = card();
        output.addView(panelHeader("Controller test tools",
                "LED, adaptive trigger and vibration tests", output));
        output.addView(colorSlider("Red", 0, value -> red = value));
        output.addView(colorSlider("Green", 80, value -> green = value));
        output.addView(colorSlider("Blue", 255, value -> blue = value));
        output.addView(actionButton("Apply light color", false, view -> applyTestColor()), match(dp(8)));

        String[] modes = {"Off", "Resistance", "Vibration"};
        Spinner leftTrigger = spinner(modes);
        Spinner rightTrigger = spinner(modes);
        output.addView(labelled("Left adaptive trigger", leftTrigger));
        output.addView(labelled("Right adaptive trigger", rightTrigger));
        SeekBar strength = new SeekBar(this);
        strength.setMax(100);
        strength.setProgress(60);
        output.addView(labelled("Trigger strength", strength));
        output.addView(actionButton("Apply adaptive triggers", false, view ->
                applyTestAdaptiveTriggers(leftTrigger.getSelectedItemPosition(),
                        rightTrigger.getSelectedItemPosition(), strength.getProgress())), match(dp(8)));

        LinearLayout rumble = horizontal();
        rumble.addView(actionButton("Soft vibration", false,
                view -> testRumble(90, 30)), weightedWithMargin());
        rumble.addView(actionButton("Strong vibration", false,
                view -> testRumble(220, 150)), weightedWithMargin());
        output.addView(rumble, match(dp(8)));
        return output;
    }

    private void refresh() {
        if (statusTitle == null) return;
        refreshMicrophoneTest();
        refreshUsbBridgeCard();
        refreshWiredDiagnostics();
        refreshDirectBtCard();
        boolean connected = DualSenseBridge.getControllerConnected();
        DualSenseInput input = DualSenseBridge.getLatestInput();
        statusTitle.setText(connected ? R.string.dualsense_bridge_connected :
                R.string.dualsense_bridge_not_connected);
        statusTitle.setTextColor(connected ? colorConnected : colorOnSurface);
        statusDetails.setText(DualSenseBridge.getStatus() + "\nAdapter profile: " +
                DualSenseBridge.activeHciProfileName());
        if (connected && input.getBatteryPercent() >= 0) {
            batteryView.setVisibility(View.VISIBLE);
            batteryView.setText(input.getBatteryPercent() + "%  " + input.getBatteryStatus());
        } else {
            batteryView.setVisibility(View.GONE);
        }
        inputView.setText("Input packets: " + DualSenseBridge.getInputPacketCount() +
            "\nSticks: " + input.getLeftX() + ", " + input.getLeftY() + "  |  " +
            input.getRightX() + ", " + input.getRightY() +
            "\nTriggers: " + input.getLeftTrigger() + " / " + input.getRightTrigger() +
            "\nButtons: " + input.getPressed() +
            "\nAudio/HD haptics: " + DualSenseAudioBridge.diagnostics());
        List<HciUsbController.HciDevice> devices = DualSenseBridge.getDevices();
        StringBuilder signature = new StringBuilder();
        signature.append("connected=").append(connected).append(';');
        for (HciUsbController.HciDevice device : devices) {
            signature.append(device.getAddress()).append('|')
                    .append(device.getPaired()).append('|')
                    .append(device.getState()).append('|')
                    .append(device.getRssi()).append('|')
                    .append(device.getName()).append(';');
        }
        if (signature.toString().equals(lastDeviceSignature)) {
            scheduleMicrophoneTestRefresh();
            return;
        }
        lastDeviceSignature = signature.toString();
        deviceContainer.removeAllViews();
        if (devices.isEmpty()) {
            LinearLayout empty = card();
            empty.addView(text(getString(R.string.dualsense_bridge_no_controllers), 16, colorOnSurface));
            TextView hint = text(getString(R.string.dualsense_bridge_pairing_hint),
                    13, colorTextSecondary);
            hint.setPadding(0, dp(5), 0, 0);
            empty.addView(hint);
            deviceContainer.addView(empty, match(dp(6)));
        }
        for (HciUsbController.HciDevice device : devices) {
            LinearLayout row = card();
            LinearLayout top = horizontal();
            top.setGravity(Gravity.CENTER_VERTICAL);
            TextView icon = text("ðŸŽ®", 23, colorOnSurface);
            top.addView(icon, new LinearLayout.LayoutParams(dp(42), dp(42)));
            LinearLayout labels = vertical();
            TextView name = text(device.getName(), 16, colorOnSurface);
            name.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            labels.addView(name);
            labels.addView(text(device.getAddress(), 12, colorTextSecondary));
            top.addView(labels, weighted());
            row.addView(top);
            String detail = device.getState() +
                    (device.getRssi() != null ? "  â€¢  Signal " + device.getRssi() + " dBm" : "");
            TextView deviceState = text(detail, 13, colorTextSecondary);
            deviceState.setPadding(dp(42), dp(5), 0, 0);
            row.addView(deviceState);
            LinearLayout deviceActions = horizontal();
            deviceActions.setPadding(dp(42), dp(10), 0, 0);
            deviceActions.addView(responsiveActionButton(
                    getString(R.string.dualsense_bridge_connect), false,
                    () -> DualSenseBridge.reconnect(device.getAddress(), device.getName())),
                    weightedWithMargin());
            if (device.getPaired()) {
                deviceActions.addView(actionButton(getString(R.string.dualsense_bridge_forget), false,
                        view -> DualSenseBridge.forgetDevice(device.getAddress())),
                        weightedWithMargin());
            }
            row.addView(deviceActions);
            deviceContainer.addView(row, match(dp(6)));
        }
        scheduleMicrophoneTestRefresh();
    }

    private void scheduleMicrophoneTestRefresh() {
        if ((microphoneTestPanel != null &&
                (microphoneTestPanel.getVisibility() == View.VISIBLE ||
                        (DualSenseBluetoothMicrophoneTest.isRecording() ||
                                DualSenseBluetoothMicrophoneTest.isLiveMonitoring()))) ||
                (wiredDiagnosticsPanel != null &&
                        wiredDiagnosticsPanel.getVisibility() == View.VISIBLE)) {
            mainHandler.removeCallbacks(refreshRunnable);
            mainHandler.postDelayed(refreshRunnable, 250L);
        }
    }

    private void refreshMicrophoneTest() {
        if (microphoneTestStatus == null) return;
        boolean recording = DualSenseBluetoothMicrophoneTest.isRecording();
        boolean monitoring = DualSenseBluetoothMicrophoneTest.isLiveMonitoring();
        microphoneTestStatus.setText(DualSenseBluetoothMicrophoneTest.status());
        microphoneRecordButton.setText(recording ? "Stop recording" : "Start recording");
        microphoneRecordButton.setEnabled(!monitoring);
        microphoneMonitorButton.setText(monitoring ? "Stop live monitor" : "Start live monitor");
        microphoneMonitorButton.setEnabled(!recording);
        microphonePlaybackButton.setEnabled(!recording && !monitoring &&
                DualSenseBluetoothMicrophoneTest.hasRecording());
    }

    private View panelHeader(String title, String subtitle, View panel) {
        LinearLayout row = horizontal();
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout labels = vertical();
        TextView heading = text(title, 18, colorOnSurface);
        heading.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        labels.addView(heading);
        labels.addView(text(subtitle, 12, colorTextSecondary));
        row.addView(labels, weighted());
        row.addView(iconButton(android.R.drawable.ic_menu_close_clear_cancel,
                "Close", v -> panel.setVisibility(View.GONE)));
        return row;
    }

    private View panelHeaderWithDiagnostics(String title, String subtitle, View panel,
                                            View.OnClickListener diagnosticsAction) {
        LinearLayout row = horizontal();
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout labels = vertical();
        TextView heading = text(title, 18, colorOnSurface);
        heading.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        labels.addView(heading);
        labels.addView(text(subtitle, 12, colorTextSecondary));
        row.addView(labels, weighted());
        row.addView(iconButton(android.R.drawable.ic_menu_info_details,
                "Wired USB connection diagnostics", diagnosticsAction));
        row.addView(iconButton(android.R.drawable.ic_menu_close_clear_cancel,
                "Close", v -> panel.setVisibility(View.GONE)));
        return row;
    }

    private View sectionTitle(String title, String subtitle) {
        LinearLayout section = vertical();
        section.setPadding(dp(3), dp(14), dp(3), dp(8));
        TextView heading = text(title, 14, colorPrimary);
        heading.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        section.addView(heading);
        section.addView(text(subtitle, 12, colorTextSecondary));
        return section;
    }

    private void togglePanel(View panel) {
        panel.setVisibility(panel.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
        if (panel.getVisibility() == View.VISIBLE) panel.requestFocus();
        if (panel == microphoneTestPanel) refresh();
    }

    private boolean useWiredTestPath() {
        return !DualSenseBridge.getControllerConnected() && !findWiredUsbBridges().isEmpty();
    }

    private boolean useDirectBtTestPath() {
        return !DualSenseBridge.getControllerConnected() && findWiredUsbBridges().isEmpty()
                && directBtAvailable;
    }

    private void applyTestColor() {
        if (useWiredTestPath()) {
            DualSenseWiredOutput.sendLed((byte) red, (byte) green, (byte) blue);
        } else if (useDirectBtTestPath()) {
            DirectDualSenseBt.sendLed(this, (byte) red, (byte) green, (byte) blue);
        } else {
            DualSenseBridge.sendLed((byte) red, (byte) green, (byte) blue);
        }
    }

    private void applyTestAdaptiveTriggers(int leftMode, int rightMode, int strength) {
        if (useWiredTestPath()) {
            DualSenseWiredOutput.setTestAdaptiveTriggers(leftMode, rightMode, strength);
        } else if (useDirectBtTestPath()) {
            DirectDualSenseBtTriggerTest.applySimpleModes(this, leftMode, rightMode, strength);
        } else {
            DualSenseBridge.setAdaptiveTriggers(leftMode, rightMode, strength);
        }
    }

    private void testRumble(int low, int high) {
        if (useWiredTestPath()) {
            DualSenseWiredOutput.sendRumble((short) (low << 8), (short) (high << 8));
            mainHandler.postDelayed(() -> DualSenseWiredOutput.sendRumble((short) 0, (short) 0), 500);
        } else if (useDirectBtTestPath()) {
            DirectDualSenseBt.sendRumble(this, (short) (low << 8), (short) (high << 8));
            mainHandler.postDelayed(() -> DirectDualSenseBt.sendRumble(this, (short) 0, (short) 0), 500);
        } else {
            DualSenseBridge.sendRumble((short) (low << 8), (short) (high << 8));
            mainHandler.postDelayed(() -> DualSenseBridge.sendRumble((short) 0, (short) 0), 500);
        }
    }

    private void refreshDirectBtCard() {
        if (directBtStatusTitle == null || directBtStatusDetails == null) return;
        if (!directBtProbeInFlight.compareAndSet(false, true)) return;
        // The hidden Bluetooth profile proxy must be requested on a Looper
        // thread. Give the asynchronous HID_HOST callback a short window before
        // reading the connection snapshot on a background probe thread.
        DirectDualSenseBt.warmUp(this);
        Thread probe = new Thread(() -> {
            try { Thread.sleep(350L); } catch (InterruptedException ignored) { }
            boolean connected = false;
            try {
                connected = DirectDualSenseBt.isDirectHidConnected(getApplicationContext());
            } catch (Throwable t) {
                connected = false;
            }
            final boolean result = connected;
            mainHandler.post(() -> {
                directBtAvailable = result;
                directBtProbeInFlight.set(false);
                if (isFinishing() || isDestroyed() || directBtStatusTitle == null) return;
                directBtStatusTitle.setText(result ? "DualSense Bluetooth connected" : "No direct Bluetooth DualSense connected");
                directBtStatusTitle.setTextColor(result ? colorConnected : colorOnSurface);
                directBtStatusDetails.setText(result
                        ? "Connected through Android Bluetooth"
                        : "Pair the controller in Android Bluetooth settings");
            });
        }, "DirectBtSettingsProbe");
        probe.setDaemon(true);
        probe.start();
    }

    private void startDirectBtHapticsTest() {
        if (!directBtAvailable) {
            directBtResult.setText("No direct Bluetooth DualSense connected.");
            return;
        }
        if (DirectDualSenseBtLocalHaptics.isRunning()) {
            directBtResult.setText("Direct Bluetooth haptics test is already running...");
            return;
        }
        int frequencyHz = companionFrequencyBar.getProgress() + 40;
        int amplitudePercent = companionAmplitudeBar.getProgress() + 5;
        if (!DirectDualSenseBtLocalHaptics.startFullBandTest(getApplicationContext(),
                frequencyHz, amplitudePercent, 2200L)) {
            directBtResult.setText("Direct Bluetooth haptics test is already running...");
            return;
        }
        directBtResult.setText("Direct Bluetooth full-band haptics: " + frequencyHz + " Hz, " +
                amplitudePercent + "% for 2.2 s...");
        mainHandler.postDelayed(() -> {
            directBtResult.setText(DirectDualSenseBtLocalHaptics.getLastResult());
            refresh();
        }, 3600);
    }

    private void testDirectBtTrigger(int mode, String label) {
        boolean applied = DirectDualSenseBtTriggerTest.applyBuiltIn(this, mode, 80);
        String result = applied
                ? "Direct Bluetooth trigger test applied: " + label + " (both triggers, strength 80%)"
                : "Direct Bluetooth trigger test failed: no active direct Bluetooth output";
        directBtResult.setText(result);
    }

    private void resetDirectBtTriggers() {
        boolean applied = DirectDualSenseBtTriggerTest.reset(this);
        directBtResult.setText(applied
                ? "Direct Bluetooth adaptive triggers reset."
                : "Direct Bluetooth trigger reset failed: no active direct Bluetooth output");
    }

    /** True while a test toggle wants exclusive ownership of controller input. */
    private boolean shouldCaptureControllerEvents() {
        return wiredInputTestActive || directBtInputTestActive ||
                (wiredTriggerTestSwitch != null && wiredTriggerTestSwitch.isChecked()) ||
                (directBtTriggerTestSwitch != null && directBtTriggerTestSwitch.isChecked());
    }

    private boolean isControllerEventSource(int source) {
        return (source & (InputDevice.SOURCE_GAMEPAD | InputDevice.SOURCE_JOYSTICK |
                InputDevice.SOURCE_TOUCHPAD)) != 0;
    }

    @Override public boolean dispatchGenericMotionEvent(MotionEvent event) {
        if (shouldCaptureControllerEvents() && isControllerEventSource(event.getSource())) {
            observeControllerMotion(event);
            return true;
        }
        return super.dispatchGenericMotionEvent(event);
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (shouldCaptureControllerEvents() && isControllerEventSource(event.getSource())) {
            if (event.getAction() == KeyEvent.ACTION_DOWN || event.getAction() == KeyEvent.ACTION_UP) {
                observeControllerKey(event);
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    private void observeControllerMotion(MotionEvent event) {
        if (directBtInputTestActive && directBtAvailable && directBtTriggerLive != null) {
            // DualSense exposes analog L2/R2 as LTRIGGER/RTRIGGER on most
            // Android builds; BRAKE/GAS is the fallback mapping used by the
            // controller handler. Show whichever pair carries the movement.
            float lt = Math.max(event.getAxisValue(MotionEvent.AXIS_LTRIGGER),
                    event.getAxisValue(MotionEvent.AXIS_BRAKE));
            float rt = Math.max(event.getAxisValue(MotionEvent.AXIS_RTRIGGER),
                    event.getAxisValue(MotionEvent.AXIS_GAS));
            lt = Math.max(0f, Math.min(1f, lt));
            rt = Math.max(0f, Math.min(1f, rt));
            directBtLeftX = event.getAxisValue(MotionEvent.AXIS_X);
            directBtLeftY = event.getAxisValue(MotionEvent.AXIS_Y);
            // Android maps the right stick to Z/RZ on most pads, but some
            // controllers/stacks expose RX/RY. Pick whichever pair carries
            // the larger movement while still reporting zero at rest.
            float rx1 = event.getAxisValue(MotionEvent.AXIS_RX);
            float ry1 = event.getAxisValue(MotionEvent.AXIS_RY);
            float rx2 = event.getAxisValue(MotionEvent.AXIS_Z);
            float ry2 = event.getAxisValue(MotionEvent.AXIS_RZ);
            if ((rx2 * rx2 + ry2 * ry2) > (rx1 * rx1 + ry1 * ry1)) {
                directBtRightX = rx2;
                directBtRightY = ry2;
            } else {
                directBtRightX = rx1;
                directBtRightY = ry1;
            }
            directBtLeftTrigger = lt;
            directBtRightTrigger = rt;
            refreshDirectBtLiveText();
        }
        if (!wiredInputTestActive) return;
        String value = String.format(Locale.US,
                "Sticks  L %.2f,%.2f  R %.2f,%.2f\nTriggers  L %.2f  R %.2f\nHat %.0f,%.0f",
                event.getAxisValue(MotionEvent.AXIS_X), event.getAxisValue(MotionEvent.AXIS_Y),
                event.getAxisValue(MotionEvent.AXIS_RX), event.getAxisValue(MotionEvent.AXIS_RY),
                event.getAxisValue(MotionEvent.AXIS_LTRIGGER), event.getAxisValue(MotionEvent.AXIS_RTRIGGER),
                event.getAxisValue(MotionEvent.AXIS_HAT_X), event.getAxisValue(MotionEvent.AXIS_HAT_Y));
        wiredInputStatus.setText(value);
    }

    private void observeControllerKey(KeyEvent event) {
        int keyCode = event.getKeyCode();
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        if (directBtInputTestActive && directBtAvailable && directBtTriggerLive != null) {
            boolean changed = down ? directBtButtonsDown.add(keyCode)
                    : directBtButtonsDown.remove(keyCode);
            if (changed) refreshDirectBtLiveText();
        }
        if (wiredInputTestActive) {
            wiredInputStatus.setText((down ? "Button pressed: " : "Button released: ") +
                    KeyEvent.keyCodeToString(keyCode) +
                    (down ? "\nMove sticks/triggers or press another button." : ""));
        }
    }

    @Override public boolean onGenericMotionEvent(MotionEvent event) {
        if (shouldCaptureControllerEvents()) {
            observeControllerMotion(event);
            return true;
        }
        return super.onGenericMotionEvent(event);
    }

    @Override public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (shouldCaptureControllerEvents() && isControllerEventSource(event.getSource())) {
            observeControllerKey(event);
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (shouldCaptureControllerEvents() && isControllerEventSource(event.getSource())) {
            observeControllerKey(event);
            return true;
        }
        return super.onKeyUp(keyCode, event);
    }

    /**
     * Leaving settings ends every active controller test immediately. This
     * also removes physical trigger effects so they do not persist after the
     * user navigates away.
     */
    @Override protected void onPause() {
        if (wiredInputTestSwitch != null && wiredInputTestSwitch.isChecked()) {
            wiredInputTestSwitch.setChecked(false);
        }
        if (directBtInputTestSwitch != null && directBtInputTestSwitch.isChecked()) {
            directBtInputTestSwitch.setChecked(false);
        }
        if (wiredTriggerTestSwitch != null && wiredTriggerTestSwitch.isChecked()) {
            wiredTriggerTestSwitch.setChecked(false);
        }
        if (directBtTriggerTestSwitch != null && directBtTriggerTestSwitch.isChecked()) {
            directBtTriggerTestSwitch.setChecked(false);
        }
        super.onPause();
    }

    private void refreshDirectBtLiveText() {
        if (directBtTriggerLive == null) return;
        StringBuilder buttons = new StringBuilder();
        for (Integer code : directBtButtonsDown) {
            if (buttons.length() > 0) buttons.append(", ");
            buttons.append(KeyEvent.keyCodeToString(code).replace("KEYCODE_", ""));
        }
        if (buttons.length() == 0) buttons.append("none");
        directBtTriggerLive.setText(String.format(Locale.US,
                "Live controls: move sticks/triggers or press buttons\n" +
                        "Sticks L %.2f,%.2f | R %.2f,%.2f\n" +
                        "Triggers L2 %.2f (%d/255) | R2 %.2f (%d/255)\nButtons %s",
                directBtLeftX, directBtLeftY, directBtRightX, directBtRightY,
                directBtLeftTrigger, Math.round(directBtLeftTrigger * 255f),
                directBtRightTrigger, Math.round(directBtRightTrigger * 255f), buttons));
    }

    private void testWiredRumble() {
        if (!DualSenseWiredOutput.sendRumble((short) (180 << 8), (short) (90 << 8))) {
            DualSenseWiredOutput.requestUsbPermissionIfNeeded();
        }
        mainHandler.postDelayed(() -> DualSenseWiredOutput.sendRumble((short) 0, (short) 0), 500);
        mainHandler.postDelayed(this::refresh, 650);
    }

    private void testWiredMotor(boolean left) {
        short level = (short) (250 << 8);
        if (left) {
            DualSenseWiredOutput.sendRumble(level, (short) 0);
        } else {
            DualSenseWiredOutput.sendRumble((short) 0, level);
        }
        mainHandler.postDelayed(() -> DualSenseWiredOutput.sendRumble((short) 0, (short) 0), 650);
        mainHandler.postDelayed(this::refresh, 800);
    }

    private void startCompanionHapticsTest() {
        int frequencyHz = companionFrequencyBar.getProgress() + 40;
        int amplitudePercent = companionAmplitudeBar.getProgress() + 5;
        if (DualSenseBridgeCompanion.isRunning()) {
            wiredInputStatus.setText("Companion full-band haptics test is already running...");
            return;
        }
        if (!DualSenseBridgeCompanion.startFullBandHapticTest(getApplicationContext(),
                frequencyHz, amplitudePercent, 2200L)) {
            wiredInputStatus.setText("Companion full-band haptics test is already running...");
            return;
        }
        wiredInputStatus.setText("Companion full-band haptics: " + frequencyHz + " Hz, " +
                amplitudePercent + "% for 2.2 s...");
        mainHandler.postDelayed(() -> {
            wiredInputStatus.setText(DualSenseBridgeCompanion.getLastResult());
            refresh();
        }, 2800);
    }

    /** Adaptive trigger toggle for the USB DS5_Bridge companion custom-effect path. */
    private void setWiredCompanionTriggerTest(boolean enabled) {
        if (!enabled) {
            if (DualSenseBridgeCompanion.resetAdaptiveTriggers(getApplicationContext())) {
                wiredInputStatus.setText("Adaptive trigger test off â€” resetting...");
                mainHandler.postDelayed(() -> {
                    wiredInputStatus.setText(DualSenseBridgeCompanion.getLastResult());
                    refresh();
                }, 700);
            } else {
                wiredInputStatus.setText("Companion is busy; try again.");
            }
            return;
        }
        int mode = wiredTriggerModeSpinner != null ? wiredTriggerModeSpinner.getSelectedItemPosition() : 0;
        int target = wiredTriggerTargetSpinner != null ? wiredTriggerTargetSpinner.getSelectedItemPosition() : 0;
        // Companion custom effects use a start position of 25%, wall/frequency
        // of 70%, and force of 80%. Mode/target are the user-facing controls.
        if (DualSenseBridgeCompanion.applyCustomAdaptiveTriggerEffect(
                getApplicationContext(), mode, target, 25, 70, 80)) {
            wiredInputStatus.setText("Adaptive trigger test on â€” applying effect...");
            mainHandler.postDelayed(() -> {
                wiredInputStatus.setText(DualSenseBridgeCompanion.getLastResult());
                refresh();
            }, 700);
        } else {
            wiredInputStatus.setText("Companion is busy; try again.");
        }
    }

    /** Adaptive trigger toggle for a controller paired directly to Android Bluetooth. */
    private void setDirectBtTriggerTest(boolean enabled) {
        if (!enabled) {
            boolean ok = DirectDualSenseBtTriggerTest.reset(this);
            directBtResult.setText(ok
                    ? "Direct Bluetooth adaptive triggers reset."
                    : "Direct Bluetooth trigger reset failed: no active direct Bluetooth output");
            return;
        }
        if (!directBtAvailable) {
            directBtResult.setText("No direct Bluetooth DualSense connected.");
            return;
        }
        int mode = directBtTriggerModeSpinner != null ? directBtTriggerModeSpinner.getSelectedItemPosition() : 0;
        int target = directBtTriggerTargetSpinner != null ? directBtTriggerTargetSpinner.getSelectedItemPosition() : 0;
        boolean ok = DirectDualSenseBtTriggerTest.applyBuiltIn(this, mode, 80, target);
        if (ok) {
            String[] modes = {"Feedback", "Weapon", "Vibration"};
            String[] targets = {"both triggers", "L2 only", "R2 only"};
            directBtResult.setText("Adaptive trigger test active: " +
                    modes[Math.max(0, Math.min(2, mode))] + ", " +
                    targets[Math.max(0, Math.min(2, target))] + ".");
        } else {
            directBtResult.setText("Direct Bluetooth trigger effect failed: no active output.");
        }
    }

    private void startCompanionCustomTrigger(boolean preview) {
        int mode = companionTriggerModeSpinner.getSelectedItemPosition();
        int target = companionTriggerTargetSpinner.getSelectedItemPosition();
        int start = companionTriggerStartBar.getProgress();
        int wall = companionTriggerWallBar.getProgress();
        int force = companionTriggerForceBar.getProgress();
        boolean started = preview
                ? DualSenseBridgeCompanion.startCustomAdaptiveTriggerPreview(
                        getApplicationContext(), mode, target, start, wall, force)
                : DualSenseBridgeCompanion.applyCustomAdaptiveTriggerEffect(
                        getApplicationContext(), mode, target, start, wall, force);
        if (started) {
            companionTriggerLabStatus.setText(preview ? "Sending custom preview..." : "Sending custom apply...");
            mainHandler.postDelayed(() -> {
                String result = DualSenseBridgeCompanion.getLastResult();
                companionTriggerLabStatus.setText(result);
                wiredInputStatus.setText(result);
                refresh();
            }, 700);
        } else {
            companionTriggerLabStatus.setText("Companion operation already running...");
        }
    }

    private void startCompanionTriggerTest(int mode, String label) {
        if (DualSenseBridgeCompanion.startAdaptiveTriggerTest(getApplicationContext(), mode)) {
            wiredInputStatus.setText("Companion adaptive trigger test: " + label + " (both triggers)...");
            mainHandler.postDelayed(() -> {
                wiredInputStatus.setText(DualSenseBridgeCompanion.getLastResult());
                refresh();
            }, 700);
        } else {
            wiredInputStatus.setText("Companion test already running...");
        }
    }

    private void resetCompanionAdaptiveTriggers() {
        if (DualSenseBridgeCompanion.resetAdaptiveTriggers(getApplicationContext())) {
            wiredInputStatus.setText("Resetting companion adaptive triggers...");
            mainHandler.postDelayed(() -> {
                wiredInputStatus.setText(DualSenseBridgeCompanion.getLastResult());
                refresh();
            }, 700);
        } else {
            wiredInputStatus.setText("Companion test already running...");
        }
    }

    private List<UsbDevice> findWiredUsbBridges() {
        UsbManager manager = (UsbManager) getSystemService(Context.USB_SERVICE);
        List<UsbDevice> result = new ArrayList<>();
        if (manager == null) return result;
        for (UsbDevice device : manager.getDeviceList().values()) {
            if (DualSenseWiredOutput.isDirectDualSense(device.getVendorId(), device.getProductId())) {
                result.add(device);
            }
        }
        return result;
    }

    private void toggleWiredDiagnostics() {
        togglePanel(wiredDiagnosticsPanel);
        if (wiredDiagnosticsPanel.getVisibility() == View.VISIBLE) {
            refreshWiredDiagnostics();
            mainHandler.postDelayed(() -> {
                if (pageScroll != null) pageScroll.smoothScrollTo(0, Math.max(0, wiredDiagnosticsPanel.getTop()));
            }, 100);
            mainHandler.removeCallbacks(refreshRunnable);
            mainHandler.postDelayed(refreshRunnable, 250L);
        }
    }

    private String interfaceClassName(int interfaceClass) {
        switch (interfaceClass) {
            case UsbConstants.USB_CLASS_AUDIO: return "AUDIO";
            case UsbConstants.USB_CLASS_HID: return "HID";
            case UsbConstants.USB_CLASS_HUB: return "HUB";
            case UsbConstants.USB_CLASS_VENDOR_SPEC: return "VENDOR";
            default: return "CLASS_" + interfaceClass;
        }
    }

    private void refreshWiredDiagnostics() {
        if (wiredDiagnosticsView == null || wiredDiagnosticsPanel.getVisibility() != View.VISIBLE) return;
        UsbManager manager = (UsbManager) getSystemService(Context.USB_SERVICE);
        List<UsbDevice> bridges = findWiredUsbBridges();
        StringBuilder out = new StringBuilder();
        out.append("Wired USB diagnostics Â· ")
                .append(new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                        .format(new java.util.Date())).append('\n');
        out.append("\n== Controller feedback transports ==\n")
                .append(DualSenseHapticsTransports.diagnosticsRows(
                        bridges.isEmpty() ? null : bridges.get(0))).append('\n');
        out.append("Android USB host enumerated matching DualSense devices: ")
                .append(bridges.size()).append('\n');
        if (manager != null) {
            out.append("UsbManager total devices: ").append(manager.getDeviceList().size()).append('\n');
        }
        for (UsbDevice device : bridges) {
            out.append('\n').append(device.getProductName() != null ? device.getProductName() : "DualSense USB device")
                    .append(" Â· ").append(String.format(Locale.US, "%04x:%04x",
                            device.getVendorId(), device.getProductId())).append('\n');
            out.append("  node: ").append(device.getDeviceName()).append('\n');
            out.append("  permission: ")
                    .append(manager != null && manager.hasPermission(device) ? "granted" : "not granted")
                    .append("\n  interfaces: ").append(device.getInterfaceCount()).append('\n');
            for (int i = 0; i < device.getInterfaceCount(); i++) {
                android.hardware.usb.UsbInterface intf = device.getInterface(i);
                out.append("    [").append(intf.getId()).append("] ")
                        .append(interfaceClassName(intf.getInterfaceClass()))
                        .append(String.format(Locale.US, " class=%02x sub=%02x proto=%02x endpoints=%d",
                                intf.getInterfaceClass(), intf.getInterfaceSubclass(),
                                intf.getInterfaceProtocol(), intf.getEndpointCount())).append('\n');
            }
        }
        if (bridges.isEmpty()) {
            out.append("No wired DualSense USB controller currently enumerated.\n");
        }
        out.append('\n').append(DualSenseWiredOutput.getDiagnostics()).append('\n');
        if (DualSenseController.hasActiveController()) {
            out.append("\nRaw USB driver: ACTIVE\n")
                    .append("Input packets: ").append(DualSenseController.getActiveInputPacketCount())
                    .append(" Â· input age ").append(Math.max(0, DualSenseController.getActiveInputAgeMs()))
                    .append(" ms Â· read errors ").append(DualSenseController.getActiveInputReadErrors()).append('\n');
        } else {
            out.append("\nRaw USB driver: inactive (Android input device owns HID until a stream claims it)\n");
        }
        out.append("Owner: ").append(canClaimWiredByPid(bridges)).append('\n');
        out.append("Audio/HD haptics: ").append(DualSenseAudioBridge.diagnostics()).append('\n');
        out.append("\n== Companion bridge transport ==\n")
                .append(DualSenseBridgeCompanion.getDiagnostics()).append('\n');
        out.append("\n== Recent wired USB events ==\n")
                .append(DualSenseWiredOutput.getEventLog()).append('\n');
        wiredDiagnosticsView.setText(out.toString());
    }

    private String canClaimWiredByPid(List<UsbDevice> devices) {
        for (UsbDevice d : devices) {
            if (DualSenseController.canClaimDevice(d)) return "direct raw USB driver eligible";
        }
        return "not eligible";
    }

    private void refreshUsbBridgeCard() {
        if (usbBridgeStatus == null || usbBridgePermissionButton == null || usbBridgeRumbleButton == null) return;
        UsbManager manager = (UsbManager) getSystemService(Context.USB_SERVICE);
        List<UsbDevice> bridges = findWiredUsbBridges();
        StringBuilder signature = new StringBuilder();
        for (UsbDevice device : bridges) {
            signature.append(device.getDeviceName()).append('|')
                    .append(manager != null && manager.hasPermission(device)).append(';');
        }
        boolean active = DualSenseController.hasActiveController();
        signature.append("active=").append(active);
        if (active) {
            signature.append("|packets=").append(DualSenseController.getActiveInputPacketCount())
                    .append("|errors=").append(DualSenseController.getActiveInputReadErrors())
                    .append("|battery=").append(DualSenseController.getActiveBatteryPercent());
        }
        if (signature.toString().equals(lastUsbBridgeSignature)) return;
        lastUsbBridgeSignature = signature.toString();
        if (bridges.isEmpty()) {
            DualSenseWiredOutput.recordDiagnosticEvent("USB enumeration: no wired DualSense controller");
        } else {
            StringBuilder event = new StringBuilder("USB enumeration: ");
            for (UsbDevice device : bridges) {
                event.append(device.getProductName() != null ? device.getProductName() : "DualSense")
                        .append(' ').append(String.format(Locale.US, "%04x:%04x",
                                device.getVendorId(), device.getProductId()))
                        .append(manager != null && manager.hasPermission(device) ?
                                " permission=granted" : " permission=missing")
                        .append(" interfaces=").append(device.getInterfaceCount()).append("; ");
            }
            DualSenseWiredOutput.recordDiagnosticEvent(event.toString());
        }
        if (bridges.isEmpty()) {
            wiredStatusTitle.setText("No wired DualSense connected");
            wiredStatusTitle.setTextColor(colorOnSurface);
            usbBridgeStatus.setText("No matching USB controller enumerated\nDirect wired USB path ready");
            wiredBatteryView.setVisibility(View.GONE);
            usbBridgePermissionButton.setEnabled(false);
            usbBridgeRumbleButton.setEnabled(false);
            return;
        }
        StringBuilder details = new StringBuilder();
        boolean missingPermission = false;
        for (UsbDevice device : bridges) {
            boolean permitted = manager != null && manager.hasPermission(device);
            if (!permitted) missingPermission = true;
            if (details.length() > 0) details.append('\n');
            details.append(device.getProductName() != null ? device.getProductName() : "DualSense-compatible USB adapter")
                    .append(" Â· ").append(String.format(Locale.US, "%04x:%04x",
                            device.getVendorId(), device.getProductId()))
                    .append('\n').append(permitted ? "USB access granted" : "USB permission needed")
                    .append(" Â· ").append(device.getInterfaceCount()).append(" interfaces");
        }
        if (active) {
            wiredStatusTitle.setText("DualSense connected via USB");
            wiredStatusTitle.setTextColor(colorConnected);
            details.append("\nRaw HID active Â· input age ")
                    .append(Math.max(0, DualSenseController.getActiveInputAgeMs()))
                    .append(" ms Â· packets ").append(DualSenseController.getActiveInputPacketCount())
                    .append(" Â· errors ").append(DualSenseController.getActiveInputReadErrors());
            int percent = DualSenseController.getActiveBatteryPercent();
            if (percent >= 0) {
                wiredBatteryView.setVisibility(View.VISIBLE);
                wiredBatteryView.setText(percent + "%");
            } else {
                wiredBatteryView.setVisibility(View.GONE);
            }
        } else if (missingPermission) {
            wiredStatusTitle.setText("DualSense detected via USB");
            wiredStatusTitle.setTextColor(colorOnSurface);
            details.append("\nRequest USB access to enable wired controls");
            wiredBatteryView.setVisibility(View.GONE);
        } else {
            wiredStatusTitle.setText("DualSense wired USB connected");
            wiredStatusTitle.setTextColor(colorConnected);
            details.append("\nAndroid input ready Â· raw HID starts when a stream claims it");
            wiredBatteryView.setVisibility(View.GONE);
        }
        usbBridgeStatus.setText(details.toString());
        usbBridgePermissionButton.setEnabled(missingPermission);
        usbBridgePermissionButton.setText(missingPermission ? "Request USB access" : "USB access granted");
        usbBridgeRumbleButton.setEnabled(true);
    }

    private interface ValueListener { void onValue(int value); }

    private SeekBar slider(int max, int initial, ValueListener listener) {
        SeekBar bar = new SeekBar(this);
        bar.setMax(max);
        bar.setProgress(initial);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                listener.onValue(progress);
            }
            public void onStartTrackingTouch(SeekBar seekBar) { }
            public void onStopTrackingTouch(SeekBar seekBar) { }
        });
        return bar;
    }

    private View colorSlider(String name, int initial, ValueListener listener) {
        SeekBar bar = new SeekBar(this);
        bar.setMax(255);
        bar.setProgress(initial);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                listener.onValue(progress);
            }
            public void onStartTrackingTouch(SeekBar seekBar) { }
            public void onStopTrackingTouch(SeekBar seekBar) { }
        });
        return labelled(name, bar);
    }

    private View labelled(String label, View control) {
        LinearLayout group = vertical();
        group.setPadding(0, dp(7), 0, dp(4));
        group.addView(text(label, 13, colorOnSurface));
        group.addView(control, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return group;
    }

    private Spinner spinner(String[] values) {
        Spinner spinner = new Spinner(this);
        spinner.setAdapter(new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_dropdown_item, values));
        return spinner;
    }

    private LinearLayout vertical() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout horizontal() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.HORIZONTAL);
        return layout;
    }

    private LinearLayout card() {
        LinearLayout view = vertical();
        view.setPadding(dp(18), dp(16), dp(18), dp(16));
        view.setBackground(rounded(colorCard, colorCardBorder, 24));
        return view;
    }

    private Button actionButton(String value, boolean primary, View.OnClickListener action) {
        Button button = new Button(this);
        button.setText(value);
        button.setTextColor(primary ? colorOnPrimary : colorOnTonalButton);
        button.setAllCaps(false);
        button.setMinHeight(dp(48));
        button.setPadding(dp(18), dp(10), dp(18), dp(10));
        TextViewCompat.setTextAppearance(button, R.style.TextAppearance_Artemis_LabelLarge);
        button.setTextColor(primary ? colorOnPrimary : colorOnTonalButton);
        int bgColor = primary ? colorPrimary : colorTonalButton;
        int strokeColor = primary ? colorPrimary : colorCardBorder;
        GradientDrawable content = rounded(bgColor, strokeColor, 999);
        GradientDrawable mask = rounded(Color.WHITE, Color.WHITE, 999);
        button.setBackground(new RippleDrawable(
                ColorStateList.valueOf(colorRipple), content, mask));
        button.setOnClickListener(action);
        return button;
    }

    /** Settings-style row: title/summary on the left, toggle switch on the right. */
    private Switch addSwitchRow(LinearLayout parent, String title, String summary,
                                boolean checked, CompoundButton.OnCheckedChangeListener listener) {
        LinearLayout row = horizontal();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(8), 0, dp(2));
        LinearLayout labels = vertical();
        TextView heading = text(title, 15, colorOnSurface);
        heading.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        labels.addView(heading);
        labels.addView(text(summary, 12, colorTextSecondary));
        row.addView(labels, weighted());
        Switch toggle = new Switch(this);
        toggle.setChecked(checked);
        toggle.setOnCheckedChangeListener(listener);
        row.addView(toggle);
        parent.addView(row);
        return toggle;
    }

    /** Nested panel for a group of related settings inside a card. */
    private LinearLayout outlinedGroup() {
        LinearLayout group = vertical();
        group.setPadding(dp(14), dp(12), dp(14), dp(12));
        group.setBackground(rounded(colorGroupBg, colorGroupBorder, 18));
        return group;
    }

    /** Visually and functionally disable settings controlled by a parent switch. */
    private void setDependentGroupEnabled(View view, boolean enabled) {
        view.setAlpha(enabled ? 1f : 0.58f);
        view.setEnabled(enabled);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                setDependentGroupEnabled(group.getChildAt(i), enabled);
            }
        }
    }

    /** Keeps long settings forms readable on a 10-inch+ tablet. */
    private LinearLayout contentColumn() {
        LinearLayout body = vertical();
        int available = getResources().getDisplayMetrics().widthPixels - dp(64);
        int width = Math.min(available, dp(720));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                Math.max(dp(240), width), ViewGroup.LayoutParams.WRAP_CONTENT);
        params.gravity = Gravity.CENTER_HORIZONTAL;
        body.setLayoutParams(params);
        return body;
    }

    /** Label on the left, compact dropdown on the right; avoids stretched rows. */
    private View selectRow(String label, Spinner dropdown) {
        LinearLayout row = horizontal();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(4), 0, dp(4));
        TextView heading = text(label, 14, colorTextSecondary);
        row.addView(heading, weighted());
        dropdown.setLayoutParams(new LinearLayout.LayoutParams(dp(210), dp(48)));
        row.addView(dropdown);
        return row;
    }

    private Button centeredActionButton(String value, boolean primary, Runnable action) {
        Button button = actionButton(value, primary, view -> action.run());
        button.setMinWidth(dp(220));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.gravity = Gravity.CENTER_HORIZONTAL;
        params.setMargins(0, dp(10), 0, dp(2));
        button.setLayoutParams(params);
        return button;
    }

    private Button responsiveActionButton(String value, boolean primary, Runnable action) {
        Button button = actionButton(value, primary, null);
        button.setOnClickListener(view -> {
            // Give immediate acknowledgement even when the USB/HCI operation
            // takes several seconds before it can publish its next state.
            button.setEnabled(false);
            button.animate().scaleX(0.96f).scaleY(0.96f).alpha(0.65f)
                    .setDuration(90L)
                    .withEndAction(() -> button.animate().scaleX(1f).scaleY(1f)
                            .alpha(1f).setDuration(140L).start())
                    .start();
            action.run();
            mainHandler.postDelayed(() -> button.setEnabled(true), 700L);
        });
        return button;
    }

    private ImageButton iconButton(int icon, String description, View.OnClickListener action) {
        ImageButton button = new ImageButton(this);
        button.setImageResource(icon);
        ImageViewCompat.setImageTintList(button, ColorStateList.valueOf(colorOnSurface));
        button.setContentDescription(description);
        GradientDrawable content = rounded(colorIconButton, colorCardBorder, 999);
        GradientDrawable mask = rounded(Color.WHITE, Color.WHITE, 999);
        button.setBackground(new RippleDrawable(
                ColorStateList.valueOf(colorRipple), content, mask));
        button.setPadding(dp(12), dp(12), dp(12), dp(12));
        button.setScaleType(ImageButton.ScaleType.CENTER_INSIDE);
        button.setFocusable(true);
        button.setOnClickListener(action);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(48), dp(48));
        params.setMargins(dp(6), 0, 0, 0);
        button.setLayoutParams(params);
        return button;
    }

    private TextView pill(String value) {
        TextView view = text(value, 12, colorPillFg);
        view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        view.setGravity(Gravity.CENTER);
        view.setPadding(dp(12), dp(6), dp(12), dp(6));
        view.setBackground(rounded(colorPillBg, colorCardBorder, 999));
        return view;
    }

    private TextView text(String value, float size, int color) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        return view;
    }

    private GradientDrawable rounded(int color, int stroke, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radius));
        drawable.setStroke(dp(1), stroke);
        return drawable;
    }

    private LinearLayout.LayoutParams match(int verticalMargin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.setMargins(0, verticalMargin, 0, verticalMargin);
        return params;
    }

    private LinearLayout.LayoutParams weighted() {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
    }

    private LinearLayout.LayoutParams weightedWithMargin() {
        LinearLayout.LayoutParams params = weighted();
        params.setMargins(dp(4), dp(8), dp(4), 0);
        return params;
    }

    private LinearLayout.LayoutParams wrapStart() {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.setMargins(0, dp(10), 0, dp(4));
        return params;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
