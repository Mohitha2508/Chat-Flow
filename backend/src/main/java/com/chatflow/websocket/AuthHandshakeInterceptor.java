package com.chatflow.websocket;

import com.chatflow.security.ChatUserPrincipal;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;

import java.util.Map;

/**
 * Validates the authenticated HTTP session during the WebSocket upgrade request.
 * The handshake is refused (401) unless the request carries a live session whose SecurityContext holds an
 * authenticated {@link ChatUserPrincipal}. The user id stored on the socket comes from that principal only.
 * (Origin checking is done separately by the allowed-origins setting, which defeats cross-site WebSocket
 * hijacking even though the session cookie would be sent.)
 */
@Component
public class AuthHandshakeInterceptor implements HandshakeInterceptor {

    public static final String ATTR_USER_ID = "chatflow.userId";
    public static final String ATTR_USERNAME = "chatflow.username";
    public static final String ATTR_HTTP_SESSION = "chatflow.httpSessionId";
    public static final String ATTR_IP = "chatflow.ip";
    public static final String ATTR_USER_AGENT = "chatflow.userAgent";

    @Override
    public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                   WebSocketHandler wsHandler, Map<String, Object> attributes) {
        if (!(request instanceof ServletServerHttpRequest servlet)) {
            response.setStatusCode(HttpStatus.BAD_REQUEST);
            return false;
        }
        HttpServletRequest http = servlet.getServletRequest();
        HttpSession session = http.getSession(false);
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (session == null || auth == null || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof ChatUserPrincipal principal)) {
            response.setStatusCode(HttpStatus.UNAUTHORIZED);
            return false;
        }
        attributes.put(ATTR_USER_ID, principal.getId());
        attributes.put(ATTR_USERNAME, principal.getUsername());
        attributes.put(ATTR_HTTP_SESSION, session.getId());
        attributes.put(ATTR_IP, http.getRemoteAddr());
        attributes.put(ATTR_USER_AGENT, http.getHeader("User-Agent"));
        return true;
    }

    @Override
    public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response,
                               WebSocketHandler wsHandler, Exception exception) {
        // nothing to do
    }
}
