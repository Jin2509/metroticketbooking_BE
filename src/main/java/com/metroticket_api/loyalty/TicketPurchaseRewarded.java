package com.metroticket_api.loyalty;

import java.util.UUID;

/** Vé vừa được kích hoạt sau khi thanh toán, phát trong transaction mua/thanh toán để cộng CPoint sau khi commit. */
public record TicketPurchaseRewarded(UUID userId, UUID ticketId, int points, String productName) {
}
