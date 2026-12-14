package com.metroticket_api.auth;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

class LoginAttemptLimiterTest {

    @Test
    @SuppressWarnings("unchecked")
    void redisDownStillLocksAfterTooManyFailures() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        when(ops.get(anyString())).thenThrow(new QueryTimeoutException("down"));
        when(redis.execute(any(RedisScript.class), anyList(), any(Object[].class)))
                .thenThrow(new QueryTimeoutException("down"));
        Clock clock = Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC);
        LoginAttemptLimiter limiter = new LoginAttemptLimiter(redis, 3, Duration.ofMinutes(15), clock);

        for (int i = 0; i < 3; i++) {
            limiter.ensureNotLocked("a@x.vn");
            limiter.recordFailure("a@x.vn");
        }
        assertThatThrownBy(() -> limiter.ensureNotLocked("a@x.vn")).isInstanceOf(AuthException.class);
        assertThatCode(() -> limiter.ensureNotLocked("b@x.vn")).doesNotThrowAnyException();

        limiter.reset("a@x.vn");
        assertThatCode(() -> limiter.ensureNotLocked("a@x.vn")).doesNotThrowAnyException();
    }
}
