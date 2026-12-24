package com.metroticket_api.metro.line;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import com.metroticket_api.metro.common.MetroLineStatus;

public class MetroLineDtos {

    /** Mã màu dạng #RRGGBB; cho phép chuỗi rỗng ở request cập nhật để xóa màu. */
    static final String COLOR_HEX = "^(#[0-9A-Fa-f]{6})?$";

    public record CreateLineRequest(
            @NotBlank @Size(max = 20) String code,
            @NotBlank @Size(max = 100) String nameLine,
            @Pattern(regexp = COLOR_HEX, message = "colorHex phải có dạng #RRGGBB") String colorHex,
            String description,
            MetroLineStatus status,
            @Size(max = 10) String lineNumber,
            @Min(0) Integer displayOrder,
            @DecimalMin(value = "0.01") BigDecimal plannedLengthKm,
            @Min(1) Integer plannedStationCount,
            @Min(1990) @Max(2100) Integer expectedOpenYear,
            @Size(max = 255) String planSource) {
    }

    public record UpdateLineRequest(
            @Size(max = 20) String code,
            @Size(max = 100) String nameLine,
            @Pattern(regexp = COLOR_HEX, message = "colorHex phải có dạng #RRGGBB") String colorHex,
            String description,
            MetroLineStatus status,
            @Size(max = 10) String lineNumber,
            @Min(0) Integer displayOrder,
            @DecimalMin(value = "0.01") BigDecimal plannedLengthKm,
            @Min(1) Integer plannedStationCount,
            @Min(1990) @Max(2100) Integer expectedOpenYear,
            @Size(max = 255) String planSource) {
    }

    /** Đổi nhanh trạng thái tuyến, VD đưa tuyến quy hoạch vào khai thác. */
    public record UpdateLineStatusRequest(@NotNull MetroLineStatus status) {
    }

    public record LineResponse(
            Long id,
            String code,
            String nameLine,
            String colorHex,
            String description,
            MetroLineStatus status,
            /** true khi tuyến đang khai thác (ACTIVE): hiện trên bản đồ, tìm đường, bán vé. */
            boolean operating,
            String lineNumber,
            Integer displayOrder,
            BigDecimal plannedLengthKm,
            Integer plannedStationCount,
            Integer expectedOpenYear,
            LocalDate openedAt,
            String planSource,
            Instant createdAt,
            Instant updatedAt) {
        public static LineResponse of(MetroLine line) {
            return new LineResponse(
                    line.getId(),
                    line.getCode(),
                    line.getNameLine(),
                    line.getColorHex(),
                    line.getDescription(),
                    line.getStatus(),
                    line.isOperating(),
                    line.getLineNumber(),
                    line.getDisplayOrder(),
                    line.getPlannedLengthKm(),
                    line.getPlannedStationCount(),
                    line.getExpectedOpenYear(),
                    line.getOpenedAt(),
                    line.getPlanSource(),
                    line.getCreatedAt(),
                    line.getUpdatedAt());
        }
    }
}
