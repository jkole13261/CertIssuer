package com.embertrack.certissuer.certificate;

import com.embertrack.certissuer.admin.CanvasClient;
import com.embertrack.certissuer.admin.AlertService;

import javax.sql.DataSource;
import java.io.IOException;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

public final class GradeMonitor implements Runnable {
    private static final Logger LOG = Logger.getLogger(GradeMonitor.class.getName());
    private final DataSource source;
    private final CanvasClient canvas;
    private final AlertService alerts;

    record Candidate(long id, long course, long student, Long assignment, BigDecimal minimum, String existingFlag) {}

    public GradeMonitor(DataSource source, CanvasClient canvas) {
        this(source, canvas, null);
    }

    public GradeMonitor(DataSource source, CanvasClient canvas, AlertService alerts) {
        this.source = source;
        this.canvas = canvas;
        this.alerts = alerts;
    }

    @Override public void run() {
        try (Connection lock = source.getConnection();
             PreparedStatement statement = lock.prepareStatement("SELECT GET_LOCK('certissuer.grade_monitor', 0)");
             ResultSet result = statement.executeQuery()) {
            if (!result.next()) throw new SQLException("Grade monitor lock returned no result");
            int acquired = result.getInt(1);
            if (result.wasNull()) throw new SQLException("Grade monitor lock failed");
            if (acquired == 0) return;
            boolean daily = alerts != null && !checkedToday();
            boolean success = true;
            if (daily) {
                try {
                    canvas.checkConnection();
                } catch (IOException e) {
                    LOG.log(Level.WARNING, "Daily Canvas connection check failed", e);
                    success = false;
                }
            }
            for (Candidate candidate : candidates()) {
                if (Thread.currentThread().isInterrupted()) return;
                if (!check(candidate)) success = false;
            }
            if (!success && alerts != null) {
                alerts.alert("canvas_daily", "CertIssuer: Canvas check failed",
                        "A Canvas check failed. Review the application logs and Canvas connection.");
            }
            if (daily) markDaily(success);
        } catch (SQLException e) {
            LOG.log(Level.SEVERE, "Daily certificate grade monitoring failed", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private List<Candidate> candidates() throws SQLException {
        List<Candidate> values = new ArrayList<>();
        String sql = "SELECT c.id,c.course_id,c.student_id,"
                + "CASE WHEN c.grade_snapshot THEN c.grade_assignment_id "
                + "WHEN s.online_only=0 THEN s.in_person_assignment_id END AS assignment_id,"
                + "c.grade_flag,CASE WHEN c.grade_snapshot THEN c.grade_minimum_score "
                + "WHEN s.online_only=0 THEN s.minimum_score END AS minimum_score "
                + "FROM issued_certificates c LEFT JOIN admin_course_settings s ON s.course_id=c.course_id "
                + "WHERE c.revoked_at IS NULL AND c.expiration_date>=CURRENT_DATE "
                + "AND (c.grade_checked_on IS NULL OR c.grade_checked_on<CURRENT_DATE) "
                + "AND ((c.grade_snapshot=1 AND c.grade_assignment_id IS NOT NULL) "
                + "OR (c.grade_snapshot=0 AND c.grader_id IS NOT NULL))";
        try (Connection c = source.getConnection(); PreparedStatement s = c.prepareStatement(sql);
             ResultSet r = s.executeQuery()) {
            while (r.next()) {
                long assignment = r.getLong("assignment_id");
                Long assignmentId = r.wasNull() ? null : assignment;
                values.add(new Candidate(r.getLong("id"), r.getLong("course_id"), r.getLong("student_id"),
                        assignmentId, r.getBigDecimal("minimum_score"), r.getString("grade_flag")));
            }
        }
        return values;
    }

    boolean check(Candidate candidate) throws SQLException, InterruptedException {
        String flag;
        if (candidate.assignment() == null || candidate.minimum() == null) {
            flag = "Missing in-person grading settings; review required";
        } else {
            try {
                flag = gradeFlag(canvas.submission(candidate.course(), candidate.assignment(), candidate.student()),
                        candidate.minimum());
            } catch (CanvasClient.HttpError e) {
                if (e.status() != 404) {
                    LOG.log(Level.WARNING, "Canvas grade check failed for certificate " + candidate.id()
                            + "; retrying tomorrow", e);
                    markAttempt(candidate.id());
                    return false;
                }
                flag = "In-person grade or assignment not found; review required";
            } catch (IOException e) {
                LOG.log(Level.WARNING, "Canvas grade check failed for certificate " + candidate.id()
                        + "; retrying tomorrow", e);
                markAttempt(candidate.id());
                return false;
            }
        }
        try (Connection c = source.getConnection(); PreparedStatement s = c.prepareStatement(
                "UPDATE issued_certificates SET grade_flag=?,grade_checked_on=CURRENT_DATE WHERE id=?")) {
            s.setString(1, flag); s.setLong(2, candidate.id()); s.executeUpdate();
        }
        if (flag != null && candidate.existingFlag() == null && alerts != null) {
            alerts.alert("certificate_" + candidate.id(), "CertIssuer: certificate flagged",
                    "A certificate was newly flagged for review. Certificate record ID: " + candidate.id()
                            + ". Sign in to the admin area for details.");
        }
        return true;
    }

    private boolean checkedToday() throws SQLException {
        try (Connection c = source.getConnection(); PreparedStatement s = c.prepareStatement(
                "SELECT last_completed_on=CURRENT_DATE FROM canvas_monitor_status WHERE id=1");
             ResultSet r = s.executeQuery()) {
            return r.next() && r.getBoolean(1);
        }
    }

    private void markDaily(boolean success) throws SQLException {
        try (Connection c = source.getConnection(); PreparedStatement s = c.prepareStatement(
                "INSERT INTO canvas_monitor_status (id,last_success,last_completed_on) "
                + "VALUES (1,CASE WHEN ? THEN CURRENT_TIMESTAMP ELSE NULL END,CURRENT_DATE) "
                + "ON DUPLICATE KEY UPDATE last_success=CASE WHEN ? THEN CURRENT_TIMESTAMP ELSE last_success END,"
                + "last_completed_on=CURRENT_DATE")) {
            s.setBoolean(1, success); s.setBoolean(2, success); s.executeUpdate();
        }
    }

    private void markAttempt(long id) throws SQLException {
        try (Connection c = source.getConnection(); PreparedStatement s = c.prepareStatement(
                "UPDATE issued_certificates SET grade_checked_on=CURRENT_DATE WHERE id=?")) {
            s.setLong(1, id); s.executeUpdate();
        }
    }

    static String gradeFlag(Map<String, Object> submission, BigDecimal minimum) {
        if (!submission.containsKey("excused") || (submission.get("excused") != null
                && !(submission.get("excused") instanceof Boolean)))
            return "In-person grade has invalid excuse status; review required";
        if (Boolean.TRUE.equals(submission.get("excused"))) return "In-person grade excused";
        if (!"graded".equals(submission.get("workflow_state")) || submission.get("score") == null)
            return "In-person grade removed";
        try {
            return new BigDecimal(submission.get("score").toString()).compareTo(minimum) < 0
                    ? "In-person grade below minimum" : null;
        } catch (NumberFormatException e) {
            return "In-person grade invalid; review required";
        }
    }
}
