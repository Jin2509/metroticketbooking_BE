package com.metroticket_api.green;

import java.time.Instant;
import java.util.UUID;

import com.metroticket_api.metro.station.Station;

/** Khách vừa quẹt ra khỏi ga {@code exit}: ghi Hành trình xanh sau khi lượt quẹt đã commit. */
public record TripCompleted(UUID userId, UUID ticketId, Station entry, Instant entryAt, Station exit, Instant exitAt) {
}
