package jodoo.addons.ai.models;

import jodoo.core.meta.HandoffChannelSpec;
import jodoo.core.orm.Env;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Generation-scoped Handoff Channel registry and built-in adapters per
 * {@code docs/AGENT-HANDOFF-PAGE-SPEC.md} (JAH-CHAN-001, JAH-IDENT-001).
 * Every channel declares its capabilities and supported delivery modes;
 * unregistered channels, missing capabilities and unsupported modes fail
 * closed. Channel adapters are contributed by installed addons and published
 * with the Registry generation so they withdraw on uninstall.
 */
public final class HandoffChannels {
    public static final String PROPERTY_PREFIX = "jodoo.ai.handoff.";
    public static final long SIGNED_CALLBACK_WINDOW_SECONDS = 300;
    public static final String SIGNED_CALLBACK = "signed_callback";
    public static final String CHATBOX = "chatbox";
    public static final String WEB = "web";
    public static final String API = "api";
    public static final String WECHAT = "wechat";
    public static final String EMAIL = "email";
    public static final List<String> VERIFICATION_STATES = List.of(
            "pending", "redirected", "verified", "denied", "expired", "cancelled");
    private static final List<String> FORBIDDEN_PRESENTATION_KEYS = List.of(
            "secret", "client_secret", "token", "access_token", "refresh_token", "id_token",
            "assertion", "signature", "nonce", "password", "credential", "credentials",
            "verifier", "code", "authorization_code", "auth_code", "access_code",
            "exchange_code", "csrf");

