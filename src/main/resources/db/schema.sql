CREATE TABLE lti_used_nonces (
    nonce_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    expires_at DATETIME(6) NOT NULL,
    PRIMARY KEY (nonce_hash),
    INDEX idx_lti_used_nonces_expires_at (expires_at)
) ENGINE=InnoDB;
