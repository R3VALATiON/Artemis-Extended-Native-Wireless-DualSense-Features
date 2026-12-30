package com.limelight.preferences;

import android.content.Context;
import android.util.AttributeSet;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.Preference;

import com.limelight.R;

/**
 * A non-interactive settings row that opens a new section: a divider followed by a
 * large title and a short description. It is never clickable and is not persisted.
 */
public class SettingsSectionHeading extends Preference {
    public SettingsSectionHeading(@NonNull Context context) {
        this(context, null);
    }

    public SettingsSectionHeading(@NonNull Context context, @Nullable AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public SettingsSectionHeading(@NonNull Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        setLayoutResource(R.layout.preference_settings_section_heading);
        setSelectable(false);
        setPersistent(false);
    }
}
