package com.limelight;

import android.app.Activity;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.widget.ImageViewCompat;
import androidx.core.widget.TextViewCompat;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.color.MaterialColors;
import com.limelight.dualsense.FailClosedCenter;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Settings entry point for retrying fail-closed operations and saving a small diagnostic dump. */
public class RecoveryActivity extends AppCompatActivity {
    private static final int REQUEST_SAVE_DUMP = 4107;
    private LinearLayout content;
    private Button exportButton;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("Recovery & diagnostics");
        int surface = MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorSurface, 0xFF101318);
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setGravity(Gravity.CENTER_HORIZONTAL);
        outer.setBackgroundColor(surface);
        int padH = dp(16);
        int padTop = dp(16);
        int padBottom = dp(28);
        outer.setPadding(padH, padTop, padH, padBottom);

        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int maxWidth = Math.min(getResources().getDisplayMetrics().widthPixels - dp(32), dp(720));
        outer.addView(content, new LinearLayout.LayoutParams(
                Math.max(dp(260), maxWidth), ViewGroup.LayoutParams.WRAP_CONTENT));

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(surface);
        scroll.addView(outer, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));
        ViewCompat.setOnApplyWindowInsetsListener(outer, (v, windowInsets) -> {
            Insets bars = windowInsets.getInsets(
                    WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            v.setPadding(padH + bars.left, padTop + bars.top, padH + bars.right, padBottom + bars.bottom);
            return windowInsets;
        });
        setContentView(scroll);
        ViewCompat.requestApplyInsets(outer);
        refresh();
    }

    private int dp(int value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                getResources().getDisplayMetrics()));
    }

    private TextView text(String value, float sizeSp, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp);
        view.setTextColor(MaterialColors.getColor(
                this,
                bold ? com.google.android.material.R.attr.colorOnSurface
                        : com.google.android.material.R.attr.colorOnSurfaceVariant,
                bold ? 0xFFE3E8F1 : 0xFFB8C1D1));
        if (bold) view.setTypeface(null, Typeface.BOLD);
        view.setPadding(0, dp(4), 0, dp(4));
        return view;
    }

    private LinearLayout card(boolean tonal) {
        int fill = MaterialColors.getColor(
                this,
                tonal ? com.google.android.material.R.attr.colorSurfaceContainerHigh
                        : com.google.android.material.R.attr.colorSurfaceContainer,
                tonal ? 0xFF262C37 : 0xFF1C212A);
        int stroke = MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorOutlineVariant, 0xFF363E4D);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(fill);
        bg.setCornerRadius(dp(tonal ? 20 : 24));
        if (!tonal) {
            bg.setStroke(dp(1), stroke);
        }
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(bg);
        panel.setPadding(dp(18), dp(16), dp(18), dp(16));
        return panel;
    }

    private MaterialButton pillButton(String label, boolean primary) {
        MaterialButton button = new MaterialButton(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setMinHeight(dp(48));
        button.setCornerRadius(dp(999));
        int bg = MaterialColors.getColor(
                this,
                primary ? androidx.appcompat.R.attr.colorPrimary
                        : com.google.android.material.R.attr.colorSecondaryContainer,
                primary ? 0xFFA8C7FA : 0xFF1E3A52);
        int fg = MaterialColors.getColor(
                this,
                primary ? com.google.android.material.R.attr.colorOnPrimary
                        : com.google.android.material.R.attr.colorOnSecondaryContainer,
                primary ? 0xFF062E6F : 0xFFD9F1FF);
        button.setBackgroundTintList(ColorStateList.valueOf(bg));
        button.setTextColor(fg);
        return button;
    }

    private LinearLayout.LayoutParams sectionParams(int topMarginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(topMarginDp), 0, 0);
        return lp;
    }

    private void refresh() {
        content.removeAllViews();
        int onSurface = MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorOnSurface, 0xFFE3E8F1);
        int primary = MaterialColors.getColor(
                this, androidx.appcompat.R.attr.colorPrimary, 0xFFA8C7FA);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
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
        title.setText("Recovery & diagnostics");
        TextViewCompat.setTextAppearance(title, R.style.TextAppearance_Artemis_HeadlineSmall);
        title.setTextColor(onSurface);
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        titleParams.setMarginStart(dp(12));
        header.addView(title, titleParams);
        content.addView(header, sectionParams(0));

        LinearLayout introCard = card(true);
        introCard.addView(text("Operations that fail closed stop instead of using an unverified route or permission. Retry is available while the owning feature is active. After the same operation fails three times, you can save a plain-text diagnostic dump (maximum 128 KB) through the system file picker for e-mail or support.", 14, false));
        content.addView(introCard, sectionParams(14));

        TextView statusHeader = text("Recorded events", 13, true);
        statusHeader.setTextColor(primary);
        statusHeader.setPadding(dp(4), dp(18), dp(4), dp(4));
        content.addView(statusHeader);

        List<FailClosedCenter.Failure> failures = FailClosedCenter.failures(this);
        if (failures.isEmpty()) {
            LinearLayout emptyCard = card(false);
            emptyCard.addView(text("No fail-closed operations recorded.", 16, true));
            content.addView(emptyCard, sectionParams(6));
        }
        for (FailClosedCenter.Failure failure : failures) {
            LinearLayout failureCard = card(false);
            failureCard.addView(text(failure.title + " · failed " + failure.count + (failure.count == 1 ? " time" : " times"), 17, true));
            failureCard.addView(text(failure.detail, 14, false));
            boolean available = FailClosedCenter.canRetry(failure.id);
            MaterialButton retry = pillButton(
                    available ? "Retry" : "Retry unavailable — no active operation",
                    available);
            retry.setEnabled(available);
            retry.setAlpha(available ? 1f : 0.6f);
            retry.setOnClickListener(v -> {
                boolean ok = FailClosedCenter.retry(RecoveryActivity.this, failure.id);
                Toast.makeText(RecoveryActivity.this,
                        ok ? "Retry succeeded" : "Retry failed closed again. Review the reason and permissions.",
                        Toast.LENGTH_LONG).show();
                refresh();
            });
            failureCard.addView(retry, sectionParams(10));
            content.addView(failureCard, sectionParams(10));
        }

        TextView dumpHeader = text("Diagnostic dump", 13, true);
        dumpHeader.setTextColor(primary);
        dumpHeader.setPadding(dp(4), dp(20), dp(4), dp(4));
        content.addView(dumpHeader);

        LinearLayout dumpCard = card(false);
        dumpCard.addView(text("Save diagnostic dump", 17, true));
        boolean repeated = FailClosedCenter.hasRepeatedFailures(this);
        String note = repeated
                ? "Repeated failures recorded. Save a small plain-text dump to a file you choose, then attach it to e-mail or share it for diagnostics. It may contain device names and recent connection logs; controller addresses are redacted."
                : "The save option becomes available after the same operation has failed closed " + FailClosedCenter.REPEATED_FAILURE_THRESHOLD + " times.";
        dumpCard.addView(text(note, 14, false));
        exportButton = pillButton("Save diagnostics dump (plain text, ≤128 KB)", repeated);
        exportButton.setEnabled(repeated);
        exportButton.setAlpha(repeated ? 1f : 0.6f);
        exportButton.setOnClickListener(v -> {
            String timestamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
            Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("text/plain")
                    .putExtra(Intent.EXTRA_TITLE, "Artemis-diagnostics-" + timestamp + ".txt");
            startActivityForResult(intent, REQUEST_SAVE_DUMP);
        });
        dumpCard.addView(exportButton, sectionParams(10));
        content.addView(dumpCard, sectionParams(6));
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_SAVE_DUMP || resultCode != Activity.RESULT_OK || data == null) return;
        Uri uri = data.getData();
        if (uri == null) return;
        try (OutputStream out = getContentResolver().openOutputStream(uri, "w")) {
            if (out == null) throw new IllegalStateException("No output stream");
            byte[] dump = FailClosedCenter.buildDiagnosticDump(this).getBytes(StandardCharsets.UTF_8);
            out.write(dump);
            out.flush();
            Toast.makeText(this, "Diagnostics saved (" + dump.length + " bytes)", Toast.LENGTH_LONG).show();
        } catch (Throwable t) {
            Toast.makeText(this, "Could not save diagnostics: " + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }
}
