package com.acme.support.knowledge.api;

import com.acme.support.knowledge.application.KnowledgeAdminService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/admin")
public class KnowledgeAdminController {
    private final KnowledgeAdminService knowledge;
    public KnowledgeAdminController(KnowledgeAdminService knowledge) { this.knowledge=knowledge; }

    @GetMapping("/knowledge-bases")
    public List<KnowledgeAdminService.KnowledgeBaseView> knowledgeBases(@AuthenticationPrincipal Jwt jwt) {
        return knowledge.listKnowledgeBases(tenantId(jwt));
    }

    @PostMapping("/knowledge-bases") @ResponseStatus(HttpStatus.CREATED)
    public KnowledgeAdminService.KnowledgeBaseView createKnowledgeBase(@AuthenticationPrincipal Jwt jwt,
                                                                        @Valid @RequestBody CreateKnowledgeBase request) {
        return knowledge.createKnowledgeBase(tenantId(jwt), userId(jwt), request.name(), request.description());
    }

    @GetMapping("/knowledge-bases/{knowledgeBaseId}/documents")
    public List<KnowledgeAdminService.DocumentView> documents(@AuthenticationPrincipal Jwt jwt,
                                                              @PathVariable UUID knowledgeBaseId) {
        return knowledge.listDocuments(tenantId(jwt), knowledgeBaseId);
    }

    @PostMapping(value="/knowledge-bases/{knowledgeBaseId}/documents", consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.ACCEPTED)
    public KnowledgeAdminService.IngestionJobView upload(@AuthenticationPrincipal Jwt jwt,
                                                          @PathVariable UUID knowledgeBaseId,
                                                          @RequestPart("file") MultipartFile file) {
        return knowledge.uploadDocument(tenantId(jwt), userId(jwt), knowledgeBaseId, file);
    }

    @PostMapping(value="/knowledge-bases/{knowledgeBaseId}/documents/{documentId}/versions", consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.ACCEPTED)
    public KnowledgeAdminService.IngestionJobView uploadVersion(@AuthenticationPrincipal Jwt jwt,
                                                                  @PathVariable UUID knowledgeBaseId,
                                                                  @PathVariable UUID documentId,
                                                                  @RequestPart("file") MultipartFile file) {
        return knowledge.uploadVersion(tenantId(jwt), userId(jwt), knowledgeBaseId, documentId, file);
    }

    @PostMapping("/knowledge-bases/{knowledgeBaseId}/documents/{documentId}/versions/{versionId}/publish")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void publishVersion(@AuthenticationPrincipal Jwt jwt,
                               @PathVariable UUID knowledgeBaseId,
                               @PathVariable UUID documentId,
                               @PathVariable UUID versionId) {
        knowledge.publishVersion(tenantId(jwt), knowledgeBaseId, documentId, versionId);
    }

    @PostMapping("/knowledge-ingestion-jobs/{jobId}/retry")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public KnowledgeAdminService.IngestionJobView retry(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID jobId) {
        return knowledge.retryJob(tenantId(jwt),jobId);
    }

    @GetMapping("/knowledge-ingestion-jobs/{jobId}")
    public KnowledgeAdminService.IngestionJobView job(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID jobId) {
        return knowledge.getJob(tenantId(jwt), jobId);
    }

    private UUID userId(Jwt jwt) { return UUID.fromString(jwt.getSubject()); }
    private UUID tenantId(Jwt jwt) { return UUID.fromString(jwt.getClaimAsString("tenant_id")); }

    public record CreateKnowledgeBase(@NotBlank @Size(max=120) String name, @Size(max=2000) String description) {}
}
