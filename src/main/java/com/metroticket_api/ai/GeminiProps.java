package com.metroticket_api.ai;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Gemini API (Google AI Studio). Endpoint Interactions: POST {baseUrl}/interactions,
 * header {@code x-goog-api-key} + {@code Api-Revision}. Chưa có apiKey thì mọi hồ sơ chuyển thẳng sang duyệt tay.
 */
@ConfigurationProperties(prefix = "app.ai.gemini")
public record GeminiProps(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("") String apiKey,
        @DefaultValue("https://generativelanguage.googleapis.com/v1beta") String baseUrl,
        @DefaultValue("gemini-3.8-flash") String model,
        @DefaultValue("2026-05-20") String apiRevision,
        @DefaultValue("10s") Duration connectTimeout,
        /** Một lần đọc thẻ thường vài giây; 45s x 3 lần thử vẫn nằm trong app.student.ai-deadline. */
        @DefaultValue("45s") Duration readTimeout,
        /** Số lần gọi lại khi Gemini lỗi tạm thời (429/5xx/timeout) trước khi chuyển duyệt tay. */
        @DefaultValue("3") int maxAttempts,
        /** Thời gian chờ cơ sở; client nhân đôi khoảng chờ sau mỗi lần thử thất bại. */
        @DefaultValue("1s") Duration retryBackoff,
        /** Giới hạn tối đa cho mỗi khoảng chờ retry để giới hạn tổng thời gian phản hồi. */
        @DefaultValue("10s") Duration maxRetryDelay,
        @DefaultValue("1024") int maxOutputTokens) {

    public boolean configured() {
        return enabled && !apiKey.isBlank();
    }
}
