package jodoo.core.security;

import jodoo.core.ir.AclService;
import jodoo.core.meta.FieldDef;
import jodoo.core.orm.Env;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * R35 field masking: read-path dynamic redaction plus at-rest AES-GCM envelope
 * encryption and deterministic HMAC tokenization. Keys are supplied explicitly
 * by the host/secret resolver; a missing key fails closed (never returns raw
 * ciphertext or plaintext).
 */
public final class MaskingService {
    public static final class MaskingException extends IllegalStateException {
        public MaskingException(String message) { super(message); }
        public MaskingException(String message, Throwable cause) { super(message, cause); }
    }

    private static final int GCM_IV_BYTES = 12;
    private static final int GCM_TAG_BITS = 128;
    private static final int MAX_ROTATE_ROWS = 10_000;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Map<String, byte[]> KEYS = new ConcurrentHashMap<>();
    private static final Map<String, String> ACTIVE = new ConcurrentHashMap<>();
    private static final Map<String, Integer> VERSIONS = new ConcurrentHashMap<>();

    private MaskingService() {}

    /** Registers a 256-bit key derived from a secret supplied by config/secret resolution. */
    public static void setKey(String keyId, String secret) {
        if (keyId == null || keyId.isBlank() || secret == null || secret.isBlank())
            throw new IllegalArgumentException("key id and secret are required");
        byte[] derived = derive(secret);
        String active = ACTIVE.get(keyId);
        if (active == null) {
            KEYS.put(keyId, derived);
            ACTIVE.put(keyId, keyId);
            VERSIONS.put(keyId, 1);
        } else {
            KEYS.put(active, derived);
        }
    }

    /**
     * Rotates a logical key to a new version while retaining every previous
     * version for decryption until migration completes. Returns the new version id.
     */
    public static String rotateKey(String keyId, String newSecret) {
        if (keyId == null || keyId.isBlank() || newSecret == null || newSecret.isBlank())
            throw new IllegalArgumentException("key id and secret are required");
        String current = ACTIVE.get(keyId);
        if (current == null) throw new MaskingException("missing masking key: " + keyId);
        byte[] derived = derive(newSecret);
        if (java.util.Arrays.equals(KEYS.get(current), derived))
            throw new MaskingException("rotation secret must differ from active key: " + keyId);
        int next = VERSIONS.getOrDefault(keyId, 1) + 1;
        String versionId = keyId + "-v" + next;
        KEYS.put(versionId, derived);
        ACTIVE.put(keyId, versionId);
        VERSIONS.put(keyId, next);
        return versionId;
    }

    /** Returns the active version id of a logical key (or the id itself for v1). */
    public static String currentKeyId(String keyId) {
        return keyId == null ? null : ACTIVE.getOrDefault(keyId, keyId);
    }

    /** Extracts the key version id from a stored envelope, or null when malformed. */
    public static String envelopeKeyId(String stored) {
        if (stored == null || !stored.startsWith("v1:")) return null;
        int end = stored.indexOf(':', 3);
        if (end <= 3 || end > 256) return null;
        String id = stored.substring(3, end);
        return id.matches("[A-Za-z0-9_.:-]+") ? id : null;
    }

    /** Returns whether a stored key version belongs to a logical key id. */
    public static boolean isKeyVersionOf(String keyId, String versionId) {
        return keyId != null && versionId != null
                && (versionId.equals(keyId) || versionId.startsWith(keyId + "-v"));
    }

    /**
     * Migrates encrypted rows of one field from an older key version to the
     * active version through {@link Env} writes, preserving undo/commit and ACL.
     * Rejects tokenized fields (tokens are not invertible) and non-superusers.
     */
    public static int rotateField(Env env, String model, String field, String fromVersion) throws Exception {
        if (env == null || env.uid != Env.SUPERUSER_ID)
            throw new MaskingException("key rotation requires superuser");
        jodoo.core.meta.Model m = env.reg.model(model);
        FieldDef f = m == null ? null : m.fields.get(field);
        if (f == null || !"encrypt".equals(f.protectMode))
            throw new MaskingException("only AES-GCM encrypted fields can be rotated: " + model + "." + field);
        String active = currentKeyId(f.keyId);
        requireKey(active);
        if (fromVersion != null && !isKeyVersionOf(f.keyId, fromVersion))
            throw new MaskingException("key version does not belong to " + f.keyId + ": " + fromVersion);
        List<Integer> ids = env.ids(model);
        int migrated = 0;
        for (Integer id : ids) {
            if (migrated >= MAX_ROTATE_ROWS) break;
            Object stored = env.store.getField(model, id, field);
            String version = stored == null ? null : envelopeKeyId(String.valueOf(stored));
            if (version == null || version.equals(active)) continue;
            if (!isKeyVersionOf(f.keyId, version)) continue;
            if (fromVersion != null && !version.equals(fromVersion)) continue;
            Object plaintext = env.readRaw(model, id, field);
            env.write(model, List.of(id), Map.of(field, plaintext));
            migrated++;
        }
        return migrated;
    }

