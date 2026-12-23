package com.limelight;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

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
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(24), dp(20), dp(24), dp(24));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(content);
        setContentView(scroll);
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
        if (bold) view.setTypeface(null, Typeface.BOLD);
        view.setPadding(0, dp(6), 0, dp(6));
        return view;
    }

    private void refresh() {
        content.removeAllViews();
        content.addView(text("Recovery & diagnostics", 24, true));
        content.addView(text("Operations that fail closed stop instead of using an unverified route or permission. Retry is available while the owning feature is active. After the same operation fails three times, you can save a plain-text diagnostic dump (maximum 128 KB) through the system file picker for e-mail or support.", 14, false));
        List<FailClosedCenter.Failure> failures = FailClosedCenter.failures(this);
        if (failures.isEmpty()) {
            content.addView(text("No fail-closed operations recorded.", 16, true));
        }
        for (FailClosedCenter.Failure failure : failures) {
            View divider = new View(this);
            divider.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(1)));
            divider.setBackgroundColor(0x33888888);
            content.addView(divider);
            content.addView(text(failure.title + " · failed " + failure.count + (failure.count == 1 ? " time" : " times"), 18, true));
            content.addView(text(failure.detail, 14, false));
            Button retry = new Button(this);
            boolean available = FailClosedCenter.canRetry(failure.id);
            retry.setText(available ? "Retry" : "Retry unavailable — no active operation");
            retry.setEnabled(available);
            retry.setOnClickListener(v -> {
                boolean ok = FailClosedCenter.retry(RecoveryActivity.this, failure.id);
                Toast.makeText(RecoveryActivity.this,
                        ok ? "Retry succeeded" : "Retry failed closed again. Review the reason and permissions.",
                        Toast.LENGTH_LONG).show();
                refresh();
            });
            content.addView(retry);
        }
        View divider = new View(this);
        divider.setLayoutParams(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)));
        divider.setBackgroundColor(0x33888888);
        content.addView(divider);
        content.addView(text("Diagnostic dump", 18, true));
        boolean repeated = FailClosedCenter.hasRepeatedFailures(this);
        String note = repeated
                ? "Repeated failures recorded. Save a small plain-text dump to a file you choose, then attach it to e-mail or share it for diagnostics. It may contain device names and recent connection logs; controller addresses are redacted."
                : "The save option becomes available after the same operation has failed closed " + FailClosedCenter.REPEATED_FAILURE_THRESHOLD + " times.";
        content.addView(text(note, 14, false));
        exportButton = new Button(this);
        exportButton.setText("Save diagnostics dump (plain text, ≤128 KB)");
        exportButton.setEnabled(repeated);
        exportButton.setOnClickListener(v -> {
            String timestamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
            Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("text/plain")
                    .putExtra(Intent.EXTRA_TITLE, "Artemis-diagnostics-" + timestamp + ".txt");
            startActivityForResult(intent, REQUEST_SAVE_DUMP);
        });
        content.addView(exportButton);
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
