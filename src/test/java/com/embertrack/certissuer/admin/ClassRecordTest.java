package com.embertrack.certissuer.admin;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ClassRecordTest {
    @Test void pdfIncludesAttendeesWithoutTitlesOrCertificatesAndPaginates() throws Exception {
        List<ClassRecords.Row> attendees = new ArrayList<>();
        attendees.add(new ClassRecords.Row("No Certificate", "", "Pending", null));
        attendees.add(new ClassRecords.Row("With Certificate", "Technician", "Pass", "CERT-123"));
        for (int i = 0; i < 80; i++) attendees.add(new ClassRecords.Row("Student " + i, "", "", null));
        var record = new ClassRecords.Record("First Aid", LocalDate.of(2026, 3, 5), new BigDecimal("4.50"),
                "Course content", "Trainer Name", "Trainer qualifications", attendees);
        try (var pdf = Loader.loadPDF(ClassRecordPdf.render(record))) {
            String text = new PDFTextStripper().getText(pdf);
            assertTrue(pdf.getNumberOfPages() > 1);
            for (String expected : List.of("First Aid", "2026-03-05", "4.50", "Course content",
                    "Trainer Name", "Trainer qualifications", "No Certificate", "Pending",
                    "With Certificate", "Technician", "CERT-123", "Student 79")) {
                assertTrue(text.contains(expected), expected);
            }
        }
    }
}
