package com.limelight.psn;

import android.annotation.SuppressLint;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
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
import com.limelight.LimeLog;
import com.limelight.R;
import com.limelight.utils.UiHelper;

/**
 * In-app PlayStation Network OAuth 2.0 sign-in activity.
 *
 * <p>Loads Sony's Remote Play authorize page in a full-bleed WebView and automatically
 * intercepts {@link PsnTokenProvider#REDIRECT_URI} to capture {@code ?code=...} and exchange
 * it for tokens + the 8-byte little-endian Base64 PSN Account ID.
 *
 * <p>Also provides two first-class fallbacks in the header bar:
 * <ul>
 *   <li><b>Browser</b>: opens the authorize URL in the system browser (required if the user
 *       chooses "Sign in with Google", which rejects embedded WebViews).</li>
 *   <li><b>Paste URL</b>: accepts the full redirect URL or a raw authorization code.</li>
 * </ul>
 * If Android System WebView is unavailable or broken on the device, the screen degrades
 * cleanly to a fallback card with Browser + Paste URL actions instead of crashing.
 */
public class PsnLoginActivity extends AppCompatActivity implements PsnTokenProvider.PsnAuthListener
{
    private static final String TAG = "PsnLoginActivity";

    public static final String EXTRA_ACCOUNT_ID_B64 = "psn_account_id_b64";
    public static final String EXTRA_ONLINE_ID = "psn_online_id";
    public static final String EXTRA_USER_ID = "psn_user_id";

    // Resolved Material 3 Expressive Dark colors
    private int colorSurface;
    private int colorSurfaceContainer;
    private int colorSurfaceContainerHigh;
    private int colorPrimary;
    private int colorOnPrimary;
    private int colorSecondaryContainer;
    private int colorOnSecondaryContainer;
    private int colorOnSurface;
    private int colorOnSurfaceVariant;
    private int colorOutlineVariant;
    private int colorError;
    private int colorErrorContainer;
    private int colorOnErrorContainer;
    private int colorSuccessContainer;
    private int colorOnSuccessContainer;

    private PsnTokenProvider tokenProvider;
    private LinearLayout rootLayout;
    private LinearLayout headerBar;
    private ProgressBar progressBar;
    private LinearLayout bannerLayout;
    private TextView bannerTitle;
    private TextView bannerBody;
    private FrameLayout contentFrame;
    @Nullable
    private WebView webView;
    private MaterialButton browserButton;
    private MaterialButton pasteButton;

