package com.embertrack.certissuer.lti;

import com.embertrack.certissuer.config.AppConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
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
        StringBuilder location = new StringBuilder(config.get("auth_url")).append("?")
                .append("scope=openid")
                .append("&response_type=id_token")
                .append("&response_mode=form_post")
                .append("&prompt=none")
                .append("&client_id=").append(encode(config.get("client_id")))
                .append("&redirect_uri=").append(encode(redirectUri))
                .append("&login_hint=").append(encode(loginHint))
                .append("&target_link_uri=").append(encode(targetLinkUri))
                .append("&state=").append(encode(state))
                .append("&nonce=").append(encode(nonce));
        String messageHint = request.getParameter("lti_message_hint");
        if (messageHint != null) {
            location.append("&lti_message_hint=").append(encode(messageHint));
        }
        String redirectLocation = location.toString();
        if (!isAuthorizationRedirect(config.get("auth_url"), redirectLocation)) {
            response.sendError(HttpServletResponse.SC_BAD_REQUEST);
            return;
        }
        response.sendRedirect(redirectLocation);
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

    private static boolean isAuthorizationRedirect(String configuredUrl, String redirectLocation) {
        try {
            URI configured = URI.create(configuredUrl);
            URI redirect = URI.create(redirectLocation);
            return "https".equalsIgnoreCase(redirect.getScheme())
                    && configured.getHost().equalsIgnoreCase(redirect.getHost())
                    && effectivePort(configured) == effectivePort(redirect)
                    && configured.getPath().equals(redirect.getPath())
                    && redirect.getUserInfo() == null && redirect.getFragment() == null;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static String randomValue() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
