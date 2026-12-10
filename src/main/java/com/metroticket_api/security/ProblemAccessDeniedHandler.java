package com.metroticket_api.security;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.oauth2.server.resource.web.access.BearerTokenAccessDeniedHandler;
import org.springframework.security.web.access.AccessDeniedHandler;

/**
 * 403 trả body ProblemDetail giống các lỗi khác để client hiện được lý do.
 * Vẫn giữ header WWW-Authenticate của {@link BearerTokenAccessDeniedHandler}.
 */
class ProblemAccessDeniedHandler implements AccessDeniedHandler {

    static final String DEFAULT_DETAIL = "Bạn không có quyền thực hiện thao tác này";

    private final AccessDeniedHandler bearer = new BearerTokenAccessDeniedHandler();

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response, AccessDeniedException ex)
            throws IOException, ServletException {
        bearer.handle(request, response, ex);
        if (response.isCommitted()) {
            return;
        }
        response.setStatus(HttpStatus.FORBIDDEN.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        String body = "{\"type\":\"about:blank\",\"title\":\"Forbidden\",\"status\":403,\"detail\":\""
                + json(detail(ex)) + "\",\"instance\":\"" + json(request.getRequestURI()) + "\"}";
        response.getWriter().write(body);
    }

    /** Thông báo mặc định của Spring ("Access Denied") đổi sang tiếng Việt; thông báo tự đặt thì giữ nguyên. */
    static String detail(AccessDeniedException ex) {
        String message = ex.getMessage();
        if (message == null || message.isBlank() || message.startsWith("Access ")) {
            return DEFAULT_DETAIL;
        }
        return message;
    }

    private static String json(String value) {
        StringBuilder out = new StringBuilder(value.length() + 8);
        for (char c : value.toCharArray()) {
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.toString();
    }
}
