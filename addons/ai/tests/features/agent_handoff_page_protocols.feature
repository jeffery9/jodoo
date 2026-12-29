Feature: Agent Handoff Pages: OIDC PKCE and WeChat channel protocol adapters and delivery paths

  Scenario: OIDC/OAuth 2.0 PKCE adapter starts an authorization URL and verifies a loopback ID token with strict validation
    Given the ai addon installed with a web channel configured for OIDC/OAuth 2.0 PKCE against a loopback identity provider and an external-operator profile for the web channel and tenant
    When a verification challenge starts for a partner email target, the target authorizes at the loopback token endpoint with the PKCE verifier, and tokens with mismatched state, nonce, audience, issuer, expiry, signature, algorithm or PKCE verifier are presented
    Then the authorization URL carries response_type code, client_id, redirect_uri, scope, state, nonce and S256 code_challenge without exposing the verifier or client secret, the loopback ID token verifies through JWKS and binds exactly one external identity for the OIDC subject, and every invalid token, state, signature, algorithm or PKCE failure is denied and audited without creating identities or leaking tokens, codes, verifiers or secrets

  Scenario: WeChat OAuth 2.0 and Mini Program adapters exchange loopback codes and reject mismatches without leaking secrets
    Given the ai addon installed with a wechat channel configured against loopback WeChat OAuth 2.0 and Mini Program endpoints and an external-operator profile for the wechat channel and tenant
    When an interaction-target challenge verifies through WeChat OAuth 2.0, then through WeChat Mini Program, and mismatched state, provider errors and mismatched openid responses are presented
    Then the WeChat OAuth 2.0 authorization URL carries appid, redirect_uri, response_type code, scope and state, the code exchanges server-side for openid and nickname and the Mini Program code exchanges for openid only, the bound external identity is matched without exposing access tokens, session keys or app secrets in responses, status or audits, and invalid state, provider errors and mismatched openid fail closed with audit and no new identities

  Scenario: Channel delivery paths send only to the system-resolved recipient and fail closed on provider errors
    Given a published handoff page bound to a shadow operator with a verified WeChat external identity and a loopback WeChat delivery endpoint
    When delivery uses the wechat channel with a system-resolved recipient subject and then a provider error occurs, and the ai addon is uninstalled
    Then the WeChat delivery request is sent only to the bound identity subject with the schema-validated descriptor and no page token or session secret, successful delivery is audited, provider failure rolls back delivery and fails closed with audited denial, and uninstalling the ai addon withdraws the OIDC and WeChat channel adapters with its generation
