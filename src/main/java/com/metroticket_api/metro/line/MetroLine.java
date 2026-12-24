package com.metroticket_api.metro.line;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;

import com.metroticket_api.metro.common.MetroLineStatus;

@Entity
@Table(name = "metro_line")
public class MetroLine {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 20)
    private String code;

    @Column(name = "name_line", nullable = false, length = 100)
    private String nameLine;

    @Column(name = "color_hex", length = 7)
    private String colorHex;

    @Column(columnDefinition = "TEXT")
    private String description;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private MetroLineStatus status = MetroLineStatus.PLANNED;

    /** Số hiệu tuyến theo quy hoạch: 1, 2, 3A... */
    @Column(name = "line_number", length = 10)
    private String lineNumber;

    /** Thứ tự hiển thị trên sơ đồ tổng quát. */
    @Column(name = "display_order")
    private Integer displayOrder;

    @Column(name = "planned_length_km", precision = 7, scale = 2)
    private BigDecimal plannedLengthKm;

    @Column(name = "planned_station_count")
    private Integer plannedStationCount;

    @Column(name = "expected_open_year")
    private Integer expectedOpenYear;

    /** Ngày đưa vào khai thác, tự ghi khi tuyến chuyển sang ACTIVE lần đầu. */
    @Column(name = "opened_at")
    private LocalDate openedAt;

    @Column(name = "plan_source", length = 255)
    private String planSource;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected MetroLine() {
    }

    public MetroLine(String code, String nameLine, String colorHex, String description, MetroLineStatus status) {
        this.code = code;
        this.nameLine = nameLine;
        this.colorHex = colorHex;
        this.description = description;
        this.status = status == null ? MetroLineStatus.PLANNED : status;
    }

    @PrePersist
    public void prePersist() {
        Instant now = Instant.now();
        this.createdAt = now;
        this.updatedAt = now;
    }

    @PreUpdate
    public void preUpdate() {
        this.updatedAt = Instant.now();
    }

    public Long getId() {
        return id;
    }

    public String getCode() {
        return code;
    }

    public void setCode(String code) {
        this.code = code;
    }

    public String getNameLine() {
        return nameLine;
    }

    public void setNameLine(String nameLine) {
        this.nameLine = nameLine;
    }

    public String getColorHex() {
        return colorHex;
    }

    public void setColorHex(String colorHex) {
        this.colorHex = colorHex;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public MetroLineStatus getStatus() {
        return status;
    }

    public void setStatus(MetroLineStatus status) {
        this.status = status;
    }

    public String getLineNumber() {
        return lineNumber;
    }

    public void setLineNumber(String lineNumber) {
        this.lineNumber = lineNumber;
    }

    public Integer getDisplayOrder() {
        return displayOrder;
    }

    public void setDisplayOrder(Integer displayOrder) {
        this.displayOrder = displayOrder;
    }

    public BigDecimal getPlannedLengthKm() {
        return plannedLengthKm;
    }

    public void setPlannedLengthKm(BigDecimal plannedLengthKm) {
        this.plannedLengthKm = plannedLengthKm;
    }

    public Integer getPlannedStationCount() {
        return plannedStationCount;
    }

    public void setPlannedStationCount(Integer plannedStationCount) {
        this.plannedStationCount = plannedStationCount;
    }

    public Integer getExpectedOpenYear() {
        return expectedOpenYear;
    }

    public void setExpectedOpenYear(Integer expectedOpenYear) {
        this.expectedOpenYear = expectedOpenYear;
    }

    public LocalDate getOpenedAt() {
        return openedAt;
    }

    public void setOpenedAt(LocalDate openedAt) {
        this.openedAt = openedAt;
    }

    public String getPlanSource() {
        return planSource;
    }

    public void setPlanSource(String planSource) {
        this.planSource = planSource;
    }

    public boolean isOperating() {
        return status != null && status.operating();
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
