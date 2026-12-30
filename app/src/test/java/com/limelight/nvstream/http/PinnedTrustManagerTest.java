package com.limelight.nvstream.http;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigInteger;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Date;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSession;
import javax.net.ssl.X509TrustManager;

import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.ContentSigner;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * NEW-C4: after pairing, the pinned certificate must be authoritative in both TLS hooks.
 * A certificate that chains to a public CA but differs from the pin is an on-path substitution.
 */
public class PinnedTrustManagerTest {
    private static X509Certificate certA;
    private static X509Certificate certB;

    @BeforeClass
    public static void createCertificates() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        certA = selfSigned(generator.generateKeyPair(), "Artemis Test Host A");
        certB = selfSigned(generator.generateKeyPair(), "Artemis Test Host B");
        assertFalse(certA.equals(certB));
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

    private static final class Pin implements NvHTTP.PinSource {
        X509Certificate certificate;

        @Override
        public X509Certificate getPinnedCertificate() {
            return certificate;
        }
    }

    private static final class FakeSystemTrustManager implements X509TrustManager {
        boolean accept;
        boolean called;

        FakeSystemTrustManager(boolean accept) {
            this.accept = accept;
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) {
            throw new AssertionError("client certificates are not checked");
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType)
                throws CertificateException {
            called = true;
            if (!accept) {
                throw new CertificateException("system trust store rejected the chain");
            }
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }

    @Test
    public void pinnedLeafIsAcceptedEvenWhenSystemTrustStoreRejectsIt() throws Exception {
        FakeSystemTrustManager system = new FakeSystemTrustManager(false);
        Pin pin = new Pin();
        pin.certificate = certA;
        NvHTTP.PinnedTrustManager trust = new NvHTTP.PinnedTrustManager(system, pin);

        trust.checkServerTrusted(new X509Certificate[] { certA }, "RSA");
        assertFalse("system trust store must not be consulted for a pinned host", system.called);
    }

    @Test
    public void caTrustedLeafThatDiffersFromPinIsRejected() throws Exception {
        FakeSystemTrustManager system = new FakeSystemTrustManager(true);
        Pin pin = new Pin();
        pin.certificate = certA;
        NvHTTP.PinnedTrustManager trust = new NvHTTP.PinnedTrustManager(system, pin);

        CertificateException e = assertThrows(CertificateException.class,
                () -> trust.checkServerTrusted(new X509Certificate[] { certB }, "RSA"));
        assertTrue(e.getMessage().contains("mismatch"));
        assertFalse("system trust store must not be able to bypass the pin", system.called);
    }

    @Test
    public void pinnedLeafWithAdditionalChainCertificatesIsAccepted() throws Exception {
        FakeSystemTrustManager system = new FakeSystemTrustManager(false);
        Pin pin = new Pin();
        pin.certificate = certA;
        NvHTTP.PinnedTrustManager trust = new NvHTTP.PinnedTrustManager(system, pin);

        trust.checkServerTrusted(new X509Certificate[] { certA, certB }, "RSA");
        assertFalse(system.called);
    }

    @Test
    public void emptyChainIsRejectedWhenPinned() {
        FakeSystemTrustManager system = new FakeSystemTrustManager(true);
        Pin pin = new Pin();
        pin.certificate = certA;
        NvHTTP.PinnedTrustManager trust = new NvHTTP.PinnedTrustManager(system, pin);

        assertThrows(CertificateException.class,
                () -> trust.checkServerTrusted(new X509Certificate[0], "RSA"));
        assertFalse(system.called);
    }

