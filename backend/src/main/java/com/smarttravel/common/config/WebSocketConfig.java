package com.smarttravel.common.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.messaging.simp.config.ChannelRegistration;
import com.smarttravel.common.security.WebSocketAuthorizationInterceptor;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;

import java.util.List;

/**
 * Spring STOMP WebSocket configuration.
 * Configures an in-memory message broker for real-time flight status broadcast.
 * SockJS fallback is enabled for browser compatibility.
 */
@Configuration
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    private final WebSocketAuthorizationInterceptor authorizationInterceptor;

    public WebSocketConfig(WebSocketAuthorizationInterceptor authorizationInterceptor) {
        this.authorizationInterceptor = authorizationInterceptor;
    }

    @Value("${app.cors.allowed-origins:http://localhost:5173,http://localhost:3000,https://smart-travel-sage.vercel.app}")
    private String allowedOrigins;

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        List<String> patterns = new java.util.ArrayList<>();
        patterns.add("http://localhost:*");
        for (String origin : allowedOrigins.split(",")) {
            String trimmed = origin.trim();
            if (!trimmed.isEmpty() && !patterns.contains(trimmed)) {
                patterns.add(trimmed);
            }
        }
        String[] originPatterns = patterns.toArray(new String[0]);

        // Register native WebSocket endpoint with strict origin patterns
        registry.addEndpoint("/ws")
                .setAllowedOriginPatterns(originPatterns);

        // Register SockJS fallback endpoint with strict origin patterns
        registry.addEndpoint("/ws")
                .setAllowedOriginPatterns(originPatterns)
                .withSockJS()
                .setClientLibraryUrl("https://cdnjs.cloudflare.com/ajax/libs/sockjs-client/1.6.1/sockjs.min.js");
    }

    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        registration.interceptors(authorizationInterceptor);
    }

    @Override
    public void configureMessageBroker(MessageBrokerRegistry registry) {
        // Enable simple in-memory message broker for /topic destinations
        registry.enableSimpleBroker("/topic");
        // Route messages destined for @MessageMapping methods through /app prefix
        registry.setApplicationDestinationPrefixes("/app");
    }
}
