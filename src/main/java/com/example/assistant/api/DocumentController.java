package com.example.assistant.api;

import com.example.assistant.domain.Document;
import com.example.assistant.repository.DocumentRepository;
import com.example.assistant.security.CurrentTenant;
import com.example.assistant.service.ingest.DocumentIngestService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

@RestController
@RequestMapping("/api/documents")
public class DocumentController {
    private static final Logger logger = LoggerFactory.getLogger(DocumentController.class);
    private final DocumentRepository documents;
    private final DocumentIngestService ingest;

    public DocumentController(DocumentRepository documents, DocumentIngestService ingest) {
        this.documents = documents; this.ingest = ingest;
    }

    public record DocumentResponse(Long id, String filename, int pages, long size, String status,
                                   String failureReason, java.time.Instant uploadedAt) {}

    @GetMapping
    public List<DocumentResponse> list(Authentication authentication) {
        Long orgId = CurrentTenant.fromAuthentication(authentication).orgId();
        return documents.findByOrgIdOrderByIdDesc(orgId).stream()
                .map(document -> new DocumentResponse(document.getId(), document.getFilename(), document.getPageCount(),
                        document.getFileSize(), document.getStatus().name().toLowerCase(),
                        document.getFailureReason(), document.getCreatedAt()))
                .toList();
    }

    @GetMapping("/{documentId}")
    public DocumentResponse get(Authentication authentication, @PathVariable Long documentId) {
        Long orgId = CurrentTenant.fromAuthentication(authentication).orgId();
        Document document = documents.findByIdAndOrgId(documentId, orgId)
                .orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(HttpStatus.NOT_FOUND, "Document not found"));
        return new DocumentResponse(document.getId(), document.getFilename(), document.getPageCount(),
                document.getFileSize(), document.getStatus().name().toLowerCase(),
                document.getFailureReason(), document.getCreatedAt());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public DocumentResponse upload(Authentication authentication, @RequestParam("file") MultipartFile file) {
        Long orgId = CurrentTenant.fromAuthentication(authentication).orgId();
        Document document = ingest.ingest(orgId, file);
        return new DocumentResponse(document.getId(), document.getFilename(), document.getPageCount(),
                document.getFileSize(), document.getStatus().name().toLowerCase(),
                document.getFailureReason(), document.getCreatedAt());
    }

    @DeleteMapping("/{documentId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(Authentication authentication, @PathVariable Long documentId) {
        Long orgId = CurrentTenant.fromAuthentication(authentication).orgId();
        try {
            ingest.delete(orgId, documentId);
        } catch (ResponseStatusException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            logger.error("Could not delete document {} for organization {}", documentId, orgId, exception);
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Could not delete document");
        }
    }
}
