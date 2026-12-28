package com.limelight.remoteplay;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.net.wifi.WifiManager;
import android.net.wifi.WifiManager.MulticastLock;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.security.crypto.EncryptedSharedPreferences;
import androidx.security.crypto.MasterKeys;

import com.limelight.Game;
import com.limelight.LimeLog;
import com.limelight.R;
import com.limelight.discovery.DiscoveryService;
import com.limelight.nvstream.mdns.MdnsComputer;
import com.limelight.nvstream.mdns.MdnsDiscoveryListener;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.UnknownHostException;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Local Remote Play over LAN.
 *
 * Scans the local network for PS5 / PS4 Remote Play hosts using two complementary methods:
 * <ul>
 *   <li>UDP discovery on port 987 (Chiaki-NG DiscoveryManager style): send SRC2/SRC3 probe
 *       packets and listen for RES2/RES3 responses sent back to the probe's source port.</li>
 *   <li>Artemis mDNS discovery (JmDNS / NsdManager via {@link DiscoveryService}) for any
 *       Remote Play hosts advertising themselves via multicast DNS.</li>
 * </ul>
 *
 * Discovered hosts are shown in a list. Tapping a host launches a stream session via
 * {@link Game}, reusing Artemis networking where possible.
 */
public class RemotePlayLocalActivity extends AppCompatActivity implements MdnsDiscoveryListener {

    private static final String TAG = "RemotePlayLocal";

    // ---- Chiaki-NG discovery constants ----
    /** UDP port used for Remote Play discovery probes (Chiaki-NG CHIAKI_DISCOVERY_PORT_PS4). */
    private static final int DISCOVERY_PORT = 987;
    /** TCP port used for Remote Play registration (Chiaki-NG REGIST_PORT). */
    private static final int REGIST_PORT = 9295;
    /** PS4 discovery probe payload. */
    private static final byte[] PROBE_PS4 = new byte[] {'S', 'R', 'C', '2'};
    /** PS5 discovery probe payload. */
    private static final byte[] PROBE_PS5 = new byte[] {'S', 'R', 'C', '3'};
    /** Expected PS4 discovery response prefix. */
    private static final String RESP_PS4 = "RES2";
    /** Expected PS5 discovery response prefix. */
    private static final String RESP_PS5 = "RES3";
    /** How long to wait for discovery responses (ms). */
    private static final int DISCOVERY_TIMEOUT_MS = 4000;

    // ---- Game launch extras ----
    /** Extra key passed to Game to mark a Remote Play session. */
    public static final String EXTRA_REMOTE_PLAY = "com.limelight.remoteplay.REMOTE_PLAY";
    /** Extra key carrying the discovered host's display name. */
    public static final String EXTRA_RP_HOST_NAME = "com.limelight.remoteplay.HOST_NAME";
    /** Extra key carrying the discovered host's IP address. */
    public static final String EXTRA_RP_HOST_ADDRESS = "com.limelight.remoteplay.HOST_ADDRESS";
    /** Extra key carrying the discovered host's type ("PS4" / "PS5"). */
    public static final String EXTRA_RP_HOST_TYPE = "com.limelight.remoteplay.HOST_TYPE";

    private ListView hostsListView;
    private TextView emptyView;
    private ArrayAdapter<RemotePlayHost> hostsAdapter;
    private final Set<RemotePlayHost> discoveredHosts = new LinkedHashSet<>();
    private EditText manualHostEdit;
    private Button connectManualHost;
    private String psnAccessToken;

    private DatagramSocket discoverySocket;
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
        setContentView(R.layout.activity_remote_play_local);

        hostsListView = findViewById(R.id.hosts_list);
        emptyView = findViewById(R.id.empty_view);

        hostsAdapter = new ArrayAdapter<>(this,
                android.R.layout.simple_list_item_1,
                new ArrayList<>(discoveredHosts));
        hostsListView.setAdapter(hostsAdapter);
        hostsListView.setEmptyView(emptyView);

        hostsListView.setOnItemClickListener((parent, view, position, id) -> {
            RemotePlayHost host = hostsAdapter.getItem(position);
            if (host != null) {
                launchStream(host);
            }
        });

        // Manual host entry backup (used when LAN discovery finds nothing).
        manualHostEdit = findViewById(R.id.manual_host_edit);
        connectManualHost = findViewById(R.id.connect_manual_host);
        connectManualHost.setOnClickListener(v -> {
            String addr = manualHostEdit.getText() != null
                    ? manualHostEdit.getText().toString().trim()
                    : "";
            if (addr.isEmpty()) {
                postToast(getString(R.string.remoteplay_manual_ip_empty));
                return;
            }
            try {
                InetAddress.getByName(addr); // validate
            } catch (UnknownHostException e) {
                postToast(getString(R.string.remoteplay_manual_ip_invalid));
                return;
            }
            launchStream(new RemotePlayHost("Manual (" + addr + ")", addr, "Manual"));
        });

        // Load any previously saved PSN access token (primary auth for both LAN and Internet).
        loadPsnAccessToken();

