package com.metroticket_api.green;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

/** Ghi Hành trình xanh chỉ chạy sau khi lượt quẹt ra commit, và lỗi của nó không ảnh hưởng lượt quẹt. */
class TripCompletedListenerTest {

    private static final TripCompleted TRIP = new TripCompleted(UUID.randomUUID(), UUID.randomUUID(), null, Instant.EPOCH,
            null, Instant.EPOCH);

    @Configuration
    @EnableTransactionManagement
    static class Config {
        /** Không khai báo thành bean: Spring sẽ đòi tiêm các field @Autowired của service. */
        final GreenJourneyService green = mock(GreenJourneyService.class);

        @Bean
        TripCompletedListener listener(PlatformTransactionManager transactionManager) {
            return new TripCompletedListener(green, transactionManager);
        }

        @Bean
        PlatformTransactionManager transactionManager() {
            return new AbstractPlatformTransactionManager() {
                @Override protected Object doGetTransaction() { return new Object(); }
                @Override protected void doBegin(Object transaction, TransactionDefinition definition) { }
                @Override protected void doCommit(DefaultTransactionStatus status) { }
                @Override protected void doRollback(DefaultTransactionStatus status) { }
            };
        }
    }

    @Test
    void recordsAfterCommitAndSwallowsFailure() {
        try (var context = new AnnotationConfigApplicationContext(Config.class)) {
            GreenJourneyService green = context.getBean(Config.class).green;
            doThrow(new IllegalStateException("lỗi ghi chuyến")).when(green).recordTrip(any());
            TransactionTemplate gate = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));

            assertThatCode(() -> gate.executeWithoutResult(status -> {
                context.publishEvent(TRIP);
                verify(green, never()).recordTrip(any());
            })).doesNotThrowAnyException();

            verify(green).recordTrip(TRIP);
        }
    }

    @Test
    void rejectedGateTransactionRecordsNothing() {
        try (var context = new AnnotationConfigApplicationContext(Config.class)) {
            new TransactionTemplate(context.getBean(PlatformTransactionManager.class)).executeWithoutResult(status -> {
                context.publishEvent(TRIP);
                status.setRollbackOnly();
            });
            verify(context.getBean(Config.class).green, never()).recordTrip(any());
        }
    }
}
