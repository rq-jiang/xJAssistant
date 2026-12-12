package com.acme.support.knowledge.generation;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;

@Component
@ConditionalOnProperty(name="app.rag.generation.provider", havingValue="ollama", matchIfMissing=true)
public class OllamaChatModel {
    private final RestClient client;
    private final String model;
    private final double temperature;

    public OllamaChatModel(RestClient.Builder builder,
                           @Value("${app.knowledge.embedding.base-url:http://localhost:11434}") String baseUrl,
                           @Value("${app.rag.generation.model:qwen3.5:4b}") String model,
                           @Value("${app.rag.generation.temperature:0.2}") double temperature,
                           @Value("${app.rag.generation.timeout:180s}") Duration timeout) {
        JdkClientHttpRequestFactory requestFactory=new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build());
        requestFactory.setReadTimeout(timeout);
        this.client=builder.baseUrl(baseUrl).requestFactory(requestFactory).build();
        this.model=model;
        this.temperature=temperature;
    }

    public String chat(String system, List<ChatTurn> turns) {
        List<OllamaMessage> messages=new java.util.ArrayList<>();
        messages.add(new OllamaMessage("system", system));
        turns.forEach(turn -> messages.add(new OllamaMessage(turn.role(), turn.content())));
        ChatResponse response=client.post().uri("/api/chat")
                .body(new ChatRequest(model, messages, false, "10m", new Options(temperature)))
                .retrieve().body(ChatResponse.class);
        if (response==null || response.message()==null || response.message().content()==null || response.message().content().isBlank()) {
            throw new IllegalStateException("Ollama 聊天模型没有返回有效回答");
        }
        return response.message().content().trim();
    }

    public record ChatTurn(String role, String content) {}
    private record OllamaMessage(String role, String content) {}
    private record Options(double temperature) {}
    private record ChatRequest(String model, List<OllamaMessage> messages, boolean stream,
                               @JsonProperty("keep_alive") String keepAlive, Options options) {}
    private record ChatResponse(ResponseMessage message) {}
    private record ResponseMessage(String role, String content) {}
}
