package com.embertrack.certissuer.certificate;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.WriterException;
import com.google.zxing.qrcode.QRCodeWriter;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.contentstream.operator.Operator;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSNumber;
import org.apache.pdfbox.cos.COSString;
import org.apache.pdfbox.pdfparser.PDFStreamParser;
import org.apache.pdfbox.pdfwriter.ContentStreamWriter;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.common.PDStream;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.interactive.action.PDActionURI;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDBorderStyleDictionary;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.util.List;

public final class CertificatePdf {
    private CertificatePdf() {}

    public static byte[] withVerification(byte[] original, String number, String code) throws IOException {
        if (code == null || !code.matches("[A-Za-z0-9_-]{22}")) throw new IOException("Missing verification code");
        String url = "https://certs.embertrack.com/verify/" + code;
        try (PDDocument document = Loader.loadPDF(original);
             InputStream fontData = CertificatePdf.class.getResourceAsStream("/fonts/DejaVuSans.ttf")) {
            if (fontData == null) throw new IOException("Certificate font is unavailable");
            PDType0Font font = PDType0Font.load(document, fontData);
            var bits = new QRCodeWriter().encode(url, BarcodeFormat.QR_CODE, 128, 128);
            BufferedImage qr = new BufferedImage(bits.getWidth(), bits.getHeight(), BufferedImage.TYPE_INT_RGB);
            for (int y = 0; y < bits.getHeight(); y++) {
                for (int x = 0; x < bits.getWidth(); x++) qr.setRGB(x, y, bits.get(x, y) ? 0 : 0xffffff);
            }
            try (PDPageContentStream out = new PDPageContentStream(document, document.getPage(0),
                    PDPageContentStream.AppendMode.APPEND, true, true)) {
                out.setNonStrokingColor(Color.WHITE);
                out.addRect(150, 79, 492, 17);
                out.fill();
                out.setNonStrokingColor(Color.BLACK);
                center(out, font, "Certificate number: " + number, 85, 10, 490);
                out.drawImage(LosslessFactory.createFromImage(document, qr), 55, 35, 75, 75);
                center(out, font, url, 54, 9, 500);
            }
            float width = Math.min(500, font.getStringWidth(url) / 1000f * 9);
            PDAnnotationLink link = new PDAnnotationLink();
            link.setRectangle(new PDRectangle((792 - width) / 2, 51, width, 12));
            PDActionURI action = new PDActionURI();
            action.setURI(url);
            link.setAction(action);
            PDBorderStyleDictionary border = new PDBorderStyleDictionary();
            border.setWidth(0);
            link.setBorderStyle(border);
            document.getPage(0).getAnnotations().add(link);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            document.save(bytes);
            return bytes.toByteArray();
        } catch (WriterException e) {
            throw new IOException("Could not encode certificate verification link", e);
        }
    }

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

    public static byte[] correctedTitle(byte[] original, String oldTitle, String newTitle) throws IOException {
        try (PDDocument document = Loader.loadPDF(original);
             InputStream fontData = CertificatePdf.class.getResourceAsStream("/fonts/DejaVuSans.ttf")) {
            if (fontData == null) throw new IOException("Certificate font is unavailable");
            if (document.getNumberOfPages() != 1) throw new IOException("Unsupported certificate format");
            PDPage page = document.getPage(0);
            PDFStreamParser parser = new PDFStreamParser(page);
            List<Object> tokens;
            try {
                tokens = parser.parse();
            } finally {
                parser.close();
            }
            PDFont currentFont = null;
            boolean titlePosition = false;
            int matches = 0;
            // Remove the original text operator rather than leaving a hidden, searchable incorrect title.
            for (int i = 0; i < tokens.size(); i++) {
                if (!(tokens.get(i) instanceof Operator op)) continue;
                if ("BT".equals(op.getName()) || "ET".equals(op.getName())) {
                    titlePosition = false;
                } else if ("Tf".equals(op.getName()) && i >= 2 && tokens.get(i - 2) instanceof COSName name) {
                    currentFont = page.getResources().getFont(name);
                } else if ("Td".equals(op.getName()) && i >= 2
                        && tokens.get(i - 1) instanceof COSNumber y) {
                    titlePosition = Float.compare(y.floatValue(), 337f) == 0;
                } else if ("Tj".equals(op.getName()) && i >= 1 && titlePosition
                        && tokens.get(i - 1) instanceof COSString text && currentFont != null
                        && oldTitle.equals(decode(currentFont, text))) {
                    tokens.set(i - 1, new COSString(""));
                    matches++;
                }
            }
            if (matches != 1) throw new IOException("Could not uniquely identify the stored certificate title");
            PDStream stream = new PDStream(document);
            try (var output = stream.createOutputStream(COSName.FLATE_DECODE)) {
                new ContentStreamWriter(output).writeTokens(tokens);
            }
            page.setContents(stream);
            PDType0Font font = PDType0Font.load(document, fontData);
            try (PDPageContentStream out = new PDPageContentStream(document, page,
                    PDPageContentStream.AppendMode.APPEND, true, true)) {
                center(out, font, newTitle, 337, 21, 670);
            }
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            document.save(bytes);
            return bytes.toByteArray();
        } catch (IllegalArgumentException e) {
            throw new IOException("The corrected title contains unsupported text", e);
        }
    }

    private static String decode(PDFont font, COSString value) throws IOException {
        StringBuilder text = new StringBuilder();
        try (InputStream input = new ByteArrayInputStream(value.getBytes())) {
            while (input.available() > 0) {
                String character = font.toUnicode(font.readCode(input));
                if (character == null) throw new IOException("Could not decode the stored certificate title");
                text.append(character);
            }
        }
        return text.toString();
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
