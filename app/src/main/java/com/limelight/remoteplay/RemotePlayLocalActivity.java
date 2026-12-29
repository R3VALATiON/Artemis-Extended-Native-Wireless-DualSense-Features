package com.limelight.remoteplay;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.wifi.WifiManager;
import android.net.wifi.WifiManager.MulticastLock;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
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

import com.google.android.material.button.MaterialButton;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.limelight.LimeLog;
import com.limelight.R;
import com.limelight.RemotePlayInternetActivity;
import com.limelight.discovery.DiscoveryService;
import com.limelight.nvstream.mdns.MdnsComputer;
import com.limelight.nvstream.mdns.MdnsDiscoveryListener;
import com.limelight.psn.PsnTokenProvider;
import com.limelight.utils.UiHelper;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Local Remote Play over LAN.
 *
 * Scans the local network for PS5 / PS4 Remote Play hosts using two complementary methods:
 * <ul>
 *   <li>UDP discovery (Chiaki-NG style): sends HTTP-like {@code SRCH * HTTP/1.1} probes to
 *       PS4 (port 987, protocol {@code 00020020}) and PS5 (port 9302, protocol {@code 00030010}),
 *       listening on an ephemeral local UDP port for {@code HTTP/1.1 200 Ok} / {@code 620 Server Standby}
 *       responses (as well as legacy {@code RES2}/{@code RES3} replies).</li>
 *   <li>Artemis mDNS discovery (JmDNS / NsdManager via {@link DiscoveryService}) for any
 *       Remote Play hosts advertising themselves via multicast DNS.</li>
 * </ul>
 *
 * Discovered hosts are shown in a list. Tapping a host displays an honest status dialog showing
 * host details and PSN token state while native Chiaki-NG Takion streaming is still being integrated.
 */
public class RemotePlayLocalActivity extends AppCompatActivity implements MdnsDiscoveryListener {

    private static final String TAG = "RemotePlayLocal";

    // ---- Chiaki-NG discovery constants ----
    /** UDP port used for PS4 Remote Play discovery probes (Chiaki-NG CHIAKI_DISCOVERY_PORT_PS4). */
    private static final int DISCOVERY_PORT_PS4 = 987;
    /** UDP port used for PS5 Remote Play discovery probes (Chiaki-NG CHIAKI_DISCOVERY_PORT_PS5). */
    private static final int DISCOVERY_PORT_PS5 = 9302;
    /** TCP port used for Remote Play registration / session setup (Chiaki-NG REGIST_PORT). */
    private static final int REGIST_PORT = 9295;
    /** Official PS4 SRCH discovery packet (Chiaki-NG discovery.c). */
    private static final byte[] PROBE_PS4 =
            ("SRCH * HTTP/1.1\ndevice-discovery-protocol-version:00020020\n")
                    .getBytes(StandardCharsets.US_ASCII);
    /** Official PS5 SRCH discovery packet (Chiaki-NG discovery.c). */
    private static final byte[] PROBE_PS5 =
            ("SRCH * HTTP/1.1\ndevice-discovery-protocol-version:00030010\n")
                    .getBytes(StandardCharsets.US_ASCII);
    /** Legacy response prefixes supported alongside HTTP/1.1 responses. */
    private static final String RESP_PS4 = "RES2";
    private static final String RESP_PS5 = "RES3";
    /** How long to wait for discovery responses (ms). */
    private static final int DISCOVERY_TIMEOUT_MS = 4000;

