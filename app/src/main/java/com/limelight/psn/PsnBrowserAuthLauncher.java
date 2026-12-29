package com.limelight.psn;

import android.app.PendingIntent;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.net.Uri;
import android.os.Build;

import androidx.annotation.NonNull;
import androidx.browser.customtabs.CustomTabColorSchemeParams;
import androidx.browser.customtabs.CustomTabsIntent;

import com.limelight.LimeLog;

/**
 * Launches Sony's PSN OAuth sign-in in the real system browser via Chrome Custom Tabs so
 * WebAuthn / Android passkeys, Credential Manager, and existing browser sessions work reliably.
 *
 * <p>Attaches a 1-tap "Finish Sign-In" toolbar action button + menu item backed by
 * {@link PsnCustomTabCallbackReceiver}, so Chrome sends the redirect URL (containing {@code ?code=...})
 * straight back into Artemis without copy/paste.
 */
public final class PsnBrowserAuthLauncher {
    private static final String TAG = "PsnBrowserAuth";

    private PsnBrowserAuthLauncher() {}

    public static boolean launch(@NonNull Context context,
                                 @NonNull String authorizeUrl,
                                 @NonNull Class<?> callbackActivityClass) {
        Uri uri = Uri.parse(authorizeUrl);
        try {
            Intent actionIntent = new Intent(context, PsnCustomTabCallbackReceiver.class);
            actionIntent.setAction(PsnCustomTabCallbackReceiver.ACTION_CAPTURE_URL);
            actionIntent.putExtra(PsnCustomTabCallbackReceiver.EXTRA_TARGET_CLASS, callbackActivityClass.getName());

            int piFlags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                // Custom Tabs mutates the PendingIntent with the current page URL as Intent data!
                piFlags |= PendingIntent.FLAG_MUTABLE;
            }
            PendingIntent pendingIntent = PendingIntent.getBroadcast(context, 4209, actionIntent, piFlags);

            Bitmap checkIcon = createCheckmarkBitmap(context);

            CustomTabColorSchemeParams darkScheme = new CustomTabColorSchemeParams.Builder()
                    .setToolbarColor(0xFF141824)
                    .setSecondaryToolbarColor(0xFF141824)
                    .build();

            CustomTabsIntent customTabsIntent = new CustomTabsIntent.Builder()
                    .setDefaultColorSchemeParams(darkScheme)
                    .setColorScheme(CustomTabsIntent.COLOR_SCHEME_DARK)
                    .setShowTitle(true)
                    .setShareState(CustomTabsIntent.SHARE_STATE_ON)
                    .setActionButton(checkIcon, "Finish Sign-In", pendingIntent, true)
                    .addMenuItem("Finish PSN Sign-In (Send to Artemis)", pendingIntent)
                    .build();

            customTabsIntent.launchUrl(context, uri);
            return true;
        } catch (RuntimeException e) {
            LimeLog.w(TAG, "Custom Tabs unavailable, falling back to plain browser Intent: " + e.getMessage());
            try {
                Intent fallback = new Intent(Intent.ACTION_VIEW, uri);
                fallback.addCategory(Intent.CATEGORY_BROWSABLE);
                context.startActivity(fallback);
                return true;
            } catch (ActivityNotFoundException ex) {
                LimeLog.e(TAG, "No web browser found for PSN sign-in: " + ex.getMessage());
                return false;
            }
        }
    }

    private static Bitmap createCheckmarkBitmap(@NonNull Context context) {
        float density = context.getResources().getDisplayMetrics().density;
        int size = Math.max(24, Math.round(24 * density));
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(0xFFFFFFFF);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(2.5f, 2.5f * density));
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);

        Path path = new Path();
        path.moveTo(size * 0.18f, size * 0.52f);
        path.lineTo(size * 0.42f, size * 0.76f);
        path.lineTo(size * 0.84f, size * 0.26f);
        canvas.drawPath(path, paint);
        return bmp;
    }
}
