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
            assertTrue(text.contains(number));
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
            assertTrue(new PDFTextStripper().getText(pdf).contains(reissued));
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
