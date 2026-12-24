package com.metroticket_api.green;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

/** Ghi Hành trình xanh trong transaction riêng: lỗi ở đây không huỷ lượt quẹt ra của khách. */
@Component
class TripCompletedListener {

    private static final Logger log = LoggerFactory.getLogger(TripCompletedListener.class);

    private final GreenJourneyService green;
    private final TransactionTemplate newTransaction;

    TripCompletedListener(GreenJourneyService green, PlatformTransactionManager transactionManager) {
        this.green = green;
        this.newTransaction = new TransactionTemplate(transactionManager);
        this.newTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void on(TripCompleted trip) {
        try {
            newTransaction.executeWithoutResult(status -> green.recordTrip(trip));
        } catch (RuntimeException e) {
            log.warn("Không ghi được Hành trình xanh cho vé {}: {}", trip.ticketId(), e.toString());
        }
    }
}
