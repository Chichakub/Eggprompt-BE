package com.eggprompt.backend.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.http.HttpMethod;

@Configuration
public class SecurityConfig {

    // Run JWT authentication only inside Spring Security's filter chain.
    @Bean
    public org.springframework.boot.web.servlet.FilterRegistrationBean<com.eggprompt.backend.auth.JwtAuthenticationFilter>
    jwtFilterRegistration(com.eggprompt.backend.auth.JwtAuthenticationFilter filter) {
        var registration = new org.springframework.boot.web.servlet.FilterRegistrationBean<>(filter);
        registration.setEnabled(false);
        return registration;
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http, com.eggprompt.backend.auth.JwtAuthenticationFilter jwtFilter) throws Exception {
        http
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .dispatcherTypeMatchers(jakarta.servlet.DispatcherType.ERROR).permitAll()
                        .requestMatchers("/v1/auth/login",
                                "/v1/auth/register","/v1/auth/forgot-password","/v1/auth/reset-password").permitAll()
                        .requestMatchers(HttpMethod.POST, "/v1/auth/verify-email",
                                "/v1/auth/resend-verification").permitAll()
                        .requestMatchers("/v1/auth/me", "/v1/auth/logout").authenticated()
                        // ผู้ใช้ทุก Role แก้โปรไฟล์ตัวเองได้ (ต้องอยู่ก่อน /v1/users/**)
                        .requestMatchers("/v1/users/me").authenticated()
                        .requestMatchers("/v1/admin/farms/**", "/api/admin/farms/**", "/admin/farms/**").hasAuthority("Super Admin")
                        .requestMatchers("/v1/admin/users/**", "/api/admin/users/**", "/v1/users/**").hasAnyAuthority("Super Admin", "Farm Admin")
                        .requestMatchers(HttpMethod.GET, "/v1/audit-logs", "/v1/audit-logs/**")
                        .hasAnyAuthority("Super Admin", "Farm Admin", "Finance Staff", "Farm Staff")
                        .requestMatchers("/api/farms", "/v1/farms", "/api/farms/me", "/v1/farms/me")
                        .hasAnyAuthority("Super Admin", "Farm Admin")
                        .requestMatchers(HttpMethod.GET, "/v1/houses", "/v1/houses/**", "/api/houses/*/feed-logs", "/houses/*/feed-logs")
                        .hasAnyAuthority("Super Admin", "Farm Admin", "Farm Staff")
                        .requestMatchers(HttpMethod.POST, "/v1/houses", "/api/feed-logs", "/feed-logs")
                        .hasAnyAuthority("Super Admin", "Farm Admin", "Farm Staff")
                        .requestMatchers(HttpMethod.PUT, "/v1/houses/**")
                        .hasAnyAuthority("Super Admin", "Farm Admin")
                        .requestMatchers(HttpMethod.DELETE, "/v1/houses/**")
                        .hasAnyAuthority("Super Admin", "Farm Admin")
                        .requestMatchers(HttpMethod.POST, "/v1/flocks", "/api/flocks", "/flocks")
                        .hasAnyAuthority("Super Admin", "Farm Admin", "Farm Staff")
                        .requestMatchers(HttpMethod.GET, "/api/products", "/products",
                                "/api/treatment-logs/flocks", "/treatment-logs/flocks",
                                "/api/treatment-logs", "/treatment-logs")
                        .hasAnyAuthority("Super Admin", "Farm Admin", "Farm Staff")
                        .requestMatchers(HttpMethod.POST, "/api/health-logs", "/health-logs",
                                "/api/treatment-logs", "/treatment-logs")
                        .hasAnyAuthority("Super Admin", "Farm Admin", "Farm Staff")
                        .requestMatchers(HttpMethod.GET, "/api/health-logs/loss-history", "/health-logs/loss-history")
                        .hasAnyAuthority("Super Admin", "Farm Admin", "Farm Staff")
                        .requestMatchers("/api/health-cases", "/api/health-cases/**", "/health-cases", "/health-cases/**")
                        .hasAnyAuthority("Super Admin", "Farm Admin", "Farm Staff")
                        .requestMatchers(HttpMethod.PUT, "/v1/flocks/**", "/api/flocks/**", "/flocks/**")
                        .hasAnyAuthority("Super Admin", "Farm Admin")
                        .requestMatchers(HttpMethod.GET, "/v1/flocks/**", "/api/flocks/**", "/flocks/**")
                        .hasAnyAuthority("Super Admin", "Farm Admin", "Farm Staff")
                        .requestMatchers("/v1/flocks/**", "/api/flocks/**", "/flocks/**")
                        .hasAnyAuthority("Super Admin", "Farm Admin")
                        .requestMatchers(HttpMethod.PUT,"/v1/egg-production/**","/api/egg-production/**","/egg-production/**")
                        .hasAnyAuthority("Super Admin","Farm Admin")
                        .requestMatchers(HttpMethod.DELETE,"/v1/egg-production/**","/api/egg-production/**","/egg-production/**")
                        .hasAnyAuthority("Super Admin","Farm Admin")
                        .requestMatchers("/v1/egg-production", "/api/egg-production", "/egg-production",
                                "/v1/egg-production/**", "/api/egg-production/**", "/egg-production/**")
                        .hasAnyAuthority("Super Admin", "Farm Admin", "Farm Staff")
                        .anyRequest().authenticated())
                .addFilterBefore(jwtFilter, org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter.class)
                .exceptionHandling(e -> e.authenticationEntryPoint(
                                new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED))
                        // Set the status directly: sendError dispatches to /error, which
                        // may otherwise replace an authenticated 403 with a second 401.
                        .accessDeniedHandler((request, response, denied) ->
                                response.setStatus(HttpStatus.FORBIDDEN.value())));
        return http.build();
    }
}
