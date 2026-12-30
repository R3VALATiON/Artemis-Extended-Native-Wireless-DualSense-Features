package com.limelight;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.color.MaterialColors;
import com.limelight.utils.UiHelper;

import java.util.ArrayList;
import java.util.List;

/**
 * In-app credits and open-source notices.
 *
 * <p>Plain, native Material 3 screen that lists the people and projects this
 * experimental Artemis Android fork is built on, with links to the upstream
 * repositories. Mirrors the repository's README credits so contributors are
 * credited both in the app and in the GitHub repository.
 */
public class CreditsActivity extends AppCompatActivity
{
    private static final String README_CREDITS_URL =
            "https://github.com/R3VALATiON/Artemis-Extended-Native-Wireless-DualSense-Features#credits";

    private static final class Credit
    {
        final String name;
        final String detail;
        final String url;

        Credit(String name, String detail, String url)
        {
            this.name = name;
            this.detail = detail;
            this.url = url;
        }
    }

    private static final class CreditGroup
    {
        final String heading;
        final List<Credit> credits = new ArrayList<>();

        CreditGroup(String heading)
        {
            this.heading = heading;
        }

        CreditGroup add(String name, String detail, String url)
        {
            credits.add(new Credit(name, detail, url));
            return this;
        }
    }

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

    private ScrollView pageScroll;
    private LinearLayout root;

    @Override
    protected void onCreate(Bundle savedInstanceState)
    {
        super.onCreate(savedInstanceState);
        setTitle(R.string.title_credits);
        UiHelper.setLocale(this);
        resolveThemeColors();
        setContentView(buildContent());
        applyWindowInsets();
        applyResponsiveContentWidth();
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig)
    {
        super.onConfigurationChanged(newConfig);
        applyResponsiveContentWidth();
    }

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

        // Header: tonal back button, headline and a short subtitle.
        LinearLayout headerRow = new LinearLayout(this);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        headerRow.setPadding(0, 0, 0, dp(14));

