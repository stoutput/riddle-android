package com.stoutput.riddleandroid;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** A settings draft. Only save() changes the diary's preferences. */
final class Config {
    static final String FULL = "RIDDLE_FULLSCREEN";
    private static final String LIST = "RIDDLE_ORACLES", ACTIVE = "RIDDLE_ORACLE_DEFAULT";
    private static final String KEY = "RIDDLE_OPENAI_KEY", BASE = "RIDDLE_OPENAI_BASE",
            MODEL = "RIDDLE_OPENAI_MODEL", STYLE = "RIDDLE_REPLY_STYLE",
            REASON = "RIDDLE_OPENAI_REASONING", MAX = "RIDDLE_OPENAI_MAX_TOKENS",
            MEMORY = "RIDDLE_MEMORY", TZ = "RIDDLE_TZ_OFFSET";
    private static final String ALIAS = "riddle.oracle.wrapping", PREFIX = "enc:v1:";

    static final class Oracle {
        final String id, endpoint, key, model;
        Oracle(String id, String endpoint, String key, String model) {
            this.id = id;
            this.endpoint = endpoint;
            this.key = key;
            this.model = model;
        }
    }

    final ArrayList<Oracle> profiles = new ArrayList<>();
    Oracle active;
    boolean fullscreen, fade, memory;
    String reasoning, maxTokens, offset;

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("riddle", Context.MODE_PRIVATE);
    }

    static String get(Context c, String name, String fallback) {
        return prefs(c).getString(name, fallback);
    }

    static boolean fullscreen(Context c) {
        return !"off".equals(get(c, FULL, prefs(c).getBoolean("fullscreen", true) ? "on" : "off"));
    }

    static boolean needsMigration(Context c) {
        return prefs(c).contains(KEY);
    }

    Config(Context c) {
        fullscreen = fullscreen(c);
        fade = "fade".equals(get(c, STYLE, "handwrite"));
        memory = !"off".equals(get(c, MEMORY, "on"));
        reasoning = get(c, REASON, "");
        maxTokens = get(c, MAX, "2000");
        offset = get(c, TZ, "");
        String selected = get(c, ACTIVE, "");
        for (String row : get(c, LIST, "").split("\n")) {
            String[] parts = row.split("\t", -1);
            if (parts.length != 4) continue;
            Oracle o = new Oracle(parts[0], parts[1], parts[2].replace("\\\\", "\\"), parts[3]);
            profiles.add(o);
            if (active == null || selected.equals(o.id)) active = o;
        }
        if (profiles.isEmpty() && prefs(c).contains(KEY)) {
            active = new Oracle(UUID.randomUUID().toString(), get(c, BASE, "https://api.openai.com/v1"),
                    get(c, KEY, ""), get(c, MODEL, "gpt-4o-mini"));
            profiles.add(active);
        }
    }

    // Use the same envelope and alias as the tablet's original profiles.
    private static SecretKey wrappingKey() throws GeneralSecurityException, IOException {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        SecretKey key = (SecretKey) store.getKey(ALIAS, null);
        if (key != null) return key;
        KeyGenerator generator = KeyGenerator.getInstance("AES", "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes("GCM").setEncryptionPaddings("NoPadding").build());
        return generator.generateKey();
    }

    private static String seal(Context c, String key) throws GeneralSecurityException, IOException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, wrappingKey());
        byte[] iv = cipher.getIV();
        byte[] encrypted = cipher.doFinal(key.getBytes(StandardCharsets.UTF_8));
        String sealed = PREFIX + Base64.encodeToString(iv, Base64.NO_WRAP) + ":"
                + Base64.encodeToString(encrypted, Base64.NO_WRAP);
        verify(c, sealed, key);
        return sealed;
    }

    private static void verify(Context c, String sealed, String expected)
            throws GeneralSecurityException, IOException {
        String recovered = open(c, sealed);
        if (recovered.isEmpty() || (!expected.isEmpty() && !expected.equals(recovered))) {
            throw new GeneralSecurityException("Key verification failed");
        }
    }

    private static String open(Context c, String value) throws GeneralSecurityException, IOException {
        if (!value.startsWith(PREFIX)) return value;
        String[] parts = value.substring(PREFIX.length()).split(":", 2);
        if (parts.length != 2) throw new IOException("Invalid stored key");
        GCMParameterSpec spec = new GCMParameterSpec(128, Base64.decode(parts[0], Base64.DEFAULT));
        byte[] data = Base64.decode(parts[1], Base64.DEFAULT);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        try {
            cipher.init(Cipher.DECRYPT_MODE, wrappingKey(), spec);
            return new String(cipher.doFinal(data), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IOException | java.security.ProviderException e) {
            // Older tablets stored their fallback wrapping key separately.
            String legacy = c.getSharedPreferences("riddle-secrets", Context.MODE_PRIVATE)
                    .getString("RIDDLE_WRAP_KEY", "");
            if (legacy.isEmpty()) legacy = get(c, "RIDDLE_WRAP_KEY", "");
            if (legacy.isEmpty()) throw e;
            cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(Base64.decode(legacy, Base64.DEFAULT), "AES"), spec);
            return new String(cipher.doFinal(data), StandardCharsets.UTF_8);
        }
    }

    // Profile actions are independent of the other fields on the Settings page.
    // Publish the new list to the UI only after the write succeeds.
    void changeProfile(Context c, Oracle old, Oracle replacement, String enteredKey)
            throws GeneralSecurityException, IOException {
        ArrayList<Oracle> next = new ArrayList<>(profiles);
        Oracle selected = active;
        if (replacement == null) {
            next.remove(old);
            if (selected == old) selected = next.isEmpty() ? null : next.get(0);
        } else {
            Oracle updated = replacement;
            if (!enteredKey.isEmpty()) {
                updated = new Oracle(replacement.id, replacement.endpoint, seal(c, enteredKey), replacement.model);
            } else {
                ApiKey.parse(open(c, updated.key));
            }
            if (old == null) next.add(updated);
            else next.set(next.indexOf(old), updated);
            if (selected == old || selected == null) selected = updated;
        }
        if (!profileEditor(c, next, selected).commit()) throw new IOException("Profile write failed");
        profiles.clear();
        profiles.addAll(next);
        active = selected;
    }

    private static SharedPreferences.Editor profileEditor(Context c, ArrayList<Oracle> profiles, Oracle active)
            throws GeneralSecurityException, IOException {
        StringBuilder rows = new StringBuilder();
        for (Oracle o : profiles) {
            String key = o.key.isEmpty() || o.key.startsWith(PREFIX) ? o.key : seal(c, o.key);
            rows.append(o.id).append('\t').append(o.endpoint).append('\t')
                    .append(key).append('\t').append(o.model).append('\n');
        }
        return prefs(c).edit().putString(LIST, rows.toString()).putString(ACTIVE, active == null ? "" : active.id)
                .remove(KEY).remove(BASE).remove(MODEL);
    }

    void save(Context c) throws GeneralSecurityException, IOException {
        profileEditor(c, profiles, active).remove("fullscreen")
                .putString(FULL, fullscreen ? "on" : "off")
                .putString(STYLE, fade ? "fade" : "handwrite").putString(MEMORY, memory ? "on" : "off")
                .putString(REASON, reasoning).putString(MAX, maxTokens).putString(TZ, offset).apply();
    }

    String engineSettings(Context c) throws GeneralSecurityException, IOException {
        StringBuilder out = new StringBuilder();
        if (active != null && !active.key.isEmpty()) {
            put(out, KEY, ApiKey.parse(open(c, active.key)));
            put(out, BASE, active.endpoint);
            put(out, MODEL, active.model);
        }
        return out.append(sharedSettings(c)).toString();
    }

    String sharedSettings(Context c) {
        StringBuilder out = new StringBuilder();
        put(out, STYLE, fade ? "fade" : "handwrite");
        put(out, REASON, reasoning);
        put(out, MAX, maxTokens);
        put(out, MEMORY, memory ? "on" : "off");
        put(out, TZ, offset);
        put(out, "RIDDLE_MEMORY_TURNS", get(c, "RIDDLE_MEMORY_TURNS", ""));
        put(out, "RIDDLE_LOG_FILE", new File(c.getFilesDir(), "riddle.log").getAbsolutePath());
        return out.toString();
    }

    private static void put(StringBuilder out, String key, String value) {
        out.append(key).append('=').append(value.replace('\n', ' ').replace('\r', ' ')).append('\n');
    }
}
