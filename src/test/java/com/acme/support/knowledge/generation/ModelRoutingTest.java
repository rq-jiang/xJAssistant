package com.acme.support.knowledge.generation;

import com.acme.support.application.Failure;
import com.acme.support.knowledge.retrieval.RetrievalMetrics;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.web.client.RestClient;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class ModelRoutingTest {
    record Reply(int status,String text,long delay,boolean partial) {}
    private static final Reply OK=new Reply(200,"ok",0,false);
    private final AtomicInteger main=new AtomicInteger(),spare=new AtomicInteger();
    private final ExecutorService executor=Executors.newVirtualThreadPerTaskExecutor();
    private HttpServer primary,backup;
    private volatile Reply response=OK,alternative=OK;
    private final MockEnvironment env=new MockEnvironment();

    @BeforeEach void start() throws Exception {
        env.setActiveProfiles("synthetic-evaluation");
        primary=server(true);
        backup=server(false);
    }
    @AfterEach void stop(){
        primary.stop(0);
        backup.stop(0);
        executor.shutdownNow();
    }
    private static String url(HttpServer server){return "http://127.0.0.1:"+server.getAddress().getPort();}
    private HttpServer server(boolean first) throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.setExecutor(executor);
        server.createContext("/api/chat",exchange->{
            try(exchange){
                exchange.getRequestBody().readAllBytes();
                (first?main:spare).incrementAndGet();
                Reply r=first?response:alternative;
                if(r.status==302) exchange.getResponseHeaders().set("Location",url(backup)+"/api/chat");
                exchange.sendResponseHeaders(r.status,0);
                if(r.status!=200) return;
                var out=exchange.getResponseBody();
                if(r.partial||r.delay>0){
                    out.write(frame(r.partial?"started":" ",false));
                    out.flush();
                }
                try{Thread.sleep(r.delay);}
                catch(InterruptedException ex){Thread.currentThread().interrupt();return;}
                if(!r.partial) out.write(r.text.equals("bad")?new byte[]{'!'}:frame(r.text,true));
            }
        });
        server.start();
        return server;
    }
    private static byte[] frame(String s,boolean done) {
        return ("{\"message\":{\"content\":\""+s+"\"},\"done\":"+done+"}\n").getBytes(StandardCharsets.UTF_8);
    }
    private OllamaChatModel model(String address,boolean enabled,long total,long first) {
        return new OllamaChatModel(RestClient.builder(),mock(RetrievalMetrics.class),url(primary),
                "primary",.2,false,512,Duration.ofMillis(total),Duration.ofMillis(first),
                enabled,address,"backup",env,new ObjectMapper());
    }
    private OllamaChatModel configured(){return model(url(backup),true,5000,2000);}
    private OllamaChatModel.Generation call(OllamaChatModel m){
        return m.stream("test",List.of(new OllamaChatModel.ChatTurn("user","test")),s->{});
    }
    @Test void endpointAndPromptArePartOfPrimaryCacheIdentity(){
        var current=configured();
        var changed=new OllamaChatModel(RestClient.builder(),mock(RetrievalMetrics.class),url(backup),
                "primary",.2,false,512,Duration.ofSeconds(5),Duration.ofSeconds(2),
                false,"","",env,new ObjectMapper());
        assertNotEquals(current.cacheFingerprint("v1"),changed.cacheFingerprint("v1"));
        assertNotEquals(current.cacheFingerprint("v1"),current.cacheFingerprint("v2"));
        assertEquals(current.cacheFingerprint("v1"),configured().cacheFingerprint("v1"));
    }
    @Test void invalidBudgetAndCancelledBeforeDispatch(){
        assertThrows(IllegalArgumentException.class,()->model(url(backup),true,800,800));
        assertThrows(IllegalArgumentException.class,()->model(url(backup),true,0,100));
        var m=configured();
        Thread.currentThread().interrupt();
        try { assertThrows(CancellationException.class,()->call(m)); }
        finally { Thread.interrupted(); }
        assertEquals(0,main.get()+spare.get());
    }
    @Test void localOnly(){
        for(String address:List.of("http://example.org:80","http://127.0.0.1:1/x","http://a@localhost:23",
                "http://localhost:80?x","https://localhost:80","http://localhost.example.org:1234"))
            assertThrows(IllegalArgumentException.class,()->model(address,true,2000,500));
        env.setActiveProfiles("production");
        assertThrows(IllegalArgumentException.class,this::configured);
        assertEquals(0,spare.get());
    }
    @ParameterizedTest @ValueSource(ints={302,400,401,403,429,500})
    void nonRetryableStatus(int code){
        response=new Reply(code,"",0,false);
        assertThrows(Failure.ModelFailure.class,()->call(configured()));
        assertEquals(0,spare.get());
    }
    @ParameterizedTest @ValueSource(ints={502,503,504})
    void onceAndRecover(int code) {
        var m=configured();
        response=new Reply(code,"",0,false);
        assertFalse(call(m).primary());
        response=OK;
        assertTrue(call(m).primary());
        assertEquals(2,main.get());
        assertEquals(1,spare.get());
    }
    @Test void connectionRefused(){
        var m=configured();
        primary.stop(0);
        assertFalse(call(m).primary());
        assertEquals(1,spare.get());
    }
    @Test void disabledAndBadFrame(){
        response=new Reply(503,"",0,false);
        assertThrows(Failure.ModelFailure.class,()->call(model(url(backup),false,2000,500)));
        response=new Reply(200,"bad",0,false);
        assertThrows(Failure.ModelFailure.class,()->call(configured()));
        assertEquals(0,spare.get());
    }
    @Test void noSwitchAfterDeliveryOrCancelledCallback(){
        var m=configured();
        response=new Reply(200,"",0,true);
        var received=new StringBuilder();
        assertThrows(Failure.ModelFailure.class,()->m.stream("test",List.of(),received::append));
        assertEquals("started",received.toString());
        assertThrows(CancellationException.class,()->m.stream("test",List.of(),s->{throw new CancellationException();}));
        assertEquals(0,spare.get());
    }
    @Test void whitespaceDoesNotBlockFallback(){
        response=new Reply(200,"late",1800,false);
        var m=model(url(backup),true,2500,400);
        var output=new StringBuilder();
        assertFalse(m.stream("test",List.of(),output::append).primary());
        assertEquals("ok",output.toString());
        assertEquals(1,spare.get());
    }
    @Test void bothSlowShareDeadline(){
        response=alternative=new Reply(200,"late",3000,false);
        var m=model(url(backup),true,1200,650);
        long start=System.nanoTime();
        var error=assertThrows(Failure.ModelFailure.class,()->call(m));
        assertEquals(504,error.failure.status());
        assertTrue(System.nanoTime()-start<TimeUnit.MILLISECONDS.toNanos(1700));
        assertEquals(1,spare.get());
    }
    @Test void noSwitchAfterFirstTokenEvenOnTimeout(){
        response=new Reply(200,"",3000,true);
        var m=model(url(backup),true,1400,900);
        var out=new StringBuilder();
        assertThrows(Failure.ModelFailure.class,()->m.stream("test",List.of(),out::append));
        assertEquals("started",out.toString());
        assertEquals(0,spare.get());
    }
}
