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

public final class ClassRecords {
    private final DataSource source;

    public ClassRecords(DataSource source) { this.source = source; }

    public record Row(String name, String jobTitle, String result, String certificateNumber) {}
    public record Record(String course, LocalDate date, BigDecimal hours, String summary, String trainer,
                         String qualifications, List<Row> attendees) {}

    public Record find(long course, LocalDate date) throws SQLException {
        try (Connection c = source.getConnection();
             PreparedStatement s = c.prepareStatement("SELECT course_name,hours,content_summary,trainer_name,"
                     + "trainer_qualifications FROM class_sessions WHERE course_id=? AND session_date=?")) {
            s.setLong(1, course); s.setDate(2, Date.valueOf(date));
            try (ResultSet r = s.executeQuery()) {
                if (!r.next()) return null;
                String name = r.getString(1), summary = r.getString(3), trainer = r.getString(4),
                        qualifications = r.getString(5);
                BigDecimal hours = r.getBigDecimal(2);
                List<Row> rows = new ArrayList<>();
                try (PreparedStatement a = c.prepareStatement("SELECT a.student_name,a.job_title,a.in_person_result,"
                        + "(SELECT certificate_number FROM issued_certificates i WHERE i.course_id=a.course_id "
                        + "AND i.student_id=a.student_id AND i.completion_date=a.session_date ORDER BY i.id DESC LIMIT 1) "
                        + "FROM class_attendees a WHERE a.course_id=? AND a.session_date=? ORDER BY a.student_name,a.student_id")) {
                    a.setLong(1, course); a.setDate(2, Date.valueOf(date));
                    try (ResultSet ar = a.executeQuery()) {
                        while (ar.next()) rows.add(new Row(ar.getString(1), ar.getString(2), ar.getString(3), ar.getString(4)));
                    }
                }
                return new Record(name, date, hours, summary, trainer, qualifications, List.copyOf(rows));
            }
        }
    }

    public void logDownload(long course, LocalDate date, String actor) throws SQLException {
        try (Connection c = source.getConnection(); PreparedStatement s = c.prepareStatement(
                "INSERT INTO admin_audit_log (action,course_id,details,changed_by,changed_at) "
                + "VALUES ('class_record_downloaded',?,?,?,CURRENT_TIMESTAMP)")) {
            s.setLong(1, course); s.setString(2, "session_date=" + date); s.setString(3, actor); s.executeUpdate();
        }
    }
}
