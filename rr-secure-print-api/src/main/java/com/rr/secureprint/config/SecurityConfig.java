package com.rr.secureprint.config;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.Arrays;
import java.util.List;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

    private final SessionAuthenticationFilter sessionAuthenticationFilter;

    @Value("${app.security.simulation-public:false}")
    private boolean simulationPublic;

    @Value("${app.security.cors-allowed-origins:http://localhost:*,http://127.0.0.1:*,http://192.168.*:*,http://10.*:*,http://172.*:*}")
    private String corsAllowedOrigins;

    public SecurityConfig(SessionAuthenticationFilter sessionAuthenticationFilter) {
        this.sessionAuthenticationFilter = sessionAuthenticationFilter;
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
                .cors(cors -> cors.configurationSource(corsConfigurationSource()))
                .csrf(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .headers(headers -> headers
                        .cacheControl(cache -> cache.disable())
                        .frameOptions(frame -> frame.sameOrigin())
                        .referrerPolicy(referrer -> referrer.policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.STRICT_ORIGIN_WHEN_CROSS_ORIGIN))
                )
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint((request, response, authException) -> {
                            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                            response.getWriter().write("{\"error\":\"Authentication required\"}");
                        })
                        .accessDeniedHandler((request, response, accessDeniedException) -> {
                            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                            response.getWriter().write("{\"error\":\"Admin privileges required\"}");
                        })
                )
                .addFilterBefore(sessionAuthenticationFilter, UsernamePasswordAuthenticationFilter.class)
                .authorizeHttpRequests(auth -> {
                    // Public assets, touchscreen web UI, and admin login shell
                    auth.requestMatchers(
                            "/",
                            "/index.html",
                            "/admin.html",
                            "/css/**",
                            "/js/**",
                            "/img/**",
                            "/favicon.ico",
                            "/api/health",
                            "/actuator/health",
                            "/api/auth/**"
                    ).permitAll();

                    // Kiosk pre-login & station telemetry endpoints (Toshiba EWB terminal)
                    auth.requestMatchers(
                            "/api/station/current",
                            "/api/station/branding",
                            "/api/station/diagnostics",
                            "/api/station/heartbeat",
                            "/api/station/auto-lock",
                            "/api/station/copy-screen-opened",
                            "/api/station/restore-screen"
                    ).permitAll();
                    auth.requestMatchers("/api/station/reset-kiosk").hasRole("ADMIN");
                    auth.requestMatchers("/api/station/**").authenticated();

                    // Technician PIN login at MFP kiosk is public; technician CRUD is ADMIN-only
                    auth.requestMatchers(HttpMethod.POST, "/api/admin/technicians/auth").permitAll();

                    // Windows Spool Monitor agent endpoints
                    auth.requestMatchers(HttpMethod.GET, "/api/admin/virtual-queue").hasAnyRole("ADMIN", "SPOOL_AGENT");
                    auth.requestMatchers("/api/spool/**").hasAnyRole("ADMIN", "SPOOL_AGENT");

                    // Simulation endpoints: public only when explicitly enabled (e.g. dev profile)
                    if (simulationPublic) {
                        auth.requestMatchers("/api/simulation/**").permitAll();
                    } else {
                        auth.requestMatchers("/api/simulation/**").hasRole("ADMIN");
                    }

                    // All administrative APIs strictly require ADMIN role
                    auth.requestMatchers("/api/admin/**").hasRole("ADMIN");

                    // User job & scan endpoints require an authenticated session
                    auth.requestMatchers("/api/jobs/**", "/api/scan/**").authenticated();

                    auth.anyRequest().authenticated();
                });

        return http.build();
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration config = new CorsConfiguration();
        List<String> patterns = Arrays.stream(corsAllowedOrigins.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
        config.setAllowedOriginPatterns(patterns);
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("Content-Type", "Authorization", "X-Requested-With", "X-Spool-Agent-Key"));
        config.setAllowCredentials(true);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return source;
    }
}
