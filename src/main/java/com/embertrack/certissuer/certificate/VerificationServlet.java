package com.embertrack.certissuer.certificate;

import com.embertrack.certissuer.config.DriverManagerDataSource;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.owasp.encoder.Encode;

import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;

@WebServlet("/verify/*")
public final class VerificationServlet extends HttpServlet {
    private final Map<String, Bucket> buckets = new HashMap<>();
    private long lastPrunedMinute = Long.MIN_VALUE;
    private record Bucket(long minute, int count) {}

    synchronized boolean allowed(String ip, long minute) {
        if (minute != lastPrunedMinute) {
            buckets.entrySet().removeIf(entry -> entry.getValue().minute() != minute);
            lastPrunedMinute = minute;
        }
        Bucket bucket = buckets.get(ip);
        if (bucket == null && buckets.size() >= 100_000) return false;
        if (bucket != null && bucket.minute() == minute && bucket.count() >= 60) return false;
        buckets.put(ip, new Bucket(minute, bucket == null || bucket.minute() != minute ? 1 : bucket.count() + 1));
        return true;
    }

    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
        response.setHeader("X-Robots-Tag", "noindex, nofollow");
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("Referrer-Policy", "no-referrer");
        if (!allowed(request.getRemoteAddr(), System.currentTimeMillis() / 60_000)) {
            response.setStatus(429);
            response.setContentType("text/plain;charset=UTF-8");
            response.getWriter().write("Too many requests");
            return;
        }
        String path = request.getPathInfo();
        if (path == null || !path.matches("/[A-Za-z0-9_-]{22}")) {
            notFound(request, response);
            return;
        }
        boolean download = "1".equals(request.getParameter("download"));
        DriverManagerDataSource source = (DriverManagerDataSource) getServletContext()
                .getAttribute(DriverManagerDataSource.class.getName());
        try (Connection c = source.getConnection();
             PreparedStatement s = c.prepareStatement("SELECT student_name,certificate_title,completion_date,"
                     + "expiration_date,revoked_at"
                     + (download ? ",certificate_number,pdf" : "")
                     + " FROM issued_certificates WHERE verification_code=?")) {
            s.setString(1, path.substring(1));
            try (ResultSet r = s.executeQuery()) {
                if (!r.next()) {
                    notFound(request, response);
                    return;
                }
                LocalDate expiration = r.getDate("expiration_date").toLocalDate();
                String status = r.getTimestamp("revoked_at") != null ? "Revoked"
                        : expiration.isBefore(LocalDate.now()) ? "Expired" : "Valid";
                if (download) {
                    if (!"Valid".equals(status)) {
                        notFound(request, response);
                        return;
                    }
                    byte[] pdf = CertificatePdf.withVerification(r.getBytes("pdf"),
                            r.getString("certificate_number"), path.substring(1));
                    response.setContentType("application/pdf");
                    response.setHeader("Content-Disposition", "attachment; filename=\"certificate.pdf\"");
                    response.setContentLength(pdf.length);
                    response.getOutputStream().write(pdf);
                    return;
                }
                response.setContentType("text/html;charset=UTF-8");
                response.getWriter().write(pageStart(request, "Certificate verification")
                        + "<main class=\"verification-card\"><p class=\"eyebrow\">Certificate verification</p>"
                        + "<h1>Certificate status</h1><p class=\"status status-"
                        + status.toLowerCase(java.util.Locale.ROOT) + "\">" + status + "</p>"
                        + "<dl><div><dt>Name</dt><dd>" + Encode.forHtml(r.getString("student_name"))
                        + "</dd></div><div><dt>Course</dt><dd>" + Encode.forHtml(r.getString("certificate_title"))
                        + "</dd></div><div><dt>Completion date</dt><dd>" + r.getDate("completion_date")
                        + "</dd></div><div><dt>Expiration date</dt><dd>" + expiration + "</dd></div></dl>"
                        + ("Valid".equals(status) ? "<a class=\"download\" href=\"?download=1\">Download certificate PDF</a>" : "")
                        + "</main></body></html>");
            }
        } catch (SQLException e) {
            throw new IOException("Certificate verification failed", e);
        }
    }

    private static String pageStart(HttpServletRequest request, String title) {
        return "<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">"
                + "<meta name=\"robots\" content=\"noindex,nofollow\"><title>" + title + "</title>"
                + "<link rel=\"stylesheet\" href=\"" + Encode.forHtmlAttribute(request.getContextPath())
                + "/verification.css\"></head><body>";
    }

    private static void notFound(HttpServletRequest request, HttpServletResponse response) throws IOException {
        response.setStatus(HttpServletResponse.SC_NOT_FOUND);
        response.setContentType("text/html;charset=UTF-8");
        response.getWriter().write(pageStart(request, "Not found")
                + "<main class=\"verification-card\"><h1>Not found</h1>"
                + "<p>This certificate could not be found or downloaded.</p></main></body></html>");
    }
}
