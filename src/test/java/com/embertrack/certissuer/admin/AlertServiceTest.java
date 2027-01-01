package com.embertrack.certissuer.admin;

import com.embertrack.certissuer.config.AppConfig;
import jakarta.mail.MessagingException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class AlertServiceTest {
    @TempDir Path temp;

    AppConfig config(String smtp) throws Exception {
        Path path = temp.resolve("config.properties");
        Files.writeString(path, """
                app_url=https://certs.example.test
                issuer=https://canvas.example.test
                auth_url=https://canvas.example.test/authorize
                jwks_url=https://canvas.example.test/jwks
                api_base=https://canvas.example.test/api/v1
                client_id=canvas
                deployment_id=deployment
                canvas.api_token=test
                keycloak.issuer=https://keycloak.example.test/realm
                keycloak.client_id=admin
                keycloak.client_secret=test
                db.url=jdbc:mysql://127.0.0.1:3306/certissuer
                db.user=test
                db.pass=test
                lti.canvas_claim_uri=https://canvas.instructure.com/lti/claim
                """ + smtp);
        return AppConfig.load(path);
    }

    static final String SMTP = """
            smtp.host=127.0.0.1
            smtp.port=1
            smtp.username=test
            smtp.password=test
            smtp.from=from@example.test
            smtp.admin_to=admin@example.test
            """;

    @Test void blankSmtpDisablesEmailWithoutAccessingDatabase() throws Exception {
        var alerts = new AlertService(null, config(""));
        assertFalse(alerts.enabled());
        assertDoesNotThrow(() -> alerts.alert("problem", "subject", "body"));
        assertThrows(MessagingException.class, alerts::sendTest);
    }

    @Test void smtpDownReportsFailureForTestEmail() throws Exception {
        var alerts = new AlertService(null, config(SMTP));
        assertTrue(alerts.enabled());
        assertThrows(MessagingException.class, alerts::sendTest);
    }
}
