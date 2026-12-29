package jodoo.core.meta;

import java.util.List;
import java.util.regex.Pattern;

/**
 * Immutable declaration of a Handoff Channel adapter contributed by an
 * installed addon, pinned to a {@link Registry} generation (JAH-CHAN-001).
 *
 * <p>Declared in {@code meta} so a {@link Registry} generation can pin addon
 * channel contributions without importing {@code orm} or {@code agent}; the
 * typed adapter bridge lives in the contributing addon.</p>
 */
public record HandoffChannelSpec(String code, Capabilities capabilities, Adapter adapter) {
    public static final List<String> MODES = List.of("embed", "url");
    private static final Pattern CODE = Pattern.compile("[a-z][a-z0-9_]*");

    /**
     * Declared channel capabilities: recipient resolution from the verified
     * interaction environment, delivery of descriptor/embed/link, external
     * identity verification, one-time delivery-reference redemption and the
     * supported delivery modes.
     */
    public record Capabilities(boolean recipientResolution, boolean delivery,
                               boolean externalIdentityVerification,
                               boolean deliveryRedemption, List<String> modes) {
        public Capabilities {
            modes = modes == null ? List.of() : List.copyOf(modes);
            for (String mode : modes)
                if (mode == null || !MODES.contains(mode))
                    throw new IllegalArgumentException(
                            "unsupported channel delivery mode: " + mode);
        }
    }

    /**
     * Untyped adapter SPI; implementations receive an {@code Env} and a
     * request map and return a result map or throw on denial.
     */
    public interface Adapter {
        default Object resolveRecipient(Object env, Object request) throws Exception {
            throw new UnsupportedOperationException("recipient resolution is not supported");
        }

        default Object verifyIdentity(Object env, Object assertion) throws Exception {
            throw new UnsupportedOperationException("external identity verification is not supported");
        }

        default Object startVerification(Object env, Object request) throws Exception {
            throw new UnsupportedOperationException("verification is not supported");
        }

        default Object verificationStatus(Object env, Object request) throws Exception {
            throw new UnsupportedOperationException("verification status is not supported");
        }

        default Object deliver(Object env, Object request) throws Exception {
            throw new UnsupportedOperationException("delivery is not supported");
        }
    }

    public HandoffChannelSpec {
        if (code == null || !CODE.matcher(code).matches())
            throw new IllegalArgumentException("invalid handoff channel code: " + code);
        if (capabilities == null)
            throw new IllegalArgumentException("handoff channel capabilities are required: " + code);
        if (adapter == null)
            throw new IllegalArgumentException("handoff channel adapter is required: " + code);
    }
}
