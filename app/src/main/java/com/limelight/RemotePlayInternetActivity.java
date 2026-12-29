package com.limelight;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.limelight.psn.PsnTokenProvider;
import com.limelight.utils.UiHelper;

/**
 * Internet Remote Play via PSN.
 *
 * <p>Orchestrates PSN authentication and Internet Remote Play registration:
 * <ol>
 *   <li>Authenticate with Sony PSN via {@link PsnTokenProvider} using the system browser
 *       (Chrome, Brave, etc.) with Sony's registered redirect URI
 *       ({@code com.scee.psxandroid.scecompcall://redirect}) so Passkeys and password managers work.
 *       If the official PS App intercepts the scheme or the browser stops on the redirect page,
 *       users can also paste the redirect URL directly.</li>
 *   <li>Exchange the authorization code for PSN access &amp; refresh JWT tokens and store them in
 *       {@link PsnTokenProvider} ({@code artemis_psn_tokens}, shared with
 *       {@link com.limelight.remoteplay.RemotePlayLocalActivity}).</li>
 *   <li>Invoke native Chiaki-NG JNI entry points ({@code chiaki-jni}) for PSN holepunch
 *       registration and session lifecycle.</li>
 * </ol>
 */
public class RemotePlayInternetActivity extends AppCompatActivity
        implements PsnTokenProvider.PsnAuthListener
{
    private static final String TAG = "RemotePlayInternet";

    private final Handler main = new Handler(Looper.getMainLooper());

    // Resolved Material 3 Expressive colors (supports Android 12+ Dynamic Colors automatically).
    private int colorSurface;
    private int colorSurfaceContainer;
    private int colorSurfaceContainerLow;
    private int colorSurfaceContainerHigh;
    private int colorPrimary;
    private int colorOnPrimary;
    private int colorPrimaryContainer;
    private int colorOnPrimaryContainer;
    private int colorSecondaryContainer;
    private int colorOnSecondaryContainer;
    private int colorTertiaryContainer;
    private int colorOnTertiaryContainer;
    private int colorOnSurface;
    private int colorOnSurfaceVariant;
    private int colorOutlineVariant;
    private int colorError;
    private int colorErrorContainer;
    private int colorOnErrorContainer;
    private int colorSuccess;
    private int colorSuccessContainer;
    private int colorOnSuccessContainer;

    // PSN auth
    private PsnTokenProvider tokenProvider;
    private boolean hasValidToken = false;

    // Registration results (from Chiaki regist.c PSN path).
    private byte[] registKey;        // RP-RegistKey -> rp_regist_key (RPCrypt 'morning' key)
    private byte[] rpKey;            // RP-Key
    private byte[] serverMac;        // PS5-Mac
    private String serverNickname;   // PS5-Nickname

    // UI
    private LinearLayout root;
    private ScrollView pageScroll;
    private TextView headerStatusChip;
    private TextView statusTitle;
    private TextView statusDetails;
    private TextView logView;
    private ScrollView logScrollView;
    private EditText pinInput;
    private Button authButton;
    private Button pasteRedirectButton;
    private Button signOutButton;
    private Button registerButton;
    private Button connectButton;
    private Button disconnectButton;
    private LinearLayout errorPanel;
    private TextView errorTitle;
    private TextView errorMessage;
    private Button errorSignInButton;
    private Button errorCancelButton;

    private enum State { IDLE, AUTHENTICATING, REGISTERING, CONNECTING, STREAMING, ERROR }
    private State state = State.IDLE;

    @Override
    protected void onCreate(Bundle savedInstanceState)
    {
        super.onCreate(savedInstanceState);
        setTitle(R.string.internet_remote_play_title);
        UiHelper.setLocale(this);
        resolveThemeColors();
        setContentView(buildContent());
        applyWindowInsets();
        applyResponsiveContentWidth();

        try
        {
            tokenProvider = new PsnTokenProvider(this);
        }
        catch (Exception e)
        {
            setError("Failed to initialise PSN token provider: " + e.getMessage());
        }

        // Handle OAuth redirect if this activity was launched from the system browser.
        boolean handledRedirect = handleIntentRedirect(getIntent());
        if (!handledRedirect)
        {
            refresh();
        }
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig)
    {
        super.onConfigurationChanged(newConfig);
        applyResponsiveContentWidth();
    }

    @Override
    protected void onNewIntent(Intent intent)
    {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntentRedirect(intent);
    }

    @Override
    protected void onDestroy()
    {
        if (nativeAvailable && state == State.STREAMING)
        {
            stopSessionNative();
        }
        super.onDestroy();
    }

    /* ---------------------------------------------------------------- */
    /* PSN redirect handling (system browser OAuth flow + paste fallback) */
    /* ---------------------------------------------------------------- */

    private boolean handleIntentRedirect(Intent intent)
    {
        if (intent == null) return false;
        Uri data = intent.getData();
        if (data == null) return false;

        String scheme = data.getScheme();
        String host = data.getHost();
        boolean isSonyRedirect = "com.scee.psxandroid.scecompcall".equals(scheme)
                && "redirect".equals(host);
        boolean isLegacyRedirect = "com.r3valation.artemis.dualsense".equals(scheme)
                && "psn-redirect".equals(host);

        if (!isSonyRedirect && !isLegacyRedirect)
        {
            return false;
        }

        String error = data.getQueryParameter("error");
        if (error != null && !error.isEmpty())
        {
            String desc = data.getQueryParameter("error_description");
            setError("PSN authorization failed: " + error + (desc != null ? " (" + desc + ")" : ""));
            return true;
        }

        String code = data.getQueryParameter("code");
        if (code != null && !code.isEmpty())
        {
            exchangeAuthCode(code);
        }
        else
        {
            setError("PSN redirect did not contain an authorization code.");
        }
        return true;
    }

    private void exchangeAuthCode(String code)
    {
        if (tokenProvider == null)
        {
            setError("PSN token provider is unavailable.");
            return;
        }
        hideError();
        setState(State.AUTHENTICATING);
        statusTitle.setText("Signing in to PSN");
        statusTitle.setTextColor(colorOnSurface);
        statusDetails.setText("Exchanging authorization code for PSN tokens...");
        log("Received authorization code from PSN. Exchanging for tokens...");
        tokenProvider.exchangeCodeForTokens(code, this);
    }

    private void showPasteRedirectDialog()
    {
        EditText input = new EditText(this);
        input.setHint("com.scee.psxandroid.scecompcall://redirect?code=...");
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setSingleLine(false);
        input.setMaxLines(4);
        input.setMinHeight(dp(48));
        input.setBackgroundResource(R.drawable.bg_m3_input_field);
        input.setPadding(dp(14), dp(12), dp(14), dp(12));
        input.setTextColor(colorOnSurface);
        input.setHintTextColor(colorOnSurfaceVariant);

        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(dp(20), dp(12), dp(20), dp(4));
        container.addView(input, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        new MaterialAlertDialogBuilder(this)
                .setTitle("Paste PSN redirect URL")
                .setMessage("After signing in to Sony in your browser, if Artemis does not reopen automatically, copy the full redirect URL (or just the code parameter) and paste it here.")
                .setView(container)
                .setPositiveButton("Sign in", (dialog, which) -> {
                    String raw = input.getText() != null ? input.getText().toString() : "";
                    String code = PsnTokenProvider.extractCodeFromInput(raw);
                    if (code == null || code.isEmpty())
                    {
                        setError("Could not find a ?code= parameter in the pasted URL.");
                        return;
                    }
                    exchangeAuthCode(code);
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void signOutPsn()
    {
        if (nativeAvailable && state == State.STREAMING)
        {
            stopSessionNative();
        }
        if (tokenProvider != null)
        {
            tokenProvider.clearTokens();
        }
        if (nativeAvailable)
        {
            try
            {
                setPsnAccessToken(null);
            }
            catch (Throwable ignored)
            {
            }
        }
        hasValidToken = false;
        registKey = null;
        rpKey = null;
        serverMac = null;
        serverNickname = null;
        hideError();
        statusTitle.setText("Sign in required");
        statusTitle.setTextColor(colorOnSurface);
        statusDetails.setText("Sign in with PlayStation Network to store an OAuth token.");
        log("Signed out of PlayStation Network and cleared stored tokens.");
        setState(State.IDLE);
    }

    /* ---------------------------------------------------------------- */
    /* PsnTokenProvider.PsnAuthListener                                 */
    /* ---------------------------------------------------------------- */

    @Override
    public void onPsnAuthenticated(PsnTokenProvider.PsnTokens tokens)
    {
        main.post(() -> {
            hasValidToken = tokens != null && tokens.accessToken != null && !tokens.accessToken.isEmpty();
            hideError();
            statusTitle.setText("PSN signed in");
            statusTitle.setTextColor(colorSuccess);
            statusDetails.setText("PSN access token stored. Ready for console registration.");
            log("PSN authenticated. Access token valid: " + (tokens != null && tokens.accessTokenValid())
                    + ", refresh usable: " + (tokens != null && tokens.refreshTokenUsable()));
            setState(State.IDLE);
        });
    }

    @Override
    public void onPsnError(String error)
    {
        main.post(() -> {
            if ("refresh_required".equals(error))
            {
                hasValidToken = false;
                statusTitle.setText(getString(R.string.internet_remote_play_idle));
                statusTitle.setTextColor(colorOnSurface);
                statusDetails.setText("Sign in with PlayStation Network to store an OAuth token.");
                setState(State.IDLE);
                return;
            }
            setError("PSN authentication failed: " + error);
        });
    }

    /* ---------------------------------------------------------------- */
    /* UI                                                               */
    /* ---------------------------------------------------------------- */

    private void resolveThemeColors()
    {
        colorSurface = themeColor(com.google.android.material.R.attr.colorSurface, R.color.m3_surface);
        colorSurfaceContainer = themeColor(com.google.android.material.R.attr.colorSurfaceContainer, R.color.m3_surface_container);
        colorSurfaceContainerLow = themeColor(com.google.android.material.R.attr.colorSurfaceContainerLow, R.color.m3_surface_container_low);
        colorSurfaceContainerHigh = themeColor(com.google.android.material.R.attr.colorSurfaceContainerHigh, R.color.m3_surface_container_high);
        colorPrimary = themeColor(androidx.appcompat.R.attr.colorPrimary, R.color.m3_primary);
        colorOnPrimary = themeColor(com.google.android.material.R.attr.colorOnPrimary, R.color.m3_on_primary);
        colorPrimaryContainer = themeColor(com.google.android.material.R.attr.colorPrimaryContainer, R.color.m3_primary_container);
        colorOnPrimaryContainer = themeColor(com.google.android.material.R.attr.colorOnPrimaryContainer, R.color.m3_on_primary_container);
        colorSecondaryContainer = themeColor(com.google.android.material.R.attr.colorSecondaryContainer, R.color.m3_secondary_container);
        colorOnSecondaryContainer = themeColor(com.google.android.material.R.attr.colorOnSecondaryContainer, R.color.m3_on_secondary_container);
        colorTertiaryContainer = themeColor(com.google.android.material.R.attr.colorTertiaryContainer, R.color.m3_tertiary_container);
        colorOnTertiaryContainer = themeColor(com.google.android.material.R.attr.colorOnTertiaryContainer, R.color.m3_on_tertiary_container);
        colorOnSurface = themeColor(com.google.android.material.R.attr.colorOnSurface, R.color.m3_on_surface);
        colorOnSurfaceVariant = themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant, R.color.m3_on_surface_variant);
        colorOutlineVariant = themeColor(com.google.android.material.R.attr.colorOutlineVariant, R.color.m3_outline_variant);
        colorError = themeColor(androidx.appcompat.R.attr.colorError, R.color.m3_error);
        colorErrorContainer = themeColor(com.google.android.material.R.attr.colorErrorContainer, R.color.m3_error_container);
        colorOnErrorContainer = themeColor(com.google.android.material.R.attr.colorOnErrorContainer, R.color.m3_on_error_container);
        colorSuccess = ContextCompat.getColor(this, R.color.m3_success);
        colorSuccessContainer = ContextCompat.getColor(this, R.color.m3_success_container);
        colorOnSuccessContainer = ContextCompat.getColor(this, R.color.m3_on_success_container);
    }

    private int themeColor(int attrRes, int fallbackColorRes)
    {
        return MaterialColors.getColor(this, attrRes, ContextCompat.getColor(this, fallbackColorRes));
    }

    private View buildContent()
    {
        pageScroll = new ScrollView(this);
        pageScroll.setFillViewport(true);
        pageScroll.setClipToPadding(false);
        pageScroll.setBackgroundColor(colorSurface);

        FrameLayout centerFrame = new FrameLayout(this);
        pageScroll.addView(centerFrame, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(16), dp(18), dp(32));
        FrameLayout.LayoutParams rootParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        rootParams.gravity = Gravity.CENTER_HORIZONTAL;
        centerFrame.addView(root, rootParams);

        LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        cardParams.setMargins(0, 0, 0, dp(16));

        // 1. Expressive Header: circular tonal back button + headline/subtitle + status pill chip.
        LinearLayout headerRow = new LinearLayout(this);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        headerRow.setPadding(0, 0, 0, dp(12));

        ImageButton backButton = new ImageButton(this);
        backButton.setImageResource(R.drawable.ic_arrow_back);
        backButton.setColorFilter(colorOnSurface);
        backButton.setBackgroundResource(R.drawable.bg_m3_icon_button);
        backButton.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        backButton.setPadding(dp(12), dp(12), dp(12), dp(12));
        backButton.setContentDescription("Navigate up");
        backButton.setFocusable(true);
        backButton.setOnClickListener(v -> finish());
        LinearLayout.LayoutParams backParams = new LinearLayout.LayoutParams(dp(48), dp(48));
        backParams.setMarginEnd(dp(12));
        headerRow.addView(backButton, backParams);

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);

        TextView title = new TextView(this);
        title.setText("Remote Play (Internet)");
        title.setTextSize(24);
        title.setLetterSpacing(-0.01f);
        title.setTextColor(colorOnSurface);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        titleCol.addView(title);

        TextView subtitle = new TextView(this);
        subtitle.setText(getString(R.string.internet_remote_play_subtitle));
        subtitle.setTextSize(14);
        subtitle.setTextColor(colorOnSurfaceVariant);
        subtitle.setPadding(0, dp(2), 0, 0);
        titleCol.addView(subtitle);

        headerRow.addView(titleCol, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(headerRow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        // Status pill chip row below headline for clean breathing room on narrow phones & tablets.
        LinearLayout chipRow = new LinearLayout(this);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        chipRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams chipRowParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        chipRowParams.setMargins(0, 0, 0, dp(16));

        headerStatusChip = pill("Sign in required", colorSurfaceContainerHigh, colorOnSurfaceVariant, true);
        LinearLayout.LayoutParams chipParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        chipParams.setMarginEnd(dp(8));
        chipRow.addView(headerStatusChip, chipParams);

        TextView engineChip = pill(
                nativeAvailable ? "Native engine WIP" : "Native engine offline",
                colorTertiaryContainer,
                colorOnTertiaryContainer,
                false);
        chipRow.addView(engineChip, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        root.addView(chipRow, chipRowParams);

        // 2. Error / notice panel (shown when auth or native step fails).
        errorPanel = new LinearLayout(this);
        errorPanel.setOrientation(LinearLayout.VERTICAL);
        errorPanel.setPadding(dp(16), dp(16), dp(16), dp(16));
        GradientDrawable errorBg = new GradientDrawable();
        errorBg.setColor(colorErrorContainer);
        errorBg.setStroke(dp(1), colorError);
        errorBg.setCornerRadius(dp(20));
        errorPanel.setBackground(errorBg);

        errorTitle = new TextView(this);
        errorTitle.setText("Remote Play notice");
        errorTitle.setTextSize(16);
        errorTitle.setTextColor(colorOnErrorContainer);
        errorTitle.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        errorPanel.addView(errorTitle);

        errorMessage = new TextView(this);
        errorMessage.setTextSize(14);
        errorMessage.setTextColor(colorOnErrorContainer);
        errorMessage.setPadding(0, dp(4), 0, 0);
        errorPanel.addView(errorMessage);

        LinearLayout errorActions = new LinearLayout(this);
        errorActions.setOrientation(LinearLayout.HORIZONTAL);
        errorActions.setGravity(Gravity.END);
        errorActions.setPadding(0, dp(12), 0, 0);

        errorCancelButton = styledPillButton("Dismiss", ButtonVariant.OUTLINED, v -> {
            hideError();
            setState(State.IDLE);
        });
        errorCancelButton.setTextColor(colorOnErrorContainer);
        LinearLayout.LayoutParams errCancelParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        errCancelParams.setMarginEnd(dp(8));
        errorActions.addView(errorCancelButton, errCancelParams);

        errorSignInButton = styledPillButton("Sign in", ButtonVariant.PRIMARY, v -> startPsnAuth());
        errorActions.addView(errorSignInButton, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        errorPanel.addView(errorActions);
        root.addView(errorPanel, cardParams);
        errorPanel.setVisibility(View.GONE);

        // 3. PSN Account Card.
        LinearLayout accountCard = card();
        accountCard.addView(sectionOverline("PlayStation Network account"));

        LinearLayout stateRow = new LinearLayout(this);
        stateRow.setOrientation(LinearLayout.HORIZONTAL);
        stateRow.setGravity(Gravity.CENTER_VERTICAL);
        stateRow.setPadding(0, dp(4), 0, dp(14));

        ImageView psnIcon = new ImageView(this);
        psnIcon.setImageResource(R.drawable.ic_remote_play);
        psnIcon.setColorFilter(colorOnPrimaryContainer);
        psnIcon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        psnIcon.setPadding(dp(10), dp(10), dp(10), dp(10));
        GradientDrawable iconBg = new GradientDrawable();
        iconBg.setShape(GradientDrawable.OVAL);
        iconBg.setColor(colorPrimaryContainer);
        psnIcon.setBackground(iconBg);
        LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(dp(44), dp(44));
        iconParams.setMarginEnd(dp(12));
        stateRow.addView(psnIcon, iconParams);

        LinearLayout stateTexts = new LinearLayout(this);
        stateTexts.setOrientation(LinearLayout.VERTICAL);

        statusTitle = new TextView(this);
        statusTitle.setText(getString(R.string.internet_remote_play_idle));
        statusTitle.setTextSize(17);
        statusTitle.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        statusTitle.setTextColor(colorOnSurface);
        stateTexts.addView(statusTitle);

        statusDetails = new TextView(this);
        statusDetails.setTextSize(13);
        statusDetails.setTextColor(colorOnSurfaceVariant);
        statusDetails.setPadding(0, dp(3), 0, 0);
        stateTexts.addView(statusDetails);

        stateRow.addView(stateTexts, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        accountCard.addView(stateRow);

        authButton = styledPillButton(
                getString(R.string.internet_remote_play_sign_in_psn),
                ButtonVariant.PRIMARY,
                v -> startPsnAuth());
        LinearLayout.LayoutParams fullBtnParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        fullBtnParams.setMargins(0, 0, 0, dp(10));
        accountCard.addView(authButton, fullBtnParams);

        LinearLayout secondaryAuthRow = new LinearLayout(this);
        secondaryAuthRow.setOrientation(LinearLayout.HORIZONTAL);
        secondaryAuthRow.setGravity(Gravity.CENTER_VERTICAL);

        pasteRedirectButton = styledPillButton(
                "Paste redirect URL",
                ButtonVariant.TONAL,
                v -> showPasteRedirectDialog());
        LinearLayout.LayoutParams halfBtnStart = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        secondaryAuthRow.addView(pasteRedirectButton, halfBtnStart);

        signOutButton = styledPillButton(
                "Sign out",
                ButtonVariant.OUTLINED,
                v -> signOutPsn());
        LinearLayout.LayoutParams signOutParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        signOutParams.setMarginStart(dp(10));
        signOutButton.setVisibility(View.GONE);
        secondaryAuthRow.addView(signOutButton, signOutParams);

        accountCard.addView(secondaryAuthRow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        root.addView(accountCard, cardParams);

        // 4. Console Registration & Session Card.
        LinearLayout sessionCard = card();
        sessionCard.addView(sectionOverline("Console registration & session"));

        TextView pinLabel = new TextView(this);
        pinLabel.setText("8-digit Remote Play link code");
        pinLabel.setTextSize(14);
        pinLabel.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        pinLabel.setTextColor(colorOnSurface);
        pinLabel.setPadding(0, dp(4), 0, dp(2));
        sessionCard.addView(pinLabel);

        TextView pinHint = new TextView(this);
        pinHint.setText("On your PS5 or PS4, open Settings → System → Remote Play → Link Device to view the 8-digit code.");
        pinHint.setTextSize(13);
        pinHint.setTextColor(colorOnSurfaceVariant);
        pinHint.setPadding(0, 0, 0, dp(10));
        sessionCard.addView(pinHint);

        pinInput = new EditText(this);
        pinInput.setHint("0000 0000");
        pinInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        pinInput.setFilters(new InputFilter[]{ new InputFilter.LengthFilter(8) });
        pinInput.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        pinInput.setLetterSpacing(0.15f);
        pinInput.setTextSize(17);
        pinInput.setSingleLine(true);
        pinInput.setMinHeight(dp(48));
        pinInput.setBackgroundResource(R.drawable.bg_m3_input_field);
        pinInput.setPadding(dp(16), dp(12), dp(16), dp(12));
        pinInput.setTextColor(colorOnSurface);
        pinInput.setHintTextColor(colorOnSurfaceVariant);
        LinearLayout.LayoutParams pinParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        pinParams.setMargins(0, 0, 0, dp(14));
        sessionCard.addView(pinInput, pinParams);

        LinearLayout sessionActions = new LinearLayout(this);
        sessionActions.setOrientation(LinearLayout.HORIZONTAL);
        sessionActions.setGravity(Gravity.CENTER_VERTICAL);

        registerButton = styledPillButton(
                getString(R.string.internet_remote_play_register),
                ButtonVariant.TONAL,
                v -> startRegistration());
        registerButton.setEnabled(false);
        LinearLayout.LayoutParams leftBtn = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        leftBtn.setMarginEnd(dp(8));
        sessionActions.addView(registerButton, leftBtn);

        connectButton = styledPillButton(
                "Start stream",
                ButtonVariant.PRIMARY,
                v -> startSession());
        connectButton.setEnabled(false);
        LinearLayout.LayoutParams rightBtn = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        sessionActions.addView(connectButton, rightBtn);

        sessionCard.addView(sessionActions, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        disconnectButton = styledPillButton(
                getString(R.string.internet_remote_play_disconnect),
                ButtonVariant.DESTRUCTIVE,
                v -> disconnect());
        disconnectButton.setEnabled(false);
        disconnectButton.setVisibility(View.GONE);
        LinearLayout.LayoutParams disconnectParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        disconnectParams.setMargins(0, dp(10), 0, 0);
        sessionCard.addView(disconnectButton, disconnectParams);

        // Honest subtle tonal callout explaining current native streaming status in plain English.
        LinearLayout wipCallout = nestedBox(colorSurfaceContainerHigh, false);
        LinearLayout.LayoutParams wipParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        wipParams.setMargins(0, dp(14), 0, 0);

        TextView wipTitle = new TextView(this);
        wipTitle.setText("Streaming preview notice");
        wipTitle.setTextSize(13);
        wipTitle.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        wipTitle.setTextColor(colorOnSurface);
        wipCallout.addView(wipTitle);

        TextView wipBody = new TextView(this);
        wipBody.setText(nativeAvailable
                ? "PlayStation account sign-in works today and saves your token for both LAN and Internet Remote Play. Live console registration and video streaming are still in progress and currently run in preview mode."
                : "PlayStation account sign-in works today and saves your token for future sessions. The native Remote Play streaming engine is not available in this build yet.");
        wipBody.setTextSize(12);
        wipBody.setTextColor(colorOnSurfaceVariant);
        wipBody.setPadding(0, dp(3), 0, 0);
        wipCallout.addView(wipBody);
        sessionCard.addView(wipCallout, wipParams);

        root.addView(sessionCard, cardParams);

        // 5. Activity Log Card.
        LinearLayout logCard = card();
        logCard.addView(sectionOverline("Activity log"));
        logCard.addView(panelSubtitle("Sign-in, registration, and session events"));

        LinearLayout logContainer = nestedBox(colorSurfaceContainerLow, true);
        logView = new TextView(this);
        logView.setTextSize(11);
        logView.setTextColor(colorOnSurfaceVariant);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setTextIsSelectable(true);

        logScrollView = new ScrollView(this);
        logScrollView.setFillViewport(true);
        logScrollView.setNestedScrollingEnabled(true);
        logScrollView.addView(logView, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        logContainer.addView(logScrollView, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(196)));

        LinearLayout.LayoutParams logBoxParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        logBoxParams.setMargins(0, dp(10), 0, 0);
        logCard.addView(logContainer, logBoxParams);
        root.addView(logCard, cardParams);

        return pageScroll;
    }

    private void applyWindowInsets()
    {
        if (pageScroll == null)
        {
            return;
        }
        final int baseLeft = pageScroll.getPaddingLeft();
        final int baseTop = pageScroll.getPaddingTop();
        final int baseRight = pageScroll.getPaddingRight();
        final int baseBottom = pageScroll.getPaddingBottom();
        ViewCompat.setOnApplyWindowInsetsListener(pageScroll, (view, windowInsets) -> {
            Insets bars = windowInsets.getInsets(
                    WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            view.setPadding(
                    baseLeft + bars.left,
                    baseTop + bars.top,
                    baseRight + bars.right,
                    baseBottom + bars.bottom);
            return windowInsets;
        });
        ViewCompat.requestApplyInsets(pageScroll);
    }

    private void applyResponsiveContentWidth()
    {
        if (root == null)
        {
            return;
        }
        int maxWidth = getResources().getDimensionPixelSize(R.dimen.m3_max_content_width);
        int screenWidth = getResources().getDisplayMetrics().widthPixels;
        ViewGroup.LayoutParams lp = root.getLayoutParams();
        if (lp != null)
        {
            lp.width = screenWidth > maxWidth ? maxWidth : ViewGroup.LayoutParams.MATCH_PARENT;
            root.setLayoutParams(lp);
        }
    }

    private void updateHeaderChip()
    {
        if (headerStatusChip == null)
        {
            return;
        }
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(999));
        if (state == State.STREAMING)
        {
            headerStatusChip.setText("Streaming");
            bg.setColor(colorSuccessContainer);
            headerStatusChip.setTextColor(colorOnSuccessContainer);
        }
        else if (state == State.AUTHENTICATING || state == State.REGISTERING || state == State.CONNECTING)
        {
            headerStatusChip.setText("Working...");
            bg.setColor(colorPrimaryContainer);
            headerStatusChip.setTextColor(colorOnPrimaryContainer);
        }
        else if (hasValidToken)
        {
            headerStatusChip.setText("Signed in");
            bg.setColor(colorSuccessContainer);
            headerStatusChip.setTextColor(colorOnSuccessContainer);
        }
        else
        {
            headerStatusChip.setText("Sign in required");
            bg.setColor(colorSurfaceContainerHigh);
            bg.setStroke(dp(1), colorOutlineVariant);
            headerStatusChip.setTextColor(colorOnSurfaceVariant);
        }
        headerStatusChip.setBackground(bg);
    }

    /* ---------------------------------------------------------------- */
    /* Flow                                                             */
    /* ---------------------------------------------------------------- */

    private void startPsnAuth()
    {
        hideError();
        setState(State.AUTHENTICATING);
        log("Opening PSN sign-in in system browser (redirect_uri=" + PsnTokenProvider.REDIRECT_URI + ")...");

        String authorizeUrl = PsnTokenProvider.buildBrowserAuthorizeUrl();
        Intent browserIntent = new Intent(Intent.ACTION_VIEW, Uri.parse(authorizeUrl));
        try
        {
            startActivity(browserIntent);
            statusTitle.setText("Waiting for PSN sign-in");
            statusTitle.setTextColor(colorOnSurface);
            statusDetails.setText("Finish signing in in your browser, or tap Paste redirect URL if the browser stays on the redirect page.");
        }
        catch (ActivityNotFoundException e)
        {
            setError("No browser app found to open PSN sign-in.");
        }
    }

    private void startRegistration()
    {
        if (!nativeAvailable)
        {
            setError("Native registration library (chiaki-jni) is not loaded.");
            return;
        }
        if (registKey != null && rpKey != null)
        {
            log("Existing RegistKey / RP-Key present; skipping re-registration.");
            connectButton.setEnabled(true);
            setState(State.IDLE);
            return;
        }
        String pin = pinInput != null && pinInput.getText() != null
                ? pinInput.getText().toString().trim()
                : "";
        if (!pin.isEmpty() && pin.length() != 8)
        {
            setError("Enter all 8 digits shown on your PlayStation console, or leave blank to check PSN registration status.");
            return;
        }
        hideError();
        setState(State.REGISTERING);
        if (!pin.isEmpty())
        {
            log("Starting holepunch registration with 8-digit console PIN (PSN path, /sie/ps5/rp/sess/rgst)...");
        }
        else
        {
            log("Starting holepunch registration (PSN path, /sie/ps5/rp/sess/rgst)...");
        }

        // Fetch valid token (refreshing silently if expired) and call native JNI off the main thread.
        new Thread(() ->
        {
            try
            {
                String token = tokenProvider != null ? tokenProvider.getAccessToken() : null;
                if (token != null && !token.isEmpty())
                {
                    setPsnAccessToken(token);
                    log("PSN access token passed to native registration.");
                }
                else
                {
                    log("WARNING: No valid PSN access token cached - registration may fail.");
                }

                RegistResult result = registerPsnHolepunch();
                main.post(() -> {
                    if (result == null)
                    {
                        setError("Native registration returned no result.");
                        return;
                    }
                    if (result.ok)
                    {
                        registKey = result.registKey;
                        rpKey = result.rpKey;
                        serverMac = result.serverMac;
                        serverNickname = result.nickname;
                        connectButton.setEnabled(true);
                        log("Registration OK: RegistKey=" + hex(result.registKey)
                                + ", RP-Key=" + hex(result.rpKey)
                                + ", nickname=" + result.nickname);
                        setState(State.IDLE);
                    }
                    else
                    {
                        setError("Registration failed: " + result.error);
                    }
                });
            }
            catch (Exception e)
            {
                main.post(() -> setError("Registration exception: " + e.getMessage()));
            }
        }, "PsnHolepunchRegist").start();
    }

    private void startSession()
    {
        if (!nativeAvailable)
        {
            setError("Native session library (chiaki-jni) is not loaded.");
            return;
        }
        if (registKey == null || rpKey == null)
        {
            setError("No RegistKey / RP-Key; register first.");
            return;
        }
        hideError();
        setState(State.CONNECTING);
        log("Establishing internet Remote Play session to PS5...");

        new Thread(() ->
        {
            try
            {
                boolean ok = establishSessionNative();
                main.post(() -> {
                    if (ok)
                    {
                        connectButton.setEnabled(false);
                        disconnectButton.setEnabled(true);
                        statusTitle.setText(getString(R.string.internet_remote_play_streaming));
                        statusTitle.setTextColor(colorSuccess);
                        statusDetails.setText("Internet Remote Play session active · "
                                + (serverNickname != null ? serverNickname : "PS5"));
                        log("Internet Remote Play session established.");
                        setState(State.STREAMING);
                    }
                    else
                    {
                        setError("Session establishment failed (native Chiaki-NG transport not yet wired).");
                    }
                });
            }
            catch (Exception e)
            {
                main.post(() -> setError("Session exception: " + e.getMessage()));
            }
        }, "PsnSessionConnect").start();
    }

    private void disconnect()
    {
        if (nativeAvailable)
        {
            stopSessionNative();
        }
        statusTitle.setText(hasValidToken ? "PSN signed in" : getString(R.string.internet_remote_play_idle));
        statusTitle.setTextColor(hasValidToken ? colorSuccess : colorOnSurface);
        statusDetails.setText(hasValidToken
                ? "PSN access token stored. Ready for console registration."
                : "Sign in with PlayStation Network to store an OAuth token.");
        log("Session terminated.");
        setState(State.IDLE);
    }

    /* ---------------------------------------------------------------- */
    /* Native registration / session (wired via chiaki_jni_wrapper.c)   */
    /* ---------------------------------------------------------------- */

    @Nullable
    private native RegistResult registerPsnHolepunch();

    private native boolean establishSessionNative();

    private native void stopSessionNative();

    private native void setPsnAccessToken(String token);

    // True when chiaki-jni was loaded; set in the static initializer.
    private static boolean nativeAvailable;

    /* ---------------------------------------------------------------- */
    /* Helpers                                                          */
    /* ---------------------------------------------------------------- */

    private void setState(State state)
    {
        this.state = state;
        boolean busy = state == State.AUTHENTICATING || state == State.REGISTERING
                || state == State.CONNECTING;
        authButton.setEnabled(!busy && state != State.STREAMING);
        authButton.setText(hasValidToken
                ? "Re-authenticate with PSN"
                : getString(R.string.internet_remote_play_sign_in_psn));
        pasteRedirectButton.setEnabled(state != State.STREAMING && state != State.REGISTERING
                && state != State.CONNECTING);
        if (signOutButton != null)
        {
            signOutButton.setVisibility(hasValidToken ? View.VISIBLE : View.GONE);
            signOutButton.setEnabled(!busy);
        }
        if (pinInput != null)
        {
            pinInput.setEnabled(!busy && state != State.STREAMING);
        }
        registerButton.setEnabled(!busy && hasValidToken && state != State.STREAMING);
        connectButton.setEnabled(!busy && registKey != null && rpKey != null
                && state != State.STREAMING);
        disconnectButton.setEnabled(state == State.STREAMING);
        disconnectButton.setVisibility(state == State.STREAMING ? View.VISIBLE : View.GONE);
        updateHeaderChip();
    }

    private void setError(String message)
    {
        main.post(() -> {
            statusTitle.setText(getString(R.string.internet_remote_play_error));
            statusTitle.setTextColor(colorError);
            statusDetails.setText(message);
            errorTitle.setText("Remote Play notice");
            errorMessage.setText(message);
            errorPanel.setVisibility(View.VISIBLE);
            log("ERROR: " + message);
            setState(State.ERROR);
        });
    }

    private void hideError()
    {
        if (errorPanel != null)
        {
            errorPanel.setVisibility(View.GONE);
        }
    }

    private void log(String message)
    {
        main.post(() -> {
            String line = java.text.SimpleDateFormat.getTimeInstance().format(new java.util.Date())
                    + " " + message;
            if (logView != null)
            {
                logView.append(line + "\n");
                if (logScrollView != null)
                {
                    logScrollView.post(() -> logScrollView.fullScroll(View.FOCUS_DOWN));
                }
            }
            android.util.Log.d(TAG, message);
        });
    }

    private static String hex(byte[] bytes)
    {
        if (bytes == null) return "null";
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) sb.append(String.format("%02X", b));
        return sb.toString();
    }

    private void refresh()
    {
        if (tokenProvider != null)
        {
            // Never perform blocking network refresh on the main thread.
            if (tokenProvider.hasStoredCredentials())
            {
                statusTitle.setText("Checking PSN session");
                statusTitle.setTextColor(colorOnSurface);
                statusDetails.setText("Validating stored PSN token...");
                tokenProvider.getValidTokensAsync(this);
                return;
            }
        }
        hasValidToken = false;
        statusTitle.setText(getString(R.string.internet_remote_play_idle));
        statusTitle.setTextColor(colorOnSurface);
        statusDetails.setText("Sign in with PlayStation Network to store an OAuth token.");
        setState(State.IDLE);
    }

    /* ---------------------------------------------------------------- */
    /* Layout helpers                                                   */
    /* ---------------------------------------------------------------- */

    private enum ButtonVariant { PRIMARY, TONAL, OUTLINED, DESTRUCTIVE }

    private LinearLayout card()
    {
        LinearLayout view = new LinearLayout(this);
        view.setOrientation(LinearLayout.VERTICAL);
        view.setPadding(dp(18), dp(16), dp(18), dp(16));
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(colorSurfaceContainer);
        cardBg.setStroke(dp(1), colorOutlineVariant);
        cardBg.setCornerRadius(getResources().getDimensionPixelSize(R.dimen.m3_corner_card));
        view.setBackground(cardBg);
        return view;
    }

    private LinearLayout nestedBox(int bgColor, boolean outlined)
    {
        LinearLayout view = new LinearLayout(this);
        view.setOrientation(LinearLayout.VERTICAL);
        view.setPadding(dp(14), dp(12), dp(14), dp(12));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        if (outlined)
        {
            bg.setStroke(dp(1), colorOutlineVariant);
        }
        bg.setCornerRadius(getResources().getDimensionPixelSize(R.dimen.m3_corner_card_nested));
        view.setBackground(bg);
        return view;
    }

    private TextView sectionOverline(String title)
    {
        TextView heading = new TextView(this);
        heading.setText(title);
        heading.setTextSize(13);
        heading.setLetterSpacing(0.02f);
        heading.setTextColor(colorPrimary);
        heading.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        heading.setPadding(0, 0, 0, dp(6));
        return heading;
    }

    private TextView panelSubtitle(String subtitle)
    {
        TextView sub = new TextView(this);
        sub.setText(subtitle);
        sub.setTextSize(13);
        sub.setTextColor(colorOnSurfaceVariant);
        return sub;
    }

    private MaterialButton styledPillButton(String value, ButtonVariant variant, View.OnClickListener action)
    {
        MaterialButton button = new MaterialButton(this);
        button.setText(value);
        button.setTextSize(14);
        button.setAllCaps(false);
        button.setInsetTop(0);
        button.setInsetBottom(0);
        button.setMinHeight(dp(48));
        button.setCornerRadius(dp(999));
        button.setPadding(dp(18), dp(10), dp(18), dp(10));
        button.setOnClickListener(action);

        switch (variant)
        {
            case PRIMARY:
                button.setBackgroundTintList(ColorStateList.valueOf(colorPrimary));
                button.setTextColor(colorOnPrimary);
                break;
            case TONAL:
                button.setBackgroundTintList(ColorStateList.valueOf(colorSecondaryContainer));
                button.setTextColor(colorOnSecondaryContainer);
                break;
            case OUTLINED:
                button.setBackgroundTintList(ColorStateList.valueOf(0x00000000));
                button.setStrokeColor(ColorStateList.valueOf(colorOutlineVariant));
                button.setStrokeWidth(dp(1));
                button.setTextColor(colorOnSurface);
                break;
            case DESTRUCTIVE:
                button.setBackgroundTintList(ColorStateList.valueOf(colorErrorContainer));
                button.setTextColor(colorOnErrorContainer);
                break;
        }
        return button;
    }

    private TextView pill(String value, int bgColor, int textColor, boolean outlined)
    {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(12);
        view.setTextColor(textColor);
        view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        view.setGravity(Gravity.CENTER);
        view.setPadding(dp(12), dp(6), dp(12), dp(6));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        if (outlined)
        {
            bg.setStroke(dp(1), colorOutlineVariant);
        }
        bg.setCornerRadius(dp(999));
        view.setBackground(bg);
        return view;
    }

    private int dp(int value)
    {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    /* ---------------------------------------------------------------- */
    /* Result carrier for native registration                           */
    /* ---------------------------------------------------------------- */

    /** Carries the result of a native PSN holepunch registration. */
    public static final class RegistResult
    {
        public final boolean ok;
        public final String error;
        public final byte[] registKey; // rp_regist_key (CHIAKI_SESSION_AUTH_SIZE = 0x10)
        public final byte[] rpKey;     // RP-Key (0x10)
        public final byte[] serverMac; // 6 bytes
        public final String nickname;

        private RegistResult(boolean ok, String error, byte[] registKey, byte[] rpKey,
                             byte[] serverMac, String nickname)
        {
            this.ok = ok;
            this.error = error;
            this.registKey = registKey;
            this.rpKey = rpKey;
            this.serverMac = serverMac;
            this.nickname = nickname;
        }

        static RegistResult success(byte[] registKey, byte[] rpKey, byte[] serverMac,
                                    String nickname)
        {
            return new RegistResult(true, null, registKey, rpKey, serverMac, nickname);
        }

        static RegistResult failure(String error)
        {
            return new RegistResult(false, error, null, null, null, null);
        }
    }

    static
    {
        try
        {
            System.loadLibrary("chiaki-jni");
            nativeAvailable = true;
        }
        catch (UnsatisfiedLinkError e)
        {
            nativeAvailable = false;
            android.util.Log.w(TAG, "chiaki-jni native library not available; native registration disabled");
        }
    }
}
