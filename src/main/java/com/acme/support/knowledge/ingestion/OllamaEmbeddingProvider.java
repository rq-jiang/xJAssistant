package com.acme.support.knowledge.ingestion;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;

@Component
@ConditionalOnProperty(name = "app.knowledge.embedding.provider", havingValue = "ollama", matchIfMissing = true)
public class OllamaEmbeddingProvider implements EmbeddingProvider {
    private final RestClient client;
    private final String model;
    private final int dimensions;

    public OllamaEmbeddingProvider(RestClient.Builder builder,
                                  @Value("${app.knowledge.embedding.base-url:http://localhost:11434}") String baseUrl,
                                  @Value("${app.knowledge.embedding.model:bge-m3}") String model,
                                  @Value("${app.knowledge.embedding.dimensions:1024}") int dimensions) {
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build());
        requestFactory.setReadTimeout(Duration.ofMinutes(3));
        this.client = builder.baseUrl(baseUrl).requestFactory(requestFactory).build();
        this.model = model;
        this.dimensions = dimensions;
    }

    @Override public String modelKey() { return "ollama:" + model; }
    @Override public int dimensions() { return dimensions; }

    @Override
    public boolean isAvailable() {
        try {
            ModelsResponse response = client.get().uri("/api/tags").retrieve().body(ModelsResponse.class);
            return response != null && response.models() != null && response.models().stream()
                    .anyMatch(candidate -> matchesModel(candidate.name()) || matchesModel(candidate.model()));
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private boolean matchesModel(String candidate) {
        return candidate != null && (candidate.equals(model) || candidate.startsWith(model + ":"));
    }

    @Override
    public List<float[]> embed(List<String> texts) {
        try {
            return requestVectors(texts);
        } catch (RuntimeException ex) {
            throw new com.acme.support.application.Failure.ModelFailure("EMBEDDING","文本向量化",ex);
        }
    }

    private List<float[]> requestVectors(List<String> texts) {
        EmbedResponse response = client.post().uri("/api/embed")
                .body(new EmbedRequest(model, texts, false, "10m"))
                .retrieve().body(EmbedResponse.class);
        if (response == null || response.embeddings() == null || response.embeddings().size() != texts.size()) {
            throw new EmbeddingException("Embedding 服务返回的向量数量与文本块数量不一致");
        }
        return response.embeddings().stream().map(this::toVector).toList();
    }

    private float[] toVector(List<Double> values) {
        if (values == null || values.size() != dimensions) {
            throw new EmbeddingException("Embedding 维度不匹配：期望 " + dimensions + " 维");
        }
        float[] vector = new float[values.size()];
        for (int i = 0; i < values.size(); i++) {
            double value = values.get(i);
            if (!Double.isFinite(value)) throw new EmbeddingException("Embedding 返回了无效数值");
            vector[i] = (float) value;
        }
        return vector;
    }

    private record EmbedRequest(String model, List<String> input, boolean truncate, String keep_alive) {}
    private record EmbedResponse(String model, List<List<Double>> embeddings) {}
    private record ModelsResponse(List<ModelInfo> models) {}
    private record ModelInfo(String name, String model) {}

    public static class EmbeddingException extends RuntimeException {
        public EmbeddingException(String message) { super(message); }
    }
}