    private boolean codeHandled = false;
    private boolean exchanging = false;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState)
    {
        super.onCreate(savedInstanceState);
        UiHelper.setLocale(this);
        setTitle("Sign in to PSN");
        resolveThemeColors();

        tokenProvider = new PsnTokenProvider(this);

        setContentView(buildContentView());
        applyWindowInsets();

        initWebViewOrFallback();
    }

    @Override
    public void onBackPressed()
    {
        if (!exchanging && webView != null && webView.canGoBack())
        {
            webView.goBack();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy()
    {
        destroyWebViewSafely();
        super.onDestroy();
    }

    /* ------------------------------------------------------------------ */
    /* UI construction                                                    */
    /* ------------------------------------------------------------------ */

    private void resolveThemeColors()
    {
        colorSurface = themeColor(com.google.android.material.R.attr.colorSurface, R.color.m3_surface);
        colorSurfaceContainer = themeColor(com.google.android.material.R.attr.colorSurfaceContainer, R.color.m3_surface_container);
        colorSurfaceContainerHigh = themeColor(com.google.android.material.R.attr.colorSurfaceContainerHigh, R.color.m3_surface_container_high);
        colorPrimary = themeColor(androidx.appcompat.R.attr.colorPrimary, R.color.m3_primary);
        colorOnPrimary = themeColor(com.google.android.material.R.attr.colorOnPrimary, R.color.m3_on_primary);
        colorSecondaryContainer = themeColor(com.google.android.material.R.attr.colorSecondaryContainer, R.color.m3_secondary_container);
        colorOnSecondaryContainer = themeColor(com.google.android.material.R.attr.colorOnSecondaryContainer, R.color.m3_on_secondary_container);
        colorOnSurface = themeColor(com.google.android.material.R.attr.colorOnSurface, R.color.m3_on_surface);
        colorOnSurfaceVariant = themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant, R.color.m3_on_surface_variant);
        colorOutlineVariant = themeColor(com.google.android.material.R.attr.colorOutlineVariant, R.color.m3_outline_variant);
        colorError = themeColor(androidx.appcompat.R.attr.colorError, R.color.m3_error);
        colorErrorContainer = themeColor(com.google.android.material.R.attr.colorErrorContainer, R.color.m3_error_container);
        colorOnErrorContainer = themeColor(com.google.android.material.R.attr.colorOnErrorContainer, R.color.m3_on_error_container);
        colorSuccessContainer = ContextCompat.getColor(this, R.color.m3_success_container);
        colorOnSuccessContainer = ContextCompat.getColor(this, R.color.m3_on_success_container);
    }

    private int themeColor(int attrRes, int fallbackColorRes)
    {
        return MaterialColors.getColor(this, attrRes, ContextCompat.getColor(this, fallbackColorRes));
    }

    private View buildContentView()
    {
        rootLayout = new LinearLayout(this);
        rootLayout.setOrientation(LinearLayout.VERTICAL);
        rootLayout.setBackgroundColor(colorSurface);

        // 1. Compact expressive header bar
        headerBar = new LinearLayout(this);
        headerBar.setOrientation(LinearLayout.HORIZONTAL);
        headerBar.setGravity(Gravity.CENTER_VERTICAL);
        headerBar.setBackgroundColor(colorSurfaceContainer);
        headerBar.setPadding(dp(12), dp(10), dp(12), dp(10));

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
        backParams.setMarginEnd(dp(10));
        headerBar.addView(backButton, backParams);

        TextView titleView = new TextView(this);
        titleView.setText("Sign in to PSN");
        titleView.setTextSize(18);
        titleView.setTextColor(colorOnSurface);
        titleView.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        titleParams.setMarginEnd(dp(8));
        headerBar.addView(titleView, titleParams);

        browserButton = buildHeaderTonalButton("Browser", v -> openInExternalBrowser());
        LinearLayout.LayoutParams browserParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        browserParams.setMarginEnd(dp(8));
        headerBar.addView(browserButton, browserParams);

        pasteButton = buildHeaderTonalButton("Paste URL", v -> showPasteRedirectDialog());
        headerBar.addView(pasteButton, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        rootLayout.addView(headerBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 2. Horizontal progress bar (determinate while loading page, indeterminate while exchanging)
        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setIndeterminate(false);
        progressBar.setProgressTintList(ColorStateList.valueOf(colorPrimary));
        progressBar.setIndeterminateTintList(ColorStateList.valueOf(colorPrimary));
        progressBar.setProgressBackgroundTintList(ColorStateList.valueOf(colorSurfaceContainerHigh));
        progressBar.setVisibility(View.GONE);
        rootLayout.addView(progressBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(3)));

        // Subtle divider below header
        View divider = new View(this);
        divider.setBackgroundColor(colorOutlineVariant);
        rootLayout.addView(divider, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));

        // 3. Inline status / error banner (hidden by default)
        bannerLayout = new LinearLayout(this);
        bannerLayout.setOrientation(LinearLayout.VERTICAL);
        bannerLayout.setPadding(dp(16), dp(12), dp(16), dp(12));
        bannerLayout.setVisibility(View.GONE);

        bannerTitle = new TextView(this);
        bannerTitle.setTextSize(14);
        bannerTitle.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        bannerLayout.addView(bannerTitle);

        bannerBody = new TextView(this);
        bannerBody.setTextSize(13);
        bannerBody.setPadding(0, dp(2), 0, 0);
        bannerLayout.addView(bannerBody);

        LinearLayout.LayoutParams bannerParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bannerParams.setMargins(dp(12), dp(10), dp(12), dp(6));
        rootLayout.addView(bannerLayout, bannerParams);

        // 4. Full-bleed WebView / fallback container
        contentFrame = new FrameLayout(this);
        contentFrame.setBackgroundColor(colorSurface);
        rootLayout.addView(contentFrame, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        return rootLayout;
    }

    private MaterialButton buildHeaderTonalButton(String label, View.OnClickListener listener)
    {
        MaterialButton button = new MaterialButton(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(13);
        button.setMinHeight(dp(48));
        button.setMinimumHeight(dp(48));
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setInsetTop(dp(4));
        button.setInsetBottom(dp(4));
        button.setPadding(dp(14), 0, dp(14), 0);
        button.setCornerRadius(dp(999));
        button.setBackgroundTintList(ColorStateList.valueOf(colorSecondaryContainer));
        button.setTextColor(colorOnSecondaryContainer);
        button.setOnClickListener(listener);
        return button;
    }

    private void applyWindowInsets()
    {
        final int headerPadStart = headerBar.getPaddingStart();
        final int headerPadTop = headerBar.getPaddingTop();
        final int headerPadEnd = headerBar.getPaddingEnd();
        final int headerPadBottom = headerBar.getPaddingBottom();

        ViewCompat.setOnApplyWindowInsetsListener(rootLayout, (v, insets) ->
        {
            Insets bars = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars()
                            | WindowInsetsCompat.Type.displayCutout()
                            | WindowInsetsCompat.Type.ime());
            headerBar.setPaddingRelative(
                    headerPadStart + bars.left,
                    headerPadTop + bars.top,
                    headerPadEnd + bars.right,
                    headerPadBottom);
            contentFrame.setPadding(bars.left, 0, bars.right, bars.bottom);
            return insets;
        });
        ViewCompat.requestApplyInsets(rootLayout);
    }

    /* ------------------------------------------------------------------ */
    /* WebView setup & graceful fallback                                  */
    /* ------------------------------------------------------------------ */

    @SuppressLint("SetJavaScriptEnabled")
    private void initWebViewOrFallback()
    {
        try
        {
            WebView wv = new WebView(this);
            wv.setBackgroundColor(colorSurface);

            WebSettings settings = wv.getSettings();
            settings.setJavaScriptEnabled(true);
            settings.setDomStorageEnabled(true);
            settings.setDatabaseEnabled(true);
            settings.setLoadWithOverviewMode(true);
            settings.setUseWideViewPort(true);
            settings.setSupportZoom(true);
            settings.setBuiltInZoomControls(true);
            settings.setDisplayZoomControls(false);

            // Clean up "; wv" token so Sony's login page renders consistently.
            String defaultUa = settings.getUserAgentString();
            if (defaultUa != null && defaultUa.contains("; wv"))
            {
                settings.setUserAgentString(defaultUa.replace("; wv", ""));
            }

            try
            {
                CookieManager cm = CookieManager.getInstance();
                if (cm != null)
                {
                    cm.setAcceptCookie(true);
                    cm.setAcceptThirdPartyCookies(wv, true);
                }
            }
            catch (Throwable t)
            {
                LimeLog.w(TAG, "CookieManager setup failed: " + t.getMessage());
            }

            wv.setWebChromeClient(new WebChromeClient()
            {
                @Override
                public void onProgressChanged(WebView view, int newProgress)
                {
                    if (exchanging)
                    {
                        return;
                    }
                    if (newProgress >= 100)
                    {
                        progressBar.setVisibility(View.GONE);
                    }
                    else
                    {
                        progressBar.setIndeterminate(false);
                        progressBar.setProgress(newProgress);
                        progressBar.setVisibility(View.VISIBLE);
                    }
                }
            });

            wv.setWebViewClient(new WebViewClient()
            {
                @Override
                @SuppressWarnings("deprecation")
                public boolean shouldOverrideUrlLoading(WebView view, String url)
                {
                    return handlePossibleRedirectUrl(url);
                }

                @Override
                public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request)
                {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && request != null && request.getUrl() != null)
                    {
                        return handlePossibleRedirectUrl(request.getUrl().toString());
                    }
                    return false;
                }

                @Override
                public void onPageStarted(WebView view, String url, Bitmap favicon)
                {
                    if (handlePossibleRedirectUrl(url))
                    {
                        view.stopLoading();
                        return;
                    }
                    super.onPageStarted(view, url, favicon);
                }

                @Override
                public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error)
                {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                            && request != null && request.isForMainFrame() && !codeHandled)
                    {
                        CharSequence desc = error != null ? error.getDescription() : null;
                        showBanner(true, "Page could not load",
                                (desc != null ? desc + ". " : "")
                                        + "Try Browser to sign in externally, then use Paste URL.");
                    }
                }

                @Override
                @SuppressWarnings("deprecation")
                public void onReceivedError(WebView view, int errorCode, String description, String failingUrl)
                {
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M && !codeHandled)
                    {
                        showBanner(true, "Page could not load",
                                (description != null ? description + ". " : "")
                                        + "Try Browser to sign in externally, then use Paste URL.");
                    }
                }
            });

            this.webView = wv;
            contentFrame.removeAllViews();
            contentFrame.addView(wv, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));

            progressBar.setIndeterminate(false);
            progressBar.setProgress(15);
            progressBar.setVisibility(View.VISIBLE);
            wv.loadUrl(PsnTokenProvider.buildBrowserAuthorizeUrl());
        }
        catch (Throwable t)
        {
            LimeLog.e(TAG, "WebView initialization failed; falling back to external browser flow", t);
            this.webView = null;
            showWebViewUnavailableFallback(t.getMessage());
        }
    }

    private void showWebViewUnavailableFallback(@Nullable String detail)
    {
        progressBar.setVisibility(View.GONE);
        contentFrame.removeAllViews();

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.bg_m3_card);
        card.setPadding(dp(20), dp(20), dp(20), dp(20));

        TextView heading = new TextView(this);
        heading.setText("In-app sign-in is unavailable");
        heading.setTextSize(18);
        heading.setTextColor(colorOnSurface);
        heading.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        card.addView(heading);

        TextView body = new TextView(this);
        String msg = "Android System WebView could not be started on this device. "
                + "Open Sony sign-in in your browser, complete sign-in until the page shows \"redirect\", "
                + "then copy the address bar URL and tap Paste URL.";
        if (detail != null && !detail.trim().isEmpty())
        {
            msg = msg + "\n\nDetails: " + detail.trim();
        }
        body.setText(msg);
        body.setTextSize(14);
        body.setTextColor(colorOnSurfaceVariant);
        body.setPadding(0, dp(8), 0, dp(16));
        card.addView(body);

        MaterialButton openBtn = new MaterialButton(this);
        openBtn.setText("Open in browser");
        openBtn.setAllCaps(false);
        openBtn.setMinHeight(dp(48));
        openBtn.setCornerRadius(dp(999));
        openBtn.setBackgroundTintList(ColorStateList.valueOf(colorPrimary));
        openBtn.setTextColor(colorOnPrimary);
        openBtn.setOnClickListener(v -> openInExternalBrowser());
        LinearLayout.LayoutParams openParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        openParams.setMargins(0, 0, 0, dp(10));
        card.addView(openBtn, openParams);

        MaterialButton pasteBtn = new MaterialButton(this);
        pasteBtn.setText("Paste redirect URL");
        pasteBtn.setAllCaps(false);
        pasteBtn.setMinHeight(dp(48));
        pasteBtn.setCornerRadius(dp(999));
        pasteBtn.setBackgroundTintList(ColorStateList.valueOf(colorSecondaryContainer));
        pasteBtn.setTextColor(colorOnSecondaryContainer);
        pasteBtn.setOnClickListener(v -> showPasteRedirectDialog());
        card.addView(pasteBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout.LayoutParams cardParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardParams.gravity = Gravity.CENTER_HORIZONTAL | Gravity.TOP;
        cardParams.setMargins(dp(16), dp(24), dp(16), dp(16));
        contentFrame.addView(card, cardParams);
    }

    private void destroyWebViewSafely()
    {
        WebView wv = this.webView;
        this.webView = null;
        if (wv == null)
        {
            return;
        }
        try
        {
            wv.stopLoading();
            wv.setWebChromeClient(null);
            wv.setWebViewClient(new WebViewClient());
            ViewGroup parent = (ViewGroup) wv.getParent();
            if (parent != null)
            {
                parent.removeView(wv);
            }
            wv.removeAllViews();
            wv.destroy();
        }
        catch (Throwable ignored)
        {
        }
    }

    /* ------------------------------------------------------------------ */
    /* Redirect capture & token exchange                                  */
    /* ------------------------------------------------------------------ */

    private boolean handlePossibleRedirectUrl(@Nullable String url)
    {
        if (url == null || !isRedirectUrl(url))
        {
            return false;
        }
        if (codeHandled)
        {
            return true;
        }

        String code = PsnTokenProvider.extractCodeFromInput(url);
        if (code != null && !code.isEmpty())
        {
            codeHandled = true;
            startCodeExchange(code);
            return true;
        }

        // Redirect matched Sony's callback URL but carried an OAuth error instead of a code.
        try
        {
            Uri uri = Uri.parse(url);
            String err = uri.getQueryParameter("error_description");
            if (err == null || err.trim().isEmpty())
            {
                err = uri.getQueryParameter("error");
            }
            if (err != null && !err.trim().isEmpty())
            {
                showBanner(true, "Sign-in did not complete", err.trim());
                return true;
            }
        }
        catch (Exception ignored)
        {
        }
        return false;
    }

    private static boolean isRedirectUrl(String url)
    {
        if (url.startsWith(PsnTokenProvider.REDIRECT_URI))
        {
            return true;
        }
        try
        {
            Uri expected = Uri.parse(PsnTokenProvider.REDIRECT_URI);
            Uri actual = Uri.parse(url);
            return expected.getHost() != null
                    && expected.getHost().equalsIgnoreCase(actual.getHost())
                    && expected.getPath() != null
                    && expected.getPath().equals(actual.getPath());
        }
        catch (Exception ignored)
        {
            return false;
        }
    }

    private void startCodeExchange(String code)
    {
        exchanging = true;
        progressBar.setIndeterminate(true);
        progressBar.setVisibility(View.VISIBLE);
        browserButton.setEnabled(false);
        pasteButton.setEnabled(false);
        showBanner(false, "Finishing PSN sign-in",
                "Exchanging authorization code and loading your PlayStation Account ID...");
        tokenProvider.exchangeCodeForTokens(code, this);
    }

    @Override
    public void onPsnAuthenticated(PsnTokenProvider.PsnTokens tokens)
    {
        if (isFinishing() || isDestroyed())
        {
            return;
        }
        exchanging = false;
        progressBar.setVisibility(View.GONE);

        Intent result = new Intent();
        if (tokens != null)
        {
            if (tokens.accountIdBase64 != null)
            {
                result.putExtra(EXTRA_ACCOUNT_ID_B64, tokens.accountIdBase64);
            }
            if (tokens.onlineId != null)
            {
                result.putExtra(EXTRA_ONLINE_ID, tokens.onlineId);
            }
            if (tokens.userId != null)
            {
                result.putExtra(EXTRA_USER_ID, tokens.userId);
            }
        }
        setResult(RESULT_OK, result);
        finish();
    }

    @Override
    public void onPsnError(String error)
    {
        if (isFinishing() || isDestroyed())
        {
            return;
        }
        exchanging = false;
        codeHandled = false;
        progressBar.setVisibility(View.GONE);
        browserButton.setEnabled(true);
        pasteButton.setEnabled(true);
        showBanner(true, "PSN sign-in failed",
                error != null && !error.trim().isEmpty()
                        ? error.trim()
                        : "Could not complete PlayStation Network sign-in. Try again or use Paste URL.");
    }

    /* ------------------------------------------------------------------ */
    /* Fallback actions: External Browser & Paste Redirect URL            */
    /* ------------------------------------------------------------------ */

    private void openInExternalBrowser()
    {
        String url = PsnTokenProvider.buildBrowserAuthorizeUrl();
        Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
        intent.addCategory(Intent.CATEGORY_BROWSABLE);
        try
        {
            startActivity(intent);
            showBanner(false, "Opened in browser",
                    "After signing in, copy the redirect page URL from your browser's address bar and tap Paste URL.");
        }
        catch (ActivityNotFoundException e)
        {
            showBanner(true, "No browser found",
                    "Could not open an external browser on this device.");
        }
    }

    private void showPasteRedirectDialog()
    {
        EditText input = new EditText(this);
        input.setHint("https://remoteplay.dl.playstation.net/remoteplay/redirect?code=...");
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
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        new MaterialAlertDialogBuilder(this)
                .setTitle("Paste PSN redirect URL")
                .setMessage("After signing in to Sony in your browser, wait for the page that says \"redirect\", copy the full URL from the address bar (or just the code), and paste it below.")
                .setView(container)
                .setPositiveButton("Sign in", (dialog, which) ->
                {
                    String raw = input.getText() != null ? input.getText().toString() : "";
                    String code = PsnTokenProvider.extractCodeFromInput(raw);
                    if (code == null || code.isEmpty())
                    {
                        showBanner(true, "No authorization code found",
                                "Copy the full redirect URL containing ?code=... from your browser and try again.");
                        return;
                    }
                    codeHandled = true;
                    startCodeExchange(code);
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /* ------------------------------------------------------------------ */
    /* Inline banner helper                                               */
    /* ------------------------------------------------------------------ */

    private void showBanner(boolean isError, String title, String body)
    {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(16));
        if (isError)
        {
            bg.setColor(colorErrorContainer);
            bg.setStroke(dp(1), colorError);
            bannerTitle.setTextColor(colorOnErrorContainer);
            bannerBody.setTextColor(colorOnErrorContainer);
        }
        else
        {
            bg.setColor(colorSuccessContainer);
            bg.setStroke(dp(1), colorOutlineVariant);
            bannerTitle.setTextColor(colorOnSuccessContainer);
            bannerBody.setTextColor(colorOnSuccessContainer);
        }
        bannerLayout.setBackground(bg);
        bannerTitle.setText(title);
        bannerBody.setText(body);
        bannerLayout.setVisibility(View.VISIBLE);
    }

    private int dp(int value)
    {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
