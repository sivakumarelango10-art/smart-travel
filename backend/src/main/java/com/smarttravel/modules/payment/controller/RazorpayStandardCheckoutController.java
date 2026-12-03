package com.smarttravel.modules.payment.controller;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.smarttravel.modules.payment.config.RazorpayProperties;
import com.smarttravel.modules.payment.gateway.RazorpayPaymentGateway;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.RestTemplate;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;

/**
 * REST Controller implementing Razorpay Standard Web Checkout endpoints.
 * Provides /api/create-order and /api/verify-payment as specified by the standard integration steps.
 */
@RestController
@RequestMapping({"/api", "/api/v1/payments", "/v1/payments"})
@Tag(name = "Razorpay Standard Checkout", description = "Standard Web Checkout Order Creation and Signature Verification")
public class RazorpayStandardCheckoutController {

    private static final Logger log = LoggerFactory.getLogger(RazorpayStandardCheckoutController.class);
    private static final String HMAC_SHA256 = "HmacSHA256";
    private static final String RAZORPAY_ORDERS_URL = "https://api.razorpay.com/v1/orders";

    private final RazorpayProperties razorpayProperties;
    private final RazorpayPaymentGateway paymentGateway;
    private final RestTemplate restTemplate;

    @org.springframework.beans.factory.annotation.Autowired
    public RazorpayStandardCheckoutController(RazorpayProperties razorpayProperties,
                                              RazorpayPaymentGateway paymentGateway) {
        this(razorpayProperties, paymentGateway, new RestTemplate());
    }

    RazorpayStandardCheckoutController(RazorpayProperties razorpayProperties,
                                       RazorpayPaymentGateway paymentGateway,
                                       RestTemplate restTemplate) {
        this.razorpayProperties = razorpayProperties;
        this.paymentGateway = paymentGateway;
        this.restTemplate = restTemplate;
    }

    // =========================================================================
    // STEP 1: CREATE ORDER
    // =========================================================================
    public static class CreateOrderRequest {
        @JsonProperty("amount")
        private Long amount; // Amount in paise

        @JsonProperty("currency")
        private String currency;

        @JsonProperty("receipt")
        private String receipt;

        @JsonProperty("notes")
        private Map<String, Object> notes;

        public Long getAmount() { return amount; }
        public void setAmount(Long amount) { this.amount = amount; }

        public String getCurrency() { return currency; }
        public void setCurrency(String currency) { this.currency = currency; }

        public String getReceipt() { return receipt; }
        public void setReceipt(String receipt) { this.receipt = receipt; }

        public Map<String, Object> getNotes() { return notes; }
        public void setNotes(Map<String, Object> notes) { this.notes = notes; }
    }

    @PostMapping({"/create-order", "/orders/standard"})
    @Operation(summary = "Legacy order endpoint disabled",
               description = "Use the authenticated booking-linked /api/v1/payments/orders endpoint instead.")
    public ResponseEntity<Map<String, Object>> createOrder(@RequestBody(required = false) CreateOrderRequest request) {
        return ResponseEntity.status(HttpStatus.GONE).body(Map.of(
                "success", false,
                "error", "This legacy endpoint is disabled. Create a payment using the authenticated booking-linked /api/v1/payments/orders endpoint."
        ));
    }

    // =========================================================================
    // STEP 3: VERIFY SIGNATURE
    // =========================================================================
    public static class VerifyPaymentRequest {
        @JsonProperty("razorpay_order_id")
        @JsonAlias({"razorpayOrderId", "order_id", "orderId"})
        private String razorpayOrderId;

        @JsonProperty("razorpay_payment_id")
        @JsonAlias({"razorpayPaymentId", "payment_id", "paymentId"})
        private String razorpayPaymentId;

        @JsonProperty("razorpay_signature")
        @JsonAlias({"razorpaySignature", "signature"})
        private String razorpaySignature;

        public String getRazorpayOrderId() { return razorpayOrderId; }
        public void setRazorpayOrderId(String razorpayOrderId) { this.razorpayOrderId = razorpayOrderId; }

        public String getRazorpayPaymentId() { return razorpayPaymentId; }
        public void setRazorpayPaymentId(String razorpayPaymentId) { this.razorpayPaymentId = razorpayPaymentId; }

        public String getRazorpaySignature() { return razorpaySignature; }
        public void setRazorpaySignature(String razorpaySignature) { this.razorpaySignature = razorpaySignature; }
    }

    @PostMapping({"/verify-payment", "/verify/standard"})
    @Operation(summary = "Legacy verification endpoint disabled",
               description = "Use the authenticated booking-linked /api/v1/payments/verify endpoint instead.")
    public ResponseEntity<Map<String, Object>> verifyPayment(@RequestBody(required = false) VerifyPaymentRequest request) {
        return ResponseEntity.status(HttpStatus.GONE).body(Map.of(
                "success", false,
                "error", "This legacy endpoint is disabled. Verify the payment using the authenticated booking-linked /api/v1/payments/verify endpoint."
        ));
    }

    @GetMapping("/razorpay/config")
    @Operation(summary = "Get Razorpay Public Key ID", description = "Returns public Key ID for frontend SDK initialization")
    public ResponseEntity<Map<String, String>> getRazorpayConfig() {
        return ResponseEntity.ok(Map.of(
                "key_id", razorpayProperties.getKeyId() != null ? razorpayProperties.getKeyId() : "",
                "currency", razorpayProperties.getCurrency() != null ? razorpayProperties.getCurrency() : "INR"
        ));
    }
}
