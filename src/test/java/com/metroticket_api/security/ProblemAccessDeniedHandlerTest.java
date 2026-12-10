package com.metroticket_api.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.access.AccessDeniedException;

class ProblemAccessDeniedHandlerTest {

    private final ProblemAccessDeniedHandler handler = new ProblemAccessDeniedHandler();

    @Test
    void writesProblemDetailWithCustomMessageEscaped() throws Exception {
        var request = new MockHttpServletRequest("GET", "/api/v1/stations/1/staff");
        var response = new MockHttpServletResponse();

        handler.handle(request, response, new AccessDeniedException("Bạn không được phân công \"ga\" này"));

        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentType()).startsWith("application/problem+json");
        assertThat(response.getHeader("WWW-Authenticate")).startsWith("Bearer");
        assertThat(response.getContentAsString())
                .contains("\"status\":403")
                .contains("\"detail\":\"Bạn không được phân công \\\"ga\\\" này\"")
                .contains("\"instance\":\"/api/v1/stations/1/staff\"");
    }

    @Test
    void springDefaultMessageBecomesVietnamese() {
        assertThat(ProblemAccessDeniedHandler.detail(new AccessDeniedException("Access Denied")))
                .isEqualTo(ProblemAccessDeniedHandler.DEFAULT_DETAIL);
        assertThat(ProblemAccessDeniedHandler.detail(new AccessDeniedException(null)))
                .isEqualTo(ProblemAccessDeniedHandler.DEFAULT_DETAIL);
    }
}
