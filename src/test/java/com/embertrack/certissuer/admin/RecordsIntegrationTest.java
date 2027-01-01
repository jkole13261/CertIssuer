package com.embertrack.certissuer.admin;

import com.embertrack.certissuer.certificate.CertificateRepository;
import com.embertrack.certissuer.certificate.GradeMonitor;
import com.embertrack.certissuer.config.DriverManagerDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "CERTISSUER_TEST_JDBC_URL", matches = ".+")
class RecordsIntegrationTest {
    @TempDir Path temp;
    private DriverManagerDataSource db() {
        return new DriverManagerDataSource(System.getenv("CERTISSUER_TEST_JDBC_URL"),
                System.getenv("CERTISSUER_TEST_DB_USER"), System.getenv("CERTISSUER_TEST_DB_PASSWORD"));
    }

    @Test void sessionSnapshotsSurviveCourseEditsAndIncludeUnissuedAttendees() throws Exception {
        var db = db();
        long course = ThreadLocalRandom.current().nextLong(1_000_000, 1_000_000_000);
        long student = ThreadLocalRandom.current().nextLong(1_000_000, 1_000_000_000);
        var admin = new AdminRepository(db);
        var date = LocalDate.of(2026, 4, 2);
        admin.saveSettings(new AdminRepository.CourseSettings(course, "Certificate", BigDecimal.TEN, "Instructor",
                "cycle", 12, false, 3L, BigDecimal.ONE, "Original content", "Original trainer", "Original qualifications"), "test");
        admin.applySessionDate(course, List.of(student, student + 1), date, "test", "Original course",
                List.of(new AdminRepository.Attendee(student, "No Certificate", "", "Pending"),
                        new AdminRepository.Attendee(student + 1, "With Certificate", "Nurse", "Pass")));
        var cert = new CertificateRepository.Certificate(UUID.randomUUID().toString(), course, student + 1, "cycle",
                "With Certificate", "Certificate", BigDecimal.TEN, "Instructor", "Dept", date, date.plusYears(1),
                null, null, new byte[] {1}, false, null);
        new CertificateRepository(db).insert(cert);
        admin.saveSettings(new AdminRepository.CourseSettings(course, "Changed", BigDecimal.ONE, "Other",
                "cycle", 12, true, null, BigDecimal.ZERO, "Changed", "Changed", "Changed"), "test");
        var records = new ClassRecords(db);
        var record = records.find(course, date);
        assertEquals("Original course", record.course());
        assertEquals(0, record.hours().compareTo(BigDecimal.TEN));
        assertEquals("Original content", record.summary());
        assertEquals("Original trainer", record.trainer());
        assertEquals("Original qualifications", record.qualifications());
        assertEquals(2, record.attendees().size());
        assertEquals("", record.attendees().get(0).jobTitle());
        assertNull(record.attendees().get(0).certificateNumber());
        assertEquals(cert.number(), record.attendees().get(1).certificateNumber());
        assertEquals("Nurse", admin.jobTitles().get(student + 1));
        records.logDownload(course, date, "test");
        try (Connection c = db.getConnection(); PreparedStatement s = c.prepareStatement(
                "SELECT COUNT(*) FROM admin_audit_log WHERE action='class_record_downloaded' AND course_id=?")) {
            s.setLong(1, course);
            try (ResultSet r = s.executeQuery()) { assertTrue(r.next()); assertEquals(1, r.getInt(1)); }
        }
    }

    @Test void repeatedProblemSendsOnlyOneEmailAndSmtpFailureDoesNotEscape() throws Exception {
        AlertServiceTest configs = new AlertServiceTest();
        configs.temp = temp;
        var config = configs.config(AlertServiceTest.SMTP);
        var db = db();
        AtomicInteger sent = new AtomicInteger();
        var alerts = new AlertService(db, config, (subject, body) -> sent.incrementAndGet());
        String key = "test_" + UUID.randomUUID();
        alerts.alert(key, "Problem", "No grades");
        alerts.alert(key, "Problem", "No grades");
        assertEquals(1, sent.get());
        var down = new AlertService(db, config);
        assertDoesNotThrow(() -> down.alert("down_" + UUID.randomUUID(), "Problem", "No grades"));
    }

