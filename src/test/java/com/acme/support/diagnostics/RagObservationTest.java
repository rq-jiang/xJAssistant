package com.acme.support.diagnostics;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RagObservationTest {
    @Test void missingIsNotZeroAndAttemptsAreNotRequests() {
        var obs=new RagObservation("ranked");
        obs.path("generation");
        obs.attempt(new RagObservation.Attempt(1,"primary","timeout",100,null,null,null));
        obs.attempt(new RagObservation.Attempt(2,"backup","success",12,3L,0,80));
        var cache=new RagObservation("vector");
        cache.path("exact_cache");
        var summary=RagObservationController.snapshot(List.of(obs.finish("success"),cache.finish("success"))).summary();
        assertEquals(2,summary.calls());
        assertEquals(1,summary.exactHits());
        assertEquals(0L,summary.input().known());
        assertEquals(80L,summary.output().known());
        assertEquals(1,summary.input().missing());
        assertNull(RagObservationController.snapshot(List.of()).summary().averageMs());
    }

    @Test void blockedWriterCannotBlockOrOverflowIntoCaller() throws Exception {
        var db=mock(RagObservationRepository.class);
        var meter=new SimpleMeterRegistry();
        var writer=new RagObservationWriter(db,meter);
        var blocked=new CountDownLatch(1);
        doAnswer(call -> {
            blocked.countDown();
            Thread.sleep(2000);
            return null;
        }).doNothing().when(db).append(any(),any());
        var tenant=UUID.randomUUID();
        try {
            writer.submit(tenant,new RagObservation("vector"),"failed");
            assertTrue(blocked.await(2,TimeUnit.SECONDS));
            long max=0;
            for(int i=0;i<257;i++){
                var obs=new RagObservation("ranked");
                long start=System.nanoTime();
                writer.submit(tenant,obs,"success");
                if(i<20) max=Math.max(max,System.nanoTime()-start);
            }
            System.out.println("T9 enqueue 20 max us="+max/1000);
            assertTrue(max<100_000_000);
            assertEquals(1,meter.get("rag.observation.write").tag("reason","full").counter().count());
        } finally { writer.stop(); }
        assertEquals(257,meter.get("rag.observation.write").tag("reason","committed").counter().count());
        writer.submit(tenant,new RagObservation("vector"),"success");
        assertEquals(1,meter.get("rag.observation.write").tag("reason","shutdown").counter().count());
    }
}
