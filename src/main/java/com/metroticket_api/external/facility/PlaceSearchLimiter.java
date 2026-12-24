package com.metroticket_api.external.facility;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/** Giới hạn số lần tìm địa điểm mỗi phút của một tài khoản: mỗi lần tìm tốn một lượt gọi Geoapify. */
@Component
public class PlaceSearchLimiter {

    private static final Logger log = LoggerFactory.getLogger(PlaceSearchLimiter.class);
    private static final String PREFIX = "places:search:";
    private static final Duration WINDOW = Duration.ofMinutes(1);
    /** Cửa sổ cố định tính từ lần gọi đầu; INCR và PEXPIRE trong một lệnh atomic. */
    private static final RedisScript<Long> INCREMENT = new DefaultRedisScript<>(
            "local n = redis.call('INCR', KEYS[1]) if n == 1 then redis.call('PEXPIRE', KEYS[1], ARGV[1]) end return n",
            Long.class);

    private final StringRedisTemplate redis;
    private final int maxPerMinute;

    public PlaceSearchLimiter(StringRedisTemplate redis,
            @Value("${app.external.places.max-requests-per-minute:30}") int maxPerMinute) {
        this.redis = redis;
        this.maxPerMinute = maxPerMinute;
    }

    public void acquire(UUID userId) {
        Long count;
        try {
            count = redis.execute(INCREMENT, List.of(PREFIX + userId), String.valueOf(WINDOW.toMillis()));
        } catch (DataAccessException e) {
            // Redis lỗi thì vẫn cho tìm: mất giới hạn tạm thời đỡ hơn chặn mọi khách
            log.warn("Không đếm được số lần tìm địa điểm: {}", e.getMessage());
            return;
        }
        if (count != null && count > maxPerMinute) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Bạn tìm quá nhanh, vui lòng thử lại sau ít phút");
        }
    }
}
