package com.acme.support.knowledge.ingestion;

import org.apache.tika.exception.TikaException;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.AutoDetectParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.BodyContentHandler;
import org.springframework.stereotype.Component;
import org.xml.sax.Attributes;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

@Component
public class TikaDocumentParser {
    private static final long MAX_EXTRACTED_CHARACTERS = 2_000_000;
    public ParsedDocument parse(InputStream input, String filename) {
        Metadata metadata = new Metadata();
        metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, filename);
        StructuredTextHandler handler = new StructuredTextHandler(MAX_EXTRACTED_CHARACTERS);
        try {
            // Keep XHTML body structure but exclude head metadata such as PDF Info.Title.
            new AutoDetectParser().parse(input, new BodyContentHandler(handler), metadata, new ParseContext());
        } catch (SAXException | TikaException | IOException ex) {
            throw new DocumentParseException("文档解析失败：" + safeMessage(ex), ex);
        }
        String detectedType = metadata.get(Metadata.CONTENT_TYPE);
        String parserVersion = "3.4.0";
        List<ParsedDocument.TextSegment> segments = handler.segments();
        if (segments.isEmpty()) {
            throw new DocumentParseException("文档中没有提取到可检索文本；扫描版 PDF 需要 OCR 才能入库");
        }
        return new ParsedDocument(detectedType == null ? "application/octet-stream" : detectedType,
                "Apache Tika", parserVersion, segments);
    }

    private static String safeMessage(Exception ex) {
        String message = ex.getMessage();
        if (message == null || message.isBlank()) return ex.getClass().getSimpleName();
        return message.length() > 500 ? message.substring(0, 500) : message;
    }

    public static class DocumentParseException extends RuntimeException {
        public DocumentParseException(String message) { super(message); }
        public DocumentParseException(String message, Throwable cause) { super(message, cause); }
    }

    private static final class StructuredTextHandler extends DefaultHandler {
        private final long characterLimit;
        private final List<ParsedDocument.TextSegment> segments = new ArrayList<>();
        private final String[] headings = new String[6];
        private String activeBlock;
        private StringBuilder blockText;
        private int blockDepth;
        private int depth;
        private int activeHeadingLevel;
        private StringBuilder headingText;
        private StringBuilder looseText = new StringBuilder();
        private long characterCount;

        private StructuredTextHandler(long characterLimit) { this.characterLimit = characterLimit; }

        @Override public void startElement(String uri, String localName, String qName, Attributes attributes) {
            depth++;
            String tag = tag(localName, qName);
            int headingLevel = headingLevel(tag);
            if (headingLevel > 0) {
                flushBlock();
                flushLoose();
                activeHeadingLevel = headingLevel;
                headingText = new StringBuilder();
                return;
            }
            if (activeBlock == null && isBlock(tag)) {
                activeBlock = tag;
                blockDepth = depth;
                blockText = new StringBuilder();
            }
        }

        @Override public void characters(char[] ch, int start, int length) throws SAXException {
            characterCount += length;
            if (characterCount > characterLimit) throw new SAXException("提取文本超过 200 万字符限制");
            if (activeHeadingLevel > 0) headingText.append(ch, start, length);
            else if (activeBlock != null) blockText.append(ch, start, length);
            else looseText.append(ch, start, length);
        }

        @Override public void endElement(String uri, String localName, String qName) {
            String tag = tag(localName, qName);
            int headingLevel = headingLevel(tag);
            if (headingLevel > 0 && activeHeadingLevel == headingLevel) {
                String value = clean(headingText.toString());
                if (!value.isBlank()) {
                    Arrays.fill(headings, headingLevel, headings.length, null);
                    headings[headingLevel - 1] = value;
                }
                activeHeadingLevel = 0;
                headingText = null;
            } else if (activeBlock != null && depth == blockDepth && tag.equals(activeBlock)) {
                flushBlock();
            }
            depth--;
        }

        @Override public void endDocument() {
            flushBlock();
            flushLoose();
        }

        private List<ParsedDocument.TextSegment> segments() { return List.copyOf(segments); }

        private void flushBlock() {
            if (blockText != null) add(blockText.toString());
            blockText = null;
            activeBlock = null;
            blockDepth = 0;
        }

        private void flushLoose() {
            if (looseText.length() > 0) add(looseText.toString());
            looseText = new StringBuilder();
        }

        private void add(String value) {
            String text = clean(value);
            if (!text.isBlank()) segments.add(new ParsedDocument.TextSegment(sectionPath(), text));
        }

        private String sectionPath() {
            return Arrays.stream(headings).filter(value -> value != null && !value.isBlank())
                    .reduce((left, right) -> left + " > " + right).orElse(null);
        }

        private static boolean isBlock(String tag) {
            return List.of("p", "li", "td", "th", "pre", "blockquote", "caption").contains(tag);
        }

        private static int headingLevel(String tag) {
            return tag.length() == 2 && tag.charAt(0) == 'h' && tag.charAt(1) >= '1' && tag.charAt(1) <= '6'
                    ? tag.charAt(1) - '0' : 0;
        }

        private static String tag(String localName, String qName) {
            String value = localName == null || localName.isBlank() ? qName : localName;
            int colon = value.indexOf(':');
            return (colon < 0 ? value : value.substring(colon + 1)).toLowerCase(Locale.ROOT);
        }

        private static String clean(String value) {
            return value.replace("\r\n", "\n").replace('\r', '\n')
                    .replaceAll("[\\t\\x0B\\f ]+", " ").replaceAll(" *\\n+ *", "\n").trim();
        }
    }
}
