package com.embertrack.certissuer.certificate;

import com.embertrack.certissuer.admin.AdminRepository;
import com.embertrack.certissuer.admin.CanvasClient;
import com.embertrack.certissuer.config.DriverManagerDataSource;
import jakarta.servlet.ServletConfig;
import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.IOException;
import java.io.ByteArrayOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "CERTISSUER_TEST_JDBC_URL", matches = ".+")
class VerificationIntegrationTest {
    private DriverManagerDataSource db() {
        return new DriverManagerDataSource(System.getenv("CERTISSUER_TEST_JDBC_URL"),
                System.getenv("CERTISSUER_TEST_DB_USER"), System.getenv("CERTISSUER_TEST_DB_PASSWORD"));
    }

    @Test void verificationAndReissuePreserveHistory() throws Exception {
        var db = db();
        var repo = new CertificateRepository(db);
        long course = ThreadLocalRandom.current().nextLong(1_000_000, 1_000_000_000);
        LocalDate today = LocalDate.now();
        var certificate = new CertificateRepository.Certificate(UUID.randomUUID().toString(), course, 1, "cycle",
                "Name <test>", "Course", BigDecimal.ONE, "Instructor", "Department",
                today.minusDays(1), today.plusDays(1), null, null, new byte[] {1}, false, null);
        repo.insert(certificate);
        String code = repo.verificationCode(certificate.number());
        assertTrue(code.matches("[A-Za-z0-9_-]{22}"));
        VerificationServlet servlet = servlet(db);
        var valid = invoke(servlet, code);
        assertEquals(200, valid.status().get());
        assertTrue(valid.body().toString().contains("Valid"));
        assertTrue(valid.body().toString().contains("Name &lt;test&gt;"));
        assertFalse(valid.body().toString().contains("student_id"));
        assertFalse(valid.body().toString().contains("email"));
        assertEquals("noindex, nofollow", valid.headers().get("X-Robots-Tag"));
        assertEquals(404, invoke(servlet, "AAAAAAAAAAAAAAAAAAAAAA").status().get());
        try (Connection c = db.getConnection(); PreparedStatement s = c.prepareStatement(
                "UPDATE issued_certificates SET expiration_date=? WHERE certificate_number=?")) {
            s.setDate(1, java.sql.Date.valueOf(today.minusDays(1))); s.setString(2, certificate.number());
            s.executeUpdate();
        }

        assertTrue(invoke(servlet, code).body().toString().contains("Expired"));
        assertTrue(repo.revoke(certificate.number(), "Incorrect", "admin"));
        assertTrue(invoke(servlet, code).body().toString().contains("Revoked"));
        assertTrue(repo.reissue(certificate.number(), "admin"));
        assertFalse(repo.reissue(certificate.number(), "admin"));
        var replacement = repo.findCycle(course, 1, "cycle");
        assertNotEquals(certificate.number(), replacement.number());
        assertEquals(certificate.studentName(), replacement.studentName());
        assertNotEquals(code, repo.verificationCode(replacement.number()));
        try (Connection c = db.getConnection(); PreparedStatement s = c.prepareStatement(
                "SELECT old.certificate_number FROM issued_certificates new "
                        + "JOIN issued_certificates old ON old.id=new.reissued_from WHERE new.certificate_number=?")) {
            s.setString(1, replacement.number());
            try (ResultSet r = s.executeQuery()) { assertTrue(r.next()); assertEquals(certificate.number(), r.getString(1)); }
        }
    }

