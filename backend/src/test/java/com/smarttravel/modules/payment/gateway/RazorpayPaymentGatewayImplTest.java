package com.smarttravel.modules.payment.gateway;

import com.smarttravel.modules.payment.config.RazorpayProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertFalse;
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
    @DisplayName("Explicitly enabled demo signatures are accepted in the prod profile")
    void testSimulatedSignatureAcceptedInProdWhenExplicitlyEnabled() {
        RazorpayProperties props = new RazorpayProperties(true, "rzp_test_dummyKey", "dummy_test_secret_123", "INR");
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("prod");
        RazorpayPaymentGatewayImpl gateway = new RazorpayPaymentGatewayImpl(props, env);
        ReflectionTestUtils.setField(gateway, "allowSimulated", true);

        assertTrue(gateway.verifyPaymentSignature("order_123", "mock_pay_123", "mock_sig_123"));
        assertTrue(gateway.verifyPaymentSignature("order_123", "sim_123", "sim_sig_123"));
        assertFalse(gateway.verifyPaymentSignature("order_123", "pay_123", "not_a_demo_signature"));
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
