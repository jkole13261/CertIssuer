package com.embertrack.certissuer.config;

import com.embertrack.certissuer.lti.JdbcNonceStore;
import com.embertrack.certissuer.lti.JwksKeyProvider;
import com.embertrack.certissuer.lti.LtiTokenValidator;
import com.embertrack.certissuer.admin.AdminSessionStore;
import com.embertrack.certissuer.admin.CanvasClient;
import com.embertrack.certissuer.admin.AlertService;
import com.embertrack.certissuer.admin.KeycloakClient;
import com.embertrack.certissuer.certificate.GradeMonitor;
import jakarta.servlet.ServletContextEvent;
import jakarta.servlet.ServletContextListener;
import jakarta.servlet.annotation.WebListener;

import java.net.URI;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

@WebListener
public final class ConfigListener implements ServletContextListener {
    private ScheduledExecutorService monitor;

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
            AlertService alerts = new AlertService(dataSource, config);
            event.getServletContext().setAttribute(AlertService.class.getName(), alerts);
            CanvasClient canvas = new CanvasClient(config, alerts);
            event.getServletContext().setAttribute(CanvasClient.class.getName(), canvas);
            event.getServletContext().setAttribute(LtiTokenValidator.class.getName(),
                    new LtiTokenValidator(config, new JwksKeyProvider(URI.create(config.get("jwks_url"))),
                            new JdbcNonceStore(dataSource)));
            monitor = Executors.newSingleThreadScheduledExecutor();
            monitor.scheduleWithFixedDelay(new GradeMonitor(dataSource, canvas, alerts), 0, 1, TimeUnit.HOURS);
        } catch (Exception e) {
            throw new IllegalStateException("CertIssuer configuration could not be loaded", e);
        }
    }

    @Override
    public void contextDestroyed(ServletContextEvent event) {
        if (monitor != null) monitor.shutdownNow();
    }
}
