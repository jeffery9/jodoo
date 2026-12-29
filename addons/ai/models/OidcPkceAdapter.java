package jodoo.addons.ai.models;

import jodoo.core.meta.HandoffChannelSpec;
import jodoo.core.store.Json;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.spec.RSAPublicKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * OIDC / OAuth 2.0 Authorization Code with PKCE (RFC 6749, RFC 7636, RFC 9700)
 * adapter for the browser {@code web} channel (JAH-IDENT-001, JAH-CHAN-001).
 * The authorization URL carries PKCE S256 challenge, state and nonce; the code
 * verifier, expected nonce and state stay server-side in adapter state. The
 * callback exchanges the code at the configured token endpoint and validates
 * the RS256 ID token against the configured JWKS per OIDC Core 1.0 and
 * RFC 8725: issuer, audience/azp, expiry, issued-at, nonce, subject and target
 * binding. Tokens, codes, verifiers and client secrets never leave the adapter.
 */
final class OidcPkceAdapter implements HandoffChannelSpec.Adapter {
    private static final String CHANNEL = HandoffChannels.WEB;
    private static final String PROPERTY_PREFIX = "jodoo.ai.handoff.channel.web.";

    private static String prop(String key) {
        String raw = System.getProperty(PROPERTY_PREFIX + key);
        if (raw == null || raw.isBlank()) return null;
        return raw.trim();
    }

    @Override
    public Object resolveRecipient(Object env, Object request) {
        Map<?, ?> map = request instanceof Map<?, ?> m ? m : Map.of();
        int operator = HandoffPageService.intOf(map.get("operator_user_id"));
        if (operator <= 0) throw new IllegalArgumentException("recipient cannot be resolved");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("channel", CHANNEL);
        out.put("operator_user_id", operator);
        out.put("identity_id", HandoffPageService.intOf(map.get("identity_id")));
        return out;
    }

    @Override
    public Object startVerification(Object env, Object request) throws Exception {
        Map<?, ?> map = request instanceof Map<?, ?> m ? m : Map.of();
        String issuer = prop("issuer");
        String clientId = prop("client_id");
        String authorize = prop("authorization_endpoint");
        String tokenEndpoint = prop("token_endpoint");
        String jwksUri = prop("jwks_uri");
        String redirectUri = prop("redirect_uri");
        String scope = prop("scope") == null ? "openid profile email" : prop("scope");
        String target = HandoffProtocolHttp.str(map.get("subject"));
        if (issuer == null || clientId == null || authorize == null || tokenEndpoint == null
                || jwksUri == null || redirectUri == null || target == null)
            throw new IllegalArgumentException("verification start failed");
        String state = HandoffSecrets.token(24);
        String nonce = HandoffSecrets.token(24);
        String verifier = HandoffSecrets.token(48);
        String challenge = pkceChallenge(verifier);
        StringBuilder url = new StringBuilder(authorize);
        url.append(authorize.contains("?") ? '&' : '?');
        append(url, "response_type", "code");
        append(url, "client_id", clientId);
        append(url, "redirect_uri", redirectUri);
        append(url, "scope", scope);
        append(url, "state", state);
        append(url, "nonce", nonce);
        append(url, "code_challenge", challenge);
        append(url, "code_challenge_method", "S256");
        Map<String, Object> presentation = new LinkedHashMap<>();
        presentation.put("method", "oidc_pkce");
        presentation.put("authorization_url", url.toString());
        presentation.put("client_id", clientId);
        presentation.put("redirect_uri", redirectUri);
        presentation.put("scope", scope);
        String expiresAt = HandoffProtocolHttp.str(map.get("expires_at"));
        if (expiresAt != null) presentation.put("expires_at", expiresAt);
        Map<String, Object> adapterState = new LinkedHashMap<>();
        adapterState.put("state", state);
        adapterState.put("nonce", nonce);
        adapterState.put("code_verifier", verifier);
        adapterState.put("target_subject", target);
        adapterState.put("channel", CHANNEL);
        String tenant = map.get("tenant") == null ? "" : String.valueOf(map.get("tenant"));
        adapterState.put("tenant", tenant);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("state", "redirected");
        out.put("presentation", presentation);
        out.put("adapter_state", adapterState);
        return out;
    }

    @Override
    public Object verificationStatus(Object env, Object request) {
        Map<?, ?> map = request instanceof Map<?, ?> m ? m : Map.of();
        String state = HandoffProtocolHttp.str(map.get("state"));
        if (state == null || !HandoffChannels.VERIFICATION_STATES.contains(state))
            throw new IllegalArgumentException("verification status failed");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("channel", CHANNEL);
        out.put("state", state);
        return out;
    }

