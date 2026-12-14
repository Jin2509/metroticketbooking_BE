package com.metroticket_api.metro;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import com.metroticket_api.TestcontainersConfiguration;
import com.metroticket_api.security.RoleAuthoritiesConverter;
import com.metroticket_api.security.TokenService;

/** Kiểm tra qua HTTP: API công khai không cần token, các thao tác ghi bị chặn đúng quyền, lỗi nghiệp vụ trả đúng mã. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class MetroApiHttpTest {

    @Autowired
    MockMvc mvc;

    @Autowired
    RoleAuthoritiesConverter converter;

    @Autowired
    JdbcTemplate jdbc;

    private RequestPostProcessor as(String... roles) {
        return jwt()
                .jwt(j -> j.subject(UUID.randomUUID().toString()).claim(TokenService.ROLES_CLAIM, List.of(roles)))
                .authorities(converter);
    }

    @Test
    void publicEndpointsNeedNoToken() throws Exception {
        mvc.perform(get("/api/v1/public/map/network"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[?(@.code=='BTS-01')].stationCount").value(14));
        mvc.perform(get("/api/v1/public/ticket-products")).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.code=='DAY_1')].priceVnd").value(40000));
        mvc.perform(get("/api/v1/public/parking-lots")).andExpect(status().isOk());
        // token hết hạn/không hợp lệ gửi kèm không làm hỏng API công khai
        mvc.perform(get("/api/v1/public/ticket-products").header("Authorization", "Bearer invalid.token"))
                .andExpect(status().isOk());
        // báo giá vé lượt theo quãng đường (bậc đầu tiên)
        mvc.perform(get("/api/v1/public/fares/quote").param("fromStationId", "1").param("toStationId", "2"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.priceVnd").value(7000));
    }

    @Test
    void routeBetweenUnknownStationsIs404AndSameStationIs400() throws Exception {
        mvc.perform(get("/api/v1/public/map/route").param("fromStationId", "999999").param("toStationId", "999998"))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/public/map/route").param("fromStationId", "1").param("toStationId", "1"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void writeEndpointsRequirePermissions() throws Exception {
        String train = "{\"code\":\"TR-HTTP\",\"capacity\":400}";
        mvc.perform(post("/api/v1/trains").contentType(MediaType.APPLICATION_JSON).content(train))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/trains").with(as("PASSENGER")).contentType(MediaType.APPLICATION_JSON).content(train))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/trains").with(as("MANAGER")).contentType(MediaType.APPLICATION_JSON).content(train))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/trains").with(as("ADMIN")).contentType(MediaType.APPLICATION_JSON).content(train))
                .andExpect(status().isCreated());
        mvc.perform(post("/api/v1/trains").with(as("ADMIN")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"TR-BAD\",\"capacity\":-1}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/operation-configs/1/approve").with(as("STAFF"))).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/gates/validate").with(as("PASSENGER")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"qrToken\":\"x\",\"stationId\":1,\"direction\":\"ENTRY\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/parking/check-in").with(as("PASSENGER")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lotId\":1,\"vehicleType\":\"BICYCLE\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void staffNotAssignedToStationCannotValidate() throws Exception {
        mvc.perform(post("/api/v1/gates/validate").with(as("STAFF")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"qrToken\":\"x\",\"stationId\":1,\"direction\":\"ENTRY\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void internalOperationConfigsAreHiddenFromPassengers() throws Exception {
        // Sao bản ACTIVE của seed thành một bản nháp (version kế tiếp) để kiểm tra phạm vi xem
        Long draftId = jdbc.queryForObject("""
                INSERT INTO operation_config (line_id, version, number_of_trains, headway_minutes, running_time_minutes,
                    turnaround_time_minutes, start_time, end_time, effective_from, effective_to, status)
                SELECT oc.line_id, (SELECT max(o2.version) + 1 FROM operation_config o2 WHERE o2.line_id = oc.line_id),
                    oc.number_of_trains, oc.headway_minutes, oc.running_time_minutes, oc.turnaround_time_minutes,
                    oc.start_time, oc.end_time, oc.effective_from, oc.effective_to, 'DRAFT'
                FROM operation_config oc WHERE oc.status = 'ACTIVE' ORDER BY oc.id LIMIT 1
                RETURNING id""", Long.class);
        try {
            mvc.perform(get("/api/v1/operation-configs/" + draftId).with(as("PASSENGER")))
                    .andExpect(status().isNotFound());
            mvc.perform(get("/api/v1/operation-configs/" + draftId).with(as("MANAGER")))
                    .andExpect(status().isOk());
            mvc.perform(get("/api/v1/operation-configs").with(as("PASSENGER")))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$[?(@.status == 'ACTIVE')]").isNotEmpty())
                    .andExpect(jsonPath("$[?(@.status != 'ACTIVE')]").isEmpty());
            mvc.perform(get("/api/v1/operation-configs").param("status", "DRAFT").with(as("PASSENGER")))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$").isEmpty());
            mvc.perform(get("/api/v1/operation-configs").param("status", "DRAFT").with(as("ADMIN")))
                    .andExpect(jsonPath("$[?(@.id == " + draftId + ")]").isNotEmpty());
        } finally {
            jdbc.update("DELETE FROM operation_config WHERE id = ?", draftId);
        }
    }

    @Test
    void lineInUseCannotBeDeletedButEmptyLineCan() throws Exception {
        String lineId = idOf(mvc.perform(post("/api/v1/lines").with(as("ADMIN")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"DEL-01\",\"nameLine\":\"Tuyến xoá thử\",\"status\":\"UNDER_CONSTRUCTION\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
        String trainId = idOf(mvc.perform(post("/api/v1/trains").with(as("ADMIN")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"TR-DEL-01\",\"capacity\":300,\"lineId\":" + lineId + "}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());

        // Còn tàu thuộc tuyến: không xoá được (DB sẽ âm thầm gỡ tuyến khỏi tàu nếu cho xoá)
        mvc.perform(delete("/api/v1/lines/" + lineId).with(as("ADMIN")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("1 tàu")));

        mvc.perform(delete("/api/v1/trains/" + trainId).with(as("ADMIN"))).andExpect(status().is2xxSuccessful());
        mvc.perform(delete("/api/v1/lines/" + lineId).with(as("ADMIN"))).andExpect(status().is2xxSuccessful());
    }

    @Test
    void actuatorMetricsRequireSystemAdmin() throws Exception {
        mvc.perform(get("/actuator/metrics").with(as("PASSENGER"))).andExpect(status().isForbidden());
        mvc.perform(get("/actuator/metrics").with(as("ADMIN"))).andExpect(status().isOk());
    }

    private static String idOf(String json) {
        return json.replaceAll("(?s).*?\"id\":(\\d+).*", "$1");
    }

    @Test
    void invalidTrainTransitionIsConflict() throws Exception {
        // TR-006 seed ở trạng thái MAINTENANCE → không thể IN_OPERATION trực tiếp
        String id = mvc.perform(get("/api/v1/trains").param("q", "TR-006").with(as("ADMIN")))
                .andReturn().getResponse().getContentAsString().replaceAll("(?s).*?\"id\":(\\d+).*", "$1");
        mvc.perform(patch("/api/v1/trains/" + id + "/status").with(as("ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON).content("\"IN_OPERATION\""))
                .andExpect(status().isConflict());
    }
}
