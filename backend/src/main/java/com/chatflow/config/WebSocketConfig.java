package com.chatflow.config;

import com.chatflow.websocket.AuthHandshakeInterceptor;
import com.chatflow.websocket.ChatWebSocketHandler;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

/**
 * Native WebSocket endpoint (no STOMP/SockJS): {@code ws(s)://host/ws/chat}.
 * Origins are restricted to the configured allow-list; frames are capped in size by the container.
 */
@Configuration
@EnableWebSocket
public class WebSocketConfig implements WebSocketConfigurer {

    private final ChatWebSocketHandler handler;
    private final AuthHandshakeInterceptor authInterceptor;
    private final ChatFlowProperties props;

    public WebSocketConfig(ChatWebSocketHandler handler, AuthHandshakeInterceptor authInterceptor,
                           ChatFlowProperties props) {
        this.handler = handler;
        this.authInterceptor = authInterceptor;
        this.props = props;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(handler, "/ws/chat")
                .addInterceptors(authInterceptor)
                .setAllowedOrigins(props.websocket().allowedOrigins().toArray(String[]::new));
    }

    // Frame size limits and the container idle timeout are applied per session in
    // ChatWebSocketHandler#afterConnectionEstablished (works identically in tests and production).
}