    public static int rotateField(Env env, String model, String field) throws Exception {
        return rotateField(env, model, field, null);
    }

    public static void removeKey(String keyId) {
        if (keyId == null) return;
        ACTIVE.remove(keyId);
        VERSIONS.remove(keyId);
        for (String k : List.copyOf(KEYS.keySet()))
            if (k.equals(keyId) || isKeyVersionOf(keyId, k)) KEYS.remove(k);
        for (String active : List.copyOf(ACTIVE.keySet()))
            if (isKeyVersionOf(active, keyId)) {
                ACTIVE.remove(active);
                VERSIONS.remove(active);
            }
    }

    public static boolean hasKey(String keyId) {
        return keyId != null && KEYS.containsKey(currentKeyId(keyId));
    }

    public static String encrypt(String keyId, String plaintext) {
        String active = currentKeyId(keyId);
        byte[] key = requireKey(active);
        try {
            byte[] iv = new byte[GCM_IV_BYTES];
            RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(GCM_TAG_BITS, iv));
            cipher.updateAAD(active.getBytes(StandardCharsets.UTF_8));
            byte[] ct = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] all = new byte[iv.length + ct.length];
            System.arraycopy(iv, 0, all, 0, iv.length);
            System.arraycopy(ct, 0, all, iv.length, ct.length);
            return "v1:" + active + ":" + Base64.getEncoder().encodeToString(all);
        } catch (Exception e) {
            throw new MaskingException("encryption failed for key " + active, e);
        }
    }

    public static String decrypt(String keyId, String stored) {
        String version = envelopeKeyId(stored);
        if (version == null || !isKeyVersionOf(keyId, version))
            throw new MaskingException("invalid ciphertext envelope for key " + keyId);
        byte[] key = requireKey(version);
        String prefix = "v1:" + version + ":";
        try {
            String payload = stored.substring(prefix.length());
            byte[] all;
            try { all = Base64.getDecoder().decode(payload); }
            catch (IllegalArgumentException e) {
                throw new MaskingException("invalid ciphertext encoding for key " + version, e);
            }
            if (!Base64.getEncoder().encodeToString(all).equals(payload)
                    || all.length <= GCM_IV_BYTES)
                throw new MaskingException("invalid ciphertext encoding for key " + version);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(GCM_TAG_BITS, all, 0, GCM_IV_BYTES));
            cipher.updateAAD(version.getBytes(StandardCharsets.UTF_8));
            return new String(cipher.doFinal(all, GCM_IV_BYTES, all.length - GCM_IV_BYTES),
                    StandardCharsets.UTF_8);
        } catch (MaskingException e) {
            throw e;
        } catch (Exception e) {
            throw new MaskingException("decryption failed for key " + keyId, e);
        }
    }

    /** Deterministic keyed token suitable for equality indexing without storing plaintext. */
    public static String tokenize(String keyId, String plaintext) {
        String active = currentKeyId(keyId);
        byte[] key = requireKey(active);
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            byte[] digest = mac.doFinal((active + ":" + plaintext).getBytes(StandardCharsets.UTF_8));
            byte[] truncated = java.util.Arrays.copyOf(digest, 16);
            return "t1:" + active + ":" + Base64.getEncoder().encodeToString(truncated);
        } catch (Exception e) {
            throw new MaskingException("tokenization failed for key " + active, e);
        }
    }

    /** Applies at-rest protection on write; returns the value unchanged when none is configured. */
    public static Object protect(FieldDef f, Object value) {
        if (f == null || f.protectMode == null || value == null) return value;
        String text = String.valueOf(value);
        return switch (f.protectMode) {
            case "encrypt" -> encrypt(f.keyId, text);
            case "tokenize" -> tokenize(f.keyId, text);
            default -> throw new MaskingException("unknown protect mode: " + f.protectMode);
        };
    }

    /** Reverses AES-GCM envelope encryption on read; tokenized values stay opaque. */
    public static Object unprotect(FieldDef f, Object value) {
        if (f == null || f.protectMode == null || value == null) return value;
        requireKey(currentKeyId(f.keyId)); // fail closed for both encryption and tokenization
        return "encrypt".equals(f.protectMode) ? decrypt(f.keyId, String.valueOf(value)) : value;
    }

    /** Applies the field's dynamic mask policy for the caller's Env. */
    public static Object maskField(Env env, String model, String field, Object value) {
        if (value == null || env == null) return value;
        jodoo.core.meta.Model m = env.reg.model(model);
        FieldDef f = m == null ? null : m.fields.get(field);
        if (f == null) return value;
        String policy = f.maskPolicy;
        List<String> reveal = f.revealGroups;
        // Stored computed fields must not leak a masked dependency through their cached value.
        if ((policy == null || "none".equals(policy)) && f.compute != null && m != null) {
            for (String dep : f.depends) {
                FieldDef df = m.fields.get(dep);
                if (df != null && df.maskPolicy != null && !"none".equals(df.maskPolicy)
                        && !revealed(env, df)) {
                    policy = df.maskPolicy;
                    reveal = df.revealGroups;
                    break;
                }
            }
        }
        if (policy == null || "none".equals(policy)) return value;
        if (env.uid == Env.SUPERUSER_ID || AclService.groupAllowed(env, reveal))
            return value;
        return MaskFormatter.valueOf(policy.toUpperCase(Locale.ROOT)).mask(String.valueOf(value));
    }

    private static boolean revealed(Env env, FieldDef f) {
        if (env.uid == Env.SUPERUSER_ID) return true;
        return f.maskPolicy != null && AclService.groupAllowed(env, f.revealGroups);
    }

    /** Masks every declared field in a result row (used by read_group and reporting). */
    public static Map<String, Object> maskRow(Env env, String model, Map<String, Object> row) {
        if (row == null) return null;
        Map<String, Object> out = new LinkedHashMap<>(row.size() * 2);
        for (Map.Entry<String, Object> e : row.entrySet())
            out.put(e.getKey(), maskField(env, model, e.getKey(), e.getValue()));
        return out;
    }

    public enum MaskFormatter {
        PARTIAL, EMAIL, PHONE, CARD, FULL;

        String mask(String s) {
            return switch (this) {
                case FULL -> "******";
                case PARTIAL -> s.length() <= 4 ? "***" : s.substring(0, 2) + "***"
                        + s.substring(s.length() - 2);
                case EMAIL -> {
                    int at = s.indexOf('@');
                    if (at <= 0 || at == s.length() - 1) yield PARTIAL.mask(s);
                    yield s.charAt(0) + "***" + s.substring(at);
                }
                case PHONE -> {
                    StringBuilder digits = new StringBuilder();
                    for (int i = 0; i < s.length(); i++)
                        if (Character.isDigit(s.charAt(i))) digits.append(s.charAt(i));
                    String d = digits.toString();
                    yield d.length() < 4 ? "***" : "***-" + d.substring(d.length() - 4);
                }
                case CARD -> {
                    StringBuilder digits = new StringBuilder();
                    for (int i = 0; i < s.length(); i++)
                        if (Character.isDigit(s.charAt(i))) digits.append(s.charAt(i));
                    String d = digits.toString();
                    yield d.length() < 4 ? "****" : "****-****-****-" + d.substring(d.length() - 4);
                }
            };
        }
    }

    private static byte[] derive(String secret) {
        try {
            return MessageDigest.getInstance("SHA-256")
                    .digest(secret.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new MaskingException("cannot derive masking key", e);
        }
    }

    private static byte[] requireKey(String keyId) {
        byte[] key = keyId == null ? null : KEYS.get(keyId);
        if (key == null) throw new MaskingException("missing masking key: " + keyId);
        return key;
    }
}
