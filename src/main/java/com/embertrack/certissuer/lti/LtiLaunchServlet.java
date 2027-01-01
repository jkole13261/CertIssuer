package com.embertrack.certissuer.lti;

import com.embertrack.certissuer.config.AppConfig;
import com.nimbusds.jose.JOSEException;
import jakarta.servlet.ServletException;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import java.io.IOException;

@WebServlet("/lti/launch")
public final class LtiLaunchServlet extends HttpServlet {
    private static final String LAUNCH_ATTRIBUTE = LtiLaunchServlet.class.getName() + ".launch";

    @Override
    protected void doPost(HttpServletRequest request, HttpServletResponse response)
            throws ServletException, IOException {
        if (!"application/x-www-form-urlencoded".equalsIgnoreCase(
                request.getContentType() == null ? "" : request.getContentType().split(";", 2)[0].trim())) {
            response.sendError(HttpServletResponse.SC_UNSUPPORTED_MEDIA_TYPE);
            return;
        }
        String token = request.getParameter("id_token");
        String state = request.getParameter("state");
        if (token == null || token.length() > 65_536) {
            response.sendError(HttpServletResponse.SC_BAD_REQUEST);
            return;
        }
        HttpSession session = request.getSession(false);
        PendingLogin pending = LtiLoginServlet.consumePending(session, state);
        if (pending == null) {
            response.sendError(HttpServletResponse.SC_BAD_REQUEST);
            return;
        }
        AppConfig config = (AppConfig) getServletContext().getAttribute(AppConfig.class.getName());
        LtiTokenValidator validator = (LtiTokenValidator) getServletContext()
                .getAttribute(LtiTokenValidator.class.getName());
        try {
            LtiLaunch launch = validator.validate(token, pending.nonce());
            session.setAttribute(LAUNCH_ATTRIBUTE, launch);
            response.sendRedirect(config.get("app_url") + "/certificate");
        } catch (NonceReplayException e) {
            response.sendError(HttpServletResponse.SC_UNAUTHORIZED, "LTI launch validation failed");
        } catch (JOSEException e) {
            response.sendError(HttpServletResponse.SC_UNAUTHORIZED, "LTI launch validation failed");
        } catch (IOException e) {
            response.sendError(HttpServletResponse.SC_SERVICE_UNAVAILABLE,
                    "LTI launch could not be validated; please retry");
        }
    }
}
