package com.limelight;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import com.limelight.psn.PsnTokenProvider;
import com.limelight.utils.UiHelper;

/**
 * Internet Remote Play via PSN.
 *
 * <p>Orchestrates the full internet Remote Play flow to a PS5:
 * <ol>
 *   <li>Authenticate with PSN via {@link PsnTokenProvider} (NPSSO cookie &rarr; OAuth2
 *       authorization code &rarr; access/refresh JWT tokens). Tokens are persisted in
 *       AndroidX {@code EncryptedSharedPreferences} backed by the Android Keystore.</li>
 *   <li>Perform Chiaki-NG PSN / holepunch registration ({@code /sie/ps5/rp/sess/rgst}
 *       over RUDP via {@code chiaki_rudp_send_recv} INIT + COOKIE handshake through the
 *       SIE relay), using {@code holepunch_info} obtained from the PSN holepunch session.
 *       The RPCrypt-encrypted registration payload is sent and the response yields
 *       {@code RegistKey} ({@code rp_regist_key}) and {@code RP-Key} ({@code rp_key}).</li>
 *   <li>Establish the internet Remote Play session: {@code rp_regist_key} is reused as the
 *       RPCrypt {@code morning} auth key for the control session ({@code session.c}/{@code
 *       ctrl.c}), together with {@code RP-Key}, MAC, AP info and nickname.</li>
 * </ol>
 *
 * <p><b>Native boundary:</b> Artemis's NDK build currently compiles only
 * {@code moonlight-core}; the chiaki-ng registration/session primitives
 * ({@code chiaki_regist_*}, {@code chiaki_session_*}, {@code chiaki_holepunch_*}) are not
 * linked into the Artemis native library. This activity therefore declares the JNI entry
 * points it expects and drives them from Java; wiring {@code chiaki-ng} into
 * {@code app/src/main/jni/CMakeLists.txt} (and exposing matching JNI in {@code chiaki-jni.c})
 * is the remaining native-side integration step.</p>
 */