        ImageButton backButton = new ImageButton(this);
        backButton.setImageResource(R.drawable.ic_arrow_back);
        backButton.setColorFilter(colorOnSurface);
        backButton.setBackgroundResource(R.drawable.bg_m3_icon_button);
        backButton.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        backButton.setPadding(dp(12), dp(12), dp(12), dp(12));
        backButton.setContentDescription(getString(R.string.credits_back));
        backButton.setFocusable(true);
        backButton.setOnClickListener(v -> finish());
        LinearLayout.LayoutParams backParams = new LinearLayout.LayoutParams(dp(48), dp(48));
        backParams.setMarginEnd(dp(12));
        headerRow.addView(backButton, backParams);

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);

        TextView title = new TextView(this);
        title.setText(R.string.credits_heading);
        title.setTextSize(24);
        title.setLetterSpacing(-0.01f);
        title.setTextColor(colorOnSurface);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        titleCol.addView(title);

        TextView subtitle = new TextView(this);
        subtitle.setText(R.string.credits_subtitle);
        subtitle.setTextSize(14);
        subtitle.setTextColor(colorOnSurfaceVariant);
        subtitle.setPadding(0, dp(2), 0, 0);
        titleCol.addView(subtitle);

        headerRow.addView(titleCol, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(headerRow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        for (CreditGroup group : buildGroups())
        {
            root.addView(buildGroupCard(group), cardParams());
        }

        // Notices footer: the same caveats as BUILD_NOTICE.md / README.
        TextView notice = new TextView(this);
        notice.setText(R.string.credits_notice);
        notice.setTextSize(13);
        notice.setTextColor(colorOnSurfaceVariant);
        notice.setLineSpacing(dp(2), 1f);
        notice.setPadding(dp(4), dp(4), dp(4), dp(14));
        root.addView(notice);

        MaterialButton githubButton = new MaterialButton(this);
        githubButton.setText(R.string.credits_open_github);
        githubButton.setTextSize(14);
        githubButton.setAllCaps(false);
        githubButton.setInsetTop(0);
        githubButton.setInsetBottom(0);
        githubButton.setMinHeight(dp(48));
        githubButton.setCornerRadius(dp(999));
        githubButton.setPadding(dp(18), dp(10), dp(18), dp(10));
        githubButton.setBackgroundTintList(ColorStateList.valueOf(colorSecondaryContainer));
        githubButton.setTextColor(colorOnSecondaryContainer);
        githubButton.setOnClickListener(v -> openUrl(README_CREDITS_URL));
        root.addView(githubButton, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        return pageScroll;
    }

    private List<CreditGroup> buildGroups()
    {
        List<CreditGroup> groups = new ArrayList<>();

        groups.add(new CreditGroup("THIS FORK")
                .add("R3VALATiON — Artemis DS Personal Test",
                        "Maintainer of this experimental fork: native DualSense audio and haptics bridge, PSN Remote Play integration, performance work and the Android UI.",
                        "https://github.com/R3VALATiON/Artemis-Extended-Native-Wireless-DualSense-Features")
                .add("ClassicOldSong — Artemis Android",
                        "Upstream Extended Android client this fork is built on. GPL-3.0.",
                        "https://github.com/ClassicOldSong/moonlight-android")
                .add("Moonlight — Moonlight Android & moonlight-common-c",
                        "The Moonlight contributors who built the low-latency game-streaming client and common streaming core used by Artemis.",
                        "https://github.com/moonlight-stream")
                .add("Taveszfito — Apollo Extended & Moonlight Extended",
                        "Host and Windows client whose DualSense features this project is paired with and learns from.",
                        "https://github.com/Taveszfito/Apollo-Extended")
                .add("LizardByte — Sunshine",
                        "Open-source game-streaming host compatible with this client. GPL-3.0.",
                        "https://github.com/LizardByte/Sunshine"));

        groups.add(new CreditGroup("CONTROLLER & HAPTICS REFERENCES")
                .add("Idkiamaguy645 — CloudPad DualSense Wireless",
                        "Android wireless DualSense HID reference (published by TechAntohere). Credit also to the CloudPad contributors.",
                        "https://github.com/TechAntohere/CloudPad-Android-Dualsense-Wireless")
                .add("SundayMoments — DS5_Bridge",
                        "Companion bulk protocol reference for the wired DS5_Bridge / Pico-style adapters.",
                        "https://github.com/SundayMoments/DS5_Bridge"));

        groups.add(new CreditGroup("PLAYSTATION REMOTE PLAY")
                .add("Chiaki-NG contributors — libchiaki",
                        "Open-source Remote Play core (chiaki-ng, the next generation of Chiaki by thestr4ng3r) used for sessions, PSN hole-punching and media decoding. License: AGPL-3.0-only with the OpenSSL exception.",
                        "https://github.com/chiaki-ng/chiaki-ng")
                .add("SalamiTheMan — Chiaki-NG Android",
                        "Android port and tuning that our Remote Play flow and PSN sign-in are adapted from. License: AGPL-3.0-only with the OpenSSL exception.",
                        "https://github.com/SalamiTheMan/chiaki-ng-android-extended")
                .add("Sony Interactive Entertainment",
                        "PlayStation Network OAuth2 endpoints and the Remote Play console registration flow. PlayStation, PS4 and PS5 are trademarks of Sony Interactive Entertainment Inc.",
                        ""));

        groups.add(new CreditGroup("OPEN-SOURCE LIBRARIES")
                .add("AndroidX & Material Components for Android",
                        "Google and the Android open-source community. Apache-2.0.",
                        "https://github.com/material-components/material-components-android")
                .add("OpenSSL",
                        "TLS and cryptography. The OpenSSL Project / OpenSSL Software Foundation. Apache-2.0.",
                        "https://github.com/openssl/openssl")
                .add("Opus",
                        "Audio codec by the Xiph.Org Foundation and contributors. BSD-3-Clause.",
                        "https://github.com/xiph/opus")
                .add("libcurl",
                        "Transfer and WebSocket client by Daniel Stenberg and contributors. curl license.",
                        "https://github.com/curl/curl")
                .add("json-c",
                        "JSON parsing. Eric Haszlakiewicz and contributors. MIT.",
                        "https://github.com/json-c/json-c")
                .add("miniupnpc",
                        "UPnP and NAT-PMP port mapping. Thomas Bernard and contributors. BSD-3-Clause.",
                        "https://github.com/miniupnp/miniupnp")
                .add("nanopb",
                        "Protocol Buffers for embedded C by Petteri Aimonen. zlib.",
                        "https://github.com/nanopb/nanopb")
                .add("Jerasure & GF-Complete",
                        "Erasure coding libraries for Remote Play packet recovery. James S. Plank, Kevin M. Greenan and Ethan L. Miller. BSD-3-Clause.",
                        "https://github.com/tsuraan/Jerasure")
                .add("ENet",
                        "Reliable UDP networking library bundled with moonlight-common-c. Lee Salzman. MIT.",
                        "https://github.com/lsalzman/enet")
                .add("Reed-Solomon FEC",
                        "Forward error correction bundled with moonlight-common-c. Luigi Rizzo, Alain Knaff, Iwan Timmer and contributors. BSD-style licence.",
                        "")
                .add("Simple Icons",
                        "“Playstation” menu icon from simpleicons.org. CC0-1.0 (attribution appreciated, not required).",
                        "https://simpleicons.org/")
                .add("Google Material Design Icons",
                        "Quick Menu vector icons derived from Material Symbols / Material Design Icons. Google LLC. Apache-2.0.",
                        "https://github.com/google/material-design-icons"));

        return groups;
    }

    private LinearLayout.LayoutParams cardParams()
    {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        params.setMargins(0, 0, 0, dp(16));
        return params;
    }

    private LinearLayout buildGroupCard(CreditGroup group)
    {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(18), dp(16), dp(18), dp(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(colorSurfaceContainer);
        bg.setStroke(dp(1), colorOutlineVariant);
        bg.setCornerRadius(getResources().getDimensionPixelSize(R.dimen.m3_corner_card));
        card.setBackground(bg);

        TextView heading = new TextView(this);
        heading.setText(group.heading);
        heading.setTextSize(13);
        heading.setLetterSpacing(0.02f);
        heading.setTextColor(colorPrimary);
        heading.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        heading.setPadding(0, 0, 0, dp(4));
        card.addView(heading);

        for (int i = 0; i < group.credits.size(); i++)
        {
            card.addView(buildCreditRow(group.credits.get(i), i == group.credits.size() - 1));
        }

        return card;
    }

    private View buildCreditRow(Credit credit, boolean last)
    {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(8), dp(10), dp(8), dp(10));
        LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        rowParams.setMargins(-dp(8), 0, -dp(8), last ? 0 : dp(2));

        boolean hasUrl = credit.url != null && !credit.url.isEmpty();
        if (hasUrl)
        {
            TypedValue outValue = new TypedValue();
            getTheme().resolveAttribute(android.R.attr.selectableItemBackground, outValue, true);
            row.setBackgroundResource(outValue.resourceId);
            row.setClickable(true);
            row.setFocusable(true);
            row.setOnClickListener(v -> openUrl(credit.url));
        }

        TextView name = new TextView(this);
        name.setText(credit.name);
        name.setTextSize(15);
        name.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        name.setTextColor(hasUrl ? colorPrimary : colorOnSurface);
        name.setLineSpacing(dp(1), 1f);
        row.addView(name);

        TextView detail = new TextView(this);
        detail.setText(credit.detail);
        detail.setTextSize(13);
        detail.setTextColor(colorOnSurfaceVariant);
        detail.setLineSpacing(dp(2), 1f);
        detail.setPadding(0, dp(3), 0, 0);
        row.addView(detail);

        if (hasUrl)
        {
            TextView link = new TextView(this);
            link.setText(credit.url.replaceFirst("^https?://(www\\.)?", ""));
            link.setTextSize(12);
            link.setTextColor(colorOnSurfaceVariant);
            link.setPadding(0, dp(3), 0, 0);
            row.addView(link);
        }

        return row;
    }

    private void openUrl(String url)
    {
        try
        {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        }
        catch (ActivityNotFoundException e)
        {
            Toast.makeText(this, R.string.credits_no_browser, Toast.LENGTH_SHORT).show();
        }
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

    private int dp(int value)
    {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
