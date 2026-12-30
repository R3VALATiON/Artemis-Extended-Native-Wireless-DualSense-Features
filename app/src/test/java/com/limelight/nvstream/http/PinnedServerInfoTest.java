package com.limelight.nvstream.http;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.limelight.TestLogSuppressor;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.Date;
import java.util.concurrent.atomic.AtomicInteger;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;

import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.ContentSigner;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.junit.After;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/**
 * NEW-C4 end-to-end: a pinned host that presents a different certificate must fail closed.
 * Before the fix the certificate mismatch was converted into a 401 -> cleartext serverinfo
 * fallback, which made a paired PC report PairStatus=0 (unpaired).
 *
 * Uses tiny plain-socket HTTP/HTTPS responders because android.jar does not expose
 * com.sun.net.httpserver to Android unit-test compilation.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = {33})
public class PinnedServerInfoTest {
    private static X509Certificate certA;
    private static X509Certificate certB;
    private static PrivateKey keyA;
    private static PrivateKey keyB;

    private ServerSocket http;
    private SSLServerSocket https;
    private volatile boolean running = true;
    private final AtomicInteger httpHits = new AtomicInteger();
    private final AtomicInteger httpsHits = new AtomicInteger();
    private volatile int httpsStatus = 200;
    private volatile String httpsHostName = "HTTPS Host";

    @BeforeClass
    public static void createKeys() throws Exception {
        TestLogSuppressor.install();
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair a = generator.generateKeyPair();
        KeyPair b = generator.generateKeyPair();
        certA = selfSigned(a, "Artemis Client Host A");
        certB = selfSigned(b, "Artemis Server Host B");
        keyA = a.getPrivate();
        keyB = b.getPrivate();
    }

    @Before
    public void startServers() throws Exception {
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        http = new ServerSocket(0, 50, loopback);
        http.setSoTimeout(200);
        https = (SSLServerSocket) serverSslContext().getServerSocketFactory()
                .createServerSocket(0, 50, loopback);
        https.setSoTimeout(200);
        startAcceptLoop(http, false);
        startAcceptLoop(https, true);
    }

    @After
    public void stopServers() throws IOException {
        running = false;
        if (http != null) http.close();
        if (https != null) https.close();
    }

    private void startAcceptLoop(final ServerSocket server, final boolean tls) {
        Thread thread = new Thread(() -> {
            while (running) {
                try (Socket socket = server.accept()) {
                    socket.setSoTimeout(3000);
                    handle(socket, tls);
                } catch (SocketTimeoutException e) {
                    // poll the running flag
                } catch (IOException e) {
                    // a rejected TLS handshake or a closed server ends this iteration
                }
            }
        }, tls ? "pinned-test-https" : "pinned-test-http");
        thread.setDaemon(true);
        thread.start();
    }

    private void handle(Socket socket, boolean tls) throws IOException {
        InputStream in = socket.getInputStream();
        StringBuilder header = new StringBuilder();
        int b;
        while ((b = in.read()) != -1) {
            header.append((char) b);
            if (header.length() >= 4 && header.substring(header.length() - 4).equals("\r\n\r\n")) {
                break;
            }
        }
        if (!header.toString().startsWith("GET /serverinfo")) {
            return;
        }

        int status;
        String body;
        if (tls) {
            httpsHits.incrementAndGet();
            if (httpsStatus == 401) {
                status = 401;
                body = "Unauthorized";
            } else {
                status = 200;
                body = serverInfoXml(httpsHostName, "1");
            }
        } else {
            httpHits.incrementAndGet();
            status = 200;
            body = serverInfoXml("HTTP Host", "0");
        }

        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        String head = "HTTP/1.1 " + status + (status == 200 ? " OK" : " Unauthorized") + "\r\n"
                + "Content-Type: text/xml\r\n"
                + "Content-Length: " + bytes.length + "\r\n"
                + "Connection: close\r\n"
                + "\r\n";
        OutputStream out = socket.getOutputStream();
        out.write(head.getBytes(StandardCharsets.US_ASCII));
        out.write(bytes);
        out.flush();
    }

    private static X509Certificate selfSigned(KeyPair keyPair, String commonName) throws Exception {
        X500Name name = new X500Name("CN=" + commonName);
        Date notBefore = new Date(System.currentTimeMillis() - 24L * 60 * 60 * 1000);
        Date notAfter = new Date(System.currentTimeMillis() + 24L * 60 * 60 * 1000);
        JcaX509v3CertificateBuilder builder = new JcaX509v3CertificateBuilder(name,
                new BigInteger(64, new SecureRandom()), notBefore, notAfter, name,
                keyPair.getPublic());
        ContentSigner signer = new JcaContentSignerBuilder("SHA256withRSA")
                .build(keyPair.getPrivate());
        return new JcaX509CertificateConverter().getCertificate(builder.build(signer));
    }

    private static SSLContext serverSslContext() throws Exception {
        KeyStore ks = KeyStore.getInstance(KeyStore.getDefaultType());
        ks.load(null, null);
        ks.setKeyEntry("server", keyB, new char[0], new X509Certificate[] { certB });
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, new char[0]);
        // Uses the same TLS provider as the client under Robolectric (Conscrypt);
        // app/build.gradle opens java.net to unnamed modules for its server-side engine.
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(kmf.getKeyManagers(), null, null);
        return ctx;
    }

    private static String serverInfoXml(String hostName, String pairStatus) {
        return "<root status_code=\"200\">"
                + "<hostname>" + hostName + "</hostname>"
                + "<uniqueid>test-uuid</uniqueid>"
                + "<LocalIP>127.0.0.1</LocalIP>"
                + "<state>MJOLNIR</state>"
                + "<appversion>7.1.431.0</appversion>"
                + "<PairStatus>" + pairStatus + "</PairStatus>"
                + "</root>";
    }

    private static final LimelightCryptoProvider CLIENT_CRYPTO = new LimelightCryptoProvider() {
        @Override
        public X509Certificate getClientCertificate() {
            return certA;
        }

        @Override
        public PrivateKey getClientPrivateKey() {
            return keyA;
        }

        @Override
        public byte[] getPemEncodedClientCertificate() {
            return new byte[0];
        }

        @Override
        public String encodeBase64String(byte[] data) {
            return "";
        }
    };

    private NvHTTP client(X509Certificate pinned) throws IOException {
        return new NvHTTP(new ComputerDetails.AddressTuple("127.0.0.1", http.getLocalPort()),
                https.getLocalPort(), "testuniqueid", pinned, CLIENT_CRYPTO);
    }

    @Test
    public void certificateMismatchFailsClosedWithoutPlaintextFallback() throws Exception {
        // Pinned to A, the host serves B.
        IOException e = assertThrows(IOException.class, () -> client(certA).getServerInfo(true));
        assertTrue("expected a TLS failure, got: " + e, e.getMessage() != null);
        assertEquals("a certificate mismatch must not trigger cleartext serverinfo", 0, httpHits.get());
    }

    @Test
    public void certificateMismatchDoesNotReportAnUnpairedHost() throws Exception {
        assertThrows(IOException.class, () -> client(certA).getComputerDetails(true));
        assertEquals(0, httpHits.get());
    }

    @Test
    public void authenticated401OverPinnedTlsStillFallsBackToHttpForDisplayFields() throws Exception {
        httpsStatus = 401;
        String resp = client(certB).getServerInfo(true);
        assertTrue(resp.contains("HTTP Host"));
        assertEquals(1, httpHits.get());
        assertEquals(1, httpsHits.get());

        ComputerDetails details = client(certB).getComputerDetails(true);
        assertEquals(PairingManager.PairState.NOT_PAIRED, details.pairState);
        assertEquals("HTTP Host", details.name);
    }

    @Test
    public void matchingPinUsesHttpsWithoutTouchingHttp() throws Exception {
        String resp = client(certB).getServerInfo(true);
        assertTrue(resp.contains("HTTPS Host"));
        assertEquals(0, httpHits.get());
        assertEquals(1, httpsHits.get());

        ComputerDetails details = client(certB).getComputerDetails(true);
        assertEquals(PairingManager.PairState.PAIRED, details.pairState);
        assertEquals("HTTPS Host", details.name);
    }

    @Test
    public void hostWithoutPinContinuesToUseHttp() throws Exception {
        String resp = client(null).getServerInfo(true);
        assertTrue(resp.contains("HTTP Host"));
        assertEquals(1, httpHits.get());
        assertEquals(0, httpsHits.get());
    }

    @Test
    public void certificateMismatchIsReportedAsItsOwnPinnedMismatchType() throws Exception {
        NvHTTP http = client(certA);
        assertThrows(NvHTTP.PinnedCertificateMismatchException.class, () -> http.getServerInfo(true));
        assertEquals("a mismatch must not trigger cleartext serverinfo", 0, httpHits.get());
        // Repeated automatic requests stay fail-closed and keep reporting the mismatch.
        assertThrows(NvHTTP.PinnedCertificateMismatchException.class, () -> http.getPairState());
        assertThrows(NvHTTP.PinnedCertificateMismatchException.class, () -> http.getComputerDetails(true));
        assertEquals("a mismatch must not trigger cleartext serverinfo", 0, httpHits.get());
        assertEquals(0, httpsHits.get());
    }

    @Test
    public void explicitPairingServerInfoUsesPlainHttpOnly() throws Exception {
        String resp = client(certA).getServerInfoForPairing(true);
        assertTrue(resp.contains("HTTP Host"));
        assertEquals(1, httpHits.get());
        assertEquals("explicit pairing must not require trusting the stale pin", 0, httpsHits.get());
    }

    @Test
    public void pinningTheNewCertificateAfterRePairRestoresAutomaticHttpsRequests() throws Exception {
        NvHTTP http = client(certA);
        assertThrows(NvHTTP.PinnedCertificateMismatchException.class, () -> http.getServerInfo(true));

        // PairingManager fetched the host's current certificate B and pinned it.
        http.setServerCert(certB);

        assertTrue(http.getServerInfo(true).contains("HTTPS Host"));
        assertEquals(PairingManager.PairState.PAIRED, http.getPairState());
        assertEquals(0, httpHits.get());
    }
}
