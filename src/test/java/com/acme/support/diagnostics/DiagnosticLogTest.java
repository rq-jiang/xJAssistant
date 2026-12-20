package com.acme.support.diagnostics;

import ch.qos.logback.classic.Logger;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.zip.GZIPInputStream;

import static org.junit.jupiter.api.Assertions.*;

class DiagnosticLogTest {
    @Test
    void restartRollsYesterdayAndRemovesOnlyExpiredOwnArchives(@TempDir Path root) throws Exception {
        var attrs=PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"));
        var instance=Files.createDirectory(root.resolve("test"),attrs);
        var other=Files.createDirectory(root.resolve("another"),attrs);
        var today=LocalDate.now(ZoneOffset.UTC);
        var yesterday=today.minusDays(1);
        var stale="event."+today.minusDays(4)+".0.log.gz";
        var current=instance.resolve("current.log");
        Files.writeString(current,"previous\n");
        Files.setLastModifiedTime(current,FileTime.from(yesterday.atStartOfDay(ZoneOffset.UTC).toInstant()));
        Files.createFile(instance.resolve(stale));
        Files.createFile(other.resolve(stale));
        var logger=(Logger)LoggerFactory.getLogger("diagnostics");
        try {
            new DiagnosticLog(new SimpleMeterRegistry(),root,"test","1KB","1MB",2);
            logger.info("code=TEST");
            var archive=instance.resolve("event."+yesterday+".0.log.gz");
            for (int i=0;i<100 && (!Files.exists(archive) || Files.size(archive)==0 || Files.exists(instance.resolve(stale)));i++)
                Thread.sleep(50);
            assertFalse(Files.exists(instance.resolve(stale)));
            assertTrue(Files.exists(other.resolve(stale)));
            assertTrue(Files.readString(current).contains("code=TEST"));
            try (var stream=new GZIPInputStream(Files.newInputStream(archive))) {
                assertEquals("previous\n",new String(stream.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
            }
        } finally {
            var appender=logger.getAppender("diagnostic-file");
            if (appender!=null) {
                logger.detachAppender(appender);
                appender.stop();
            }
        }
    }
}
