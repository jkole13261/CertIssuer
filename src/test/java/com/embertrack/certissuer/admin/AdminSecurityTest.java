package com.embertrack.certissuer.admin;

import com.embertrack.certissuer.config.AppConfig;
import com.embertrack.certissuer.config.DriverManagerDataSource;
import jakarta.servlet.ServletContext;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AdminSecurityTest {
    @TempDir
    Path tempDir;

    @Test
    void adminRouteRedirectsWhenThereIsNoLogin() throws Exception {
        AdminSessionStore store = new AdminSessionStore();
        Map<String, Object> attributes = Map.of(AdminSessionStore.class.getName(), store);
        ResponseCapture captured = new ResponseCapture();
        HttpServletRequest request = request(null, null, context(attributes));

        new AdminServlet().doGet(request, captured.response());

        assertTrue(captured.redirect.get().endsWith("/admin/login"));
    }

    @Test
    void signedInUserWithoutCertAdminRoleIsRejected() {
        assertFalse(KeycloakClient.hasAdminRole(Map.of(
                "certissuer", Map.of("roles", java.util.List.of("teacher")))));
    }

    @Test
    void expiredAccessTokenIsRejected() {
        Instant now = Instant.now();

        assertFalse(KeycloakClient.tokenTimeValid(now.minusSeconds(1), null, now));
        assertTrue(KeycloakClient.tokenTimeValid(now.plusSeconds(60), null, now));
    }

    @Test
    void badOauthStateCannotConsumePendingLogin() {
        AdminSessionStore store = new AdminSessionStore();
        store.createLogin("expected-state", "nonce", "verifier", "browser-binding");

        assertNull(store.consumeLogin("other-state", "browser-binding"));
        assertNull(store.consumeLogin("expected-state", "wrong-binding"));
        assertTrue(store.consumeLogin("expected-state", "browser-binding") != null);
    }

    @Test
    void invalidCsrfTokenIsRejected() {
        AdminSessionStore store = new AdminSessionStore();
        ResponseCapture loginResponse = new ResponseCapture();
        store.createSession("subject", "Admin", "id-token", loginResponse.response());
        Cookie cookie = new Cookie(AdminSessionStore.COOKIE_NAME,
                loginResponse.cookie.get().split("=", 2)[1].split(";", 2)[0]);
        ResponseCapture captured = new ResponseCapture();
        HttpServletRequest request = request(new Cookie[] {cookie}, "/course",
                context(Map.of(AdminSessionStore.class.getName(), store)));

        try {
            new AdminServlet().doPost(request, captured.response());
        } catch (Exception e) {
            throw new AssertionError(e);
        }

        assertTrue(captured.status.get() == HttpServletResponse.SC_FORBIDDEN);
        assertTrue(captured.body.toString().contains("security token was missing or invalid"));
    }

    @Test
    void canvasUnavailableRaisesServiceFailureForPageHandler() throws Exception {
        Path configPath = tempDir.resolve("certissuer.properties");
        Files.writeString(configPath, """
                app_url=https://certs.example.test
                issuer=https://canvas.example.test
                auth_url=https://canvas.example.test/authorize
                jwks_url=https://canvas.example.test/jwks
                api_base=https://127.0.0.1:1/api/v1
                client_id=canvas-client
                deployment_id=deployment
                canvas.api_token=test-only
                keycloak.issuer=https://keycloak.example.test/realm
                keycloak.client_id=admin-client
                keycloak.client_secret=test-only
                db.url=jdbc:mysql://127.0.0.1:3306/certissuer
                db.user=test
                db.pass=test
                lti.canvas_claim_uri=https://canvas.instructure.com/lti/claim
                """);
        AppConfig config = AppConfig.load(configPath);
        AdminSessionStore store = new AdminSessionStore();
        ResponseCapture loginResponse = new ResponseCapture();
        store.createSession("subject", "Admin", "id-token", loginResponse.response());
        Cookie cookie = new Cookie(AdminSessionStore.COOKIE_NAME,
                loginResponse.cookie.get().split("=", 2)[1].split(";", 2)[0]);
        Map<String, Object> attributes = new HashMap<>();
        attributes.put(AdminSessionStore.class.getName(), store);
        attributes.put(CanvasClient.class.getName(), new CanvasClient(config));
        attributes.put(DriverManagerDataSource.class.getName(),
                new DriverManagerDataSource(config.get("db.url"), config.get("db.user"), config.get("db.pass")));
        ResponseCapture captured = new ResponseCapture();
        HttpServletRequest request = request(new Cookie[] {cookie}, null, context(attributes));

        new AdminServlet().doGet(request, captured.response());

        assertTrue(captured.body.toString().contains("Canvas is currently unavailable"));
    }

    private static HttpServletRequest request(Cookie[] cookies, String pathInfo, ServletContext context) {
        return (HttpServletRequest) Proxy.newProxyInstance(AdminSecurityTest.class.getClassLoader(),
                new Class<?>[] {HttpServletRequest.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getCookies" -> cookies;
                    case "getServletContext" -> context;
                    case "getPathInfo" -> pathInfo;
                    case "getContextPath" -> "";
                    default -> null;
                });
    }

    private static ServletContext context(Map<String, Object> attributes) {
        return (ServletContext) Proxy.newProxyInstance(AdminSecurityTest.class.getClassLoader(),
                new Class<?>[] {ServletContext.class}, (proxy, method, args) -> {
                    if ("getAttribute".equals(method.getName())) return attributes.get(args[0]);
                    return null;
                });
    }

    private static final class ResponseCapture {
        private final AtomicReference<String> redirect = new AtomicReference<>();
        private final AtomicReference<String> cookie = new AtomicReference<>();
        private final AtomicReference<Integer> status = new AtomicReference<>(200);
        private final StringWriter body = new StringWriter();

        private HttpServletResponse response() {
            return (HttpServletResponse) Proxy.newProxyInstance(AdminSecurityTest.class.getClassLoader(),
                    new Class<?>[] {HttpServletResponse.class}, (proxy, method, args) -> switch (method.getName()) {
                        case "addHeader" -> {
                            if ("Set-Cookie".equalsIgnoreCase((String) args[0])) cookie.set((String) args[1]);
                            yield null;
                        }
                        case "getWriter" -> new PrintWriter(body);
                        case "sendRedirect" -> {
                            redirect.set((String) args[0]);
                            yield null;
                        }
                        case "setStatus" -> {
                            status.set((Integer) args[0]);
                            yield null;
                        }
                        default -> null;
                    });
        }
    }
}