    @Override
    public Object verifyIdentity(Object env, Object assertion) throws Exception {
        if (!(assertion instanceof Map<?, ?> map))
            throw new IllegalArgumentException("identity verification failed");
        Map<?, ?> adapterState = map.get("adapter_state") instanceof Map<?, ?> m ? m : null;
        if (adapterState == null)
            throw new IllegalArgumentException("identity verification failed");
        String expectedState = HandoffProtocolHttp.str(adapterState.get("state"));
        String expectedNonce = HandoffProtocolHttp.str(adapterState.get("nonce"));
        String verifier = HandoffProtocolHttp.str(adapterState.get("code_verifier"));
        String target = HandoffProtocolHttp.str(adapterState.get("target_subject"));
        String state = HandoffProtocolHttp.str(map.get("state"));
        String code = HandoffProtocolHttp.str(map.get("code"));
        if (expectedState == null || expectedNonce == null || verifier == null
                || target == null || state == null || !state.equals(expectedState)
                || code == null || code.length() > 2048)
            throw new IllegalArgumentException("identity verification failed");
        String issuer = prop("issuer");
        String clientId = prop("client_id");
        String tokenEndpoint = prop("token_endpoint");
        String jwksUri = prop("jwks_uri");
        String redirectUri = prop("redirect_uri");
        String clientSecret = prop("client_secret");
        if (issuer == null || clientId == null || tokenEndpoint == null || jwksUri == null
                || redirectUri == null)
            throw new IllegalArgumentException("identity verification failed");
        Map<String, String> form = new LinkedHashMap<>();
        form.put("grant_type", "authorization_code");
        form.put("code", code);
        form.put("redirect_uri", redirectUri);
        form.put("client_id", clientId);
        form.put("code_verifier", verifier);
        if (clientSecret != null) form.put("client_secret", clientSecret);
        Map<String, Object> tokenResponse;
        try {
            tokenResponse = HandoffProtocolHttp.jsonObject(
                    HandoffProtocolHttp.postForm(tokenEndpoint, form));
        } catch (Exception e) {
            throw new IllegalArgumentException("identity verification failed");
        }
        String idToken = HandoffProtocolHttp.str(tokenResponse.get("id_token"));
        if (idToken == null || tokenResponse.get("error") != null)
            throw new IllegalArgumentException("identity verification failed");
        long now = HandoffProtocolHttp.nowEpoch(map.get("now_epoch"));
        Map<String, Object> claims = validateIdToken(idToken, jwksUri, issuer, clientId,
                expectedNonce, target, now);
        String subject = HandoffProtocolHttp.str(claims.get("sub"));
        String displayName = firstNonBlank(HandoffProtocolHttp.str(claims.get("name")),
                HandoffProtocolHttp.str(claims.get("preferred_username")),
                HandoffProtocolHttp.str(claims.get("email")), subject);
        if (displayName != null && displayName.length() > 256)
            displayName = displayName.substring(0, 256);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("channel", CHANNEL);
        out.put("tenant", adapterState.get("tenant") == null ? ""
                : String.valueOf(adapterState.get("tenant")));
        out.put("subject", subject);
        out.put("target_subject", target);
        if (displayName != null) out.put("display_name", displayName);
        out.put("method", "oidc_pkce");
        return out;
    }

    @Override
    public Object deliver(Object env, Object request) {
        return Map.of("delivered", true);
    }

