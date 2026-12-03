package com.smarttravel.common.security;

import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageDeliveryException;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Enforces authentication on private STOMP destinations.
 *
 * Public broadcast topics are deliberately allow-listed. User notification
 * topics are private: the requested user ID must match the authenticated
 * principal, unless the principal has ROLE_ADMIN. Clients cannot publish
 * arbitrary messages to broker destinations.
 */
@Component
public class WebSocketAuthorizationInterceptor implements ChannelInterceptor {

    private static final String NOTIFICATION_PREFIX = "/topic/notifications/";

    private final JwtTokenProvider tokenProvider;
    private final CustomUserDetailsService userDetailsService;

    public WebSocketAuthorizationInterceptor(
            JwtTokenProvider tokenProvider,
            CustomUserDetailsService userDetailsService) {
        this.tokenProvider = tokenProvider;
        this.userDetailsService = userDetailsService;
    }

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor =
                MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);

        if (accessor == null || accessor.getCommand() == null) {
            return message;
        }

        StompCommand command = accessor.getCommand();
        if (command == StompCommand.CONNECT || command == StompCommand.STOMP) {
            authenticateConnect(accessor);
        } else if (command == StompCommand.SUBSCRIBE) {
            authorizeSubscription(accessor);
        } else if (command == StompCommand.SEND) {
            // This application currently exposes read-only broadcast topics.
            throw new MessageDeliveryException("Client-originated STOMP messages are not supported");
        }

        return message;
    }

    private void authenticateConnect(StompHeaderAccessor accessor) {
        String authorization = accessor.getFirstNativeHeader("Authorization");
        if (!StringUtils.hasText(authorization)) {
            authorization = accessor.getFirstNativeHeader("authorization");
        }

        // Anonymous connections may read only the explicitly public topics below.
        if (!StringUtils.hasText(authorization)) {
            return;
        }

        if (!authorization.startsWith("Bearer ")) {
            throw new MessageDeliveryException("Invalid STOMP authentication header");
        }

        String token = authorization.substring(7).trim();
        if (!StringUtils.hasText(token)
                || !tokenProvider.validateToken(token)
                || !tokenProvider.isAccessToken(token)) {
            throw new MessageDeliveryException("Invalid or expired STOMP access token");
        }

        String userId = tokenProvider.getUserIdFromToken(token);
        UserDetails userDetails = userDetailsService.loadUserById(userId);
        if (!userDetails.isEnabled() || !userDetails.isAccountNonLocked()) {
            throw new MessageDeliveryException("This account cannot establish a WebSocket session");
        }

        Authentication authentication = new UsernamePasswordAuthenticationToken(
                userDetails,
                null,
                userDetails.getAuthorities()
        );
        accessor.setUser(authentication);
    }

    private void authorizeSubscription(StompHeaderAccessor accessor) {
        String destination = accessor.getDestination();
        if (!StringUtils.hasText(destination)) {
            throw new MessageDeliveryException("STOMP subscription destination is required");
        }

        if (destination.startsWith(NOTIFICATION_PREFIX)) {
            String requestedUserId = destination.substring(NOTIFICATION_PREFIX.length());
            if (!StringUtils.hasText(requestedUserId) || requestedUserId.contains("/")) {
                throw new MessageDeliveryException("Invalid notification subscription destination");
            }

            Authentication authentication = asAuthentication(accessor.getUser());
            UserPrincipal principal = (UserPrincipal) authentication.getPrincipal();
            boolean isAdmin = authentication.getAuthorities().stream()
                    .map(GrantedAuthority::getAuthority)
                    .anyMatch("ROLE_ADMIN"::equals);

            if (!isAdmin && !principal.getId().equals(requestedUserId)) {
                throw new MessageDeliveryException("You may only subscribe to your own notifications");
            }
            return;
        }

        // Flight status, dynamic pricing, seat maps and hotel availability are
        // public catalogue data. No other topic or queue is exposed to clients.
        boolean publicTopic =
                destination.matches("^/topic/flight-status/[^/]+$")
                || destination.matches("^/topic/pricing/[^/]+$")
                || destination.matches("^/topic/seat-map/[^/]+$")
                || destination.matches("^/topic/hotels/[^/]+/rooms$");

        if (!publicTopic) {
            throw new MessageDeliveryException("STOMP subscription destination is not allowed");
        }
    }

    private Authentication asAuthentication(java.security.Principal principal) {
        if (!(principal instanceof Authentication authentication)
                || !(authentication.getPrincipal() instanceof UserPrincipal)) {
            throw new MessageDeliveryException("Authentication is required for this subscription");
        }
        return authentication;
    }
}
