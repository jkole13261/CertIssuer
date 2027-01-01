package com.embertrack.certissuer.admin;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType0Font;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

public final class ClassRecordPdf {
    private ClassRecordPdf() {}

    public static byte[] render(ClassRecords.Record record) throws IOException {
        try (PDDocument doc = new PDDocument();
             InputStream data = ClassRecordPdf.class.getResourceAsStream("/fonts/DejaVuSans.ttf")) {
            if (data == null) throw new IOException("Class record font is unavailable");
            PDType0Font font = PDType0Font.load(doc, data);
            try (Writer out = new Writer(doc, font)) {
                out.line("Class record", 16);
                out.line("Course: " + record.course(), 11);
                out.line("Date: " + record.date() + "    Hours: " + record.hours().toPlainString(), 11);
                out.line("Content summary: " + record.summary(), 11);
                out.line("Trainer: " + record.trainer(), 11);
                out.line("Qualifications: " + record.qualifications(), 11);
                out.line("Attendees", 13);
                out.row(List.of("Name", "Job title", "In-person result", "Certificate number"));
                for (ClassRecords.Row row : record.attendees()) {
                    out.row(List.of(row.name(), row.jobTitle(), row.result(),
                            row.certificateNumber() == null ? "" : row.certificateNumber()));
                }
            }
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            doc.save(bytes);
            return bytes.toByteArray();
        } catch (IllegalArgumentException e) {
            throw new IOException("Class record contains unsupported text", e);
        }
    }

    private static final class Writer implements AutoCloseable {
        private final PDDocument doc;
        private final PDType0Font font;
        private PDPageContentStream stream;
        private float y;
        private final float[] widths = {128, 128, 104, 172};
        Writer(PDDocument doc, PDType0Font font) { this.doc = doc; this.font = font; }
        private void page() throws IOException {
            if (stream != null) stream.close();
            PDPage page = new PDPage(PDRectangle.LETTER);
            doc.addPage(page);
            stream = new PDPageContentStream(doc, page);
            y = 752;
        }
        private void ensure(float height) throws IOException { if (stream == null || y - height < 36) page(); }
        private void text(String text, float x, float at, float size) throws IOException {
            stream.beginText(); stream.setFont(font, size); stream.newLineAtOffset(x, at);
            stream.showText(text); stream.endText();
        }
        void line(String value, float size) throws IOException {
            for (String part : wrap(value, 532, size)) {
                ensure(size + 6); text(part, 40, y, size); y -= size + 6;
            }
        }
        void row(List<String> cells) throws IOException {
            List<List<String>> wrapped = new ArrayList<>();
            int count = 1;
            for (int i = 0; i < widths.length; i++) {
                List<String> lines = wrap(cells.get(i), widths[i] - 8, 9);
                wrapped.add(lines); count = Math.max(count, lines.size());
            }
            for (int line = 0; line < count; line++) {
                ensure(15);
                float x = 40;
                for (int col = 0; col < widths.length; col++) {
                    if (line < wrapped.get(col).size()) text(wrapped.get(col).get(line), x + 3, y, 9);
                    stream.addRect(x, y - 4, widths[col], 15);
                    x += widths[col];
                }
                stream.stroke(); y -= 15;
            }
        }
        private List<String> wrap(String value, float width, float size) throws IOException {
            List<String> lines = new ArrayList<>();
            StringBuilder line = new StringBuilder();
            for (int offset = 0; offset < value.length();) {
                int cp = value.codePointAt(offset); offset += Character.charCount(cp);
                if (cp == '\n' || cp == '\r') {
                    if (cp == '\n') { lines.add(line.toString()); line.setLength(0); }
                    continue;
                }
                if (Character.isISOControl(cp)) cp = ' ';
                String next = new String(Character.toChars(cp));
                if (!line.isEmpty() && font.getStringWidth(line + next) * size / 1000 > width) {
                    lines.add(line.toString()); line.setLength(0);
                }
                line.append(next);
            }
            lines.add(line.toString());
            return lines;
        }
        @Override public void close() throws IOException { if (stream != null) stream.close(); }
    }
}