    @Test void validCertificateCanBeDownloadedButExpiredOrRevokedCannot() throws Exception {
        var db = db();
        var repo = new CertificateRepository(db);
        long course = ThreadLocalRandom.current().nextLong(1_000_000, 1_000_000_000);
        LocalDate today = LocalDate.now();
        var draft = new CertificateRepository.Certificate(UUID.randomUUID().toString(), course, 1, "cycle",
                "Name <test>", "Right to Know", BigDecimal.ONE, "Instructor", "Department",
                today.minusDays(1), today, null, null, null, false, null);
        ByteArrayOutputStream image = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB), "png", image);
        byte[] pdf = CertificatePdf.render(draft,
                new CertificateRepository.Branding("Department", image.toByteArray(), image.toByteArray()), false);
        repo.insert(new CertificateRepository.Certificate(draft.number(), course, 1, "cycle", draft.studentName(),
                draft.title(), draft.hours(), draft.instructor(), draft.department(), draft.completion(),
                draft.expiration(), null, null, pdf, false, null));
        String code = repo.verificationCode(draft.number());
        VerificationServlet servlet = servlet(db);
        var page = invoke(servlet, code);
        assertTrue(page.body().toString().contains("href=\"?download=1\""));
        assertTrue(page.body().toString().contains("/app/verification.css"));
        assertTrue(page.body().toString().contains("Name &lt;test&gt;"));
        assertEquals("no-referrer", page.headers().get("Referrer-Policy"));
        var download = invoke(servlet, code, true);
        assertEquals(200, download.status().get());
        assertEquals("application/pdf", download.contentType().get());
        assertEquals("attachment; filename=\"certificate.pdf\"", download.headers().get("Content-Disposition"));
        assertEquals("no-store", download.headers().get("Cache-Control"));
        assertEquals("noindex, nofollow", download.headers().get("X-Robots-Tag"));
        try (var actual = Loader.loadPDF(download.bytes().toByteArray())) {
            String text = new PDFTextStripper().getText(actual);
            assertTrue(text.contains("Right to Know"));
            assertTrue(text.contains("Name <test>"));
            assertTrue(text.contains(code));
        }
        assertEquals(404, invoke(servlet, "AAAAAAAAAAAAAAAAAAAAAA", true).status().get());
        assertEquals(404, invoke(servlet, "invalid", true).status().get());
        try (Connection c = db.getConnection(); PreparedStatement s = c.prepareStatement(
                "UPDATE issued_certificates SET expiration_date=? WHERE certificate_number=?")) {
            s.setDate(1, java.sql.Date.valueOf(today.minusDays(1))); s.setString(2, draft.number());
            s.executeUpdate();
        }
        assertTrue(invoke(servlet, code).body().toString().contains("Expired"));
        assertFalse(invoke(servlet, code).body().toString().contains("?download=1"));
        assertEquals(404, invoke(servlet, code, true).status().get());
        try (Connection c = db.getConnection(); PreparedStatement s = c.prepareStatement(
                "UPDATE issued_certificates SET expiration_date=? WHERE certificate_number=?")) {
            s.setDate(1, java.sql.Date.valueOf(today.plusDays(1))); s.setString(2, draft.number());
            s.executeUpdate();
        }
        assertTrue(repo.revoke(draft.number(), "Incorrect", "admin"));
        assertTrue(invoke(servlet, code).body().toString().contains("Revoked"));
        assertFalse(invoke(servlet, code).body().toString().contains("?download=1"));
        assertEquals(404, invoke(servlet, code, true).status().get());
    }

    @Test void verificationEndpointReturnsTooManyRequests() throws Exception {
        VerificationServlet servlet = servlet(db());
        for (int i = 0; i < 60; i++) assertEquals(404, invoke(servlet, "invalid").status().get());
        var limited = invoke(servlet, "invalid", true);
        assertEquals(429, limited.status().get());
        assertEquals("noindex, nofollow", limited.headers().get("X-Robots-Tag"));
    }

    @Test void loweredGradeIsFlaggedAndCanvasOutageKeepsTheFlag() throws Exception {
        var db = db();
        var repo = new CertificateRepository(db);
        long course = ThreadLocalRandom.current().nextLong(1_000_000, 1_000_000_000);
        var settings = new AdminRepository.CourseSettings(course, "Course", BigDecimal.ONE, "Instructor",
                "cycle", 12, false, 44L, new BigDecimal("80"));
        var certificate = new CertificateRepository.Certificate(UUID.randomUUID().toString(), course, 1, "cycle",
                "Student", "Course", BigDecimal.ONE, "Instructor", "Department", LocalDate.now(),
                LocalDate.now().plusDays(100), 1L, java.time.Instant.now(), new byte[] {1}, false, null);
        repo.insert(certificate, settings);
        long id;
        try (Connection c = db.getConnection(); PreparedStatement s = c.prepareStatement(
                "SELECT id FROM issued_certificates WHERE certificate_number=?")) {
            s.setString(1, certificate.number());
            try (ResultSet r = s.executeQuery()) { assertTrue(r.next()); id = r.getLong(1); }
        }
        AtomicInteger checks = new AtomicInteger();
        CanvasClient canvas = new CanvasClient(null) {
            @Override public Map<String, Object> submission(long c, long a, long s) {
                if (c == course) {
                    assertEquals(44L, a);
                    checks.incrementAndGet();
                }
                return Map.of("workflow_state", "graded", "score", 79, "excused", false);
            }
        };
        new GradeMonitor(db, canvas).run();
        new GradeMonitor(db, canvas).run();
        assertEquals(1, checks.get());
        assertTrue(repo.gradeFlags().stream().anyMatch(f -> f.number().equals(certificate.number())
                && f.flag().contains("below minimum")));
        try (Connection c = db.getConnection(); PreparedStatement s = c.prepareStatement(
                "UPDATE issued_certificates SET grade_checked_on=DATE_SUB(CURRENT_DATE, INTERVAL 1 DAY) WHERE id=?")) {
            s.setLong(1, id); s.executeUpdate();
        }
        CanvasClient down = new CanvasClient(null) {
            @Override public Map<String, Object> submission(long c, long a, long s) throws IOException {
                if (c == course) throw new IOException("Canvas down");
                return Map.of("workflow_state", "graded", "score", 90, "excused", false);
            }
        };
        new GradeMonitor(db, down).run();
        try (Connection c = db.getConnection(); PreparedStatement s = c.prepareStatement(
                "SELECT grade_checked_on=CURRENT_DATE FROM issued_certificates WHERE id=?")) {
            s.setLong(1, id);
            try (ResultSet r = s.executeQuery()) { assertTrue(r.next()); assertTrue(r.getBoolean(1)); }
        }
        assertTrue(repo.gradeFlags().stream().anyMatch(f -> f.number().equals(certificate.number())));
        assertFalse(repo.findCycle(course, 1, "cycle").revoked());
    }

    private VerificationServlet servlet(DriverManagerDataSource db) throws Exception {
        ServletContext context = (ServletContext) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {ServletContext.class}, (p, m, a) -> m.getName().equals("getAttribute") ? db : null);
        ServletConfig config = (ServletConfig) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {ServletConfig.class},
                (p, m, a) -> m.getName().equals("getServletContext") ? context : null);
        VerificationServlet servlet = new VerificationServlet();
        servlet.init(config);
        return servlet;
    }

    private record Capture(AtomicInteger status, StringWriter body, Map<String, String> headers,
                           ByteArrayOutputStream bytes, java.util.concurrent.atomic.AtomicReference<String> contentType) {}

    private Capture invoke(VerificationServlet servlet, String code) throws Exception {
        return invoke(servlet, code, false);
    }

    private Capture invoke(VerificationServlet servlet, String code, boolean download) throws Exception {
        var request = (HttpServletRequest) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {HttpServletRequest.class}, (p, m, a) -> switch (m.getName()) {
                    case "getPathInfo" -> "/" + code;
                    case "getRemoteAddr" -> "127.0.0.1";
                    case "getContextPath" -> "/app";
                    case "getParameter" -> download && "download".equals(a[0]) ? "1" : null;
                    default -> null;
                });
        var result = new Capture(new AtomicInteger(200), new StringWriter(), new java.util.HashMap<>(),
                new ByteArrayOutputStream(), new java.util.concurrent.atomic.AtomicReference<>());
        var response = (HttpServletResponse) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {HttpServletResponse.class}, (p, m, a) -> switch (m.getName()) {
                    case "setStatus" -> { result.status().set((Integer) a[0]); yield null; }
                    case "setHeader" -> { result.headers().put((String) a[0], (String) a[1]); yield null; }
                    case "setContentType" -> { result.contentType().set((String) a[0]); yield null; }
                    case "getWriter" -> new PrintWriter(result.body());
                    case "getOutputStream" -> new ServletOutputStream() {
                        @Override public void write(int b) { result.bytes().write(b); }
                        @Override public boolean isReady() { return true; }
                        @Override public void setWriteListener(WriteListener listener) {}
                    };
                    default -> null;
                });
        servlet.doGet(request, response);
        return result;
    }
}
