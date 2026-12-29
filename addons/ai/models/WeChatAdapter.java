package jodoo.addons.ai.models;

import jodoo.core.meta.HandoffChannelSpec;
import jodoo.core.store.Json;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * WeChat channel adapter supporting WeChat OAuth 2.0 web login and WeChat Mini
 * Program login plus WeChat customer-service delivery (JAH-IDENT-001,
 * JAH-CHAN-001, JAH-DELIV-001/002). The login mode is server configuration,
 * not an agent choice; the authorization code is exchanged server-side with
 * the configured app credentials, state is verified against the stored
 * adapter state, and access tokens, session keys and app secrets never leave
 * the adapter or appear in audit, status or error output.
 */
final class WeChatAdapter implements HandoffChannelSpec.Adapter {
    private static final String CHANNEL = HandoffChannels.WECHAT;
    private static final String PROPERTY_PREFIX = "jodoo.ai.handoff.channel.wechat.";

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
        String appId = prop("app_id");
        String appSecret = prop("app_secret");
        String mode = loginMode();
        String target = HandoffProtocolHttp.str(map.get("subject"));
        if (appId == null || appSecret == null || target == null)
            throw new IllegalArgumentException("verification start failed");
        String state = HandoffSecrets.token(24);
        String expiresAt = HandoffProtocolHttp.str(map.get("expires_at"));
        String tenant = map.get("tenant") == null ? "" : String.valueOf(map.get("tenant"));
        Map<String, Object> presentation = new LinkedHashMap<>();
        Map<String, Object> adapterState = new LinkedHashMap<>();
        adapterState.put("state", state);
        adapterState.put("target_subject", target);
        adapterState.put("mode", mode);
        adapterState.put("channel", CHANNEL);
        adapterState.put("tenant", tenant);
        String startedState;
        if ("miniprogram".equals(mode)) {
            if (prop("miniprogram_login_url") == null)
                throw new IllegalArgumentException("verification start failed");
            presentation.put("method", "wechat_miniprogram");
            presentation.put("app_id", appId);
            presentation.put("prompt", "Complete WeChat Mini Program login");
            startedState = "pending";
        } else {
            String authorize = prop("oauth_authorize_url");
            String redirectUri = prop("redirect_uri");
            String scope = prop("scope") == null ? "snsapi_login" : prop("scope");
            if (authorize == null || redirectUri == null)
                throw new IllegalArgumentException("verification start failed");
            StringBuilder url = new StringBuilder(authorize);
            url.append(authorize.contains("?") ? '&' : '?');
            url.append("appid=").append(HandoffProtocolHttp.encode(appId));
            url.append("&redirect_uri=").append(HandoffProtocolHttp.encode(redirectUri));
            url.append("&response_type=code");
            url.append("&scope=").append(HandoffProtocolHttp.encode(scope));
            url.append("&state=").append(HandoffProtocolHttp.encode(state));
            presentation.put("method", "wechat_oauth");
            presentation.put("authorization_url", url.toString());
            presentation.put("app_id", appId);
            presentation.put("scope", scope);
            startedState = "redirected";
        }
        if (expiresAt != null) presentation.put("expires_at", expiresAt);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("state", startedState);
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
        String target = HandoffProtocolHttp.str(adapterState.get("target_subject"));
        String state = HandoffProtocolHttp.str(map.get("state"));
        String code = HandoffProtocolHttp.str(map.get("code"));
        if (expectedState == null || target == null || state == null
                || !state.equals(expectedState) || code == null || code.length() > 2048)
            throw new IllegalArgumentException("identity verification failed");
        String appId = prop("app_id");
        String appSecret = prop("app_secret");
        if (appId == null || appSecret == null)
            throw new IllegalArgumentException("identity verification failed");
        String mode = HandoffProtocolHttp.str(adapterState.get("mode"));
        if (mode == null) mode = loginMode();
        String tenant = adapterState.get("tenant") == null ? ""
                : String.valueOf(adapterState.get("tenant"));
        Map<String, Object> out = new LinkedHashMap<>();
        if ("miniprogram".equals(mode)) {
            String loginUrl = prop("miniprogram_login_url");
            if (loginUrl == null) throw new IllegalArgumentException("identity verification failed");
            Map<String, Object> response = fetchJson(loginUrl + "?appid="
                    + HandoffProtocolHttp.encode(appId) + "&secret="
                    + HandoffProtocolHttp.encode(appSecret) + "&js_code="
                    + HandoffProtocolHttp.encode(code) + "&grant_type=authorization_code");
            String openid = HandoffProtocolHttp.str(response.get("openid"));
            String unionid = HandoffProtocolHttp.str(response.get("unionid"));
            if (openid == null || !targetMatches(target, openid, unionid))
                throw new IllegalArgumentException("identity verification failed");
            out.put("channel", CHANNEL);
            out.put("tenant", tenant);
            out.put("subject", openid);
            out.put("target_subject", target);
            out.put("method", "wechat_miniprogram");
            return out;
        }
        String tokenUrl = prop("oauth_token_url");
        String userinfoUrl = prop("oauth_userinfo_url");
        if (tokenUrl == null || userinfoUrl == null)
            throw new IllegalArgumentException("identity verification failed");
        Map<String, Object> token = fetchJson(tokenUrl + "?appid="
                + HandoffProtocolHttp.encode(appId) + "&secret="
                + HandoffProtocolHttp.encode(appSecret) + "&code="
                + HandoffProtocolHttp.encode(code) + "&grant_type=authorization_code");
        String accessToken = HandoffProtocolHttp.str(token.get("access_token"));
        String openid = HandoffProtocolHttp.str(token.get("openid"));
        if (accessToken == null || openid == null)
            throw new IllegalArgumentException("identity verification failed");
        Map<String, Object> info = fetchJson(userinfoUrl + "?access_token="
                + HandoffProtocolHttp.encode(accessToken) + "&openid="
                + HandoffProtocolHttp.encode(openid) + "&lang=zh_CN");
        String infoOpenid = HandoffProtocolHttp.str(info.get("openid"));
        if (infoOpenid == null) infoOpenid = openid;
        String unionid = HandoffProtocolHttp.str(info.get("unionid"));
        if (unionid == null) unionid = HandoffProtocolHttp.str(token.get("unionid"));
        if (!targetMatches(target, infoOpenid, unionid))
            throw new IllegalArgumentException("identity verification failed");
        String nickname = HandoffProtocolHttp.str(info.get("nickname"));
        if (nickname != null && nickname.length() > 256) nickname = nickname.substring(0, 256);
        out.put("channel", CHANNEL);
        out.put("tenant", tenant);
        out.put("subject", infoOpenid);
        out.put("target_subject", target);
        if (nickname != null) out.put("display_name", nickname);
        out.put("method", "wechat_oauth");
        return out;
    }

    @Override
    public Object deliver(Object env, Object request) throws Exception {
        if (!(request instanceof Map<?, ?> map))
            throw new IllegalArgumentException("channel delivery failed");
        Object descriptor = map.get("descriptor");
        Map<?, ?> recipient = map.get("recipient") instanceof Map<?, ?> m ? m : null;
        String subject = recipient == null ? null
                : HandoffProtocolHttp.str(recipient.get("subject"));
        if (!(descriptor instanceof Map<?, ?> descriptorMap) || subject == null)
            throw new IllegalArgumentException("channel delivery failed");
        String appId = prop("app_id");
        String appSecret = prop("app_secret");
        String deliveryUrl = prop("delivery_url");
        if (appId == null || appSecret == null || deliveryUrl == null)
            throw new IllegalArgumentException("channel delivery failed");
        String tokenQuery = "";
        String tokenUrl = prop("delivery_token_url");
        if (tokenUrl != null) {
            Map<String, Object> token = fetchJson(tokenUrl + "?grant_type=client_credential&appid="
                    + HandoffProtocolHttp.encode(appId) + "&secret="
                    + HandoffProtocolHttp.encode(appSecret));
            String accessToken = HandoffProtocolHttp.str(token.get("access_token"));
            if (accessToken == null) throw new IllegalArgumentException("channel delivery failed");
            tokenQuery = (deliveryUrl.contains("?") ? "&" : "?") + "access_token="
                    + HandoffProtocolHttp.encode(accessToken);
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("touser", subject);
        payload.put("msgtype", "text");
        payload.put("text", Map.of("content", Json.stringify(descriptorMap)));
        Map<String, Object> response;
        try {
            response = HandoffProtocolHttp.jsonObject(HandoffProtocolHttp.postJson(
                    deliveryUrl + tokenQuery, Json.stringify(payload)));
        } catch (Exception e) {
            throw new IllegalArgumentException("channel delivery failed");
        }
        long errcode = HandoffProtocolHttp.longOf(response.get("errcode"));
        if (!response.containsKey("errcode") || errcode != 0
                || (response.get("errcode") instanceof String text && !"0".equals(text.trim())))
            throw new IllegalArgumentException("channel delivery failed");
        return Map.of("delivered", true);
    }

    private static Map<String, Object> fetchJson(String url) {
        try {
            Map<String, Object> response = HandoffProtocolHttp.jsonObject(
                    HandoffProtocolHttp.get(url));
            if (response.containsKey("errcode")
                    && HandoffProtocolHttp.longOf(response.get("errcode")) != 0)
                throw new IllegalArgumentException("identity verification failed");
            return response;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("identity verification failed");
        }
    }

    private static boolean targetMatches(String target, String openid, String unionid) {
        if (target == null) return false;
        return (openid != null && target.equals(openid))
                || (unionid != null && target.equals(unionid));
    }

    private static String loginMode() {
        String mode = prop("login_mode");
        return mode == null ? "oauth" : mode.toLowerCase();
    }
}
