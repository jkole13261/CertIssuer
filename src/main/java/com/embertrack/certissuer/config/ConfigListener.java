package com.embertrack.certissuer.config;

import com.embertrack.certissuer.lti.JdbcNonceStore;
import com.embertrack.certissuer.lti.JwksKeyProvider;
import com.embertrack.certissuer.lti.LtiTokenValidator;
import com.embertrack.certissuer.admin.AdminSessionStore;
import com.embertrack.certissuer.admin.CanvasClient;
import com.embertrack.certissuer.admin.KeycloakClient;
import jakarta.servlet.ServletContextEvent;
import jakarta.servlet.ServletContextListener;
import jakarta.servlet.annotation.WebListener;

import java.net.URI;

@WebListener
public final class ConfigListener implements ServletContextListener {
    @Override
    public void contextInitialized(ServletContextEvent event) {
        try {
            AppConfig config = AppConfig.loadFromEnvironment();
            Class.forName("com.mysql.cj.jdbc.Driver");
            DriverManagerDataSource dataSource = new DriverManagerDataSource(
                    config.get("db.url"), config.get("db.user"), config.get("db.pass"));
            event.getServletContext().setAttribute(AppConfig.class.getName(), config);
            event.getServletContext().setAttribute(DriverManagerDataSource.class.getName(), dataSource);
            event.getServletContext().setAttribute(AdminSessionStore.class.getName(), new AdminSessionStore());
            event.getServletContext().setAttribute(KeycloakClient.class.getName(), new KeycloakClient(config));
            event.getServletContext().setAttribute(CanvasClient.class.getName(), new CanvasClient(config));
            event.getServletContext().setAttribute(LtiTokenValidator.class.getName(),
                    new LtiTokenValidator(config, new JwksKeyProvider(URI.create(config.get("jwks_url"))),
                            new JdbcNonceStore(dataSource)));
        } catch (Exception e) {
            throw new IllegalStateException("CertIssuer configuration could not be loaded", e);
        }
    }
}
