package com.example.ptt.settings;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

public final class SecureApiKeyStore {

    private static final String ANDROID_KEYSTORE = "AndroidKeyStore";
    private static final String KEY_ALIAS = "mobile_digitization_api_key";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final String ENCRYPTED_KEY = "encrypted_api_key";
    private static final int GCM_TAG_LENGTH_BITS = 128;
    private static final int IV_LENGTH_BYTES = 12;

    private final SharedPreferences preferences;

    public SecureApiKeyStore(Context context) {
        preferences = context.getApplicationContext().getSharedPreferences(
                SettingsActivity.PREFS_NAME,
                Context.MODE_PRIVATE
        );
    }

    public void migrateLegacyPlainTextKey(String legacyKey) {
        if (legacyKey == null || legacyKey.trim().isEmpty()) {
            preferences.edit().remove(SettingsActivity.KEY_API_KEY).apply();
            return;
        }

        try {
            save(legacyKey);
        } catch (GeneralSecurityException ignored) {
            preferences.edit().remove(SettingsActivity.KEY_API_KEY).apply();
        }
    }

    public void save(String apiKey) throws GeneralSecurityException {
        if (apiKey == null || apiKey.isEmpty()) {
            clear();
            return;
        }

        Cipher cipher = Cipher.getInstance(TRANSFORMATION);
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey());

        byte[] iv = cipher.getIV();
        byte[] ciphertext = cipher.doFinal(
                apiKey.getBytes(StandardCharsets.UTF_8)
        );

        byte[] packed = new byte[IV_LENGTH_BYTES + ciphertext.length];
        System.arraycopy(iv, 0, packed, 0, iv.length);
        System.arraycopy(ciphertext, 0, packed, iv.length, ciphertext.length);

        preferences.edit()
                .putString(
                        ENCRYPTED_KEY,
                        Base64.encodeToString(packed, Base64.NO_WRAP)
                )
                .remove(SettingsActivity.KEY_API_KEY)
                .apply();
    }

    public String load() throws GeneralSecurityException {
        String stored = preferences.getString(ENCRYPTED_KEY, "");
        if (stored.isEmpty()) {
            return "";
        }

        byte[] packed = Base64.decode(stored, Base64.NO_WRAP);
        if (packed.length <= IV_LENGTH_BYTES) {
            clear();
            return "";
        }

        byte[] iv = new byte[IV_LENGTH_BYTES];
        byte[] ciphertext = new byte[packed.length - IV_LENGTH_BYTES];
        System.arraycopy(packed, 0, iv, 0, IV_LENGTH_BYTES);
        System.arraycopy(packed, IV_LENGTH_BYTES, ciphertext, 0, ciphertext.length);

        Cipher cipher = Cipher.getInstance(TRANSFORMATION);
        GCMParameterSpec parameterSpec = new GCMParameterSpec(
                GCM_PARAMETER_LENGTH_BITS,
                iv
        );
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), parameterSpec);

        return new String(
                cipher.doFinal(ciphertext),
                StandardCharsets.UTF_8
        );
    }

    public void clear() {
        preferences.edit()
                .remove(ENCRYPTED_KEY)
                .remove(SettingsActivity.KEY_API_KEY)
                .apply();
    }

    private static final int GCM_PARAMETER_LENGTH_BITS = GCM_TAG_LENGTH_BITS;

    private SecretKey getOrCreateSecretKey() throws GeneralSecurityException {
        KeyStore keyStore = KeyStore.getInstance(ANDROID_KEYSTORE);
        try {
            keyStore.load(null);
        } catch (java.io.IOException error) {
            throw new GeneralSecurityException(
                    "Не удалось загрузить Android Keystore",
                    error
            );
        }

        KeyStore.Entry entry = keyStore.getEntry(KEY_ALIAS, null);
        if (entry instanceof KeyStore.SecretKeyEntry) {
            return ((KeyStore.SecretKeyEntry) entry).getSecretKey();
        }

        KeyGenerator keyGenerator = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES,
                ANDROID_KEYSTORE
        );
        keyGenerator.init(
                new KeyGenParameterSpec.Builder(
                        KEY_ALIAS,
                        KeyProperties.PURPOSE_ENCRYPT
                                | KeyProperties.PURPOSE_DECRYPT
                )
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .build()
        );
        return keyGenerator.generateKey();
    }
}
