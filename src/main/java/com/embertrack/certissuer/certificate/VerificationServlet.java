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
        response.setContentType("text/html;charset=UTF-8");
        if (!allowed(request.getRemoteAddr(), System.currentTimeMillis() / 60_000)) {
            response.setStatus(429);
            response.getWriter().write("Too many requests");
            return;
        }
        String path = request.getPathInfo();
        if (path == null || !path.matches("/[A-Za-z0-9_-]{22}")) {
            notFound(response);
            return;
        }
        DriverManagerDataSource source = (DriverManagerDataSource) getServletContext()
                .getAttribute(DriverManagerDataSource.class.getName());
        try (Connection c = source.getConnection();
             PreparedStatement s = c.prepareStatement("SELECT student_name,certificate_title,completion_date,"
                     + "expiration_date,revoked_at FROM issued_certificates WHERE verification_code=?")) {
            s.setString(1, path.substring(1));
            try (ResultSet r = s.executeQuery()) {
                if (!r.next()) {
                    notFound(response);
                    return;
                }
                LocalDate expiration = r.getDate("expiration_date").toLocalDate();
                String status = r.getTimestamp("revoked_at") != null ? "Revoked"
                        : expiration.isBefore(LocalDate.now()) ? "Expired" : "Valid";
                response.getWriter().write("<!doctype html><html lang=\"en\"><meta charset=\"utf-8\">"
                        + "<meta name=\"robots\" content=\"noindex,nofollow\"><title>Certificate verification</title>"
                        + "<h1>" + status + "</h1><p>Name: " + Encode.forHtml(r.getString("student_name"))
                        + "</p><p>Course: " + Encode.forHtml(r.getString("certificate_title"))
                        + "</p><p>Completion date: " + r.getDate("completion_date")
                        + "</p><p>Expiration date: " + expiration + "</p></html>");
            }
        } catch (SQLException e) {
            throw new IOException("Certificate verification failed", e);
        }
    }

    private static void notFound(HttpServletResponse response) throws IOException {
        response.setStatus(HttpServletResponse.SC_NOT_FOUND);
        response.getWriter().write("<!doctype html><html lang=\"en\"><meta charset=\"utf-8\">"
                + "<meta name=\"robots\" content=\"noindex,nofollow\"><title>Not found</title>"
                + "<h1>Not found</h1></html>");
    }
}
