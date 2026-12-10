package com.metroticket_api.loyalty;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

import com.metroticket_api.green.TripRewarded;

/** Cộng CPoint cho chuyến xanh trong transaction riêng: lỗi tích điểm không làm hỏng lượt quẹt ra. */
@Component
class TripRewardedListener {

    private static final Logger log = LoggerFactory.getLogger(TripRewardedListener.class);

    private final LoyaltyService loyalty;
    private final TransactionTemplate newTransaction;

    TripRewardedListener(LoyaltyService loyalty, PlatformTransactionManager transactionManager) {
        this.loyalty = loyalty;
        this.newTransaction = new TransactionTemplate(transactionManager);
        this.newTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void on(TripRewarded event) {
        try {
            newTransaction.executeWithoutResult(
                    status -> loyalty.earnForTrip(event.userId(), event.tripId(), event.points()));
        } catch (RuntimeException e) {
            log.warn("Không tích được CPoint cho chuyến {} của {}: {}", event.tripId(), event.userId(), e.toString());
        }
    }
}
