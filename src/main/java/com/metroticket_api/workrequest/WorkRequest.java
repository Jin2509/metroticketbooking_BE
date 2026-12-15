package com.metroticket_api.workrequest;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "work_request")
public class WorkRequest {

    public enum Category {
        TICKET_TYPE, PARKING_LOT, PARKING_PRICE, GREEN_POLICY, OPERATION, TRAIN,
        ACCOUNT, ASSIGNMENT, STATION, LINE, SCHOOL, SYSTEM_PARAM, ANNOUNCEMENT, OTHER
    }

    public enum Priority { LOW, NORMAL, HIGH, URGENT }

    public enum Status { OPEN, IN_PROGRESS, NEEDS_INFO, RESOLVED, DONE, DECLINED }

    @Id
    private UUID id;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private Category category;

    @Column(nullable = false, length = 120)
    private String title;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String description;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Priority priority;

    @Column(name = "due_date")
    private LocalDate dueDate;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Status status;

    @Column(name = "created_by", nullable = false)
    private UUID createdBy;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "handled_by")
    private UUID handledBy;

    @Column(name = "info_request", columnDefinition = "TEXT")
    private String infoRequest;

    @Column(name = "manager_response", columnDefinition = "TEXT")
    private String managerResponse;

    @Column(columnDefinition = "TEXT")
    private String resolution;

    @Column(name = "reopen_reason", columnDefinition = "TEXT")
    private String reopenReason;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected WorkRequest() {
    }

    WorkRequest(UUID id, Category category, String title, String description, Priority priority, LocalDate dueDate,
            UUID createdBy, Instant now) {
        this.id = id;
        this.category = category;
        this.title = title;
        this.description = description;
        this.priority = priority;
        this.dueDate = dueDate;
        this.createdBy = createdBy;
        this.createdAt = now;
        this.updatedAt = now;
        this.status = Status.OPEN;
    }

    void start(UUID handler, Instant now) {
        this.status = Status.IN_PROGRESS;
        this.handledBy = handler;
        this.updatedAt = now;
    }

    void askForInfo(String question, Instant now) {
        this.status = Status.NEEDS_INFO;
        this.infoRequest = question;
        this.managerResponse = null;
        this.updatedAt = now;
    }

    void respond(String response, Instant now) {
        this.status = Status.IN_PROGRESS;
        this.managerResponse = response;
        this.updatedAt = now;
    }

    void resolve(String result, Instant now) {
        this.status = Status.RESOLVED;
        this.resolution = result;
        this.updatedAt = now;
    }

    void decline(String reason, Instant now) {
        this.status = Status.DECLINED;
        this.resolution = reason;
        this.updatedAt = now;
    }

    void confirm(Instant now) {
        this.status = Status.DONE;
        this.updatedAt = now;
    }

    void reopen(String reason, Instant now) {
        this.status = handledBy == null ? Status.OPEN : Status.IN_PROGRESS;
        this.reopenReason = reason;
        this.resolution = null;
        this.updatedAt = now;
    }

    public UUID getId() { return id; }
    public Category getCategory() { return category; }
    public String getTitle() { return title; }
    public String getDescription() { return description; }
    public Priority getPriority() { return priority; }
    public LocalDate getDueDate() { return dueDate; }
    public Status getStatus() { return status; }
    public UUID getCreatedBy() { return createdBy; }
    public Instant getCreatedAt() { return createdAt; }
    public UUID getHandledBy() { return handledBy; }
    public String getInfoRequest() { return infoRequest; }
    public String getManagerResponse() { return managerResponse; }
    public String getResolution() { return resolution; }
    public String getReopenReason() { return reopenReason; }
    public Instant getUpdatedAt() { return updatedAt; }
}
