package com.embertrack.certissuer.lti;

import java.time.Instant;

public record PendingLogin(String nonce, String targetLinkUri, Instant createdAt)
        implements java.io.Serializable {
}
