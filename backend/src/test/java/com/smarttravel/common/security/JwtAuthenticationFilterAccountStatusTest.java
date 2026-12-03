package com.smarttravel.common.security;

import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.filter.OncePerRequestFilter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class JwtAuthenticationFilterAccountStatusTest {

    private JwtTokenProvider tokenProvider;
    private CustomUserDetailsService userDetailsService;
    private JwtAuthenticationFilter filter;

    @BeforeEach
    void setUp() {
        SecurityContextHolder.clearContext();
        tokenProvider = mock(JwtTokenProvider.class);
        userDetailsService = mock(CustomUserDetailsService.class);
        filter = new JwtAuthenticationFilter(tokenProvider, userDetailsService);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void authenticatesEnabledAndUnlockedAccounts() throws Exception {
        UserDetails user = mock(UserDetails.class);
        when(tokenProvider.validateToken("access-token")).thenReturn(true);
        when(tokenProvider.isAccessToken("access-token")).thenReturn(true);
        when(tokenProvider.getUserIdFromToken("access-token")).thenReturn("user-1");
        when(userDetailsService.loadUserById("user-1")).thenReturn(user);
        when(user.isEnabled()).thenReturn(true);
        when(user.isAccountNonLocked()).thenReturn(true);

        filter.doFilterInternal(request(), new MockHttpServletResponse(), new MockFilterChain());

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNotNull();
        assertThat(SecurityContextHolder.getContext().getAuthentication().getPrincipal()).isSameAs(user);
    }

    @Test
    void doesNotAuthenticateDeactivatedAccounts() throws Exception {
        UserDetails user = mock(UserDetails.class);
        when(tokenProvider.validateToken("access-token")).thenReturn(true);
        when(tokenProvider.isAccessToken("access-token")).thenReturn(true);
        when(tokenProvider.getUserIdFromToken("access-token")).thenReturn("user-1");
        when(userDetailsService.loadUserById("user-1")).thenReturn(user);
        when(user.isEnabled()).thenReturn(false);
        when(user.isAccountNonLocked()).thenReturn(true);

        filter.doFilterInternal(request(), new MockHttpServletResponse(), new MockFilterChain());

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    void doesNotAuthenticateSuspendedOrLockedAccounts() throws Exception {
        UserDetails user = mock(UserDetails.class);
        when(tokenProvider.validateToken("access-token")).thenReturn(true);
        when(tokenProvider.isAccessToken("access-token")).thenReturn(true);
        when(tokenProvider.getUserIdFromToken("access-token")).thenReturn("user-1");
        when(userDetailsService.loadUserById("user-1")).thenReturn(user);
        when(user.isEnabled()).thenReturn(true);
        when(user.isAccountNonLocked()).thenReturn(false);

        filter.doFilterInternal(request(), new MockHttpServletResponse(), new MockFilterChain());

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    private MockHttpServletRequest request() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer access-token");
        return request;
    }
}
