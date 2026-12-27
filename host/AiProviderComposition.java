package jodoo.host;

import jodoo.core.security.MaskingService;

/**
 * Host composition helper for the ai addon's R35 masking key. Provider
 * {@code access_token} fields declare {@code .protect("encrypt", "ai.provider.secret")};
 * the host registers that key from its secret source so stored provider tokens
 * are encrypted at rest and decryptable only by the runtime on a system Env.
 * Without key material the key stays unregistered and protected token access
 * fails closed instead of storing or returning plaintext.
 */
public final class AiProviderComposition {
    public static final String KEY_ID = "ai.provider.secret";
    public static final String KEY_ENV = "JODOO_AI_PROVIDER_SECRET_KEY";
    public static final int MAX_KEY_MATERIAL_LENGTH = 256;

    private AiProviderComposition() {}

    /** Bounded key material from the explicit source or the host environment, or null when unset. */
    public static String keyMaterial(String configured) {
        String material = configured == null || configured.isBlank()
                ? System.getenv(KEY_ENV) : configured;
        if (material == null || material.isBlank()) return null;
        if (material.trim().length() > MAX_KEY_MATERIAL_LENGTH)
            throw new IllegalArgumentException("ai provider masking key material is too long");
        return material.trim();
    }

    /** Registers the masking key when key material is available; returns whether the key is registered. */
    public static boolean registerKey(String configured) {
        if (MaskingService.hasKey(KEY_ID)) return true;
        String material = keyMaterial(configured);
        if (material == null) return false;
        MaskingService.setKey(KEY_ID, material);
        return true;
    }
}