        // Acquire a MulticastLock so UDP discovery can send/receive on Wi-Fi.
        // CHANGE_WIFI_MULTICAST_STATE is maxSdkVersion=33, so API 34+ may throw
        // SecurityException - degrade gracefully (UDP broadcast may be limited).
        WifiManager wifi = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        if (wifi != null) {
            try {
                multicastLock = wifi.createMulticastLock("remoteplay-discovery");
                multicastLock.setReferenceCounted(false);
            } catch (SecurityException e) {
                LimeLog.w(TAG, "MulticastLock unavailable on API 34+ (CHANGE_WIFI_MULTICAST_STATE restricted); UDP discovery may be limited: " + e.getMessage());
                multicastLock = null;
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (multicastLock != null) {
            multicastLock.acquire();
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
            unbindService(discoveryConnection);
            discoveryBound = false;
        }
        if (multicastLock != null) {
            multicastLock.release();
        }
    }

    /* ---------------------------------------------------------------- *
     * UDP discovery (Chiaki-NG style, port 987)                       *
     * ---------------------------------------------------------------- */

    private void startUdpDiscovery() {
        discoveryThread = new HandlerThread("remoteplay-discovery");
        discoveryThread.start();
        discoveryHandler = new Handler(discoveryThread.getLooper());
        discoveryHandler.post(this::runUdpDiscovery);
    }

    private void stopUdpDiscovery() {
        if (discoveryHandler != null) {
            discoveryHandler.removeCallbacksAndMessages(null);
        }
        if (discoveryThread != null) {
            discoveryThread.quitSafely();
            discoveryThread = null;
        }
        discoveryHandler = null;
        closeDiscoverySocket();
    }

    private void runUdpDiscovery() {
        closeDiscoverySocket();
        try {
            // Create the socket unbound first so SO_REUSEADDR takes effect before binding.
            // Setting reuse after the DatagramSocket(int) constructor binds is ineffective.
            // This also lets us restart discovery repeatedly without "Address already in use"
            // failures, and keeps port 987 open to receive PS4/PS5 RES2/RES3 responses.
            discoverySocket = new DatagramSocket();
            discoverySocket.setReuseAddress(true);
            discoverySocket.setBroadcast(true);
            discoverySocket.bind(new InetSocketAddress(DISCOVERY_PORT));
            discoverySocket.setSoTimeout(500);
        } catch (SocketException e) {
            LimeLog.e(TAG, "Failed to open discovery socket", e);
            postToast("Discovery socket unavailable: " + e.getMessage());
            return;
        }

        // Warn the user if multicast lock is unavailable (API 34+) so they know discovery may fail.
        if (multicastLock == null) {
            postToast(getString(R.string.remoteplay_multicast_lock_unavailable));
        }

        // Build list of broadcast addresses for all IPv4 interfaces.
        List<InetAddress> broadcastAddrs = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces.hasMoreElements()) {
                NetworkInterface iface = ifaces.nextElement();
                if (!iface.isUp() || iface.isLoopback()) {
                    continue;
                }
                java.util.List<java.net.InterfaceAddress> iaList = iface.getInterfaceAddresses();
                for (java.net.InterfaceAddress ia : iaList) {
                    InetAddress bcast = ia.getBroadcast();
                    if (bcast != null && bcast instanceof Inet4Address) {
                        broadcastAddrs.add(bcast);
                    }
                }
            }
        } catch (SocketException e) {
            LimeLog.e(TAG, "Failed to enumerate interfaces", e);
        }

        long deadline = System.currentTimeMillis() + DISCOVERY_TIMEOUT_MS;
        while (System.currentTimeMillis() < deadline) {
            // Send probes to each broadcast address.
            for (InetAddress bcast : broadcastAddrs) {
                sendProbe(PROBE_PS4, bcast);
                sendProbe(PROBE_PS5, bcast);
            }

            // Listen for responses for a short window.
            byte[] buf = new byte[512];
            DatagramPacket packet = new DatagramPacket(buf, buf.length);
            try {
                discoverySocket.receive(packet);
            } catch (java.io.IOException e) {
                // Timeout on receive - continue sending probes.
                continue;
            }

            int len = packet.getLength();
            if (len < 4) {
                continue;
            }
            String resp = new String(buf, 0, len, java.nio.charset.StandardCharsets.US_ASCII);
            InetAddress addr = packet.getAddress();
            String hostType;
            if (resp.startsWith(RESP_PS4)) {
                hostType = "PS4";
            } else if (resp.startsWith(RESP_PS5)) {
                hostType = "PS5";
            } else {
                // Unknown response - still record the host.
                hostType = "Remote Play";
            }

            String hostName = resp.length() > 4 ? resp.substring(4).trim() : addr.getHostAddress();
            if (hostName.isEmpty()) {
                hostName = addr.getHostAddress();
            }

            RemotePlayHost host = new RemotePlayHost(hostName, addr.getHostAddress(), hostType);
            boolean added = discoveredHosts.add(host);
            if (added) {
                new Handler(Looper.getMainLooper()).post(() -> hostsAdapter.notifyDataSetChanged());
                LimeLog.i(TAG, "Discovered Remote Play host: " + host);
            }
        }

