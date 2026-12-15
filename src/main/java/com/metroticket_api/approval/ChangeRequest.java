package com.metroticket_api.approval;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** Một đề xuất thay đổi cấu hình chờ người khác duyệt (maker-checker). */
@Entity
@Table(name = "change_request")
public class ChangeRequest {

    public enum Type { STUDENT_POLICY, SYSTEM_PARAM }

    public enum Status { PENDING, APPROVED, REJECTED, CANCELLED }

    @Id
    private UUID id;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private Type type;

    @Column(name = "target_key", nullable = false, length = 100)
    private String targetKey;

    @Column(nullable = false, length = 1000)
    private String summary;

    @Column(nullable = false, columnDefinition = "text")
    private String payload;

    @Column(name = "base_version")
    private Long baseVersion;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Status status;

    @Column(name = "proposed_by")
    private UUID proposedBy;

    @Column(name = "proposed_at", nullable = false)
    private Instant proposedAt;

    @Column(name = "reviewed_by")
    private UUID reviewedBy;

    @Column(name = "reviewed_at")
    private Instant reviewedAt;

    @Column(name = "review_note", length = 1000)
    private String reviewNote;

    protected ChangeRequest() {
    }

    public ChangeRequest(Type type, String targetKey, String summary, String payload, Long baseVersion, UUID proposedBy,
            Instant now) {
        this.id = UUID.randomUUID();
        this.type = type;
        this.targetKey = targetKey;
        this.summary = summary;
        this.payload = payload;
        this.baseVersion = baseVersion;
        this.status = Status.PENDING;
        this.proposedBy = proposedBy;
        this.proposedAt = now;
    }

    void decide(Status next, UUID reviewer, String note, Instant now) {
        this.status = next;
        this.reviewedBy = reviewer;
        this.reviewNote = note;
        this.reviewedAt = now;
    }

    public UUID getId() { return id; }
    public Type getType() { return type; }
    public String getTargetKey() { return targetKey; }
    public String getSummary() { return summary; }
    public String getPayload() { return payload; }
    public Long getBaseVersion() { return baseVersion; }
    public Status getStatus() { return status; }
    public UUID getProposedBy() { return proposedBy; }
    public Instant getProposedAt() { return proposedAt; }
    public UUID getReviewedBy() { return reviewedBy; }
    public Instant getReviewedAt() { return reviewedAt; }
    public String getReviewNote() { return reviewNote; }
}
