package com.embertrack.certissuer.config;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

public final class AppConfig {
    private final Properties values;

    private AppConfig(Properties values) {
        this.values = values;
    }

    public static AppConfig loadFromEnvironment() throws IOException {
        String path = System.getenv("CERTISSUER_CONFIG");
        if (path == null || path.isBlank()) {
            throw new IllegalStateException("CERTISSUER_CONFIG must name the external properties file");
        }
        return load(Path.of(path));
    }

    public static AppConfig load(Path path) throws IOException {
        Properties properties = new Properties();
        try (InputStream input = Files.newInputStream(path)) {
            properties.load(input);
        }
        AppConfig config = new AppConfig(properties);
        config.validate();
        return config;
    }

    public String get(String key) {
        return values.getProperty(key);
    }

    public boolean testPageEnabled() {
        return Boolean.parseBoolean(get("lti.test_page_enabled"));
    }

    private void validate() {
        for (String key : new String[] {
                "app_url", "issuer", "auth_url", "jwks_url", "api_base",
                "client_id", "deployment_id", "canvas.api_token",
                "keycloak.issuer", "keycloak.client_id", "keycloak.client_secret",
                "db.url", "db.user", "db.pass", "lti.canvas_claim_uri"
        }) {
            if (get(key) == null || get(key).isBlank()) {
                throw new IllegalArgumentException("Missing required configuration: " + key);
            }
        }
        for (String key : new String[] {"app_url", "issuer", "auth_url", "jwks_url", "api_base",
                "keycloak.issuer"}) {
            URI uri = URI.create(get(key));
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null) {
                throw new IllegalArgumentException(key + " must be an absolute HTTPS URL");
            }
        }
        if (!get("db.url").startsWith("jdbc:mysql:")) {
            throw new IllegalArgumentException("db.url must use the MySQL JDBC driver");
        }
        if (get("lti.test_page_enabled") == null) {
            values.setProperty("lti.test_page_enabled", "false");
        }
    }
}
