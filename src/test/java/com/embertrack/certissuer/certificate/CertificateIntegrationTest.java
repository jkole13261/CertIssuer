package com.embertrack.certissuer.certificate;

import com.embertrack.certissuer.admin.AdminRepository;
import com.embertrack.certissuer.admin.CanvasClient;
import com.embertrack.certissuer.config.DriverManagerDataSource;
import com.embertrack.certissuer.lti.LtiLaunch;
import jakarta.servlet.ServletConfig;
import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.util.Map;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "CERTISSUER_TEST_JDBC_URL", matches = ".+")
class CertificateIntegrationTest {
    @Test void simultaneousLaunchesIssueOnceAndDownloadsEnforceOwnershipAndRevocation() throws Exception {
        DriverManagerDataSource db = dataSource();
        long course = ThreadLocalRandom.current().nextLong(1_000_000, 1_000_000_000);
        long student = 721;
        var repo = new CertificateRepository(db);
        repo.saveBranding(new CertificateRepository.Branding("Department", image(), image()), "test");
        new AdminRepository(db).saveSettings(settings(course), "test");
        CountDownLatch bothAtCanvas = new CountDownLatch(2);
        CanvasClient canvas = new CanvasClient(null) {
            @Override public Map<String, Object> courseProgress(long c, long s) throws IOException {
                bothAtCanvas.countDown();
                try {
                    if (!bothAtCanvas.await(10, TimeUnit.SECONDS)) throw new IOException("Launches did not overlap");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException(e);
                }
                return Map.of("requirement_count", 1, "requirement_completed_count", 1,
                        "completed_at", "2026-03-04T12:00:00Z");
            }
        };
        CertificateServlet servlet = servlet(db, canvas);
        LtiLaunch launch = new LtiLaunch("Élodie García", Long.toString(student), Long.toString(course), true);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var one = executor.submit(() -> invoke(servlet, launch, null));
            var two = executor.submit(() -> invoke(servlet, launch, null));
            assertTrue(one.get(30, TimeUnit.SECONDS).body.toString().contains("Download PDF"));
            assertTrue(two.get(30, TimeUnit.SECONDS).body.toString().contains("Download PDF"));
        } finally {
            executor.shutdownNow();
        }
        var issued = repo.findCycle(course, student, "cycle");
        assertNotNull(issued);
        try (Connection c = db.getConnection(); PreparedStatement s = c.prepareStatement(
                "SELECT COUNT(*) FROM issued_certificates WHERE course_id=? AND student_id=?")) {
            s.setLong(1, course); s.setLong(2, student);
            try (ResultSet r = s.executeQuery()) { assertTrue(r.next()); assertEquals(1, r.getInt(1)); }
        }
        assertEquals(404, invoke(servlet, new LtiLaunch("Other", "722", Long.toString(course), true),
                issued.number()).status.get());
        assertEquals(403, invoke(servlet, new LtiLaunch("Teacher", Long.toString(student),
                Long.toString(course), false), issued.number()).status.get());
        assertTrue(invoke(servlet, new LtiLaunch("Teacher", Long.toString(student),
                Long.toString(course), false), null).body.toString().contains("Not yet: Learner role"));
        assertTrue(repo.search("Élodie", 1).stream().anyMatch(c -> c.number().equals(issued.number())));
        byte[] download = invoke(servlet, launch, issued.number()).bytes.toByteArray();
        try (var pdf = org.apache.pdfbox.Loader.loadPDF(download)) {
            assertTrue(new org.apache.pdfbox.text.PDFTextStripper().getText(pdf)
                    .contains(repo.verificationCode(issued.number())));
        }
        new AdminRepository(db).saveSettings(new AdminRepository.CourseSettings(course, "Changed",
                BigDecimal.TEN, "New Instructor", "cycle", 24, true, null, BigDecimal.ZERO), "test");
        repo.saveBranding(new CertificateRepository.Branding("Changed Department", image(), image()), "test");
        assertArrayEquals(download, invoke(servlet, launch, issued.number()).bytes.toByteArray());
        assertTrue(repo.revoke(issued.number(), "Incorrect completion", "admin"));
        assertEquals(404, invoke(servlet, launch, issued.number()).status.get());
        assertTrue(invoke(servlet, launch, null).body.toString().contains("Revoked"));
        assertFalse(repo.revoke(issued.number(), "Again", "admin"));
    }

    @Test void inPersonLaunchRequiresProgressGradeAndSessionAndSnapshotsGrading() throws Exception {
        DriverManagerDataSource db = dataSource();
        long course = ThreadLocalRandom.current().nextLong(1_000_000, 1_000_000_000);
        long student = 741;
        var repo = new CertificateRepository(db);
        var admin = new AdminRepository(db);
        repo.saveBranding(new CertificateRepository.Branding("Department", image(), image()), "test");
        admin.saveSettings(new AdminRepository.CourseSettings(course, "Practical course", BigDecimal.TEN,
                "Instructor", "cycle", 12, false, 82L, new BigDecimal("80")), "test");
        AtomicReference<Map<String, Object>> progress = new AtomicReference<>(
                Map.of("requirement_count", 1, "requirement_completed_count", 1));
        AtomicReference<Map<String, Object>> grade = new AtomicReference<>(
                Map.of("workflow_state", "graded", "excused", true, "score", 90,
                        "grader_id", 9, "graded_at", "2026-03-06T15:00:00Z"));
        CanvasClient canvas = new CanvasClient(null) {
            @Override public Map<String, Object> courseProgress(long c, long s) { return progress.get(); }
            @Override public Map<String, Object> submission(long c, long a, long s) { return grade.get(); }
        };
        var servlet = servlet(db, canvas);
        var launch = new LtiLaunch("Student", Long.toString(student), Long.toString(course), true);
        String checklist = invoke(servlet, launch, null).body.toString();
        assertTrue(checklist.contains("Not yet: In-person submission graded and not excused"));
        assertTrue(checklist.contains("Not yet: Session date entered"));
        assertNull(repo.findCycle(course, student, "cycle"));
        grade.set(Map.of("workflow_state", "graded", "excused", false, "score", 90,
                "grader_id", 9, "graded_at", "2026-03-06T15:00:00Z"));
        assertNull(repo.findCycle(course, student, "cycle"));
        assertTrue(invoke(servlet, launch, null).body.toString().contains("Not yet: Session date entered"));
        admin.applySessionDate(course, List.of(student), LocalDate.of(2026, 3, 5), "admin");
        progress.set(Map.of("requirement_count", 0, "requirement_completed_count", 0));
        assertTrue(invoke(servlet, launch, null).body.toString().contains("Not yet: Canvas course requirements complete"));
        assertNull(repo.findCycle(course, student, "cycle"));
        progress.set(Map.of("requirement_count", 1, "requirement_completed_count", 1));
        assertTrue(invoke(servlet, launch, null).body.toString().contains("Download PDF"));
        var issued = repo.findCycle(course, student, "cycle");
        assertEquals(LocalDate.of(2026, 3, 5), issued.completion());
        assertEquals(9L, issued.graderId());
        assertEquals("2026-03-06T15:00:00Z", issued.gradedAt().toString());
    }

    @Test void canvasOutageDoesNotIssueAndPreviouslyIssuedCertificateRemainsAvailable() throws Exception {
        DriverManagerDataSource db = dataSource();
        long course = ThreadLocalRandom.current().nextLong(1_000_000, 1_000_000_000);
        long student = 731;
        var repo = new CertificateRepository(db);
        repo.saveBranding(new CertificateRepository.Branding("Department", image(), image()), "test");
        new AdminRepository(db).saveSettings(settings(course), "test");
        CanvasClient down = new CanvasClient(null) {
            @Override public Map<String, Object> courseProgress(long c, long s) throws IOException {
                throw new IOException("Canvas unavailable");
            }
        };
        var servlet = servlet(db, down);
        var launch = new LtiLaunch("Student", Long.toString(student), Long.toString(course), true);
        var failed = invoke(servlet, launch, null);
        assertTrue(failed.body.toString().contains("Canvas is unavailable"));
        assertNull(repo.findCycle(course, student, "cycle"));
        var draft = new CertificateRepository.Certificate(java.util.UUID.randomUUID().toString(), course, student,
                "cycle", "Student", "Course", BigDecimal.ONE, "Instructor", "Department",
                LocalDate.of(2026, 1, 1), LocalDate.of(2027, 1, 1), null, null, null, false, null);
        byte[] issuedPdf = CertificatePdf.render(draft, repo.branding(), false);
        repo.insert(new CertificateRepository.Certificate(draft.number(), course, student, draft.cycle(),
                draft.studentName(), draft.title(), draft.hours(), draft.instructor(), draft.department(),
                draft.completion(), draft.expiration(), null, null, issuedPdf, false, null));
        var certificate = repo.findCycle(course, student, "cycle");
        assertTrue(invoke(servlet, launch, null).body.toString().contains("Download PDF"));
        try (var pdf = org.apache.pdfbox.Loader.loadPDF(invoke(servlet, launch, certificate.number()).bytes.toByteArray())) {
            assertTrue(new org.apache.pdfbox.text.PDFTextStripper().getText(pdf)
                    .contains(repo.verificationCode(certificate.number())));
        }
    }

    private static AdminRepository.CourseSettings settings(long course) {
        return new AdminRepository.CourseSettings(course, "Course", BigDecimal.ONE, "Instructor",
                "cycle", 12, true, null, BigDecimal.ZERO);
    }

    private static DriverManagerDataSource dataSource() {
        return new DriverManagerDataSource(System.getenv("CERTISSUER_TEST_JDBC_URL"),
                System.getenv("CERTISSUER_TEST_DB_USER"), System.getenv("CERTISSUER_TEST_DB_PASSWORD"));
    }

    private static CertificateServlet servlet(DriverManagerDataSource db, CanvasClient canvas) throws Exception {
        ServletContext context = (ServletContext) Proxy.newProxyInstance(CertificateIntegrationTest.class.getClassLoader(),
                new Class<?>[]{ServletContext.class}, (p, m, a) -> {
                    if ("getAttribute".equals(m.getName())) {
                        if (DriverManagerDataSource.class.getName().equals(a[0])) return db;
                        if (CanvasClient.class.getName().equals(a[0])) return canvas;
                    }
                    return null;
                });
        ServletConfig config = (ServletConfig) Proxy.newProxyInstance(CertificateIntegrationTest.class.getClassLoader(),
                new Class<?>[]{ServletConfig.class}, (p, m, a) -> "getServletContext".equals(m.getName()) ? context : null);
        CertificateServlet servlet = new CertificateServlet();
        servlet.init(config);
        return servlet;
    }

    private static Capture invoke(CertificateServlet servlet, LtiLaunch launch, String number) throws Exception {
        HttpSession session = (HttpSession) Proxy.newProxyInstance(CertificateIntegrationTest.class.getClassLoader(),
                new Class<?>[]{HttpSession.class}, (p, m, a) -> "getAttribute".equals(m.getName()) ? launch : null);
        HttpServletRequest request = (HttpServletRequest) Proxy.newProxyInstance(
                CertificateIntegrationTest.class.getClassLoader(), new Class<?>[]{HttpServletRequest.class},
                (p, m, a) -> switch (m.getName()) {
                    case "getSession" -> session;
                    case "getParameter" -> "download".equals(a[0]) ? number : null;
                    case "getContextPath" -> "";
                    default -> null;
                });
        Capture capture = new Capture();
        servlet.doGet(request, capture.response());
        return capture;
    }

    private static byte[] image() throws IOException {
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB), "png", bytes);
        return bytes.toByteArray();
    }

    private static final class Capture {
        final AtomicInteger status = new AtomicInteger(200);
        final StringWriter body = new StringWriter();
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        HttpServletResponse response() {
            return (HttpServletResponse) Proxy.newProxyInstance(CertificateIntegrationTest.class.getClassLoader(),
                    new Class<?>[]{HttpServletResponse.class}, (p, m, a) -> switch (m.getName()) {
                        case "sendError", "setStatus" -> { status.set((Integer) a[0]); yield null; }
                        case "getWriter" -> new PrintWriter(body);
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
