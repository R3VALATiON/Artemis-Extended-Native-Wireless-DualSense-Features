package com.limelight;

import android.app.Activity;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.widget.ImageViewCompat;
import androidx.core.widget.TextViewCompat;

import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.limelight.binding.input.ControllerKbmMapper;
import com.limelight.preferences.PreferenceConfiguration;
import com.limelight.utils.UiHelper;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

public class ControllerKbmPresetsActivity extends AppCompatActivity {
    private static final int REQUEST_IMPORT_PRESET = 781;
    private static final int REQUEST_EXPORT_PRESET = 782;
    private static final int MAX_PRESET_FILE_SIZE = 1024 * 1024;
    private static final String STATE_PENDING_PRESET_EXPORT = "pendingPresetExport";

    private ControllerKbmMapper mapper;
    private LinearLayout presetContainer;
    private View presetScrollView;
    private View emptyState;
    private String pendingPresetExport;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle(R.string.controller_kbm_presets_title);
        setContentView(R.layout.activity_controller_kbm_presets);

        View backButton = findViewById(R.id.controllerKbmPresetsBack);
        if (backButton != null) {
            backButton.setOnClickListener(view -> finish());
        }
        View header = findViewById(R.id.controllerKbmPresetsHeader);
        if (header != null) {
            final int baseStart = header.getPaddingStart();
            final int baseTop = header.getPaddingTop();
            final int baseEnd = header.getPaddingEnd();
            final int baseBottom = header.getPaddingBottom();
            ViewCompat.setOnApplyWindowInsetsListener(header, (v, windowInsets) -> {
                Insets bars = windowInsets.getInsets(
                        WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
                v.setPaddingRelative(
                        baseStart + bars.left,
                        baseTop + bars.top,
                        baseEnd + bars.right,
                        baseBottom);
                return windowInsets;
            });
            ViewCompat.requestApplyInsets(header);
        }

        mapper = new ControllerKbmMapper(this, null,
                PreferenceConfiguration.readPreferences(this));
        if (savedInstanceState != null) {
            pendingPresetExport = savedInstanceState.getString(STATE_PENDING_PRESET_EXPORT);
        }
        presetContainer = findViewById(R.id.controllerKbmPresetsContainer);
        presetScrollView = findViewById(R.id.controllerKbmPresetsScrollView);
        emptyState = findViewById(R.id.controllerKbmPresetsEmptyState);
        findViewById(R.id.importControllerKbmPresetFab)
                .setOnClickListener(view -> importPreset());

        refreshPresets();
        UiHelper.notifyNewRootView(this);
    }

    private void refreshPresets() {
        presetContainer.removeAllViews();
        List<ControllerKbmMapper.Preset> presets = mapper.getPresets();
        boolean empty = presets.isEmpty();
        presetScrollView.setVisibility(empty ? View.GONE : View.VISIBLE);
        emptyState.setVisibility(empty ? View.VISIBLE : View.GONE);
        for (ControllerKbmMapper.Preset preset : presets) {
            presetContainer.addView(createPresetRow(preset));
        }
    }

