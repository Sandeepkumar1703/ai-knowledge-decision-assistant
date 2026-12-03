package com.example.assistant.domain;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "documents")
public class Document {
    public enum Status { PROCESSING, READY, FAILED }

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "org_id", nullable = false)
    private Long orgId;
    @Column(nullable = false)
    private String filename;
    @Column(nullable = false)
    private long fileSize;
    @Column(nullable = false)
    private int pageCount;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Status status = Status.PROCESSING;
    @Column(length = 2000)
    private String failureReason;
    @Column(nullable = true)
    private Instant createdAt = Instant.now();

    protected Document() {}
    public Document(Long orgId, String filename, long fileSize) {
        this.orgId = orgId; this.filename = filename; this.fileSize = fileSize;
    }
    public Long getId() { return id; }
    public Long getOrgId() { return orgId; }
    public String getFilename() { return filename; }
    public long getFileSize() { return fileSize; }
    public int getPageCount() { return pageCount; }
    public void setPageCount(int pageCount) { this.pageCount = pageCount; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public String getFailureReason() { return failureReason; }
    public void setFailureReason(String failureReason) { this.failureReason = failureReason; }
    public Instant getCreatedAt() { return createdAt; }
}
