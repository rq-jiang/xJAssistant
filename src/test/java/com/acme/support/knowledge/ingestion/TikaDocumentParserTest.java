package com.acme.support.knowledge.ingestion;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TikaDocumentParserTest {
    private final TikaDocumentParser parser = new TikaDocumentParser();

    @ParameterizedTest
    @ValueSource(strings = {"", "PhotoOnlyTitle", "about:blank"})
    void imageAndMetadataAreNotBodyText(String title) throws IOException {
        var input = pdf(title, null);
        var error = assertThrows(TikaDocumentParser.DocumentParseException.class,
                () -> parser.parse(input, "scan.pdf"));
        assertTrue(error.getMessage().contains("OCR"));
    }

    @Test
    void keepsRealTextEvenWhenItMatchesTheTitle() throws IOException {
        var parsed = parser.parse(pdf("Policy", "Policy"), "policy.pdf");
        assertEquals(List.of("Policy"), parsed.segments().stream().map(ParsedDocument.TextSegment::text).toList());
    }

    @Test
    void preservesPlainTextAndMarkdownSections() {
        var text = parser.parse(new ByteArrayInputStream("plain text".getBytes(StandardCharsets.UTF_8)), "test.txt");
        assertEquals("plain text", text.segments().getFirst().text());
        var md = "# 差旅\n## 材料\n提交发票。\n## 时限\n十日内。";
        var parsed = parser.parse(new ByteArrayInputStream(md.getBytes(StandardCharsets.UTF_8)), "test.md");
        var chunks = new HeadingAwareChunker(1200, 120).chunk(parsed.segments());
        assertEquals(List.of("差旅 > 材料", "差旅 > 时限"),
                chunks.stream().map(HeadingAwareChunker.Chunk::sectionPath).toList());
    }

    private ByteArrayInputStream pdf(String title, String text) throws IOException {
        try (var doc = new PDDocument(); var out = new ByteArrayOutputStream()) {
            doc.getDocumentInformation().setTitle(title);
            doc.getDocumentInformation().setAuthor("Ignored");
            var page = new PDPage();
            doc.addPage(page);
            try (var stream = new PDPageContentStream(doc, page)) {
                var image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB);
                stream.drawImage(LosslessFactory.createFromImage(doc, image), 10, 20);
                if (text != null) {
                    stream.beginText();
                    stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                    stream.newLineAtOffset(20, 40);
                    stream.showText(text);
                    stream.endText();
                }
            }
            doc.save(out);
            return new ByteArrayInputStream(out.toByteArray());
        }
    }
}
