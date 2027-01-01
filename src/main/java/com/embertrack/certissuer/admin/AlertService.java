package com.embertrack.certissuer.admin;

import com.embertrack.certissuer.config.AppConfig;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.Transport;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Properties;
import java.util.logging.Level;
import java.util.logging.Logger;

public final class AlertService {
    private static final Logger LOG = Logger.getLogger(AlertService.class.getName());
    private final DataSource source;
    private final AppConfig config;
    private final Sender sender;

    @FunctionalInterface
    interface Sender {
        void send(String subject, String body) throws MessagingException;
    }

    public AlertService(DataSource source, AppConfig config) {
        this.source = source;
        this.config = config;
        this.sender = this::sendSmtp;
    }

    AlertService(DataSource source, AppConfig config, Sender sender) {
        this.source = source;
        this.config = config;
        this.sender = sender;
    }

    public boolean enabled() {
        for (String key : new String[] {"smtp.host", "smtp.port", "smtp.username", "smtp.password",
                "smtp.from", "smtp.admin_to"}) {
            if (config.get(key) == null || config.get(key).isBlank()) return false;
        }
        return true;
    }

    public void alert(String problem, String subject, String body) {
        if (!enabled()) return;
        try (Connection c = source.getConnection()) {
            int inserted;
            try (PreparedStatement s = c.prepareStatement("INSERT IGNORE INTO alert_daily "
                    + "(problem_key,alert_date) VALUES (?,CURRENT_DATE)")) {
                s.setString(1, problem); inserted = s.executeUpdate();
            }
            if (inserted == 1) sender.send(subject, body);
        } catch (SQLException | MessagingException | IllegalArgumentException e) {
            LOG.log(Level.WARNING, "Could not send admin alert: " + problem, e);
        }
    }

    public void sendTest() throws MessagingException {
        if (!enabled()) throw new MessagingException("Email is disabled; configure all SMTP settings.");
        sender.send("CertIssuer test email", "This is a test email from CertIssuer.");
    }

    private void sendSmtp(String subject, String body) throws MessagingException {
        Properties props = new Properties();
        props.setProperty("mail.smtp.host", config.get("smtp.host"));
        props.setProperty("mail.smtp.port", config.get("smtp.port"));
        props.setProperty("mail.smtp.auth", "true");
        props.setProperty("mail.smtp.starttls.enable", "true");
        props.setProperty("mail.smtp.starttls.required", "true");
        props.setProperty("mail.smtp.ssl.checkserveridentity", "true");
        props.setProperty("mail.smtp.connectiontimeout", "5000");
        props.setProperty("mail.smtp.timeout", "5000");
        props.setProperty("mail.smtp.writetimeout", "5000");
        Session session = Session.getInstance(props);
        MimeMessage message = new MimeMessage(session);
        message.setFrom(new InternetAddress(config.get("smtp.from"), true));
        message.setRecipients(Message.RecipientType.TO, InternetAddress.parse(config.get("smtp.admin_to"), true));
        message.setSubject(subject, "UTF-8");
        message.setText(body, "UTF-8");
        try (Transport transport = session.getTransport("smtp")) {
            transport.connect(config.get("smtp.username"), config.get("smtp.password"));
            transport.sendMessage(message, message.getAllRecipients());
        }
    }
}
