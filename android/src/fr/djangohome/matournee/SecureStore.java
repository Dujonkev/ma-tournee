package fr.djangohome.matournee;

import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Chiffrement au repos (AES/GCM/NoPadding via Android Keystore) pour les données
 * sensibles stockées dans SharedPreferences (jeton HA, carnet de clients, file hors ligne).
 * Migre automatiquement les anciennes valeurs en clair sans perte de données.
 */
final class SecureStore {

    private static final String ANDROID_KEYSTORE = "AndroidKeyStore";
    private static final String KEY_ALIAS = "ma_tournee_aes_gcm_key";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final String PREFIX = "enc:v1:";
    private static final int GCM_IV_LEN = 12;
    private static final int GCM_TAG_BITS = 128;

    private SecureStore() { }

    private static synchronized SecretKey getOrCreateKey() throws Exception {
        KeyStore ks = KeyStore.getInstance(ANDROID_KEYSTORE);
        ks.load(null);
        KeyStore.Entry entry = ks.getEntry(KEY_ALIAS, null);
        if (entry instanceof KeyStore.SecretKeyEntry) {
            return ((KeyStore.SecretKeyEntry) entry).getSecretKey();
        }
        KeyGenerator gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE);
        KeyGenParameterSpec spec = new KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build();
        gen.init(spec);
        return gen.generateKey();
    }

    static String encrypt(String plaintext) throws Exception {
        Cipher cipher = Cipher.getInstance(TRANSFORMATION);
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey());
        byte[] iv = cipher.getIV();
        byte[] ciphertext = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
        byte[] combined = new byte[iv.length + ciphertext.length];
        System.arraycopy(iv, 0, combined, 0, iv.length);
        System.arraycopy(ciphertext, 0, combined, iv.length, ciphertext.length);
        return PREFIX + Base64.encodeToString(combined, Base64.NO_WRAP);
    }

    static String decrypt(String encoded) throws Exception {
        byte[] combined = Base64.decode(encoded.substring(PREFIX.length()), Base64.NO_WRAP);
        if (combined.length <= GCM_IV_LEN) {
            throw new IllegalArgumentException("Données chiffrées invalides");
        }
        byte[] iv = new byte[GCM_IV_LEN];
        byte[] ciphertext = new byte[combined.length - GCM_IV_LEN];
        System.arraycopy(combined, 0, iv, 0, GCM_IV_LEN);
        System.arraycopy(combined, GCM_IV_LEN, ciphertext, 0, ciphertext.length);
        Cipher cipher = Cipher.getInstance(TRANSFORMATION);
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), new GCMParameterSpec(GCM_TAG_BITS, iv));
        return new String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8);
    }

    /**
     * Lit une valeur chiffrée ; si elle est encore en clair (ancienne version),
     * la chiffre sur place pour migrer sans perte de données.
     */
    static String getString(SharedPreferences prefs, String key) {
        String raw = prefs.getString(key, "");
        if (raw == null || raw.isEmpty()) return "";
        if (raw.startsWith(PREFIX)) {
            try {
                return decrypt(raw);
            } catch (Exception e) {
                return "";
            }
        }
        try {
            prefs.edit().putString(key, encrypt(raw)).apply();
        } catch (Exception ignored) { }
        return raw;
    }

    /** Enregistre une valeur chiffrée dans SharedPreferences. */
    static void putString(SharedPreferences prefs, String key, String value) throws Exception {
        if (value == null || value.isEmpty()) {
            prefs.edit().remove(key).apply();
            return;
        }
        prefs.edit().putString(key, encrypt(value)).apply();
    }
}
