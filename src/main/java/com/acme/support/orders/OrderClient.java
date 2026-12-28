package com.acme.support.orders;

import com.acme.support.access.AccessScope;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import java.net.URI;
import java.net.http.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

@Component
public final class OrderClient {
    enum Status { 待发货, 已发货, 已签收, 已取消 }
    enum Node { 已揽收, 运输中, 派送中, 已签收 }
    record Order(String id,Status status,Instant created,Instant updated) {
        String suffix(){ return id.substring(id.length()-4); }
    }
    record Parcel(int number,Node node,Instant updated) {}
    record Orders(String owner,List<Order> orders) {}
    record Shipments(String owner,String orderId,List<Parcel> packages) {}
    static class Unavailable extends RuntimeException {}
    static class Denied extends RuntimeException {}
    private final boolean enabled;
    private final String address,key;
    private final ObjectMapper mapper;
    private final HttpClient client=HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(3)).build();

    public OrderClient(@Value("${order.demo.enabled:false}") boolean enabled,
                       @Value("${order.demo.url:}") String address,
                       @Value("${order.demo.token:}") String key,Environment env,ObjectMapper mapper) {
        this.enabled=enabled;
        this.address=address;
        this.key=key;
        this.mapper=mapper;
        if(enabled && (!env.matchesProfiles("synthetic-evaluation") || !address.matches("http://127[.]0[.]0[.]1:[1-9][0-9]{0,4}")
                ||URI.create(address).getPort()>65535 || !key.matches("[A-Za-z0-9_-]{32,128}")))
            throw new IllegalArgumentException("Invalid isolated order service configuration");
    }
    boolean enabled(){return enabled;}
    static String owner(AccessScope s){return s.tenantId()+"/"+s.userId();}

    List<Order> orders(AccessScope scope,long deadline) {
        var data=get("/orders",scope,deadline,Orders.class);
        if(!owner(scope).equals(data.owner())) throw new Denied();
        if(data.orders()==null || data.orders().size()>100) throw new Unavailable();
        var ids=new HashSet<String>();
        for(var o:data.orders()){
            if(o==null || o.id()==null || !o.id().matches("ORD-[0-9]{6,16}") || !ids.add(o.id()) ||
                    o.status()==null || o.created()==null || o.updated()==null || o.updated().isBefore(o.created()))
                throw new Unavailable();
        }
        return data.orders().stream().sorted(Comparator.comparing(Order::created).reversed().thenComparing(Order::id)).toList();
    }

    List<Parcel> shipments(AccessScope scope,Order order,long deadline) {
        var data=get("/orders/"+order.id()+"/shipments",scope,deadline,Shipments.class);
        if(!owner(scope).equals(data.owner()) || !order.id().equals(data.orderId())) throw new Denied();
        if(data.packages()==null || data.packages().size()>50) throw new Unavailable();
        var numbers=new HashSet<Integer>();
        for(var p:data.packages()) if(p==null || p.number()<1 || p.number()>99 || !numbers.add(p.number())
                || p.node()==null || p.updated()==null) throw new Unavailable();
        return data.packages();
    }

    private <T> T get(String path,AccessScope scope,long deadline,Class<T> type){
        if(!enabled) throw new Denied();
        if(Thread.currentThread().isInterrupted()) throw new CancellationException();
        long left=deadline-System.nanoTime();
        if(left<=0) throw new Unavailable();
        var req=HttpRequest.newBuilder(URI.create(address+path)).timeout(Duration.ofNanos(left))
                .header("Authorization","Bearer "+key).header("X-Tenant",scope.tenantId().toString())
                .header("X-User",scope.userId().toString()).GET().build();
        var task=client.sendAsync(req,HttpResponse.BodyHandlers.ofByteArray());
        try {
            var response=task.get(deadline-System.nanoTime(),TimeUnit.NANOSECONDS);
            int code=response.statusCode();
            if(code==401||code==403||code==404) throw new Denied();
            if(code!=200 || response.body().length>65536) throw new Unavailable();
            T data=mapper.readerFor(type).with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
                    .with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readValue(response.body());
            if(data==null || System.nanoTime()>=deadline) throw new Unavailable();
            return data;
        } catch(InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new CancellationException();
        } catch(ExecutionException|TimeoutException|java.io.IOException ex){
            throw new Unavailable();
        } finally {task.cancel(true);}
    }
}