    // ---- Game launch extras (retained for future Chiaki-NG stream activity integration) ----
    /** Extra key passed to mark a Remote Play session. */
    public static final String EXTRA_REMOTE_PLAY = "com.limelight.remoteplay.REMOTE_PLAY";
    /** Extra key carrying the discovered host's display name. */
    public static final String EXTRA_RP_HOST_NAME = "com.limelight.remoteplay.HOST_NAME";
    /** Extra key carrying the discovered host's IP address. */
    public static final String EXTRA_RP_HOST_ADDRESS = "com.limelight.remoteplay.HOST_ADDRESS";
    /** Extra key carrying the discovered host's type ("PS4" / "PS5"). */
    public static final String EXTRA_RP_HOST_TYPE = "com.limelight.remoteplay.HOST_TYPE";

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private ScrollView scrollContainer;
    private LinearLayout contentContainer;
    private ListView hostsListView;
    private TextView emptyView;
    private TextView scanBadge;
    private TextView discoveryStatusView;
    private ProgressBar scanProgressBar;
    private MaterialButton rescanButton;
    private TextView psnStatusTitle;
    private TextView psnStatusSubtitle;
    private MaterialButton psnSignInButton;
    private ArrayAdapter<RemotePlayHost> hostsAdapter;
    /** Backing list owned directly by {@link #hostsAdapter} on the UI thread. */
    private final List<RemotePlayHost> adapterHosts = new ArrayList<>();
    /** Synchronized deduplication set keyed by host IP address. */
    private final Set<RemotePlayHost> discoveredHosts = new LinkedHashSet<>();
    private EditText manualHostEdit;
    private Button connectManualHost;
    private String psnAccessToken;
    private boolean scanningNow;

    private volatile DatagramSocket discoverySocket;
    private HandlerThread discoveryThread;
    private Handler discoveryHandler;
    private MulticastLock multicastLock;