        closeDiscoverySocket();
        new Handler(Looper.getMainLooper()).post(() -> {
            if (discoveredHosts.isEmpty()) {
                emptyView.setVisibility(View.VISIBLE);
                emptyView.setText(getString(R.string.remoteplay_no_hosts_found));
            }
        });
    }

    private void sendProbe(byte[] probe, InetAddress bcast) {
        try {
            DatagramPacket p = new DatagramPacket(probe, probe.length, bcast, DISCOVERY_PORT);
            discoverySocket.send(p);
        } catch (IOException e) {
            LimeLog.v(TAG, "Probe send failed");
        }
    }

    private void closeDiscoverySocket() {
        if (discoverySocket != null) {
            try {
                discoverySocket.close();
            } catch (Exception ignored) {
            }
            discoverySocket = null;
        }
    }

    /* ---------------------------------------------------------------- *
     * mDNS discovery (Artemis DiscoveryService)                       *
     * ---------------------------------------------------------------- */

    @Override
    public void notifyComputerAdded(MdnsComputer computer) {
        // mDNS-discovered hosts are treated as potential Remote Play hosts.
        String addr = computer.getLocalAddress() != null
                ? computer.getLocalAddress().getHostAddress()
                : "unknown";
        RemotePlayHost host = new RemotePlayHost(computer.getName(), addr, "Remote Play");
        if (discoveredHosts.add(host)) {
            new Handler(Looper.getMainLooper()).post(() -> hostsAdapter.notifyDataSetChanged());
            LimeLog.i(TAG, "mDNS discovered host: " + host);
        }
    }

    @Override
    public void notifyDiscoveryFailure(Exception e) {
        LimeLog.e(TAG, "mDNS discovery failure", e);
    }

    /* ---------------------------------------------------------------- *
     * Stream launch                                                    *
     * ---------------------------------------------------------------- */

    private void launchStream(RemotePlayHost host) {
        // Stop discovery before launching.
        stopUdpDiscovery();
        if (discoveryBound) {
            try {
                discoveryBinder.stopDiscovery();
            } catch (Exception ignored) {
            }
            unbindService(discoveryConnection);
            discoveryBound = false;
        }
        if (multicastLock != null) {
            multicastLock.release();
        }

        Intent intent = new Intent(this, Game.class);
        intent.putExtra(Game.EXTRA_HOST, host.address);
        intent.putExtra(Game.EXTRA_PORT, REGIST_PORT);
        intent.putExtra(Game.EXTRA_HTTPS_PORT, 443);
        intent.putExtra(Game.EXTRA_APP_NAME, "Remote Play");
        intent.putExtra(Game.EXTRA_APP_UUID, "remoteplay");
        // Use a valid (non-INVALID) app id so Game does not finish() immediately.
        intent.putExtra(Game.EXTRA_APP_ID, 0);
        intent.putExtra(Game.EXTRA_UNIQUEID, UUID.randomUUID().toString());
        intent.putExtra(Game.EXTRA_PC_UUID, "rp-" + UUID.randomUUID().toString());
        intent.putExtra(Game.EXTRA_PC_NAME, host.name);
        intent.putExtra(EXTRA_REMOTE_PLAY, true);
        intent.putExtra(EXTRA_RP_HOST_NAME, host.name);
        intent.putExtra(EXTRA_RP_HOST_ADDRESS, host.address);
        intent.putExtra(EXTRA_RP_HOST_TYPE, host.type);
        // Pass the saved PSN access token (primary auth) so the stream can use it.
        if (psnAccessToken != null && !psnAccessToken.isEmpty()) {
            intent.putExtra(Game.EXTRA_SERVER_COMMANDS, "psn_access_token=" + psnAccessToken);
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);

        try {
            startActivity(intent);
        } catch (Exception e) {
            LimeLog.e(TAG, "Failed to launch Remote Play stream", e);
            Toast.makeText(this, getString(R.string.remoteplay_launch_failed, e.getMessage()),
                    Toast.LENGTH_LONG).show();
            // Restart discovery on failure.
            if (multicastLock != null) {
                multicastLock.acquire();
            }
            startUdpDiscovery();
            bindService(new Intent(this, DiscoveryService.class), discoveryConnection,
                    Context.BIND_AUTO_CREATE);
        }
    }

    private void postToast(String msg) {
        new Handler(Looper.getMainLooper()).post(() ->
                Toast.makeText(RemotePlayLocalActivity.this, msg, Toast.LENGTH_SHORT).show());
    }

    /** Load any previously saved PSN access token (primary auth for LAN and Internet flows). */
    private void loadPsnAccessToken() {
        try {
            SharedPreferences prefs = EncryptedSharedPreferences.create(
                    "artemis_psn_tokens",
                    MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC),
                    this,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM);
            psnAccessToken = prefs.getString("access_token", null);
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
