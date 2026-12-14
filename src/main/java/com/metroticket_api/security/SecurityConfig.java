package com.metroticket_api.security;

import java.util.List;

import jakarta.servlet.DispatcherType;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import com.metroticket_api.rbac.PermissionCodes;

/**
 * Phân quyền RBAC 2 lớp:
 *  1. Theo URL (ở đây): chỉ phân biệt công khai / cần đăng nhập.
 *  2. Theo method (@PreAuthorize("hasAuthority('QUYEN')")): kiểm tra quyền cụ thể.
 * Không kiểm tra theo tên vai trò, nên admin tạo vai trò mới và gán quyền là dùng được ngay.
 */
@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    static final String AUTH_PATH = "/api/auth/";
    static final String PUBLIC_PATH = "/api/v1/public/";
    static final String SEPAY_WEBHOOK_PATH = "/api/v1/payments/sepay/webhook";
    static final String VNPAY_IPN_PATH = "/api/v1/payments/vnpay/ipn";
    static final String VNPAY_RETURN_PATH = "/api/v1/payments/vnpay/return";

    @Bean
    public SecurityFilterChain apiSecurity(HttpSecurity http, RoleAuthoritiesConverter authoritiesConverter)
            throws Exception {
        JwtAuthenticationConverter jwtConverter = new JwtAuthenticationConverter();
        jwtConverter.setJwtGrantedAuthoritiesConverter(authoritiesConverter);

        http
            // API stateless dùng Bearer token, không dùng cookie session → không cần CSRF
            .csrf(AbstractHttpConfigurer::disable)
            .cors(Customizer.withDefaults())
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(auth -> auth
                // Trang lỗi nội bộ của Tomcat: nếu chặn, mọi lỗi đi qua /error sẽ biến thành 401/403
                .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                .requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
                // Số liệu nội bộ (JVM, connection pool, URI endpoint): chỉ người quản trị hệ thống
                .requestMatchers("/actuator/metrics", "/actuator/metrics/**").hasAuthority(PermissionCodes.SYSTEM_PARAM_MANAGE)
                .requestMatchers("/swagger-ui.html", "/swagger-ui/**", "/v3/api-docs/**", "/webjars/**").permitAll()
                .requestMatchers("/ws/lines/**").permitAll()
                // Bản đồ, tìm đường, giờ tàu, giá vé, loại vé, bãi xe: tra cứu công khai (chỉ GET)
                .requestMatchers(HttpMethod.GET, "/api/v1/public/**").permitAll()
                .requestMatchers(HttpMethod.POST, AUTH_PATH + "**").permitAll()
                // SePay gọi webhook không có JWT; xác thực bằng API key/HMAC trong SepayWebhookController
                .requestMatchers(HttpMethod.POST, SEPAY_WEBHOOK_PATH).permitAll()
                // VNPay gọi IPN và chuyển trình duyệt khách về trang return: không có JWT, xác thực bằng chữ ký vnp_SecureHash
                .requestMatchers(HttpMethod.GET, VNPAY_IPN_PATH, VNPAY_RETURN_PATH).permitAll()
                .requestMatchers(HttpMethod.GET, "/api/content/banners", "/api/content/banners/*/image",
                        "/api/v1/announcements/*/image").permitAll()
                .requestMatchers("/api/**").authenticated()
                .anyRequest().denyAll())
            .oauth2ResourceServer(o -> o
                .bearerTokenResolver(bearerTokenResolver())
                .jwt(jwt -> jwt.jwtAuthenticationConverter(jwtConverter)))
            // 401 khi thiếu/sai token, 403 khi đủ token nhưng thiếu quyền
            .exceptionHandling(e -> e
                .authenticationEntryPoint(new BearerTokenAuthenticationEntryPoint())
                .accessDeniedHandler(new ProblemAccessDeniedHandler()));
        return http.build();
    }

    /**
     * Không đọc Bearer token ở /api/auth/** (các API công khai): nếu không, client gửi kèm
     * access token đã hết hạn khi login/refresh/logout sẽ bị 401 oan.
     * Logout tự đọc header Authorization để thu hồi access token (xem AuthController).
     * Tương tự với GET /api/v1/public/** (bản đồ, giá vé...).
     */
    private static BearerTokenResolver bearerTokenResolver() {
        DefaultBearerTokenResolver delegate = new DefaultBearerTokenResolver();
        return request -> {
            String uri = request.getRequestURI();
            String context = request.getContextPath();
            boolean publicGet = "GET".equalsIgnoreCase(request.getMethod()) && uri.startsWith(context + PUBLIC_PATH);
            // Header Authorization của webhook là "Apikey ...", không phải Bearer JWT
            boolean webhook = uri.equals(context + SEPAY_WEBHOOK_PATH) || uri.equals(context + VNPAY_IPN_PATH)
                    || uri.equals(context + VNPAY_RETURN_PATH);
            return uri.startsWith(context + AUTH_PATH) || publicGet || webhook ? null : delegate.resolve(request);
        };
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource(
            @Value("${app.cors.allowed-origins:http://localhost:3000}") List<String> allowedOrigins) {
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOrigins(allowedOrigins);
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("Authorization", "Content-Type"));
        config.setExposedHeaders(List.of("Retry-After"));
        config.setMaxAge(3600L);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", config);
        return source;
    }

    /** Mặc định băm bằng BCrypt, mật khẩu lưu dạng "{bcrypt}$2a$10$...". */
    @Bean
    public PasswordEncoder passwordEncoder() {
        return PasswordEncoderFactories.createDelegatingPasswordEncoder();
    }
}
