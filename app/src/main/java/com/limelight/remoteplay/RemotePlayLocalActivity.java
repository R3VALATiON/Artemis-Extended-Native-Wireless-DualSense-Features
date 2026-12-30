package com.limelight.remoteplay;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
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
import android.text.InputFilter;
import android.text.InputType;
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
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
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
import com.limelight.psn.PsnLoginActivity;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Local Remote Play over LAN.
 *
 * <p>Combines persisted registered consoles ({@link RegisteredConsoleStore}) with live LAN
 * discovery:
 * <ul>
 *   <li>UDP discovery (Chiaki-NG style): sends HTTP-like {@code SRCH * HTTP/1.1} probes to
 *       PS4 (port 987, protocol {@code 00020020}) and PS5 (port 9302, protocol {@code 00030010}),
 *       listening on an ephemeral local UDP port (port 0) for {@code HTTP/1.1 200 Ok} /
 *       {@code 620 Server Standby} responses (and legacy {@code RES2}/{@code RES3} replies).</li>
 *   <li>Artemis mDNS discovery (JmDNS / NsdManager via {@link DiscoveryService}).</li>
 * </ul>
 *
 * <p>Tapping an unregistered console (or entering a manual IP) opens the real local 8-digit PIN
 * registration dialog backed by {@link LocalRegistClient}. Tapping an already-registered console
 * shows saved pairing details with Re-register and Forget actions.
 */
public class RemotePlayLocalActivity extends AppCompatActivity implements MdnsDiscoveryListener {

    private static final String TAG = "RemotePlayLocal";
    private static final int REQ_PSN_LOGIN = 4101;

    // ---- Chiaki-NG discovery constants ----
    /** UDP port used for PS4 Remote Play discovery probes (Chiaki-NG CHIAKI_DISCOVERY_PORT_PS4). */
    private static final int DISCOVERY_PORT_PS4 = 987;
    /** UDP port used for PS5 Remote Play discovery probes (Chiaki-NG CHIAKI_DISCOVERY_PORT_PS5). */
    private static final int DISCOVERY_PORT_PS5 = 9302;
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
    private PsnTokenProvider tokenProvider;
    private RegisteredConsoleStore consoleStore;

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
    /** Synchronized live-discovered hosts keyed by normalized address. */
    private final Map<String, RemotePlayHost> liveDiscoveredHosts = new LinkedHashMap<>();
    private EditText manualHostEdit;
    private Button connectManualHost;
    private boolean scanningNow;

    /** Active registration dialog views so PSN sign-in result can auto-fill Account ID. */
    @Nullable private EditText activeRegAccountIdInput;
    @Nullable private TextView activeRegAccountHelper;
    @Nullable private MaterialButton activeRegSignInBtn;

    private volatile DatagramSocket discoverySocket;
    private HandlerThread discoveryThread;
    private Handler discoveryHandler;
    private MulticastLock multicastLock;

