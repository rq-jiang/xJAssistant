package com.acme.support.gateway.config;

import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.encoder.PatternLayoutEncoder;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.rolling.RollingFileAppender;
import ch.qos.logback.core.rolling.SizeAndTimeBasedRollingPolicy;
import ch.qos.logback.core.status.Status;
import ch.qos.logback.core.util.FileSize;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.concurrent.atomic.AtomicLong;

@Component
public class DiagnosticLog {
    private final AtomicLong lastWarning=new AtomicLong();

    // Configure after Boot logging initialization: an unwritable disk must not abort startup.
    public DiagnosticLog(MeterRegistry metrics,
                         @Value("${diagnostics.directory:./data/diagnostics}") Path root,
                         @Value("${diagnostics.instance:gateway}") String instance,
                         @Value("${diagnostics.max-file:50MB}") String maxFile,
                         @Value("${diagnostics.max-total:1GB}") String maxTotal,
                         @Value("${diagnostics.days:14}") int days) {
        var errors=metrics.counter("diagnostics.file.errors");
        Runnable warn=() -> {
            errors.increment();
            long now=System.currentTimeMillis(), last=lastWarning.get();
            if (now-last>60000 && lastWarning.compareAndSet(last,now))
                System.err.println("DIAGNOSTICS_FILE_UNAVAILABLE");
        };
        try {
            if (!instance.matches("[a-zA-Z0-9_-]{1,64}")) throw new IllegalArgumentException();
            Path dir=root.resolve(instance);
            Files.createDirectories(dir,PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            if (Files.isSymbolicLink(dir) || !Files.getPosixFilePermissions(dir).equals(PosixFilePermissions.fromString("rwx------")))
                throw new IOException();
            LoggerContext context=(LoggerContext) LoggerFactory.getILoggerFactory();
            var appender=new RollingFileAppender<ILoggingEvent>();
            appender.setContext(context);
            appender.setName("diagnostic-file");
            appender.setFile(dir.resolve("current.log").toString());
            var policy=new SizeAndTimeBasedRollingPolicy<ILoggingEvent>();
            policy.setContext(context);
            policy.setParent(appender);
            context.getStatusManager().add(status -> {
                if (status.getLevel()>=Status.ERROR &&
                        (status.getOrigin()==appender || status.getOrigin()==policy)) warn.run();
            });
            policy.setFileNamePattern(dir.resolve("event.%d{yyyy-MM-dd,UTC}.%i.log.gz").toString());
            policy.setMaxFileSize(FileSize.valueOf(maxFile));
            policy.setTotalSizeCap(FileSize.valueOf(maxTotal));
            policy.setMaxHistory(days);
            policy.setCleanHistoryOnStart(true);
            policy.start();
            appender.setRollingPolicy(policy);
            var encoder=new PatternLayoutEncoder();
            encoder.setContext(context);
            encoder.setPattern("{\"time\":\"%d{yyyy-MM-dd'T'HH:mm:ss.SSS'Z',UTC}\",\"level\":\"%level\",\"event\":\"%msg\"}%nopex%n");
            encoder.start();
            appender.setEncoder(encoder);
            appender.start();
            if (appender.isStarted()) context.getLogger("diagnostics").addAppender(appender);
            else warn.run();
        } catch (RuntimeException | IOException ex) {
            warn.run();
        }
    }
}
