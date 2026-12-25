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
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Map<String, byte[]> KEYS = new ConcurrentHashMap<>();

    private MaskingService() {}

    /** Registers a 256-bit key derived from a secret supplied by config/secret resolution. */
    public static void setKey(String keyId, String secret) {
        if (keyId == null || keyId.isBlank() || secret == null || secret.isBlank())
            throw new IllegalArgumentException("key id and secret are required");
        try {
            KEYS.put(keyId, MessageDigest.getInstance("SHA-256")
                    .digest(secret.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new MaskingException("cannot derive masking key", e);
        }
    }

    public static void removeKey(String keyId) { KEYS.remove(keyId); }

    public static boolean hasKey(String keyId) { return keyId != null && KEYS.containsKey(keyId); }

    public static String encrypt(String keyId, String plaintext) {
        byte[] key = requireKey(keyId);
        try {
            byte[] iv = new byte[GCM_IV_BYTES];
            RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(GCM_TAG_BITS, iv));
            cipher.updateAAD(keyId.getBytes(StandardCharsets.UTF_8));
            byte[] ct = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] all = new byte[iv.length + ct.length];
            System.arraycopy(iv, 0, all, 0, iv.length);
            System.arraycopy(ct, 0, all, iv.length, ct.length);
            return "v1:" + keyId + ":" + Base64.getEncoder().encodeToString(all);
        } catch (Exception e) {
            throw new MaskingException("encryption failed for key " + keyId, e);
        }
    }

    public static String decrypt(String keyId, String stored) {
        byte[] key = requireKey(keyId);
        if (stored == null || !stored.startsWith("v1:" + keyId + ":"))
            throw new MaskingException("invalid ciphertext envelope for key " + keyId);
        try {
            String payload = stored.substring(("v1:" + keyId + ":").length());
            byte[] all;
            try { all = Base64.getDecoder().decode(payload); }
            catch (IllegalArgumentException e) {
                throw new MaskingException("invalid ciphertext encoding for key " + keyId, e);
            }
            if (!Base64.getEncoder().encodeToString(all).equals(payload)
                    || all.length <= GCM_IV_BYTES)
                throw new MaskingException("invalid ciphertext encoding for key " + keyId);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(GCM_TAG_BITS, all, 0, GCM_IV_BYTES));
            cipher.updateAAD(keyId.getBytes(StandardCharsets.UTF_8));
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
        byte[] key = requireKey(keyId);
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            byte[] digest = mac.doFinal((keyId + ":" + plaintext).getBytes(StandardCharsets.UTF_8));
            byte[] truncated = java.util.Arrays.copyOf(digest, 16);
            return "t1:" + keyId + ":" + Base64.getEncoder().encodeToString(truncated);
        } catch (Exception e) {
            throw new MaskingException("tokenization failed for key " + keyId, e);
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
        requireKey(f.keyId); // fail closed for both encryption and tokenization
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

    private static byte[] requireKey(String keyId) {
        byte[] key = keyId == null ? null : KEYS.get(keyId);
        if (key == null) throw new MaskingException("missing masking key: " + keyId);
        return key;
    }
}
