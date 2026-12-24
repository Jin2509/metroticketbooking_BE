package com.metroticket_api.external.facility;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class PlaceSearchLimiterTest {

    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final PlaceSearchLimiter limiter = new PlaceSearchLimiter(redis, 2);

    @Test
    void blocksAfterTheLimit() {
        when(redis.execute(any(RedisScript.class), anyList(), any())).thenReturn(1L, 2L, 3L);
        UUID user = UUID.randomUUID();
        limiter.acquire(user);
        limiter.acquire(user);
        assertThatThrownBy(() -> limiter.acquire(user)).isInstanceOfSatisfying(ResponseStatusException.class,
                e -> org.assertj.core.api.Assertions.assertThat(e.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS));
    }

    @Test
    void redisFailureDoesNotBlockSearch() {
        when(redis.execute(any(RedisScript.class), anyList(), any())).thenThrow(new RedisConnectionFailureException("down"));
        assertThatCode(() -> limiter.acquire(UUID.randomUUID())).doesNotThrowAnyException();
    }
}
