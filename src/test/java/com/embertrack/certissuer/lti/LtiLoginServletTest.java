package com.embertrack.certissuer.lti;

import com.embertrack.certissuer.config.AppConfig;
import jakarta.servlet.ServletContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.junit.jupiter.api.Test;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LtiLoginServletTest {
    @Test
    void canvasGetAndPostUseTheSameLoginChecks() throws Exception {
        AppConfig config = AppConfig.load(Path.of("config/certissuer.properties.example"));
        Map<String, String> fields = new HashMap<>(Map.of(
                "iss", config.get("issuer"),
                "login_hint", "canvas-login-hint",
                "client_id", config.get("client_id"),
                "lti_deployment_id", config.get("deployment_id"),
                "target_link_uri", config.get("app_url") + "/lti/launch",
                "lti_message_hint", "canvas-message-hint",
                "canvas_environment", "production",
                "canvas_region", "us-east",
                "lti_storage_target", "_parent"));
        for (boolean post : new boolean[] {false, true}) {
            assertTrue(login(post, fields, config).contains("canvas-message-hint"));
            Map<String, String> invalid = new HashMap<>(fields);
            invalid.put("iss", "https://invalid.example");
            assertTrue(login(post, invalid, config).contains("error:400"));
        }
    }

    private String login(boolean post, Map<String, String> fields, AppConfig config) throws Exception {
        Map<String, Object> attributes = new HashMap<>();
        HttpSession session = (HttpSession) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {HttpSession.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getAttribute" -> attributes.get(args[0]);
                    case "setAttribute" -> { attributes.put((String) args[0], args[1]); yield null; }
                    default -> null;
                });
        ServletContext context = (ServletContext) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {ServletContext.class}, (proxy, method, args) ->
                        method.getName().equals("getAttribute") ? config : null);
        HttpServletRequest request = (HttpServletRequest) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {HttpServletRequest.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getParameter" -> fields.get(args[0]);
                    case "getServletContext" -> context;
                    case "getSession" -> session;
                    default -> null;
                });
        StringWriter output = new StringWriter();
        AtomicInteger error = new AtomicInteger();
        HttpServletResponse response = (HttpServletResponse) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {HttpServletResponse.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getWriter" -> new PrintWriter(output);
                    case "sendError" -> { error.set((int) args[0]); yield null; }
                    default -> null;
                });
        if (post) new LtiLoginServlet().doPost(request, response);
        else new LtiLoginServlet().doGet(request, response);
        return error.get() == 0 ? output.toString() : "error:" + error.get();
    }

    @Test
    void launchStateCanOnlyBeConsumedOnce() {
        Map<String, Object> attributes = new HashMap<>();
        HttpSession session = (HttpSession) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[] {HttpSession.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getAttribute" -> attributes.get(args[0]);
                    case "setAttribute" -> {
                        attributes.put((String) args[0], args[1]);
                        yield null;
                    }
                    case "removeAttribute" -> {
                        attributes.remove(args[0]);
                        yield null;
                    }
                    default -> null;
                });
        LtiLoginServlet.registerPending(session, "one-time-state",
                new PendingLogin("one-time-nonce", "https://certs.example.test/", Instant.now()));

        assertNotNull(LtiLoginServlet.consumePending(session, "one-time-state"));
        assertNull(LtiLoginServlet.consumePending(session, "one-time-state"));
    }

    @Test
    void authorizationFormEscapesUntrustedParameterValues() {
        String html = LtiLoginServlet.authForm("https://canvas.example.test/authorize",
                Map.of("login_hint", "\" onfocus=\"alert(1)\"><script>bad()</script>"));

        assertTrue(html.contains("bad()"));
        assertFalse(html.contains("value=\"\" onfocus="));
        assertFalse(html.contains("<script>bad()"));
    }
}
