package io.mirofish.pocket;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import android.webkit.JavascriptInterface;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Locale;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Optional encrypted storage of API keys, one per server. Nothing here is ever logged. */
final class Vault {
    interface Keys {
        SecretKey get() throws Exception;
        void delete() throws Exception;
    }

    private static final class Keystore implements Keys {
        private static final String ALIAS = "pocket-api-keys";

        private static KeyStore store() throws Exception {
            KeyStore store = KeyStore.getInstance("AndroidKeyStore");
            store.load(null);
            return store;
        }

        @Override public SecretKey get() throws Exception {
            SecretKey key = (SecretKey) store().getKey(ALIAS, null);
            if (key != null) return key;
            KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            generator.init(new KeyGenParameterSpec.Builder(ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
            return generator.generateKey();
        }

        @Override public void delete() throws Exception { store().deleteEntry(ALIAS); }
    }

    private final SharedPreferences store;
    private final Keys keys;

    Vault(Context context) { this(context, new Keystore()); }

    Vault(Context context, Keys keys) {
        store = context.getSharedPreferences("vault", Context.MODE_PRIVATE);
        this.keys = keys;
    }

    static String origin(String endpoint) {
        try {
            URI uri = new URI(endpoint.trim());
            String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
            if (!scheme.equals("https") && !scheme.equals("http")) return null;
            int port = uri.getPort() >= 0 ? uri.getPort() : scheme.equals("https") ? 443 : 80;
            return scheme + "://" + uri.getHost().toLowerCase(Locale.ROOT) + ":" + port;
        } catch (Exception e) {
            return null;
        }
    }

    @JavascriptInterface public synchronized boolean save(String endpoint, String key) {
        String origin = origin(endpoint);
        if (origin == null || key == null || key.isEmpty()) return false;
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, keys.get());
            // Binding the server means a value moved to another entry will not decrypt.
            cipher.updateAAD(origin.getBytes(StandardCharsets.UTF_8));
            byte[] sealed = cipher.doFinal(key.getBytes(StandardCharsets.UTF_8));
            return store.edit().putString(origin, Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP)
                    + ":" + Base64.encodeToString(sealed, Base64.NO_WRAP)).commit();
        } catch (Exception e) {
            return false;
        }
    }

    @JavascriptInterface public synchronized String load(String endpoint) {
        String origin = origin(endpoint);
        String value = origin == null ? null : store.getString(origin, null);
        if (value == null) return "";
        try {
            String[] parts = value.split(":");
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, keys.get(), new GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)));
            cipher.updateAAD(origin.getBytes(StandardCharsets.UTF_8));
            return new String(cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    @JavascriptInterface public boolean has(String endpoint) { return !load(endpoint).isEmpty(); }

    @JavascriptInterface public synchronized void forget() {
        store.edit().clear().apply();
        try {
            keys.delete();
        } catch (Exception e) {
            // The encrypted values are already gone.
        }
    }
}
