package com.rr.secureprint.config;

import com.rr.secureprint.entity.UserEntity;
import com.rr.secureprint.service.AuthService;
import jakarta.annotation.PostConstruct;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;

/**
 * Bridges the HttpSession-based AuthService user and Spool Agent credentials
 * into Spring Security's SecurityContext for declarative RBAC enforcement.
 */
@Component
public class SessionAuthenticationFilter extends OncePerRequestFilter {

    public static final String SPOOL_AGENT_KEY_HEADER = "X-Spool-Agent-Key";

    @Value("${app.spool.agent-key:}")
    private String spoolAgentKey;

    @Value("${app.spool.allow-loopback:true}")
    private boolean allowLoopbackSpool;

    @PostConstruct
    public void warnIfDefaultAgentKey() {
        if (spoolAgentKey == null || spoolAgentKey.isBlank() || "nexPrint-Spool-Agent-2026".equals(spoolAgentKey)) {
            logger.warn("[SECURITY WARNING] Using default SPOOL_AGENT_KEY. Override app.spool.agent-key / SPOOL_AGENT_KEY in production.");
        }
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        if (SecurityContextHolder.getContext().getAuthentication() == null) {
            HttpSession session = request.getSession(false);
            if (session != null) {
                Object userObj = session.getAttribute(AuthService.SESSION_USER_KEY);
                if (userObj instanceof UserEntity user) {
                    List<SimpleGrantedAuthority> authorities = new ArrayList<>();
                    authorities.add(new SimpleGrantedAuthority("ROLE_USER"));
                    if ("ADMIN".equalsIgnoreCase(user.getRole())) {
                        authorities.add(new SimpleGrantedAuthority("ROLE_ADMIN"));
                    }
                    UsernamePasswordAuthenticationToken auth =
                            new UsernamePasswordAuthenticationToken(user, null, authorities);
                    auth.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
                    SecurityContextHolder.getContext().setAuthentication(auth);
                }
            }

            if (SecurityContextHolder.getContext().getAuthentication() == null && isValidSpoolAgent(request)) {
                UsernamePasswordAuthenticationToken agentAuth =
                        new UsernamePasswordAuthenticationToken(
                                "spool-agent",
                                null,
                                List.of(new SimpleGrantedAuthority("ROLE_SPOOL_AGENT"))
                        );
                agentAuth.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
                SecurityContextHolder.getContext().setAuthentication(agentAuth);
            }
        }

        filterChain.doFilter(request, response);
    }

    private boolean isValidSpoolAgent(HttpServletRequest request) {
        String providedKey = request.getHeader(SPOOL_AGENT_KEY_HEADER);
        if (spoolAgentKey != null && !spoolAgentKey.isBlank() && providedKey != null && !providedKey.isBlank()) {
            return MessageDigest.isEqual(
                    spoolAgentKey.getBytes(StandardCharsets.UTF_8),
                    providedKey.getBytes(StandardCharsets.UTF_8)
            );
        }

        if (allowLoopbackSpool && isSpoolEndpoint(request)) {
            String remoteAddr = request.getRemoteAddr();
            return "127.0.0.1".equals(remoteAddr)
                    || "0:0:0:0:0:0:0:1".equals(remoteAddr)
                    || "::1".equals(remoteAddr);
        }
        return false;
    }

    private boolean isSpoolEndpoint(HttpServletRequest request) {
        String uri = request.getRequestURI();
        if (uri == null) return false;
        return uri.startsWith("/api/spool/")
                || ("GET".equalsIgnoreCase(request.getMethod()) && "/api/admin/virtual-queue".equals(uri));
    }
}
