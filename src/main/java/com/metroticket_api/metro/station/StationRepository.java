package com.metroticket_api.metro.station;

import java.util.List;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.metroticket_api.metro.common.StationStatus;

public interface StationRepository extends JpaRepository<Station, Long> {

    boolean existsByCode(String code);

    List<Station> findByStatus(StationStatus status);

    /** Ga ACTIVE nằm trên ít nhất một tuyến đang khai thác: ga chỉ thuộc tuyến quy hoạch thì khách chưa đi được. */
    @Query("""
            select s from Station s
            where s.status = com.metroticket_api.metro.common.StationStatus.ACTIVE
              and exists (select 1 from LineStation ls
                          where ls.station = s and ls.line.status = com.metroticket_api.metro.common.MetroLineStatus.ACTIVE)
            """)
    List<Station> findServedStations();

    Page<Station> findAllByStatus(StationStatus status, Pageable pageable);

    @Query("select s from Station s where lower(s.nameStation) like lower(concat('%', :q, '%'))")
    Page<Station> searchByName(String q, Pageable pageable);

    @Query("select s from Station s where lower(s.nameStation) like lower(concat('%', :q, '%')) and s.status = :status")
    Page<Station> searchByNameAndStatus(String q, StationStatus status, Pageable pageable);

    /** Số bản ghi đang tham chiếu tới ga, dùng để chặn xoá ga đã phát sinh dữ liệu. */
    @Query(value = """
            select
              (select count(*) from ticket t where t.origin_station_id = :id
                  or t.destination_station_id = :id or t.last_entry_station_id = :id) as tickets,
              (select count(*) from ticket_validation v where v.station_id = :id) as validations,
              (select count(*) from green_trip g where g.entry_station_id = :id or g.exit_station_id = :id) as trips,
              (select count(*) from parking_lot p where p.station_id = :id) as lots,
              (select count(*) from incident i where i.station_id = :id) as incidents,
              (select count(*) from announcement a where a.station_id = :id) as announcements,
              (select count(*) from staff_station s where s.station_id = :id and s.status = 'ACTIVE') as staff
            """, nativeQuery = true)
    StationUsage usageOf(@Param("id") Long id);

    interface StationUsage {
        long getTickets();

        long getValidations();

        long getTrips();

        long getLots();

        long getIncidents();

        long getAnnouncements();

        long getStaff();
    }
}