    private View createPresetRow(ControllerKbmMapper.Preset preset) {
        int onSurface = MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorOnSurface, 0xFFE3E8F1);
        int errorColor = MaterialColors.getColor(
                this, androidx.appcompat.R.attr.colorError, 0xFFFFB4AB);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(72));
        row.setPadding(dp(16), dp(12), dp(12), dp(12));
        row.setBackgroundResource(R.drawable.bg_m3_card);
        row.setFocusable(true);
        row.setClickable(true);
        LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        rowParams.setMargins(0, dp(4), 0, dp(8));
        row.setLayoutParams(rowParams);

        View.OnClickListener loadAction = view -> {
            mapper.loadPreset(preset);
            Toast.makeText(this, getString(
                            R.string.controller_kbm_presets_loaded,
                            preset.getDisplayName()),
                    Toast.LENGTH_SHORT).show();
        };
        row.setOnClickListener(loadAction);

        TextView name = new TextView(this);
        name.setText(preset.getDisplayName());
        TextViewCompat.setTextAppearance(name, R.style.TextAppearance_Artemis_TitleMedium);
        name.setTextColor(onSurface);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        name.setOnClickListener(loadAction);
        row.addView(name, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1));

        ImageButton export = new ImageButton(this);
        export.setImageResource(R.drawable.ic_qm_share);
        export.setBackgroundResource(R.drawable.bg_m3_icon_button);
        export.setPadding(dp(12), dp(12), dp(12), dp(12));
        export.setScaleType(ImageButton.ScaleType.CENTER_INSIDE);
        ImageViewCompat.setImageTintList(export, ColorStateList.valueOf(onSurface));
        export.setContentDescription(getString(R.string.controller_kbm_presets_export_named,
                preset.getDisplayName()));
        export.setFocusable(true);
        export.setOnClickListener(view -> exportPreset(preset));
        LinearLayout.LayoutParams exportParams = new LinearLayout.LayoutParams(dp(48), dp(48));
        exportParams.setMarginStart(dp(8));
        row.addView(export, exportParams);

        ImageButton delete = new ImageButton(this);
        delete.setImageResource(R.drawable.ic_delete);
        delete.setBackgroundResource(R.drawable.bg_m3_icon_button);
        delete.setPadding(dp(12), dp(12), dp(12), dp(12));
        delete.setScaleType(ImageButton.ScaleType.CENTER_INSIDE);
        ImageViewCompat.setImageTintList(delete, ColorStateList.valueOf(errorColor));
        delete.setContentDescription(getString(R.string.controller_kbm_presets_delete_named,
                preset.getDisplayName()));
        delete.setFocusable(true);
        delete.setOnClickListener(view -> confirmDeletePreset(preset));
        LinearLayout.LayoutParams deleteParams = new LinearLayout.LayoutParams(dp(48), dp(48));
        deleteParams.setMarginStart(dp(8));
        row.addView(delete, deleteParams);
        return row;
    }

    private void importPreset() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        // Some Android document providers report JSON files as text/plain or
        // application/octet-stream, even when this app created the file.
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[] {
                "application/json", "text/json", "text/plain", "application/octet-stream"
        });
        try {
            startActivityForResult(intent, REQUEST_IMPORT_PRESET);
        }
        catch (Exception e) {
            Toast.makeText(this, R.string.game_menu_controller_kbm_import_failed,
                    Toast.LENGTH_LONG).show();
        }
    }

    private void exportPreset(ControllerKbmMapper.Preset preset) {
        try {
            pendingPresetExport = mapper.exportPreset(preset);
            String safeName = preset.getDisplayName().replaceAll("[\\\\/:*?\"<>|]", "_");
            Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("application/json");
            intent.putExtra(Intent.EXTRA_TITLE, safeName + ".artemis-kbm.json");
            startActivityForResult(intent, REQUEST_EXPORT_PRESET);
        }
        catch (Exception e) {
            pendingPresetExport = null;
            Toast.makeText(this, R.string.game_menu_controller_kbm_export_failed,
                    Toast.LENGTH_LONG).show();
        }
    }

    private void confirmDeletePreset(ControllerKbmMapper.Preset preset) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.controller_kbm_presets_delete)
                .setMessage(getString(R.string.controller_kbm_presets_delete_confirm,
                        preset.getDisplayName()))
                .setPositiveButton(R.string.profile_manager_delete, (dialog, which) -> {
                    mapper.deletePreset(preset.id);
                    refreshPresets();
                    Toast.makeText(this, getString(
                                    R.string.controller_kbm_presets_deleted,
                                    preset.getDisplayName()),
                            Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_IMPORT_PRESET && requestCode != REQUEST_EXPORT_PRESET) {
            return;
        }
        if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null) {
            pendingPresetExport = null;
            return;
        }

        Uri uri = data.getData();
        if (requestCode == REQUEST_EXPORT_PRESET) {
            writePreset(uri);
        }
        else {
            readPreset(uri);
        }
    }

    private void writePreset(Uri uri) {
        try (OutputStream output = getContentResolver().openOutputStream(uri, "wt")) {
            if (output == null || pendingPresetExport == null) {
                throw new IllegalStateException("Unable to open preset output");
            }
            output.write(pendingPresetExport.getBytes(StandardCharsets.UTF_8));
            output.flush();
            Toast.makeText(this, R.string.game_menu_controller_kbm_export_success,
                    Toast.LENGTH_SHORT).show();
        }
        catch (Exception e) {
            Toast.makeText(this, R.string.game_menu_controller_kbm_export_failed,
                    Toast.LENGTH_LONG).show();
        }
        finally {
            pendingPresetExport = null;
        }
    }

    private void readPreset(Uri uri) {
        try (InputStream input = getContentResolver().openInputStream(uri);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            if (input == null) {
                throw new IllegalStateException("Unable to open preset input");
            }
            byte[] buffer = new byte[8192];
            int total = 0;
            int count;
            while ((count = input.read(buffer)) != -1) {
                total += count;
                if (total > MAX_PRESET_FILE_SIZE) {
                    throw new IllegalArgumentException("Preset file is too large");
                }
                output.write(buffer, 0, count);
            }
            String serialized = output.toString(StandardCharsets.UTF_8.name());
            if (!serialized.isEmpty() && serialized.charAt(0) == '\uFEFF') {
                serialized = serialized.substring(1);
            }
            ControllerKbmMapper.Preset imported = mapper.importPreset(serialized);
            Toast.makeText(this, getString(
                            R.string.game_menu_controller_kbm_import_success,
                            imported.getDisplayName()),
                    Toast.LENGTH_SHORT).show();
            refreshPresets();
        }
        catch (Exception e) {
            Toast.makeText(this, R.string.game_menu_controller_kbm_import_failed,
                    Toast.LENGTH_LONG).show();
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString(STATE_PENDING_PRESET_EXPORT, pendingPresetExport);
    }
}
