
package com.ncepu.rag.config;

import com.ncepu.rag.security.JwtAuthFilter;
import com.ncepu.rag.security.JwtService;
import com.ncepu.rag.security.RestAccessDeniedHandler;
import com.ncepu.rag.security.RestAuthEntryPoint;

import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;

import jakarta.servlet.DispatcherType;

import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.ObjectPostProcessor;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.header.HeaderWriterFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.Arrays;
import java.util.List;

/**
 * P08 无状态 JWT + 最小 RBAC 配置。
 */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity
@ConditionalOnWebApplication(
        type = ConditionalOnWebApplication.Type.SERVLET
)
public class SecurityConfig {


    /**
     * CORS 跨域配置。
     */
    @Bean
    public CorsConfigurationSource corsConfigurationSource(
            AppProperties properties) {

        List<String> origins = Arrays.stream(
                        properties.cors().allowedOrigins().split(","))
                .map(String::trim)
                .filter(value -> !value.isEmpty())
                .toList();

        if (origins.isEmpty() || origins.contains("*")) {
            throw new IllegalStateException(
                    "CORS_ALLOWED_ORIGINS 必须配置明确的来源，禁止 *");
        }

        CorsConfiguration cors = new CorsConfiguration();

        cors.setAllowedOrigins(origins);
        cors.setAllowedMethods(
                List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        cors.setAllowedHeaders(
                List.of("Authorization", "Content-Type", "X-Trace-Id", "X-Request-Id"));
        cors.setExposedHeaders(List.of("X-Trace-Id", "X-Request-Id"));

        // JWT 只放 Authorization Header，不依赖 Cookie。
        cors.setAllowCredentials(false);
        cors.setMaxAge(3600L);

        UrlBasedCorsConfigurationSource source =
                new UrlBasedCorsConfigurationSource();

        source.registerCorsConfiguration("/**", cors);

        return source;
    }

    /**
     * JWT + RBAC 安全过滤器链。
     */
    @Bean
    public SecurityFilterChain filterChain(
            HttpSecurity http,
            JwtService jwtService,
            RestAuthEntryPoint authEntryPoint,
            RestAccessDeniedHandler accessDeniedHandler,
            CorsConfigurationSource corsConfigurationSource
    ) throws Exception {

        http
                .cors(cors ->
                        cors.configurationSource(corsConfigurationSource))

                // JWT 只通过 Authorization Header 传递，不使用 Cookie。
                // 因此关闭 CSRF；若未来改用 Cookie，必须重新启用 CSRF。
                .csrf(AbstractHttpConfigurer::disable)

                // SSE 快速回放可能与过滤器退出并发提交响应。提前写完安全头，避免两个线程修改 Tomcat 响应头。
                .headers(headers -> headers.withObjectPostProcessor(new ObjectPostProcessor<HeaderWriterFilter>() {
                    @Override
                    public <O extends HeaderWriterFilter> O postProcess(O filter) {
                        filter.setShouldWriteHeadersEagerly(true);
                        return filter;
                    }
                }))

                // 无状态会话。
                .sessionManagement(session ->
                        session.sessionCreationPolicy(
                                SessionCreationPolicy.STATELESS))

                .requestCache(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)

                // 统一认证失败和权限不足的响应。
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint(authEntryPoint)
                        .accessDeniedHandler(accessDeniedHandler))

                // 接口访问权限。
                .authorizeHttpRequests(authorize -> authorize

                        // SSE 的异步派发与容器错误派发不再重复鉴权：
                        // 原请求已在 REQUEST 阶段通过认证；ASYNC 只是收尾，
                        // ERROR 若被路径规则拦下会得到 403 且不是统一响应体（P09）。
                        .dispatcherTypeMatchers(DispatcherType.ASYNC, DispatcherType.ERROR).permitAll()

                        // 允许跨域预检请求。
                        .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()

                        // 登录接口允许匿名访问。
                        .requestMatchers("/api/auth/login", "/api/auth/email/code", "/api/auth/email/login").permitAll()
                        // 头像用 <img src> 展示，浏览器不会带 Authorization，故公开可读
                        .requestMatchers("/api/avatars/**").permitAll()

                        // 禁止外部访问 Actuator。
                        .requestMatchers("/actuator/**").denyAll()

                        // 审核员仅能读取审核任务绑定的分块，方法级再核对 docId/index。
                        .requestMatchers(HttpMethod.GET, "/api/admin/documents/*/chunks/*")
                            .hasAnyRole("ADMIN", "REVIEWER")
                        // 其余管理员接口仅允许 ADMIN 角色。
                        .requestMatchers("/api/admin/**").hasRole("ADMIN")
                        .requestMatchers("/api/reviews", "/api/reviews/**").hasAnyRole("ADMIN", "REVIEWER")

                        // 其他 API 必须经过身份认证。
                        .requestMatchers("/api/**").authenticated()

                        // 其他非 API 路径允许访问。
                        .anyRequest().permitAll())

                // 在用户名密码认证过滤器之前执行 JWT 认证。
                .addFilterBefore(
                        new JwtAuthFilter(jwtService),
                        UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }
}
