package com.smarttravel.common.security;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageDeliveryException;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class WebSocketAuthorizationInterceptorTest {

    private JwtTokenProvider tokenProvider;
    private CustomUserDetailsService userDetailsService;
    private WebSocketAuthorizationInterceptor interceptor;
    private MessageChannel channel;

    @BeforeEach
    void setUp() {
        tokenProvider = mock(JwtTokenProvider.class);
        userDetailsService = mock(CustomUserDetailsService.class);
        interceptor = new WebSocketAuthorizationInterceptor(tokenProvider, userDetailsService);
        channel = mock(MessageChannel.class);
    }

    @Test
    void allowsOnlyExplicitPublicBroadcastTopicsForAnonymousClients() {
        Message<byte[]> message = stompMessage(StompCommand.SUBSCRIBE, "/topic/pricing/flight-123", null);

        assertThat(interceptor.preSend(message, channel)).isSameAs(message);
    }

    @Test
    void rejectsAnonymousSubscriptionToPrivateNotificationTopic() {
        Message<byte[]> message = stompMessage(
                StompCommand.SUBSCRIBE,
                "/topic/notifications/user-123",
                null
        );

        assertThatThrownBy(() -> interceptor.preSend(message, channel))
                .isInstanceOf(MessageDeliveryException.class);
    }

    @Test
    void rejectsSubscriptionToAnotherUsersNotificationTopic() {
        UserPrincipal user = new UserPrincipal(
                "user-123",
                "traveler@example.com",
                "password-hash",
                List.of(new SimpleGrantedAuthority("ROLE_USER")),
                true
        );
        Message<byte[]> message = stompMessage(
                StompCommand.SUBSCRIBE,
                "/topic/notifications/user-456",
                new UsernamePasswordAuthenticationToken(user, null, user.getAuthorities())
        );

        assertThatThrownBy(() -> interceptor.preSend(message, channel))
                .isInstanceOf(MessageDeliveryException.class);
    }

    @Test
    void allowsAuthenticatedUserToSubscribeToTheirOwnNotifications() {
        UserPrincipal user = new UserPrincipal(
                "user-123",
                "traveler@example.com",
                "password-hash",
                List.of(new SimpleGrantedAuthority("ROLE_USER")),
                true
        );
        Message<byte[]> message = stompMessage(
                StompCommand.SUBSCRIBE,
                "/topic/notifications/user-123",
                new UsernamePasswordAuthenticationToken(user, null, user.getAuthorities())
        );

        assertThat(interceptor.preSend(message, channel)).isSameAs(message);
    }

    @Test
    void allowsAdminToSubscribeToAnyNotificationTopic() {
        UserPrincipal admin = new UserPrincipal(
                "admin-123",
                "admin@example.com",
                "password-hash",
                List.of(new SimpleGrantedAuthority("ROLE_ADMIN")),
                true
        );
        Message<byte[]> message = stompMessage(
                StompCommand.SUBSCRIBE,
                "/topic/notifications/user-456",
                new UsernamePasswordAuthenticationToken(admin, null, admin.getAuthorities())
        );

        assertThat(interceptor.preSend(message, channel)).isSameAs(message);
    }

    @Test
    void rejectsClientWritesToBrokerTopics() {
        Message<byte[]> message = stompMessage(StompCommand.SEND, "/topic/notifications/user-123", null);

        assertThatThrownBy(() -> interceptor.preSend(message, channel))
                .isInstanceOf(MessageDeliveryException.class);
    }

    @Test
    void rejectsUnknownAndUserQueueDestinations() {
        Message<byte[]> unknown = stompMessage(StompCommand.SUBSCRIBE, "/topic/admin/audit", null);
        Message<byte[]> queue = stompMessage(StompCommand.SUBSCRIBE, "/user/queue/private", null);

        assertThatThrownBy(() -> interceptor.preSend(unknown, channel))
                .isInstanceOf(MessageDeliveryException.class);
        assertThatThrownBy(() -> interceptor.preSend(queue, channel))
                .isInstanceOf(MessageDeliveryException.class);
    }

    @Test
    void authenticatesConnectUsingOnlyAValidAccessToken() {
        UserPrincipal user = new UserPrincipal(
                "user-123",
                "traveler@example.com",
                "password-hash",
                List.of(new SimpleGrantedAuthority("ROLE_USER")),
                true
        );
        when(tokenProvider.validateToken("valid-token")).thenReturn(true);
        when(tokenProvider.isAccessToken("valid-token")).thenReturn(true);
        when(tokenProvider.getUserIdFromToken("valid-token")).thenReturn("user-123");
        when(userDetailsService.loadUserById("user-123")).thenReturn(user);

        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.CONNECT);
        accessor.setNativeHeader("Authorization", "Bearer valid-token");
        accessor.setLeaveMutable(true);
        Message<byte[]> message = MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());

        assertThat(interceptor.preSend(message, channel)).isSameAs(message);
        assertThat(accessor.getUser()).isNotNull();
    }

    @Test
    void rejectsRefreshTokensOnConnect() {
        when(tokenProvider.validateToken("refresh-token")).thenReturn(true);
        when(tokenProvider.isAccessToken("refresh-token")).thenReturn(false);

        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.CONNECT);
        accessor.setNativeHeader("Authorization", "Bearer refresh-token");
        accessor.setLeaveMutable(true);
        Message<byte[]> message = MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());

        assertThatThrownBy(() -> interceptor.preSend(message, channel))
                .isInstanceOf(MessageDeliveryException.class);
    }

    private Message<byte[]> stompMessage(
            StompCommand command,
            String destination,
            java.security.Principal principal) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(command);
        accessor.setDestination(destination);
        accessor.setUser(principal);
        accessor.setLeaveMutable(true);
        return MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
    }
}
