package com.embertrack.certissuer.certificate;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

public final class CertificatePdf {
    private CertificatePdf() {}

    public static byte[] render(CertificateRepository.Certificate certificate,
                                CertificateRepository.Branding branding, boolean sample) throws IOException {
        try (PDDocument document = new PDDocument();
             InputStream fontData = CertificatePdf.class.getResourceAsStream("/fonts/DejaVuSans.ttf")) {
            if (fontData == null) throw new IOException("Certificate font is unavailable");
            PDType0Font font = PDType0Font.load(document, fontData);
            PDPage page = new PDPage(new PDRectangle(792, 612));
            document.addPage(page);
            try (PDPageContentStream out = new PDPageContentStream(document, page)) {
                out.setStrokingColor(new Color(42, 74, 105));
                out.setLineWidth(2);
                out.addRect(24, 24, 744, 564);
                out.stroke();
                image(document, out, branding.logo(), 55, 496, 105, 65);
                center(out, font, certificate.department(), 526, 20, 490);
                center(out, font, "Certificate of Completion", 468, 26, 680);
                center(out, font, "Presented to", 421, 13, 680);
                center(out, font, certificate.studentName(), 379, 30, 670);
                center(out, font, certificate.title(), 337, 21, 670);
                center(out, font, "Hours: " + certificate.hours().stripTrailingZeros().toPlainString(), 303, 13, 600);
                center(out, font, "Completed: " + certificate.completion() + "     Expires: "
                        + certificate.expiration(), 274, 13, 650);
                image(document, out, branding.signature(), 301, 179, 190, 65);
                center(out, font, certificate.instructor(), 162, 15, 400);
                center(out, font, "Instructor", 142, 10, 400);
                center(out, font, "Certificate number: " + certificate.number(), 85, 10, 650);
                if (sample) {
                    out.setNonStrokingColor(new Color(175, 40, 40));
                    center(out, font, "SAMPLE", 45, 24, 400);
                }
            }
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            document.save(bytes);
            return bytes.toByteArray();
        }
    }

    private static void center(PDPageContentStream out, PDType0Font font, String text, float y,
                               float size, float maxWidth) throws IOException {
        float width = font.getStringWidth(text) / 1000f;
        if (width > 0) size = Math.min(size, maxWidth / width);
        out.beginText();
        out.setFont(font, size);
        out.newLineAtOffset((792 - width * size) / 2, y);
        out.showText(text);
        out.endText();
    }

    private static void image(PDDocument document, PDPageContentStream out, byte[] bytes,
                              float x, float y, float maxWidth, float maxHeight) throws IOException {
        PDImageXObject image = PDImageXObject.createFromByteArray(document, bytes, "branding");
        float scale = Math.min(maxWidth / image.getWidth(), maxHeight / image.getHeight());
        float width = image.getWidth() * scale;
        float height = image.getHeight() * scale;
        out.drawImage(image, x + (maxWidth - width) / 2, y + (maxHeight - height) / 2, width, height);
    }
}
