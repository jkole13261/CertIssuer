package com.embertrack.certissuer.admin;

import com.embertrack.certissuer.config.AppConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;

@WebServlet("/admin/callback")
public final class AdminCallbackServlet extends HttpServlet {
    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response)
            throws ServletException, IOException {
        AdminSessionStore sessions = service(request, AdminSessionStore.class);
        AdminSessionStore.PendingLogin pending = sessions.consumeLogin(request.getParameter("state"),
                AdminSessionStore.flowBinding(request));
        AdminSessionStore.clearFlowCookie(response);
        if (pending == null) {
            AdminServlet.page(response, HttpServletResponse.SC_BAD_REQUEST, "Sign-in failed",
                    "The login state was missing, expired, or already used. Please try again.",
                    request.getContextPath() + "/admin/login");
            return;
        }
        try {
            KeycloakClient.Identity identity = service(request, KeycloakClient.class)
                    .exchangeAndValidate(request.getParameter("code"), pending);
            sessions.invalidateExisting(request);
            sessions.createSession(identity.subject(), identity.displayName(), identity.idToken(), response);
            response.sendRedirect(request.getContextPath() + "/admin");
        } catch (KeycloakClient.AdminForbiddenException e) {
            AdminServlet.page(response, HttpServletResponse.SC_FORBIDDEN, "Admin access required",
                    "You are signed in, but your account does not have the cert-admin role.",
                    request.getContextPath() + "/admin/login");
        } catch (SecurityException | com.nimbusds.jose.JOSEException | java.text.ParseException e) {
            AdminServlet.page(response, HttpServletResponse.SC_UNAUTHORIZED, "Sign-in failed",
                    "Keycloak returned an invalid or expired sign-in token. Please try again.",
                    request.getContextPath() + "/admin/login");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ServletException("Keycloak sign-in was interrupted", e);
        }
    }

    private static <T> T service(HttpServletRequest request, Class<T> type) {
        return type.cast(request.getServletContext().getAttribute(type.getName()));
    }
}
