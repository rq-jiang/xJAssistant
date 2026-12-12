package com.acme.support.knowledge.ingestion;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class HeadingAwareChunker {
    private static final Pattern MARKDOWN_HEADING = Pattern.compile("^\\s{0,3}(#{1,6})\\s+(.+?)\\s*#*\\s*$");
    private static final Pattern SENTENCES = Pattern.compile("[^。！？.!?；;]+[。！？.!?；;]*|[。！？.!?；;]+");
    private final int chunkSize;
    private final int overlap;

    public HeadingAwareChunker(@Value("${app.knowledge.chunking.max-characters:1200}") int chunkSize,
                               @Value("${app.knowledge.chunking.overlap-characters:120}") int overlap) {
        if (chunkSize < 200 || overlap < 0 || overlap >= chunkSize) throw new IllegalArgumentException("Invalid knowledge chunking configuration");
        this.chunkSize = chunkSize;
        this.overlap = overlap;
    }

    public List<Chunk> chunk(List<ParsedDocument.TextSegment> segments) {
        List<Atom> atoms = new ArrayList<>();
        String[] markdownHeadings = new String[6];
        for (ParsedDocument.TextSegment segment : segments) {
            for (String line : segment.text().split("\\R+")) {
                String text = line.trim();
                if (text.isBlank()) continue;
                Matcher heading = MARKDOWN_HEADING.matcher(text);
                String path = segment.sectionPath();
                if (heading.matches()) {
                    int level = heading.group(1).length();
                    for (int i = level; i < markdownHeadings.length; i++) markdownHeadings[i] = null;
                    markdownHeadings[level - 1] = heading.group(2).trim();
                    continue;
                }
                String markdownPath = java.util.Arrays.stream(markdownHeadings).filter(value -> value != null)
                        .reduce((left, right) -> left + " > " + right).orElse(null);
                if (markdownPath != null) path = path == null ? markdownPath : path + " > " + markdownPath;
                for (String sentence : splitSentences(text)) {
                    for (String part : splitLong(sentence)) atoms.add(new Atom(path, part));
                }
            }
        }

        List<Chunk> chunks = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        String currentPath = null;
        for (Atom atom : atoms) {
            if (current.length() == 0) {
                currentPath = atom.sectionPath();
                current.append(atom.text());
            } else if (java.util.Objects.equals(currentPath, atom.sectionPath())
                    && current.length() + 1 + atom.text().length() <= chunkSize) {
                current.append('\n').append(atom.text());
            } else {
                chunks.add(new Chunk(chunks.size(), currentPath, current.toString()));
                int tailSize = Math.min(overlap, Math.max(0, chunkSize - atom.text().length() - 1));
                String tail = java.util.Objects.equals(currentPath, atom.sectionPath()) ? suffixByCodePoints(current.toString(), tailSize) : "";
                current = new StringBuilder(tail);
                if (current.length() > 0) current.append('\n');
                current.append(atom.text());
                currentPath = atom.sectionPath();
            }
        }
        if (current.length() > 0) chunks.add(new Chunk(chunks.size(), currentPath, current.toString()));
        return List.copyOf(chunks);
    }

    private List<String> splitSentences(String text) {
        List<String> sentences = new ArrayList<>();
        Matcher matcher = SENTENCES.matcher(text);
        while (matcher.find()) {
            String value = matcher.group().trim();
            if (!value.isBlank()) sentences.add(value);
        }
        if (sentences.isEmpty()) sentences.add(text);
        return sentences;
    }

    private List<String> splitLong(String value) {
        if (value.length() <= chunkSize) return List.of(value);
        List<String> parts = new ArrayList<>();
        int offset = 0;
        while (offset < value.length()) {
            int end = value.offsetByCodePoints(offset, Math.min(chunkSize, value.codePointCount(offset, value.length())));
            parts.add(value.substring(offset, end));
            offset = end;
        }
        return parts;
    }

    private static String suffixByCodePoints(String value, int count) {
        int size = value.codePointCount(0, value.length());
        int start = value.offsetByCodePoints(0, Math.max(0, size - count));
        return value.substring(start).trim();
    }

    public record Chunk(int index, String sectionPath, String content) {}
    private record Atom(String sectionPath, String text) {}
}