    private static final int MAX_REPLAY_ENTRIES = 4096;
    private static final Map<String, Long> SEEN_NONCES = new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Long> eldest) {
            return size() > MAX_REPLAY_ENTRIES;
        }
    };

    private HandoffChannels() {}

    /** Built-in channel declarations contributed by the {@code ai} addon. */
    public static List<HandoffChannelSpec> builtinChannels() {
        return List.of(
                new HandoffChannelSpec(CHATBOX, new HandoffChannelSpec.Capabilities(
                        true, true, false, true, List.of("embed", "url")),
                        new BuiltinAdapter("chatbox")),
                new HandoffChannelSpec(WEB, new HandoffChannelSpec.Capabilities(
                        true, true, true, true, List.of("embed", "url")),
                        new OidcPkceAdapter()),
                new HandoffChannelSpec(API, new HandoffChannelSpec.Capabilities(
                        true, true, false, true, List.of("embed", "url")),
                        new BuiltinAdapter("api")),
                new HandoffChannelSpec(WECHAT, new HandoffChannelSpec.Capabilities(
                        true, true, true, true, List.of("embed", "url")),
                        new WeChatAdapter()),
                new HandoffChannelSpec(EMAIL, new HandoffChannelSpec.Capabilities(
                        true, true, false, true, List.of("url")),
                        new BuiltinAdapter("email")),
                new HandoffChannelSpec(SIGNED_CALLBACK, new HandoffChannelSpec.Capabilities(
                        true, true, true, true, List.of("embed", "url")),
                        new SignedCallbackAdapter()));
    }

    /** Returns the channel spec registered in the caller's Registry generation, or null. */
    public static HandoffChannelSpec spec(Env env, String code) {
        if (env == null || env.reg == null || code == null || code.isBlank()) return null;
        return env.reg.ai.channel(code.trim());
    }

    /** Requires a registered channel; unregistered channels fail closed. */
    public static HandoffChannelSpec require(Env env, String code) {
        HandoffChannelSpec spec = spec(env, code);
        if (spec == null)
            throw new IllegalArgumentException("handoff channel is not registered");
        return spec;
    }

    /** Requires a declared capability; missing capabilities fail closed. */
    public static void requireCapability(HandoffChannelSpec spec, String capability) {
        if (spec == null) throw new IllegalArgumentException("handoff channel is not registered");
        HandoffChannelSpec.Capabilities caps = spec.capabilities();
        boolean ok = switch (capability == null ? "" : capability) {
            case "recipient_resolution" -> caps.recipientResolution();
            case "delivery" -> caps.delivery();
            case "external_identity_verification" -> caps.externalIdentityVerification();
            case "delivery_redemption" -> caps.deliveryRedemption();
            default -> false;
        };
        if (!ok) throw new IllegalArgumentException(
                "handoff channel does not support " + capability);
    }

    /** True when every requested mode is declared by the channel. */
    public static boolean supportsModes(HandoffChannelSpec spec, List<String> modes) {
        if (spec == null || modes == null || modes.isEmpty()) return false;
        for (String mode : modes)
            if (mode == null || !spec.capabilities().modes().contains(mode)) return false;
        return true;
    }

    /** Requires all requested delivery modes to be declared by the channel. */
    public static void requireModes(HandoffChannelSpec spec, List<String> modes) {
        if (spec == null) throw new IllegalArgumentException("handoff channel is not registered");
        if (modes == null || modes.isEmpty() || !supportsModes(spec, modes))
            throw new IllegalArgumentException("unsupported delivery mode");
    }

    /** Describes the registered channels of the caller's generation without secrets. */
    public static List<Map<String, Object>> describe(Env env) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (env == null || env.reg == null) return out;
        for (HandoffChannelSpec spec : env.reg.ai.channels()) {
            HandoffChannelSpec.Capabilities caps = spec.capabilities();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("code", spec.code());
            row.put("modes", caps.modes());
            row.put("recipient_resolution", caps.recipientResolution());
            row.put("delivery", caps.delivery());
            row.put("external_identity_verification", caps.externalIdentityVerification());
            row.put("delivery_redemption", caps.deliveryRedemption());
            out.add(row);
        }
        return out;
    }

    /** Invokes the channel adapter's recipient resolution, validating the result map. */
    public static Map<String, Object> resolveRecipient(Env env, String channel,
                                                       Map<String, Object> request)
            throws Exception {
        HandoffChannelSpec spec = require(env, channel);
        requireCapability(spec, "recipient_resolution");
        return asMap(spec.adapter().resolveRecipient(env, request == null ? Map.of() : request),
                "recipient resolution failed");
    }

    /** Invokes the channel adapter's identity verification, validating the result map. */
    public static Map<String, Object> verifyIdentity(Env env, String channel,
                                                     Map<String, Object> assertion)
            throws Exception {
        HandoffChannelSpec spec = require(env, channel);
        requireCapability(spec, "external_identity_verification");
        return asMap(spec.adapter().verifyIdentity(env, assertion == null ? Map.of() : assertion),
                "identity verification failed");
    }

    /**
     * Starts a channel verification challenge for a system-resolved target and
     * validates that the presentation contains only non-secret fields.
     */
    public static Map<String, Object> startVerification(Env env, String channel,
                                                        Map<String, Object> request)
            throws Exception {
        HandoffChannelSpec spec = require(env, channel);
        requireCapability(spec, "external_identity_verification");
        Map<String, Object> out = asMap(
                spec.adapter().startVerification(env, request == null ? Map.of() : request),
                "verification start failed");
        Object state = out.get("state");
        if (!(state instanceof String s) || !VERIFICATION_STATES.contains(s)
                || !("pending".equals(s) || "redirected".equals(s)))
            throw new IllegalArgumentException("verification start failed");
        Object presentation = out.get("presentation");
        if (!(presentation instanceof Map<?, ?> map))
            throw new IllegalArgumentException("verification start failed");
        Map<String, Object> safe = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (entry.getKey() == null) continue;
            String key = String.valueOf(entry.getKey()).trim().toLowerCase();
            if (key.isEmpty() || FORBIDDEN_PRESENTATION_KEYS.contains(key))
                throw new IllegalArgumentException("verification presentation contains a secret");
            Object value = entry.getValue();
            if (value instanceof String text && text.length() > 2048)
                throw new IllegalArgumentException("verification presentation is too large");
            safe.put(String.valueOf(entry.getKey()), value);
        }
        String secret = secretFor(channel);
        if (secret != null && jodoo.core.store.Json.stringify(safe).contains(secret))
            throw new IllegalArgumentException("verification presentation contains a secret");
        if (out.get("adapter_state") != null && !(out.get("adapter_state") instanceof Map<?, ?>))
            throw new IllegalArgumentException("verification start failed");
        Map<String, Object> result = new LinkedHashMap<>(out);
        result.put("presentation", safe);
        return result;
    }

    /** Reports non-secret verification status through the registered channel adapter. */
    public static Map<String, Object> verificationStatus(Env env, String channel,
                                                         Map<String, Object> request)
            throws Exception {
        HandoffChannelSpec spec = require(env, channel);
        requireCapability(spec, "external_identity_verification");
        Map<String, Object> out = asMap(
                spec.adapter().verificationStatus(env, request == null ? Map.of() : request),
                "verification status failed");
        Object state = out.get("state");
        if (!(state instanceof String s) || !VERIFICATION_STATES.contains(s))
            throw new IllegalArgumentException("verification status failed");
        return out;
    }

    /** Invokes the channel adapter's delivery of a descriptor to the verified recipient. */
    public static void deliver(Env env, HandoffChannelSpec spec, Map<String, Object> descriptor,
                               Map<String, Object> recipient) throws Exception {
        requireCapability(spec, "delivery");
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("descriptor", descriptor);
        request.put("recipient", recipient);
        Map<String, Object> result = asMap(spec.adapter().deliver(env, request),
                "channel delivery failed");
        if (Boolean.FALSE.equals(result.get("delivered")))
            throw new IllegalArgumentException("channel delivery failed");
    }

    private static Map<String, Object> asMap(Object raw, String message) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (!(raw instanceof Map<?, ?> map)) throw new IllegalArgumentException(message);
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (entry.getKey() == null) continue;
            out.put(String.valueOf(entry.getKey()), entry.getValue());
        }
        return out;
    }

    /** Built-in channel adapter for the chatbox, web, api and wechat channels. */
    private static final class BuiltinAdapter implements HandoffChannelSpec.Adapter {
        private final String channel;

        private BuiltinAdapter(String channel) {
            this.channel = channel;
        }

        @Override
        public Object resolveRecipient(Object env, Object request) {
            Map<?, ?> map = request instanceof Map<?, ?> m ? m : Map.of();
            int operator = HandoffPageService.intOf(map.get("operator_user_id"));
            if (operator <= 0)
                throw new IllegalArgumentException("recipient cannot be resolved");
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("channel", channel);
            out.put("operator_user_id", operator);
            out.put("identity_id", HandoffPageService.intOf(map.get("identity_id")));
            return out;
        }

        @Override
        public Object deliver(Object env, Object request) {
            return Map.of("delivered", true);
        }
    }

    /**
     * Signed-callback adapter proving control of a channel identity with an
     * HMAC-SHA256 signature over the channel, tenant, subject, timestamp and
     * nonce, bounded timestamp skew and a single-use nonce window.
     */
    private static final class SignedCallbackAdapter implements HandoffChannelSpec.Adapter {
        @Override
        public Object resolveRecipient(Object env, Object request) {
            Map<?, ?> map = request instanceof Map<?, ?> m ? m : Map.of();
            int operator = HandoffPageService.intOf(map.get("operator_user_id"));
            if (operator <= 0)
                throw new IllegalArgumentException("recipient cannot be resolved");
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("channel", SIGNED_CALLBACK);
            out.put("operator_user_id", operator);
            out.put("identity_id", HandoffPageService.intOf(map.get("identity_id")));
            return out;
        }

        @Override
        public Object verifyIdentity(Object env, Object assertion) throws Exception {
            if (!(assertion instanceof Map<?, ?> map))
                throw new IllegalArgumentException("identity verification failed");
            String channel = str(map.get("channel"));
            String tenant = str(map.get("tenant"));
            String subject = str(map.get("subject"));
            String displayName = str(map.get("display_name"));
            String timestamp = str(map.get("timestamp"));
            String nonce = str(map.get("nonce"));
            String signature = str(map.get("signature"));
            if (channel == null || !SIGNED_CALLBACK.equals(channel)
                    || tenant == null || subject == null || subject.isBlank()
                    || subject.length() > 256 || timestamp == null || nonce == null
                    || nonce.isBlank() || nonce.length() > 128
                    || signature == null || signature.isBlank())
                throw new IllegalArgumentException("identity verification failed");
            String secret = secretFor(SIGNED_CALLBACK);
            if (secret == null) throw new IllegalArgumentException("identity verification failed");
            long epoch;
            try {
                epoch = Long.parseLong(timestamp.trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("identity verification failed");
            }
            long now = nowEpoch(map.get("now_epoch"));
            if (Math.abs(now - epoch) > SIGNED_CALLBACK_WINDOW_SECONDS)
                throw new IllegalArgumentException("identity verification failed");
            String canonical = channel + "\n" + tenant + "\n" + subject + "\n"
                    + epoch + "\n" + nonce;
            byte[] expected = hmac(secret, canonical);
            byte[] actual;
            try {
                actual = Base64.getUrlDecoder().decode(signature);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("identity verification failed");
            }
            if (!MessageDigest.isEqual(expected, actual))
                throw new IllegalArgumentException("identity verification failed");
            if (!recordNonce(channel, tenant, nonce, epoch, now))
                throw new IllegalArgumentException("identity verification failed");
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("channel", channel);
            out.put("tenant", tenant);
            out.put("subject", subject);
            out.put("display_name", displayName);
            out.put("method", "signed_callback");
            return out;
        }

        @Override
        public Object verificationStatus(Object env, Object request) {
            Map<?, ?> map = request instanceof Map<?, ?> m ? m : Map.of();
            String state = str(map.get("state"));
            if (state == null || !VERIFICATION_STATES.contains(state))
                throw new IllegalArgumentException("verification status failed");
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("channel", SIGNED_CALLBACK);
            out.put("state", state);
            return out;
        }

        @Override
        public Object startVerification(Object env, Object request) {
            Map<?, ?> map = request instanceof Map<?, ?> m ? m : Map.of();
            String channel = str(map.get("channel"));
            String tenant = str(map.get("tenant"));
            String subject = str(map.get("subject"));
            String expiresAt = str(map.get("expires_at"));
            if (channel == null || !SIGNED_CALLBACK.equals(channel)
                    || tenant == null || subject == null || subject.isBlank()
                    || subject.length() > 256 || secretFor(SIGNED_CALLBACK) == null)
                throw new IllegalArgumentException("verification start failed");
            Map<String, Object> presentation = new LinkedHashMap<>();
            presentation.put("method", "signed_callback");
            presentation.put("prompt", "Sign the verification challenge for the bound target");
            presentation.put("channel", SIGNED_CALLBACK);
            presentation.put("tenant", tenant);
            if (expiresAt != null) presentation.put("expires_at", expiresAt);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("state", "pending");
            out.put("presentation", presentation);
            return out;
        }

        @Override
        public Object deliver(Object env, Object request) {
            return Map.of("delivered", true);
        }
    }

    private static long nowEpoch(Object raw) {
        if (raw instanceof Number n) return n.longValue();
        if (raw != null) {
            try {
                return Long.parseLong(String.valueOf(raw).trim());
            } catch (NumberFormatException ignored) {
                // fall through to the wall clock
            }
        }
        return java.time.Instant.now().getEpochSecond();
    }

    private static synchronized boolean recordNonce(String channel, String tenant, String nonce,
                                                    long timestamp, long now) {
        SEEN_NONCES.entrySet().removeIf(entry -> entry.getValue() <= now);
        String key = HandoffSecrets.hash(channel + "\n" + tenant + "\n" + nonce);
        Long expiry = SEEN_NONCES.get(key);
        if (expiry != null && expiry > now) return false;
        SEEN_NONCES.put(key, timestamp + SIGNED_CALLBACK_WINDOW_SECONDS);
        return true;
    }

    /** Resolves a channel configuration property; missing values fail closed. */
    public static String property(String channel, String key) {
        if (channel == null || channel.isBlank() || key == null || key.isBlank()) return null;
        String raw = System.getProperty(PROPERTY_PREFIX + "channel." + channel + "." + key);
        if (raw == null || raw.isBlank()) return null;
        return raw.trim();
    }

    /** Resolves a channel's callback secret from configuration; missing secrets fail closed. */
    public static String secretFor(String channel) {
        return property(channel, "secret");
    }

    private static byte[] hmac(String secret, String canonical) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8));
    }

    /** Builds the signed callback signature for a canonical assertion (helper for adapters/tests). */
    public static String sign(String channel, String tenant, String subject, long timestamp,
                              String nonce, String secret) throws Exception {
        String canonical = channel + "\n" + tenant + "\n" + subject + "\n"
                + timestamp + "\n" + nonce;
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(hmac(secret, canonical));
    }

    private static String str(Object raw) {
        if (raw == null) return null;
        String text = String.valueOf(raw).trim();
        return text.isEmpty() ? null : text;
    }
}