    @Test void monitorAlertsOnNewFlagAndFailedCheckWithoutClaimingSuccess() throws Exception {
        var db = db();
        long course = ThreadLocalRandom.current().nextLong(1_000_000, 1_000_000_000);
        var settings = new AdminRepository.CourseSettings(course, "Course", BigDecimal.ONE, "Instructor",
                "cycle", 12, false, 44L, new BigDecimal("80"));
        var certificate = new CertificateRepository.Certificate(UUID.randomUUID().toString(), course, 1, "cycle",
                "Student", "Course", BigDecimal.ONE, "Instructor", "Department", LocalDate.now(),
                LocalDate.now().plusDays(100), 1L, java.time.Instant.now(), new byte[] {1}, false, null);
        new CertificateRepository(db).insert(certificate, settings);
        long certificateId;
        boolean dailyAlreadySent;
        try (Connection c = db.getConnection(); PreparedStatement s = c.prepareStatement(
                "SELECT id FROM issued_certificates WHERE certificate_number=?")) {
            s.setString(1, certificate.number());
            try (ResultSet r = s.executeQuery()) { assertTrue(r.next()); certificateId = r.getLong(1); }
        }
        try (Connection c = db.getConnection(); PreparedStatement s = c.prepareStatement(
                "SELECT COUNT(*) FROM alert_daily WHERE problem_key='canvas_daily' AND alert_date=CURRENT_DATE");
             ResultSet r = s.executeQuery()) {
            assertTrue(r.next()); dailyAlreadySent = r.getInt(1) > 0;
        }
        AlertServiceTest configs = new AlertServiceTest();
        configs.temp = temp;
        var subjects = new java.util.ArrayList<String>();
        var alerts = new AlertService(db, configs.config(AlertServiceTest.SMTP), (subject, body) -> {
            subjects.add(subject + "|" + body);
            assertFalse(body.contains("score"));
            assertFalse(body.contains("grade"));
        });
        try (Connection c = db.getConnection(); PreparedStatement s = c.prepareStatement(
                "INSERT INTO canvas_monitor_status (id,last_success,last_completed_on) "
                + "VALUES (1,'2000-01-01',DATE_SUB(CURRENT_DATE, INTERVAL 1 DAY)) "
                + "ON DUPLICATE KEY UPDATE last_success='2000-01-01',last_completed_on=DATE_SUB(CURRENT_DATE, INTERVAL 1 DAY)")) {
            s.executeUpdate();
        }
        CanvasClient canvas = new CanvasClient(null) {
            @Override public void checkConnection() throws IOException { throw new IOException("Canvas down"); }
            @Override public Map<String, Object> submission(long c, long a, long s) {
                return Map.of("workflow_state", "graded", "score", c == course ? 79 : 90, "excused", false);
            }
        };
        new GradeMonitor(db, canvas, alerts).run();
        new GradeMonitor(db, canvas, alerts).run();
        assertEquals(dailyAlreadySent ? 0 : 1, subjects.stream().filter(s -> s.contains("Canvas check failed")).count());
        assertEquals(1, subjects.stream().filter(s -> s.contains("certificate flagged")
                && s.contains("record ID: " + certificateId + ".")).count());
        assertTrue(new CertificateRepository(db).gradeFlags().stream()
                .anyMatch(flag -> flag.number().equals(certificate.number())));
        assertTrue(new AdminRepository(db).lastCanvasSuccess().startsWith("2000-01-01"));
        try (Connection c = db.getConnection(); PreparedStatement s = c.prepareStatement(
                "UPDATE canvas_monitor_status SET last_completed_on=DATE_SUB(CURRENT_DATE, INTERVAL 1 DAY) WHERE id=1")) {
            s.executeUpdate();
        }
        CanvasClient healthy = new CanvasClient(null) {
            @Override public void checkConnection() {}
            @Override public Map<String, Object> submission(long c, long a, long s) {
                return Map.of("workflow_state", "graded", "score", 90, "excused", false);
            }
        };
        new GradeMonitor(db, healthy, alerts).run();
        assertFalse(new AdminRepository(db).lastCanvasSuccess().startsWith("2000-01-01"));
    }
}
