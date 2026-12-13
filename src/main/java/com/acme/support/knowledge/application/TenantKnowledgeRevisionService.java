package com.acme.support.knowledge.application;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class TenantKnowledgeRevisionService {
    private final JdbcTemplate jdbc;

    public TenantKnowledgeRevisionService(JdbcTemplate jdbc) {
        this.jdbc=jdbc;
    }

    public long current(UUID tenantId) {
        jdbc.update("INSERT INTO tenant_knowledge_revision(tenant_id) VALUES (?) ON CONFLICT (tenant_id) DO NOTHING", tenantId);
        return jdbc.queryForObject("SELECT revision FROM tenant_knowledge_revision WHERE tenant_id=?", Long.class, tenantId);
    }

    public void increment(UUID tenantId) {
        jdbc.update("""
                INSERT INTO tenant_knowledge_revision(tenant_id, revision, updated_at) VALUES (?, 2, now())
                ON CONFLICT (tenant_id) DO UPDATE SET revision=tenant_knowledge_revision.revision+1, updated_at=now()
                """, tenantId);
    }
}
