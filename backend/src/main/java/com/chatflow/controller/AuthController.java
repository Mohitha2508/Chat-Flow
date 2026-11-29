package com.chatflow.controller;

import com.chatflow.dto.ApiResponse;
import com.chatflow.dto.AuthDtos.CsrfResponse;
import com.chatflow.dto.AuthDtos.LoginRequest;
import com.chatflow.dto.AuthDtos.RegisterRequest;
import com.chatflow.dto.UserDtos.MeDto;
import com.chatflow.security.ChatUserPrincipal;
import com.chatflow.service.AuthService;
import com.chatflow.service.UserService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Authentication endpoints. Logout is {@code POST /api/auth/logout}, handled by Spring Security's
 * LogoutFilter (invalidates the session, clears the cookie; open WebSockets are closed by the
 * session-destroyed listener).
 */
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService authService;
    private final UserService userService;

    public AuthController(AuthService authService, UserService userService) {
        this.authService = authService;
        this.userService = userService;
    }

    @PostMapping("/register")
    public ResponseEntity<ApiResponse<MeDto>> register(@Valid @RequestBody RegisterRequest req,
                                                       HttpServletRequest request, HttpServletResponse response) {
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.ok(authService.register(req, request, response)));
    }

    @PostMapping("/login")
    public ApiResponse<MeDto> login(@Valid @RequestBody LoginRequest req,
                                    HttpServletRequest request, HttpServletResponse response) {
        return ApiResponse.ok(authService.login(req, request, response));
    }

    @GetMapping("/me")
    public ApiResponse<MeDto> me(@AuthenticationPrincipal ChatUserPrincipal me) {
        return ApiResponse.ok(userService.me(me.getId()));
    }

    /** Ensures the XSRF-TOKEN cookie is set and returns the token for non-browser clients (Postman). */
    @GetMapping("/csrf")
    public ApiResponse<CsrfResponse> csrf(CsrfToken token) {
        return ApiResponse.ok(new CsrfResponse(token.getHeaderName(), token.getToken()));
    }
}