    @Test
    public void withoutPinTheSystemTrustStoreIsAuthoritative() throws Exception {
        FakeSystemTrustManager accepting = new FakeSystemTrustManager(true);
        Pin pin = new Pin();
        NvHTTP.PinnedTrustManager trust = new NvHTTP.PinnedTrustManager(accepting, pin);

        trust.checkServerTrusted(new X509Certificate[] { certB }, "RSA");
        assertTrue("first contact must use the system trust store", accepting.called);

        FakeSystemTrustManager rejecting = new FakeSystemTrustManager(false);
        NvHTTP.PinnedTrustManager trust2 = new NvHTTP.PinnedTrustManager(rejecting, pin);
        assertThrows(CertificateException.class,
                () -> trust2.checkServerTrusted(new X509Certificate[] { certB }, "RSA"));
        assertTrue(rejecting.called);
    }

    @Test
    public void pinIsReadAtHandshakeTime() throws Exception {
        // PairingManager calls setServerCert() after the client has been constructed, so the
        // manager must look up the current pin on every handshake rather than caching it.
        FakeSystemTrustManager system = new FakeSystemTrustManager(true);
        Pin pin = new Pin();
        NvHTTP.PinnedTrustManager trust = new NvHTTP.PinnedTrustManager(system, pin);

        trust.checkServerTrusted(new X509Certificate[] { certB }, "RSA");
        assertTrue(system.called);

        pin.certificate = certA;
        system.called = false;
        assertThrows(CertificateException.class,
                () -> trust.checkServerTrusted(new X509Certificate[] { certB }, "RSA"));
        assertFalse(system.called);
        trust.checkServerTrusted(new X509Certificate[] { certA }, "RSA");
    }

    @Test
    public void hostnameVerifierAcceptsPinnedLeafForAnyHostname() throws Exception {
        Pin pin = new Pin();
        pin.certificate = certA;
        HostnameVerifier fallback = mock(HostnameVerifier.class);
        SSLSession session = mock(SSLSession.class);
        when(session.getPeerCertificates()).thenReturn(new Certificate[] { certA });
        NvHTTP.PinnedHostnameVerifier verifier = new NvHTTP.PinnedHostnameVerifier(pin, fallback);

        assertTrue(verifier.verify("192.168.2.214", session));
        assertTrue(verifier.verify("not-a-matching-host.example", session));
    }

    @Test
    public void hostnameVerifierRejectsDifferentLeafEvenWhenFallbackWouldAccept() throws Exception {
        Pin pin = new Pin();
        pin.certificate = certA;
        HostnameVerifier fallback = mock(HostnameVerifier.class);
        when(fallback.verify("host.example", mock(SSLSession.class))).thenReturn(true);
        SSLSession session = mock(SSLSession.class);
        when(session.getPeerCertificates()).thenReturn(new Certificate[] { certB });
        NvHTTP.PinnedHostnameVerifier verifier = new NvHTTP.PinnedHostnameVerifier(pin, fallback);

        assertFalse(verifier.verify("host.example", session));
        org.mockito.Mockito.verifyNoInteractions(fallback);
    }

    @Test
    public void hostnameVerifierRejectsUnverifiedPeerWhenPinned() throws Exception {
        Pin pin = new Pin();
        pin.certificate = certA;
        SSLSession session = mock(SSLSession.class);
        when(session.getPeerCertificates()).thenThrow(new SSLPeerUnverifiedException("no peer"));
        NvHTTP.PinnedHostnameVerifier verifier = new NvHTTP.PinnedHostnameVerifier(pin,
                mock(HostnameVerifier.class));

        assertFalse(verifier.verify("host.example", session));
    }

    @Test
    public void hostnameVerifierWithoutPinDelegatesToFallback() throws Exception {
        Pin pin = new Pin();
        SSLSession session = mock(SSLSession.class);
        HostnameVerifier fallback = new HostnameVerifier() {
            @Override
            public boolean verify(String hostname, SSLSession session) {
                return "good.example".equals(hostname);
            }
        };
        NvHTTP.PinnedHostnameVerifier verifier = new NvHTTP.PinnedHostnameVerifier(pin, fallback);

        assertTrue(verifier.verify("good.example", session));
        assertFalse(verifier.verify("bad.example", session));
    }
}
