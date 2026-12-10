package com.metroticket_api.parking;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ParkingMonthlyPassRepository extends JpaRepository<ParkingMonthlyPass, UUID> {

    Optional<ParkingMonthlyPass> findByPassCode(String passCode);

    List<ParkingMonthlyPass> findByUserIdOrderByValidUntilDesc(UUID userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from ParkingMonthlyPass p where p.id = :id")
    Optional<ParkingMonthlyPass> findByIdForUpdate(@Param("id") UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from ParkingMonthlyPass p join fetch p.lot l join fetch l.station where p.qrToken = :token")
    Optional<ParkingMonthlyPass> findByQrTokenForUpdate(@Param("token") String token);

    /**
     * Giống đặt chỗ gửi xe: vé đang chờ thanh toán cũng giữ suất, để hai người không cùng trả tiền cho suất cuối
     * (người trả sau sẽ phải hoàn tiền).
     */
    @Query("select count(p) from ParkingMonthlyPass p where p.lot.id = :lotId and p.plateNumber = :plate "
            + "and p.status in (com.metroticket_api.parking.MonthlyPassStatus.ACTIVE, "
            + "com.metroticket_api.parking.MonthlyPassStatus.PENDING_PAYMENT) "
            + "and p.validUntil > :from and p.validFrom < :to")
    long countHoldingForPlate(@Param("lotId") Long lotId, @Param("plate") String plate, @Param("from") Instant from,
            @Param("to") Instant to);

    @Query("select count(p) from ParkingMonthlyPass p where p.lot.id = :lotId and p.vehicleType = :type "
            + "and p.status in (com.metroticket_api.parking.MonthlyPassStatus.ACTIVE, "
            + "com.metroticket_api.parking.MonthlyPassStatus.PENDING_PAYMENT) and p.validUntil > :now")
    long countHolding(@Param("lotId") Long lotId, @Param("type") VehicleType type, @Param("now") Instant now);

    @Query("select count(p) from ParkingMonthlyPass p where p.lot.id = :lotId and p.plateNumber = :plate "
            + "and p.status = com.metroticket_api.parking.MonthlyPassStatus.ACTIVE and p.validUntil > :from and p.validFrom < :to")
    long countOverlapping(@Param("lotId") Long lotId, @Param("plate") String plate, @Param("from") Instant from,
            @Param("to") Instant to);

    @Query("select count(p) from ParkingMonthlyPass p where p.lot.id = :lotId and p.vehicleType = :type "
            + "and p.status = com.metroticket_api.parking.MonthlyPassStatus.ACTIVE and p.validUntil > :now")
    long countActive(@Param("lotId") Long lotId, @Param("type") VehicleType type, @Param("now") Instant now);
}
