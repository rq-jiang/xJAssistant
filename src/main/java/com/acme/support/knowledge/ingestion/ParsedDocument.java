package com.acme.support.knowledge.ingestion;

import java.util.List;

public record ParsedDocument(String detectedContentType, String parserName, String parserVersion, List<TextSegment> segments) {
    public record TextSegment(String sectionPath, String text) {}
}