    private static Map<String, Object> validateIdToken(String jwt, String jwksUri, String issuer,
                                                       String clientId, String nonce,
                                                       String target, long now) throws Exception {
        String[] parts = jwt.split("\\.", -1);
        if (parts.length != 3 || parts[0].isEmpty() || parts[1].isEmpty()
                || parts[2].isEmpty() || jwt.length() > 64 * 1024)
            throw new IllegalArgumentException("identity verification failed");
        byte[] headerBytes;
        byte[] payloadBytes;
        byte[] signatureBytes;
        try {
            Base64.Decoder decoder = Base64.getUrlDecoder();
            headerBytes = decoder.decode(parts[0]);
            payloadBytes = decoder.decode(parts[1]);
            signatureBytes = decoder.decode(parts[2]);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("identity verification failed");
        }
        Map<String, Object> header = HandoffProtocolHttp.jsonObject(
                new String(headerBytes, StandardCharsets.UTF_8));
        Map<String, Object> payload = HandoffProtocolHttp.jsonObject(
                new String(payloadBytes, StandardCharsets.UTF_8));
        if (!"RS256".equals(HandoffProtocolHttp.str(header.get("alg"))))
            throw new IllegalArgumentException("identity verification failed");
        String kid = HandoffProtocolHttp.str(header.get("kid"));
        Map<String, Object> jwk = findJwk(jwksUri, kid);
        if (jwk == null) throw new IllegalArgumentException("identity verification failed");
        byte[] nBytes = Base64.getUrlDecoder().decode(String.valueOf(jwk.get("n")));
        byte[] eBytes = Base64.getUrlDecoder().decode(String.valueOf(jwk.get("e")));
        RSAPublicKeySpec keySpec = new RSAPublicKeySpec(new BigInteger(1, nBytes),
                new BigInteger(1, eBytes));
        java.security.PublicKey publicKey = KeyFactory.getInstance("RSA").generatePublic(keySpec);
        Signature verifier = Signature.getInstance("SHA256withRSA");
        verifier.initVerify(publicKey);
        verifier.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
        if (!verifier.verify(signatureBytes))
            throw new IllegalArgumentException("identity verification failed");
        String iss = HandoffProtocolHttp.str(payload.get("iss"));
        if (iss == null || !iss.equals(issuer))
            throw new IllegalArgumentException("identity verification failed");
        if (!audienceMatches(payload.get("aud"), clientId))
            throw new IllegalArgumentException("identity verification failed");
        Object azp = payload.get("azp");
        if (payload.get("aud") instanceof List<?> audiences && audiences.size() > 1) {
            if (azp == null || !clientId.equals(String.valueOf(azp)))
                throw new IllegalArgumentException("identity verification failed");
        } else if (azp != null && !clientId.equals(String.valueOf(azp))) {
            throw new IllegalArgumentException("identity verification failed");
        }
        long exp = HandoffProtocolHttp.longOf(payload.get("exp"));
        if (exp <= now) throw new IllegalArgumentException("identity verification failed");
        long iat = HandoffProtocolHttp.longOf(payload.get("iat"));
        if (iat > now + 300) throw new IllegalArgumentException("identity verification failed");
        if (payload.get("nbf") != null
                && HandoffProtocolHttp.longOf(payload.get("nbf")) > now)
            throw new IllegalArgumentException("identity verification failed");
        String tokenNonce = HandoffProtocolHttp.str(payload.get("nonce"));
        if (tokenNonce == null || !tokenNonce.equals(nonce))
            throw new IllegalArgumentException("identity verification failed");
        String sub = HandoffProtocolHttp.str(payload.get("sub"));
        if (sub == null || sub.length() > 256)
            throw new IllegalArgumentException("identity verification failed");
        if (target.contains("@")) {
            String email = HandoffProtocolHttp.str(payload.get("email"));
            if (email == null || !email.equalsIgnoreCase(target)
                    || !Boolean.TRUE.equals(payload.get("email_verified")))
                throw new IllegalArgumentException("identity verification failed");
        } else if (!target.equals(sub)) {
            throw new IllegalArgumentException("identity verification failed");
        }
        return payload;
    }

    private static boolean audienceMatches(Object aud, String clientId) {
        if (aud instanceof String text) return text.equals(clientId);
        if (aud instanceof List<?> list) {
            for (Object item : list)
                if (item != null && clientId.equals(String.valueOf(item))) return true;
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> findJwk(String jwksUri, String kid) {
        try {
            Map<String, Object> jwks = HandoffProtocolHttp.jsonObject(
                    HandoffProtocolHttp.get(jwksUri));
            Object keysRaw = jwks.get("keys");
            if (!(keysRaw instanceof List<?> keys)) return null;
            List<Map<String, Object>> candidates = new ArrayList<>();
            for (Object item : keys) {
                if (!(item instanceof Map<?, ?> map)) continue;
                Map<String, Object> key = (Map<String, Object>) map;
                if (!"RSA".equals(HandoffProtocolHttp.str(key.get("kty")))) continue;
                String use = HandoffProtocolHttp.str(key.get("use"));
                if (use != null && !"sig".equals(use)) continue;
                String alg = HandoffProtocolHttp.str(key.get("alg"));
                if (alg != null && !"RS256".equals(alg)) continue;
                String keyId = HandoffProtocolHttp.str(key.get("kid"));
                if (kid != null && keyId != null && !kid.equals(keyId)) continue;
                if (key.get("n") == null || key.get("e") == null) continue;
                candidates.add(key);
            }
            if (kid != null) {
                for (Map<String, Object> key : candidates)
                    if (kid.equals(HandoffProtocolHttp.str(key.get("kid")))) return key;
                return null;
            }
            return candidates.size() == 1 ? candidates.get(0) : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static String pkceChallenge(String verifier) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(verifier.getBytes(StandardCharsets.US_ASCII));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
    }

    private static void append(StringBuilder url, String key, String value) {
        url.append(HandoffProtocolHttp.encode(key)).append('=')
                .append(HandoffProtocolHttp.encode(value)).append('&');
    }

    private static String firstNonBlank(String... values) {
        for (String value : values)
            if (value != null && !value.isBlank()) return value;
        return null;
    }
}
