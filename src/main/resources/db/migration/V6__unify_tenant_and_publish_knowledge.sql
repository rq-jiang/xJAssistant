-- Move the current single-company installation to one stable tenant identifier.
-- Override APP_TENANT_ID in application configuration before the first V6 startup
-- if a different UUID is desired.
UPDATE app_user SET tenant_id = '${tenantId}'::UUID;
UPDATE chat_session SET tenant_id = '${tenantId}'::UUID;
UPDATE knowledge_base SET tenant_id = '${tenantId}'::UUID;
UPDATE knowledge_document SET tenant_id = '${tenantId}'::UUID;
UPDATE knowledge_chunk SET tenant_id = '${tenantId}'::UUID;

CREATE INDEX idx_knowledge_document_published_version
    ON knowledge_document(published_version_id)
    WHERE published_version_id IS NOT NULL;
