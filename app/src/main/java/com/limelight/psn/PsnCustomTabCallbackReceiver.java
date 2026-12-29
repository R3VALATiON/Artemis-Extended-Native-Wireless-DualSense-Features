package com.limelight.psn;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.text.TextUtils;
import android.widget.Toast;

import com.limelight.LimeLog;
import com.limelight.RemotePlayInternetActivity;

/**
 * Receives the Chrome Custom Tabs action-button click ("Finish Sign-In").
 *
 * <p>Android's Custom Tabs engine automatically puts the currently displayed browser URL
 * into {@code intent.getDataString()}. When the user finishes signing in (including via passkeys)
 * and lands on Sony's redirect page, tapping the Custom Tabs action button sends that exact
 * {@code ?code=...} URL straight back to {@link PsnLoginActivity} or {@link RemotePlayInternetActivity}
 * with zero manual copy/paste.
 */
public class PsnCustomTabCallbackReceiver extends BroadcastReceiver {
    private static final String TAG = "PsnCustomTabReceiver";
    public static final String ACTION_CAPTURE_URL = "com.limelight.psn.ACTION_CAPTURE_REDIRECT_URL";
    public static final String EXTRA_CAPTURED_URL = "psn_captured_url";
    public static final String EXTRA_TARGET_CLASS = "psn_target_class";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String currentUrl = intent.getDataString();
        if (TextUtils.isEmpty(currentUrl)) {
            Uri uri = intent.getData();
            if (uri != null) currentUrl = uri.toString();
        }
        LimeLog.i(TAG, "Custom Tab Finish button clicked; url present=" + !TextUtils.isEmpty(currentUrl));

        String code = PsnTokenProvider.extractCodeFromInput(currentUrl);
        if (TextUtils.isEmpty(code)) {
            Toast.makeText(context,
                    "Finish signing in until Sony's redirect page loads, then tap Finish Sign-In again.",
                    Toast.LENGTH_LONG).show();
            return;
        }

        String targetClass = intent.getStringExtra(EXTRA_TARGET_CLASS);
        Class<?> target = RemotePlayInternetActivity.class;
        if (PsnLoginActivity.class.getName().equals(targetClass)) {
            target = PsnLoginActivity.class;
        }

        Intent forward = new Intent(context, target);
        forward.setAction(ACTION_CAPTURE_URL);
        forward.putExtra(EXTRA_CAPTURED_URL, currentUrl);
        forward.setData(Uri.parse(currentUrl));
        forward.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        context.startActivity(forward);
    }
}
