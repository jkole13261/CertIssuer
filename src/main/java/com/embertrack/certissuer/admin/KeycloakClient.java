package com.embertrack.certissuer.admin;

import com.embertrack.certissuer.config.AppConfig;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.util.JSONObjectUtils;
import com.nimbusds.jose.crypto.ECDSAVerifier;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.SignedJWT;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class KeycloakClient {
    private static final String CALLBACK = "https://certs.embertrack.com/admin/callback";
    private static final String LOGOUT_RETURN = "https://certs.embertrack.com/admin";
    private static final SecureRandom RANDOM = new SecureRandom();
    private final AppConfig config;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(java.time.Duration.ofSeconds(8)).build();

    public record Identity(String subject, String displayName, String idToken) {}
    private record Discovery(String authorizationEndpoint, String tokenEndpoint, String jwksUri,
                             String endSessionEndpoint) {}

    public KeycloakClient(AppConfig config) {
        this.config = config;
    }

    public String authorizationUrl(AdminSessionStore store, jakarta.servlet.http.HttpServletResponse response)
            throws IOException, InterruptedException {
        String state = randomValue();
        String nonce = randomValue();
        String verifier = randomValue() + randomValue();
        String browserBinding = AdminSessionStore.flowBinding();
        store.createLogin(state, nonce, verifier, browserBinding);
        AdminSessionStore.setFlowCookie(response, browserBinding);
        Discovery discovery = discovery();
        String challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(
                sha256(verifier.getBytes(StandardCharsets.US_ASCII)));
        Map<String, String> params = new LinkedHashMap<>();
        params.put("client_id", config.get("keycloak.client_id"));
        params.put("redirect_uri", CALLBACK);
        params.put("response_type", "code");
        params.put("scope", "openid profile");
        params.put("state", state);
        params.put("nonce", nonce);
        params.put("code_challenge", challenge);
        params.put("code_challenge_method", "S256");
        return discovery.authorizationEndpoint() + "?" + form(params);
    }

    public Identity exchangeAndValidate(String code, AdminSessionStore.PendingLogin pending)
            throws IOException, InterruptedException, java.text.ParseException, com.nimbusds.jose.JOSEException {
        if (code == null || code.isBlank() || code.length() > 4096) {
            throw new SecurityException("Missing authorization code");
        }
        Discovery discovery = discovery();
        Map<String, String> params = new LinkedHashMap<>();
        params.put("grant_type", "authorization_code");
        params.put("client_id", config.get("keycloak.client_id"));
        params.put("client_secret", config.get("keycloak.client_secret"));
        params.put("redirect_uri", CALLBACK);
        params.put("code", code);
        params.put("code_verifier", pending.codeVerifier());
        Map<?, ?> tokenResponse = postForm(discovery.tokenEndpoint(), params);
        Object access = tokenResponse.get("access_token");
        Object id = tokenResponse.get("id_token");
        if (!(access instanceof String accessToken) || !(id instanceof String idToken)) {
            throw new SecurityException("Keycloak did not return required tokens");
        }
        SignedJWT jwt = SignedJWT.parse(accessToken);
        verifySignature(jwt, discovery.jwksUri());
        SignedJWT idJwt = SignedJWT.parse(idToken);
        verifySignature(idJwt, discovery.jwksUri());
        var idClaims = idJwt.getJWTClaimsSet();
        if (!config.get("keycloak.issuer").equals(idClaims.getIssuer())
                || idClaims.getAudience() == null || !idClaims.getAudience().contains(config.get("keycloak.client_id"))
                || (idClaims.getAudience().size() > 1
                    && !config.get("keycloak.client_id").equals(idClaims.getStringClaim("azp")))
                || (idClaims.getStringClaim("azp") != null
                    && !config.get("keycloak.client_id").equals(idClaims.getStringClaim("azp")))
                || !tokenTimeValid(toInstant(idClaims.getExpirationTime()), toInstant(idClaims.getNotBeforeTime()),
                    Instant.now())
                || !pending.nonce().equals(idClaims.getStringClaim("nonce"))) {
            throw new SecurityException("Keycloak ID token validation failed");
        }
        var claims = jwt.getJWTClaimsSet();
        Instant now = Instant.now();
        if (!config.get("keycloak.issuer").equals(claims.getIssuer())
                || claims.getSubject() == null || !claims.getSubject().equals(idClaims.getSubject())
                || claims.getAudience() == null || !claims.getAudience().contains(config.get("keycloak.client_id"))
                || (claims.getAudience().size() > 1
                    && !config.get("keycloak.client_id").equals(claims.getStringClaim("azp")))
                || (claims.getStringClaim("azp") != null
                    && !config.get("keycloak.client_id").equals(claims.getStringClaim("azp")))
                || !tokenTimeValid(toInstant(claims.getExpirationTime()), toInstant(claims.getNotBeforeTime()), now)) {
            throw new SecurityException("Keycloak access token validation failed");
        }
        if (!hasAdminRole(claims.getClaim("resource_access"))) throw new AdminForbiddenException();
        String subject = claims.getSubject();
        if (subject == null || subject.isBlank()) throw new SecurityException("Token subject is missing");
        String name = claims.getStringClaim("name");
        if (name == null || name.isBlank()) name = claims.getStringClaim("preferred_username");
        if (name == null || name.isBlank()) name = subject;
        return new Identity(subject, name, idToken);
    }

    public String logoutUrl(String idToken) throws IOException, InterruptedException {
        String endpoint = discovery().endSessionEndpoint();
        if (endpoint == null || endpoint.isBlank()) return LOGOUT_RETURN;
        Map<String, String> params = new LinkedHashMap<>();
        if (idToken != null) params.put("id_token_hint", idToken);
        params.put("post_logout_redirect_uri", LOGOUT_RETURN);
        params.put("client_id", config.get("keycloak.client_id"));
        return endpoint + "?" + form(params);
    }

    private Discovery discovery() throws IOException, InterruptedException {
        URI issuer = URI.create(config.get("keycloak.issuer"));
        String path = issuer.toString().replaceAll("/+$", "") + "/.well-known/openid-configuration";
        Map<?, ?> json = getJson(path);
        String returnedIssuer = string(json.get("issuer"));
        if (!config.get("keycloak.issuer").equals(returnedIssuer)) {
            throw new IOException("Keycloak discovery issuer mismatch");
        }
        return new Discovery(required(json, "authorization_endpoint"), required(json, "token_endpoint"),
                required(json, "jwks_uri"), string(json.get("end_session_endpoint")));
    }

    private void verifySignature(SignedJWT jwt, String jwksUri)
            throws IOException, InterruptedException, com.nimbusds.jose.JOSEException {
        JWSAlgorithm algorithm = jwt.getHeader().getAlgorithm();
        String kid = jwt.getHeader().getKeyID();
        if (kid == null || kid.isBlank()) throw new SecurityException("Access token has no signing key");
        JWKSet jwks;
        try {
            jwks = JWKSet.parse(getText(jwksUri));
        } catch (java.text.ParseException e) {
            throw new IOException("Invalid Keycloak JWKS response", e);
        }
        JWK key = jwks.getKeyByKeyId(kid);
        if (key == null || key.isPrivate()) throw new SecurityException("Unknown Keycloak signing key");
        boolean valid;
        if (JWSAlgorithm.RS256.equals(algorithm) && key instanceof RSAKey rsa) {
            valid = jwt.verify(new RSASSAVerifier(rsa.toRSAPublicKey()));
        } else if (JWSAlgorithm.ES256.equals(algorithm) && key instanceof ECKey ec) {
            valid = jwt.verify(new ECDSAVerifier(ec.toECPublicKey()));
        } else {
            throw new SecurityException("Unsupported Keycloak token signature");
        }
        if (!valid) throw new SecurityException("Invalid Keycloak token signature");
    }

    private Map<?, ?> postForm(String endpoint, Map<String, String> params)
            throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint))
                .timeout(java.time.Duration.ofSeconds(10))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form(params))).build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IOException("Keycloak token exchange failed with HTTP " + response.statusCode());
        }
        try {
            return JSONObjectUtils.parse(response.body());
        } catch (java.text.ParseException e) {
            throw new IOException("Invalid Keycloak token response", e);
        }
    }

    private Map<?, ?> getJson(String url) throws IOException, InterruptedException {
        try {
            return JSONObjectUtils.parse(getText(url));
        } catch (java.text.ParseException e) {
            throw new IOException("Invalid Keycloak discovery response", e);
        }
    }

    private String getText(String url) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url)).timeout(java.time.Duration.ofSeconds(10))
                .header("Accept", "application/json").GET().build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IOException("Keycloak request failed with HTTP " + response.statusCode());
        }
        return response.body();
    }

    private static Map<?, ?> mapClaim(Object value) {
        return value instanceof Map<?, ?> map ? map : Map.of();
    }

    static boolean hasAdminRole(Object resourceAccess) {
        Map<?, ?> resources = mapClaim(resourceAccess);
        Map<?, ?> certissuer = mapClaim(resources.get("certissuer"));
        Object rolesValue = certissuer.get("roles");
        return rolesValue instanceof List<?> roles && roles.contains("cert-admin");
    }

    static boolean tokenTimeValid(Instant expiration, Instant notBefore, Instant now) {
        return expiration != null && expiration.isAfter(now)
                && (notBefore == null || !notBefore.isAfter(now.plusSeconds(60)));
    }

    private static Instant toInstant(java.util.Date value) {
        return value == null ? null : value.toInstant();
    }

    private static String required(Map<?, ?> values, String key) throws IOException {
        String value = string(values.get(key));
        if (value == null || value.isBlank()) throw new IOException("Keycloak discovery is missing " + key);
        return value;
    }

    private static String string(Object value) {
        return value instanceof String text ? text : null;
    }

    private static String form(Map<String, String> params) {
        return params.entrySet().stream()
                .map(e -> encode(e.getKey()) + "=" + encode(e.getValue()))
                .collect(java.util.stream.Collectors.joining("&"));
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String randomValue() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static byte[] sha256(byte[] input) {
        try {
            return java.security.MessageDigest.getInstance("SHA-256").digest(input);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }

    public static final class AdminForbiddenException extends SecurityException {
        private static final long serialVersionUID = 1L;
    }
}
