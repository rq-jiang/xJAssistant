package com.acme.support.knowledge.generation;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.acme.support.diagnostics.RagObservation;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.net.URI;
import java.net.ConnectException;
import java.net.http.HttpTimeoutException;
import java.util.concurrent.*;
import org.slf4j.MDC;
import org.springframework.core.env.Environment;
import org.springframework.web.client.RestClientResponseException;
import com.acme.support.application.Failure;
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
    public record Generation(String text,boolean primary) {}
    private record Endpoint(RestClient client,String model,String identity) {}
    private record Delta(String text) {}
    private record Terminal(String text, RuntimeException failure, Integer input, Integer output) {}
    private static final class Usage {
        Integer input, output;
    }
    private static Integer count(JsonNode field) {
        return field != null && field.isIntegralNumber() && field.canConvertToInt() && field.intValue() >= 0
                ? field.intValue() : null;
    }
    private final Endpoint primary,backup;
    private final long totalNanos,firstNanos;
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
                           @Value("${app.rag.generation.first-timeout:60s}") Duration first,
                           @Value("${app.rag.generation.fallback-enabled:false}") boolean enabled,
                           @Value("${app.rag.generation.fallback-url:}") String backupUrl,
                           @Value("${app.rag.generation.fallback-model:}") String backupModel,
                           Environment environment,ObjectMapper objectMapper) {
        if(timeout.isNegative() || timeout.isZero() || timeout.compareTo(Duration.ofSeconds(180))>0)
            throw new IllegalArgumentException("Invalid generation budget");
        if(enabled && (!environment.matchesProfiles("synthetic-evaluation") ||
                first.isNegative() || first.isZero() || first.compareTo(timeout)>=0))
            throw new IllegalArgumentException("Invalid fallback policy");
        totalNanos=timeout.toNanos();
        firstNanos=enabled?first.toNanos():totalNanos;
        JdkClientHttpRequestFactory requestFactory=new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build());
        requestFactory.setReadTimeout(timeout);
        this.metrics=metrics;
        primary=endpoint(builder,requestFactory,baseUrl,model,false);
        backup=enabled?endpoint(builder,requestFactory,backupUrl,backupModel,true):null;
        this.temperature=temperature;
        this.think=think;
        this.maxTokens=Math.max(64, Math.min(maxTokens, 2048));
        this.objectMapper=objectMapper;
    }

    private static Endpoint endpoint(RestClient.Builder builder,JdkClientHttpRequestFactory factory,
                                     String url,String model,boolean backup) {
        URI uri=URI.create(url);
        String host=uri.getHost();
        boolean local="127.0.0.1".equals(host)||"localhost".equals(host)||"[::1]".equals(host);
        if(!"http".equals(uri.getScheme()) || !(local || (!backup && "ollama".equals(host)))
                || uri.getPort()<1 || uri.getPort()>65535 || uri.getRawUserInfo()!=null
                || uri.getRawQuery()!=null || uri.getRawFragment()!=null ||
                !("".equals(uri.getRawPath()) || "/".equals(uri.getRawPath())) ||
                !model.matches("[A-Za-z0-9_./:-]{1,160}"))
            throw new IllegalArgumentException("Invalid local generation endpoint");
        return new Endpoint(builder.clone().baseUrl(url).requestFactory(factory).build(),model,url+"|"+model);
    }

    private static String recoverable(RuntimeException failure) {
        if(failure instanceof RestClientResponseException http)
            return switch(http.getStatusCode().value()){
                case 502,503,504 -> "http_"+http.getStatusCode().value();
                default -> null;
            };
        for(Throwable t=failure;t!=null;t=t.getCause()) {
            if(t instanceof HttpTimeoutException || t instanceof java.net.SocketTimeoutException) return "timeout";
            if(t instanceof ConnectException) return "connect";
        }
        return null;
    }

    private static void emit(BlockingQueue<Object> queue,Object event) {
        try { queue.put(event); }
        catch(InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new CancellationException();
        }
    }

    private Thread read(Endpoint endpoint,String system,List<ChatTurn> turns,BlockingQueue<Object> queue) {
        String trace=MDC.get("traceId");
        return Thread.startVirtualThread(()->{
            if(trace!=null) MDC.put("traceId",trace);
            Usage usage=new Usage();
            try {
                String result=generate(endpoint,system,turns,token->emit(queue,new Delta(token)),usage);
                emit(queue,new Terminal(result,null,usage.input,usage.output));
            } catch(RuntimeException failure) {
                // The consumer interrupts the producer on every terminal path.
                try { queue.put(new Terminal(null,failure,usage.input,usage.output)); }
                catch(InterruptedException ignored) { Thread.currentThread().interrupt(); }
            } finally { MDC.clear(); }
        });
    }

    public Generation stream(String system,List<ChatTurn> turns,Consumer<String> onToken) {
        return stream(system,turns,onToken,null);
    }

    public Generation stream(String system,List<ChatTurn> turns,Consumer<String> onToken,RagObservation obs) {
        long start=System.nanoTime();
        var messages=List.copyOf(turns);
        Endpoint endpoint=primary;
        String reason="initial";
        while(true) {
            if(Thread.currentThread().isInterrupted()) throw new CancellationException();
            if(System.nanoTime()-start>=totalNanos)
                throw new Failure.ModelFailure("GENERATION","回答生成",timeout());
            boolean main=endpoint==primary;
            boolean delivered=false;
            Long firstMs=null;
            Terminal terminal=null;
            long attempt=System.nanoTime();
            String outcome="cancelled";
            String trigger=reason;
            var events=new ArrayBlockingQueue<Object>(32);
            var reader=read(endpoint,system,messages,events);
            try {
                while(true) {
                    long limit=main&&!delivered?firstNanos:totalNanos;
                    long left=limit-(System.nanoTime()-start);
                    Object event=left>0?events.poll(left,TimeUnit.NANOSECONDS):null;
                    if(Thread.currentThread().isInterrupted()) throw new CancellationException();
                    if(event==null || System.nanoTime()-start>=limit) event=timeout();
                    if (event instanceof Terminal end) {
                        terminal=end;
                        if (end.failure()==null) {
                            outcome="success";
                            return new Generation(end.text(),main);
                        }
                        event=end.failure();
                    }
                    if(event instanceof CancellationException cancelled) throw cancelled;
                    if(event instanceof Delta delta) {
                        if(!delivered && delta.text().isBlank()) continue;
                        if (!delivered) firstMs=TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-attempt);
                        delivered=true;
                        onToken.accept(delta.text());
                    } else {
                        var failure=(RuntimeException)event;
                        String fault=recoverable(failure);
                        outcome=fault==null?"failed":fault;
                        if(main && backup!=null && !delivered && fault!=null && System.nanoTime()-start<totalNanos) {
                            reason=fault;
                            break;
                        }
                        throw new Failure.ModelFailure("GENERATION","回答生成",failure);
                    }
                }
            } catch(InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new CancellationException();
            } finally {
                reader.interrupt();
                if (obs != null) obs.attempt(new RagObservation.Attempt(main?1:2,main?"primary":"backup",outcome,
                        TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-attempt),firstMs,
                        terminal==null?null:terminal.input(),terminal==null?null:terminal.output()));
                org.slf4j.LoggerFactory.getLogger(getClass()).info(
                    "MODEL_ATTEMPT trace={} role={} model={} config={} reason={} output={} outcome={} elapsedMs={}",
                    MDC.get("traceId"),main?"primary":"backup",endpoint.model(),fingerprint(endpoint.identity()+"|"+temperature+"|"+think+"|"+maxTokens),
                    trigger,delivered,outcome,TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-attempt));
            }
            endpoint=backup;
        }
    }

    private static RuntimeException timeout() {
        return new IllegalStateException(new HttpTimeoutException("generation deadline"));
    }

    private String generate(Endpoint endpoint,String system,List<ChatTurn> turns,Consumer<String> onToken,Usage usage) {
        List<OllamaMessage> messages=new java.util.ArrayList<>();
        messages.add(new OllamaMessage("system", system));
        turns.forEach(turn -> messages.add(new OllamaMessage(turn.role(), turn.content())));
        StringBuilder answer=new StringBuilder();
        endpoint.client().post().uri("/api/chat")
                .body(new ChatRequest(endpoint.model(), messages, true, think, "10m", new Options(temperature, maxTokens)))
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
                                usage.input=count(chunk.promptCount());
                                usage.output=count(chunk.outputCount());
                                metrics.generation(usage.input);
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
        String configuration=String.join("|", primary.identity(), Double.toString(temperature), Boolean.toString(think),
                Integer.toString(maxTokens), promptVersion);
        return fingerprint(configuration);
    }

    private static String fingerprint(String configuration) {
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
    private record OllamaStreamChunk(ResponseMessage message, Boolean done, @JsonProperty("done_reason") String doneReason, String error, @JsonProperty("prompt_eval_count") JsonNode promptCount,
                                    @JsonProperty("eval_count") JsonNode outputCount) {}
    @JsonIgnoreProperties(ignoreUnknown=true)
    private record ResponseMessage(String role, String content) {}
}
