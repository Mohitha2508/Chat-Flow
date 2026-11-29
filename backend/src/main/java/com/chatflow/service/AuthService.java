package com.chatflow.service;

import com.chatflow.config.ChatFlowProperties;
import com.chatflow.dto.AuthDtos.LoginRequest;
import com.chatflow.dto.AuthDtos.RegisterRequest;
import com.chatflow.dto.UserDtos.MeDto;
import com.chatflow.entity.User;
import com.chatflow.exception.ApiException;
import com.chatflow.security.ChatUserPrincipal;
import com.chatflow.util.FixedWindowRateLimiter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.session.SessionInformation;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.stereotype.Service;

import java.util.Locale;

/**
 * Programmatic session login used by the JSON API. Steps: rate limit, authenticate (BCrypt),
 * rotate the session id (fixation protection), store the SecurityContext in the HTTP session,
 * register the session for admin revocation, and rotate the CSRF token.
 */
@Service
public class AuthService {

    private final AuthenticationManager authenticationManager;
    private final SecurityContextRepository contextRepository;
    private final SessionRegistry sessionRegistry;
    private final CookieCsrfTokenRepository csrfRepository;
    private final UserService userService;
    private final FixedWindowRateLimiter loginLimiter;
    private final FixedWindowRateLimiter registerLimiter;

    public AuthService(AuthenticationManager authenticationManager, SecurityContextRepository contextRepository,
                       SessionRegistry sessionRegistry, CookieCsrfTokenRepository csrfRepository,
                       UserService userService, ChatFlowProperties props) {
        this.authenticationManager = authenticationManager;
        this.contextRepository = contextRepository;
        this.sessionRegistry = sessionRegistry;
        this.csrfRepository = csrfRepository;
        this.userService = userService;
        this.loginLimiter = new FixedWindowRateLimiter(props.ratelimit().loginAttemptsPerWindow(),
                props.ratelimit().loginWindowSeconds());
        this.registerLimiter = new FixedWindowRateLimiter(props.ratelimit().registerPerWindow(),
                props.ratelimit().registerWindowSeconds());
    }

    public MeDto register(RegisterRequest req, HttpServletRequest request, HttpServletResponse response) {
        if (!registerLimiter.tryAcquire(request.getRemoteAddr())) {
            throw ApiException.tooManyRequests("Too many registrations from this address. Try again later.");
        }
        User user = userService.register(req);
        return establishSession(user.getUsername(), req.password(), request, response);
    }

    public MeDto login(LoginRequest req, HttpServletRequest request, HttpServletResponse response) {
        String key = request.getRemoteAddr() + "|" + req.identifier().strip().toLowerCase(Locale.ROOT);
        if (!loginLimiter.tryAcquire(key)) {
            throw ApiException.tooManyRequests("Too many login attempts. Wait a few minutes and try again.");
        }
        MeDto me = establishSession(req.identifier().strip(), req.password(), request, response);
        loginLimiter.reset(key);
        return me;
    }

    private MeDto establishSession(String identifier, String password,
                                   HttpServletRequest request, HttpServletResponse response) {
        Authentication auth = authenticationManager.authenticate(
                UsernamePasswordAuthenticationToken.unauthenticated(identifier, password));

        HttpSession existing = request.getSession(false);
        if (existing != null) {
            request.changeSessionId();
        } else {
            request.getSession(true);
        }

        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(auth);
        SecurityContextHolder.setContext(context);
        contextRepository.saveContext(context, request, response);

        ChatUserPrincipal principal = (ChatUserPrincipal) auth.getPrincipal();
        sessionRegistry.registerNewSession(request.getSession().getId(), principal);

        csrfRepository.saveToken(null, request, response);
        CsrfToken fresh = csrfRepository.generateToken(request);
        csrfRepository.saveToken(fresh, request, response);
        request.setAttribute(CsrfToken.class.getName(), fresh);

        return userService.me(principal.getId());
    }

    /** Expires every HTTP session of a user (used when an admin disables an account). */
    public void revokeSessions(long userId) {
        for (Object p : sessionRegistry.getAllPrincipals()) {
            if (p instanceof ChatUserPrincipal cp && cp.getId() == userId) {
                for (SessionInformation si : sessionRegistry.getAllSessions(p, false)) {
                    si.expireNow();
                }
            }
        }
    }

    @Scheduled(fixedDelay = 60_000)
    public void evictRateLimitWindows() {
        loginLimiter.evictExpired();
        registerLimiter.evictExpired();
    }
}
