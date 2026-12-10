package com.metroticket_api.green;

import java.util.UUID;

/** Chuyến đi được tính điểm: ví CPoint cộng điểm sau khi lượt quẹt ra đã commit. */
public record TripRewarded(UUID userId, Long tripId, int points) {
}
