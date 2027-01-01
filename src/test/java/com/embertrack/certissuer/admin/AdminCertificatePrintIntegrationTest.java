package com.embertrack.certissuer.admin;

import com.embertrack.certissuer.certificate.CertificatePdf;
import com.embertrack.certissuer.certificate.CertificateRepository;
import com.embertrack.certissuer.config.DriverManagerDataSource;
import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.ByteArrayOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.awt.image.BufferedImage;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import javax.imageio.ImageIO;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "CERTISSUER_TEST_JDBC_URL", matches = ".+")
class AdminCertificatePrintIntegrationTest {
    @Test void correctionRevokesOriginalAndCreatesAuditedReplacementWithCorrectTitle() throws Exception {
        var db = new DriverManagerDataSource(System.getenv("CERTISSUER_TEST_JDBC_URL"),
                System.getenv("CERTISSUER_TEST_DB_USER"), System.getenv("CERTISSUER_TEST_DB_PASSWORD"));
        var repository = new CertificateRepository(db);
        long course = ThreadLocalRandom.current().nextLong(1_000_000, 1_000_000_000);
        String number = UUID.randomUUID().toString();
        var draft = new CertificateRepository.Certificate(number, course, 1, "cycle", "Student", "Bloodborne",
                BigDecimal.ONE, "Instructor", "Department", LocalDate.of(2026, 1, 1),
                LocalDate.of(2027, 1, 1), null, null, null, false, null);
        ByteArrayOutputStream image = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB), "png", image);
        byte[] pdf = CertificatePdf.render(draft,
                new CertificateRepository.Branding("Department", image.toByteArray(), image.toByteArray()), false);
        repository.insert(new CertificateRepository.Certificate(number, course, 1, "cycle", "Student", "Bloodborne",
                BigDecimal.ONE, "Instructor", "Department", draft.completion(), draft.expiration(), null, null, pdf, false, null));
        try (var c = db.getConnection(); var s = c.prepareStatement(
                "UPDATE issued_certificates SET grade_flag='Review required',grade_checked_on=CURRENT_DATE "
                        + "WHERE certificate_number=?")) {
            s.setString(1, number); s.executeUpdate();
        }
        String oldCode = repository.verificationCode(number);
        var sessions = new AdminSessionStore();
        Capture login = new Capture();
        String csrf = sessions.createSession("admin-subject", "Admin", "id-token", login.response());
        Cookie cookie = new Cookie(AdminSessionStore.COOKIE_NAME, login.headers.get("Set-Cookie")
                .split("=", 2)[1].split(";", 2)[0]);
        ServletContext context = (ServletContext) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{ServletContext.class}, (p, method, args) -> {
                    if (!"getAttribute".equals(method.getName())) return null;
                    if (AdminSessionStore.class.getName().equals(args[0])) return sessions;
                    if (DriverManagerDataSource.class.getName().equals(args[0])) return db;
                    return null;
                });
        Map<String, String> values = new HashMap<>(Map.of("number", number, "title", "Right to Know",
                "reason", "Incorrect course title", "csrf", csrf));
        assertEquals(400, post(context, cookie, values).status);
        assertFalse(repository.findCycle(course, 1, "cycle").revoked());
        values.put("confirm", "yes");
        values.put("csrf", "invalid");
        assertEquals(403, post(context, cookie, values).status);
        values.put("csrf", csrf);
        Capture result = post(context, cookie, values);
        var replacement = repository.findCycle(course, 1, "cycle");
        assertNotNull(result.redirect);
        assertTrue(result.redirect.contains(replacement.number()));
        assertNotEquals(number, replacement.number());
        assertEquals("Right to Know", replacement.title());
        assertEquals(draft.completion(), replacement.completion());
        assertEquals(draft.expiration(), replacement.expiration());
        assertNotEquals(oldCode, repository.verificationCode(replacement.number()));
        assertTrue(repository.findOwned(number, course, 1).revoked());
        assertArrayEquals(pdf, repository.findOwned(number, course, 1).pdf());
        assertEquals(404, invoke(context, cookie, "/certificate-print", number).status);
        try (PDDocument printed = Loader.loadPDF(invoke(context, cookie, "/certificate-print",
                replacement.number()).bytes.toByteArray())) {
            String text = new PDFTextStripper().getText(printed);
            assertTrue(text.contains("Right to Know"));
            assertFalse(text.contains("Bloodborne"));
        }
        try (var c = db.getConnection(); var s = c.prepareStatement("SELECT COUNT(*) FROM admin_audit_log "
                + "WHERE action='certificate_title_corrected' AND course_id=? AND details LIKE ?")) {
            s.setLong(1, course); s.setString(2, "%" + replacement.number() + "%");
            try (var r = s.executeQuery()) { assertTrue(r.next()); assertEquals(1, r.getInt(1)); }
        }
        try (var c = db.getConnection(); var s = c.prepareStatement("SELECT certificate_title,revoked_at,grade_flag "
                + "FROM issued_certificates WHERE verification_code=?")) {
            s.setString(1, repository.verificationCode(replacement.number()));
            try (var r = s.executeQuery()) {
                assertTrue(r.next());
                assertEquals("Right to Know", r.getString(1));
                assertNull(r.getTimestamp(2));
                assertEquals("Review required", r.getString(3));
            }
            s.setString(1, oldCode);
            try (var r = s.executeQuery()) {
                assertTrue(r.next());
                assertEquals("Bloodborne", r.getString(1));
                assertNotNull(r.getTimestamp(2));
            }
        }
        assertEquals(400, post(context, cookie, values).status);

        String invalidNumber = UUID.randomUUID().toString();
        repository.insert(new CertificateRepository.Certificate(invalidNumber, course + 1, 1, "cycle", "Student",
                "Bloodborne", BigDecimal.ONE, "Instructor", "Department", draft.completion(), draft.expiration(),
                null, null, new byte[]{1}, false, null));
        values.put("number", invalidNumber);
        assertEquals(500, post(context, cookie, values).status);
        assertFalse(repository.findCycle(course + 1, 1, "cycle").revoked());
    }

    @Test void printingDifferentCoursesUsesEachCertificatesOwnSnapshot() throws Exception {
        var db = new DriverManagerDataSource(System.getenv("CERTISSUER_TEST_JDBC_URL"),
                System.getenv("CERTISSUER_TEST_DB_USER"), System.getenv("CERTISSUER_TEST_DB_PASSWORD"));
        var repository = new CertificateRepository(db);
        long course = ThreadLocalRandom.current().nextLong(1_000_000, 1_000_000_000);
        var sessions = new AdminSessionStore();
        Capture login = new Capture();
        sessions.createSession("subject", "Admin", "id-token", login.response());
        Cookie cookie = new Cookie(AdminSessionStore.COOKIE_NAME, login.headers.get("Set-Cookie")
                .split("=", 2)[1].split(";", 2)[0]);
        ServletContext context = (ServletContext) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{ServletContext.class}, (p, method, args) -> {
                    if (!"getAttribute".equals(method.getName())) return null;
                    if (AdminSessionStore.class.getName().equals(args[0])) return sessions;
                    if (DriverManagerDataSource.class.getName().equals(args[0])) return db;
                    return null;
                });
        ByteArrayOutputStream image = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB), "png", image);
        var branding = new CertificateRepository.Branding("Department", image.toByteArray(), image.toByteArray());
        String[] titles = {"Bloodborne Pathogens", "Right to Know"};
        String[] numbers = {UUID.randomUUID().toString(), UUID.randomUUID().toString()};
        for (int i = 0; i < titles.length; i++) {
            var draft = new CertificateRepository.Certificate(numbers[i], course + i, 1, "cycle", "Student",
                    titles[i], BigDecimal.ONE, "Instructor", "Department", LocalDate.now(),
                    LocalDate.now().plusYears(1), null, null, null, false, null);
            byte[] pdf = CertificatePdf.render(draft, branding, false);
            repository.insert(new CertificateRepository.Certificate(numbers[i], course + i, 1, "cycle", "Student",
                    titles[i], BigDecimal.ONE, "Instructor", "Department", draft.completion(),
                    draft.expiration(), null, null, pdf, false, null));
        }
        for (int i = 0; i < titles.length; i++) {
            Capture printed = invoke(context, cookie, "/certificate-print", numbers[i]);
            assertEquals(200, printed.status);
            try (PDDocument pdf = Loader.loadPDF(printed.bytes.toByteArray())) {
                String text = new PDFTextStripper().getText(pdf);
                assertTrue(text.contains(titles[i]));
                assertFalse(text.contains(titles[1 - i]));
            }
        }
    }

    @Test void adminCanPrintActiveSnapshotButNotRevokedOrMissingCertificates() throws Exception {
        var db = new DriverManagerDataSource(System.getenv("CERTISSUER_TEST_JDBC_URL"),
                System.getenv("CERTISSUER_TEST_DB_USER"), System.getenv("CERTISSUER_TEST_DB_PASSWORD"));
        var repository = new CertificateRepository(db);
        String number = UUID.randomUUID().toString();
        long course = ThreadLocalRandom.current().nextLong(1_000_000, 1_000_000_000);
        var certificate = new CertificateRepository.Certificate(number, course, 1, "cycle", "Student",
                "Course", BigDecimal.ONE, "Instructor", "Department", LocalDate.now(),
                LocalDate.now().plusYears(1), null, null, null, false, null);
        ByteArrayOutputStream image = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB), "png", image);
        byte[] original = CertificatePdf.render(certificate,
                new CertificateRepository.Branding("Department", image.toByteArray(), image.toByteArray()), false);
        repository.insert(new CertificateRepository.Certificate(number, course, 1, "cycle", "Student",
                "Course", BigDecimal.ONE, "Instructor", "Department", certificate.completion(),
                certificate.expiration(), null, null, original, false, null));
        var sessions = new AdminSessionStore();
        Capture login = new Capture();
        sessions.createSession("subject", "Admin", "id-token", login.response());
        Cookie cookie = new Cookie(AdminSessionStore.COOKIE_NAME, login.headers.get("Set-Cookie")
                .split("=", 2)[1].split(";", 2)[0]);
        ServletContext context = (ServletContext) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{ServletContext.class}, (p, method, args) -> {
                    if (!"getAttribute".equals(method.getName())) return null;
                    if (AdminSessionStore.class.getName().equals(args[0])) return sessions;
                    if (DriverManagerDataSource.class.getName().equals(args[0])) return db;
                    return null;
                });
        Capture anonymous = invoke(context, null, "/certificate-print", number);
        assertTrue(anonymous.redirect.endsWith("/admin/login"));

        Capture list = invoke(context, cookie, "/certificates", number);
        assertTrue(list.text.toString().contains("/admin/certificate-print?number=" + number));
        Capture printed = invoke(context, cookie, "/certificate-print", number);
        assertEquals(200, printed.status);
        assertEquals("application/pdf", printed.contentType);
        assertTrue(printed.headers.get("Content-Disposition").startsWith("inline"));
        assertEquals("no-store", printed.headers.get("Cache-Control"));
        try (PDDocument pdf = Loader.loadPDF(printed.bytes.toByteArray())) {
            String text = new PDFTextStripper().getText(pdf);
            assertTrue(text.contains("Student"));
            assertTrue(text.contains("Course"));
            assertTrue(text.contains(repository.verificationCode(number)));
            try (PDDocument studentPdf = Loader.loadPDF(CertificatePdf.withVerification(
                    original, number, repository.verificationCode(number)))) {
                assertEquals(new PDFTextStripper().getText(studentPdf), text);
            }
        }
        assertEquals(404, invoke(context, cookie, "/certificate-print", UUID.randomUUID().toString()).status);
        assertTrue(repository.revoke(number, "Correction", "admin"));
        assertEquals(404, invoke(context, cookie, "/certificate-print", number).status);
        assertFalse(invoke(context, cookie, "/certificates", number).text.toString()
                .contains("/admin/certificate-print?number=" + number));
        assertTrue(repository.reissue(number, "admin"));
        String reissued = repository.findCycle(course, 1, "cycle").number();
        assertNotEquals(number, reissued);
        Capture reprint = invoke(context, cookie, "/certificate-print", reissued);
        assertEquals(200, reprint.status);
        try (PDDocument pdf = Loader.loadPDF(reprint.bytes.toByteArray())) {
            assertTrue(new PDFTextStripper().getText(pdf).contains(repository.verificationCode(reissued)));
        }
    }

    private Capture invoke(ServletContext context, Cookie cookie, String path, String number) throws Exception {
        HttpServletRequest request = (HttpServletRequest) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{HttpServletRequest.class}, (p, method, args) -> switch (method.getName()) {
                    case "getServletContext" -> context;
                    case "getCookies" -> cookie == null ? null : new Cookie[]{cookie};
                    case "getPathInfo" -> path;
                    case "getContextPath" -> "";
                    case "getParameter" -> switch ((String) args[0]) {
                        case "number", "q" -> number;
                        default -> null;
                    };
                    default -> null;
                });
        Capture capture = new Capture();
        new AdminServlet().doGet(request, capture.response());
        return capture;
    }

    private Capture post(ServletContext context, Cookie cookie, Map<String, String> values) throws Exception {
        HttpServletRequest request = (HttpServletRequest) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{HttpServletRequest.class}, (p, method, args) -> switch (method.getName()) {
                    case "getServletContext" -> context;
                    case "getCookies" -> new Cookie[]{cookie};
                    case "getPathInfo" -> "/correct-title";
                    case "getContextPath" -> "";
                    case "getParameter" -> values.get(args[0]);
                    default -> null;
                });
        Capture capture = new Capture();
        new AdminServlet().doPost(request, capture.response());
        return capture;
    }

    private static final class Capture {
        int status = 200;
        String redirect;
        String contentType;
        final Map<String, String> headers = new HashMap<>();
        final StringWriter text = new StringWriter();
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        HttpServletResponse response() {
            return (HttpServletResponse) Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[]{HttpServletResponse.class}, (p, method, args) -> switch (method.getName()) {
                        case "setHeader", "addHeader" -> { headers.put((String) args[0], (String) args[1]); yield null; }
                        case "sendRedirect" -> { redirect = (String) args[0]; yield null; }
                        case "setStatus", "sendError" -> { status = (Integer) args[0]; yield null; }
                        case "setContentType" -> { contentType = (String) args[0]; yield null; }
                        case "getWriter" -> new PrintWriter(text);
                        case "getOutputStream" -> new ServletOutputStream() {
                            @Override public void write(int b) { bytes.write(b); }
                            @Override public boolean isReady() { return true; }
                            @Override public void setWriteListener(WriteListener listener) {}
                        };
                        default -> null;
                    });
        }
    }
}
