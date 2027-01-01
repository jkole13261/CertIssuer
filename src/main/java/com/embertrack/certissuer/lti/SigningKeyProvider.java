package com.embertrack.certissuer.lti;

import com.nimbusds.jose.JOSEException;

import java.io.IOException;
import java.security.interfaces.RSAPublicKey;

public interface SigningKeyProvider {
    RSAPublicKey getRsaKey(String keyId) throws IOException, JOSEException;
}
