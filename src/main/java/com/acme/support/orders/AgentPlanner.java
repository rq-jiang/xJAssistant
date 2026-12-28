package com.acme.support.orders;

import com.fasterxml.jackson.databind.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

@Component
@ConditionalOnProperty(name="agent.enabled",havingValue="true")
final class AgentPlanner {
    static final String ORDERS="list_orders", ITEMS="return_eligibility", TRACK="track_shipment";
    record Plan(String source,List<String> steps) {}
    private final URI endpoint;
    private final String model;
    private final ObjectMapper json=new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
            DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
    private final HttpClient http=HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
            .followRedirects(HttpClient.Redirect.NEVER).build();

    AgentPlanner(@Value("${agent.ollama-url:http://127.0.0.1:11434}") String url,
                 @Value("${agent.model:qwen3.5:4b}") String model) {
        if(!url.matches("http://127[.]0[.]0[.]1:[1-9][0-9]{0,4}")||URI.create(url).getPort()>65535
                || !model.matches("[a-zA-Z0-9._:/-]{1,128}")) throw new IllegalArgumentException("Invalid local planner");
        endpoint=URI.create(url+"/api/chat");
        this.model=model;
    }

    private static Object tool(String name,String description){
        return Map.of("type","function","function",Map.of("name",name,"description",description,
                "parameters",Map.of("type","object","properties",Map.of(),"required",List.of())));
    }

    byte[] payload(boolean shipping,boolean numbered) throws java.io.IOException {
        String intent=(numbered?"已指定订单":"需要按商品定位订单")+"，查询退货资格"+(shipping?"和物流":"")+"。";
        return json.writeValueAsBytes(Map.of("model",model,"think",false,"stream",false,
                "options",Map.of("temperature",0,"num_predict",384),
                "messages",List.of(Map.of("role","system","content",
                "一次性按顺序调用所需的全部工具，每个仅一次，无参数。先查订单，再查退货资格，仅要求物流时最后查物流。不要回答正文。"),
                Map.of("role","user","content",intent)),
                "tools",List.of(tool(ORDERS,"查订单"),tool(ITEMS,"按商品定位并查询退货资格"),tool(TRACK,"查物流"))));
    }

    static List<String> rules(boolean shipping){
        return shipping?List.of(ORDERS,ITEMS,TRACK):List.of(ORDERS,ITEMS);
    }

    List<String> validate(byte[] bytes,boolean shipping,boolean numbered) throws java.io.IOException {
        if(bytes.length>65536) return List.of();
        var frame=json.readTree(bytes);
        var calls=frame.path("message").path("tool_calls");
        if(!frame.path("done").equals(json.getNodeFactory().booleanNode(true))||frame.has("error")
                ||!"stop".equals(frame.path("done_reason").asText("stop"))
                ||!calls.isArray()||calls.size()!=rules(shipping).size()) return List.of();
        var names=new ArrayList<String>();
        for(var call:calls){
            var fn=call.path("function");
            var args=fn.path("arguments");
            if(!args.isObject()||!args.isEmpty()||!fn.path("name").isTextual()) return List.of();
            names.add(fn.get("name").textValue());
        }
        if(names.equals(rules(shipping)) || shipping&&numbered&&names.equals(List.of(ORDERS,TRACK,ITEMS)))
            return List.copyOf(names);
        return List.of();
    }

    // Limit the received bytes even when Ollama uses chunked transfer encoding.
    private static final class Frame implements HttpResponse.BodySubscriber<byte[]> {
        private final HttpResponse.BodySubscriber<byte[]> body=HttpResponse.BodySubscribers.ofByteArray();
        private Flow.Subscription subscription;
        private int remaining=65536;
        public CompletionStage<byte[]> getBody(){return body.getBody();}
        public void onSubscribe(Flow.Subscription s){subscription=s;body.onSubscribe(s);}
        public void onNext(List<java.nio.ByteBuffer> chunks){
            for(var chunk:chunks){
                remaining-=chunk.remaining();
                if(remaining<0){
                    subscription.cancel();
                    body.onError(new java.io.IOException("Planner frame too large"));
                    return;
                }
            }
            body.onNext(chunks);
        }
        public void onError(Throwable error){body.onError(error);}
        public void onComplete(){body.onComplete();}
    }

    Plan plan(boolean shipping,boolean numbered){
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(15);
        if(Thread.currentThread().isInterrupted()) throw new CancellationException();
        try {
            var request=HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(15))
                    .header("Content-Type","application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(payload(shipping,numbered))).build();
            var pending=http.sendAsync(request,info->new Frame());
            try {
                var response=pending.get(end-System.nanoTime(),TimeUnit.NANOSECONDS);
                if(response.statusCode()==200){
                    var steps=validate(response.body(),shipping,numbered);
                    if(!steps.isEmpty()&&end-System.nanoTime()>0) return new Plan("ollama",steps);
                }
            } finally {pending.cancel(true);}
        } catch(InterruptedException e){
            Thread.currentThread().interrupt();
            throw new CancellationException();
        } catch(java.io.IOException|ExecutionException|TimeoutException ignored){
            // Only the server-defined read sequence is allowed on failure.
        }
        if(Thread.currentThread().isInterrupted()) throw new CancellationException();
        return new Plan("rules",rules(shipping));
    }
}
