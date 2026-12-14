package com.metroticket_api.security;

import static org.hamcrest.Matchers.startsWith;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import com.metroticket_api.TestcontainersConfiguration;
import com.metroticket_api.user.User;
import com.metroticket_api.user.UserRepository;
import com.metroticket_api.user.UserStatus;

/**
 * Quyền và mã trạng thái ở lớp HTTP cho giao dịch/đối soát, báo cáo và CPoint.
 * Service đã có test riêng; ở đây chỉ kiểm tra @PreAuthorize và body 403.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class FinanceEndpointsRbacHttpTest {

    @Autowired MockMvc mvc;
    @Autowired RoleAuthoritiesConverter converter;
    @Autowired UserRepository users;

    private static final String TODAY = LocalDate.now().toString();

    private RequestPostProcessor as(String... roles) {
        UUID id = users.save(new User("f" + UUID.randomUUID() + "@test.vn", "{noop}x", "Test", UserStatus.ACTIVE,
                Instant.now())).getId();
        return jwt().jwt(j -> j.subject(id.toString()).claim(TokenService.ROLES_CLAIM, List.of(roles)))
                .authorities(converter);
    }

    @Test
    void transactionsAndReconciliationNeedPaymentManage() throws Exception {
        mvc.perform(get("/api/v1/me/transactions").with(as("PASSENGER"))).andExpect(status().isOk());
        mvc.perform(get("/api/v1/me/transactions")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/me/transactions").param("from", "2026-11-02").param("to", "2026-11-01")
                .with(as("PASSENGER"))).andExpect(status().isBadRequest());

        mvc.perform(get("/api/v1/admin/transactions").with(as("PASSENGER")))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.detail").value(ProblemAccessDeniedHandler.DEFAULT_DETAIL))
                .andExpect(jsonPath("$.instance").value("/api/v1/admin/transactions"))
                .andExpect(header().string("WWW-Authenticate", startsWith("Bearer")));
        mvc.perform(get("/api/v1/admin/transactions").with(as("ACCOUNTANT"))).andExpect(status().isOk());

        String window = "{\"from\":\"" + Instant.now().minusSeconds(120) + "\",\"to\":\"" + Instant.now() + "\"}";
        mvc.perform(post("/api/v1/admin/reconciliations").with(as("STAFF"))
                .contentType(MediaType.APPLICATION_JSON).content(window)).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/admin/reconciliations").with(as("ACCOUNTANT"))
                .contentType(MediaType.APPLICATION_JSON).content(window)).andExpect(status().isOk());
        mvc.perform(post("/api/v1/admin/reconciliations").with(as("ACCOUNTANT"))
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isBadRequest());

        mvc.perform(put("/api/v1/admin/sepay-transactions/1/note").with(as("MANAGER"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"note\":\"x\"}")).andExpect(status().isForbidden());
    }

    @Test
    void reportsFollowTheRbacMatrix() throws Exception {
        String revenue = "/api/v1/reports/revenue?from=" + TODAY + "&to=" + TODAY;
        String traffic = "/api/v1/reports/traffic?from=" + TODAY + "&to=" + TODAY;

        mvc.perform(get(revenue).with(as("PASSENGER"))).andExpect(status().isForbidden());
        mvc.perform(get(revenue).with(as("ACCOUNTANT"))).andExpect(status().isOk());
        mvc.perform(get(revenue).with(as("MANAGER"))).andExpect(status().isOk());

        // Kế toán xem doanh thu nhưng không xem lưu lượng; Manager xem và xuất được cả hai
        mvc.perform(get(traffic).with(as("ACCOUNTANT"))).andExpect(status().isForbidden());
        mvc.perform(get(traffic).with(as("MANAGER"))).andExpect(status().isOk());
        mvc.perform(get(traffic).with(as("ADMIN"))).andExpect(status().isOk());

        mvc.perform(get("/api/v1/reports/traffic/export?from=" + TODAY + "&to=" + TODAY + "&format=xlsx")
                .with(as("MANAGER")))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition", startsWith("attachment")));
        mvc.perform(get("/api/v1/reports/traffic/export?from=" + TODAY + "&to=" + TODAY + "&format=xlsx")
                .with(as("ACCOUNTANT"))).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/reports/revenue/export?from=" + TODAY + "&to=" + TODAY + "&format=csv")
                .with(as("ACCOUNTANT"))).andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/reports/revenue").with(as("ACCOUNTANT"))).andExpect(status().isBadRequest());
    }

    @Test
    void loyaltyIsPersonalAndTiersNeedSystemParamManage() throws Exception {
        mvc.perform(get("/api/v1/me/loyalty")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/me/loyalty").with(as("PASSENGER"))).andExpect(status().isOk());
        mvc.perform(get("/api/v1/me/loyalty/transactions").with(as("PASSENGER"))).andExpect(status().isOk());

        mvc.perform(get("/api/v1/admin/membership-tiers").with(as("PASSENGER"))).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/admin/membership-tiers").with(as("ADMIN"))).andExpect(status().isOk());
        mvc.perform(put("/api/v1/admin/membership-tiers/SILVER").with(as("MANAGER"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Bạc\",\"minPoints\":100}"))
                .andExpect(status().isForbidden());
    }
}
