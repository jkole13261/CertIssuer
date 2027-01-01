package com.embertrack.certissuer.lti;

import java.io.IOException;

public final class NonceReplayException extends IOException {
    public NonceReplayException() {
        super("LTI nonce has already been used");
    }
}
