package com.embertrack.certissuer.lti;

import com.embertrack.certissuer.config.AppConfig;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;

class LtiTokenValidatorTest {
    private static final String NONCE = "nonce-for-test";
    private static final String CLAIM_URI = "https://canvas.instructure.com/lti/claim";

    @TempDir
    Path tempDir;

    private AppConfig config;
    private RSAKey signingKey;
    private InMemoryNonceStore nonceStore;

    @BeforeEach
    void setUp() throws Exception {
        Path configFile = tempDir.resolve("certissuer.properties");
        Files.writeString(configFile, """
                app_url=https://certs.example.test
                issuer=https://canvas.example.test
                auth_url=https://canvas.example.test/authorize
                jwks_url=https://canvas.example.test/jwks
                api_base=https://canvas.example.test/api/v1
                client_id=client-123
                deployment_id=deployment-456
                canvas.api_token=test-only
                keycloak.issuer=https://keycloak.example.test/realm
                keycloak.client_id=test-client
                keycloak.client_secret=test-secret
                db.url=jdbc:mysql://127.0.0.1:3306/certissuer
                db.user=certissuer_test
                db.pass=test-only
                lti.canvas_claim_uri=https://canvas.instructure.com/lti/claim
                """);
        config = AppConfig.load(configFile);
        signingKey = new com.nimbusds.jose.jwk.gen.RSAKeyGenerator(2048).keyID("test-key").generate();
        nonceStore = new InMemoryNonceStore();
    }

    @Test
    void acceptsSignedLaunchAndReadsIdsFromCanvasCustomClaim() throws Exception {
        LtiLaunch launch = validator(signingKey).validate(token(signingKey, validClaims(NONCE)), NONCE);

        assertEquals("Ada Lovelace", launch.name());
        assertEquals("user-17", launch.canvasUserId());
        assertEquals("course-42", launch.canvasCourseId());
        assertEquals(1, nonceStore.consumedCount());
        assertFalse(launch.learner());
    }

    @Test
    void retainsOnlyTheSignedLearnerRole() throws Exception {
        JWTClaimsSet claims = new JWTClaimsSet.Builder(validClaims(NONCE))
                .claim("https://purl.imsglobal.org/spec/lti/claim/roles",
                        java.util.List.of("http://purl.imsglobal.org/vocab/lis/v2/membership#Learner"))
                .build();
        assertTrue(validator(signingKey).validate(token(signingKey, claims), NONCE).learner());
    }

    @Test
    void rejectsTamperedSignature() throws Exception {
        RSAKey otherKey = new com.nimbusds.jose.jwk.gen.RSAKeyGenerator(2048).keyID("test-key").generate();

        assertThrows(JOSEException.class,
                () -> validator(signingKey).validate(token(otherKey, validClaims(NONCE)), NONCE));
        assertEquals(0, nonceStore.consumedCount());
    }

    @Test
    void rejectsWrongDeploymentAndDoesNotConsumeNonce() throws Exception {
        JWTClaimsSet claims = new JWTClaimsSet.Builder(validClaims(NONCE))
                .claim("https://purl.imsglobal.org/spec/lti/claim/deployment_id", "other-deployment")
                .build();

        assertThrows(JOSEException.class, () -> validator(signingKey).validate(token(signingKey, claims), NONCE));
        assertEquals(0, nonceStore.consumedCount());
    }

    @Test
    void rejectsTokenWithoutLtiMessageType() throws Exception {
        JWTClaimsSet claims = new JWTClaimsSet.Builder(validClaims(NONCE))
                .claim("https://purl.imsglobal.org/spec/lti/claim/message_type", null)
                .build();

        assertThrows(JOSEException.class, () -> validator(signingKey).validate(token(signingKey, claims), NONCE));
        assertEquals(0, nonceStore.consumedCount());
    }

    @Test
    void rejectsExpiredToken() throws Exception {
        JWTClaimsSet claims = new JWTClaimsSet.Builder(validClaims(NONCE))
                .expirationTime(Date.from(Instant.now().minusSeconds(120)))
                .build();

        assertThrows(JOSEException.class, () -> validator(signingKey).validate(token(signingKey, claims), NONCE));
        assertEquals(0, nonceStore.consumedCount());
    }

    @Test
    void rejectsReusedNonce() throws Exception {
        String signedToken = token(signingKey, validClaims(NONCE));
        LtiTokenValidator validator = validator(signingKey);

        validator.validate(signedToken, NONCE);
        assertThrows(NonceReplayException.class, () -> validator.validate(signedToken, NONCE));
    }

    private LtiTokenValidator validator(RSAKey key) {
        return new LtiTokenValidator(config, keyId -> key.toRSAPublicKey(), nonceStore);
    }

    private String token(RSAKey key, JWTClaimsSet claims) throws Exception {
        SignedJWT signed = new SignedJWT(
                new com.nimbusds.jose.JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(), claims);
        signed.sign(new RSASSASigner(key));
        return signed.serialize();
    }

    private JWTClaimsSet validClaims(String nonce) {
        Map<String, Object> canvas = new HashMap<>();
        canvas.put("user_id", "user-17");
        canvas.put("course_id", "course-42");
        return new JWTClaimsSet.Builder()
                .issuer("https://canvas.example.test")
                .audience("client-123")
                .expirationTime(Date.from(Instant.now().plusSeconds(300)))
                .issueTime(new Date())
                .subject("canvas-user")
                .claim("name", "Ada Lovelace")
                .claim("nonce", nonce)
                .claim("https://purl.imsglobal.org/spec/lti/claim/deployment_id", "deployment-456")
                .claim("https://purl.imsglobal.org/spec/lti/claim/message_type", "LtiResourceLinkRequest")
                .claim("https://purl.imsglobal.org/spec/lti/claim/version", "1.3.0")
                .claim(CLAIM_URI, canvas)
                .build();
    }

    private static final class InMemoryNonceStore implements NonceStore {
        private final Map<String, Instant> consumed = new HashMap<>();
        private final AtomicInteger count = new AtomicInteger();

        @Override
        public synchronized void consume(String nonce, Instant expiresAt) throws IOException {
            if (consumed.putIfAbsent(nonce, expiresAt) != null) {
                throw new NonceReplayException();
            }
            count.incrementAndGet();
        }

        int consumedCount() {
            return count.get();
        }
    }
}
