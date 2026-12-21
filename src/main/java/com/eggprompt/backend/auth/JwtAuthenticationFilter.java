package com.eggprompt.backend.auth;

import com.eggprompt.backend.user.UserRepository;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import java.io.IOException;
import java.util.List;

@Component
@RequiredArgsConstructor
public class JwtAuthenticationFilter extends OncePerRequestFilter {
    public static final String FARM_SCOPE = "authenticatedFarmScope";
    private final JwtService jwtService;
    private final UserRepository users;
    private final RevokedTokenStore revokedTokens;
    private static final List<String> ROLES = List.of("Super Admin", "Farm Admin", "Farm Staff", "Finance Staff");

    @Override
    protected boolean shouldNotFilterAsyncDispatch() {
        // Re-authenticate the resumed finance request in the stateless security chain.
        return false;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return request.getRequestURI().equals(request.getContextPath() + "/v1/auth/login");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String header = request.getHeader("Authorization");
        if (header != null && header.startsWith("Bearer ")) {
            String token = header.substring(7);
            try {
                if (revokedTokens.isRevoked(token)) throw new IllegalArgumentException("Revoked token");
                Claims claims = jwtService.parseToken(token);
                if (claims.getExpiration() == null) throw new IllegalArgumentException("Missing expiration");
                var user = users.findById(Integer.valueOf(claims.getSubject()))
                        .filter(u -> u.isActive() && u.getDeletedAt() == null && ROLES.contains(u.getUserRole()))
                        .orElseThrow(() -> new IllegalArgumentException("Unavailable user"));
                Number version=claims.get("authVersion",Number.class);
                if(user.getAuthVersion()!=(version==null?0:version.longValue()) || user.isEmailVerificationPending())
                    throw new IllegalArgumentException("Outdated session");
                boolean passwordChangeRequired = Boolean.TRUE.equals(user.getMustChangePassword());
                boolean temporaryToken = Boolean.TRUE.equals(claims.get("mustChangePassword"));

                if (temporaryToken && !passwordChangeRequired) {
                    response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                    return;
                }

                if (passwordChangeRequired) {
                    String path = request.getRequestURI();
                    String authPath = request.getContextPath() + "/v1/auth/";
                    boolean allowed = "POST".equals(request.getMethod())
                            && (path.equals(authPath + "change-password")
                            || path.equals(authPath + "logout"));

                    if (!allowed) {
                        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                        return;
                    }
                }
                var farmHeaders = request.getHeaders("X-Farm-Id");
                if (farmHeaders.hasMoreElements()) {
                    String farmId = farmHeaders.nextElement().trim();
                    if (farmId.isEmpty() || farmId.length() > 20 || farmId.contains(",")
                            || farmHeaders.hasMoreElements()) {
                        response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
                        return;
                    }
                    if (!"Super Admin".equals(user.getUserRole()) && !farmId.equals(user.getFarmId())) {
                        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                        return;
                    }
                    request.setAttribute(FARM_SCOPE, farmId);
                }
                var authentication = new UsernamePasswordAuthenticationToken(user.getUsername(), null,
                        List.of(new SimpleGrantedAuthority(user.getUserRole())));
                authentication.setDetails(user.getUserId());
                SecurityContextHolder.getContext().setAuthentication(authentication);
            } catch (JwtException | IllegalArgumentException exception) {
                SecurityContextHolder.clearContext();
                response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
                return;
            }
        }
        chain.doFilter(request, response);
    }
}
