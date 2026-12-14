package com.metroticket_api.loyalty;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Cộng CPoint mua vé sau khi vé đã kích hoạt và commit, trong transaction riêng: lỗi tích điểm không được làm hỏng
 * thanh toán (nếu không, cổng thanh toán sẽ coi là lỗi và khách mất vé).
 */
@Component
class TicketPurchaseRewardedListener {

    private static final Logger log = LoggerFactory.getLogger(TicketPurchaseRewardedListener.class);

    private final LoyaltyService loyalty;
    private final TransactionTemplate newTransaction;

    TicketPurchaseRewardedListener(LoyaltyService loyalty, PlatformTransactionManager transactionManager) {
        this.loyalty = loyalty;
        this.newTransaction = new TransactionTemplate(transactionManager);
        this.newTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void on(TicketPurchaseRewarded event) {
        try {
            newTransaction.executeWithoutResult(status -> loyalty.earnForTicketPurchase(event.userId(), event.ticketId(),
                    event.points(), event.productName()));
        } catch (RuntimeException e) {
            log.warn("Không cộng được CPoint mua vé {} của {}: {}", event.ticketId(), event.userId(), e.toString());
        }
    }
}
