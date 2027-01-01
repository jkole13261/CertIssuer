package com.embertrack.certissuer.certificate;

import com.embertrack.certissuer.admin.AdminRepository;
import javax.sql.DataSource;
import java.io.IOException;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.TimeZone;
import java.util.UUID;

public final class CertificateRepository {
    private final DataSource dataSource;
    private static final String LIST_COLUMNS = "certificate_number,course_id,student_id,training_cycle,student_name,"
            + "certificate_title,hours,instructor_name,department_name,completion_date,expiration_date,grader_id,"
            + "graded_at,NULL AS pdf,revoked_at,revocation_reason";

    public CertificateRepository(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    public record Branding(String department, byte[] logo, byte[] signature) {}
    public record PrintableCertificate(String number, byte[] pdf, String verificationCode) {}
    public record Certificate(String number, long courseId, long studentId, String cycle, String studentName,
                              String title, BigDecimal hours, String instructor, String department,
                              LocalDate completion, LocalDate expiration, Long graderId, Instant gradedAt,
                              byte[] pdf, boolean revoked, String revocationReason) {}

    public Branding branding() throws SQLException {
        try (Connection c = dataSource.getConnection();
             PreparedStatement s = c.prepareStatement(
                     "SELECT department_name, logo, signature FROM certificate_branding WHERE id=1");
             ResultSet r = s.executeQuery()) {
            return r.next() ? new Branding(r.getString(1), r.getBytes(2), r.getBytes(3)) : null;
        }
    }

    public void saveBranding(Branding value, String actor) throws SQLException {
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement s = c.prepareStatement("INSERT INTO certificate_branding "
                        + "(id,department_name,logo,signature,updated_by,updated_at) VALUES (1,?,?,?,?,CURRENT_TIMESTAMP) "
                        + "ON DUPLICATE KEY UPDATE department_name=VALUES(department_name),logo=VALUES(logo),"
                        + "signature=VALUES(signature),updated_by=VALUES(updated_by),updated_at=CURRENT_TIMESTAMP")) {
                    s.setString(1, value.department()); s.setBytes(2, value.logo());
                    s.setBytes(3, value.signature()); s.setString(4, actor); s.executeUpdate();
                }
                audit(c, "certificate_branding_updated", null, "Certificate branding updated", actor);
                c.commit();
            } catch (SQLException e) {
                try { c.rollback(); } catch (SQLException rollback) { e.addSuppressed(rollback); }
                throw e;
            }
        }
    }

    public LocalDate sessionDate(long courseId, long studentId) throws SQLException {
        try (Connection c = dataSource.getConnection();
             PreparedStatement s = c.prepareStatement(
                     "SELECT session_date FROM admin_session_dates WHERE course_id=? AND student_id=?")) {
            s.setLong(1, courseId); s.setLong(2, studentId);
            try (ResultSet r = s.executeQuery()) { return r.next() ? r.getDate(1).toLocalDate() : null; }
        }
    }

    public Certificate findCycle(long courseId, long studentId, String cycle) throws SQLException {
        try (Connection c = dataSource.getConnection();
             PreparedStatement s = c.prepareStatement("SELECT * FROM issued_certificates "
                     + "WHERE course_id=? AND student_id=? AND training_cycle=? ORDER BY id DESC LIMIT 1")) {
            s.setLong(1, courseId); s.setLong(2, studentId); s.setString(3, cycle);
            try (ResultSet r = s.executeQuery()) { return r.next() ? read(r) : null; }
        }
    }

    public Certificate findOwned(String number, long courseId, long studentId) throws SQLException {
        try (Connection c = dataSource.getConnection();
             PreparedStatement s = c.prepareStatement("SELECT * FROM issued_certificates "
                     + "WHERE certificate_number=? AND course_id=? AND student_id=?")) {
            s.setString(1, number); s.setLong(2, courseId); s.setLong(3, studentId);
            try (ResultSet r = s.executeQuery()) { return r.next() ? read(r) : null; }
        }
    }

    public PrintableCertificate findPrintable(String number) throws SQLException {
        try (Connection c = dataSource.getConnection();
             PreparedStatement s = c.prepareStatement("SELECT certificate_number,pdf,verification_code "
                     + "FROM issued_certificates WHERE certificate_number=? AND revoked_at IS NULL")) {
            s.setString(1, number);
            try (ResultSet r = s.executeQuery()) {
                return r.next() ? new PrintableCertificate(r.getString(1), r.getBytes(2), r.getString(3)) : null;
            }
        }
    }

    public String verificationCode(String number) throws SQLException {
        try (Connection c = dataSource.getConnection();
             PreparedStatement s = c.prepareStatement(
                     "SELECT verification_code FROM issued_certificates WHERE certificate_number=?")) {
            s.setString(1, number);
            try (ResultSet r = s.executeQuery()) { return r.next() ? r.getString(1) : null; }
        }
    }

    public List<Certificate> owned(long courseId, long studentId) throws SQLException {
        try (Connection c = dataSource.getConnection();
             PreparedStatement s = c.prepareStatement("SELECT " + LIST_COLUMNS + " FROM issued_certificates "
                     + "WHERE course_id=? AND student_id=? ORDER BY issued_at DESC")) {
            s.setLong(1, courseId); s.setLong(2, studentId);
            return list(s);
        }
    }

    public List<Certificate> search(String query, int page) throws SQLException {
        try (Connection c = dataSource.getConnection();
             PreparedStatement s = c.prepareStatement("SELECT " + LIST_COLUMNS + " FROM issued_certificates "
                     + "WHERE student_name LIKE ? ESCAPE '!' OR CONVERT(certificate_number USING utf8mb4) LIKE ? ESCAPE '!' "
                     + "OR certificate_title LIKE ? ESCAPE '!' OR CAST(student_id AS CHAR) LIKE ? ESCAPE '!' "
                     + "OR CAST(course_id AS CHAR) LIKE ? ESCAPE '!' "
                     + "ORDER BY issued_at DESC, id DESC LIMIT 201 OFFSET ?")) {
            String pattern = "%" + query.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
            // LIKE escaping is expressed explicitly so searches are literal.
            for (int i = 1; i <= 5; i++) s.setString(i, pattern);
            s.setLong(6, (long) (page - 1) * 200);
            return list(s);
        }
    }

    private static List<Certificate> list(PreparedStatement s) throws SQLException {
        List<Certificate> results = new ArrayList<>();
        try (ResultSet r = s.executeQuery()) { while (r.next()) results.add(read(r)); }
        return results;
    }

    public Certificate insert(Certificate value) throws SQLException {
        return insert(value, null);
    }

    public Certificate insert(Certificate value, AdminRepository.CourseSettings settings) throws SQLException {
        String sql = "INSERT INTO issued_certificates (certificate_number,course_id,student_id,training_cycle,"
                + "student_name,certificate_title,hours,instructor_name,department_name,completion_date,"
                + "expiration_date,grader_id,graded_at,pdf,issued_at,verification_code,"
                + "grade_assignment_id,grade_minimum_score,grade_snapshot) "
                + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,CURRENT_TIMESTAMP,?,?,?,?)";
        try (Connection c = dataSource.getConnection(); PreparedStatement s = c.prepareStatement(sql)) {
            s.setString(1, value.number()); s.setLong(2, value.courseId()); s.setLong(3, value.studentId());
            s.setString(4, value.cycle()); s.setString(5, value.studentName()); s.setString(6, value.title());
            s.setBigDecimal(7, value.hours()); s.setString(8, value.instructor()); s.setString(9, value.department());
            s.setDate(10, Date.valueOf(value.completion())); s.setDate(11, Date.valueOf(value.expiration()));
            if (value.graderId() == null) s.setNull(12, java.sql.Types.BIGINT); else s.setLong(12, value.graderId());
            if (value.gradedAt() == null) s.setNull(13, java.sql.Types.TIMESTAMP);
            else s.setTimestamp(13, Timestamp.from(value.gradedAt()), utc());
            s.setBytes(14, value.pdf());
            s.setString(15, VerificationCodes.generate());
            if (settings == null || settings.onlineOnly() || settings.inPersonAssignmentId() == null)
                s.setNull(16, java.sql.Types.BIGINT);
            else s.setLong(16, settings.inPersonAssignmentId());
            if (settings == null || settings.onlineOnly()) s.setNull(17, java.sql.Types.DECIMAL);
            else s.setBigDecimal(17, settings.minimumScore());
            s.setBoolean(18, settings != null);
            s.executeUpdate();
            return value;
        } catch (SQLException e) {
            if (e.getErrorCode() == 1062) {
                Certificate existing = findCycle(value.courseId(), value.studentId(), value.cycle());
                if (existing != null) return existing;
            }
            throw e;
        }
    }

    public boolean revoke(String number, String reason, String actor) throws SQLException {
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try {
                int count;
                try (PreparedStatement s = c.prepareStatement("UPDATE issued_certificates SET revoked_at=CURRENT_TIMESTAMP,"
                        + "revoked_by=?, revocation_reason=? WHERE certificate_number=? AND revoked_at IS NULL")) {
                    s.setString(1, actor); s.setString(2, reason); s.setString(3, number); count = s.executeUpdate();
                }
                if (count == 1) audit(c, "certificate_revoked", null, "certificate=" + number + "; reason=" + reason, actor);
                c.commit();
                return count == 1;
            } catch (SQLException e) {
                try { c.rollback(); } catch (SQLException rollback) { e.addSuppressed(rollback); }
                throw e;
            }
        }
    }

    public boolean reissue(String number, String actor) throws SQLException {
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try {
                long id;
                try (PreparedStatement s = c.prepareStatement("SELECT id FROM issued_certificates "
                        + "WHERE certificate_number=? AND revoked_at IS NOT NULL FOR UPDATE")) {
                    s.setString(1, number);
                    try (ResultSet r = s.executeQuery()) {
                        if (!r.next()) { c.rollback(); return false; }
                        id = r.getLong(1);
                    }
                }
                try (PreparedStatement s = c.prepareStatement(
                        "SELECT id FROM issued_certificates WHERE reissued_from=?")) {
                    s.setLong(1, id);
                    try (ResultSet r = s.executeQuery()) {
                        if (r.next()) { c.rollback(); return false; }
                    }
                }
                String newNumber = UUID.randomUUID().toString();
                try (PreparedStatement s = c.prepareStatement("INSERT INTO issued_certificates "
                        + "(certificate_number,course_id,student_id,training_cycle,student_name,certificate_title,"
                        + "hours,instructor_name,department_name,completion_date,expiration_date,grader_id,graded_at,"
                        + "pdf,issued_at,verification_code,reissued_from,grade_assignment_id,grade_minimum_score,"
                        + "grade_snapshot) SELECT ?,course_id,student_id,training_cycle,student_name,certificate_title,"
                        + "hours,instructor_name,department_name,completion_date,expiration_date,grader_id,graded_at,"
                        + "pdf,CURRENT_TIMESTAMP,?,id,grade_assignment_id,grade_minimum_score,grade_snapshot "
                        + "FROM issued_certificates WHERE id=?")) {
                    s.setString(1, newNumber); s.setString(2, VerificationCodes.generate()); s.setLong(3, id);
                    if (s.executeUpdate() != 1) throw new SQLException("Certificate disappeared during reissue");
                }
                audit(c, "certificate_reissued", null, "certificate=" + newNumber + "; previous=" + number, actor);
                c.commit();
                return true;
            } catch (SQLException e) {
                try { c.rollback(); } catch (SQLException rollback) { e.addSuppressed(rollback); }
                throw e;
            }
        }
    }

    public String correctTitle(String number, String title, String reason, String actor)
            throws SQLException, IOException {
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try {
                long id;
                long course;
                String oldTitle;
                byte[] original;
                try (PreparedStatement s = c.prepareStatement("SELECT id,course_id,certificate_title,pdf "
                        + "FROM issued_certificates WHERE certificate_number=? AND revoked_at IS NULL FOR UPDATE")) {
                    s.setString(1, number);
                    try (ResultSet r = s.executeQuery()) {
                        if (!r.next()) { c.rollback(); return null; }
                        id = r.getLong(1); course = r.getLong(2); oldTitle = r.getString(3); original = r.getBytes(4);
                    }
                }
                if (oldTitle.equals(title)) throw new IllegalArgumentException("The corrected title is unchanged.");
                byte[] correctedPdf = CertificatePdf.correctedTitle(original, oldTitle, title);
                try (PreparedStatement s = c.prepareStatement("UPDATE issued_certificates SET revoked_at=CURRENT_TIMESTAMP,"
                        + "revoked_by=?,revocation_reason=? WHERE id=? AND revoked_at IS NULL")) {
                    s.setString(1, actor); s.setString(2, "Course title correction: " + reason); s.setLong(3, id);
                    if (s.executeUpdate() != 1) throw new SQLException("Certificate disappeared during correction");
                }
                String newNumber = UUID.randomUUID().toString();
                try (PreparedStatement s = c.prepareStatement("INSERT INTO issued_certificates "
                        + "(certificate_number,course_id,student_id,training_cycle,student_name,certificate_title,"
                        + "hours,instructor_name,department_name,completion_date,expiration_date,grader_id,graded_at,"
                        + "pdf,issued_at,verification_code,reissued_from,grade_assignment_id,grade_minimum_score,"
                        + "grade_snapshot,grade_flag,grade_checked_on) SELECT ?,course_id,student_id,training_cycle,"
                        + "student_name,?,hours,instructor_name,department_name,completion_date,expiration_date,"
                        + "grader_id,graded_at,?,CURRENT_TIMESTAMP,?,id,grade_assignment_id,grade_minimum_score,"
                        + "grade_snapshot,grade_flag,grade_checked_on FROM issued_certificates WHERE id=?")) {
                    s.setString(1, newNumber); s.setString(2, title); s.setBytes(3, correctedPdf);
                    s.setString(4, VerificationCodes.generate()); s.setLong(5, id);
                    if (s.executeUpdate() != 1) throw new SQLException("Certificate disappeared during correction");
                }
                audit(c, "certificate_title_corrected", course, "certificate=" + newNumber + "; previous=" + number
                        + "; title=" + title + "; reason=" + reason, actor);
                c.commit();
                return newNumber;
            } catch (SQLException | IOException | RuntimeException e) {
                try { c.rollback(); } catch (SQLException rollback) { e.addSuppressed(rollback); }
                throw e;
            }
        }
    }

    public List<Certificate> export(long courseId, LocalDate from, LocalDate to) throws SQLException {
        try (Connection c = dataSource.getConnection();
             PreparedStatement s = c.prepareStatement("SELECT " + LIST_COLUMNS + " FROM issued_certificates "
                     + "WHERE course_id=? AND completion_date BETWEEN ? AND ? ORDER BY completion_date,id")) {
            s.setLong(1, courseId); s.setDate(2, Date.valueOf(from)); s.setDate(3, Date.valueOf(to));
            return list(s);
        }
    }

    public List<Certificate> expiring(LocalDate today) throws SQLException {
        try (Connection c = dataSource.getConnection();
             PreparedStatement s = c.prepareStatement("SELECT " + LIST_COLUMNS + " FROM issued_certificates "
                     + "WHERE revoked_at IS NULL AND expiration_date BETWEEN ? AND ? ORDER BY expiration_date,id")) {
            s.setDate(1, Date.valueOf(today)); s.setDate(2, Date.valueOf(today.plusDays(60)));
            return list(s);
        }
    }

    public record GradeFlag(String number, String student, String title, String flag) {}

    public List<GradeFlag> gradeFlags() throws SQLException {
        List<GradeFlag> values = new ArrayList<>();
        try (Connection c = dataSource.getConnection();
             PreparedStatement s = c.prepareStatement("SELECT certificate_number,student_name,certificate_title,grade_flag "
                     + "FROM issued_certificates WHERE grade_flag IS NOT NULL AND revoked_at IS NULL "
                     + "AND expiration_date >= CURRENT_DATE ORDER BY student_name");
             ResultSet r = s.executeQuery()) {
            while (r.next()) values.add(new GradeFlag(r.getString(1), r.getString(2), r.getString(3), r.getString(4)));
        }
        return values;
    }

    private static Certificate read(ResultSet r) throws SQLException {
        long grader = r.getLong("grader_id");
        Long graderId = r.wasNull() ? null : grader;
        Timestamp graded = r.getTimestamp("graded_at", utc());
        return new Certificate(r.getString("certificate_number"), r.getLong("course_id"), r.getLong("student_id"),
                r.getString("training_cycle"), r.getString("student_name"), r.getString("certificate_title"),
                r.getBigDecimal("hours"), r.getString("instructor_name"), r.getString("department_name"),
                r.getDate("completion_date").toLocalDate(), r.getDate("expiration_date").toLocalDate(), graderId,
                graded == null ? null : graded.toInstant(), r.getBytes("pdf"), r.getTimestamp("revoked_at") != null,
                r.getString("revocation_reason"));
    }

    private static Calendar utc() {
        return Calendar.getInstance(TimeZone.getTimeZone("UTC"));
    }

    private static void audit(Connection c, String action, Long courseId, String details, String actor)
            throws SQLException {
        try (PreparedStatement s = c.prepareStatement("INSERT INTO admin_audit_log "
                + "(action,course_id,details,changed_by,changed_at) VALUES (?,?,?,?,CURRENT_TIMESTAMP)")) {
            s.setString(1, action);
            if (courseId == null) s.setNull(2, java.sql.Types.BIGINT); else s.setLong(2, courseId);
            s.setString(3, details); s.setString(4, actor); s.executeUpdate();
        }
    }
}
