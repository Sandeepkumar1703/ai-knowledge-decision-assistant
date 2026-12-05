package com.example.assistant.service.ingest;

import com.example.assistant.domain.Document;
import com.example.assistant.repository.DocumentRepository;
import com.example.assistant.repository.KnowledgeChunkRepository;
import com.example.assistant.service.retrieval.RetrievalService;
import com.example.assistant.service.retrieval.RetrievedChunk;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.text.PDFTextStripper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

@Service
public class DocumentIngestService {
    private static final Logger logger = LoggerFactory.getLogger(DocumentIngestService.class);
    public static final int MAX_DOCUMENTS = 10;
    public static final int MAX_PAGES = 20;
    public static final long MAX_SIZE = 10L * 1024 * 1024;

    private final DocumentRepository documents;
    private final KnowledgeChunkRepository chunks;
    private final RetrievalService retrieval;
    private final Path uploadDirectory;

    public DocumentIngestService(DocumentRepository documents, KnowledgeChunkRepository chunks,
                                 RetrievalService retrieval,
                                 @Value("${app.upload-directory:uploads}") String uploadDirectory) {
        this.documents = documents;
        this.chunks = chunks;
        this.retrieval = retrieval;
        this.uploadDirectory = Path.of(uploadDirectory);
    }

    public Document ingest(Long orgId, MultipartFile file) {
        if (orgId == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Tenant identity required");
        if (documents.countByOrgId(orgId) >= MAX_DOCUMENTS)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Maximum of 10 PDFs reached");
        if (file == null || file.getOriginalFilename() == null || !file.getOriginalFilename().toLowerCase().endsWith(".pdf"))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Only PDF files are accepted");
        if (file.getSize() > MAX_SIZE)
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "PDF exceeds the 10 MB size limit");

        Document document = documents.save(new Document(orgId,
                Path.of(file.getOriginalFilename()).getFileName().toString(), file.getSize()));
        Path directory = uploadDirectory.resolve(String.valueOf(orgId));
        Path path = directory.resolve(document.getId() + ".pdf");

        try {
            Files.createDirectories(directory);
            Files.write(path, file.getBytes());
            try (PDDocument pdf = Loader.loadPDF(path.toFile())) {
                if (pdf.isEncrypted()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Password-protected PDFs are not supported");
                int pages = pdf.getNumberOfPages();
                if (pages > MAX_PAGES) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "PDF exceeds the 20 page limit");
                if (pages == 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "PDF has no pages");

                PDFTextStripper stripper = new PDFTextStripper();
                boolean hasText = false;
                for (int page = 1; page <= pages; page++) {
                    stripper.setStartPage(page); stripper.setEndPage(page);
                    String text = stripper.getText(pdf).trim();
                    if (!text.isBlank()) hasText = true;
                    for (String chunkText : chunkPage(text, 500, 80)) {
                        RetrievedChunk chunk = new RetrievedChunk(orgId, document.getId(), document.getFilename(),
                                page, chunkIndex(chunkText, text), chunkText, 0);
                        retrieval.indexChunk(chunk);
                    }
                }
                if (!hasText) throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Scanned or empty-text PDFs are not supported");
                document.setPageCount(pages); document.setStatus(Document.Status.READY);
                return documents.save(document);
            }
        } catch (InvalidPasswordException ex) {
            markFailedAndCleanup(document, path, "Password-protected PDFs are not supported");
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Password-protected PDFs are not supported", ex);
        } catch (ResponseStatusException ex) {
            markFailedAndCleanup(document, path, ex.getReason());
            throw ex;
        } catch (Exception ex) {
            markFailedAndCleanup(document, path, "Document processing failed: " + ex.getMessage());
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Invalid or corrupt PDF", ex);
        }
    }

    private List<String> chunkPage(String text, int wordsPerChunk, int overlap) {
        String[] words = text.split("\\s+");
        List<String> chunks = new ArrayList<>();
        if (words.length == 0 || words[0].isBlank()) return chunks;
        for (int start = 0; start < words.length;) {
            int end = Math.min(start + wordsPerChunk, words.length);
            chunks.add(String.join(" ", java.util.Arrays.copyOfRange(words, start, end)));
            if (end == words.length) break;
            start = Math.max(0, end - overlap);
        }
        return chunks;
    }

    private int chunkIndex(String chunk, String pageText) { return Math.abs(chunk.hashCode() % 10000); }

    private void markFailedAndCleanup(Document document, Path path, String reason) {
        retrieval.deleteDocument(document.getOrgId(), document.getId());
        document.setStatus(Document.Status.FAILED); document.setFailureReason(reason); documents.save(document);
        try { Files.deleteIfExists(path); } catch (IOException ignored) {}
    }

    @Transactional
    public void delete(Long orgId, Long documentId) {
        Document document = documents.findByIdAndOrgId(documentId, orgId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Document not found"));
        chunks.deleteByOrgIdAndDocumentId(orgId, documentId);
        chunks.flush();
        documents.delete(document);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                retrieval.removeDocumentFromMemory(orgId, documentId);
                Path path = uploadDirectory.resolve(String.valueOf(orgId)).resolve(documentId + ".pdf");
                try {
                    Files.deleteIfExists(path);
                } catch (IOException | SecurityException ex) {
                    logger.warn("Could not delete stored PDF {}", path, ex);
                }
            }
        });
    }
}
