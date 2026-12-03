package com.smarttravel.modules.payment.gateway;

import com.smarttravel.modules.payment.config.RazorpayProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.web.client.RestTemplate;

import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RazorpayPaymentGatewayImplTest {

    private static String hmacSha256Hex(String data, String secret) throws Exception {
        Mac sha256Hmac = Mac.getInstance("HmacSHA256");
        sha256Hmac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] hash = sha256Hmac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        StringBuilder hex = new StringBuilder(hash.length * 2);
        for (byte b : hash) {
            hex.append(String.format("%02x", b));
        }
        return hex.toString();
    }

    @Test
    @DisplayName("Simulated payment signatures are rejected when allowSimulated is false")
    void testSimulatedSignatureRejectedWhenDisabled() {
        RazorpayProperties props = new RazorpayProperties(true, "rzp_test_dummyKey", "dummy_secret_key_123", "INR");
        MockEnvironment env = new MockEnvironment();
        RazorpayPaymentGatewayImpl gateway = new RazorpayPaymentGatewayImpl(props, env);
        ReflectionTestUtils.setField(gateway, "allowSimulated", false);

        assertFalse(gateway.verifyPaymentSignature("order_123", "pay_123", "mock_sig_123"));
        assertFalse(gateway.verifyPaymentSignature("order_123", "pay_123", "sim_sig_123"));
        assertFalse(gateway.verifyPaymentSignature("order_123", "pay_123", "test_sig_123"));
    }

    @Test
    @DisplayName("Simulated payment signatures are rejected in the prod profile even when explicitly enabled")
    void testSimulatedSignatureAlwaysRejectedInProd() {
        RazorpayProperties props = new RazorpayProperties(true, "rzp_test_dummyKey", "dummy_test_secret_123", "INR");
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("prod");
        RazorpayPaymentGatewayImpl gateway = new RazorpayPaymentGatewayImpl(props, env);
        ReflectionTestUtils.setField(gateway, "allowSimulated", true);

        assertFalse(gateway.verifyPaymentSignature("order_123", "mock_pay_123", "mock_sig_123"));
        assertFalse(gateway.verifyPaymentSignature("order_123", "sim_123", "sim_sig_123"));
    }

    @Test
    @DisplayName("Simulated signatures are allowed only in an explicit development profile")
    void testSimulatedSignatureAcceptedInDevOnly() {
        RazorpayProperties props = new RazorpayProperties(false, "", "", "INR");
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("dev");
        RazorpayPaymentGatewayImpl gateway = new RazorpayPaymentGatewayImpl(props, env);
        ReflectionTestUtils.setField(gateway, "allowSimulated", true);

        assertTrue(gateway.verifyPaymentSignature("order_test_123", "pay_test_123", "test_sig_123"));
    }

    @Test
    @DisplayName("Order creation fails closed in production when live credentials are missing")
    void testOrderCreationFailsClosedInProd() {
        RazorpayProperties props = new RazorpayProperties(false, "", "", "INR");
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("prod");
        RazorpayPaymentGatewayImpl gateway = new RazorpayPaymentGatewayImpl(props, env);
        ReflectionTestUtils.setField(gateway, "allowSimulated", true);

        assertThrows(IllegalStateException.class,
                () -> gateway.createOrder("booking-123", 25000L, "INR", java.util.Map.of()));
    }

    @Test
    @DisplayName("Development order simulation uses an explicitly marked test order ID")
    void testOrderSimulationRequiresDevProfile() {
        RazorpayProperties props = new RazorpayProperties(false, "", "", "INR");
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("dev");
        RazorpayPaymentGatewayImpl gateway = new RazorpayPaymentGatewayImpl(props, env);
        ReflectionTestUtils.setField(gateway, "allowSimulated", true);

        var order = gateway.createOrder("booking-123", 25000L, "INR", java.util.Map.of());
        assertNotNull(order.getId());
        assertTrue(order.getId().startsWith("order_test_"));
    }

    @Test
    @DisplayName("Refund creation fails closed in production when live credentials are missing")
    void testRefundFailsClosedInProd() {
        RazorpayProperties props = new RazorpayProperties(false, "", "", "INR");
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("prod");
        RazorpayPaymentGatewayImpl gateway = new RazorpayPaymentGatewayImpl(props, env);
        ReflectionTestUtils.setField(gateway, "allowSimulated", true);

        assertThrows(IllegalStateException.class,
                () -> gateway.refundPayment("pay_12345", 10000L, "customer request"));
    }

    @Test
    @DisplayName("Refund simulation is marked created, never processed, in an explicit development profile")
    void testRefundSimulationIsNotMarkedProcessed() {
        RazorpayProperties props = new RazorpayProperties(false, "", "", "INR");
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("dev");
        RazorpayPaymentGatewayImpl gateway = new RazorpayPaymentGatewayImpl(props, env);
        ReflectionTestUtils.setField(gateway, "allowSimulated", true);

        var refund = gateway.refundPayment("pay_12345", 10000L, "customer request");
        assertTrue(refund.getId().startsWith("rfnd_test_"));
        assertTrue("created".equals(refund.getStatus()));
    }

    @Test
    @DisplayName("Live Razorpay refund sends the persisted idempotency key and preserves pending status")
    @SuppressWarnings({"unchecked", "rawtypes"})
    void testLiveRefundUsesIdempotencyHeaderAndPendingStatus() {
        RazorpayProperties props = new RazorpayProperties(
                true, "rzp_live_dummyKey", "dummy_live_secret_123", "INR"
        );
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("prod");
        RestTemplate restTemplate = mock(RestTemplate.class);
        RazorpayPaymentGatewayImpl gateway =
                new RazorpayPaymentGatewayImpl(props, restTemplate, env);
        ReflectionTestUtils.setField(gateway, "allowSimulated", false);

        Map<String, Object> body = Map.of(
                "id", "rfnd_123456789",
                "payment_id", "pay_12345",
                "amount", 10000,
                "currency", "INR",
                "status", "pending",
                "created_at", 1796300000
        );
        when(restTemplate.exchange(
                eq("https://api.razorpay.com/v1/payments/pay_12345/refund"),
                eq(HttpMethod.POST),
                any(HttpEntity.class),
                any(ParameterizedTypeReference.class)
        )).thenReturn(ResponseEntity.ok(body));

        var result = gateway.refundPayment(
                "pay_12345", 10000L, "FLIGHT_CANCELLED", "RF-123456789ABC"
        );

        org.mockito.ArgumentCaptor<HttpEntity> request =
                org.mockito.ArgumentCaptor.forClass(HttpEntity.class);
        verify(restTemplate).exchange(
                eq("https://api.razorpay.com/v1/payments/pay_12345/refund"),
                eq(HttpMethod.POST),
                request.capture(),
                any(ParameterizedTypeReference.class)
        );
        assertEquals("RF-123456789ABC",
                request.getValue().getHeaders().getFirst("X-Refund-Idempotency"));
        assertEquals("pending", result.getStatus());
        assertEquals("rfnd_123456789", result.getId());
    }

    @Test
    @DisplayName("Production never uses the development signing secret as a fallback")
    void testDevelopmentSecretFallbackRejectedInProdEvenWhenDemoIsEnabled() {
        RazorpayProperties props = new RazorpayProperties(true, "rzp_test_dummyKey", "", "INR");
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("prod");
        RazorpayPaymentGatewayImpl gateway = new RazorpayPaymentGatewayImpl(props, env);
        ReflectionTestUtils.setField(gateway, "allowSimulated", true);

        assertFalse(gateway.verifyPaymentSignature("order_123", "pay_123", "not_a_demo_signature"));
    }

    @Test
    @DisplayName("Valid HMAC-SHA256 signature succeeds in prod mode")
    void testValidHmacSignatureAcceptedInProd() throws Exception {
        String secret = "dummy_prod_secret_key_456";
        RazorpayProperties props = new RazorpayProperties(true, "rzp_live_dummyKey", secret, "INR");
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("prod");
        RazorpayPaymentGatewayImpl gateway = new RazorpayPaymentGatewayImpl(props, env);
        ReflectionTestUtils.setField(gateway, "allowSimulated", false);

        String validSig = hmacSha256Hex("order_prod_1|pay_prod_1", secret);
        assertTrue(gateway.verifyPaymentSignature("order_prod_1", "pay_prod_1", validSig));
        assertFalse(gateway.verifyPaymentSignature("order_prod_1", "pay_prod_1", validSig + "0"));
    }
}
