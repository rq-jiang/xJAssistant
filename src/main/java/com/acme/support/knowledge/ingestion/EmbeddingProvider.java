package com.acme.support.knowledge.ingestion;

import java.util.List;

public interface EmbeddingProvider {
    String modelKey();
    int dimensions();
    List<float[]> embed(List<String> texts);
    boolean isAvailable();
}
