package com.metroticket_api.auth;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * Chống dò mật khẩu và mã OTP: sai quá app.auth.login-max-failures lần liên tiếp thì khoá theo
 * khoá đếm (email, hoặc mục đích:email với mã OTP) trong app.auth.login-lock-duration.
 * Đếm cả email không tồn tại để không lộ tài khoản.
 *
 * <p>Redis lỗi thì dùng bộ đếm dự phòng trong bộ nhớ của instance (không chia sẻ giữa các instance, nhưng vẫn
 * chặn được dò mật khẩu thay vì mở toang như trước).
 */
@Component
public class LoginAttemptLimiter {

    private static final Logger log = LoggerFactory.getLogger(LoginAttemptLimiter.class);
    private static final String PREFIX = "auth:login-failures:";
    /** Giới hạn số khoá trong bộ đếm dự phòng để không bị đầy bộ nhớ khi bị dò hàng loạt. */
    static final int MAX_LOCAL_KEYS = 50_000;
    /** INCR và PEXPIRE trong một lệnh atomic: không còn khoá đếm "bất tử" nếu lỗi giữa hai lệnh. */
    private static final RedisScript<Long> INCREMENT = new DefaultRedisScript<>(
            "local n = redis.call('INCR', KEYS[1]) redis.call('PEXPIRE', KEYS[1], ARGV[1]) return n", Long.class);

    private record LocalCounter(int count, Instant expiresAt) {
    }

    private final StringRedisTemplate redis;
    private final int maxFailures;
    private final Duration lockDuration;
    private final Clock clock;
    private final Map<String, LocalCounter> local = new ConcurrentHashMap<>();

    @Autowired
    public LoginAttemptLimiter(StringRedisTemplate redis,
            @Value("${app.auth.login-max-failures}") int maxFailures,
            @Value("${app.auth.login-lock-duration}") Duration lockDuration) {
        this(redis, maxFailures, lockDuration, Clock.systemUTC());
    }

    LoginAttemptLimiter(StringRedisTemplate redis, int maxFailures, Duration lockDuration, Clock clock) {
        this.redis = redis;
        this.maxFailures = maxFailures;
        this.lockDuration = lockDuration;
        this.clock = clock;
    }

    public void ensureNotLocked(String key) {
        long failures;
        try {
            String count = redis.opsForValue().get(PREFIX + key);
            failures = count == null ? 0 : Long.parseLong(count);
        } catch (DataAccessException e) {
            log.warn("Không đọc được bộ đếm đăng nhập trong Redis, dùng bộ đếm dự phòng: {}", e.getMessage());
            failures = 0;
        }
        failures = Math.max(failures, localCount(key));
        if (failures >= maxFailures) {
            throw new AuthException(HttpStatus.TOO_MANY_REQUESTS,
                    "Nhập sai quá nhiều lần, vui lòng thử lại sau " + lockDuration.toMinutes() + " phút");
        }
    }

    public void recordFailure(String key) {
        try {
            redis.execute(INCREMENT, List.of(PREFIX + key), String.valueOf(lockDuration.toMillis()));
        } catch (DataAccessException e) {
            log.warn("Không ghi được bộ đếm đăng nhập vào Redis, dùng bộ đếm dự phòng: {}", e.getMessage());
            recordLocal(key);
        }
    }

    public void reset(String key) {
        local.remove(key);
        try {
            redis.delete(PREFIX + key);
        } catch (DataAccessException e) {
            log.warn("Không xoá được bộ đếm đăng nhập trong Redis: {}", e.getMessage());
        }
    }

    int localCount(String key) {
        LocalCounter counter = local.get(key);
        if (counter == null) {
            return 0;
        }
        if (!clock.instant().isBefore(counter.expiresAt())) {
            local.remove(key, counter);
            return 0;
        }
        return counter.count();
    }

    private void recordLocal(String key) {
        Instant now = clock.instant();
        if (local.size() >= MAX_LOCAL_KEYS) {
            local.values().removeIf(c -> !now.isBefore(c.expiresAt()));
        }
        if (local.size() >= MAX_LOCAL_KEYS && !local.containsKey(key)) {
            return; // quá tải: bỏ qua khoá mới, vẫn giữ các khoá đang đếm
        }
        local.compute(key, (k, c) -> c == null || !now.isBefore(c.expiresAt())
                ? new LocalCounter(1, now.plus(lockDuration))
                : new LocalCounter(c.count() + 1, now.plus(lockDuration)));
    }
}
