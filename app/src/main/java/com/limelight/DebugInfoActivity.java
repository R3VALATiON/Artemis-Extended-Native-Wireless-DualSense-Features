package com.limelight;

import android.content.Context;
import android.content.DialogInterface;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.Sensor;
import android.media.AudioAttributes;
import android.os.Build;
import android.os.Bundle;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.widget.ImageViewCompat;
import androidx.core.widget.TextViewCompat;

import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.limelight.utils.DeviceUtils;
import com.limelight.utils.UiHelper;

import java.util.ArrayList;
import java.util.List;

public class DebugInfoActivity extends AppCompatActivity implements View.OnClickListener {

    private TextView tx_gamepad_info;
    private Vibrator vibrator;
    private Button bt_vibrator;
    private List<InputDevice> ids = new ArrayList<>();
    private Vibrator vibratorOnline;
    private Button bt_vibrator_value;
    private int simulatedAmplitude = 220;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_axitest);

        tx_gamepad_info = findViewById(R.id.tx_game_pad_info);
        TextView tx_content = findViewById(R.id.tx_content);
        bt_vibrator = findViewById(R.id.bt_vibrator);
        bt_vibrator_value = findViewById(R.id.bt_vibrator_value);
        applyMaterialExpressiveStyling(tx_content);

        vibrator = (Vibrator) this.getSystemService(VIBRATOR_SERVICE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        String kernelVersion = System.getProperty("os.version");
        StringBuffer sb = new StringBuffer();
        sb.append(getString(R.string.debug_info_android_version) + DeviceUtils.getSDKVersionName());
        sb.append("\t" + getString(R.string.debug_info_api_version) + Build.VERSION.SDK_INT);
        sb.append("\n" + getString(R.string.debug_info_kernel_version) + kernelVersion);
        sb.append("\n" + getString(R.string.debug_info_brand_model) + DeviceUtils.getManufacturer() + "\t-\t" + DeviceUtils.getModel());
        tx_content.setText(sb.toString());

        boolean hasVibrator = ((Vibrator) getSystemService(Context.VIBRATOR_SERVICE)).hasVibrator();
        String content = hasVibrator ? getString(R.string.debug_info_has_vibration_motor) : getString(R.string.debug_info_no_vibration_motor);
        bt_vibrator.setText(getString(R.string.debug_info_test_device_vibration, content));

        showSimlateAmp();
    }

    private void applyMaterialExpressiveStyling(TextView txContent) {
        int surface = MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorSurface, 0xFF101318);
        int surfaceContainer = MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorSurfaceContainer, 0xFF1C212A);
        int surfaceContainerHigh = MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorSurfaceContainerHigh, 0xFF262C37);
        int onSurface = MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorOnSurface, 0xFFE3E8F1);
        int onSurfaceVariant = MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorOnSurfaceVariant, 0xFFB8C1D1);
        int outlineVariant = MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorOutlineVariant, 0xFF363E4D);
        int primary = MaterialColors.getColor(
                this, androidx.appcompat.R.attr.colorPrimary, 0xFFA8C7FA);
        int onPrimary = MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorOnPrimary, 0xFF062E6F);
        int secondaryContainer = MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorSecondaryContainer, 0xFF1E3A52);
        int onSecondaryContainer = MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorOnSecondaryContainer, 0xFFD9F1FF);
        int errorContainer = MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorErrorContainer, 0xFF93000A);
        int onErrorContainer = MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorOnErrorContainer, 0xFFFFDAD6);

        ViewGroup contentRoot = findViewById(android.R.id.content);
        View firstChild = contentRoot != null && contentRoot.getChildCount() > 0 ? contentRoot.getChildAt(0) : null;
        if (firstChild instanceof LinearLayout) {
            LinearLayout root = (LinearLayout) firstChild;
            root.setBackgroundColor(surface);
            int padH = dp(16);
            int padTop = dp(16);
            int padBottom = dp(16);
            root.setPadding(padH, padTop, padH, padBottom);
            ViewCompat.setOnApplyWindowInsetsListener(root, (v, windowInsets) -> {
                Insets bars = windowInsets.getInsets(
                        WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
                v.setPadding(padH + bars.left, padTop + bars.top, padH + bars.right, padBottom + bars.bottom);
                return windowInsets;
            });
            ViewCompat.requestApplyInsets(root);

            LinearLayout header = new LinearLayout(this);
            header.setOrientation(LinearLayout.HORIZONTAL);
            header.setGravity(Gravity.CENTER_VERTICAL);
            header.setPadding(0, 0, 0, dp(12));

            ImageButton back = new ImageButton(this);
            back.setImageResource(R.drawable.ic_arrow_back);
            back.setBackgroundResource(R.drawable.bg_m3_icon_button);
            back.setContentDescription(getString(android.R.string.cancel));
            back.setPadding(dp(12), dp(12), dp(12), dp(12));
            back.setScaleType(ImageButton.ScaleType.CENTER_INSIDE);
            ImageViewCompat.setImageTintList(back, ColorStateList.valueOf(onSurface));
            back.setFocusable(true);
            back.setOnClickListener(v -> finish());
            header.addView(back, new LinearLayout.LayoutParams(dp(48), dp(48)));

            TextView title = new TextView(this);
            title.setText(R.string.title_debug_info);
            TextViewCompat.setTextAppearance(title, R.style.TextAppearance_Artemis_HeadlineSmall);
            title.setTextColor(onSurface);
            LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            titleParams.setMarginStart(dp(12));
            header.addView(title, titleParams);
            root.addView(header, 0, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        stylePillButton(findViewById(R.id.bt_vibrator), primary, onPrimary, 0, dp(8));
        stylePillButton(findViewById(R.id.bt_update_gamepad), secondaryContainer, onSecondaryContainer, 0, dp(8));
        stylePillButton(findViewById(R.id.bt_vibrator_gamepad), secondaryContainer, onSecondaryContainer, 0, dp(8));
        stylePillButton(findViewById(R.id.bt_vibrator_value), surfaceContainerHigh, onSurface, dp(4), dp(8));
        stylePillButton(findViewById(R.id.bt_vibrator_cancle), errorContainer, onErrorContainer, dp(4), dp(8));

        if (txContent != null) {
            txContent.setBackground(roundedSurface(surfaceContainerHigh, outlineVariant, 20));
            txContent.setPadding(dp(16), dp(14), dp(16), dp(14));
            txContent.setTextColor(onSurface);
            txContent.setTextSize(13f);
            txContent.setTypeface(Typeface.MONOSPACE);
            ViewGroup.LayoutParams lp = txContent.getLayoutParams();
            if (lp instanceof LinearLayout.LayoutParams) {
                ((LinearLayout.LayoutParams) lp).setMargins(0, dp(6), 0, dp(10));
                txContent.setLayoutParams(lp);
            }
        }

        if (tx_gamepad_info != null) {
            tx_gamepad_info.setTextColor(onSurfaceVariant);
            tx_gamepad_info.setTextSize(12.5f);
            tx_gamepad_info.setTypeface(Typeface.MONOSPACE);
            tx_gamepad_info.setTextIsSelectable(true);
            tx_gamepad_info.setPadding(dp(16), dp(14), dp(16), dp(14));
            if (tx_gamepad_info.getParent() instanceof ScrollView) {
                ScrollView scroll = (ScrollView) tx_gamepad_info.getParent();
                scroll.setBackground(roundedSurface(surfaceContainer, outlineVariant, 24));
                scroll.setClipToPadding(false);
            }
        }
    }

    private void stylePillButton(Button button, int bgColor, int textColor, int sideMargin, int bottomMargin) {
        if (button == null) {
            return;
        }
        button.setAllCaps(false);
        button.setMinHeight(dp(48));
        button.setTextColor(textColor);
        button.setBackgroundTintList(ColorStateList.valueOf(bgColor));
        button.setPadding(dp(18), dp(10), dp(18), dp(10));
        ViewGroup.LayoutParams lp = button.getLayoutParams();
        if (lp instanceof LinearLayout.LayoutParams) {
            LinearLayout.LayoutParams marginLp = (LinearLayout.LayoutParams) lp;
            marginLp.setMargins(sideMargin, 0, sideMargin, bottomMargin);
            button.setLayoutParams(marginLp);
        }
    }

    private GradientDrawable roundedSurface(int fillColor, int strokeColor, int radiusDp) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(fillColor);
        drawable.setCornerRadius(dp(radiusDp));
        drawable.setStroke(dp(1), strokeColor);
        return drawable;
    }

    private int dp(int value) {
        return Math.round(UiHelper.dpToPx(this, value));
    }

    private void showSimlateAmp() {
        bt_vibrator_value.setText(getString(R.string.debug_info_vibration_amplitude, simulatedAmplitude));
    }

    private void cancleRumble() {
        if (vibratorOnline != null) {
            vibratorOnline.cancel();
        }
        if (vibrator != null) {
            vibrator.cancel();
        }
    }

    @Override
    public void onClick(View v) {
        if (v.getId() == R.id.bt_vibrator_cancle) {
            cancleRumble();
            return;
        }
        // Device Vibration
        if (v.getId() == R.id.bt_vibrator) {
            String[] titles = new String[]{getString(R.string.debug_info_simple_vibration), getString(R.string.debug_info_continuous_hd_vibration)};
            new MaterialAlertDialogBuilder(this).setItems(titles, new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface dialog, int which) {
                    dialog.dismiss();
                    switch (which) {
                        case 0:
                            vibrator.vibrate(1000);
                            break;
                        case 1:
                            rumble(vibrator);
                            break;
                    }
                }
            }).setTitle(getString(R.string.debug_info_please_choose)).create().show();
            return;
        }

        // Gamepad Vibration
        if (v.getId() == R.id.bt_vibrator_gamepad) {
            if (ids.isEmpty()) {
                Toast.makeText(DebugInfoActivity.this, getString(R.string.debug_info_no_gamepad_detected), Toast.LENGTH_LONG).show();
                return;
            }
            String[] strings = new String[ids.size()];
            for (int i = 0; i < ids.size(); i++) {
                strings[i] = ids.get(i).getName();
            }
            new MaterialAlertDialogBuilder(this).setItems(strings, new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface dialog, int which) {
                    dialog.dismiss();
                    if (ids.get(which).getVibrator().hasVibrator()) {
                        String[] titles = new String[]{getString(R.string.debug_info_simple_vibration), getString(R.string.debug_info_continuous_hd_vibration)};
                        new MaterialAlertDialogBuilder(DebugInfoActivity.this).setItems(titles, new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which2) {
                                dialog.dismiss();
                                switch (which2) {
                                    case 0:
                                        ids.get(which).getVibrator().vibrate(1000);
                                        break;
                                    case 1:
                                        cancleRumble();
                                        vibratorOnline = ids.get(which).getVibrator();
                                        rumble(vibratorOnline);
                                        break;
                                }
                            }
                        }).setTitle(getString(R.string.debug_info_please_choose)).create().show();
                    } else {
                        Toast.makeText(DebugInfoActivity.this, getString(R.string.debug_info_no_vibrator), Toast.LENGTH_SHORT).show();
                    }
                }
            }).setTitle(getString(R.string.debug_info_please_choose)).create().show();
            return;
        }

        // Refresh Gamepad Info
        if (v.getId() == R.id.bt_update_gamepad) {
            updateGamePad();
            return;
        }

        if (v.getId() == R.id.bt_vibrator_value) {
            SeekBar mSeekBar = getSeekBar();
            FrameLayout container = new FrameLayout(this);
            container.setPadding(dp(24), dp(16), dp(24), dp(8));
            container.addView(mSeekBar, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            MaterialAlertDialogBuilder editDialog = new MaterialAlertDialogBuilder(this);
            editDialog.setTitle(getString(R.string.debug_info_set_amplitude));
            editDialog.setView(container);
            editDialog.setPositiveButton(android.R.string.ok, null);
            editDialog.create().show();
        }
    }

    private SeekBar getSeekBar() {
        SeekBar mSeekBar = new SeekBar(this);
        mSeekBar.setMax(255);
        mSeekBar.setProgress(simulatedAmplitude);
        mSeekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                simulatedAmplitude = progress;
                showSimlateAmp();
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {}

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        return mSeekBar;
    }

    private void rumble(Vibrator vibrator) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator.vibrate(VibrationEffect.createWaveform(new long[]{1000}, new int[]{simulatedAmplitude}, 0));
        } else {
            long pwmPeriod = 20;
            long onTime = (long) ((simulatedAmplitude / 255.0) * pwmPeriod);
            long offTime = pwmPeriod - onTime;
            AudioAttributes audioAttributes = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_GAME)
                    .build();
            vibrator.vibrate(new long[]{0, onTime, offTime}, 0, audioAttributes);
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (vibratorOnline != null) {
            vibratorOnline.cancel();
        }
    }

    private void updateGamePad() {
        ids.clear();
        StringBuffer sb = new StringBuffer();
        sb.append("\n");
        int[] deviceIds = InputDevice.getDeviceIds();
        for (int deviceId : deviceIds) {
            InputDevice dev = InputDevice.getDevice(deviceId);
            int sources = dev.getSources();
            if (((sources & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD)
                    || ((sources & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK)) {
                if (getMotionRangeForJoystickAxis(dev, MotionEvent.AXIS_X) != null &&
                        getMotionRangeForJoystickAxis(dev, MotionEvent.AXIS_Y) != null) {
                    // This is a gamepad
                    ids.add(dev);
                    sb.append(getString(R.string.debug_info_name) + dev.getName());
                    sb.append("\n");
                    sb.append(getString(R.string.debug_info_sensors));
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        String sensor = "";
                        if (dev.getSensorManager().getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null) {
                            sensor += getString(R.string.debug_info_accelerometer);
                        }
                        if (dev.getSensorManager().getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null) {
                            sensor += getString(R.string.debug_info_gyroscope);
                        }
                        if (sensor.length() == 0) {
                            sb.append(getString(R.string.debug_info_no_relevant_driver));
                        } else {
                            sb.append(sensor);
                        }
                        sb.append("\n");
                    } else {
                        sb.append(getString(R.string.debug_info_no_api_below_android12));
                        sb.append("\n");
                    }
                    sb.append(getString(R.string.debug_info_vid_pid) + dev.getVendorId() + "_" + dev.getProductId()
                            + "\t    [" + String.format("%04x", dev.getVendorId()) + "_" + String.format("%04x", dev.getProductId()) + "]");
                    sb.append("\n");
                    sb.append(getString(R.string.debug_info_vibration) + (dev.getVibrator().hasVibrator() ? getString(R.string.debug_info_supported) : getString(R.string.debug_info_not_supported)));
                    sb.append("\n");
                    sb.append(getString(R.string.debug_info_details) + "\n");
                    sb.append(dev.toString());
                    sb.append("\n");
                }
            }
        }
        tx_gamepad_info.setText(getString(R.string.debug_info_number_of_gamepads) + ids.size() + "\n" + sb.toString());
    }

    private static InputDevice.MotionRange getMotionRangeForJoystickAxis(InputDevice dev, int axis) {
        InputDevice.MotionRange range;

        // First get the axis for SOURCE_JOYSTICK
        range = dev.getMotionRange(axis, InputDevice.SOURCE_JOYSTICK);
        if (range == null) {
            // Now try the axis for SOURCE_GAMEPAD
            range = dev.getMotionRange(axis, InputDevice.SOURCE_GAMEPAD);
        }

        return range;
    }
}
