package com.embertrack.certissuer.certificate;

import com.embertrack.certissuer.admin.CanvasClient;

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

    record Candidate(long id, long course, long student, Long assignment, BigDecimal minimum) {}

    public GradeMonitor(DataSource source, CanvasClient canvas) {
        this.source = source;
        this.canvas = canvas;
    }

    @Override public void run() {
        try (Connection lock = source.getConnection();
             PreparedStatement statement = lock.prepareStatement("SELECT GET_LOCK('certissuer.grade_monitor', 0)");
             ResultSet result = statement.executeQuery()) {
            if (!result.next()) throw new SQLException("Grade monitor lock returned no result");
            int acquired = result.getInt(1);
            if (result.wasNull()) throw new SQLException("Grade monitor lock failed");
            if (acquired == 0) return;
            for (Candidate candidate : candidates()) {
                if (Thread.currentThread().isInterrupted()) return;
                check(candidate);
            }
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
                + "CASE WHEN c.grade_snapshot THEN c.grade_minimum_score "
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
                        assignmentId, r.getBigDecimal("minimum_score")));
            }
        }
        return values;
    }

    void check(Candidate candidate) throws SQLException, InterruptedException {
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
                    return;
                }
                flag = "In-person grade or assignment not found; review required";
            } catch (IOException e) {
                LOG.log(Level.WARNING, "Canvas grade check failed for certificate " + candidate.id()
                        + "; retrying tomorrow", e);
                markAttempt(candidate.id());
                return;
            }
        }
        try (Connection c = source.getConnection(); PreparedStatement s = c.prepareStatement(
                "UPDATE issued_certificates SET grade_flag=?,grade_checked_on=CURRENT_DATE WHERE id=?")) {
            s.setString(1, flag); s.setLong(2, candidate.id()); s.executeUpdate();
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
