package io.mirofish.pocket;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.UnknownHostException;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.regex.Pattern;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * Certificates that no authority signed, accepted by the user for one server on the local network each.
 * Afterwards that server has to show exactly this certificate.
 */
final class Trust {
    /** An address, a name without a dot, or an ending that no public name has (RFC 6762 appendix G and RFC 8375). */
    private static final Pattern LOCAL_NAME = Pattern.compile("\\[.+]|[0-9.]+|[^.]+"
            + "|.+\\.(local|localdomain|lan|home|home\\.arpa|internal|intranet|corp|private)", Pattern.CASE_INSENSITIVE);
    private static volatile SharedPreferences store;

    private Trust() {}

    static void load(Context context) { store = context.getSharedPreferences("certificates", Context.MODE_PRIVATE); }

    /** The fingerprint accepted for this server, or null. */
    static String accepted(URI uri) {
        SharedPreferences saved = store;
        return saved == null ? null : saved.getString(Vault.origin(uri.toString()), null);
    }

    static boolean accept(URI uri, String fingerprint) {
        SharedPreferences saved = store;
        return saved != null && local(uri) && saved.edit().putString(Vault.origin(uri.toString()), fingerprint).commit();
    }

    static void forget() {
        SharedPreferences saved = store;
        if (saved != null) saved.edit().clear().apply();
    }

    /**
     * Outside the local network an unknown certificate may be somebody listening in, so it cannot be accepted there.
     * The address alone does not tell: whoever answers for the router can send a public name to a machine next door.
     */
    static boolean local(URI uri) {
        if (!localName(uri.getHost())) return false;
        try {
            for (InetAddress address : InetAddress.getAllByName(uri.getHost()))
                if (!ModelClient.local(address)) return false;
            return true;
        } catch (UnknownHostException e) {
            return false;
        }
    }

    static boolean localName(String host) { return host != null && LOCAL_NAME.matcher(host).matches(); }

    /** Lets a connection through only when the server shows the accepted certificate. The name in it does not matter. */
    static void only(HttpsURLConnection connection, String fingerprint) throws GeneralSecurityException {
        connection.setSSLSocketFactory(tls(certificate -> {
            if (!fingerprint(certificate).equals(fingerprint)) throw new CertificateException("not the accepted certificate");
        }).getSocketFactory());
        connection.setHostnameVerifier((host, session) -> {
            try {
                return fingerprint(session.getPeerCertificates()[0]).equals(fingerprint);
            } catch (SSLException | CertificateException e) {
                return false;
            }
        });
    }

    /** The fingerprint of the certificate a server shows, or "". Breaks off before anything is sent to it. */
    static String shown(URI uri) {
        String[] seen = {""};
        try (Socket socket = new Socket()) {
            SSLContext tls = tls(certificate -> {
                seen[0] = fingerprint(certificate);
                throw new CertificateException("only looking");
            });
            int port = uri.getPort() < 0 ? 443 : uri.getPort();
            socket.connect(new InetSocketAddress(uri.getHost(), port), 15000);
            socket.setSoTimeout(15000);
            ((SSLSocket) tls.getSocketFactory().createSocket(socket, uri.getHost(), port, true)).startHandshake();
        } catch (IOException | GeneralSecurityException | RuntimeException expected) {
            // The handshake always fails. What matters is whether a certificate came along.
        }
        return seen[0];
    }

    private interface Check { void run(X509Certificate certificate) throws CertificateException; }

    @android.annotation.SuppressLint("CustomX509TrustManager")
    private static SSLContext tls(Check check) throws GeneralSecurityException {
        SSLContext tls = SSLContext.getInstance("TLS");
        tls.init(null, new TrustManager[]{new X509TrustManager() {
            @Override public void checkClientTrusted(X509Certificate[] chain, String type) throws CertificateException {
                throw new CertificateException();
            }
            @Override public void checkServerTrusted(X509Certificate[] chain, String type) throws CertificateException {
                check.run(chain[0]);
            }
            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        }}, null);
        return tls;
    }

    /** Written the way openssl prints it, so that the two can be compared. */
    private static String fingerprint(Certificate certificate) throws CertificateException {
        try {
            StringBuilder text = new StringBuilder();
            for (byte b : MessageDigest.getInstance("SHA-256").digest(certificate.getEncoded()))
                text.append(text.length() == 0 ? "" : ":").append(String.format("%02X", b));
            return text.toString();
        } catch (GeneralSecurityException e) {
            throw new CertificateException(e);
        }
    }
}
