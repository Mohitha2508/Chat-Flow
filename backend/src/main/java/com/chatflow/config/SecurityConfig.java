package com.chatflow.config;

import com.chatflow.dto.ApiResponse;
import com.chatflow.security.ChatUserDetailsService;
import com.chatflow.security.JsonSecurityHandlers;
import com.chatflow.security.SpaCsrfTokenRequestHandler;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.security.core.session.SessionRegistryImpl;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy;
import org.springframework.security.web.session.HttpSessionEventPublisher;

import java.util.stream.Collectors;

/**
 * Session-based security:
 * <ul>
 *   <li>BCrypt password hashing; credentials are erased from the session principal.</li>
 *   <li>HTTP session holds the SecurityContext; the WebSocket handshake reuses it.</li>
 *   <li>CSRF tokens in a readable cookie, echoed in the X-XSRF-TOKEN header (login and logout included).</li>
 *   <li>Session fixation protection, session registry (admin can revoke), strict security headers.</li>
 * </ul>
 */
@Configuration
public class SecurityConfig {

    public static final String SESSION_COOKIE = "CHATFLOW_SESSION";

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(10);
    }

    @Bean
    public AuthenticationManager authenticationManager(ChatUserDetailsService uds, PasswordEncoder encoder) {
        DaoAuthenticationProvider provider = new DaoAuthenticationProvider(uds);
        provider.setPasswordEncoder(encoder);
        return new ProviderManager(provider);
    }

    @Bean
    public SecurityContextRepository securityContextRepository() {
        return new HttpSessionSecurityContextRepository();
    }

    @Bean
    public CookieCsrfTokenRepository csrfTokenRepository(@Value("${server.servlet.session.cookie.secure:false}") boolean secure) {
        CookieCsrfTokenRepository repo = CookieCsrfTokenRepository.withHttpOnlyFalse();
        repo.setCookieCustomizer(c -> c.sameSite("Lax").secure(secure).path("/"));
        return repo;
    }

    @Bean
    public SessionRegistry sessionRegistry() {
        return new SessionRegistryImpl();
    }

    /** Publishes session created/destroyed events (used for registry cleanup and closing WebSockets). */
    @Bean
    public HttpSessionEventPublisher httpSessionEventPublisher() {
        return new HttpSessionEventPublisher();
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http, JsonSecurityHandlers json,
                                           CookieCsrfTokenRepository csrfRepo,
                                           SecurityContextRepository contextRepo,
                                           SessionRegistry sessionRegistry,
                                           ChatFlowProperties props) throws Exception {
        String wsOrigins = props.websocket().allowedOrigins().stream()
                .map(o -> o.replaceFirst("^http", "ws"))
                .collect(Collectors.joining(" "));

        http
            .csrf(csrf -> csrf
                    .csrfTokenRepository(csrfRepo)
                    .csrfTokenRequestHandler(new SpaCsrfTokenRequestHandler()))
            .securityContext(sc -> sc.securityContextRepository(contextRepo))
            .sessionManagement(sm -> sm
                    .sessionFixation(sf -> sf.changeSessionId())
                    .maximumSessions(-1)
                    .sessionRegistry(sessionRegistry)
                    .expiredSessionStrategy(event -> json.write(event.getResponse(), 401,
                            ApiResponse.fail("SESSION_EXPIRED", "Your session was revoked. Please sign in again.", null))))
            .formLogin(AbstractHttpConfigurer::disable)
            .httpBasic(AbstractHttpConfigurer::disable)
            .requestCache(rc -> rc.disable())
            .authorizeHttpRequests(auth -> auth
                    .requestMatchers("/", "/index.html", "/login.html", "/register.html", "/chat.html",
                            "/rooms.html", "/profile.html", "/admin.html", "/css/**", "/js/**", "/assets/**",
                            "/favicon.ico", "/error").permitAll()
                    .requestMatchers(HttpMethod.POST, "/api/auth/register", "/api/auth/login").permitAll()
                    .requestMatchers(HttpMethod.GET, "/api/auth/csrf").permitAll()
                    .requestMatchers("/api/admin/**").hasRole("ADMIN")
                    .requestMatchers("/ws/**").authenticated()
                    .anyRequest().authenticated())
            .exceptionHandling(eh -> eh.authenticationEntryPoint(json).accessDeniedHandler(json))
            .logout(lo -> lo
                    .logoutUrl("/api/auth/logout")
                    .invalidateHttpSession(true)
                    .clearAuthentication(true)
                    .deleteCookies(SESSION_COOKIE)
                    .logoutSuccessHandler((req, res, a) -> json.write(res, 200, ApiResponse.ok())))
            .headers(h -> h
                    .contentSecurityPolicy(csp -> csp.policyDirectives(
                            "default-src 'self'; " +
                            "script-src 'self' https://cdn.jsdelivr.net; " +
                            "style-src 'self' https://cdn.jsdelivr.net https://fonts.googleapis.com; " +
                            "font-src 'self' https://cdn.jsdelivr.net https://fonts.gstatic.com; " +
                            "img-src 'self' data: blob:; " +
                            "connect-src 'self' " + wsOrigins + "; " +
                            "object-src 'none'; base-uri 'self'; form-action 'self'; frame-ancestors 'none'"))
                    .frameOptions(f -> f.deny())
                    .referrerPolicy(r -> r.policy(ReferrerPolicy.STRICT_ORIGIN_WHEN_CROSS_ORIGIN)));
        return http.build();
    }
}
