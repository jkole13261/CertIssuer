package com.embertrack.certissuer.lti;

import com.embertrack.certissuer.config.AppConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;

@WebServlet("/lti/test")
public final class LtiTestServlet extends HttpServlet {
    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response)
            throws ServletException, IOException {
        AppConfig config = (AppConfig) getServletContext().getAttribute(AppConfig.class.getName());
        if (!config.testPageEnabled()) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        Object launchValue = request.getSession(false) == null ? null
                : request.getSession(false).getAttribute(LtiLaunchServlet.class.getName() + ".launch");
        if (!(launchValue instanceof LtiLaunch launch)) {
            response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
            return;
        }
        response.setContentType("text/html;charset=UTF-8");
        response.setHeader("Cache-Control", "no-store");
        response.getWriter().printf(
                "<!doctype html><html><head><title>CertIssuer LTI test</title></head><body>"
                        + "<h1>Validated LTI launch</h1><p>Name: %s</p><p>Canvas user ID: %s</p>"
                        + "<p>Canvas course ID: %s</p></body></html>",
                escape(launch.name()), escape(launch.canvasUserId()), escape(launch.canvasCourseId()));
    }

    private static String escape(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }
}
