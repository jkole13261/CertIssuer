package com.embertrack.certissuer.certificate;

import com.embertrack.certissuer.admin.AdminRepository.CourseSettings;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class EligibilityTest {
    private static final Map<String, Object> COMPLETE = Map.of("requirement_count", 3,
            "requirement_completed_count", 3, "completed_at", "2026-03-04T23:00:00-05:00");
    private static final Map<String, Object> GRADED = Map.of("workflow_state", "graded", "excused", false,
            "score", 80, "grader_id", 9, "graded_at", "2026-03-06T15:00:00Z");
    private static final LocalDate SESSION = LocalDate.of(2026, 3, 5);

    private CourseSettings settings(boolean online, Long assignment) {
        return new CourseSettings(1, "Training", new BigDecimal("8"), "Instructor", "2026", 12,
                online, assignment, new BigDecimal("80"));
    }

    @Test void onlineOnlyUsesCanvasDateAndSkipsGradeAndSession() {
        var result = Eligibility.evaluate(settings(true, null), true, COMPLETE, null, null);
        assertTrue(result.eligible());
        assertEquals(LocalDate.of(2026, 3, 4), result.completionDate());
        assertNull(result.graderId());
    }

    @Test void inPersonAndBothRequireProgressGradeAndSession() {
        var result = Eligibility.evaluate(settings(false, 7L), true, COMPLETE, GRADED, SESSION);
        assertTrue(result.eligible());
        assertEquals(SESSION, result.completionDate());
        assertEquals(9, result.graderId());
        assertEquals("2026-03-06T15:00:00Z", result.gradedAt().toString());
        assertFalse(Eligibility.evaluate(settings(false, 7L), true,
                Map.of("requirement_count", 0, "requirement_completed_count", 0), GRADED, SESSION).eligible());
        assertFalse(Eligibility.evaluate(settings(false, 7L), true,
                Map.of("requirement_count", 3, "requirement_completed_count", 2), GRADED, SESSION).eligible());
    }

    @Test void excusedUngradedLowScoreAndMissingGraderFail() {
        assertFalse(Eligibility.evaluate(settings(false, 7L), true, COMPLETE,
                Map.of("workflow_state", "graded", "excused", true, "score", 100,
                        "grader_id", 9, "graded_at", "2026-03-06T15:00:00Z"), SESSION).eligible());
        assertFalse(Eligibility.evaluate(settings(false, 7L), true, COMPLETE,
                Map.of("workflow_state", "submitted", "excused", false, "score", 100,
                        "grader_id", 9, "graded_at", "2026-03-06T15:00:00Z"), SESSION).eligible());
        assertFalse(Eligibility.evaluate(settings(false, 7L), true, COMPLETE,
                Map.of("workflow_state", "graded", "excused", false, "score", 79,
                        "grader_id", 9, "graded_at", "2026-03-06T15:00:00Z"), SESSION).eligible());
        assertFalse(Eligibility.evaluate(settings(false, 7L), true, COMPLETE,
                Map.of("workflow_state", "graded", "excused", false, "score", 100), SESSION).eligible());
    }

    @Test void noSessionDateAndMissingConfigurationFail() {
        assertFalse(Eligibility.evaluate(settings(false, 7L), true, COMPLETE, GRADED, null).eligible());
        assertFalse(Eligibility.evaluate(settings(false, null), true, COMPLETE, GRADED, SESSION).eligible());
        assertFalse(Eligibility.evaluate(settings(true, null), false, COMPLETE, null, null).eligible());
        assertFalse(Eligibility.evaluate(null, true, COMPLETE, GRADED, SESSION).eligible());
        assertFalse(Eligibility.evaluate(settings(true, null), true,
                Map.of("requirement_count", 1, "requirement_completed_count", 1), null, null).eligible());
    }

    @Test void unavailableCanvasDataNeverQualifies() {
        assertFalse(Eligibility.evaluate(settings(true, null), true, null, null, null).eligible());
        assertFalse(Eligibility.evaluate(settings(false, 7L), true, null, null, SESSION).eligible());
    }
}
