package com.acme.support.handoff;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

@Component
final class TicketClient {
    enum Category {
        GENERAL("客户请求人工协助"), EVIDENCE("请协助核实政策问题"),
        DEPENDENCY("请协助核查服务不可用"), AFTERCARE("请核对原售后申请状态");
        final String summary;
        Category(String summary){this.summary=summary;}
    }
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Payload(UUID requestId, Category category,int template,String summary,UUID reference){}
    record Receipt(String subject,Payload payload,String ticketRef,String state,long remoteVersion,
                   Instant updatedAt,boolean notCreated){}
    private final String url,read,write;
    private final boolean enabled;
    private final ObjectMapper json;
    private final HttpClient http=HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .proxy(HttpClient.Builder.NO_PROXY).followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(3)).build();

    TicketClient(@Value("${hof.url:}") String url,@Value("${hof.read-token:}") String read,
                 @Value("${hof.write-token:}") String write,@Value("${hof.write:false}") boolean enabled,
                 Environment env,ObjectMapper mapper){
        this.url=url;this.read=read;this.write=write;this.enabled=enabled;
        json=mapper.copy().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES,DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
                DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS).disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT);
        if((enabled||active())&&(!env.matchesProfiles("synthetic-evaluation")||
                !url.matches("http://127[.]0[.]0[.]1:[1-9][0-9]{0,4}")||URI.create(url).getPort()>65535||
                !read.matches("[a-f0-9]{64}")||((enabled||!write.isEmpty())&&
                (!write.matches("[a-f0-9]{64}")||read.equals(write)))))
            throw new IllegalArgumentException("Invalid isolated ticket configuration");
    }

    boolean active(){return !url.isEmpty();}
    boolean writable(){return enabled;}
    static String alias(String owner){
        try{
            var digest=MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(("hof/"+owner).getBytes(StandardCharsets.UTF_8)));
        }catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }

    Receipt exchange(String owner,Payload payload,boolean create){
        var response=call(owner,payload.requestId(),create?"POST":"GET",create?payload:null);
        try{
            if(response.statusCode()!=200||response.body().length>16384)throw new IllegalStateException();
            var node=json.readTree(response.body());
            if(!node.path("notCreated").isBoolean()||!node.path("remoteVersion").isIntegralNumber()
                    ||!node.path("payload").path("template").isIntegralNumber())throw new IllegalStateException();
            var r=json.treeToValue(node,Receipt.class);
            if(!alias(owner).equals(r.subject())||!payload.equals(r.payload())||r.updatedAt()==null||
                    r.remoteVersion()<1||!Set.of("ACCEPTED","TAKEN","RESOLVED","REJECTED").contains(r.state())||
                    (create&&!Set.of("ACCEPTED","REJECTED").contains(r.state()))||
                    r.notCreated()!=r.state().equals("REJECTED")||
                    (r.notCreated()?r.ticketRef()!=null:r.ticketRef()==null||!r.ticketRef().matches("T-[0-9]{8}")))
                throw new IllegalStateException();
            return r;
        }catch(java.io.IOException bad){throw new IllegalStateException();}
    }

    void purge(String owner,UUID request){
        if(call(owner,request,"DELETE",null).statusCode()!=204)throw new IllegalStateException();
    }

    private HttpResponse<byte[]> call(String owner,UUID request,String method,Payload payload){
        boolean get=method.equals("GET");
        if(!active()||(!get&&write.isEmpty())||(payload!=null&&!enabled)) throw new IllegalStateException();
        try{
            var target=url+(payload!=null?"/tickets":"/tickets/by-request/"+request);
            var req=HttpRequest.newBuilder(URI.create(target)).timeout(Duration.ofSeconds(3))
                    .header("X-Subject",alias(owner)).header("Authorization","Bearer "+(get?read:write));
            if(payload!=null)req.header("Content-Type","application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(payload)));
            else if(!get)req.DELETE();
            var task=http.sendAsync(req.build(),HttpResponse.BodyHandlers.ofByteArray());
            try{return task.get(3,TimeUnit.SECONDS);}
            finally{task.cancel(true);}
        }catch(InterruptedException e){
            Thread.currentThread().interrupt();
            throw new IllegalStateException();
        }catch(java.io.IOException|ExecutionException|TimeoutException e){throw new IllegalStateException();}
    }
}
