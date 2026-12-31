package com.intelcops.txnagent.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.www.BasicAuthenticationFilter;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Local demo identity: HTTP Basic users from configuration, scopes as authorities.
 * Production replaces this with OIDC (see docs/security/authorization.md); nothing else depends on Basic.
 */
@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    @Bean
    PasswordEncoder passwordEncoder() { return PasswordEncoderFactories.createDelegatingPasswordEncoder(); }

    @Bean
    UserDetailsService userDetailsService(AppProperties props, PasswordEncoder encoder) {
        return new InMemoryUserDetailsManager(props.users().stream().map(u -> User.withUsername(u.username())
                .password(encoder.encode(u.password()))
                .authorities(u.scopes().stream().map(s -> "SCOPE_" + s).toArray(String[]::new)).build()).toList());
    }

    @Bean
    SecurityFilterChain filterChain(HttpSecurity http, AppProperties props) throws Exception {
        return http
                .authorizeHttpRequests(a -> a
                        // Streaming responses (SSE, MCP) continue on async dispatches of an already authorized request.
                        .dispatcherTypeMatchers(jakarta.servlet.DispatcherType.ASYNC, jakarta.servlet.DispatcherType.ERROR).permitAll()
                        .requestMatchers("/actuator/health/**", "/actuator/prometheus", "/mock/**", "/error").permitAll()
                        .anyRequest().authenticated())
                .httpBasic(Customizer.withDefaults())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                // CSRF: the API is stateless but browsers replay Basic credentials, so state-changing requests
                // must carry a custom header, which a cross-site form or simple request cannot add.
                .csrf(AbstractHttpConfigurer::disable)
                .addFilterBefore(new CustomHeaderCsrfFilter(), BasicAuthenticationFilter.class)
                .addFilterBefore(new McpApiKeyFilter(props.mcp()), BasicAuthenticationFilter.class)
                .headers(h -> h.contentSecurityPolicy(c -> c.policyDirectives(
                        "default-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; frame-ancestors 'none'")))
                .build();
    }

    static class CustomHeaderCsrfFilter extends OncePerRequestFilter {
        private static final Set<String> SAFE = Set.of("GET", "HEAD", "OPTIONS");

        @Override
        protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws IOException, ServletException {
            if (req.getRequestURI().startsWith("/api/") && !SAFE.contains(req.getMethod()) && req.getHeader("X-Requested-With") == null) {
                res.setStatus(HttpServletResponse.SC_FORBIDDEN); // plain status: no error dispatch, no body
                return;
            }
            chain.doFilter(req, res);
        }
    }

    /** MCP clients authenticate with a dedicated bearer key and get their own fixed tenant and scopes. */
    static class McpApiKeyFilter extends OncePerRequestFilter {
        private final AppProperties.Mcp mcp;

        McpApiKeyFilter(AppProperties.Mcp mcp) { this.mcp = mcp; }

        @Override
        protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws IOException, ServletException {
            if (req.getRequestURI().startsWith("/mcp")) {
                String header = req.getHeader("Authorization");
                String presented = header != null && header.startsWith("Bearer ") ? header.substring(7) : "";
                if (mcp.apiKey() == null || mcp.apiKey().isBlank() || !MessageDigest.isEqual(
                        presented.getBytes(StandardCharsets.UTF_8), mcp.apiKey().getBytes(StandardCharsets.UTF_8))) {
                    res.setHeader("WWW-Authenticate", "Bearer");
                    res.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                    return;
                }
                SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated("mcp-client", null,
                        mcp.scopes().stream().map(s -> new SimpleGrantedAuthority("SCOPE_" + s)).toList()));
            }
            chain.doFilter(req, res);
        }
    }

    /** Resolves the acting user (and tenant) from the Spring Security authentication. */
    @Component
    public static class Users {
        private final AppProperties props;

        public Users(AppProperties props) { this.props = props; }

        public UserContext current(Authentication auth) {
            Set<String> scopes = auth.getAuthorities().stream().map(a -> a.getAuthority().replaceFirst("^SCOPE_", "")).collect(Collectors.toSet());
            String tenant = "mcp-client".equals(auth.getName()) ? props.mcp().tenant()
                    : props.users().stream().filter(u -> u.username().equals(auth.getName())).findFirst().orElseThrow().tenant();
            return new UserContext(auth.getName(), tenant, scopes);
        }

        public UserContext current() { return current(SecurityContextHolder.getContext().getAuthentication()); }
    }
}
