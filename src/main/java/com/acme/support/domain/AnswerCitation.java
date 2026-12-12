package com.acme.support.domain;

import java.util.UUID;

public record AnswerCitation(UUID documentId, String documentTitle, String sectionPath,
                             int chunkIndex, String excerpt, double score) {}
