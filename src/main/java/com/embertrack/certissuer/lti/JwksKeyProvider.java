package com.embertrack.certissuer.lti;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.KeyType;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.time.Instant;

public final class JwksKeyProvider implements SigningKeyProvider {
    private static final Duration CACHE_TIME = Duration.ofMinutes(5);
    private static final int MAX_JWKS_BYTES = 1_048_576;

    private final URI jwksUri;
    private final HttpClient client;
    private JWKSet cachedSet;
    private Instant cachedAt = Instant.EPOCH;

    public JwksKeyProvider(URI jwksUri) {
        this(jwksUri, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build());
    }

    JwksKeyProvider(URI jwksUri, HttpClient client) {
        this.jwksUri = jwksUri;
        this.client = client;
    }

    @Override
    public synchronized RSAPublicKey getRsaKey(String keyId) throws IOException, JOSEException {
        JWK key = currentSet(false).getKeyByKeyId(keyId);
        if (key == null) {
            key = currentSet(true).getKeyByKeyId(keyId);
        }
        if (!(key instanceof RSAKey rsaKey) || key.getKeyType() != KeyType.RSA) {
            throw new JOSEException("Unknown or unsupported signing key");
        }
        return rsaKey.toRSAPublicKey();
    }

    private JWKSet currentSet(boolean forceRefresh) throws IOException {
        if (!forceRefresh && cachedSet != null && Instant.now().isBefore(cachedAt.plus(CACHE_TIME))) {
            return cachedSet;
        }
        HttpRequest request = HttpRequest.newBuilder(jwksUri)
                .timeout(Duration.ofSeconds(5))
                .header("Accept", "application/json")
                .GET()
                .build();
        try {
            HttpResponse<java.io.InputStream> response =
                    client.send(request, HttpResponse.BodyHandlers.ofInputStream());
            try (java.io.InputStream body = response.body()) {
                if (response.statusCode() != 200) {
                    throw new IOException("Canvas JWKS request failed");
                }
                byte[] bytes = body.readNBytes(MAX_JWKS_BYTES + 1);
                if (bytes.length > MAX_JWKS_BYTES) {
                    throw new IOException("Canvas JWKS response is too large");
                }
                cachedSet = JWKSet.parse(new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
                cachedAt = Instant.now();
                return cachedSet;
            } catch (java.text.ParseException e) {
                throw new IOException("Canvas JWKS response is invalid", e);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Canvas JWKS request was interrupted", e);
        }
    }
}
