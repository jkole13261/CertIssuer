package com.embertrack.certissuer.certificate;

import com.embertrack.certissuer.admin.AdminRepository.CourseSettings;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public final class Eligibility {
    private Eligibility() {}

    public record Check(String label, boolean done) {}
    public record Result(List<Check> checks, LocalDate completionDate, Long graderId, Instant gradedAt) {
        public boolean eligible() { return checks.stream().allMatch(Check::done); }
    }

    public static Result evaluate(CourseSettings settings, boolean brandingReady, Map<String, Object> progress,
                                  Map<String, Object> submission, LocalDate sessionDate) {
        List<Check> checks = new ArrayList<>();
        checks.add(new Check("Course configured", settings != null
                && (settings.onlineOnly() || settings.inPersonAssignmentId() != null)));
        checks.add(new Check("Certificate branding configured", brandingReady));
        if (settings == null) return new Result(List.copyOf(checks), null, null, null);
        Long total = integer(progress, "requirement_count");
        Long completed = integer(progress, "requirement_completed_count");
        checks.add(new Check("Canvas course requirements complete", total != null && total > 0
                && total.equals(completed)));
        LocalDate completion = sessionDate;
        Long grader = null;
        Instant gradedAt = null;
        if (settings.onlineOnly()) {
            completion = date(progress == null ? null : progress.get("completed_at"));
            checks.add(new Check("Canvas completion date available", completion != null));
        } else {
            grader = integer(submission, "grader_id");
            gradedAt = instant(submission == null ? null : submission.get("graded_at"));
            BigDecimal score = decimal(submission == null ? null : submission.get("score"));
            Object excused = submission == null ? null : submission.get("excused");
            boolean notExcused = submission != null && submission.containsKey("excused")
                    && (excused == null || Boolean.FALSE.equals(excused));
            checks.add(new Check("In-person submission graded and not excused",
                    submission != null && "graded".equals(submission.get("workflow_state")) && notExcused
                            && grader != null && grader > 0 && gradedAt != null));
            checks.add(new Check("In-person minimum score met", score != null
                    && score.compareTo(settings.minimumScore()) >= 0));
            checks.add(new Check("Session date entered", completion != null));
        }
        return new Result(List.copyOf(checks), completion, grader, gradedAt);
    }

    private static Long integer(Map<String, Object> map, String key) {
        if (map == null || map.get(key) == null) return null;
        try { return new BigDecimal(map.get(key).toString()).longValueExact(); }
        catch (NumberFormatException | ArithmeticException e) { return null; }
    }

    private static BigDecimal decimal(Object value) {
        if (value == null) return null;
        try { return new BigDecimal(value.toString()); }
        catch (NumberFormatException e) { return null; }
    }

    private static LocalDate date(Object value) {
        if (!(value instanceof String text)) return null;
        try { return OffsetDateTime.parse(text).toLocalDate(); }
        catch (DateTimeParseException e) { return null; }
    }

    private static Instant instant(Object value) {
        if (!(value instanceof String text)) return null;
        try { return OffsetDateTime.parse(text).toInstant(); }
        catch (DateTimeParseException e) { return null; }
    }
}