    private DiscoveryService.DiscoveryBinder discoveryBinder;
    private boolean discoveryBound;
    private final ServiceConnection discoveryConnection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName className, IBinder binder) {
            discoveryBinder = (DiscoveryService.DiscoveryBinder) binder;
            discoveryBound = true;
            discoveryBinder.setListener(RemotePlayLocalActivity.this);
            discoveryBinder.startDiscovery(3000);
        }

        @Override
        public void onServiceDisconnected(ComponentName className) {
            discoveryBinder = null;
            discoveryBound = false;
        }
    };

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        UiHelper.setLocale(this);
        setContentView(R.layout.activity_remote_play_local);

        scrollContainer = findViewById(R.id.remoteplay_local_scroll);
        contentContainer = findViewById(R.id.remoteplay_local_content);
        hostsListView = findViewById(R.id.hosts_list);
        emptyView = findViewById(R.id.empty_view);
        scanBadge = findViewById(R.id.remoteplay_scan_badge);
        discoveryStatusView = findViewById(R.id.remoteplay_discovery_status);
        scanProgressBar = findViewById(R.id.remoteplay_scan_progress);
        rescanButton = findViewById(R.id.rescan_hosts_button);
        psnStatusTitle = findViewById(R.id.remoteplay_psn_status_title);
        psnStatusSubtitle = findViewById(R.id.remoteplay_psn_status_subtitle);
        psnSignInButton = findViewById(R.id.remoteplay_psn_signin_btn);

        ImageButton backButton = findViewById(R.id.remoteplay_local_back);
        if (backButton != null) {
            backButton.setOnClickListener(v -> finish());
        }

        applyWindowInsets();
        applyResponsiveContentWidth();

        // Bind ArrayAdapter directly to adapterHosts so UI updates immediately on add(),
        // rendering each console row as an expressive M3 nested card.
        hostsAdapter = new ArrayAdapter<RemotePlayHost>(this, 0, adapterHosts) {
            @NonNull
            @Override
            public View getView(int position, @Nullable View convertView, @NonNull ViewGroup parent) {
                return buildHostRowView(getItem(position), convertView);
            }
        };
        hostsListView.setAdapter(hostsAdapter);
        hostsListView.setEmptyView(emptyView);

        hostsListView.setOnItemClickListener((parent, view, position, id) -> {
            RemotePlayHost host = hostsAdapter.getItem(position);
            if (host != null) {
                launchStream(host);
            }
        });

        if (rescanButton != null) {
            rescanButton.setOnClickListener(v -> rescanLocalNetwork());
        }

        if (psnSignInButton != null) {
            psnSignInButton.setOnClickListener(v ->
                    startActivity(new Intent(this, RemotePlayInternetActivity.class)));
        }

        // Manual host entry backup (used when LAN discovery finds nothing).
        manualHostEdit = findViewById(R.id.manual_host_edit);
        connectManualHost = findViewById(R.id.connect_manual_host);
        connectManualHost.setOnClickListener(v -> handleManualConnect());
        manualHostEdit.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
                handleManualConnect();
                return true;
            }
            return false;
        });

        // Load any previously saved PSN access token (primary auth for both LAN and Internet).
        loadPsnAccessToken();
        updatePsnBanner();

        // Acquire a MulticastLock on API <= 33 so UDP discovery can send/receive on Wi-Fi.
        // CHANGE_WIFI_MULTICAST_STATE is maxSdkVersion=33, so API 34+ may throw SecurityException.
        if (Build.VERSION.SDK_INT <= 33) {
            WifiManager wifi = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wifi != null) {
                try {
                    multicastLock = wifi.createMulticastLock("remoteplay-discovery");
                    multicastLock.setReferenceCounted(false);
                } catch (SecurityException e) {
                    LimeLog.w(TAG, "MulticastLock unavailable; UDP discovery may be limited: " + e.getMessage());
                    multicastLock = null;
                }
            }
        }
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        applyResponsiveContentWidth();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // Reload PSN token in case the user just signed in via RemotePlayInternetActivity.
        loadPsnAccessToken();
        updatePsnBanner();
        if (multicastLock != null && !multicastLock.isHeld()) {
            try {
                multicastLock.acquire();
            } catch (SecurityException e) {
                LimeLog.w(TAG, "MulticastLock acquire failed: " + e.getMessage());
                multicastLock = null;
            }
        }
        startUdpDiscovery();
        bindService(new Intent(this, DiscoveryService.class), discoveryConnection,
                Context.BIND_AUTO_CREATE);
    }

    @Override
    protected void onPause() {
        super.onPause();
        stopUdpDiscovery();
        if (discoveryBound) {
            try {
                discoveryBinder.stopDiscovery();
            } catch (Exception ignored) {
            }
            try {
                unbindService(discoveryConnection);
            } catch (Exception ignored) {
            }
            discoveryBound = false;
        }
        if (multicastLock != null && multicastLock.isHeld()) {
            try {
                multicastLock.release();
            } catch (Exception ignored) {
            }
        }
    }

    private void handleManualConnect() {
        String addr = manualHostEdit.getText() != null
                ? manualHostEdit.getText().toString().trim()
                : "";
        if (addr.isEmpty()) {
            postToast(getString(R.string.remoteplay_manual_ip_empty));
            return;
        }
        // Validate host format without doing DNS resolution on the main thread.
        if (!isPlausibleHostOrIp(addr)) {
            postToast(getString(R.string.remoteplay_manual_ip_invalid));
            return;
        }
        RemotePlayHost manualHost = new RemotePlayHost("Manual (" + addr + ")", addr, "PlayStation (Manual)");
        addDiscoveredHost(manualHost);
        launchStream(manualHost);
    }

    private void rescanLocalNetwork() {
        synchronized (discoveredHosts) {
            discoveredHosts.clear();
        }
        adapterHosts.clear();
        hostsAdapter.notifyDataSetChanged();
        updateHostsListHeight();
        if (emptyView != null) {
            emptyView.setVisibility(View.VISIBLE);
            emptyView.setText("Scanning your local network for PlayStation consoles...");
        }
        startUdpDiscovery();
        if (discoveryBound && discoveryBinder != null) {
            try {
                discoveryBinder.stopDiscovery();
                discoveryBinder.startDiscovery(3000);
            } catch (Exception ignored) {
            }
        }
    }

    private void addDiscoveredHost(RemotePlayHost host) {
        boolean added;
        synchronized (discoveredHosts) {
            added = discoveredHosts.add(host);
        }
        if (added) {
            mainHandler.post(() -> {
                hostsAdapter.add(host);
                hostsAdapter.notifyDataSetChanged();
                updateHostsListHeight();
                updateScanIndicators(scanningNow);
            });
            LimeLog.i(TAG, "Discovered Remote Play host: " + host);
        }
    }

    /* ---------------------------------------------------------------- *
     * Material 3 Expressive UI helpers                                 *
     * ---------------------------------------------------------------- */

    private void applyWindowInsets() {
        if (scrollContainer == null) {
            return;
        }
        final int baseLeft = scrollContainer.getPaddingLeft();
        final int baseTop = scrollContainer.getPaddingTop();
        final int baseRight = scrollContainer.getPaddingRight();
        final int baseBottom = scrollContainer.getPaddingBottom();
        ViewCompat.setOnApplyWindowInsetsListener(scrollContainer, (view, windowInsets) -> {
            Insets bars = windowInsets.getInsets(
                    WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            view.setPadding(
                    baseLeft + bars.left,
                    baseTop + bars.top,
                    baseRight + bars.right,
                    baseBottom + bars.bottom);
            return windowInsets;
        });
        ViewCompat.requestApplyInsets(scrollContainer);
    }

    private void applyResponsiveContentWidth() {
        if (contentContainer == null) {
            return;
        }
        int maxWidth = getResources().getDimensionPixelSize(R.dimen.m3_max_content_width);
        int screenWidth = getResources().getDisplayMetrics().widthPixels;
        ViewGroup.LayoutParams lp = contentContainer.getLayoutParams();
        if (lp != null) {
            lp.width = screenWidth > maxWidth ? maxWidth : ViewGroup.LayoutParams.MATCH_PARENT;
            contentContainer.setLayoutParams(lp);
        }
    }

    private void updatePsnBanner() {
        if (psnStatusTitle == null || psnStatusSubtitle == null || psnSignInButton == null) {
            return;
        }
        boolean hasToken = psnAccessToken != null && !psnAccessToken.isEmpty();
        if (hasToken) {
            psnStatusTitle.setText("PSN account signed in");
            psnStatusTitle.setTextColor(ContextCompat.getColor(this, R.color.m3_success));
            psnStatusSubtitle.setText("Access token saved on this device for Remote Play.");
            psnSignInButton.setText("Manage PSN");
        } else {
            psnStatusTitle.setText("PlayStation Network");
            psnStatusTitle.setTextColor(themeColor(
                    com.google.android.material.R.attr.colorOnSurface, R.color.m3_on_surface));
            psnStatusSubtitle.setText("Sign in to store a PSN token for console registration.");
            psnSignInButton.setText(R.string.internet_remote_play_sign_in_psn);
        }
    }

    private void updateScanIndicators(boolean isScanning) {
        scanningNow = isScanning;
        int count = adapterHosts.size();
        if (scanProgressBar != null) {
            scanProgressBar.setVisibility(isScanning ? View.VISIBLE : View.GONE);
        }
        if (rescanButton != null) {
            rescanButton.setEnabled(!isScanning);
            rescanButton.setText(isScanning ? "Scanning..." : "Rescan");
        }
        if (scanBadge != null) {
            GradientDrawable badgeBg = new GradientDrawable();
            badgeBg.setCornerRadius(dp(999));
            if (isScanning) {
                scanBadge.setText("Scanning");
                badgeBg.setColor(themeColor(
                        com.google.android.material.R.attr.colorPrimaryContainer, R.color.m3_primary_container));
                scanBadge.setTextColor(themeColor(
                        com.google.android.material.R.attr.colorOnPrimaryContainer, R.color.m3_on_primary_container));
            } else if (count > 0) {
                scanBadge.setText(count == 1 ? "1 found" : count + " found");
                badgeBg.setColor(ContextCompat.getColor(this, R.color.m3_success_container));
                scanBadge.setTextColor(ContextCompat.getColor(this, R.color.m3_on_success_container));
            } else {
                scanBadge.setText("Idle");
                badgeBg.setColor(themeColor(
                        com.google.android.material.R.attr.colorSurfaceContainerHigh, R.color.m3_surface_container_high));
                badgeBg.setStroke(dp(1), themeColor(
                        com.google.android.material.R.attr.colorOutlineVariant, R.color.m3_outline_variant));
                scanBadge.setTextColor(themeColor(
                        com.google.android.material.R.attr.colorOnSurfaceVariant, R.color.m3_on_surface_variant));
            }
            scanBadge.setBackground(badgeBg);
        }
        if (discoveryStatusView != null) {
            if (isScanning) {
                discoveryStatusView.setText("Looking for PS5 and PS4 consoles on your Wi-Fi network");
            } else if (count > 0) {
                discoveryStatusView.setText("Tap a console to view connection details and status");
            } else {
                discoveryStatusView.setText("No consoles replied yet. Enable Remote Play on your console or enter its IP below.");
            }
        }
    }

    private void updateHostsListHeight() {
        if (hostsListView == null) {
            return;
        }
        int count = adapterHosts.size();
        if (count <= 0) {
            return;
        }
        int visibleRows = Math.min(count, 4);
        int rowHeightPx = dp(76);
        int dividerPx = dp(8) * Math.max(0, visibleRows - 1);
        ViewGroup.LayoutParams lp = hostsListView.getLayoutParams();
        if (lp != null) {
            lp.height = (visibleRows * rowHeightPx) + dividerPx;
            hostsListView.setLayoutParams(lp);
        }
    }

    private View buildHostRowView(@Nullable RemotePlayHost host, @Nullable View convertView) {
        HostRowHolder holder;
        View row = convertView;
        if (row == null) {
            LinearLayout container = new LinearLayout(this);
            container.setOrientation(LinearLayout.HORIZONTAL);
            container.setGravity(Gravity.CENTER_VERTICAL);
            container.setMinimumHeight(dp(68));
            container.setPadding(dp(14), dp(12), dp(14), dp(12));

            GradientDrawable shape = new GradientDrawable();
            shape.setColor(themeColor(
                    com.google.android.material.R.attr.colorSurfaceContainerLow, R.color.m3_surface_container_low));
            shape.setStroke(dp(1), themeColor(
                    com.google.android.material.R.attr.colorOutlineVariant, R.color.m3_outline_variant));
            shape.setCornerRadius(getResources().getDimensionPixelSize(R.dimen.m3_corner_card_nested));

            GradientDrawable mask = new GradientDrawable();
            mask.setColor(0xFFFFFFFF);
            mask.setCornerRadius(getResources().getDimensionPixelSize(R.dimen.m3_corner_card_nested));
            int ripple = themeColor(
                    androidx.appcompat.R.attr.colorControlHighlight, R.color.m3_ripple_dark);
            container.setBackground(new RippleDrawable(ColorStateList.valueOf(ripple), shape, mask));

            // Leading circular tonal icon container.
            ImageView icon = new ImageView(this);
            icon.setImageResource(R.drawable.ic_remote_play);
            icon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            icon.setPadding(dp(9), dp(9), dp(9), dp(9));
            icon.setColorFilter(themeColor(
                    com.google.android.material.R.attr.colorOnSecondaryContainer, R.color.m3_on_secondary_container));
            GradientDrawable iconBg = new GradientDrawable();
            iconBg.setShape(GradientDrawable.OVAL);
            iconBg.setColor(themeColor(
                    com.google.android.material.R.attr.colorSecondaryContainer, R.color.m3_secondary_container));
            icon.setBackground(iconBg);
            LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(dp(42), dp(42));
            iconParams.setMarginEnd(dp(12));
            container.addView(icon, iconParams);

            // Title + monospace IP address.
            LinearLayout textCol = new LinearLayout(this);
            textCol.setOrientation(LinearLayout.VERTICAL);

            TextView nameView = new TextView(this);
            nameView.setTextSize(15);
            nameView.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            nameView.setTextColor(themeColor(
                    com.google.android.material.R.attr.colorOnSurface, R.color.m3_on_surface));
            nameView.setSingleLine(true);
            nameView.setEllipsize(TextUtils.TruncateAt.END);
            textCol.addView(nameView);

            TextView addressView = new TextView(this);
            addressView.setTextSize(12);
            addressView.setTypeface(Typeface.MONOSPACE);
            addressView.setTextColor(themeColor(
                    com.google.android.material.R.attr.colorOnSurfaceVariant, R.color.m3_on_surface_variant));
            addressView.setPadding(0, dp(2), 0, 0);
            addressView.setSingleLine(true);
            addressView.setEllipsize(TextUtils.TruncateAt.END);
            textCol.addView(addressView);

            LinearLayout.LayoutParams textColParams = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            textColParams.setMarginEnd(dp(8));
            container.addView(textCol, textColParams);

            // Trailing type / state pill badge.
            TextView typePill = new TextView(this);
            typePill.setTextSize(11);
            typePill.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            typePill.setGravity(Gravity.CENTER);
            typePill.setPadding(dp(10), dp(4), dp(10), dp(4));
            typePill.setSingleLine(true);
            container.addView(typePill, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT));

            holder = new HostRowHolder(nameView, addressView, typePill);
            container.setTag(holder);
            row = container;
        } else {
            holder = (HostRowHolder) row.getTag();
        }

        if (host != null && holder != null) {
            holder.nameView.setText(host.name);
            holder.addressView.setText(host.address);
            holder.typePill.setText(host.type);

            GradientDrawable pillBg = new GradientDrawable();
            pillBg.setCornerRadius(dp(999));
            boolean isReady = host.type != null && host.type.contains("Ready");
            if (isReady) {
                pillBg.setColor(ContextCompat.getColor(this, R.color.m3_success_container));
                holder.typePill.setTextColor(ContextCompat.getColor(this, R.color.m3_on_success_container));
            } else {
                pillBg.setColor(themeColor(
                        com.google.android.material.R.attr.colorSurfaceContainerHigh, R.color.m3_surface_container_high));
                holder.typePill.setTextColor(themeColor(
                        com.google.android.material.R.attr.colorOnSurfaceVariant, R.color.m3_on_surface_variant));
            }
            holder.typePill.setBackground(pillBg);
        }
        return row;
    }

    private int themeColor(int attrRes, int fallbackColorRes) {
        return MaterialColors.getColor(this, attrRes, ContextCompat.getColor(this, fallbackColorRes));
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private static final class HostRowHolder {
        final TextView nameView;
        final TextView addressView;
        final TextView typePill;

        HostRowHolder(TextView nameView, TextView addressView, TextView typePill) {
            this.nameView = nameView;
            this.addressView = addressView;
            this.typePill = typePill;
        }
    }

    /* ---------------------------------------------------------------- *
     * UDP discovery (Chiaki-NG style, PS4 port 987 / PS5 port 9302)    *
     * ---------------------------------------------------------------- */

    private void startUdpDiscovery() {
        stopUdpDiscovery();
        mainHandler.post(() -> updateScanIndicators(true));
        discoveryThread = new HandlerThread("remoteplay-discovery");
        discoveryThread.start();
        discoveryHandler = new Handler(discoveryThread.getLooper());
        discoveryHandler.post(this::runUdpDiscovery);
    }

    private void stopUdpDiscovery() {
        if (discoveryHandler != null) {
            discoveryHandler.removeCallbacksAndMessages(null);
        }
        closeDiscoverySocket();
        if (discoveryThread != null) {
            discoveryThread.quitSafely();
            discoveryThread = null;
        }
        discoveryHandler = null;
    }

    private void runUdpDiscovery() {
        closeDiscoverySocket();
        DatagramSocket socket;
        try {
            // Bind to an ephemeral unprivileged port (port 0) — Android non-root apps cannot
            // bind privileged port 987 (EACCES), and PlayStation consoles reply directly to
            // the probe packet's UDP source port.
            socket = new DatagramSocket(null);
            socket.setReuseAddress(true);
            socket.setBroadcast(true);
            socket.bind(new InetSocketAddress(0));
            socket.setSoTimeout(500);
            discoverySocket = socket;
        } catch (SocketException e) {
            LimeLog.e(TAG, "Failed to open discovery socket", e);
            postToast("Discovery socket unavailable: " + e.getMessage());
            mainHandler.post(() -> updateScanIndicators(false));
            return;
        }

        // Build list of broadcast addresses for all IPv4 interfaces.
        List<InetAddress> broadcastAddrs = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface iface = ifaces.nextElement();
                if (!iface.isUp() || iface.isLoopback()) {
                    continue;
                }
                List<java.net.InterfaceAddress> iaList = iface.getInterfaceAddresses();
                for (java.net.InterfaceAddress ia : iaList) {
                    InetAddress bcast = ia.getBroadcast();
                    if (bcast instanceof Inet4Address) {
                        broadcastAddrs.add(bcast);
                    }
                }
            }
        } catch (SocketException e) {
            LimeLog.e(TAG, "Failed to enumerate interfaces", e);
        }

        // Fallback to limited broadcast if no interface broadcast address was found.
        if (broadcastAddrs.isEmpty()) {
            try {
                broadcastAddrs.add(InetAddress.getByName("255.255.255.255"));
            } catch (Exception ignored) {
            }
        }

        long deadline = System.currentTimeMillis() + DISCOVERY_TIMEOUT_MS;
        while (System.currentTimeMillis() < deadline && discoverySocket == socket && !socket.isClosed()) {
            for (InetAddress bcast : broadcastAddrs) {
                sendProbe(socket, PROBE_PS4, bcast, DISCOVERY_PORT_PS4);
                sendProbe(socket, PROBE_PS5, bcast, DISCOVERY_PORT_PS5);
            }

            byte[] buf = new byte[1024];
            DatagramPacket packet = new DatagramPacket(buf, buf.length);
            try {
                socket.receive(packet);
            } catch (IOException e) {
                continue;
            }

            int len = packet.getLength();
            if (len < 4) {
                continue;
            }

            String resp = new String(buf, 0, len, StandardCharsets.UTF_8);
            InetAddress addr = packet.getAddress();
            if (addr == null) {
                continue;
            }

            RemotePlayHost host = parseDiscoveryResponse(resp, addr.getHostAddress());
            if (host != null) {
                addDiscoveredHost(host);
            }
        }

        if (discoverySocket == socket) {
            closeDiscoverySocket();
        }
        mainHandler.post(() -> {
            updateScanIndicators(false);
            boolean empty;
            synchronized (discoveredHosts) {
                empty = discoveredHosts.isEmpty();
            }
            if (empty) {
                emptyView.setVisibility(View.VISIBLE);
                emptyView.setText(getString(R.string.remoteplay_no_hosts_found));
            }
        });
    }

    @Nullable
    private RemotePlayHost parseDiscoveryResponse(String resp, String ipAddress) {
        // Parse Chiaki-NG HTTP/1.1 discovery response headers if present.
        if (resp.startsWith("HTTP/1.1")) {
            String hostName = null;
            String hostType = null;
            String protoVersion = null;
            String state = resp.contains("620") ? "Standby" : "Ready";
            String[] lines = resp.split("\\r?\\n");
            for (int i = 1; i < lines.length; i++) {
                int colon = lines[i].indexOf(':');
                if (colon <= 0) continue;
                String key = lines[i].substring(0, colon).trim().toLowerCase(Locale.US);
                String val = lines[i].substring(colon + 1).trim();
                if ("host-name".equals(key) && !val.isEmpty()) {
                    hostName = val;
                } else if ("host-type".equals(key) && !val.isEmpty()) {
                    hostType = val;
                } else if ("device-discovery-protocol-version".equals(key)) {
                    protoVersion = val;
                }
            }
            if (hostType == null) {
                hostType = "00030010".equals(protoVersion) ? "PS5" : "PS4";
            }
            if (hostName == null || hostName.isEmpty()) {
                hostName = hostType + " (" + ipAddress + ")";
            }
            return new RemotePlayHost(hostName, ipAddress, hostType + " · " + state);
        }

        // Legacy RES2 / RES3 fallback.
        String hostType;
        if (resp.startsWith(RESP_PS4)) {
            hostType = "PS4";
        } else if (resp.startsWith(RESP_PS5)) {
            hostType = "PS5";
        } else {
            hostType = "Remote Play";
        }
        String hostName = resp.length() > 4 ? resp.substring(4).trim() : ipAddress;
        if (hostName.isEmpty()) {
            hostName = ipAddress;
        }
        return new RemotePlayHost(hostName, ipAddress, hostType);
    }

    private void sendProbe(DatagramSocket socket, byte[] probe, InetAddress bcast, int port) {
        try {
            DatagramPacket p = new DatagramPacket(probe, probe.length, bcast, port);
            socket.send(p);
        } catch (IOException e) {
            LimeLog.v(TAG, "Probe send failed on port " + port);
        }
    }

    private void closeDiscoverySocket() {
        DatagramSocket socket = discoverySocket;
        discoverySocket = null;
        if (socket != null) {
            try {
                socket.close();
            } catch (Exception ignored) {
            }
        }
    }

    /* ---------------------------------------------------------------- *
     * mDNS discovery (Artemis DiscoveryService)                       *
     * ---------------------------------------------------------------- */

    @Override
    public void notifyComputerAdded(MdnsComputer computer) {
        if (computer == null || computer.getLocalAddress() == null) {
            return;
        }
        String addr = computer.getLocalAddress().getHostAddress();
        if (addr == null || addr.isEmpty()) {
            return;
        }
        RemotePlayHost host = new RemotePlayHost(computer.getName(), addr, "mDNS Host");
        addDiscoveredHost(host);
    }

    @Override
    public void notifyDiscoveryFailure(Exception e) {
        LimeLog.e(TAG, "mDNS discovery failure", e);
    }

    /* ---------------------------------------------------------------- *
     * Host selection / Honest Remote Play transport status             *
     * ---------------------------------------------------------------- */

    private void launchStream(RemotePlayHost host) {
        // Refresh cached token status before showing details.
        loadPsnAccessToken();
        boolean hasToken = psnAccessToken != null && !psnAccessToken.isEmpty();

        String details = "Console: " + host.name + "\n"
                + "Type: " + host.type + "\n"
                + "IP Address: " + host.address + "\n"
                + "Registration Port: " + REGIST_PORT + "\n"
                + "PSN Auth Token: " + (hasToken ? "Signed in (token stored)" : "Not signed in") + "\n\n"
                + "LAN console discovery and PSN OAuth sign-in are active, but native Chiaki-NG "
                + "Takion streaming is still in progress. Artemis's Moonlight stream activity speaks "
                + "Sunshine/Moonlight RTSP rather than PlayStation Takion, so launching a stream "
                + "to this console is paused until native Chiaki-NG transport is wired in.";

        MaterialAlertDialogBuilder dialog = new MaterialAlertDialogBuilder(this)
                .setTitle("PlayStation Remote Play (WIP)")
                .setMessage(details)
                .setPositiveButton(android.R.string.ok, null);

        if (!hasToken) {
            dialog.setNeutralButton("Sign in to PSN", (d, which) ->
                    startActivity(new Intent(this, RemotePlayInternetActivity.class)));
        }

        dialog.show();
    }

    private static boolean isPlausibleHostOrIp(String input) {
        if (input == null || input.isEmpty() || input.length() > 253) {
            return false;
        }
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z')
                    || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9')
                    || c == '.' || c == '-' || c == ':';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    private void postToast(String msg) {
        mainHandler.post(() ->
                Toast.makeText(RemotePlayLocalActivity.this, msg, Toast.LENGTH_SHORT).show());
    }

    /** Load any previously saved PSN access token via the shared API-21-safe store. */
    private void loadPsnAccessToken() {
        try {
            SharedPreferences prefs = PsnTokenProvider.openPrefsSafely(this);
            psnAccessToken = prefs.getString(PsnTokenProvider.KEY_ACCESS_TOKEN, null);
        } catch (Exception e) {
            LimeLog.w(TAG, "Could not read saved PSN access token: " + e.getMessage());
            psnAccessToken = null;
        }
    }

    /** Simple data class for a discovered Remote Play host. */
    public static class RemotePlayHost {
        public final String name;
        public final String address;
        public final String type;

        public RemotePlayHost(String name, String address, String type) {
            this.name = name;
            this.address = address;
            this.type = type;
        }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof RemotePlayHost)) {
                return false;
            }
            RemotePlayHost that = (RemotePlayHost) o;
            return address.equals(that.address);
        }

        @Override
        public int hashCode() {
            return address.hashCode();
        }

        @Override
        public String toString() {
            return name + " (" + type + ") - " + address;
        }
    }
}