    private DiscoveryService.DiscoveryBinder discoveryBinder;
    // Set from the return value of bindService() so onPause()/onDestroy() release
    // the binding even when onServiceConnected() has not delivered a binder yet.
    private boolean discoveryBound;
    private boolean destroyed;
    private final ServiceConnection discoveryConnection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName className, IBinder binder) {
            if (destroyed || !discoveryBound) {
                return;
            }
            discoveryBinder = (DiscoveryService.DiscoveryBinder) binder;
            discoveryBinder.setListener(RemotePlayLocalActivity.this);
            discoveryBinder.startDiscovery(3000);
        }

        @Override
        public void onServiceDisconnected(ComponentName className) {
            discoveryBinder = null;
        }
    };

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        UiHelper.setLocale(this);
        setContentView(R.layout.activity_remote_play_local);

        try {
            tokenProvider = new PsnTokenProvider(this);
        } catch (Exception e) {
            LimeLog.w(TAG, "Failed to initialize PsnTokenProvider: " + e.getMessage());
        }
        try {
            consoleStore = new RegisteredConsoleStore(this);
        } catch (Exception e) {
            LimeLog.w(TAG, "Failed to initialize RegisteredConsoleStore: " + e.getMessage());
        }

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
                onConsoleSelected(host);
            }
        });

        if (rescanButton != null) {
            rescanButton.setOnClickListener(v -> rescanLocalNetwork());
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

        updatePsnBanner();
        rebuildHostList();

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
        updateHostsListHeight();
    }

    @Override
    protected void onResume() {
        super.onResume();
        updatePsnBanner();
        rebuildHostList();
        if (multicastLock != null && !multicastLock.isHeld()) {
            try {
                multicastLock.acquire();
            } catch (SecurityException e) {
                LimeLog.w(TAG, "MulticastLock acquire failed: " + e.getMessage());
                multicastLock = null;
            }
        }
        startUdpDiscovery();
        discoveryBound = bindService(new Intent(this, DiscoveryService.class), discoveryConnection,
                Context.BIND_AUTO_CREATE);
    }

    @Override
    protected void onPause() {
        super.onPause();
        stopUdpDiscovery();
        if (discoveryBound) {
            if (discoveryBinder != null) {
                try {
                    discoveryBinder.stopDiscovery();
                } catch (Exception ignored) {
                }
            }
            try {
                unbindService(discoveryConnection);
            } catch (Exception ignored) {
            }
            discoveryBound = false;
            discoveryBinder = null;
        }
        if (multicastLock != null && multicastLock.isHeld()) {
            try {
                multicastLock.release();
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        if (discoveryBound) {
            try {
                unbindService(discoveryConnection);
            } catch (Exception ignored) {
            }
            discoveryBound = false;
            discoveryBinder = null;
        }
        super.onDestroy();
    }

    @Override
    @SuppressWarnings("deprecation")
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PSN_LOGIN && resultCode == RESULT_OK) {
            updatePsnBanner();
            String accountId = data != null
                    ? data.getStringExtra(PsnLoginActivity.EXTRA_ACCOUNT_ID_B64)
                    : null;
            if (TextUtils.isEmpty(accountId) && tokenProvider != null) {
                accountId = tokenProvider.getCachedAccountIdBase64();
            }
            if (activeRegAccountIdInput != null && !TextUtils.isEmpty(accountId)) {
                activeRegAccountIdInput.setText(accountId);
                if (activeRegAccountHelper != null) {
                    activeRegAccountHelper.setText(R.string.remoteplay_register_account_id_ready);
                    activeRegAccountHelper.setTextColor(ContextCompat.getColor(this, R.color.m3_success));
                    activeRegAccountHelper.setVisibility(View.VISIBLE);
                }
                if (activeRegSignInBtn != null) {
                    activeRegSignInBtn.setVisibility(View.GONE);
                }
            }
            postToast(getString(R.string.remoteplay_psn_banner_signed_in));
        }
    }

    @SuppressWarnings("deprecation")
    private void launchPsnLogin() {
        startActivityForResult(new Intent(this, PsnLoginActivity.class), REQ_PSN_LOGIN);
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
        RegisteredConsoleStore.RegisteredConsole existing = findRegistered(addr, null, null);
        if (existing != null) {
            RemotePlayHost existingHost = mergeSavedAndLive(existing, getLiveHostByAddress(addr));
            showRegisteredConsoleDetailsDialog(existingHost, existing);
            return;
        }
        RemotePlayHost manualHost = new RemotePlayHost(
                "PlayStation (" + addr + ")", addr, "PS5 · Manual", null, false);
        showRegisterConsoleDialog(manualHost, null);
    }

    private void rescanLocalNetwork() {
        synchronized (liveDiscoveredHosts) {
            liveDiscoveredHosts.clear();
        }
        rebuildHostList();
        if (adapterHosts.isEmpty() && emptyView != null) {
            emptyView.setVisibility(View.VISIBLE);
            emptyView.setText(R.string.remoteplay_local_scanning_empty);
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
        if (host == null || TextUtils.isEmpty(host.address)) {
            return;
        }
        boolean changed;
        synchronized (liveDiscoveredHosts) {
            RemotePlayHost prev = liveDiscoveredHosts.get(host.address);
            if (prev == null || shouldReplaceLiveHost(prev, host)) {
                liveDiscoveredHosts.put(host.address, host);
                changed = true;
            } else {
                changed = false;
            }
        }
        if (changed) {
            mainHandler.post(this::rebuildHostList);
            LimeLog.i(TAG, "Discovered Remote Play host: " + host);
        }
    }

    private static boolean shouldReplaceLiveHost(RemotePlayHost prev, RemotePlayHost next) {
        // Prefer richer UDP HTTP/1.1 discoveries (with Ready/Standby or PS5/PS4 type) over generic mDNS rows.
        boolean prevGeneric = prev.type == null || prev.type.contains("mDNS") || prev.type.contains("Manual");
        boolean nextRich = next.type != null && (next.type.contains("PS5") || next.type.contains("PS4"));
        if (prevGeneric && nextRich) {
            return true;
        }
        return !TextUtils.equals(prev.type, next.type) || !TextUtils.equals(prev.name, next.name);
    }

    @Nullable
    private RemotePlayHost getLiveHostByAddress(@Nullable String address) {
        if (TextUtils.isEmpty(address)) {
            return null;
        }
        synchronized (liveDiscoveredHosts) {
            return liveDiscoveredHosts.get(address);
        }
    }

    @Nullable
    private RegisteredConsoleStore.RegisteredConsole findRegistered(@Nullable String address,
                                                                    @Nullable String mac,
                                                                    @Nullable String name) {
        if (consoleStore == null) {
            return null;
        }
        try {
            if (!TextUtils.isEmpty(mac)) {
                RegisteredConsoleStore.RegisteredConsole byMac = consoleStore.findByMac(mac);
                if (byMac != null) {
                    return byMac;
                }
            }
            if (!TextUtils.isEmpty(address)) {
                RegisteredConsoleStore.RegisteredConsole byAddr = consoleStore.findByAddress(address);
                if (byAddr != null) {
                    return byAddr;
                }
            }
            if (!TextUtils.isEmpty(name)) {
                return consoleStore.findByNickname(name);
            }
        } catch (Exception e) {
            LimeLog.w(TAG, "Failed to query RegisteredConsoleStore: " + e.getMessage());
        }
        return null;
    }

    /**
     * Merges persisted consoles from {@link RegisteredConsoleStore} with live UDP/mDNS discoveries,
     * deduplicating by IP address or normalized MAC while preserving live Ready/Standby state.
     */
    private void rebuildHostList() {
        List<RegisteredConsoleStore.RegisteredConsole> savedConsoles = new ArrayList<>();
        if (consoleStore != null) {
            try {
                List<RegisteredConsoleStore.RegisteredConsole> all = consoleStore.getAll();
                if (all != null) {
                    savedConsoles.addAll(all);
                }
            } catch (Exception e) {
                LimeLog.w(TAG, "Failed to load saved consoles: " + e.getMessage());
            }
        }

        List<RemotePlayHost> liveSnapshot;
        synchronized (liveDiscoveredHosts) {
            liveSnapshot = new ArrayList<>(liveDiscoveredHosts.values());
        }

        Map<String, RemotePlayHost> liveByAddr = new LinkedHashMap<>();
        Map<String, RemotePlayHost> liveByMac = new LinkedHashMap<>();
        Map<String, RemotePlayHost> liveByName = new LinkedHashMap<>();
        for (RemotePlayHost live : liveSnapshot) {
            if (!TextUtils.isEmpty(live.address)) {
                liveByAddr.put(live.address.trim().toLowerCase(Locale.US), live);
            }
            String normMac = normalizeMac(live.mac);
            if (!TextUtils.isEmpty(normMac)) {
                liveByMac.put(normMac, live);
            }
            String normName = PlayStationLanDiscovery.normalizeName(live.name);
            if (!normName.isEmpty()) {
                liveByName.put(normName, live);
            }
        }

        List<RemotePlayHost> merged = new ArrayList<>();
        Map<String, Boolean> consumedAddrs = new LinkedHashMap<>();
        Map<String, Boolean> consumedMacs = new LinkedHashMap<>();

        // 1. Saved registered consoles first (enriched with live state if discovered on LAN).
        for (RegisteredConsoleStore.RegisteredConsole saved : savedConsoles) {
            if (saved == null) {
                continue;
            }
            String normAddr = saved.hostAddress != null ? saved.hostAddress.trim().toLowerCase(Locale.US) : "";
            String normMac = normalizeMac(saved.serverMac);
            String normName = PlayStationLanDiscovery.normalizeName(saved.nickname);
            RemotePlayHost live = !TextUtils.isEmpty(normMac) ? liveByMac.get(normMac) : null;
            if (live == null && !TextUtils.isEmpty(normAddr)) {
                live = liveByAddr.get(normAddr);
            }
            if (live == null && !normName.isEmpty()) {
                live = liveByName.get(normName);
            }

            RemotePlayHost item = mergeSavedAndLive(saved, live);
            merged.add(item);

            if (!TextUtils.isEmpty(normAddr)) {
                consumedAddrs.put(normAddr, Boolean.TRUE);
            }
            if (!TextUtils.isEmpty(normMac)) {
                consumedMacs.put(normMac, Boolean.TRUE);
            }
            if (live != null) {
                if (!TextUtils.isEmpty(live.address)) {
                    consumedAddrs.put(live.address.trim().toLowerCase(Locale.US), Boolean.TRUE);
                }
                String liveNormMac = normalizeMac(live.mac);
                if (!TextUtils.isEmpty(liveNormMac)) {
                    consumedMacs.put(liveNormMac, Boolean.TRUE);
                }
            }
        }

        // 2. Remaining unregistered live-discovered consoles.
        for (RemotePlayHost live : liveSnapshot) {
            String normAddr = live.address != null ? live.address.trim().toLowerCase(Locale.US) : "";
            String normMac = normalizeMac(live.mac);
            if ((!TextUtils.isEmpty(normAddr) && consumedAddrs.containsKey(normAddr))
                    || (!TextUtils.isEmpty(normMac) && consumedMacs.containsKey(normMac))) {
                continue;
            }
            merged.add(live);
        }

        adapterHosts.clear();
        adapterHosts.addAll(merged);
        hostsAdapter.notifyDataSetChanged();
        updateHostsListHeight();
        updateScanIndicators(scanningNow);

        if (emptyView != null) {
            if (adapterHosts.isEmpty()) {
                emptyView.setVisibility(View.VISIBLE);
                emptyView.setText(scanningNow
                        ? R.string.remoteplay_local_scanning_empty
                        : R.string.remoteplay_no_hosts_found);
            } else {
                emptyView.setVisibility(View.GONE);
            }
        }
    }

    private RemotePlayHost mergeSavedAndLive(
            @NonNull RegisteredConsoleStore.RegisteredConsole saved,
            @Nullable RemotePlayHost live) {
        String name = !TextUtils.isEmpty(saved.nickname)
                ? saved.nickname
                : (live != null && !TextUtils.isEmpty(live.name) ? live.name : saved.hostAddress);
        String address = live != null && !TextUtils.isEmpty(live.address)
                ? live.address
                : (saved.hostAddress != null ? saved.hostAddress : "");
        String mac = !TextUtils.isEmpty(saved.serverMac)
                ? saved.serverMac
                : (live != null ? live.mac : null);
        String baseType = saved.isPs5() ? "PS5" : "PS4";
        String typeBadge;
        if (live != null && !TextUtils.isEmpty(live.type) && live.type.contains("·")) {
            typeBadge = live.type;
        } else {
            typeBadge = baseType + " · " + getString(R.string.remoteplay_pill_saved);
        }
        return new RemotePlayHost(name, address, typeBadge, mac, true, saved);
    }

    private static String normalizeMac(@Nullable String mac) {
        if (mac == null) {
            return "";
        }
        return mac.trim().replace(":", "").replace("-", "").toLowerCase(Locale.US);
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
        boolean signedIn = tokenProvider != null && tokenProvider.hasStoredCredentials();
        String onlineId = tokenProvider != null ? tokenProvider.getCachedOnlineId() : null;
        String accountId = tokenProvider != null ? tokenProvider.getCachedAccountIdBase64() : null;
        boolean hasAccountId = !TextUtils.isEmpty(accountId);

        if (signedIn && hasAccountId) {
            psnStatusTitle.setText(R.string.remoteplay_psn_banner_signed_in);
            psnStatusTitle.setTextColor(ContextCompat.getColor(this, R.color.m3_success));
            if (!TextUtils.isEmpty(onlineId)) {
                psnStatusSubtitle.setText(getString(R.string.remoteplay_psn_banner_online_id, onlineId));
            } else {
                psnStatusSubtitle.setText(R.string.remoteplay_psn_banner_account_ready);
            }
            psnSignInButton.setText(R.string.remoteplay_psn_banner_manage);
            psnSignInButton.setOnClickListener(v ->
                    startActivity(new Intent(this, RemotePlayInternetActivity.class)));
        } else if (signedIn) {
            psnStatusTitle.setText(R.string.remoteplay_psn_banner_signed_out_title);
            psnStatusTitle.setTextColor(ContextCompat.getColor(this, R.color.m3_warning));
            psnStatusSubtitle.setText(R.string.remoteplay_psn_banner_missing_account_id);
            psnSignInButton.setText(R.string.internet_remote_play_sign_in_psn);
            psnSignInButton.setOnClickListener(v -> launchPsnLogin());
        } else {
            psnStatusTitle.setText(R.string.remoteplay_psn_banner_signed_out_title);
            psnStatusTitle.setTextColor(themeColor(
                    com.google.android.material.R.attr.colorOnSurface, R.color.m3_on_surface));
            psnStatusSubtitle.setText(R.string.remoteplay_psn_banner_signed_out_subtitle);
            psnSignInButton.setText(R.string.internet_remote_play_sign_in_psn);
            psnSignInButton.setOnClickListener(v -> launchPsnLogin());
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
            rescanButton.setText(isScanning
                    ? R.string.remoteplay_local_scanning
                    : R.string.remoteplay_local_rescan);
        }
        if (scanBadge != null) {
            GradientDrawable badgeBg = new GradientDrawable();
            badgeBg.setCornerRadius(dp(999));
            if (isScanning) {
                scanBadge.setText(R.string.remoteplay_local_badge_scanning);
                badgeBg.setColor(themeColor(
                        com.google.android.material.R.attr.colorPrimaryContainer, R.color.m3_primary_container));
                scanBadge.setTextColor(themeColor(
                        com.google.android.material.R.attr.colorOnPrimaryContainer, R.color.m3_on_primary_container));
            } else if (count > 0) {
                scanBadge.setText(count == 1
                        ? getString(R.string.remoteplay_local_badge_one)
                        : getString(R.string.remoteplay_local_badge_many, count));
                badgeBg.setColor(ContextCompat.getColor(this, R.color.m3_success_container));
                scanBadge.setTextColor(ContextCompat.getColor(this, R.color.m3_on_success_container));
            } else {
                scanBadge.setText(R.string.remoteplay_local_badge_idle);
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
                discoveryStatusView.setText(R.string.remoteplay_local_scanning_status);
            } else if (count > 0) {
                discoveryStatusView.setText(R.string.remoteplay_local_found_status);
            } else {
                discoveryStatusView.setText(R.string.remoteplay_local_idle_empty_status);
            }
        }
    }

    private void updateHostsListHeight() {
        if (hostsListView == null) {
            return;
        }
        int count = adapterHosts.size();
        ViewGroup.LayoutParams lp = hostsListView.getLayoutParams();
        if (lp == null) {
            return;
        }
        if (count <= 0) {
            lp.height = 0;
            hostsListView.setLayoutParams(lp);
            return;
        }
        int visibleRows = Math.min(count, 6);
        int widthSpec = View.MeasureSpec.makeMeasureSpec(
                hostsListView.getWidth() > 0
                        ? hostsListView.getWidth()
                        : Math.min(
                                getResources().getDisplayMetrics().widthPixels - dp(68),
                                getResources().getDimensionPixelSize(R.dimen.m3_max_content_width) - dp(68)),
                View.MeasureSpec.AT_MOST);
        int heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);

        int totalHeight = hostsListView.getPaddingTop() + hostsListView.getPaddingBottom();
        for (int i = 0; i < visibleRows; i++) {
            View item = hostsAdapter.getView(i, null, hostsListView);
            item.measure(widthSpec, heightSpec);
            totalHeight += Math.max(item.getMeasuredHeight(), dp(84));
        }
        int dividerHeight = hostsListView.getDividerHeight();
        if (dividerHeight < 0) {
            dividerHeight = dp(8);
        }
        totalHeight += dividerHeight * Math.max(0, visibleRows - 1);
        lp.height = totalHeight;
        hostsListView.setLayoutParams(lp);
    }

    private View buildHostRowView(@Nullable RemotePlayHost host, @Nullable View convertView) {
        HostRowHolder holder;
        View row = convertView;
        if (row == null) {
            LinearLayout container = new LinearLayout(this);
            container.setOrientation(LinearLayout.HORIZONTAL);
            container.setGravity(Gravity.CENTER_VERTICAL);
            container.setMinimumHeight(dp(78));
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

            // Title + monospace IP/MAC + status pills.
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
            addressView.setPadding(0, dp(2), 0, dp(6));
            addressView.setSingleLine(true);
            addressView.setEllipsize(TextUtils.TruncateAt.END);
            textCol.addView(addressView);

            LinearLayout pillsRow = new LinearLayout(this);
            pillsRow.setOrientation(LinearLayout.HORIZONTAL);
            pillsRow.setGravity(Gravity.CENTER_VERTICAL);

            TextView typePill = new TextView(this);
            typePill.setTextSize(11);
            typePill.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            typePill.setGravity(Gravity.CENTER);
            typePill.setPadding(dp(10), dp(3), dp(10), dp(3));
            typePill.setSingleLine(true);
            LinearLayout.LayoutParams typePillParams = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            typePillParams.setMarginEnd(dp(6));
            pillsRow.addView(typePill, typePillParams);

            TextView regPill = new TextView(this);
            regPill.setTextSize(11);
            regPill.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            regPill.setGravity(Gravity.CENTER);
            regPill.setPadding(dp(10), dp(3), dp(10), dp(3));
            regPill.setSingleLine(true);
            pillsRow.addView(regPill, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT));

            textCol.addView(pillsRow);

            container.addView(textCol, new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            holder = new HostRowHolder(nameView, addressView, typePill, regPill);
            container.setTag(holder);
            row = container;
        } else {
            holder = (HostRowHolder) row.getTag();
        }

        if (host != null && holder != null) {
            holder.nameView.setText(host.name);

            StringBuilder addrLine = new StringBuilder();
            if (!TextUtils.isEmpty(host.address)) {
                addrLine.append(host.address);
            }
            if (host.registered && !TextUtils.isEmpty(host.mac)) {
                if (addrLine.length() > 0) {
                    addrLine.append("  ·  ");
                }
                addrLine.append(host.mac.toUpperCase(Locale.US));
            }
            holder.addressView.setText(addrLine.toString());

            holder.typePill.setText(host.type);
            GradientDrawable typeBg = new GradientDrawable();
            typeBg.setCornerRadius(dp(999));
            boolean isReady = host.type != null && host.type.contains("Ready");
            if (isReady) {
                typeBg.setColor(ContextCompat.getColor(this, R.color.m3_success_container));
                holder.typePill.setTextColor(ContextCompat.getColor(this, R.color.m3_on_success_container));
            } else {
                typeBg.setColor(themeColor(
                        com.google.android.material.R.attr.colorSurfaceContainerHigh, R.color.m3_surface_container_high));
                holder.typePill.setTextColor(themeColor(
                        com.google.android.material.R.attr.colorOnSurfaceVariant, R.color.m3_on_surface_variant));
            }
            holder.typePill.setBackground(typeBg);

            GradientDrawable regBg = new GradientDrawable();
            regBg.setCornerRadius(dp(999));
            if (host.registered) {
                holder.regPill.setText(R.string.remoteplay_pill_registered);
                regBg.setColor(ContextCompat.getColor(this, R.color.m3_success_container));
                holder.regPill.setTextColor(ContextCompat.getColor(this, R.color.m3_on_success_container));
            } else {
                holder.regPill.setText(R.string.remoteplay_pill_tap_to_register);
                regBg.setColor(themeColor(
                        com.google.android.material.R.attr.colorPrimaryContainer, R.color.m3_primary_container));
                holder.regPill.setTextColor(themeColor(
                        com.google.android.material.R.attr.colorOnPrimaryContainer, R.color.m3_on_primary_container));
            }
            holder.regPill.setBackground(regBg);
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
        final TextView regPill;

        HostRowHolder(TextView nameView, TextView addressView, TextView typePill, TextView regPill) {
            this.nameView = nameView;
            this.addressView = addressView;
            this.typePill = typePill;
            this.regPill = regPill;
        }
    }

    /* ---------------------------------------------------------------- *
     * Console selection, Local Registration & Details Dialogs          *
     * ---------------------------------------------------------------- */

    private void onConsoleSelected(@NonNull RemotePlayHost host) {
        RegisteredConsoleStore.RegisteredConsole saved = host.savedConsole != null
                ? host.savedConsole
                : findRegistered(host.address, host.mac, host.name);
        if (saved != null) {
            String address = !TextUtils.isEmpty(host.address) ? host.address : saved.hostAddress;
            if (!TextUtils.isEmpty(address)) {
                showRegisteredConsoleDetailsDialog(host, saved);
                return;
            }
            showRegisteredConsoleDetailsDialog(host, saved);
        } else {
            if (tokenProvider != null && tokenProvider.hasStoredCredentials()) {
                tryConnectLocalWithPsnToken(host);
                return;
            }
            showRegisterConsoleDialog(host, null);
        }
    }

    /**
     * When the user is already signed in with PSN, tapping a discovered Local IP console
     * resolves its PSN DUID automatically and connects over Local IP using the PSN token
     * (auto-registering with zero 8-digit pairing PIN needed), falling back to the manual
     * 8-digit PIN dialog only if the console isn't linked to this PSN account.
     */
    private void tryConnectLocalWithPsnToken(@NonNull RemotePlayHost host) {
        postToast("Checking PSN token for " + host.name + "…");
        tokenProvider.fetchPsnConsolesAsync(new PsnTokenProvider.PsnConsolesListener() {
            @Override
            public void onPsnConsolesLoaded(List<PsnTokenProvider.PsnConsoleDevice> devices) {
                PsnTokenProvider.PsnConsoleDevice match = matchPsnConsole(host, devices);
                mainHandler.post(() -> {
                    if (isFinishing()) return;
                    if (match != null && !TextUtils.isEmpty(match.duid)) {
                        boolean isPs5 = (match.platform != null && match.platform.toUpperCase(Locale.US).contains("PS5"))
                                || (host.type != null && host.type.toUpperCase(Locale.US).contains("PS5"));
                        String title = !TextUtils.isEmpty(host.name) ? host.name : match.name;
                        new MaterialAlertDialogBuilder(RemotePlayLocalActivity.this)
                                .setTitle(title)
                                .setMessage("Found this console on your PSN account (" + match.name + ").\n\n"
                                        + "Local IP: " + host.address + "\n"
                                        + "Connect directly over Local IP using your PSN token (no 8-digit code required)?")
                                .setPositiveButton("Connect over Local IP", (d, w) -> {
                                    Intent intent = RemotePlayStreamActivity.buildLocalIntent(
                                            RemotePlayLocalActivity.this,
                                            title,
                                            isPs5,
                                            host.address,
                                            match.duid,
                                            null,
                                            null);
                                    startActivity(intent);
                                })
                                .setNeutralButton("Connect over PSN", (d, w) -> {
                                    Intent intent = RemotePlayStreamActivity.buildPsnIntent(
                                            RemotePlayLocalActivity.this,
                                            title,
                                            isPs5,
                                            match.duid,
                                            null,
                                            null);
                                    startActivity(intent);
                                })
                                .setNegativeButton(android.R.string.cancel, null)
                                .show();
                    } else {
                        showRegisterConsoleDialog(host, null);
                    }
                });
            }

            @Override
            public void onPsnConsolesError(String error) {
                LimeLog.w(TAG, "PSN console lookup failed, falling back to manual dialog: " + error);
                mainHandler.post(() -> {
                    if (!isFinishing()) showRegisterConsoleDialog(host, null);
                });
            }
        });
    }

    @Nullable
    private static PsnTokenProvider.PsnConsoleDevice matchPsnConsole(
            @NonNull RemotePlayHost host,
            @Nullable List<PsnTokenProvider.PsnConsoleDevice> devices) {
        if (devices == null || devices.isEmpty()) return null;
        String hostName = PlayStationLanDiscovery.normalizeName(host.name);
        for (PsnTokenProvider.PsnConsoleDevice d : devices) {
            if (d != null && !TextUtils.isEmpty(d.duid) && !TextUtils.isEmpty(d.name)
                    && PlayStationLanDiscovery.normalizeName(d.name).equals(hostName)) {
                return d;
            }
        }
        boolean hostIsPs5 = host.type != null && host.type.toUpperCase(Locale.US).contains("PS5");
        PsnTokenProvider.PsnConsoleDevice fallback = null;
        int samePlatformCount = 0;
        for (PsnTokenProvider.PsnConsoleDevice d : devices) {
            if (d == null || TextUtils.isEmpty(d.duid)) continue;
            boolean devIsPs5 = d.platform != null && d.platform.toUpperCase(Locale.US).contains("PS5");
            if (devIsPs5 == hostIsPs5) {
                fallback = d;
                samePlatformCount++;
            }
        }
        if (samePlatformCount == 1) return fallback;
        if (devices.size() == 1 && !TextUtils.isEmpty(devices.get(0).duid)) return devices.get(0);
        return null;
    }

    private void showRegisteredConsoleDetailsDialog(
            @NonNull RemotePlayHost host,
            @NonNull RegisteredConsoleStore.RegisteredConsole saved) {
        String consoleType = saved.isPs5()
                ? getString(R.string.remoteplay_register_target_ps5)
                : (saved.target == LocalRegistClient.TARGET_PS4_7
                        ? getString(R.string.remoteplay_register_target_ps4_7)
                        : getString(R.string.remoteplay_register_target_ps4_ge_8));
        String nickname = !TextUtils.isEmpty(saved.nickname) ? saved.nickname : host.name;
        String address = !TextUtils.isEmpty(host.address) ? host.address : saved.hostAddress;
        String mac = !TextUtils.isEmpty(saved.serverMac) ? saved.serverMac.toUpperCase(Locale.US) : "Unavailable";

        String details = "Nickname: " + nickname + "\n"
                + "Console type: " + consoleType + "\n"
                + "IP address: " + address + "\n"
                + "MAC address: " + mac + "\n"
                + "Status: " + getString(R.string.remoteplay_pill_registered) + "\n\n"
                + getString(R.string.remoteplay_details_stream_note);

        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.remoteplay_details_title)
                .setMessage(details)
                .setPositiveButton(R.string.remoteplay_details_connect, (d, which) -> {
                    if (TextUtils.isEmpty(address)) {
                        postToast("Console IP address is missing.");
                        return;
                    }
                    Intent streamIntent = RemotePlayStreamActivity.buildLocalIntent(
                            this,
                            nickname,
                            saved.isPs5(),
                            address,
                            saved.psnDuid,
                            saved.registKeyHex,
                            saved.rpKeyBase64);
                    startActivity(streamIntent);
                })
                .setNeutralButton(R.string.remoteplay_details_reregister, (d, which) ->
                        showRegisterConsoleDialog(host, saved))
                .setNegativeButton(R.string.remoteplay_details_forget, (d, which) ->
                        confirmForgetConsole(saved, nickname))
                .show();
    }

    private void confirmForgetConsole(
            @NonNull RegisteredConsoleStore.RegisteredConsole saved,
            @NonNull String displayName) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(getString(R.string.remoteplay_forget_confirm_title, displayName))
                .setMessage(R.string.remoteplay_forget_confirm_message)
                .setPositiveButton(R.string.remoteplay_details_forget, (d, which) -> {
                    if (consoleStore != null && !TextUtils.isEmpty(saved.id)) {
                        try {
                            consoleStore.remove(saved.id);
                        } catch (Exception e) {
                            LimeLog.w(TAG, "Failed to remove saved console: " + e.getMessage());
                        }
                    }
                    rebuildHostList();
                    postToast(getString(R.string.remoteplay_forget_done, displayName));
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void showRegisterConsoleDialog(
            @NonNull RemotePlayHost host,
            @Nullable RegisteredConsoleStore.RegisteredConsole existing) {
        int onSurface = themeColor(com.google.android.material.R.attr.colorOnSurface, R.color.m3_on_surface);
        int onSurfaceVariant = themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant, R.color.m3_on_surface_variant);
        int primary = themeColor(androidx.appcompat.R.attr.colorPrimary, R.color.m3_primary);
        int secondaryContainer = themeColor(com.google.android.material.R.attr.colorSecondaryContainer, R.color.m3_secondary_container);
        int onSecondaryContainer = themeColor(com.google.android.material.R.attr.colorOnSecondaryContainer, R.color.m3_on_secondary_container);
        int errorColor = themeColor(androidx.appcompat.R.attr.colorError, R.color.m3_error);
        int successColor = ContextCompat.getColor(this, R.color.m3_success);

        ScrollView dialogScroll = new ScrollView(this);
        dialogScroll.setFillViewport(false);

        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(22), dp(12), dp(22), dp(8));
        dialogScroll.addView(form, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        // Target console summary line
        TextView targetSummary = new TextView(this);
        targetSummary.setText(host.name + "  ·  " + host.address);
        targetSummary.setTextSize(13);
        targetSummary.setTypeface(Typeface.MONOSPACE);
        targetSummary.setTextColor(onSurfaceVariant);
        targetSummary.setPadding(0, 0, 0, dp(12));
        form.addView(targetSummary);

        // Console type selector
        TextView typeLabel = new TextView(this);
        typeLabel.setText(R.string.remoteplay_register_console_type);
        typeLabel.setTextSize(13);
        typeLabel.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        typeLabel.setTextColor(primary);
        typeLabel.setPadding(0, 0, 0, dp(4));
        form.addView(typeLabel);

        RadioGroup targetGroup = new RadioGroup(this);
        targetGroup.setOrientation(RadioGroup.VERTICAL);

        RadioButton rbPs5 = new RadioButton(this);
        rbPs5.setId(View.generateViewId());
        rbPs5.setText(R.string.remoteplay_register_target_ps5);
        rbPs5.setTextColor(onSurface);
        rbPs5.setMinHeight(dp(44));
        targetGroup.addView(rbPs5);

        RadioButton rbPs4Ge8 = new RadioButton(this);
        rbPs4Ge8.setId(View.generateViewId());
        rbPs4Ge8.setText(R.string.remoteplay_register_target_ps4_ge_8);
        rbPs4Ge8.setTextColor(onSurface);
        rbPs4Ge8.setMinHeight(dp(44));
        targetGroup.addView(rbPs4Ge8);

        RadioButton rbPs47 = new RadioButton(this);
        rbPs47.setId(View.generateViewId());
        rbPs47.setText(R.string.remoteplay_register_target_ps4_7);
        rbPs47.setTextColor(onSurface);
        rbPs47.setMinHeight(dp(44));
        targetGroup.addView(rbPs47);

        int defaultTarget = inferDefaultTarget(host, existing);
        if (defaultTarget == LocalRegistClient.TARGET_PS4_7) {
            targetGroup.check(rbPs47.getId());
        } else if (defaultTarget == LocalRegistClient.TARGET_PS4_GE_8) {
            targetGroup.check(rbPs4Ge8.getId());
        } else {
            targetGroup.check(rbPs5.getId());
        }
        LinearLayout.LayoutParams groupLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        groupLp.setMargins(0, 0, 0, dp(12));
        form.addView(targetGroup, groupLp);

        // PSN Account ID section
        TextView accountLabel = new TextView(this);
        accountLabel.setText(R.string.remoteplay_register_account_id_label);
        accountLabel.setTextSize(13);
        accountLabel.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        accountLabel.setTextColor(primary);
        accountLabel.setPadding(0, 0, 0, dp(4));
        form.addView(accountLabel);

        String cachedAccountId = tokenProvider != null ? tokenProvider.getCachedAccountIdBase64() : null;
        if (TextUtils.isEmpty(cachedAccountId) && existing != null) {
            cachedAccountId = existing.psnAccountIdBase64;
        }

        MaterialButton signInAutofillBtn = new MaterialButton(this);
        signInAutofillBtn.setText(R.string.remoteplay_register_signin_autofill);
        signInAutofillBtn.setAllCaps(false);
        signInAutofillBtn.setInsetTop(0);
        signInAutofillBtn.setInsetBottom(0);
        signInAutofillBtn.setMinHeight(dp(48));
        signInAutofillBtn.setCornerRadius(dp(999));
        signInAutofillBtn.setBackgroundTintList(ColorStateList.valueOf(secondaryContainer));
        signInAutofillBtn.setTextColor(onSecondaryContainer);
        signInAutofillBtn.setOnClickListener(v -> launchPsnLogin());
        LinearLayout.LayoutParams signInLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        signInLp.setMargins(0, 0, 0, dp(8));
        signInAutofillBtn.setVisibility(TextUtils.isEmpty(cachedAccountId) ? View.VISIBLE : View.GONE);
        form.addView(signInAutofillBtn, signInLp);

        EditText accountIdInput = new EditText(this);
        accountIdInput.setHint(R.string.remoteplay_register_account_id_hint);
        accountIdInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        accountIdInput.setTypeface(Typeface.MONOSPACE);
        accountIdInput.setTextSize(14);
        accountIdInput.setSingleLine(true);
        accountIdInput.setMinHeight(dp(48));
        accountIdInput.setBackgroundResource(R.drawable.bg_m3_input_field);
        accountIdInput.setPadding(dp(14), dp(12), dp(14), dp(12));
        accountIdInput.setTextColor(onSurface);
        accountIdInput.setHintTextColor(onSurfaceVariant);
        if (!TextUtils.isEmpty(cachedAccountId)) {
            accountIdInput.setText(cachedAccountId);
        }
        form.addView(accountIdInput, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView accountHelper = new TextView(this);
        accountHelper.setTextSize(12);
        accountHelper.setPadding(0, dp(4), 0, dp(12));
        if (!TextUtils.isEmpty(cachedAccountId)) {
            accountHelper.setText(R.string.remoteplay_register_account_id_ready);
            accountHelper.setTextColor(successColor);
            accountHelper.setVisibility(View.VISIBLE);
        } else {
            accountHelper.setVisibility(View.GONE);
        }
        form.addView(accountHelper);

        // 8-digit PIN section
        TextView pinLabel = new TextView(this);
        pinLabel.setText(R.string.remoteplay_register_pin_label);
        pinLabel.setTextSize(13);
        pinLabel.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        pinLabel.setTextColor(primary);
        pinLabel.setPadding(0, dp(2), 0, dp(2));
        form.addView(pinLabel);

        TextView pinHelper = new TextView(this);
        pinHelper.setText(R.string.remoteplay_register_pin_helper);
        pinHelper.setTextSize(12);
        pinHelper.setTextColor(onSurfaceVariant);
        pinHelper.setPadding(0, 0, 0, dp(8));
        form.addView(pinHelper);

        EditText pinInput = new EditText(this);
        pinInput.setHint(R.string.remoteplay_register_pin_hint);
        pinInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        pinInput.setFilters(new InputFilter[]{new InputFilter.LengthFilter(8)});
        pinInput.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        pinInput.setLetterSpacing(0.18f);
        pinInput.setTextSize(18);
        pinInput.setSingleLine(true);
        pinInput.setMinHeight(dp(48));
        pinInput.setBackgroundResource(R.drawable.bg_m3_input_field);
        pinInput.setPadding(dp(16), dp(12), dp(16), dp(12));
        pinInput.setTextColor(onSurface);
        pinInput.setHintTextColor(onSurfaceVariant);
        form.addView(pinInput, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Inline progress bar + status message
        ProgressBar regProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        regProgress.setIndeterminate(true);
        regProgress.setIndeterminateTintList(ColorStateList.valueOf(primary));
        regProgress.setVisibility(View.GONE);
        LinearLayout.LayoutParams progressLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(4));
        progressLp.setMargins(0, dp(14), 0, dp(6));
        form.addView(regProgress, progressLp);

        TextView regStatusText = new TextView(this);
        regStatusText.setTextSize(13);
        regStatusText.setTextColor(onSurfaceVariant);
        regStatusText.setPadding(0, dp(6), 0, dp(4));
        regStatusText.setVisibility(View.GONE);
        form.addView(regStatusText);

        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.remoteplay_register_dialog_title)
                .setView(dialogScroll)
                .setPositiveButton(R.string.remoteplay_register_action, null)
                .setNegativeButton(android.R.string.cancel, null)
                .create();

        activeRegAccountIdInput = accountIdInput;
        activeRegAccountHelper = accountHelper;
        activeRegSignInBtn = signInAutofillBtn;

        dialog.setOnDismissListener(d -> {
            if (activeRegAccountIdInput == accountIdInput) {
                activeRegAccountIdInput = null;
                activeRegAccountHelper = null;
                activeRegSignInBtn = null;
            }
        });

        dialog.setOnShowListener(d -> {
            Button positiveBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            Button negativeBtn = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
            positiveBtn.setOnClickListener(v -> {
                String accountId = accountIdInput.getText() != null
                        ? accountIdInput.getText().toString().trim()
                        : "";
                String pin = pinInput.getText() != null
                        ? pinInput.getText().toString().replaceAll("\\s+", "")
                        : "";

                if (TextUtils.isEmpty(accountId)) {
                    regStatusText.setText(R.string.remoteplay_register_error_account_id);
                    regStatusText.setTextColor(errorColor);
                    regStatusText.setVisibility(View.VISIBLE);
                    return;
                }
                if (pin.length() != 8) {
                    regStatusText.setText(R.string.remoteplay_register_error_pin);
                    regStatusText.setTextColor(errorColor);
                    regStatusText.setVisibility(View.VISIBLE);
                    return;
                }
                if (!LocalRegistClient.isNativeAvailable()) {
                    regStatusText.setText(R.string.remoteplay_register_error_native_unavailable);
                    regStatusText.setTextColor(errorColor);
                    regStatusText.setVisibility(View.VISIBLE);
                    return;
                }

                int checkedId = targetGroup.getCheckedRadioButtonId();
                final int selectedTarget;
                if (checkedId == rbPs47.getId()) {
                    selectedTarget = LocalRegistClient.TARGET_PS4_7;
                } else if (checkedId == rbPs4Ge8.getId()) {
                    selectedTarget = LocalRegistClient.TARGET_PS4_GE_8;
                } else {
                    selectedTarget = LocalRegistClient.TARGET_PS5;
                }

                // Busy state inside dialog; keep dialog open on error so user can fix PIN.
                positiveBtn.setEnabled(false);
                negativeBtn.setEnabled(false);
                accountIdInput.setEnabled(false);
                pinInput.setEnabled(false);
                signInAutofillBtn.setEnabled(false);
                rbPs5.setEnabled(false);
                rbPs4Ge8.setEnabled(false);
                rbPs47.setEnabled(false);
                dialog.setCancelable(false);

                regProgress.setVisibility(View.VISIBLE);
                regStatusText.setText(getString(R.string.remoteplay_register_working, host.address));
                regStatusText.setTextColor(onSurfaceVariant);
                regStatusText.setVisibility(View.VISIBLE);

                LocalRegistClient.registerAsync(
                        host.address,
                        selectedTarget,
                        accountId,
                        pin,
                        new LocalRegistClient.Callback() {
                            @Override
                            public void onSuccess(LocalRegistClient.RegistResult result) {
                                mainHandler.post(() -> {
                                    String resolvedNickname = !TextUtils.isEmpty(result.nickname)
                                            ? result.nickname
                                            : host.name;
                                    int resolvedTarget = result.target > 0 ? result.target : selectedTarget;
                                    String resolvedMac = !TextUtils.isEmpty(result.serverMac)
                                            ? result.serverMac
                                            : host.mac;
                                    String id = !TextUtils.isEmpty(resolvedMac)
                                            ? resolvedMac.trim().toLowerCase(Locale.US)
                                            : host.address.trim().toLowerCase(Locale.US);

                                    RegisteredConsoleStore.RegisteredConsole savedConsole =
                                            new RegisteredConsoleStore.RegisteredConsole(
                                                    id,
                                                    resolvedNickname,
                                                    host.address,
                                                    resolvedMac,
                                                    resolvedTarget,
                                                    result.registKeyHex,
                                                    result.rpKeyBase64,
                                                    result.rpKeyType,
                                                    accountId,
                                                    System.currentTimeMillis());
                                    if (consoleStore != null) {
                                        try {
                                            consoleStore.save(savedConsole);
                                        } catch (Exception e) {
                                            LimeLog.w(TAG, "Failed to persist registered console: " + e.getMessage());
                                        }
                                    }
                                    rebuildHostList();
                                    if (dialog.isShowing()) {
                                        dialog.dismiss();
                                    }
                                    postToast(getString(R.string.remoteplay_register_success, resolvedNickname));
                                });
                            }

                            @Override
                            public void onError(String message) {
                                mainHandler.post(() -> {
                                    regProgress.setVisibility(View.GONE);
                                    regStatusText.setText(!TextUtils.isEmpty(message)
                                            ? message
                                            : "Console linking failed. Check the 8-digit code and try again.");
                                    regStatusText.setTextColor(errorColor);
                                    regStatusText.setVisibility(View.VISIBLE);

                                    positiveBtn.setEnabled(true);
                                    negativeBtn.setEnabled(true);
                                    accountIdInput.setEnabled(true);
                                    pinInput.setEnabled(true);
                                    signInAutofillBtn.setEnabled(true);
                                    rbPs5.setEnabled(true);
                                    rbPs4Ge8.setEnabled(true);
                                    rbPs47.setEnabled(true);
                                    dialog.setCancelable(true);
                                    pinInput.requestFocus();
                                });
                            }
                        });
            });
        });

        dialog.show();
    }

    private static int inferDefaultTarget(
            @NonNull RemotePlayHost host,
            @Nullable RegisteredConsoleStore.RegisteredConsole existing) {
        if (existing != null && existing.target > 0) {
            return existing.target;
        }
        String typeUpper = host.type != null ? host.type.toUpperCase(Locale.US) : "";
        if (typeUpper.contains("PS4")) {
            return LocalRegistClient.TARGET_PS4_GE_8;
        }
        return LocalRegistClient.TARGET_PS5;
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
            if (adapterHosts.isEmpty() && emptyView != null) {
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
            String hostId = null;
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
                } else if ("host-id".equals(key) && !val.isEmpty()) {
                    hostId = val;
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
            return new RemotePlayHost(hostName, ipAddress, hostType + " · " + state, hostId, false);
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
        return new RemotePlayHost(hostName, ipAddress, hostType, null, false);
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
        RemotePlayHost host = new RemotePlayHost(computer.getName(), addr, "mDNS Host", null, false);
        addDiscoveredHost(host);
    }

    @Override
    public void notifyDiscoveryFailure(Exception e) {
        LimeLog.e(TAG, "mDNS discovery failure", e);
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

    /** Data model for a saved or LAN-discovered Remote Play console row. */
    public static class RemotePlayHost {
        public final String name;
        public final String address;
        public final String type;
        @Nullable public final String mac;
        public final boolean registered;
        @Nullable public final RegisteredConsoleStore.RegisteredConsole savedConsole;

        public RemotePlayHost(String name, String address, String type) {
            this(name, address, type, null, false, null);
        }

        public RemotePlayHost(
                String name,
                String address,
                String type,
                @Nullable String mac,
                boolean registered) {
            this(name, address, type, mac, registered, null);
        }

        public RemotePlayHost(
                String name,
                String address,
                String type,
                @Nullable String mac,
                boolean registered,
                @Nullable RegisteredConsoleStore.RegisteredConsole savedConsole) {
            this.name = name;
            this.address = address;
            this.type = type;
            this.mac = mac;
            this.registered = registered;
            this.savedConsole = savedConsole;
        }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof RemotePlayHost)) {
                return false;
            }
            RemotePlayHost that = (RemotePlayHost) o;
            return TextUtils.equals(address, that.address);
        }

        @Override
        public int hashCode() {
            return address != null ? address.hashCode() : 0;
        }

        @Override
        public String toString() {
            return name + " (" + type + ") - " + address;
        }
    }
}
