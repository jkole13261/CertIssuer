package com.embertrack.certissuer.certificate;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class CertificatePdfTest {
    @Test void correctionReplacesOnlyTheTitleAndPreservesTheSnapshot() throws Exception {
        var branding = new CertificateRepository.Branding("Department", image(), image());
        var certificate = new CertificateRepository.Certificate("original", 1, 2, "cycle", "Student",
                "Bloodborne", BigDecimal.TEN, "Instructor", "Department", LocalDate.of(2026, 1, 1),
                LocalDate.of(2027, 1, 1), null, null, null, false, null);
        byte[] original = CertificatePdf.render(certificate, branding, false);
        byte[] corrected = CertificatePdf.correctedTitle(original, "Bloodborne", "Right to Know");
        try (var pdf = Loader.loadPDF(corrected)) {
            String text = new PDFTextStripper().getText(pdf);
            assertTrue(text.contains("Right to Know"));
            assertFalse(text.contains("Bloodborne"));
            for (String retained : List.of("Student", "Department", "Instructor", "Hours: 10", "2026-01-01")) {
                assertTrue(text.contains(retained), retained);
            }
        }
        assertThrows(java.io.IOException.class, () -> CertificatePdf.correctedTitle(original, "Wrong title", "Other"));
        try (var pdf = Loader.loadPDF(CertificatePdf.correctedTitle(corrected, "Right to Know", "Training"))) {
            String text = new PDFTextStripper().getText(pdf);
            assertTrue(text.contains("Training"));
            assertFalse(text.contains("Right to Know"));
        }
    }

    @Test void downloadedPdfContainsScannableVerificationLink() throws Exception {
        var branding = new CertificateRepository.Branding("Department", image(), image());
        var certificate = new CertificateRepository.Certificate("original", 1, 2, "cycle", "Student", "Course",
                BigDecimal.ONE, "Instructor", "Department", LocalDate.now(), LocalDate.now().plusDays(1),
                null, null, null, false, null);
        String code = VerificationCodes.generate();
        byte[] pdfBytes = CertificatePdf.withVerification(CertificatePdf.render(certificate, branding, false),
                "replacement", code);
        try (var pdf = Loader.loadPDF(pdfBytes)) {
            String url = "https://certs.embertrack.com/verify/" + code;
            assertTrue(new PDFTextStripper().getText(pdf).contains(url));
            var link = (org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink)
                    pdf.getPage(0).getAnnotations().get(0);
            assertEquals(url, ((org.apache.pdfbox.pdmodel.interactive.action.PDActionURI) link.getAction()).getURI());
            boolean found = false;
            for (var name : pdf.getPage(0).getResources().getXObjectNames()) {
                if (!(pdf.getPage(0).getResources().getXObject(name) instanceof PDImageXObject object)) continue;
                BufferedImage img = object.getImage();
                if (img.getWidth() != 128) continue;
                int[] pixels = img.getRGB(0, 0, img.getWidth(), img.getHeight(), null, 0, img.getWidth());
                var luminance = new RGBLuminanceSource(img.getWidth(), img.getHeight(), pixels);
                assertEquals(url, new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(luminance))).getText());
                found = true;
            }
            assertTrue(found);
        }
    }

    @Test void embedsUnicodeAndFitsLongNamesOnLandscapeLetter() throws Exception {
        String name = "Élodie García ".repeat(20).trim();
        var branding = new CertificateRepository.Branding("Département", image(), image());
        var certificate = new CertificateRepository.Certificate("123", 1, 2, "2026", name, "Course",
                BigDecimal.TEN, "Ana María", branding.department(), LocalDate.of(2026, 1, 1),
                LocalDate.of(2027, 1, 1), null, null, null, false, null);
        byte[] bytes = CertificatePdf.render(certificate, branding, false);
        try (var pdf = Loader.loadPDF(bytes)) {
            assertEquals(792, pdf.getPage(0).getMediaBox().getWidth());
            assertEquals(612, pdf.getPage(0).getMediaBox().getHeight());
            assertTrue(pdf.getPage(0).getResources().getFont(
                    pdf.getPage(0).getResources().getFontNames().iterator().next()).isEmbedded());
            PDFTextStripper text = new PDFTextStripper();
            String result = text.getText(pdf);
            assertTrue(result.contains(name));
            assertTrue(result.contains("Département"));
            assertTrue(result.contains("Ana María"));
            assertTrue(result.contains("Course"));
            assertTrue(result.contains("Hours: 10"));
            assertTrue(result.contains("Certificate number: 123"));
            assertTrue(result.contains("2026-01-01"));
            assertTrue(result.contains("2027-01-01"));
            assertFalse(result.contains("SAMPLE"));
            int images = 0;
            for (var imageName : pdf.getPage(0).getResources().getXObjectNames()) {
                if (pdf.getPage(0).getResources().getXObject(imageName) instanceof PDImageXObject) images++;
            }
            assertEquals(2, images);
            AtomicBoolean checkedBounds = new AtomicBoolean();
            PDFTextStripper bounds = new PDFTextStripper() {
                @Override protected void writeString(String text, List<TextPosition> positions) {
                    if (text.contains("Élodie")) {
                        checkedBounds.set(true);
                        assertTrue(positions.get(0).getXDirAdj() >= 60);
                        var last = positions.get(positions.size() - 1);
                        assertTrue(last.getXDirAdj() + last.getWidthDirAdj() <= 732);
                    }
                }
            };
            bounds.getText(pdf);
            assertTrue(checkedBounds.get());
        }
        try (var pdf = Loader.loadPDF(CertificatePdf.render(certificate, branding, true))) {
            assertTrue(new PDFTextStripper().getText(pdf).contains("SAMPLE"));
        }
    }

    private static byte[] image() throws Exception {
        var image = new BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB);
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(image, "png", bytes);
        return bytes.toByteArray();
    }
}
