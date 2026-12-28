package com.acme.support.aftercare;

import com.fasterxml.jackson.databind.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import java.net.*;
import java.net.http.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

@Component
final class SyntheticService {
    record Item(UUID line,String suffix,String product,String kind,int available,int occupied,
                long revision,long deadline,String reason) {}
    record Catalog(String owner,List<Item> items) {}
    record Claim(UUID requestId,UUID line,String kind,int quantity,String reason,long revision) {}
    record Result(String owner,Claim claim,String state,String receipt,long serial) {}
    static final Set<String> TYPES=Set.of("RETURN","EXCHANGE");
    private final String url,read,write;
    private final ObjectMapper json;
    private final HttpClient http=HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
            .version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(3)).build();

    SyntheticService(@Value("${aft.url:}") String url,@Value("${aft.read-token:}") String read,
                     @Value("${aft.write-token:}") String token,@Value("${aft.write:false}") boolean enabled,
                     Environment env,ObjectMapper mapper) {
        this.url=url;
        this.read=read;
        write=enabled?token:"";
        json=mapper.copy().enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES,
                DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES,DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT);
        if((enabled||!url.isEmpty()) && (!env.matchesProfiles("synthetic-evaluation")
                ||!url.matches("http://127[.]0[.]0[.]1:[1-9][0-9]{0,4}")||URI.create(url).getPort()>65535
                ||!read.matches("[a-f0-9]{64}")||enabled&&(!token.matches("[a-f0-9]{64}")||token.equals(read))))
            throw new IllegalArgumentException("Invalid isolated aftercare settings");
    }

    boolean active(){return !url.isEmpty();}
    boolean writable(){return !write.isEmpty();}

    List<Item> items(String owner) {
        return items(owner,System.nanoTime()+TimeUnit.SECONDS.toNanos(3));
    }

    List<Item> items(String owner,long end) {
        Catalog c=call(owner,"/items",null,Catalog.class,end);
        if(c==null||!owner.equals(c.owner())||c.items()==null) throw new IllegalStateException();
        Set<String> keys=new HashSet<>();
        for(Item i:c.items()){
            if(i==null||i.kind()==null||i.suffix()==null||i.product()==null||i.reason()==null
                    ||i.line()==null||!keys.add(i.line()+i.kind())||!TYPES.contains(i.kind())
                    ||!i.suffix().matches("[0-9]{4}")||!i.product().matches("[一-龥]{1,16}")
                    ||i.available()<0||i.occupied()<0||i.revision()<1||i.deadline()<1
                    ||!Set.of("OK","EXPIRED","OCCUPIED","INELIGIBLE").contains(i.reason()))
                throw new IllegalStateException();
        }
        return c.items();
    }

    Result result(String owner,Claim claim,boolean create) {
        if(create&&!writable()) throw new IllegalStateException();
        Result r=call(owner,create?"/applications":"/applications/"+claim.requestId(),create?claim:null,Result.class,System.nanoTime()+TimeUnit.SECONDS.toNanos(3));
        if(!owner.equals(r.owner())||!claim.equals(r.claim())||r.serial()<1
                ||!Set.of("ACCEPTED","REJECTED","APPROVED","DENIED").contains(r.state())
                ||("REJECTED".equals(r.state())?r.receipt()!=null:!r.receipt().matches("A-[0-9]{8}")))
            throw new IllegalStateException();
        return r;
    }

    private <T> T call(String owner,String path,Claim body,Class<T> type,long end) {
        long left=end-System.nanoTime();
        if(!active()||left<=0||Thread.currentThread().isInterrupted()) throw new IllegalStateException();
        try {
            var b=HttpRequest.newBuilder(URI.create(url+path)).timeout(Duration.ofNanos(left))
                    .header("Authorization","Bearer "+(body==null?read:write)).header("X-Owner",owner);
            if(body!=null) b.header("Content-Type","application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body)));
            var task=http.sendAsync(b.build(),HttpResponse.BodyHandlers.ofByteArray());
            HttpResponse<byte[]> res;
            try {res=task.get(end-System.nanoTime(),TimeUnit.NANOSECONDS);}
            finally {task.cancel(true);}
            if(res.statusCode()!=200||res.body().length>65536) throw new IllegalStateException();
            return json.readValue(res.body(),type);
        } catch(InterruptedException e){
            Thread.currentThread().interrupt();
            throw new IllegalStateException();
        } catch(java.io.IOException|ExecutionException|TimeoutException e){throw new IllegalStateException();}
    }
}
