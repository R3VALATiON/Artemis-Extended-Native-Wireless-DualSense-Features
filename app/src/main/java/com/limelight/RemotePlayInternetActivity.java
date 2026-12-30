package com.limelight;

import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.widget.NestedScrollView;

import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.limelight.psn.PsnBrowserAuthLauncher;
import com.limelight.psn.PsnCustomTabCallbackReceiver;
import com.limelight.psn.PsnLoginActivity;
import com.limelight.psn.PsnTokenProvider;
import com.limelight.remoteplay.PlayStationLanDiscovery;
import com.limelight.remoteplay.RegisteredConsoleStore;
import com.limelight.remoteplay.RemotePlayLocalActivity;
import com.limelight.remoteplay.RemotePlayStreamActivity;
import com.limelight.utils.UiHelper;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Internet Remote Play via PlayStation Network (Chiaki-NG architecture).
 *
 * <p>Uses your signed-in PlayStation Network account ({@link PsnTokenProvider}) and Sony's
 * cloud-assisted console lookup ({@link PsnTokenProvider#fetchPsnConsolesAsync}) rather than an
 * 8-digit LAN link code. Eight-digit console linking lives in {@link RemotePlayLocalActivity}.
 */
public class RemotePlayInternetActivity extends AppCompatActivity
        implements PsnTokenProvider.PsnAuthListener, PsnTokenProvider.PsnConsolesListener
{
    private static final String TAG = "RemotePlayInternet";
    private static final int REQ_PSN_LOGIN = 4201;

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
    private int colorOnSurface;
    private int colorOnSurfaceVariant;
    private int colorOutlineVariant;
    private int colorError;
    private int colorErrorContainer;
    private int colorOnErrorContainer;
    private int colorSuccess;
    private int colorSuccessContainer;
    private int colorOnSuccessContainer;
    private int colorWarningContainer;
    private int colorOnWarningContainer;
    private int colorRipple;

    // PSN auth & cloud consoles
    private PsnTokenProvider tokenProvider;
    private RegisteredConsoleStore consoleStore;
    private boolean hasValidToken = false;
    private boolean authBusy = false;
    private boolean fetchingConsoles = false;
    private boolean browserAuthPending = false;
    @Nullable private String lastHarvestedClipboardCode = null;
    @Nullable private String consolesErrorMessage = null;
    private final List<PsnTokenProvider.PsnConsoleDevice> psnConsoles = new ArrayList<>();
    private final List<PlayStationLanDiscovery.DiscoveredConsole> lanDiscoveredConsoles = new ArrayList<>();

    // UI
    private LinearLayout root;
    private ScrollView pageScroll;
    private TextView headerStatusChip;
    private TextView statusTitle;
    private TextView statusDetails;
    private TextView accountMetaView;
    private MaterialButton authButton;
    private MaterialButton openBrowserButton;
    private MaterialButton pasteRedirectButton;
    private MaterialButton signOutButton;

    private LinearLayout errorPanel;
    private TextView errorTitle;
    private TextView errorMessage;
    private MaterialButton errorSignInButton;
    private MaterialButton errorCancelButton;

    private MaterialButton refreshConsolesButton;
    private ProgressBar consolesProgressBar;
    private LinearLayout consolesListContainer;
    private TextView consolesStateText;
    private MaterialButton consolesRetryButton;

    private TextView logView;
    private ScrollView logScrollView;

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
            consoleStore = new RegisteredConsoleStore(this);
        }
        catch (Exception e)
        {
            setError("Failed to initialize PSN token provider: " + e.getMessage());
        }

        // Handle OAuth redirect if this activity was launched from the system browser.
        boolean handledRedirect = handleIntentRedirect(getIntent());
        if (!handledRedirect)
        {
            refreshSessionState();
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
    protected void onResume()
    {
        super.onResume();
        if (browserAuthPending && !authBusy)
        {
            tryHarvestCodeFromClipboard();
        }
        if (hasValidToken && !psnConsoles.isEmpty())
        {
            renderConsolesCard();
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data)
    {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PSN_LOGIN)
        {
            authBusy = false;
            if (resultCode == RESULT_OK)
            {
                hideError();
                hasValidToken = tokenProvider != null && tokenProvider.hasStoredCredentials();
                String onlineId = data != null
                        ? data.getStringExtra(PsnLoginActivity.EXTRA_ONLINE_ID)
                        : (tokenProvider != null ? tokenProvider.getCachedOnlineId() : null);
                log("PSN sign-in completed"
                        + (!TextUtils.isEmpty(onlineId) ? " (" + onlineId + ")" : "")
                        + ".");
                updateAccountCard();
                fetchConsolesFromPsn();
            }
            else
            {
                updateAccountCard();
            }
        }
    }

    /* ---------------------------------------------------------------- */
    /* PSN sign-in & redirect handling                                  */
    /* ---------------------------------------------------------------- */

    @SuppressWarnings("deprecation")
    private void startInAppPsnLogin()
    {
        hideError();
        log("Opening in-app PlayStation Network sign-in.");
        Intent intent = new Intent(this, PsnLoginActivity.class);
        intent.putExtra(PsnLoginActivity.EXTRA_USE_WEBVIEW, true);
        startActivityForResult(intent, REQ_PSN_LOGIN);
    }

    private void openPsnInSystemBrowser()
    {
        hideError();
        String authorizeUrl = tokenProvider != null
                ? tokenProvider.buildAuthorizeUrl()
                : PsnTokenProvider.buildBrowserAuthorizeUrl();
        boolean launched = PsnBrowserAuthLauncher.launch(this, authorizeUrl, RemotePlayInternetActivity.class);
        if (launched)
        {
            browserAuthPending = true;
            log("Opened PlayStation Network sign-in in Chrome Custom Tabs (passkey-compatible).");
            statusTitle.setText("Waiting for browser sign-in");
            statusTitle.setTextColor(colorOnSurface);
            statusDetails.setText("Finish signing in (passkeys supported). When Sony loads the redirect page, tap the checkmark (✓) in the browser bar, or Share/copy the URL back here.");
        }
        else
        {
            setError("No browser app found to open PlayStation Network sign-in.");
        }
    }

    private void tryHarvestCodeFromClipboard()
    {
        try
        {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null || !cm.hasPrimaryClip()) return;
            ClipData clip = cm.getPrimaryClip();
            if (clip == null || clip.getItemCount() == 0) return;
            CharSequence text = clip.getItemAt(0).coerceToText(this);
            if (text == null) return;
            String raw = text.toString().trim();
            if (!raw.contains("remoteplay.dl.playstation.net") && !raw.contains("code="))
            {
                return;
            }
            String code = PsnTokenProvider.extractCodeFromInput(raw);
            if (!TextUtils.isEmpty(code) && !code.equals(lastHarvestedClipboardCode))
            {
                lastHarvestedClipboardCode = code;
                browserAuthPending = false;
                log("Harvested PSN redirect URL automatically from clipboard.");
                exchangeAuthCode(code);
            }
        }
        catch (Throwable ignored)
        {
        }
    }

    private boolean handleIntentRedirect(@Nullable Intent intent)
    {
        if (intent == null) return false;

        // 1. Direct capture from Chrome Custom Tabs checkmark button
        if (PsnCustomTabCallbackReceiver.ACTION_CAPTURE_URL.equals(intent.getAction()))
        {
            String captured = intent.getStringExtra(PsnCustomTabCallbackReceiver.EXTRA_CAPTURED_URL);
            if (TextUtils.isEmpty(captured) && intent.getData() != null)
            {
                captured = intent.getData().toString();
            }
            String code = PsnTokenProvider.extractCodeFromInput(captured);
            if (!TextUtils.isEmpty(code))
            {
                browserAuthPending = false;
                log("Captured PSN authorization code from browser toolbar button.");
                exchangeAuthCode(code);
                return true;
            }
        }

        // 2. Android Share sheet (Share -> Artemis)
        if (Intent.ACTION_SEND.equals(intent.getAction()))
        {
            String shared = intent.getStringExtra(Intent.EXTRA_TEXT);
            String code = PsnTokenProvider.extractCodeFromInput(shared);
            if (!TextUtils.isEmpty(code))
            {
                browserAuthPending = false;
                log("Captured PSN authorization code via Android Share sheet.");
                exchangeAuthCode(code);
                return true;
            }
        }

        Uri data = intent.getData();
        if (data == null) return false;

        String rawUrl = data.toString();
        String scheme = data.getScheme();
        String host = data.getHost();
        boolean isRemotePlayRedirect = "https".equalsIgnoreCase(scheme)
                && "remoteplay.dl.playstation.net".equalsIgnoreCase(host);
        boolean isSonyRedirect = "com.scee.psxandroid.scecompcall".equals(scheme)
                && "redirect".equals(host);
        boolean isLegacyRedirect = "com.r3valation.artemis.dualsense".equals(scheme)
                && "psn-redirect".equals(host);

        if (!isRemotePlayRedirect && !isSonyRedirect && !isLegacyRedirect)
        {
            return false;
        }

        String error = data.getQueryParameter("error");
        if (!TextUtils.isEmpty(error))
        {
            String desc = data.getQueryParameter("error_description");
            setError("PSN authorization failed: " + error + (!TextUtils.isEmpty(desc) ? " (" + desc + ")" : ""));
            return true;
        }

        String code = PsnTokenProvider.extractCodeFromInput(rawUrl);
        if (!TextUtils.isEmpty(code))
        {
            exchangeAuthCode(code);
        }
        else
        {
            setError("PSN redirect did not contain an authorization code.");
        }
        return true;
    }

    private void exchangeAuthCode(@NonNull String code)
    {
        if (tokenProvider == null)
        {
            setError("PSN token provider is unavailable.");
            return;
        }
        hideError();
        authBusy = true;
        statusTitle.setText("Signing in to PSN");
        statusTitle.setTextColor(colorOnSurface);
        statusDetails.setText("Exchanging authorization code for PSN session tokens…");
        updateControlsEnabled();
        log("Received authorization code from PSN. Exchanging for tokens…");
        tokenProvider.exchangeCodeForTokens(code, this);
    }

    private void showPasteRedirectDialog()
    {
        EditText input = new EditText(this);
        input.setHint(R.string.psn_login_paste_hint);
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
                .setTitle(R.string.psn_login_paste_title)
                .setMessage(R.string.psn_login_paste_message)
                .setView(container)
                .setPositiveButton("Sign in", (dialog, which) -> {
                    String raw = input.getText() != null ? input.getText().toString() : "";
                    String code = PsnTokenProvider.extractCodeFromInput(raw);
                    if (TextUtils.isEmpty(code))
                    {
                        setError("Could not find a code parameter in the pasted redirect URL.");
                        return;
                    }
                    exchangeAuthCode(code);
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void signOutPsn()
    {
        if (tokenProvider != null)
        {
            tokenProvider.clearTokens();
        }
        hasValidToken = false;
        authBusy = false;
        fetchingConsoles = false;
        consolesErrorMessage = null;
        psnConsoles.clear();
        hideError();
        log("Signed out of PlayStation Network and cleared stored session.");
        updateAccountCard();
        renderConsolesCard();
    }

    private void openLocalRemotePlay()
    {
        startActivity(new Intent(this, RemotePlayLocalActivity.class));
    }

    /* ---------------------------------------------------------------- */
    /* PsnTokenProvider.PsnAuthListener                                 */
    /* ---------------------------------------------------------------- */

    @Override
    public void onPsnAuthenticated(PsnTokenProvider.PsnTokens tokens)
    {
        main.post(() -> {
            authBusy = false;
            hasValidToken = tokens != null && !TextUtils.isEmpty(tokens.accessToken);
            hideError();
            log("PSN session active. Access valid="
                    + (tokens != null && tokens.accessTokenValid())
                    + ", refresh usable="
                    + (tokens != null && tokens.refreshTokenUsable())
                    + ", Account ID="
                    + (tokens != null && !TextUtils.isEmpty(tokens.accountIdBase64) ? "ready" : "missing")
                    + ".");
            updateAccountCard();
            if (hasValidToken)
            {
                fetchConsolesFromPsn();
            }
            else
            {
                renderConsolesCard();
            }
        });
    }

    @Override
    public void onPsnError(String error)
    {
        main.post(() -> {
            authBusy = false;
            if ("refresh_required".equals(error))
            {
                hasValidToken = false;
                psnConsoles.clear();
                consolesErrorMessage = null;
                updateAccountCard();
                renderConsolesCard();
                return;
            }
            setError("PSN authentication failed: " + error);
        });
    }

    /* ---------------------------------------------------------------- */
    /* PsnTokenProvider.PsnConsolesListener                             */
    /* ---------------------------------------------------------------- */

    private void fetchConsolesFromPsn()
    {
        if (tokenProvider == null || !hasValidToken)
        {
            renderConsolesCard();
            return;
        }
        fetchingConsoles = true;
        consolesErrorMessage = null;
        renderConsolesCard();
        log("Fetching PlayStation consoles linked to your PSN account…");
        tokenProvider.fetchPsnConsolesAsync(this);
    }

    @Override
    public void onPsnConsolesLoaded(List<PsnTokenProvider.PsnConsoleDevice> consoles)
    {
        main.post(() -> {
            fetchingConsoles = false;
            consolesErrorMessage = null;
            psnConsoles.clear();
            if (consoles != null)
            {
                psnConsoles.addAll(consoles);
            }
            log("PSN console lookup returned " + psnConsoles.size()
                    + (psnConsoles.size() == 1 ? " console." : " consoles."));
            renderConsolesCard();
            updateHeaderChip();
            refreshLanDiscoveryInBackground();
        });
    }

    private void refreshLanDiscoveryInBackground()
    {
        new Thread(() -> {
            List<PlayStationLanDiscovery.DiscoveredConsole> found =
                    PlayStationLanDiscovery.discoverBlocking(getApplicationContext(), 1800, null);
            synchronized (lanDiscoveredConsoles)
            {
                lanDiscoveredConsoles.clear();
                lanDiscoveredConsoles.addAll(found);
            }
            if (!found.isEmpty())
            {
                main.post(() -> {
                    log("LAN discovery matched " + found.size() + " console(s) on local network.");
                    renderConsolesCard();
                });
            }
        }, "psn-lan-scan").start();
    }

    @Nullable
    private PlayStationLanDiscovery.DiscoveredConsole findCachedLanMatch(
            @NonNull PsnTokenProvider.PsnConsoleDevice device, boolean isPs5)
    {
        List<PlayStationLanDiscovery.DiscoveredConsole> snapshot;
        synchronized (lanDiscoveredConsoles)
        {
            snapshot = new ArrayList<>(lanDiscoveredConsoles);
        }
        return PlayStationLanDiscovery.matchConsole(snapshot, device.name, isPs5);
    }

    @Override
    public void onPsnConsolesError(String error)
    {
        main.post(() -> {
            fetchingConsoles = false;
            consolesErrorMessage = !TextUtils.isEmpty(error)
                    ? error
                    : "Could not load consoles from PlayStation Network.";
            log("PSN console lookup error: " + consolesErrorMessage);
            renderConsolesCard();
            updateHeaderChip();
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
        colorOnSurface = themeColor(com.google.android.material.R.attr.colorOnSurface, R.color.m3_on_surface);
        colorOnSurfaceVariant = themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant, R.color.m3_on_surface_variant);
        colorOutlineVariant = themeColor(com.google.android.material.R.attr.colorOutlineVariant, R.color.m3_outline_variant);
        colorError = themeColor(androidx.appcompat.R.attr.colorError, R.color.m3_error);
        colorErrorContainer = themeColor(com.google.android.material.R.attr.colorErrorContainer, R.color.m3_error_container);
        colorOnErrorContainer = themeColor(com.google.android.material.R.attr.colorOnErrorContainer, R.color.m3_on_error_container);
        colorSuccess = ContextCompat.getColor(this, R.color.m3_success);
        colorSuccessContainer = ContextCompat.getColor(this, R.color.m3_success_container);
        colorOnSuccessContainer = ContextCompat.getColor(this, R.color.m3_on_success_container);
        colorWarningContainer = ContextCompat.getColor(this, R.color.m3_warning_container);
        colorOnWarningContainer = ContextCompat.getColor(this, R.color.m3_on_warning_container);
        colorRipple = themeColor(androidx.appcompat.R.attr.colorControlHighlight, R.color.m3_ripple_dark);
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

        // 1. Expressive Header: circular tonal back button + headline/subtitle + status chip.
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
        title.setText(R.string.internet_remote_play_title);
        title.setTextSize(24);
        title.setLetterSpacing(-0.01f);
        title.setTextColor(colorOnSurface);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        titleCol.addView(title);

        TextView subtitle = new TextView(this);
        subtitle.setText(R.string.internet_remote_play_subtitle);
        subtitle.setTextSize(14);
        subtitle.setTextColor(colorOnSurfaceVariant);
        subtitle.setPadding(0, dp(2), 0, 0);
        titleCol.addView(subtitle);

        headerRow.addView(titleCol, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(headerRow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        // Status chip + quick Local (LAN) link row.
        LinearLayout chipRow = new LinearLayout(this);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        chipRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams chipRowParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        chipRowParams.setMargins(0, 0, 0, dp(16));

        headerStatusChip = pill(
                getString(R.string.internet_remote_play_idle),
                colorSurfaceContainerHigh,
                colorOnSurfaceVariant,
                true);
        chipRow.addView(headerStatusChip, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        root.addView(chipRow, chipRowParams);

        // 2. Error / notice panel.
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
            updateAccountCard();
        });
        errorCancelButton.setTextColor(colorOnErrorContainer);
        LinearLayout.LayoutParams errCancelParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        errCancelParams.setMarginEnd(dp(8));
        errorActions.addView(errorCancelButton, errCancelParams);

        errorSignInButton = styledPillButton(
                getString(R.string.internet_remote_play_sign_in_psn),
                ButtonVariant.PRIMARY,
                v -> startInAppPsnLogin());
        errorActions.addView(errorSignInButton, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        errorPanel.addView(errorActions);
        root.addView(errorPanel, cardParams);
        errorPanel.setVisibility(View.GONE);

        // 3. Card 1: PlayStation Network account.
        LinearLayout accountCard = card();
        accountCard.addView(sectionOverline(getString(R.string.internet_remote_play_account_section)));

        LinearLayout stateRow = new LinearLayout(this);
        stateRow.setOrientation(LinearLayout.HORIZONTAL);
        stateRow.setGravity(Gravity.CENTER_VERTICAL);
        stateRow.setPadding(0, dp(4), 0, dp(12));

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
        statusTitle.setText(R.string.internet_remote_play_idle);
        statusTitle.setTextSize(17);
        statusTitle.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        statusTitle.setTextColor(colorOnSurface);
        stateTexts.addView(statusTitle);

        statusDetails = new TextView(this);
        statusDetails.setTextSize(13);
        statusDetails.setTextColor(colorOnSurfaceVariant);
        statusDetails.setPadding(0, dp(3), 0, 0);
        stateTexts.addView(statusDetails);

        accountMetaView = new TextView(this);
        accountMetaView.setTextSize(12);
        accountMetaView.setTypeface(Typeface.MONOSPACE);
        accountMetaView.setTextColor(colorOnSurfaceVariant);
        accountMetaView.setPadding(0, dp(4), 0, 0);
        accountMetaView.setVisibility(View.GONE);
        stateTexts.addView(accountMetaView);

        stateRow.addView(stateTexts, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        accountCard.addView(stateRow);

        authButton = styledPillButton(
                getString(R.string.internet_remote_play_sign_in_psn),
                ButtonVariant.PRIMARY,
                v -> openPsnInSystemBrowser());
        LinearLayout.LayoutParams fullBtnParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        fullBtnParams.setMargins(0, 0, 0, dp(10));
        accountCard.addView(authButton, fullBtnParams);

        // Secondary row: In-app WebView fallback + Paste redirect URL
        LinearLayout secondaryAuthRow = new LinearLayout(this);
        secondaryAuthRow.setOrientation(LinearLayout.HORIZONTAL);
        secondaryAuthRow.setGravity(Gravity.CENTER_VERTICAL);

        openBrowserButton = styledPillButton(
                getString(R.string.internet_remote_play_open_browser),
                ButtonVariant.TONAL,
                v -> startInAppPsnLogin());
        LinearLayout.LayoutParams leftHalf = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        leftHalf.setMarginEnd(dp(8));
        secondaryAuthRow.addView(openBrowserButton, leftHalf);

        pasteRedirectButton = styledPillButton(
                getString(R.string.internet_remote_play_paste_redirect),
                ButtonVariant.TONAL,
                v -> showPasteRedirectDialog());
        LinearLayout.LayoutParams rightHalf = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        secondaryAuthRow.addView(pasteRedirectButton, rightHalf);

        accountCard.addView(secondaryAuthRow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        signOutButton = styledPillButton(
                getString(R.string.internet_remote_play_sign_out),
                ButtonVariant.OUTLINED,
                v -> signOutPsn());
        LinearLayout.LayoutParams signOutParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        signOutParams.setMargins(0, dp(10), 0, 0);
        signOutButton.setVisibility(View.GONE);
        accountCard.addView(signOutButton, signOutParams);

        root.addView(accountCard, cardParams);

        // 4. Card 2: Linked PlayStation consoles (PSN).
        LinearLayout consolesCard = card();
        LinearLayout consolesHeader = new LinearLayout(this);
        consolesHeader.setOrientation(LinearLayout.HORIZONTAL);
        consolesHeader.setGravity(Gravity.CENTER_VERTICAL);
        consolesHeader.setPadding(0, 0, 0, dp(8));

        TextView consolesHeading = sectionOverline(getString(R.string.internet_remote_play_consoles_section));
        consolesHeading.setPadding(0, 0, dp(8), 0);
        consolesHeader.addView(consolesHeading, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        refreshConsolesButton = styledPillButton(
                getString(R.string.internet_remote_play_consoles_refresh),
                ButtonVariant.TONAL,
                v -> fetchConsolesFromPsn());
        consolesHeader.addView(refreshConsolesButton, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        consolesCard.addView(consolesHeader);

        consolesProgressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        consolesProgressBar.setIndeterminate(true);
        consolesProgressBar.setIndeterminateTintList(ColorStateList.valueOf(colorPrimary));
        consolesProgressBar.setVisibility(View.GONE);
        LinearLayout.LayoutParams progParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(4));
        progParams.setMargins(0, 0, 0, dp(10));
        consolesCard.addView(consolesProgressBar, progParams);

        consolesListContainer = new LinearLayout(this);
        consolesListContainer.setOrientation(LinearLayout.VERTICAL);
        consolesCard.addView(consolesListContainer, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        consolesStateText = new TextView(this);
        consolesStateText.setTextSize(13);
        consolesStateText.setTextColor(colorOnSurfaceVariant);
        consolesStateText.setPadding(0, dp(6), 0, dp(4));
        consolesCard.addView(consolesStateText);

        consolesRetryButton = styledPillButton(
                getString(R.string.internet_remote_play_consoles_retry),
                ButtonVariant.OUTLINED,
                v -> fetchConsolesFromPsn());
        LinearLayout.LayoutParams retryParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        retryParams.setMargins(0, dp(8), 0, 0);
        consolesRetryButton.setVisibility(View.GONE);
        consolesCard.addView(consolesRetryButton, retryParams);

        root.addView(consolesCard, cardParams);

        // 5. Card 3: Connection & streaming status.
        LinearLayout statusCard = card();
        statusCard.addView(sectionOverline(getString(R.string.internet_remote_play_status_section)));

        TextView statusSummary = new TextView(this);
        statusSummary.setText(R.string.internet_remote_play_status_summary);
        statusSummary.setTextSize(13);
        statusSummary.setTextColor(colorOnSurfaceVariant);
        statusSummary.setPadding(0, dp(2), 0, dp(12));
        statusCard.addView(statusSummary);

        MaterialButton switchToLocalBtn = styledPillButton(
                getString(R.string.internet_remote_play_open_local_btn),
                ButtonVariant.TONAL,
                v -> openLocalRemotePlay());
        statusCard.addView(switchToLocalBtn, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        root.addView(statusCard, cardParams);

        // 6. Card 4: Activity log.
        LinearLayout logCard = card();
        logCard.addView(sectionOverline(getString(R.string.internet_remote_play_log_section)));
        logCard.addView(panelSubtitle(getString(R.string.internet_remote_play_log_subtitle)));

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
                LinearLayout.LayoutParams.MATCH_PARENT, dp(180)));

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

    private void refreshSessionState()
    {
        if (tokenProvider != null && tokenProvider.hasStoredCredentials())
        {
            authBusy = true;
            statusTitle.setText("Checking PSN session");
            statusTitle.setTextColor(colorOnSurface);
            statusDetails.setText("Validating stored PlayStation Network session…");
            updateControlsEnabled();
            tokenProvider.getValidTokensAsync(this);
            return;
        }
        hasValidToken = false;
        authBusy = false;
        psnConsoles.clear();
        updateAccountCard();
        renderConsolesCard();
    }

    private void updateAccountCard()
    {
        if (statusTitle == null || statusDetails == null)
        {
            return;
        }
        String onlineId = tokenProvider != null ? tokenProvider.getCachedOnlineId() : null;
        String accountId = tokenProvider != null ? tokenProvider.getCachedAccountIdBase64() : null;
        String clientDuid = tokenProvider != null ? tokenProvider.getOrCreateClientDuid() : null;

        if (hasValidToken)
        {
            boolean holepunchReady = tokenProvider != null && tokenProvider.isTokenHolepunchReady();
            statusTitle.setText(!TextUtils.isEmpty(onlineId)
                    ? "PSN signed in · " + onlineId
                    : getString(R.string.remoteplay_psn_banner_signed_in));
            statusTitle.setTextColor(holepunchReady ? colorSuccess : colorOnSurface);
            if (!holepunchReady)
            {
                statusDetails.setText("PSN sign-in needs one quick refresh to bind a client Device ID for PSN waking & PIN-less streaming. Tap Re-sign in to PSN.");
            }
            else
            {
                statusDetails.setText(!TextUtils.isEmpty(accountId)
                        ? "Ready for PSN cloud waking, PIN-less auto-registration, and Local IP streaming."
                        : "Signed in, but Account ID is not cached yet. Tap Re-sign in to refresh.");
            }

            StringBuilder meta = new StringBuilder();
            if (!TextUtils.isEmpty(accountId))
            {
                meta.append("Account ID ready (").append(maskValue(accountId)).append(")");
            }
            if (!TextUtils.isEmpty(clientDuid))
            {
                if (meta.length() > 0) meta.append("  ·  ");
                meta.append("Device ").append(truncateId(clientDuid, 12));
            }
            if (meta.length() > 0)
            {
                accountMetaView.setText(meta.toString());
                accountMetaView.setVisibility(View.VISIBLE);
            }
            else
            {
                accountMetaView.setVisibility(View.GONE);
            }
        }
        else if (!authBusy)
        {
            statusTitle.setText(R.string.internet_remote_play_idle);
            statusTitle.setTextColor(colorOnSurface);
            statusDetails.setText("Sign in with PlayStation Network to discover consoles linked to your account.");
            if (!TextUtils.isEmpty(clientDuid))
            {
                accountMetaView.setText("Client ID " + truncateId(clientDuid, 12));
                accountMetaView.setVisibility(View.VISIBLE);
            }
            else
            {
                accountMetaView.setVisibility(View.GONE);
            }
        }
        updateControlsEnabled();
    }

    private void updateControlsEnabled()
    {
        if (authButton != null)
        {
            authButton.setEnabled(!authBusy);
            authButton.setText(hasValidToken
                    ? R.string.internet_remote_play_resign_in_psn
                    : R.string.internet_remote_play_sign_in_psn);
        }
        if (openBrowserButton != null)
        {
            openBrowserButton.setEnabled(!authBusy);
        }
        if (pasteRedirectButton != null)
        {
            pasteRedirectButton.setEnabled(!authBusy);
        }
        if (signOutButton != null)
        {
            signOutButton.setVisibility(hasValidToken ? View.VISIBLE : View.GONE);
            signOutButton.setEnabled(!authBusy);
        }
        if (refreshConsolesButton != null)
        {
            refreshConsolesButton.setEnabled(hasValidToken && !authBusy && !fetchingConsoles);
        }
        updateHeaderChip();
    }

    private void renderConsolesCard()
    {
        if (consolesListContainer == null || consolesStateText == null)
        {
            return;
        }
        consolesListContainer.removeAllViews();
        consolesProgressBar.setVisibility(fetchingConsoles ? View.VISIBLE : View.GONE);
        if (refreshConsolesButton != null)
        {
            refreshConsolesButton.setEnabled(hasValidToken && !authBusy && !fetchingConsoles);
        }

        if (!hasValidToken)
        {
            consolesStateText.setText(R.string.internet_remote_play_consoles_signed_out);
            consolesStateText.setTextColor(colorOnSurfaceVariant);
            consolesStateText.setVisibility(View.VISIBLE);
            consolesRetryButton.setVisibility(View.GONE);
            return;
        }

        if (fetchingConsoles && psnConsoles.isEmpty())
        {
            consolesStateText.setText(R.string.internet_remote_play_consoles_loading);
            consolesStateText.setTextColor(colorOnSurfaceVariant);
            consolesStateText.setVisibility(View.VISIBLE);
            consolesRetryButton.setVisibility(View.GONE);
            return;
        }

        if (!TextUtils.isEmpty(consolesErrorMessage))
        {
            consolesStateText.setText(consolesErrorMessage);
            consolesStateText.setTextColor(colorError);
            consolesStateText.setVisibility(View.VISIBLE);
            consolesRetryButton.setVisibility(View.VISIBLE);
            return;
        }

        if (psnConsoles.isEmpty())
        {
            consolesStateText.setText(R.string.internet_remote_play_consoles_empty);
            consolesStateText.setTextColor(colorOnSurfaceVariant);
            consolesStateText.setVisibility(View.VISIBLE);
            consolesRetryButton.setVisibility(View.GONE);
            return;
        }

        consolesStateText.setVisibility(View.GONE);
        consolesRetryButton.setVisibility(View.GONE);

        for (int i = 0; i < psnConsoles.size(); i++)
        {
            PsnTokenProvider.PsnConsoleDevice device = psnConsoles.get(i);
            View row = buildCloudConsoleRow(device);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            if (i > 0)
            {
                rowLp.topMargin = dp(8);
            }
            consolesListContainer.addView(row, rowLp);
        }
    }

    private View buildCloudConsoleRow(@NonNull PsnTokenProvider.PsnConsoleDevice device)
    {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(74));
        row.setPadding(dp(14), dp(12), dp(14), dp(12));
        row.setClickable(true);
        row.setFocusable(true);

        GradientDrawable shape = new GradientDrawable();
        shape.setColor(colorSurfaceContainerLow);
        shape.setStroke(dp(1), colorOutlineVariant);
        shape.setCornerRadius(getResources().getDimensionPixelSize(R.dimen.m3_corner_card_nested));

        GradientDrawable mask = new GradientDrawable();
        mask.setColor(0xFFFFFFFF);
        mask.setCornerRadius(getResources().getDimensionPixelSize(R.dimen.m3_corner_card_nested));
        row.setBackground(new RippleDrawable(ColorStateList.valueOf(colorRipple), shape, mask));

        ImageView icon = new ImageView(this);
        icon.setImageResource(R.drawable.ic_remote_play);
        icon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        icon.setPadding(dp(9), dp(9), dp(9), dp(9));
        icon.setColorFilter(colorOnSecondaryContainer);
        GradientDrawable iconBg = new GradientDrawable();
        iconBg.setShape(GradientDrawable.OVAL);
        iconBg.setColor(colorSecondaryContainer);
        icon.setBackground(iconBg);
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(42), dp(42));
        iconLp.setMarginEnd(dp(12));
        row.addView(icon, iconLp);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);

        String displayName = !TextUtils.isEmpty(device.name) ? device.name : "PlayStation console";
        String platform = !TextUtils.isEmpty(device.platform) ? device.platform.toUpperCase(Locale.US) : "PS5";

        TextView nameView = new TextView(this);
        nameView.setText(displayName);
        nameView.setTextSize(15);
        nameView.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        nameView.setTextColor(colorOnSurface);
        nameView.setSingleLine(true);
        nameView.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(nameView);

        TextView duidView = new TextView(this);
        duidView.setText(platform + "  ·  DUID " + truncateId(device.duid, 14));
        duidView.setTextSize(12);
        duidView.setTypeface(Typeface.MONOSPACE);
        duidView.setTextColor(colorOnSurfaceVariant);
        duidView.setPadding(0, dp(2), 0, dp(6));
        duidView.setSingleLine(true);
        duidView.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(duidView);

        LinearLayout pills = new LinearLayout(this);
        pills.setOrientation(LinearLayout.HORIZONTAL);
        pills.setGravity(Gravity.CENTER_VERTICAL);

        TextView platformPill = compactPill(platform, colorSurfaceContainerHigh, colorOnSurfaceVariant);
        LinearLayout.LayoutParams p1 = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        p1.setMarginEnd(dp(6));
        pills.addView(platformPill, p1);

        TextView rpPill = device.remotePlayEnabled
                ? compactPill(
                        getString(R.string.internet_remote_play_console_rp_enabled),
                        colorSuccessContainer,
                        colorOnSuccessContainer)
                : compactPill(
                        getString(R.string.internet_remote_play_console_rp_disabled),
                        colorWarningContainer,
                        colorOnWarningContainer);
        pills.addView(rpPill, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        col.addView(pills);

        row.addView(col, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        row.setOnClickListener(v -> showCloudConsoleDetailsDialog(device));
        return row;
    }

    private void showCloudConsoleDetailsDialog(@NonNull PsnTokenProvider.PsnConsoleDevice device)
    {
        String name = !TextUtils.isEmpty(device.name) ? device.name : "PlayStation console";
        String platform = !TextUtils.isEmpty(device.platform) ? device.platform.toUpperCase(Locale.US) : "PS5";
        boolean isPs5 = platform.contains("PS5");
        String rpState = device.remotePlayEnabled
                ? getString(R.string.internet_remote_play_console_rp_enabled)
                : getString(R.string.internet_remote_play_console_rp_disabled);
        String duidPreview = truncateId(device.duid, 20);

        RegisteredConsoleStore.RegisteredConsole saved = consoleStore != null
                ? consoleStore.findByDuid(device.duid) : null;
        if (saved == null && consoleStore != null && !TextUtils.isEmpty(device.name))
        {
            saved = consoleStore.findByNickname(device.name);
        }
        final RegisteredConsoleStore.RegisteredConsole matchedSaved = saved;
        final PlayStationLanDiscovery.DiscoveredConsole lanMatch = findCachedLanMatch(device, isPs5);
        final boolean foundOnLanNow = lanMatch != null && !TextUtils.isEmpty(lanMatch.address);
        final String resolvedLocalIp = foundOnLanNow
                ? lanMatch.address
                : (matchedSaved != null && !TextUtils.isEmpty(matchedSaved.hostAddress)
                        ? matchedSaved.hostAddress
                        : null);
        final boolean registered = matchedSaved != null && !TextUtils.isEmpty(matchedSaved.registKeyHex);

        final BottomSheetDialog dialog = new BottomSheetDialog(this);
        LinearLayout sheet = new LinearLayout(this);
        sheet.setOrientation(LinearLayout.VERTICAL);
        int gutter = dp(24);
        sheet.setPadding(gutter, dp(10), gutter, dp(8));

        // Material 3 drag handle (BottomSheetDialog does not draw one itself).
        View handle = new View(this);
        GradientDrawable handleBg = new GradientDrawable();
        handleBg.setCornerRadius(dp(2));
        handleBg.setColor((colorOnSurfaceVariant & 0x00FFFFFF) | 0x66000000);
        handle.setBackground(handleBg);
        handle.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams handleLp = new LinearLayout.LayoutParams(dp(32), dp(4));
        handleLp.gravity = Gravity.CENTER_HORIZONTAL;
        handleLp.bottomMargin = dp(18);
        sheet.addView(handle, handleLp);

        TextView heading = new TextView(this);
        heading.setText(name);
        heading.setTextSize(24);
        heading.setLetterSpacing(-0.01f);
        heading.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        heading.setTextColor(colorOnSurface);
        ViewCompat.setAccessibilityHeading(heading, true);
        sheet.addView(heading);

        TextView subtitle = new TextView(this);
        subtitle.setText(platform + "  ·  " + rpState);
        subtitle.setTextSize(14);
        subtitle.setTextColor(colorOnSurfaceVariant);
        subtitle.setPadding(0, dp(4), 0, 0);
        sheet.addView(subtitle);

        if (!device.remotePlayEnabled)
        {
            TextView warning = new TextView(this);
            warning.setText(R.string.internet_remote_play_sheet_rp_disabled_warning);
            warning.setTextSize(13);
            warning.setTextColor(colorOnWarningContainer);
            warning.setLineSpacing(dp(2), 1f);
            warning.setPadding(dp(14), dp(12), dp(14), dp(12));
            GradientDrawable warningBg = new GradientDrawable();
            warningBg.setColor(colorWarningContainer);
            warningBg.setCornerRadius(getResources().getDimensionPixelSize(R.dimen.m3_corner_card_nested));
            warning.setBackground(warningBg);
            LinearLayout.LayoutParams warningLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            warningLp.topMargin = dp(14);
            sheet.addView(warning, warningLp);
        }

        LinearLayout statusBox = new LinearLayout(this);
        statusBox.setOrientation(LinearLayout.VERTICAL);
        statusBox.setPadding(dp(16), dp(14), dp(16), dp(12));
        GradientDrawable statusBg = new GradientDrawable();
        statusBg.setColor(colorSurfaceContainer);
        statusBg.setCornerRadius(getResources().getDimensionPixelSize(R.dimen.m3_corner_card_nested));
        statusBox.setBackground(statusBg);

        String localNetworkValue;
        if (foundOnLanNow)
        {
            localNetworkValue = getString(R.string.internet_remote_play_sheet_local_found, resolvedLocalIp);
        }
        else if (resolvedLocalIp != null)
        {
            localNetworkValue = getString(R.string.internet_remote_play_sheet_local_saved, resolvedLocalIp);
        }
        else
        {
            localNetworkValue = getString(R.string.internet_remote_play_sheet_local_unknown);
        }
        addSheetStatusRow(statusBox,
                getString(R.string.internet_remote_play_sheet_local_network), localNetworkValue);

        View divider = new View(this);
        divider.setBackgroundColor(colorOutlineVariant);
        LinearLayout.LayoutParams dividerLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, dp(1)));
        dividerLp.topMargin = dp(10);
        dividerLp.bottomMargin = dp(10);
        statusBox.addView(divider, dividerLp);

        addSheetStatusRow(statusBox,
                getString(R.string.internet_remote_play_sheet_pairing),
                registered
                        ? getString(R.string.internet_remote_play_sheet_pairing_registered)
                        : getString(R.string.internet_remote_play_sheet_pairing_auto));

        LinearLayout.LayoutParams statusLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        statusLp.topMargin = dp(18);
        sheet.addView(statusBox, statusLp);

        TextView note = new TextView(this);
        note.setText(R.string.internet_remote_play_cloud_console_note);
        note.setTextSize(13);
        note.setTextColor(colorOnSurfaceVariant);
        note.setLineSpacing(dp(2), 1f);
        note.setPadding(0, dp(14), 0, dp(4));
        sheet.addView(note);

        MaterialButton psnButton = sheetActionButton(
                getString(R.string.internet_remote_play_sheet_connect_psn),
                ButtonVariant.PRIMARY,
                R.drawable.ic_cloud,
                colorOnPrimary,
                v -> {
                    dialog.dismiss();
                    launchPsnStream(device, isPs5, matchedSaved);
                });
        LinearLayout.LayoutParams psnLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        psnLp.topMargin = dp(10);
        sheet.addView(psnButton, psnLp);
        sheet.addView(sheetSupportingText(
                getString(R.string.internet_remote_play_sheet_connect_psn_support)));

        MaterialButton localButton = sheetActionButton(
                getString(R.string.internet_remote_play_sheet_connect_local),
                ButtonVariant.TONAL,
                R.drawable.ic_wifi,
                colorOnSecondaryContainer,
                v -> {
                    dialog.dismiss();
                    connectLocalIpWithAutoDiscovery(device, isPs5, matchedSaved, resolvedLocalIp);
                });
        LinearLayout.LayoutParams localLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        localLp.topMargin = dp(14);
        sheet.addView(localButton, localLp);
        sheet.addView(sheetSupportingText(getString(resolvedLocalIp != null
                ? R.string.internet_remote_play_sheet_connect_local_support_found
                : R.string.internet_remote_play_sheet_connect_local_support_scan)));

        MaterialButton cancelButton = styledPillButton(
                getString(android.R.string.cancel), ButtonVariant.OUTLINED, v -> dialog.dismiss());
        cancelButton.setTextColor(colorPrimary);
        cancelButton.setStrokeWidth(0);
        LinearLayout.LayoutParams cancelLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        cancelLp.gravity = Gravity.CENTER_HORIZONTAL;
        cancelLp.topMargin = dp(10);
        sheet.addView(cancelButton, cancelLp);

        TextView consoleId = new TextView(this);
        consoleId.setText(getString(R.string.internet_remote_play_sheet_console_id, duidPreview));
        consoleId.setTextSize(11);
        consoleId.setTypeface(Typeface.MONOSPACE);
        consoleId.setTextColor(colorOnSurfaceVariant);
        consoleId.setGravity(Gravity.CENTER_HORIZONTAL);
        consoleId.setPadding(0, dp(8), 0, dp(8));
        sheet.addView(consoleId);

        NestedScrollView scroller = new NestedScrollView(this);
        scroller.setFillViewport(false);
        scroller.addView(sheet, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));
        dialog.setContentView(scroller);
        dialog.setOnShowListener(d -> expandConsoleSheet(dialog));
        dialog.show();
        expandConsoleSheet(dialog);
    }

    /**
     * Material's BottomSheetDialog only moves a hidden sheet back to COLLAPSED, and a sheet
     * created while the window is settling can stay at its peek height. Drive it to EXPANDED
     * explicitly on every show (and again after the first layout) so it always slides fully up
     * on its own and the user never has to swipe it open.
     */
    private static void expandConsoleSheet(@NonNull BottomSheetDialog dialog)
    {
        View bottomSheet = dialog.findViewById(com.google.android.material.R.id.design_bottom_sheet);
        if (bottomSheet != null)
        {
            BottomSheetBehavior<View> behavior = BottomSheetBehavior.from(bottomSheet);
            behavior.setSkipCollapsed(true);
            behavior.setState(BottomSheetBehavior.STATE_EXPANDED);
            bottomSheet.post(() -> behavior.setState(BottomSheetBehavior.STATE_EXPANDED));
        }
    }

    private void addSheetStatusRow(@NonNull LinearLayout parent, @NonNull String label, @NonNull String value)
    {
        TextView labelView = new TextView(this);
        labelView.setText(label.toUpperCase(Locale.US));
        labelView.setTextSize(11);
        labelView.setLetterSpacing(0.08f);
        labelView.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        labelView.setTextColor(colorOnSurfaceVariant);
        parent.addView(labelView);

        TextView valueView = new TextView(this);
        valueView.setText(value);
        valueView.setTextSize(14);
        valueView.setTextColor(colorOnSurface);
        valueView.setLineSpacing(dp(1), 1f);
        valueView.setPadding(0, dp(3), 0, 0);
        parent.addView(valueView);
    }

    private MaterialButton sheetActionButton(String value, ButtonVariant variant, int iconRes,
                                             int iconTint, View.OnClickListener action)
    {
        MaterialButton button = styledPillButton(value, variant, action);
        button.setMinHeight(dp(56));
        button.setIconResource(iconRes);
        button.setIconSize(dp(20));
        button.setIconPadding(dp(10));
        button.setIconGravity(MaterialButton.ICON_GRAVITY_START);
        button.setIconTint(ColorStateList.valueOf(iconTint));
        return button;
    }

    private TextView sheetSupportingText(String value)
    {
        TextView text = new TextView(this);
        text.setText(value);
        text.setTextSize(12);
        text.setTextColor(colorOnSurfaceVariant);
        text.setLineSpacing(dp(1), 1f);
        text.setPadding(dp(6), dp(6), dp(6), 0);
        return text;
    }

    private void launchPsnStream(@NonNull PsnTokenProvider.PsnConsoleDevice device,
                                 boolean isPs5,
                                 @Nullable RegisteredConsoleStore.RegisteredConsole saved)
    {
        String name = !TextUtils.isEmpty(device.name) ? device.name : "PlayStation";
        log("Starting PSN Remote Play session for " + name + " (no 8-digit code needed)…");
        Intent intent = RemotePlayStreamActivity.buildPsnIntent(
                this,
                name,
                isPs5,
                device.duid,
                saved != null ? saved.registKeyHex : null,
                saved != null ? saved.rpKeyBase64 : null);
        startActivity(intent);
    }

    /**
     * Connects directly over Local IP using the discovered LAN IP matching this console's name
     * and the user's PSN token (no IP prompt and no 8-digit pairing PIN needed).
     * Only falls back to an IP input dialog if no matching console answers LAN UDP discovery.
     */
    private void connectLocalIpWithAutoDiscovery(@NonNull PsnTokenProvider.PsnConsoleDevice device,
                                                 boolean isPs5,
                                                 @Nullable RegisteredConsoleStore.RegisteredConsole saved,
                                                 @Nullable String preResolvedIp)
    {
        String name = !TextUtils.isEmpty(device.name) ? device.name : "PlayStation";
        if (!TextUtils.isEmpty(preResolvedIp))
        {
            launchLocalStream(device, isPs5, saved, preResolvedIp);
            return;
        }

        log("Scanning local network for " + name + "…");
        Toast.makeText(this, "Locating " + name + " on local network…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            List<PlayStationLanDiscovery.DiscoveredConsole> found =
                    PlayStationLanDiscovery.discoverBlocking(getApplicationContext(), 2500, name);
            synchronized (lanDiscoveredConsoles)
            {
                if (!found.isEmpty())
                {
                    lanDiscoveredConsoles.clear();
                    lanDiscoveredConsoles.addAll(found);
                }
            }
            PlayStationLanDiscovery.DiscoveredConsole match =
                    PlayStationLanDiscovery.matchConsole(found, name, isPs5);
            main.post(() -> {
                if (isFinishing()) return;
                if (match != null && !TextUtils.isEmpty(match.address))
                {
                    log("Discovered " + match.name + " at " + match.address + " on LAN.");
                    launchLocalStream(device, isPs5, saved, match.address);
                }
                else
                {
                    log("Could not auto-discover " + name + " on LAN; asking for IP fallback.");
                    promptLocalIpFallback(device, isPs5, saved);
                }
            });
        }, "psn-lan-resolve").start();
    }

    private void launchLocalStream(@NonNull PsnTokenProvider.PsnConsoleDevice device,
                                   boolean isPs5,
                                   @Nullable RegisteredConsoleStore.RegisteredConsole saved,
                                   @NonNull String ip)
    {
        String name = !TextUtils.isEmpty(device.name) ? device.name : "PlayStation";
        log("Starting Local IP Remote Play session for " + name + " at " + ip + " using PSN token…");
        Intent intent = RemotePlayStreamActivity.buildLocalIntent(
                this,
                name,
                isPs5,
                ip,
                device.duid,
                saved != null ? saved.registKeyHex : null,
                saved != null ? saved.rpKeyBase64 : null);
        startActivity(intent);
    }

    private void promptLocalIpFallback(@NonNull PsnTokenProvider.PsnConsoleDevice device,
                                       boolean isPs5,
                                       @Nullable RegisteredConsoleStore.RegisteredConsole saved)
    {
        String name = !TextUtils.isEmpty(device.name) ? device.name : "PlayStation";
        EditText ipInput = new EditText(this);
        ipInput.setHint("e.g. 192.168.2.50");
        ipInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        ipInput.setSingleLine(true);
        ipInput.setMinHeight(dp(48));
        ipInput.setBackgroundResource(R.drawable.bg_m3_input_field);
        ipInput.setPadding(dp(14), dp(12), dp(14), dp(12));
        ipInput.setTextColor(colorOnSurface);
        ipInput.setHintTextColor(colorOnSurfaceVariant);
        if (saved != null && !TextUtils.isEmpty(saved.hostAddress))
        {
            ipInput.setText(saved.hostAddress);
        }

        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(dp(20), dp(12), dp(20), dp(4));
        container.addView(ipInput, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        String msg = name + " wasn't detected via LAN broadcast. Enter its local IP address to connect directly over LAN using your PSN token (no 8-digit code needed).";

        new MaterialAlertDialogBuilder(this)
                .setTitle("Connect over Local IP · " + name)
                .setMessage(msg)
                .setView(container)
                .setPositiveButton("Connect", (d, which) -> {
                    String ip = ipInput.getText() != null ? ipInput.getText().toString().trim() : "";
                    if (TextUtils.isEmpty(ip))
                    {
                        setError("Please enter your console's local IP address.");
                        return;
                    }
                    launchLocalStream(device, isPs5, saved, ip);
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void updateHeaderChip()
    {
        if (headerStatusChip == null)
        {
            return;
        }
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(999));
        if (authBusy || fetchingConsoles)
        {
            headerStatusChip.setText("Working…");
            bg.setColor(colorPrimaryContainer);
            headerStatusChip.setTextColor(colorOnPrimaryContainer);
        }
        else if (hasValidToken)
        {
            int count = psnConsoles.size();
            headerStatusChip.setText(count > 0
                    ? "Signed in · " + count + (count == 1 ? " console" : " consoles")
                    : "Signed in");
            bg.setColor(colorSuccessContainer);
            headerStatusChip.setTextColor(colorOnSuccessContainer);
        }
        else
        {
            headerStatusChip.setText(R.string.internet_remote_play_idle);
            bg.setColor(colorSurfaceContainerHigh);
            bg.setStroke(dp(1), colorOutlineVariant);
            headerStatusChip.setTextColor(colorOnSurfaceVariant);
        }
        headerStatusChip.setBackground(bg);
    }

    private void setError(String message)
    {
        main.post(() -> {
            authBusy = false;
            statusTitle.setText(R.string.internet_remote_play_error);
            statusTitle.setTextColor(colorError);
            statusDetails.setText(message);
            errorTitle.setText("Remote Play notice");
            errorMessage.setText(message);
            errorPanel.setVisibility(View.VISIBLE);
            log("ERROR: " + message);
            updateControlsEnabled();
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
            LimeLog.i(TAG, message);
        });
    }

    private static String maskValue(@Nullable String value)
    {
        if (TextUtils.isEmpty(value))
        {
            return "—";
        }
        if (value.length() <= 6)
        {
            return value;
        }
        return value.substring(0, 4) + "…" + value.substring(value.length() - 2);
    }

    private static String truncateId(@Nullable String value, int maxChars)
    {
        if (TextUtils.isEmpty(value))
        {
            return "—";
        }
        if (value.length() <= maxChars)
        {
            return value;
        }
        return value.substring(0, maxChars) + "…";
    }

    /* ---------------------------------------------------------------- */
    /* Layout helpers                                                   */
    /* ---------------------------------------------------------------- */

    private enum ButtonVariant { PRIMARY, TONAL, OUTLINED }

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

    private TextView compactPill(String value, int bgColor, int textColor)
    {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(11);
        view.setTextColor(textColor);
        view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        view.setGravity(Gravity.CENTER);
        view.setPadding(dp(10), dp(3), dp(10), dp(3));
        view.setSingleLine(true);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(dp(999));
        view.setBackground(bg);
        return view;
    }

    private int dp(int value)
    {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
