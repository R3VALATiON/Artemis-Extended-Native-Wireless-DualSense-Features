package com.limelight.remoteplay;

import android.content.Context;
import android.net.wifi.WifiManager;
import android.os.Build;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.limelight.LimeLog;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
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
 * Lightweight LAN UDP discovery for PlayStation 4 (port 987) and PlayStation 5 (port 9302)
 * consoles, shared between {@link com.limelight.RemotePlayInternetActivity} and
 * {@link RemotePlayLocalActivity}.
 *
 * <p>Used so tapping "Connect over Local IP" on a PSN-enumerated console automatically finds
 * that console's LAN IP address by matching console name without prompting the user to type an IP.
 */
public final class PlayStationLanDiscovery {
    private static final String TAG = "PsLanDiscovery";

    public static final int PORT_PS4 = 987;
    public static final int PORT_PS5 = 9302;

    private static final byte[] PROBE_PS4 =
            ("SRCH * HTTP/1.1\r\ndevice-discovery-protocol-version:00020020\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII);
    private static final byte[] PROBE_PS5 =
            ("SRCH * HTTP/1.1\r\ndevice-discovery-protocol-version:00030010\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII);

    public static final class DiscoveredConsole {
        public final String name;
        public final String address;
        public final String platform; // "PS5" or "PS4"
        public final boolean standby;
        @Nullable public final String hostId;

        public DiscoveredConsole(@NonNull String name,
                                 @NonNull String address,
                                 @NonNull String platform,
                                 boolean standby,
                                 @Nullable String hostId) {
            this.name = name;
            this.address = address;
            this.platform = platform;
            this.standby = standby;
            this.hostId = hostId;
        }

        public boolean isPs5() {
            return platform.toUpperCase(Locale.US).contains("PS5");
        }
    }

    private PlayStationLanDiscovery() {}

    /**
     * Broadcasts PS4/PS5 UDP discovery probes on all active IPv4 interfaces and collects replies
     * for up to {@code timeoutMs} milliseconds. Returns early if {@code targetName} is matched.
     */
    @NonNull
    public static List<DiscoveredConsole> discoverBlocking(int timeoutMs, @Nullable String targetName) {
        return discoverBlocking(null, timeoutMs, targetName);
    }

    /**
     * Broadcasts PS4/PS5 UDP discovery probes on all active IPv4 interfaces and collects replies
     * for up to {@code timeoutMs} milliseconds. Returns early if {@code targetName} is matched.
     * On Android 13 and earlier (API &lt;= 33), acquires a temporary Wi-Fi MulticastLock when
     * {@code context} is provided so Wi-Fi chipsets do not drop UDP broadcast/discovery replies.
     */
    @NonNull
    public static List<DiscoveredConsole> discoverBlocking(@Nullable Context context,
                                                           int timeoutMs,
                                                           @Nullable String targetName) {
        Map<String, DiscoveredConsole> foundByIp = new LinkedHashMap<>();
        String normalizedTarget = normalizeName(targetName);

        WifiManager.MulticastLock multicastLock = null;
        if (context != null && Build.VERSION.SDK_INT <= Build.VERSION_CODES.TIRAMISU) {
            try {
                WifiManager wm = (WifiManager) context.getApplicationContext()
                        .getSystemService(Context.WIFI_SERVICE);
                if (wm != null) {
                    multicastLock = wm.createMulticastLock("ArtemisPsLanDiscovery");
                    multicastLock.setReferenceCounted(false);
                    multicastLock.acquire();
                }
            } catch (Throwable ignored) {
                multicastLock = null;
            }
        }

        DatagramSocket socket = null;
        try {
            socket = new DatagramSocket(null);
            socket.setReuseAddress(true);
            socket.setBroadcast(true);
            socket.bind(new InetSocketAddress(0));
            socket.setSoTimeout(350);

            List<InetAddress> broadcastAddrs = collectBroadcastAddresses();
            long deadline = System.currentTimeMillis() + Math.max(500, timeoutMs);
            long lastProbeMs = 0L;

            byte[] buf = new byte[1024];
            DatagramPacket packet = new DatagramPacket(buf, buf.length);

            while (System.currentTimeMillis() < deadline) {
                long now = System.currentTimeMillis();
                if (now - lastProbeMs >= 500) {
                    for (InetAddress bcast : broadcastAddrs) {
                        sendProbe(socket, PROBE_PS5, bcast, PORT_PS5);
                        sendProbe(socket, PROBE_PS4, bcast, PORT_PS4);
                    }
                    lastProbeMs = now;
                }

                try {
                    packet.setLength(buf.length);
                    socket.receive(packet);
                    InetAddress src = packet.getAddress();
                    if (src == null) continue;
                    String ip = src.getHostAddress();
                    if (ip == null || ip.isEmpty()) continue;
                    String resp = new String(buf, 0, packet.getLength(), StandardCharsets.UTF_8);
                    DiscoveredConsole parsed = parseResponse(resp, ip);
                    if (parsed != null) {
                        foundByIp.put(ip, parsed);
                        if (!normalizedTarget.isEmpty() && normalizeName(parsed.name).equals(normalizedTarget)) {
                            // Exact name match found — no need to keep waiting!
                            break;
                        }
                    }
                } catch (IOException ignoredTimeout) {
                    // Continue until deadline
                }
            }
        } catch (SocketException e) {
            LimeLog.w(TAG, "LAN discovery socket failed: " + e.getMessage());
        } finally {
            if (socket != null) {
                try {
                    socket.close();
                } catch (Exception ignored) {
                }
            }
            if (multicastLock != null) {
                try {
                    if (multicastLock.isHeld()) {
                        multicastLock.release();
                    }
                } catch (Throwable ignored) {
                }
            }
        }

        return new ArrayList<>(foundByIp.values());
    }

    /**
     * Finds the best LAN console matching a PSN console's name and platform.
     */
    @Nullable
    public static DiscoveredConsole matchConsole(@NonNull List<DiscoveredConsole> discovered,
                                                 @Nullable String targetName,
                                                 boolean targetIsPs5) {
        if (discovered.isEmpty()) return null;
        String normTarget = normalizeName(targetName);

        // 1. Exact case-insensitive / apostrophe-normalized name match
        if (!normTarget.isEmpty()) {
            for (DiscoveredConsole c : discovered) {
                if (normalizeName(c.name).equals(normTarget)) {
                    return c;
                }
            }
            // 2. Partial containment match on name + same platform
            for (DiscoveredConsole c : discovered) {
                if (c.isPs5() == targetIsPs5) {
                    String cn = normalizeName(c.name);
                    if (!cn.isEmpty() && (cn.contains(normTarget) || normTarget.contains(cn))) {
                        return c;
                    }
                }
            }
        }

        // 3. Only one console of the matching platform on LAN
        DiscoveredConsole singlePlatform = null;
        int platformMatches = 0;
        for (DiscoveredConsole c : discovered) {
            if (c.isPs5() == targetIsPs5) {
                singlePlatform = c;
                platformMatches++;
            }
        }
        if (platformMatches == 1) {
            return singlePlatform;
        }
        return null;
    }

    @Nullable
    public static DiscoveredConsole parseResponse(@NonNull String resp, @NonNull String ipAddress) {
        if (!resp.startsWith("HTTP/1.1")) {
            return null;
        }
        String hostName = null;
        String hostType = null;
        String hostId = null;
        String protoVersion = null;
        boolean standby = resp.contains("620");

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
        return new DiscoveredConsole(hostName, ipAddress, hostType, standby, hostId);
    }

    private static List<InetAddress> collectBroadcastAddresses() {
        List<InetAddress> addrs = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface iface = ifaces.nextElement();
                if (!iface.isUp() || iface.isLoopback()) continue;
                for (InterfaceAddress ia : iface.getInterfaceAddresses()) {
                    InetAddress bcast = ia.getBroadcast();
                    if (bcast instanceof Inet4Address) {
                        addrs.add(bcast);
                    }
                }
            }
        } catch (SocketException ignored) {
        }
        if (addrs.isEmpty()) {
            try {
                addrs.add(InetAddress.getByName("255.255.255.255"));
            } catch (Exception ignored) {
            }
        }
        return addrs;
    }

    private static void sendProbe(DatagramSocket socket, byte[] probe, InetAddress bcast, int port) {
        try {
            socket.send(new DatagramPacket(probe, probe.length, bcast, port));
        } catch (IOException ignored) {
        }
    }

    public static String normalizeName(@Nullable String name) {
        if (name == null) return "";
        return name.trim()
                .replace('\u2019', '\'')
                .replace('\u2018', '\'')
                .toLowerCase(Locale.US);
    }
}
