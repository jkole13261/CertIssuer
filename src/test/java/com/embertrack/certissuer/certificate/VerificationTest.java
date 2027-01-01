package com.embertrack.certissuer.certificate;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class VerificationTest {
    @Test void limitsEachClientSeparatelyAndResetsEachMinute() {
        var servlet = new VerificationServlet();
        for (int i = 0; i < 60; i++) assertTrue(servlet.allowed("192.0.2.1", 1));
        assertFalse(servlet.allowed("192.0.2.1", 1));
        assertTrue(servlet.allowed("192.0.2.2", 1));
        assertTrue(servlet.allowed("192.0.2.1", 2));
    }

    @Test void detectsRemovedExcusedAndBelowMinimumGrades() {
        BigDecimal minimum = new BigDecimal("80");
        assertNotNull(GradeMonitor.gradeFlag(Map.of("workflow_state", "unsubmitted", "excused", false), minimum));
        assertNotNull(GradeMonitor.gradeFlag(Map.of("excused", true), minimum));
        assertNotNull(GradeMonitor.gradeFlag(Map.of("workflow_state", "graded", "score", 79, "excused", false), minimum));
        assertNull(GradeMonitor.gradeFlag(Map.of("workflow_state", "graded", "score", 80, "excused", false), minimum));
    }
}
