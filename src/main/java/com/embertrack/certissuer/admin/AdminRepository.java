package com.embertrack.certissuer.admin;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

public final class AdminRepository {
    private final DataSource dataSource;

    public AdminRepository(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    public record CourseSettings(long courseId, String title, BigDecimal hours, String instructor,
                                 String cycle, int expirationMonths, boolean onlineOnly,
                                 Long inPersonAssignmentId, BigDecimal minimumScore) {}
    public record SessionDate(long studentId, LocalDate date, String enteredBy, java.time.Instant enteredAt) {}
    public record AuditEntry(String action, Long courseId, String details, String changedBy,
                             java.time.Instant changedAt) {}

    public CourseSettings getSettings(long courseId) throws SQLException {
        String sql = "SELECT certificate_title, hours, instructor_name, training_cycle, expiration_months, "
                + "online_only, in_person_assignment_id, minimum_score FROM admin_course_settings WHERE course_id=?";
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setLong(1, courseId);
            try (ResultSet rs = statement.executeQuery()) {
                if (!rs.next()) return null;
                long assignment = rs.getLong("in_person_assignment_id");
                Long assignmentId = rs.wasNull() ? null : assignment;
                return new CourseSettings(courseId, rs.getString("certificate_title"), rs.getBigDecimal("hours"),
                        rs.getString("instructor_name"), rs.getString("training_cycle"),
                        rs.getInt("expiration_months"), rs.getBoolean("online_only"), assignmentId,
                        rs.getBigDecimal("minimum_score"));
            }
        }
    }

    public void saveSettings(CourseSettings settings, String actor) throws SQLException {
        String sql = "INSERT INTO admin_course_settings (course_id, certificate_title, hours, instructor_name, "
                + "training_cycle, expiration_months, online_only, in_person_assignment_id, minimum_score, "
                + "updated_by, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP) "
                + "ON DUPLICATE KEY UPDATE certificate_title=VALUES(certificate_title), hours=VALUES(hours), "
                + "instructor_name=VALUES(instructor_name), training_cycle=VALUES(training_cycle), "
                + "expiration_months=VALUES(expiration_months), online_only=VALUES(online_only), "
                + "in_person_assignment_id=VALUES(in_person_assignment_id), minimum_score=VALUES(minimum_score), "
                + "updated_by=VALUES(updated_by), updated_at=CURRENT_TIMESTAMP";
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                try (PreparedStatement statement = connection.prepareStatement(sql)) {
                    statement.setLong(1, settings.courseId());
                    statement.setString(2, settings.title());
                    statement.setBigDecimal(3, settings.hours());
                    statement.setString(4, settings.instructor());
                    statement.setString(5, settings.cycle());
                    statement.setInt(6, settings.expirationMonths());
                    statement.setBoolean(7, settings.onlineOnly());
                    if (settings.inPersonAssignmentId() == null) statement.setNull(8, java.sql.Types.BIGINT);
                    else statement.setLong(8, settings.inPersonAssignmentId());
                    statement.setBigDecimal(9, settings.minimumScore());
                    statement.setString(10, actor);
                    statement.executeUpdate();
                }
                insertAudit(connection, actor, "course_settings_updated", settings.courseId(),
                        "title=" + settings.title() + "; hours=" + settings.hours()
                                + "; instructor=" + settings.instructor() + "; cycle=" + settings.cycle()
                                + "; expiration_months=" + settings.expirationMonths()
                                + "; online_only=" + settings.onlineOnly()
                                + "; assignment_id=" + settings.inPersonAssignmentId()
                                + "; minimum_score=" + settings.minimumScore());
                connection.commit();
            } catch (SQLException e) {
                rollback(connection, e);
                throw e;
            }
        }
    }

    public List<SessionDate> sessionDates(long courseId) throws SQLException {
        String sql = "SELECT student_id, session_date, entered_by, entered_at FROM admin_session_dates "
                + "WHERE course_id=? ORDER BY student_id";
        List<SessionDate> values = new ArrayList<>();
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setLong(1, courseId);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) values.add(new SessionDate(rs.getLong("student_id"),
                        rs.getDate("session_date").toLocalDate(), rs.getString("entered_by"),
                        rs.getTimestamp("entered_at").toInstant()));
            }
        }
        return values;
    }

    public void applySessionDate(long courseId, List<Long> studentIds, LocalDate date, String actor)
            throws SQLException {
        String sql = "INSERT INTO admin_session_dates (course_id, student_id, session_date, entered_by, entered_at) "
                + "VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP) ON DUPLICATE KEY UPDATE session_date=VALUES(session_date), "
                + "entered_by=VALUES(entered_by), entered_at=CURRENT_TIMESTAMP";
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                try (PreparedStatement statement = connection.prepareStatement(sql)) {
                    for (long studentId : studentIds) {
                        statement.setLong(1, courseId);
                        statement.setLong(2, studentId);
                        statement.setDate(3, Date.valueOf(date));
                        statement.setString(4, actor);
                        statement.addBatch();
                    }
                    statement.executeBatch();
                }
                for (long studentId : studentIds) {
                    insertAudit(connection, actor, "session_date_applied", courseId,
                            "student_id=" + studentId + "; session_date=" + date);
                }
                connection.commit();
            } catch (SQLException e) {
                rollback(connection, e);
                throw e;
            }
        }
    }

    public List<AuditEntry> auditLog() throws SQLException {
        String sql = "SELECT action, course_id, details, changed_by, changed_at FROM admin_audit_log "
                + "ORDER BY changed_at DESC, id DESC LIMIT 500";
        List<AuditEntry> values = new ArrayList<>();
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet rs = statement.executeQuery()) {
            while (rs.next()) {
                long course = rs.getLong("course_id");
                Long courseId = rs.wasNull() ? null : course;
                values.add(new AuditEntry(rs.getString("action"), courseId, rs.getString("details"),
                        rs.getString("changed_by"), rs.getTimestamp("changed_at").toInstant()));
            }
        }
        return values;
    }

    private static void insertAudit(Connection connection, String actor, String action, Long courseId, String details)
            throws SQLException {
        String sql = "INSERT INTO admin_audit_log (action, course_id, details, changed_by, changed_at) "
                + "VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP)";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, action);
            if (courseId == null) statement.setNull(2, java.sql.Types.BIGINT);
            else statement.setLong(2, courseId);
            statement.setString(3, details);
            statement.setString(4, actor);
            statement.executeUpdate();
        }
    }

    private static void rollback(Connection connection, SQLException original) {
        try {
            connection.rollback();
        } catch (SQLException rollbackError) {
            original.addSuppressed(rollbackError);
        }
    }
}
