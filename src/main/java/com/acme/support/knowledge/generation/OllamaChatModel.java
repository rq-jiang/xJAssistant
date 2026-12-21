package com.acme.support.knowledge.generation;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.List;
import java.util.HexFormat;
import java.util.function.Consumer;

@Component
@ConditionalOnProperty(name="app.rag.generation.provider", havingValue="ollama", matchIfMissing=true)
public class OllamaChatModel {
    private final RestClient client;
    private final String model;
    private final double temperature;
    private final boolean think;
    private final int maxTokens;
    private final ObjectMapper objectMapper;
    private final com.acme.support.knowledge.retrieval.RetrievalMetrics metrics;

    public OllamaChatModel(RestClient.Builder builder, com.acme.support.knowledge.retrieval.RetrievalMetrics metrics,
                           @Value("${app.knowledge.embedding.base-url:http://localhost:11434}") String baseUrl,
                           @Value("${app.rag.generation.model:qwen3.5:4b}") String model,
                           @Value("${app.rag.generation.temperature:0.2}") double temperature,
                           @Value("${app.rag.generation.think:false}") boolean think,
                           @Value("${app.rag.generation.max-tokens:512}") int maxTokens,
                           @Value("${app.rag.generation.timeout:180s}") Duration timeout,
                           ObjectMapper objectMapper) {
        JdkClientHttpRequestFactory requestFactory=new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build());
        requestFactory.setReadTimeout(timeout);
        this.metrics=metrics;
        this.client=builder.baseUrl(baseUrl).requestFactory(requestFactory).build();
        this.model=model;
        this.temperature=temperature;
        this.think=think;
        this.maxTokens=Math.max(64, Math.min(maxTokens, 2048));
        this.objectMapper=objectMapper;
    }

    public String stream(String system, List<ChatTurn> turns, Consumer<String> onToken) {
        try {
            return generate(system, turns, onToken);
        } catch (org.springframework.web.client.RestClientException | IllegalStateException ex) {
            throw new com.acme.support.application.Failure.ModelFailure("GENERATION","回答生成",ex);
        }
    }

    private String generate(String system, List<ChatTurn> turns, Consumer<String> onToken) {
        List<OllamaMessage> messages=new java.util.ArrayList<>();
        messages.add(new OllamaMessage("system", system));
        turns.forEach(turn -> messages.add(new OllamaMessage(turn.role(), turn.content())));
        StringBuilder answer=new StringBuilder();
        client.post().uri("/api/chat")
                .body(new ChatRequest(model, messages, true, think, "10m", new Options(temperature, maxTokens)))
                .exchange((request, response) -> {
                    if (!response.getStatusCode().is2xxSuccessful()) {
                        throw new org.springframework.web.client.RestClientResponseException(
                                "Ollama HTTP error", response.getStatusCode(), "", null, null, null);
                    }
                    try (BufferedReader reader=new BufferedReader(new InputStreamReader(response.getBody(), StandardCharsets.UTF_8))) {
                        String line;
                        while ((line=reader.readLine())!=null) {
                            if (line.isBlank()) continue;
                            OllamaStreamChunk chunk=objectMapper.readValue(line, OllamaStreamChunk.class);
                            if (chunk.error()!=null && !chunk.error().isBlank()) throw new IllegalStateException("Ollama 生成失败："+chunk.error());
                            if (chunk.message()!=null && chunk.message().content()!=null && !chunk.message().content().isEmpty()) {
                                String token=chunk.message().content();
                                answer.append(token);
                                onToken.accept(token);
                            }
                            if (Boolean.TRUE.equals(chunk.done())) {
                                metrics.generation(chunk.promptCount());
                                if ("length".equals(chunk.doneReason())) throw new IllegalStateException("生成长度超限");
                                return Boolean.TRUE;
                            }
                        }
                    } catch (IOException ex) {
                        throw new IllegalStateException("读取 Ollama 流式响应失败", ex);
                    }
                    throw new IllegalStateException("模型未发送完成标记");
                });
        if (answer.toString().isBlank()) {
            throw new IllegalStateException("Ollama 聊天模型没有返回有效回答");
        }
        return answer.toString().trim();
    }

    public String cacheFingerprint(String promptVersion) {
        String configuration=String.join("|", model, Double.toString(temperature), Boolean.toString(think),
                Integer.toString(maxTokens), promptVersion);
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(configuration.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 不可用", ex);
        }
    }

    public record ChatTurn(String role, String content) {}
    private record OllamaMessage(String role, String content) {}
    private record Options(double temperature, @JsonProperty("num_predict") int numPredict) {}
    private record ChatRequest(String model, List<OllamaMessage> messages, boolean stream, boolean think,
                               @JsonProperty("keep_alive") String keepAlive, Options options) {}
    @JsonIgnoreProperties(ignoreUnknown=true)
    private record OllamaStreamChunk(ResponseMessage message, Boolean done, @JsonProperty("done_reason") String doneReason, String error, @JsonProperty("prompt_eval_count") Integer promptCount) {}
    @JsonIgnoreProperties(ignoreUnknown=true)
    private record ResponseMessage(String role, String content) {}
}
