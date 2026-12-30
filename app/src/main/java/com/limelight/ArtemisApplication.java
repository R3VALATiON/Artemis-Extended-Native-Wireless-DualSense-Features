package com.limelight;

import android.app.Activity;
import android.app.Application;
import android.os.Build;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatDelegate;

import com.google.android.material.color.DynamicColors;
import com.google.android.material.color.DynamicColorsOptions;
import com.limelight.dualsense.AbTestMode;
import com.limelight.dualsense.DirectDualSenseBt;
import com.limelight.dualsense.DualSenseAudioBridge;
import com.limelight.dualsense.DualSenseBridge;
import com.limelight.dualsense.usb.DualSenseWiredOutput;
import com.limelight.profiles.ProfilesManager;
import com.limelight.utils.ExternalDisplayControlActivity;

public class ArtemisApplication extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        applyExpressiveThemeDefaults();
        AbTestMode.applyDefaults(this);
        DualSenseBridge.initialize(this);
        DualSenseAudioBridge.initialize(this);
        DualSenseWiredOutput.initialize(this);
        DirectDualSenseBt.initialize(this);
        ProfilesManager profilesManager = ProfilesManager.getInstance();
        if (!profilesManager.load(this)) {
            Toast.makeText(this, R.string.profile_manager_failed_to_load, Toast.LENGTH_LONG).show();
        }
    }

    private void applyExpressiveThemeDefaults() {
        try {
            // Keep Artemis consistently in dark mode across all OEMs so Material You dynamic
            // surfaces and our Pixel Expressive Dark fallback palette stay cohesive.
            AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES);
        } catch (Throwable t) {
            LimeLog.warning("Failed to set default night mode: " + t.getMessage());
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                DynamicColorsOptions options = new DynamicColorsOptions.Builder()
                        .setPrecondition(new DynamicColors.Precondition() {
                            @Override
                            public boolean shouldApplyDynamicColors(@NonNull Activity activity, int theme) {
                                // Keep streaming and OLED external display controller surfaces
                                // untouched (pitch-black / transparent, zero dynamic tint overhead).
                                return !(activity instanceof Game)
                                        && !(activity instanceof ExternalDisplayControlActivity);
                            }
                        })
                        .build();
                DynamicColors.applyToActivitiesIfAvailable(this, options);
            } catch (Throwable t) {
                LimeLog.warning("DynamicColors unavailable, using Pixel Expressive fallback palette: " + t.getMessage());
            }
        }
    }
}
