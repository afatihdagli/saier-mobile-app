package eu.saier.mobile.concept;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import androidx.biometric.BiometricManager;
import androidx.biometric.BiometricPrompt;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.FragmentActivity;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Saved SDDB sign-in, only when the user asks for it.
 * The secret is encrypted with an AES-256-GCM key that lives in the Android Keystore (it never leaves the phone's
 * secure hardware) and is handed back only after the user confirms with fingerprint, face or the screen lock
 * (Android's own BiometricPrompt: the app never sees any biometric data).
 */
@CapacitorPlugin(name = "SecureLogin")
public class SecureLoginPlugin extends Plugin {
    private static final String ALIAS = "mpx_assist_login";
    private static final String PREFS = "mpx_assist_secure";
    private static final int AUTH = BiometricManager.Authenticators.BIOMETRIC_WEAK | BiometricManager.Authenticators.DEVICE_CREDENTIAL;

    private SharedPreferences prefs() {
        return getContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private SecretKey key() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias(ALIAS)) return ((KeyStore.SecretKeyEntry) ks.getEntry(ALIAS, null)).getSecretKey();
        KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        kg.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build());
        return kg.generateKey();
    }

    @PluginMethod
    public void status(PluginCall call) {
        BiometricManager bm = BiometricManager.from(getContext());
        JSObject r = new JSObject();
        r.put("available", bm.canAuthenticate(AUTH) == BiometricManager.BIOMETRIC_SUCCESS);
        r.put("biometric", bm.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK) == BiometricManager.BIOMETRIC_SUCCESS);
        r.put("saved", prefs().contains("data"));
        r.put("account", prefs().getString("account", ""));
        call.resolve(r);
    }

    @PluginMethod
    public void save(PluginCall call) {
        String secret = call.getString("secret");
        if (secret == null || secret.isEmpty()) {
            call.reject("Nothing to save", "EMPTY");
            return;
        }
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, key());
            byte[] ct = c.doFinal(secret.getBytes(StandardCharsets.UTF_8));
            prefs().edit()
                .putString("iv", Base64.encodeToString(c.getIV(), Base64.NO_WRAP))
                .putString("data", Base64.encodeToString(ct, Base64.NO_WRAP))
                .putString("account", call.getString("account", ""))
                .apply();
            call.resolve();
        } catch (Exception e) {
            call.reject("The phone could not store it: " + e.getMessage(), "STORE");
        }
    }

    @PluginMethod
    public void load(final PluginCall call) {
        final SharedPreferences p = prefs();
        if (!p.contains("data")) {
            call.reject("No saved sign-in", "NONE");
            return;
        }
        final String title = call.getString("title", "Sign in to SDDB");
        final String subtitle = call.getString("subtitle", "");
        getActivity().runOnUiThread(() -> {
            try {
                BiometricPrompt prompt = new BiometricPrompt((FragmentActivity) getActivity(), ContextCompat.getMainExecutor(getContext()),
                    new BiometricPrompt.AuthenticationCallback() {
                        @Override
                        public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                            try {
                                Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
                                c.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, Base64.decode(p.getString("iv", ""), Base64.NO_WRAP)));
                                String s = new String(c.doFinal(Base64.decode(p.getString("data", ""), Base64.NO_WRAP)), StandardCharsets.UTF_8);
                                JSObject r = new JSObject();
                                r.put("secret", s);
                                r.put("account", p.getString("account", ""));
                                call.resolve(r);
                            } catch (Exception e) {
                                call.reject("The saved sign-in could not be read: " + e.getMessage(), "READ");
                            }
                        }

                        @Override
                        public void onAuthenticationError(int code, CharSequence msg) {
                            boolean cancel = code == BiometricPrompt.ERROR_USER_CANCELED || code == BiometricPrompt.ERROR_CANCELED || code == BiometricPrompt.ERROR_NEGATIVE_BUTTON;
                            call.reject(String.valueOf(msg), cancel ? "CANCELLED" : "AUTH");
                        }
                    });
                BiometricPrompt.PromptInfo info = new BiometricPrompt.PromptInfo.Builder()
                    .setTitle(title)
                    .setSubtitle(subtitle)
                    .setAllowedAuthenticators(AUTH)
                    .build();
                prompt.authenticate(info);
            } catch (Exception e) {
                call.reject("The confirmation could not be shown: " + e.getMessage(), "AUTH");
            }
        });
    }

    @PluginMethod
    public void clear(PluginCall call) {
        prefs().edit().clear().apply();
        call.resolve();
    }
}
