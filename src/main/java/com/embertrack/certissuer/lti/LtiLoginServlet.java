package com.embertrack.certissuer.lti;

import com.embertrack.certissuer.config.AppConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.owasp.encoder.Encode;

import java.io.IOException;
import java.net.URI;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

@WebServlet("/lti/login")
public final class LtiLoginServlet extends HttpServlet {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String PENDING_LOGINS = LtiLoginServlet.class.getName() + ".pending";

    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response)
            throws ServletException, IOException {
        AppConfig config = config(request);
        String issuer = request.getParameter("iss");
        String loginHint = request.getParameter("login_hint");
        String targetLinkUri = request.getParameter("target_link_uri");
        String clientId = request.getParameter("client_id");
        if (!config.get("issuer").equals(issuer) || blank(loginHint) || !validTarget(config, targetLinkUri)
                || !config.get("client_id").equals(clientId)) {
            response.sendError(HttpServletResponse.SC_BAD_REQUEST);
            return;
        }

        String state = randomValue();
        String nonce = randomValue();
        HttpSession session = request.getSession(true);
        synchronized (session) {
            @SuppressWarnings("unchecked")
            Map<String, PendingLogin> pending =
                    (Map<String, PendingLogin>) session.getAttribute(PENDING_LOGINS);
            if (pending == null) {
                pending = new HashMap<>();
            }
            Instant cutoff = Instant.now().minusSeconds(600);
            pending.values().removeIf(login -> login.createdAt().isBefore(cutoff));
            if (pending.size() >= 5) {
                response.sendError(429);
                return;
            }
            registerPending(session, state, new PendingLogin(nonce, targetLinkUri, Instant.now()));
        }

        String redirectUri = config.get("app_url") + "/lti/launch";
        Map<String, String> parameters = new java.util.LinkedHashMap<>();
        parameters.put("scope", "openid");
        parameters.put("response_type", "id_token");
        parameters.put("response_mode", "form_post");
        parameters.put("prompt", "none");
        parameters.put("client_id", config.get("client_id"));
        parameters.put("redirect_uri", redirectUri);
        parameters.put("login_hint", loginHint);
        parameters.put("target_link_uri", targetLinkUri);
        parameters.put("state", state);
        parameters.put("nonce", nonce);
        String messageHint = request.getParameter("lti_message_hint");
        if (messageHint != null) {
            parameters.put("lti_message_hint", messageHint);
        }
        response.setContentType("text/html;charset=UTF-8");
        response.setHeader("Cache-Control", "no-store");
        response.getWriter().write(authForm(config.get("auth_url"), parameters));
    }

    @Override
    protected void doPost(HttpServletRequest request, HttpServletResponse response)
            throws ServletException, IOException {
        doGet(request, response);
    }

    static PendingLogin consumePending(HttpSession session, String state) {
        if (session == null || blank(state)) {
            return null;
        }
        synchronized (session) {
            @SuppressWarnings("unchecked")
            Map<String, PendingLogin> pending =
                    (Map<String, PendingLogin>) session.getAttribute(PENDING_LOGINS);
            if (pending == null) {
                return null;
            }
            PendingLogin login = pending.remove(state);
            if (pending.isEmpty()) {
                session.removeAttribute(PENDING_LOGINS);
            }
            return login != null && login.createdAt().isAfter(Instant.now().minusSeconds(600)) ? login : null;
        }
    }

    static void registerPending(HttpSession session, String state, PendingLogin login) {
        @SuppressWarnings("unchecked")
        Map<String, PendingLogin> pending =
                (Map<String, PendingLogin>) session.getAttribute(PENDING_LOGINS);
        if (pending == null) {
            pending = new HashMap<>();
        }
        pending.put(state, login);
        session.setAttribute(PENDING_LOGINS, pending);
    }

    private static AppConfig config(HttpServletRequest request) {
        return (AppConfig) request.getServletContext().getAttribute(AppConfig.class.getName());
    }

    private static boolean validTarget(AppConfig config, String target) {
        if (blank(target)) {
            return false;
        }
        try {
            URI base = URI.create(config.get("app_url"));
            URI candidate = URI.create(target);
            return "https".equalsIgnoreCase(candidate.getScheme())
                    && base.getHost().equalsIgnoreCase(candidate.getHost())
                    && effectivePort(base) == effectivePort(candidate)
                    && (candidate.getPath().isEmpty() || "/".equals(candidate.getPath())
                    || "/lti/launch".equals(candidate.getPath()))
                    && candidate.getUserInfo() == null && candidate.getFragment() == null;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static int effectivePort(URI uri) {
        return uri.getPort() < 0 ? 443 : uri.getPort();
    }

    static String authForm(String authUrl, Map<String, String> parameters) {
        StringBuilder html = new StringBuilder("<!doctype html><html><body><form id=\"lti-login\" method=\"get\" action=\"")
                .append(Encode.forHtmlAttribute(authUrl)).append("\">");
        parameters.forEach((name, value) -> html.append("<input type=\"hidden\" name=\"")
                .append(Encode.forHtmlAttribute(name)).append("\" value=\"")
                .append(Encode.forHtmlAttribute(value)).append("\">"));
        return html.append("<button type=\"submit\">Continue to Canvas</button></form>")
                .append("<script>document.getElementById('lti-login').submit()</script></body></html>")
                .toString();
    }

    private static String randomValue() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
