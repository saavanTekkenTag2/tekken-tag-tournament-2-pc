package com.saavan.ttt2;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import android.util.Log;

import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * r47 online (port/android/runtime/netbridge_android.cpp calls these from the game's threads):
 *  - TLS sockets to the online server, checked like a browser checks a site (the phone's certificate authorities and
 *    the server's host name). The game speaks WebSocket and the server protocol over them (community_tls_android.cpp).
 *  - The phone's player key (Android Keystore, ECDSA P-256; the private key never leaves the keystore): the player id
 *    and the signed login ticket a server checks (server/PROTOCOL.md "Device logins").
 */
public final class NetBridge {
    private static final String TAG = "TTT2Net";
    private static final ConcurrentHashMap<Integer, SSLSocket> SOCKETS = new ConcurrentHashMap<>();
    private static final AtomicInteger NEXT = new AtomicInteger(1);
    private static final ThreadLocal<String> ERROR = new ThreadLocal<>();
    private static final String KEY_ALIAS = "ttt2-device-key";
    private static final SecureRandom RANDOM = new SecureRandom();

    private NetBridge() {}

    /** The last error on this thread ("" = none). */
    public static String lastError() { String e = ERROR.get(); return e == null ? "" : e; }

    /** Connects, runs the TLS handshake and checks the certificate for `host`. A handle (> 0), or 0 (lastError). */
    public static int open(String host, int port, int timeoutMs) {
        Socket raw = null;
        try {
            raw = new Socket();
            raw.connect(new InetSocketAddress(host, port), Math.max(1000, timeoutMs));
            raw.setTcpNoDelay(true);
            raw.setSoTimeout(Math.max(1000, timeoutMs));
            SSLSocket s = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault()).createSocket(raw, host, port, true);
            SSLParameters p = s.getSSLParameters();
            p.setEndpointIdentificationAlgorithm("HTTPS");     // the certificate must be for this host name
            s.setSSLParameters(p);
            s.startHandshake();
            int h = NEXT.getAndIncrement();
            SOCKETS.put(h, s);
            return h;
        } catch (Throwable t) {
            ERROR.set(t.getClass().getSimpleName() + ": " + t.getMessage());
            Log.w(TAG, "open " + host + ":" + port + " failed", t);
            try { if (raw != null) raw.close(); } catch (Throwable ignored) {}
            return 0;
        }
    }

    /** Read timeout in ms (0 = wait for ever). */
    public static boolean setTimeout(int h, int ms) {
        SSLSocket s = SOCKETS.get(h);
        if (s == null) return false;
        try { s.setSoTimeout(Math.max(0, ms)); return true; } catch (Throwable t) { return false; }
    }

    /** Blocks for bytes: > 0 read, 0 the server closed, -1 error, -2 timed out. */
    public static int read(int h, byte[] buf) {
        SSLSocket s = SOCKETS.get(h);
        if (s == null) return -1;
        try {
            InputStream in = s.getInputStream();
            int n = in.read(buf, 0, buf.length);
            return n < 0 ? 0 : n;
        } catch (SocketTimeoutException t) {
            return -2;
        } catch (Throwable t) {
            ERROR.set(t.getClass().getSimpleName() + ": " + t.getMessage());
            return -1;
        }
    }

    public static boolean write(int h, byte[] data) {
        SSLSocket s = SOCKETS.get(h);
        if (s == null) return false;
        try {
            OutputStream out = s.getOutputStream();
            out.write(data);
            out.flush();
            return true;
        } catch (Throwable t) {
            ERROR.set(t.getClass().getSimpleName() + ": " + t.getMessage());
            return false;
        }
    }

    /** Closes the socket (a read blocked in another thread returns). */
    public static void close(int h) {
        SSLSocket s = SOCKETS.remove(h);
        if (s != null) try { s.close(); } catch (Throwable ignored) {}
    }

    // ---------------------------------------------------------------- the player key

    private static byte[] publicKey;          // 65 bytes: 04 | X | Y
    private static PrivateKey privateKey;

    private static synchronized boolean loadKey() {
        if (privateKey != null) return true;
        try {
            KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
            ks.load(null);
            if (!ks.containsAlias(KEY_ALIAS)) {
                KeyPairGenerator g = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore");
                g.initialize(new KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_SIGN)
                        .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
                        .setDigests(KeyProperties.DIGEST_SHA256)
                        .build());
                g.generateKeyPair();
            }
            ECPublicKey pub = (ECPublicKey) ks.getCertificate(KEY_ALIAS).getPublicKey();
            byte[] raw = new byte[65];
            raw[0] = 4;
            fixed32(pub.getW().getAffineX(), raw, 1);
            fixed32(pub.getW().getAffineY(), raw, 33);
            privateKey = (PrivateKey) ks.getKey(KEY_ALIAS, null);
            publicKey = raw;
            return privateKey != null;
        } catch (Throwable t) {
            ERROR.set("player key: " + t.getClass().getSimpleName() + ": " + t.getMessage());
            Log.e(TAG, "player key unavailable", t);
            return false;
        }
    }

    private static void fixed32(BigInteger v, byte[] out, int at) {
        byte[] b = v.toByteArray();                  // big-endian, maybe a leading 0 or shorter
        int n = Math.min(b.length, 32);
        System.arraycopy(b, b.length - n, out, at + 32 - n, n);
    }

    /** The player id as 16 lower-case hex digits: 0C70 + the first 6 bytes of SHA-256(public key); "" = no key. */
    public static String deviceId() {
        if (!loadKey()) return "";
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(publicKey);
            long v = 0x0C70L << 48;
            for (int i = 0; i < 6; i++) v |= (long) (h[i] & 0xFF) << (8 * (5 - i));
            return String.format("%016x", v);
        } catch (Throwable t) {
            return "";
        }
    }

    private static String b64(byte[] b) { return Base64.encodeToString(b, Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP); }

    /** "dev1:<public key>:<unix seconds>:<nonce>:<signature r|s>" for this server identity; "" = none (lastError). */
    public static String deviceTicket(String identity) {
        String id = deviceId();
        if (id.isEmpty()) return "";
        try {
            long unix = System.currentTimeMillis() / 1000L;
            byte[] nonceBytes = new byte[16];
            RANDOM.nextBytes(nonceBytes);
            String nonce = b64(nonceBytes);
            String message = "ttt2-dev1\n" + identity + "\n" + id + "\n" + unix + "\n" + nonce;
            Signature s = Signature.getInstance("SHA256withECDSA");
            s.initSign(privateKey);
            s.update(message.getBytes(StandardCharsets.UTF_8));
            byte[] rs = derToRaw(s.sign());
            if (rs == null) { ERROR.set("player key: odd signature"); return ""; }
            return "dev1:" + b64(publicKey) + ":" + unix + ":" + nonce + ":" + b64(rs);
        } catch (Throwable t) {
            ERROR.set("sign: " + t.getClass().getSimpleName() + ": " + t.getMessage());
            Log.e(TAG, "device ticket failed", t);
            return "";
        }
    }

    /** ECDSA DER (SEQUENCE { INTEGER r, INTEGER s }) to r | s, 32 bytes each. */
    static byte[] derToRaw(byte[] der) {
        try {
            int at = 0;
            if (der[at++] != 0x30) return null;
            int len = der[at++] & 0xFF;
            if (len > 0x80) at += len - 0x80;      // long form (not for P-256, but harmless)
            byte[] out = new byte[64];
            for (int k = 0; k < 2; k++) {
                if (der[at++] != 0x02) return null;
                int n = der[at++] & 0xFF;
                int start = at, count = n;
                while (count > 32 && der[start] == 0) { start++; count--; }
                if (count > 32) return null;
                System.arraycopy(der, start, out, k * 32 + 32 - count, count);
                at += n;
            }
            return out;
        } catch (Throwable t) {
            return null;
        }
    }
}
