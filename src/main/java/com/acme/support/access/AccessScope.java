package com.acme.support.access;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.support.SqlArrayValue;

public record AccessScope(UUID tenantId, UUID userId, long revision, long knowledgeRevision,
                          Set<UUID> libraries) {
    public AccessScope { libraries = Set.copyOf(libraries); }

    public SqlArrayValue ids() { return new SqlArrayValue("uuid", libraries.toArray()); }

    public String fingerprint() {
        String ids = libraries.stream().sorted().map(UUID::toString).collect(Collectors.joining(","));
        try {
            byte[] hash=MessageDigest.getInstance("SHA-256").digest(ids.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
