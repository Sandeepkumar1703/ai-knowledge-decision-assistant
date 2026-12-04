package com.example.assistant.domain;

import jakarta.persistence.*;

@Entity
@Table(name = "knowledge_chunks", indexes = {
        @Index(name = "idx_knowledge_chunks_org_document", columnList = "org_id, document_id")
})
public class KnowledgeChunk {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "org_id", nullable = false)
    private Long orgId;

    @Column(name = "document_id", nullable = false)
    private Long documentId;

    @Column(nullable = false)
    private String filename;

    @Column(nullable = false)
    private int page;

    @Column(name = "chunk_index", nullable = false)
    private int chunkIndex;

    @Column(nullable = false, length = 12000)
    private String text;

    protected KnowledgeChunk() {}

    public KnowledgeChunk(Long orgId, Long documentId, String filename, int page, int chunkIndex, String text) {
        this.orgId = orgId;
        this.documentId = documentId;
        this.filename = filename;
        this.page = page;
        this.chunkIndex = chunkIndex;
        this.text = text;
    }

    public Long getOrgId() { return orgId; }
    public Long getDocumentId() { return documentId; }
    public String getFilename() { return filename; }
    public int getPage() { return page; }
    public int getChunkIndex() { return chunkIndex; }
    public String getText() { return text; }
}
