package com.embertrack.certissuer.certificate;

import java.security.SecureRandom;
import java.util.Base64;

final class VerificationCodes {
    private static final SecureRandom RANDOM = new SecureRandom();

    private VerificationCodes() {}

    static String generate() {
        byte[] bytes = new byte[16];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
