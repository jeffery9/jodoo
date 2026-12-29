package jodoo.addons.ai.models;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * Opaque credential generation and hash-only verification for Handoff Page
 * links, delivery references, exchange codes and Page Sessions. Plaintext
 * values are returned once to the caller and never stored or audited.
 */
final class HandoffSecrets {
    private static final SecureRandom RANDOM = new SecureRandom();

    private HandoffSecrets() {}

    /** Returns a URL-safe token with at least {@code bytes * 8} bits of entropy. */
    static String token(int bytes) {
        if (bytes < 16)
            throw new IllegalArgumentException("credential entropy is too low");
        byte[] buffer = new byte[bytes];
        RANDOM.nextBytes(buffer);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(buffer);
    }

    static String hash(String plaintext) {
        return HandoffDocument.sha256Hex(plaintext.getBytes(StandardCharsets.UTF_8));
    }

    /** Constant-time comparison of a plaintext credential with its stored hash. */
    static boolean matches(String plaintext, String storedHash) {
        if (plaintext == null || plaintext.isBlank() || storedHash == null
                || storedHash.isBlank())
            return false;
        return MessageDigest.isEqual(hash(plaintext).getBytes(StandardCharsets.UTF_8),
                storedHash.getBytes(StandardCharsets.UTF_8));
    }

    /** Constant-time comparison of two stored hashes. */
    static boolean matchesHash(String candidateHash, String storedHash) {
        if (candidateHash == null || candidateHash.isBlank() || storedHash == null
                || storedHash.isBlank())
            return false;
        return MessageDigest.isEqual(candidateHash.getBytes(StandardCharsets.UTF_8),
                storedHash.getBytes(StandardCharsets.UTF_8));
    }
}
