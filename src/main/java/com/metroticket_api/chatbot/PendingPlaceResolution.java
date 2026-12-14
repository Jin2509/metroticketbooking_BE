package com.metroticket_api.chatbot;

import java.time.Instant;
import java.util.List;

import com.metroticket_api.external.facility.GeoapifyGeocodingClient.PlaceCandidate;

/**
 * Địa danh đang chờ người dùng chọn.
 *
 * @param originalQuestion câu hỏi gốc của người dùng, để trả lời tiếp sau khi chọn (ví dụ hỏi lộ trình)
 * @param query            chuỗi địa danh mơ hồ mà mô hình đã tra
 * @param confirmed        các địa danh đã được xác nhận trước đó trong cùng câu hỏi (câu có nhiều địa danh)
 */
record PendingPlaceResolution(List<PlaceCandidate> candidates, String originalQuestion, Instant expiresAt,
        String query, List<ConfirmedPlace> confirmed) {

    record ConfirmedPlace(String query, PlaceCandidate place) {
    }

    PendingPlaceResolution {
        candidates = List.copyOf(candidates);
        confirmed = confirmed == null ? List.of() : List.copyOf(confirmed);
    }

    PendingPlaceResolution(List<PlaceCandidate> candidates, String originalQuestion, Instant expiresAt) {
        this(candidates, originalQuestion, expiresAt, null, List.of());
    }
}
