package com.embertrack.certissuer.lti;

import java.io.IOException;
import java.time.Instant;

public interface NonceStore {
    void consume(String nonce, Instant expiresAt) throws IOException;
}
