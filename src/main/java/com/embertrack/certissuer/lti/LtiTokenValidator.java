package com.embertrack.certissuer.lti;

import com.embertrack.certissuer.config.AppConfig;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jwt.SignedJWT;

import java.io.IOException;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;

public final class LtiTokenValidator {
    private static final long CLOCK_SKEW_SECONDS = 60;

    private final AppConfig config;
    private final SigningKeyProvider keyProvider;
    private final NonceStore nonceStore;

    public LtiTokenValidator(AppConfig config, SigningKeyProvider keyProvider, NonceStore nonceStore) {
        this.config = config;
        this.keyProvider = keyProvider;
        this.nonceStore = nonceStore;
    }

    public LtiLaunch validate(String token, String expectedNonce) throws IOException, JOSEException {
        final SignedJWT jwt;
        try {
            jwt = SignedJWT.parse(token);
        } catch (java.text.ParseException e) {
            throw new JOSEException("Invalid LTI token", e);
        }
        if (!JWSAlgorithm.RS256.equals(jwt.getHeader().getAlgorithm())
                || jwt.getHeader().getKeyID() == null || jwt.getHeader().getKeyID().isBlank()) {
            throw new JOSEException("Unsupported LTI token signing key");
        }
        RSAPublicKey key = keyProvider.getRsaKey(jwt.getHeader().getKeyID());
        if (!jwt.verify(new RSASSAVerifier(key))) {
            throw new JOSEException("Invalid LTI token signature");
        }

        try {
            var claims = jwt.getJWTClaimsSet();
            Instant now = Instant.now();
            if (!config.get("issuer").equals(claims.getIssuer())) {
                throw new JOSEException("Invalid LTI token issuer");
            }
            List<String> audiences = claims.getAudience();
            if (audiences == null || !audiences.contains(config.get("client_id"))) {
                throw new JOSEException("Invalid LTI token audience");
            }
            if (audiences.size() > 1 && !config.get("client_id").equals(claims.getStringClaim("azp"))) {
                throw new JOSEException("Invalid LTI token authorized party");
            }
            if (claims.getSubject() == null || claims.getSubject().isBlank()) {
                throw new JOSEException("Missing LTI token subject");
            }
            Date issuedAt = claims.getIssueTime();
            if (issuedAt == null || issuedAt.toInstant().isAfter(now.plusSeconds(CLOCK_SKEW_SECONDS))) {
                throw new JOSEException("Invalid LTI token issue time");
            }
            if (!config.get("deployment_id").equals(
                    claims.getStringClaim("https://purl.imsglobal.org/spec/lti/claim/deployment_id"))) {
                throw new JOSEException("Invalid LTI deployment");
            }
            if (!"LtiResourceLinkRequest".equals(
                    claims.getStringClaim("https://purl.imsglobal.org/spec/lti/claim/message_type"))
                    || !"1.3.0".equals(
                    claims.getStringClaim("https://purl.imsglobal.org/spec/lti/claim/version"))) {
                throw new JOSEException("Unsupported LTI message");
            }
            if (!expectedNonce.equals(claims.getStringClaim("nonce"))) {
                throw new JOSEException("Invalid LTI nonce");
            }
            Date expiration = claims.getExpirationTime();
            if (expiration == null || expiration.toInstant().isBefore(now.minusSeconds(CLOCK_SKEW_SECONDS))) {
                throw new JOSEException("Expired LTI token");
            }
            if (issuedAt.after(expiration)) {
                throw new JOSEException("Invalid LTI token time range");
            }
            Date notBefore = claims.getNotBeforeTime();
            if (notBefore != null && notBefore.toInstant().isAfter(now.plusSeconds(CLOCK_SKEW_SECONDS))) {
                throw new JOSEException("LTI token is not yet valid");
            }
            Object canvasClaim = claims.getClaim(config.get("lti.canvas_claim_uri"));
            if (!(canvasClaim instanceof Map<?, ?> custom)) {
                throw new JOSEException("Missing Canvas launch claim");
            }
            String userId = claimString(custom, "user_id", "canvas_user_id");
            String courseId = claimString(custom, "course_id", "canvas_course_id");
            String name = claims.getStringClaim("name");
            if (name == null || name.isBlank() || userId == null || courseId == null) {
                throw new JOSEException("Missing required LTI launch identity");
            }
            nonceStore.consume(expectedNonce, expiration.toInstant().plusSeconds(CLOCK_SKEW_SECONDS));
            Object roles = claims.getClaim("https://purl.imsglobal.org/spec/lti/claim/roles");
            boolean learner = roles instanceof List<?> list
                    && list.contains("http://purl.imsglobal.org/vocab/lis/v2/membership#Learner");
            return new LtiLaunch(name, userId, courseId, learner);
        } catch (java.text.ParseException e) {
            throw new JOSEException("Invalid LTI token claims", e);
        }
    }

    private static String claimString(Map<?, ?> claims, String standardKey, String alternateKey) {
        Object value = claims.containsKey(standardKey) ? claims.get(standardKey) : claims.get(alternateKey);
        return value instanceof String text && !text.isBlank() ? text : null;
    }
}
