package com.metroticket_api.external.bus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestTemplate;

class BusScheduleClientTest {

    private static final String BASE = "https://bus.example";

    @Test
    void picksTheTimetableForTheServiceDayAndParsesFares() {
        RestTemplate rest = mock(RestTemplate.class);
        when(rest.getForObject(eq(BASE + "/businfo/getroutebyid/8"), eq(Object.class))).thenReturn(Map.of(
                "RouteNo", "08", "RouteName", "Bến xe Quận 8 - ĐH Quốc gia¿", "Distance", 34500.0,
                "Headway", "4 - 12", "OperationTime", "04:30 - 22:00", "TimeOfTrip", "95", "TotalTrip", "336 [TPD]",
                "Tickets", "<br/>&nbsp&nbsp- Vé lượt: 7,000 VNĐ<br/>&nbsp&nbsp- Vé lượt HSSV: 3,000 VNĐ",
                "Orgs", "HTX Quyết Thắng<br/>", "OutBoundDescription", "Đường A - Đường B¿"));
        when(rest.getForObject(eq(BASE + "/businfo/gettimetablebyroute/8"), eq(Object.class))).thenReturn(List.of(
                table(1, 49, true, "T2, T3, T4, T5, T6"),
                table(2, 50, true, "T2, T3, T4, T5, T6"),
                table(1, 51, false, "T7, CN"),
                table(2, 52, false, "T7, CN")));
        when(rest.getForObject(eq(BASE + "/businfo/gettripsbytimetable/8/51"), eq(Object.class))).thenReturn(List.of(
                Map.of("StartTime", "05:10", "EndTime", "06:45"),
                Map.of("StartTime", "04:30", "EndTime", "06:05")));
        when(rest.getForObject(eq(BASE + "/businfo/gettripsbytimetable/8/52"), eq(Object.class)))
                .thenReturn(List.of(Map.of("StartTime", "04:30", "EndTime", "06:05")));

        BusScheduleDto s = new BusScheduleClient(rest, BASE + "/").getSchedule("8", "CN");

        assertThat(s.name()).isEqualTo("Bến xe Quận 8 - ĐH Quốc gia");
        assertThat(s.distanceKm()).isEqualTo(34.5);
        assertThat(s.tripsPerDay()).isEqualTo(336);
        assertThat(s.operator()).isEqualTo("HTX Quyết Thắng");
        assertThat(s.fares()).containsExactly("Vé lượt: 7,000 VNĐ", "Vé lượt HSSV: 3,000 VNĐ");
        assertThat(s.directions()).hasSize(2);
        BusScheduleDto.Direction go = s.directions().get(0);
        assertThat(go.outbound()).isTrue();
        assertThat(go.applyDates()).isEqualTo("T7, CN");
        assertThat(go.path()).isEqualTo("Đường A - Đường B");
        assertThat(go.trips()).extracting(BusScheduleDto.Trip::start).containsExactly("04:30", "05:10");
    }

    private static Map<String, Object> table(int variant, int id, boolean current, String days) {
        return Map.of("RouteVarId", variant, "TimeTableId", id, "IsCurrent", current, "ApplyDates", days,
                "StartStop", "A", "EndStop", "B", "OperationTime", "04:30 - 22:00", "Headway", "5 - 10",
                "RunningTime", "95");
    }
}
