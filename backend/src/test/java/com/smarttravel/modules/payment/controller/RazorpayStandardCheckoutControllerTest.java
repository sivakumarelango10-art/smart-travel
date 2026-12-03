package com.smarttravel.modules.payment.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttravel.modules.payment.config.RazorpayProperties;
import com.smarttravel.modules.payment.gateway.RazorpayPaymentGateway;
import com.smarttravel.common.security.JwtTokenProvider;
import com.smarttravel.common.security.CustomUserDetailsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.security.servlet.SecurityAutoConfiguration;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Map;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.mockito.Mockito.verifyNoInteractions;

@WebMvcTest(
        controllers = RazorpayStandardCheckoutController.class,
        excludeAutoConfiguration = {
                SecurityAutoConfiguration.class,
                UserDetailsServiceAutoConfiguration.class
        }
)
@AutoConfigureMockMvc(addFilters = false)
class RazorpayStandardCheckoutControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @MockBean
    private RazorpayProperties razorpayProperties;

    @MockBean
    private RazorpayPaymentGateway paymentGateway;

    // WebMvcTest discovers filter components even when MockMvc filters are disabled.
    // Supply their dependencies so this isolated controller slice starts cleanly.
    @MockBean
    private JwtTokenProvider jwtTokenProvider;

    @MockBean
    private CustomUserDetailsService customUserDetailsService;

    @BeforeEach
    void setUp() {
        org.mockito.Mockito.when(razorpayProperties.getKeyId()).thenReturn("rzp_test_public_key");
        org.mockito.Mockito.when(razorpayProperties.getCurrency()).thenReturn("INR");
    }

    @Test
    @DisplayName("Legacy order creation endpoint is permanently disabled")
    void legacyOrderCreationReturnsGone() throws Exception {
        Map<String, Object> req = Map.of(
                "amount", 50000,
                "currency", "INR",
                "receipt", "user-supplied-receipt"
        );

        mockMvc.perform(post("/api/create-order")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isGone())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString(
                        "/api/v1/payments/orders"
                )));

        verifyNoInteractions(paymentGateway);
    }

    @Test
    @DisplayName("Legacy payment verification endpoint cannot independently mark a payment as verified")
    void legacyVerificationReturnsGone() throws Exception {
        Map<String, String> req = Map.of(
                "razorpay_order_id", "order_123",
                "razorpay_payment_id", "pay_123",
                "razorpay_signature", "arbitrary-signature"
        );

        mockMvc.perform(post("/api/verify-payment")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isGone())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString(
                        "/api/v1/payments/verify"
                )));

        verifyNoInteractions(paymentGateway);
    }

    @Test
    @DisplayName("Razorpay public configuration exposes only the public key ID and currency")
    void publicConfigReturnsOnlyPublicValues() throws Exception {
        mockMvc.perform(get("/api/razorpay/config"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.key_id").value("rzp_test_public_key"))
                .andExpect(jsonPath("$.currency").value("INR"))
                .andExpect(jsonPath("$.key_secret").doesNotExist());
    }
}
