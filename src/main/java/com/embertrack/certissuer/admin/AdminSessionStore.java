package com.embertrack.certissuer.admin;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public final class AdminSessionStore {
    public static final String COOKIE_NAME = "CERTADMIN";
    public static final String FLOW_COOKIE_NAME = "CERTADMIN_FLOW";
    private static final long IDLE_SECONDS = 1800;
    private static final SecureRandom RANDOM = new SecureRandom();
    private final Map<String, AdminSession> sessions = new ConcurrentHashMap<>();
    private final Map<String, PendingLogin> logins = new ConcurrentHashMap<>();

    public record AdminSession(String subject, String displayName, String idToken, String csrfToken,
                               Instant lastAccess) {}
    public record PendingLogin(String nonce, String codeVerifier, String browserBindingHash, Instant expiresAt) {}

    public String createLogin(String state, String nonce, String verifier, String browserBinding) {
        prune();
        if (logins.size() > 1000) {
            throw new IllegalStateException("Too many pending admin logins");
        }
        logins.put(state, new PendingLogin(nonce, verifier, digest(browserBinding), Instant.now().plusSeconds(600)));
        return state;
    }

    public PendingLogin consumeLogin(String state, String browserBinding) {
        if (state == null || state.isBlank()) return null;
        PendingLogin login = logins.get(state);
        if (login == null || browserBinding == null || browserBinding.isBlank()
                || !MessageDigest.isEqual(login.browserBindingHash().getBytes(java.nio.charset.StandardCharsets.US_ASCII),
                    digest(browserBinding).getBytes(java.nio.charset.StandardCharsets.US_ASCII))) return null;
        if (!login.expiresAt().isAfter(Instant.now())) {
            logins.remove(state, login);
            return null;
        }
        return logins.remove(state, login) ? login : null;
    }

    public String createSession(String subject, String displayName, String idToken,
                                HttpServletResponse response) {
        byte[] raw = new byte[32];
        RANDOM.nextBytes(raw);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        String csrf = randomValue();
        sessions.put(digest(token), new AdminSession(subject, displayName, idToken, csrf, Instant.now()));
        setCookie(response, token, IDLE_SECONDS);
        return csrf;
    }

    public AdminSession get(HttpServletRequest request, HttpServletResponse response) {
        String token = cookie(request);
        if (token == null) return null;
        String key = digest(token);
        AdminSession current = sessions.get(key);
        if (current == null || current.lastAccess().plusSeconds(IDLE_SECONDS).isBefore(Instant.now())) {
            sessions.remove(key);
            clearCookie(response);
            return null;
        }
        AdminSession touched = new AdminSession(current.subject(), current.displayName(),
                current.idToken(), current.csrfToken(), Instant.now());
        sessions.replace(key, current, touched);
        setCookie(response, token, IDLE_SECONDS);
        return touched;
    }

    public void invalidate(HttpServletRequest request, HttpServletResponse response) {
        invalidateExisting(request);
        clearCookie(response);
    }

    public void invalidateExisting(HttpServletRequest request) {
        String token = cookie(request);
        if (token != null) sessions.remove(digest(token));
    }

    public static String flowBinding() {
        return randomValue();
    }

    public static String flowBinding(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) return null;
        for (Cookie cookie : cookies) {
            if (FLOW_COOKIE_NAME.equals(cookie.getName())) return cookie.getValue();
        }
        return null;
    }

    public static void setFlowCookie(HttpServletResponse response, String binding) {
        response.addHeader("Set-Cookie", FLOW_COOKIE_NAME + "=" + binding + "; Path=/admin/callback; Max-Age=600"
                + "; Secure; HttpOnly; SameSite=Lax");
    }

    public static void clearFlowCookie(HttpServletResponse response) {
        response.addHeader("Set-Cookie", FLOW_COOKIE_NAME + "=; Path=/admin/callback; Max-Age=0"
                + "; Secure; HttpOnly; SameSite=Lax");
    }

    public static boolean validCsrf(AdminSession session, String value) {
        if (session == null || value == null) return false;
        return MessageDigest.isEqual(session.csrfToken().getBytes(java.nio.charset.StandardCharsets.UTF_8),
                value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private void prune() {
        Instant now = Instant.now();
        logins.entrySet().removeIf(entry -> entry.getValue().expiresAt().isBefore(now));
        sessions.entrySet().removeIf(entry -> entry.getValue().lastAccess().plusSeconds(IDLE_SECONDS).isBefore(now));
    }

    private static String cookie(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) return null;
        for (Cookie cookie : cookies) {
            if (COOKIE_NAME.equals(cookie.getName())) return cookie.getValue();
        }
        return null;
    }

    private static String digest(String value) {
        try {
            return Base64.getUrlEncoder().withoutPadding().encodeToString(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }

    private static String randomValue() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static void setCookie(HttpServletResponse response, String token, long maxAge) {
        response.addHeader("Set-Cookie", COOKIE_NAME + "=" + token + "; Path=/admin; Max-Age=" + maxAge
                + "; Secure; HttpOnly; SameSite=Lax");
    }

    private static void clearCookie(HttpServletResponse response) {
        response.addHeader("Set-Cookie", COOKIE_NAME + "=; Path=/admin; Max-Age=0; Secure; HttpOnly; SameSite=Lax");
    }
}
