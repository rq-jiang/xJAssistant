package com.acme.support.knowledge.storage;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

@Component
public class LocalFilesystemDocumentObjectStore implements DocumentObjectStore {
    private final Path root;

    public LocalFilesystemDocumentObjectStore(@Value("${app.knowledge.storage.local-root:./data/knowledge-objects}") String root) {
        this.root=Path.of(root).toAbsolutePath().normalize();
    }

    @Override
    public void put(String objectKey, InputStream content) throws IOException {
        Path destination=resolve(objectKey);
        Files.createDirectories(destination.getParent());
        Path temporary=Files.createTempFile(destination.getParent(), ".upload-", ".part");
        try {
            Files.copy(content, temporary, StandardCopyOption.REPLACE_EXISTING);
            try { Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException ignored) { Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING); }
        } finally { Files.deleteIfExists(temporary); }
    }

    @Override public InputStream get(String objectKey) throws IOException { return Files.newInputStream(resolve(objectKey)); }
    @Override public boolean exists(String objectKey) { return Files.isRegularFile(resolve(objectKey)); }
    @Override public void delete(String objectKey) throws IOException { Files.deleteIfExists(resolve(objectKey)); }

    private Path resolve(String objectKey) {
        if (objectKey==null || objectKey.isBlank()) throw new IllegalArgumentException("Object key is required");
        Path resolved=root.resolve(objectKey).normalize();
        if (!resolved.startsWith(root) || resolved.equals(root)) throw new IllegalArgumentException("Invalid object key");
        return resolved;
    }
}
