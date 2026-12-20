package com.acme.support.diagnostics;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

class DiagnosticsTest {
    @Test
    void saturatedQueueAndFailedWriterNeverBlockBusiness() throws Exception {
        var entered=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        var metrics=new SimpleMeterRegistry();
        var store=new JdbcTemplate() {
            @Override public int update(String sql,Object... values) {
                entered.countDown();
                try { release.await(5,TimeUnit.SECONDS); }
                catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
                throw new IllegalStateException("offline");
            }
        };
        var d=new Diagnostics(store,metrics,true,1);
        var c=new Diagnostics.Context(UUID.randomUUID(),null,null,null,null,null,null);
        try {
            d.record(c,"API","TEST","ERROR","INTERNAL_ERROR",false);
            assertTrue(entered.await(3,TimeUnit.SECONDS));
            d.record(c,"API","TEST","ERROR","INTERNAL_ERROR",false);
            d.record(c,"API","TEST","ERROR","INTERNAL_ERROR",false);
            assertEquals(1,metrics.counter("diagnostics.dropped").count());
        } finally {
            release.countDown();
            d.stop();
        }
        assertEquals(3,metrics.counter("diagnostics.dropped").count());
        assertFalse(d.healthy());
    }

    @Test
    void invalidDirectorySignalsDegradation(@TempDir Path dir) throws Exception {
        var metrics=new SimpleMeterRegistry();
        new DiagnosticLog(metrics,Files.createFile(dir.resolve("file")),"test","1KB","1MB",14);
        assertEquals(1,metrics.counter("diagnostics.file.errors").count());
    }
}
