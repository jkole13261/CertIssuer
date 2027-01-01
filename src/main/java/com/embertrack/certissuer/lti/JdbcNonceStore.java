package com.embertrack.certissuer.lti;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;

public final class JdbcNonceStore implements NonceStore {
    private final DataSource dataSource;

    public JdbcNonceStore(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @Override
    public void consume(String nonce, Instant expiresAt) throws IOException {
        String hash = hash(nonce);
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try (PreparedStatement prune = connection.prepareStatement(
                    "DELETE FROM lti_used_nonces WHERE expires_at < UTC_TIMESTAMP(6)");
                 PreparedStatement insert = connection.prepareStatement(
                         "INSERT INTO lti_used_nonces (nonce_hash, expires_at) VALUES (?, ?)")) {
                prune.executeUpdate();
                insert.setString(1, hash);
                insert.setObject(2, LocalDateTime.ofInstant(expiresAt, ZoneOffset.UTC));
                insert.executeUpdate();
                connection.commit();
            } catch (SQLException e) {
                connection.rollback();
                if ("23000".equals(e.getSQLState())) {
                    throw new NonceReplayException();
                }
                throw e;
            }
        } catch (NonceReplayException e) {
            throw e;
        } catch (SQLException e) {
            throw new IOException("Unable to record LTI nonce", e);
        }
    }

    private static String hash(String nonce) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(nonce.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