public class RemotePlayInternetActivity extends AppCompatActivity
        implements PsnTokenProvider.LoginActivityCallback, PsnTokenProvider.PsnAuthListener
{
    private static final String TAG = "RemotePlayInternet";

    // UI colors (mirror DualSenseBridgeActivity dark theme).
    private static final int BG = 0xFF0F141A;
    private static final int CARD = 0xFF1B222B;
    private static final int CARD_BORDER = 0xFF35404C;
    private static final int PRIMARY = 0xFF4D9DFF;
    private static final int TEXT_SECONDARY = 0xFFADB8C5;
    private static final int CONNECTED = 0xFF62D995;
    private static final int WARN = 0xFFFFB347;

    private final Handler main = new Handler(Looper.getMainLooper());

    // PSN auth
    private PsnTokenProvider tokenProvider;
    private WebView psnWebView;

    // Registration / session targets (filled from UI / stored hosts).
    private String ps5Host;          // holepunch-selected console address (PSN path)
    private boolean ps5 = true;      // internet Remote Play targets PS5

    // Registration results (from Chiaki regist.c PSN path).
    private byte[] registKey;        // RP-RegistKey -> rp_regist_key (RPCrypt 'morning' key)
    private byte[] rpKey;            // RP-Key
    private byte[] serverMac;        // PS5-Mac
    private String serverNickname;   // PS5-Nickname

    // UI
    private LinearLayout root;
    private ScrollView pageScroll;
    private TextView statusTitle;
    private TextView statusDetails;
    private TextView logView;
    private LinearLayout logScroll;
    private Button authButton;
    private Button registerButton;
    private Button connectButton;
    private Button disconnectButton;
    private LinearLayout authPanel;   // WebView container (shown during NPSSO sign-in)

    private enum State { IDLE, AUTHENTICATING, REGISTERING, CONNECTING, STREAMING, ERROR }
    private State state = State.IDLE;

    @Override
    protected void onCreate(Bundle savedInstanceState)
    {
        super.onCreate(savedInstanceState);
        setTitle(R.string.internet_remote_play_title);
        UiHelper.setLocale(this);
        setContentView(buildContent());

        try
        {
            tokenProvider = new PsnTokenProvider(this);
            tokenProvider.setLoginCallback(this);
            tokenProvider.setPsnCodeListener(code -> {
                // The WebView captured ?code= from the OAuth redirect. Exchange it (and NPSSO)
                // for tokens. NPSSO is re-read from the cookie store below.
                String npsso = PsnTokenProvider.extractNpsso(psnWebView);
                if (npsso != null)
                {
                    tokenProvider.exchangeNpsso(npsso, this);
                }
                else
                {
                    setError("Signed in but could not read NPSSO cookie");
                }
            });
        }
        catch (Exception e)
        {
            setError("Failed to initialise PSN token provider: " + e.getMessage());
        }

        refresh();
    }

    @Override
    protected void onDestroy()
    {
        disconnect();
        super.onDestroy();
    }

    /* ---------------------------------------------------------------- */
    /* PSNTokenProvider.LoginActivityCallback                           */
    /* ---------------------------------------------------------------- */

    @Override
    public WebView getPsnWebView()
    {
        return psnWebView;
    }

    @Override
    public void showPsnWebView(boolean show)
    {
        if (authPanel != null)
        {
            authPanel.setVisibility(show ? View.VISIBLE : View.GONE);
        }
    }

    /* ---------------------------------------------------------------- */
    /* PsnTokenProvider.PsnAuthListener                                 */
    /* ---------------------------------------------------------------- */

    @Override
    public void onPsnAuthenticated(PsnTokenProvider.PsnTokens tokens)
    {
        main.post(() -> {
            showPsnWebView(false);
            authButton.setEnabled(false);
            registerButton.setEnabled(true);
            log("PSN authenticated. Access token valid: " + tokens.accessTokenValid() +
                    ", refresh usable: " + tokens.refreshTokenUsable());
            setState(State.IDLE);
        });
    }

    @Override
    public void onPsnError(String error)
    {
        main.post(() -> {
            showPsnWebView(false);
            setError("PSN authentication failed: " + error);
        });
    }

    /* ---------------------------------------------------------------- */
    /* UI                                                               */
    /* ---------------------------------------------------------------- */

    private View buildContent()
    {
        pageScroll = new ScrollView(this);
        pageScroll.setFillViewport(true);
        root = vertical();
        root.setPadding(dp(20), dp(18), dp(20), dp(32));
        root.setBackgroundColor(BG);
        pageScroll.addView(root);

        // Header.
        LinearLayout header = horizontal();
        header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout heading = vertical();
        TextView title = text(getString(R.string.internet_remote_play_title), 25, 0xFFFFFFFF);
        title.setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD);
        heading.addView(title);
        heading.addView(text(getString(R.string.internet_remote_play_subtitle), 13, TEXT_SECONDARY));
        header.addView(heading, weighted());
        root.addView(header, match(dp(8)));

        TextView beta = pill("EXPERIMENTAL · PSN / HOLEPUNCH");
        beta.setPadding(0, dp(10), 0, dp(4));
        root.addView(beta);

        // Connection card.
        LinearLayout connection = card();
        LinearLayout stateRow = horizontal();
        stateRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView icon = text("🎮", 30, 0xFFFFFFFF);
        icon.setGravity(Gravity.CENTER);
        stateRow.addView(icon, new LinearLayout.LayoutParams(dp(52), dp(52)));
        LinearLayout stateTexts = vertical();
        statusTitle = text(getString(R.string.internet_remote_play_idle), 18, 0xFFFFFFFF);
        statusTitle.setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD);
        statusDetails = text("", 13, TEXT_SECONDARY);
        statusDetails.setPadding(0, dp(3), 0, 0);
        stateTexts.addView(statusTitle);
        stateTexts.addView(statusDetails);
        stateRow.addView(stateTexts, weighted());
        connection.addView(stateRow);
        root.addView(connection, match(dp(12)));

        // Log panel.
        LinearLayout logCard = card();
        logCard.addView(panelHeader("Log", "Registration and session events", logCard));
        logView = text("", 11, TEXT_SECONDARY);
        logView.setTypeface(android.graphics.Typeface.MONOSPACE);
        logView.setTextIsSelectable(true);
        logScroll = new LinearLayout(this);
        logScroll.setOrientation(LinearLayout.VERTICAL);
        ScrollView logScrollView = new ScrollView(this);
        logScrollView.setFillViewport(true);
        logScrollView.addView(logScroll, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, dp(200)));
        logCard.addView(logScrollView, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(220)));
        root.addView(logCard, match(dp(12)));

        // Actions.
        LinearLayout actions = horizontal();
        actions.setGravity(Gravity.CENTER_VERTICAL);
        authButton = responsiveActionButton(getString(R.string.internet_remote_play_sign_in_psn), true,
                this::startPsnAuth);
        authButton.setCompoundDrawablesWithIntrinsicBounds(android.R.drawable.ic_menu_myplaces, 0, 0, 0);
        authButton.setCompoundDrawablePadding(dp(9));
        actions.addView(authButton, weightedWithMargin());

        registerButton = responsiveActionButton(getString(R.string.internet_remote_play_register), false,
                () -> startRegistration());
        registerButton.setEnabled(false);
        registerButton.setCompoundDrawablesWithIntrinsicBounds(android.R.drawable.ic_menu_add, 0, 0, 0);
        registerButton.setCompoundDrawablePadding(dp(9));
        actions.addView(registerButton, weightedWithMargin());

        connectButton = responsiveActionButton(getString(R.string.internet_remote_play_connect), false,
                () -> startSession());
        connectButton.setEnabled(false);
        connectButton.setCompoundDrawablesWithIntrinsicBounds(android.R.drawable.ic_menu_call, 0, 0, 0);
        connectButton.setCompoundDrawablePadding(dp(9));
        actions.addView(connectButton, weightedWithMargin());

        disconnectButton = responsiveActionButton(getString(R.string.internet_remote_play_disconnect), false,
                () -> disconnect());
        disconnectButton.setEnabled(false);
        disconnectButton.setCompoundDrawablesWithIntrinsicBounds(android.R.drawable.ic_menu_close_clear_cancel, 0, 0, 0);
        actions.addView(disconnectButton, weightedWithMargin());

        root.addView(actions, match(dp(4)));

        // Auth panel (WebView for NPSSO sign-in), hidden by default.
        authPanel = vertical();
        authPanel.setVisibility(View.GONE);
        authPanel.addView(panelHeader("Sign in to PSN",
                "Complete the Sony sign-in in the embedded browser, then tap Continue to exchange the NPSSO cookie for tokens.",
                authPanel));
        psnWebView = new WebView(this);
        psnWebView.getSettings().setJavaScriptEnabled(true);
        psnWebView.getSettings().setDomStorageEnabled(true);
        authPanel.addView(psnWebView, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(300)));
        Button continueAuth = actionButton("Continue (exchange NPSSO for tokens)", false, v -> {
            String npsso = PsnTokenProvider.extractNpsso(psnWebView);
            if (npsso == null) {
                setError("Could not read NPSSO cookie. Make sure you signed in to PSN.");
                return;
            }
            setState(State.AUTHENTICATING);
            log("Exchanging NPSSO for tokens …");
            tokenProvider.exchangeNpsso(npsso, RemotePlayInternetActivity.this);
            showPsnWebView(false);
        });
        authPanel.addView(continueAuth, match(dp(4)));
        Button closeAuth = actionButton("Close sign-in", false, v -> showPsnWebView(false));
        authPanel.addView(closeAuth, match(dp(4)));
        root.addView(authPanel, match(dp(12)));

        return pageScroll;
    }

    /* ---------------------------------------------------------------- */
    /* Flow                                                             */
    /* ---------------------------------------------------------------- */

    private void startPsnAuth()
    {
        setState(State.AUTHENTICATING);
        log("Opening PSN sign-in (NPSSO) …");
        tokenProvider.startPsnLogin(this);
    }

    private void startRegistration()
    {
        if (!nativeAvailable)
        {
            setError("Native registration library (chiaki-jni) not wired into the Artemis NDK build. " +
                    "Wire chiaki-ng regist.c / holepunch.c into app/src/main/jni/CMakeLists.txt first.");
            return;
        }
        if (registKey != null && rpKey != null)
        {
            log("Existing RegistKey / RP-Key present; skipping re-registration.");
            connectButton.setEnabled(true);
            setState(State.IDLE);
            return;
        }
        setState(State.REGISTERING);
        log("Starting holepunch registration (PSN path, /sie/ps5/rp/sess/rgst) …");

        // The registration is performed natively via chiaki regist.c PSN/holepunch path.
        // See native boundary note on this class.
        new Thread(() ->
        {
            try
            {
                RegistResult result = registerPsnHolepunch();
                main.post(() -> {
                    if (result.ok)
                    {
                        registKey = result.registKey;
                        rpKey = result.rpKey;
                        serverMac = result.serverMac;
                        serverNickname = result.nickname;
                        connectButton.setEnabled(true);
                        log("Registration OK: RegistKey=" + hex(result.registKey) +
                                ", RP-Key=" + hex(result.rpKey) +
                                ", nickname=" + result.nickname);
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
        }).start();
    }

    private void startSession()
    {
        if (!nativeAvailable)
        {
            setError("Native session library (chiaki-jni) not wired into the Artemis NDK build.");
            return;
        }
        if (registKey == null || rpKey == null)
        {
            setError("No RegistKey / RP-Key; register first");
            return;
        }
        setState(State.CONNECTING);
        log("Establishing internet Remote Play session to PS5 …");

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
                        statusTitle.setTextColor(CONNECTED);
                        statusDetails.setText("Internet Remote Play session active · " +
                                (serverNickname != null ? serverNickname : "PS5"));
                        log("Internet Remote Play session established.");
                        setState(State.STREAMING);
                    }
                    else
                    {
                        setError("Session establishment failed");
                    }
                });
            }
            catch (Exception e)
            {
                main.post(() -> setError("Session exception: " + e.getMessage()));
            }
        }).start();
    }

    private void disconnect()
    {
        if (nativeAvailable) {
            stopSessionNative();
        }
        connectButton.setEnabled(true);
        disconnectButton.setEnabled(false);
        statusTitle.setText(getString(R.string.internet_remote_play_idle));
        statusTitle.setTextColor(0xFFFFFFFF);
        statusDetails.setText("");
        log("Session terminated.");
        setState(State.IDLE);
    }

    /* ---------------------------------------------------------------- */
    /* Native registration / session (declared; wired via JNI)          */
    /* ---------------------------------------------------------------- */

    /**
     * Perform PSN holepunch registration to a PS5.
     *
     * Implements the Chiaki-NG regist.c PSN path:
     *  - 16-byte random ambassador + 0x400-byte 'A'-padded payload
     *  - RPCrypt init for PSN regist (chiaki_rpcrypt_init_regist_psn) deriving key offsets
     *    from payload bytes (key_0_off = buf[0x18D] & 0x1F, key_1_off = buf[0] >> 3)
     *  - aeropause bytes at payload offsets 0xc7 and 0x191
     *  - inner header: Np-AccountId (base64 8-byte psn_account_id) + Client-Type, RPCrypt-encrypted
     *  - RUDP INIT + COOKIE handshake via chiaki_rudp_send_recv through the SIE relay
     *  - HTTP POST to /sie/ps5/rp/sess/rgst (User-Agent: remoteplay Windows, RP-Version for PS4>=9)
     *  - response: RegistKey (-> rp_regist_key, reused as RPCrypt 'morning' key), RP-Key, MAC, AP ssid/bssid/key/name, nickname
     *
     * The OAuth2 access token authorises the holepunch session (chiaki_holepunch_session_init
     * with the PSN token + scopes psn:clientapp, referenceDataService:countryConfig.read,
     * pushNotification:webSocket.desktop.connect, sessionManager:remotePlaySession.system.update).
     *
     * @return RegistResult with registKey, rpKey, serverMac, nickname.
     */
    @Nullable
    private native RegistResult registerPsnHolepunch();

    private native boolean establishSessionNative();

    private native void stopSessionNative();

    // True when chiaki-jni was loaded; set in the static initializer.
    private static boolean nativeAvailable;

    /* ---------------------------------------------------------------- */
    /* Helpers                                                          */
    /* ---------------------------------------------------------------- */

    private void setState(State state)
    {
        this.state = state;
        boolean busy = state == State.AUTHENTICATING || state == State.REGISTERING ||
                state == State.CONNECTING;
        authButton.setEnabled(!busy && state != State.STREAMING);
        registerButton.setEnabled(!busy && tokenProvider != null);
        connectButton.setEnabled(!busy && registKey != null && rpKey != null &&
                state != State.STREAMING);
        disconnectButton.setEnabled(state == State.STREAMING);
    }

    private void setError(String message)
    {
        statusTitle.setText(getString(R.string.internet_remote_play_error));
        statusTitle.setTextColor(WARN);
        statusDetails.setText(message);
        log("ERROR: " + message);
        setState(State.ERROR);
        new AlertDialog.Builder(this)
                .setTitle(R.string.internet_remote_play_error)
                .setMessage(message)
                .setPositiveButton(android.R.string.ok, (DialogInterface dialog, int which) -> {
                    dialog.dismiss();
                    setState(State.IDLE);
                })
                .show();
    }

    private void log(String message)
    {
        main.post(() -> {
            String line = java.text.SimpleDateFormat.getTimeInstance().format(new java.util.Date()) +
                    " " + message;
            if (logView != null)
            {
                logView.append(line + "\n");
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
        // Rehydrate any previously registered host keys so a user can connect without
        // re-registering (RegistKey import skips the per-console PIN step).
        if (tokenProvider != null)
        {
            tokenProvider.getValidTokensAsync(this);
        }
    }

    /* ---------------------------------------------------------------- */
    /* Layout helpers                                                   */
    /* ---------------------------------------------------------------- */

    private LinearLayout vertical()
    {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout horizontal()
    {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.HORIZONTAL);
        return layout;
    }

    private LinearLayout card()
    {
        LinearLayout view = vertical();
        view.setPadding(dp(16), dp(15), dp(16), dp(15));
        view.setBackground(rounded(CARD, CARD_BORDER, 18));
        return view;
    }

    private LinearLayout panelHeader(String title, String subtitle, View panel)
    {
        LinearLayout row = horizontal();
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout labels = vertical();
        TextView heading = text(title, 18, 0xFFFFFFFF);
        heading.setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD);
        labels.addView(heading);
        labels.addView(text(subtitle, 12, TEXT_SECONDARY));
        row.addView(labels, weighted());
        row.addView(iconButton(android.R.drawable.ic_menu_close_clear_cancel,
                "Close", v -> panel.setVisibility(View.GONE)));
        return row;
    }

    private TextView text(String value, float size, int color)
    {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        return view;
    }

    private Button actionButton(String value, boolean primary, View.OnClickListener action)
    {
        Button button = new Button(this);
        button.setText(value);
        button.setTextColor(primary ? 0xFF06111D : 0xFFFFFFFF);
        button.setAllCaps(false);
        button.setMinHeight(dp(46));
        button.setBackground(rounded(primary ? PRIMARY : 0xFF27313C,
                primary ? PRIMARY : 0xFF465463, 13));
        button.setOnClickListener(action);
        return button;
    }

    private Button responsiveActionButton(String value, boolean primary, Runnable action)
    {
        Button button = actionButton(value, primary, null);
        button.setOnClickListener(view -> {
            button.setEnabled(false);
            button.animate().scaleX(0.96f).scaleY(0.96f).alpha(0.65f)
                    .setDuration(90L)
                    .withEndAction(() -> button.animate().scaleX(1f).scaleY(1f)
                            .alpha(1f).setDuration(140L).start())
                    .start();
            action.run();
            main.postDelayed(() -> button.setEnabled(true), 700L);
        });
        return button;
    }

    private android.widget.ImageButton iconButton(int icon, String description,
                                                  View.OnClickListener action)
    {
        android.widget.ImageButton button = new android.widget.ImageButton(this);
        button.setImageResource(icon);
        button.setColorFilter(0xFFFFFFFF);
        button.setContentDescription(description);
        button.setBackground(rounded(0xFF27313C, 0xFF465463, 13));
        button.setPadding(dp(12), dp(12), dp(12), dp(12));
        button.setOnClickListener(action);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(48), dp(48));
        params.setMargins(dp(6), 0, 0, 0);
        button.setLayoutParams(params);
        return button;
    }

    private TextView pill(String value)
    {
        TextView view = text(value, 12, 0xFFFFFFFF);
        view.setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD);
        view.setGravity(Gravity.CENTER);
        view.setPadding(dp(11), dp(5), dp(11), dp(5));
        view.setBackground(rounded(0xFF27313C, 0xFF465463, 20));
        return view;
    }

    private android.graphics.drawable.GradientDrawable rounded(int color, int stroke, int radius)
    {
        android.graphics.drawable.GradientDrawable drawable =
                new android.graphics.drawable.GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radius));
        drawable.setStroke(dp(1), stroke);
        return drawable;
    }

    private LinearLayout.LayoutParams match(int verticalMargin)
    {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
        params.setMargins(0, verticalMargin, 0, verticalMargin);
        return params;
    }

    private LinearLayout.LayoutParams weighted()
    {
        return new LinearLayout.LayoutParams(0,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1);
    }

    private LinearLayout.LayoutParams weightedWithMargin()
    {
        LinearLayout.LayoutParams params = weighted();
        params.setMargins(dp(4), dp(8), dp(4), 0);
        return params;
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
        // chiaki-ng is not yet linked into the Artemis NDK build
        // (app/src/main/jni/CMakeLists.txt compiles moonlight-core only). Load it defensively
        // so the activity can still run the PSN auth portion; native registration/session
        // calls will fail gracefully until the chiaki-ng JNI is wired in.
        try
        {
            System.loadLibrary("chiaki-jni");
            nativeAvailable = true;
        }
        catch (UnsatisfiedLinkError e)
        {
            nativeAvailable = false;
            LimeLog.w(TAG, "chiaki-jni native library not available; native registration disabled");
        }
    }
}
