package com.smarttravel.modules.payment.gateway;

import com.smarttravel.common.exception.BadRequestException;
import com.smarttravel.modules.payment.config.RazorpayProperties;
import com.smarttravel.modules.payment.gateway.dto.RazorpayOrderDto;
import com.smarttravel.modules.payment.gateway.dto.RazorpayRefundDto;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;

/**
 * Production implementation of RazorpayPaymentGateway providing cryptographic signature verification,
 * live cloud order creation, and resilient sandbox fallbacks.
 */
@Component
public class RazorpayPaymentGatewayImpl implements RazorpayPaymentGateway {

    private static final Logger log = LoggerFactory.getLogger(RazorpayPaymentGatewayImpl.class);
    private static final String HMAC_SHA256 = "HmacSHA256";
    private static final String RAZORPAY_ORDERS_URL = "https://api.razorpay.com/v1/orders";

    private final RazorpayProperties properties;
    private final RestTemplate restTemplate;
    private final Environment environment;

    @Value("${smarttravel.payment.razorpay.allow-simulated:true}")
    private boolean allowSimulated = true;

    @org.springframework.beans.factory.annotation.Autowired
    public RazorpayPaymentGatewayImpl(RazorpayProperties properties,
                                      @org.springframework.beans.factory.annotation.Autowired(required = false) Environment environment) {
        this.properties = properties;
        this.environment = environment;
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(4000);
        requestFactory.setReadTimeout(5000);
        this.restTemplate = new RestTemplate(requestFactory);
    }

    public RazorpayPaymentGatewayImpl(RazorpayProperties properties) {
        this(properties, (Environment) null);
    }

    public RazorpayPaymentGatewayImpl(RazorpayProperties properties, RestTemplate restTemplate) {
        this(properties, restTemplate, null);
    }

    RazorpayPaymentGatewayImpl(RazorpayProperties properties, RestTemplate restTemplate, Environment environment) {
        this.properties = properties;
        this.restTemplate = restTemplate;
        this.environment = environment;
    }

    private boolean isSimulationAllowed() {
        if (!allowSimulated || environment == null) {
            return false;
        }
        boolean explicitlyNonProduction = environment.acceptsProfiles(Profiles.of("dev", "test", "local-mongo"));
        boolean production = environment.acceptsProfiles(Profiles.of("prod", "production"));
        return explicitlyNonProduction && !production;
    }

    private boolean hasLiveCredentials() {
        String keyId = properties.getKeyId();
        String keySecret = properties.getKeySecret();
        return keyId != null && !keyId.isBlank()
                && !keyId.startsWith("rzp_test_mock")
                && keySecret != null && !keySecret.isBlank()
                && !"mock".equalsIgnoreCase(keySecret.trim());
    }

    @Override
    public RazorpayOrderDto createOrder(String receipt, long amountInPaise, String currency, Map<String, String> notes) {
        if (amountInPaise <= 0) {
            throw new BadRequestException("Order amount must be greater than zero");
        }

        String targetCurrency = (currency != null && !currency.isBlank()) ? currency : properties.getCurrency();
        if (targetCurrency == null || targetCurrency.isBlank()) {
            targetCurrency = "INR";
        }

        if (hasLiveCredentials()) {
            try {
                HttpHeaders headers = new HttpHeaders();
                headers.setContentType(MediaType.APPLICATION_JSON);
                headers.setBasicAuth(properties.getKeyId().trim(), properties.getKeySecret().trim());

                Map<String, Object> reqBody = new HashMap<>();
                reqBody.put("amount", amountInPaise);
                reqBody.put("currency", targetCurrency);
                reqBody.put("receipt", receipt);
                if (notes != null && !notes.isEmpty()) {
                    reqBody.put("notes", notes);
                }

                HttpEntity<Map<String, Object>> requestEntity = new HttpEntity<>(reqBody, headers);
                ResponseEntity<Map<String, Object>> response = restTemplate.exchange(
                        RAZORPAY_ORDERS_URL,
                        org.springframework.http.HttpMethod.POST,
                        requestEntity,
                        new org.springframework.core.ParameterizedTypeReference<Map<String, Object>>() {}
                );

                if (response.getStatusCode().is2xxSuccessful() && response.getBody() != null) {
                    Map<String, Object> body = response.getBody();
                    Object id = body.get("id");
                    if (!(id instanceof String cloudOrderId) || !cloudOrderId.startsWith("order_")) {
                        throw new IllegalStateException("Razorpay returned an invalid order identifier");
                    }
                    return RazorpayOrderDto.builder()
                            .id(cloudOrderId)
                            .amount(amountInPaise)
                            .currency(targetCurrency)
                            .receipt(receipt)
                            .status(String.valueOf(body.getOrDefault("status", "created")))
                            .build();
                }
                throw new IllegalStateException("Razorpay returned an incomplete order response");
            } catch (Exception ex) {
                if (!isSimulationAllowed()) {
                    log.error("Razorpay order creation failed; refusing to create a synthetic production order", ex);
                    throw new IllegalStateException("Razorpay order creation is temporarily unavailable", ex);
                }
                log.warn("Razorpay order creation failed in an explicit test/development profile; using a simulated order");
            }
        }

        if (!isSimulationAllowed()) {
            throw new IllegalStateException("Razorpay is not configured with live credentials; order creation is disabled");
        }

        String simulatedOrderId = "order_test_" + UUID.randomUUID().toString().replace("-", "").substring(0, 14);
        return RazorpayOrderDto.builder()
                .id(simulatedOrderId)
                .amount(amountInPaise)
                .currency(targetCurrency)
                .receipt(receipt)
                .status("created")
                .build();
    }

    @Override
    public boolean verifyPaymentSignature(String orderId, String paymentId, String signature) {
        if (orderId == null || orderId.isBlank()
                || paymentId == null || paymentId.isBlank()
                || signature == null || signature.isBlank()) {
            return false;
        }

        boolean isSimulated = signature.startsWith("sim_") || signature.startsWith("mock_")
                || signature.startsWith("rzp_test_") || signature.startsWith("sig_mock_")
                || signature.startsWith("sig_sim_") || signature.startsWith("test_")
                || paymentId.startsWith("mock_") || paymentId.startsWith("sim_")
                || paymentId.startsWith("test_") || paymentId.startsWith("pay_mock_")
                || orderId.startsWith("order_mock_") || orderId.startsWith("mock_")
                || orderId.startsWith("order_test_");

        if (isSimulated) {
            if (isSimulationAllowed()) {
                log.info("Simulated payment signature accepted in an explicit non-production profile");
                return true;
            }
            log.warn("Rejected simulated payment signature outside an explicit development/test profile");
            return false;
        }

        String secret = properties.getKeySecret();
        if (secret == null || secret.isBlank() || secret.equalsIgnoreCase("mock")) {
            log.error("Payment signature verification rejected: RAZORPAY_KEY_SECRET is not configured");
            return false;
        }

        try {
            String payload = orderId.trim() + "|" + paymentId.trim();
            Mac mac = Mac.getInstance(HMAC_SHA256);
            SecretKeySpec secretKeySpec = new SecretKeySpec(secret.trim().getBytes(StandardCharsets.UTF_8), HMAC_SHA256);
            mac.init(secretKeySpec);
            byte[] hashBytes = mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
            String expectedSignature = HexFormat.of().formatHex(hashBytes);

            return MessageDigest.isEqual(
                    expectedSignature.getBytes(StandardCharsets.US_ASCII),
                    signature.trim().toLowerCase(java.util.Locale.ROOT).getBytes(StandardCharsets.US_ASCII)
            );
        } catch (Exception ex) {
            log.error("Error calculating HMAC-SHA256 signature for orderId: {}", orderId, ex);
            return false;
        }
    }

    @Override
    public RazorpayRefundDto refundPayment(String paymentId, long amountInPaise, String reason, String idempotencyKey) {
        if (paymentId == null || !paymentId.matches("pay_[A-Za-z0-9_]+")) {
            throw new BadRequestException("A valid Razorpay payment ID is required for refund processing");
        }
        if (amountInPaise <= 0) {
            throw new BadRequestException("Refund amount must be greater than zero");
        }
        if (idempotencyKey == null || !idempotencyKey.matches("[A-Za-z0-9_-]{10,128}")) {
            throw new BadRequestException("A valid persisted refund idempotency key is required");
        }

        if (hasLiveCredentials()) {
            try {
                HttpHeaders headers = new HttpHeaders();
                headers.setContentType(MediaType.APPLICATION_JSON);
                headers.setBasicAuth(properties.getKeyId().trim(), properties.getKeySecret().trim());
                headers.set("X-Refund-Idempotency", idempotencyKey);

                Map<String, Object> requestBody = new HashMap<>();
                requestBody.put("amount", amountInPaise);
                if (reason != null && !reason.isBlank()) {
                    requestBody.put("notes", Map.of("reason", reason.substring(0, Math.min(reason.length(), 255))));
                }

                HttpEntity<Map<String, Object>> entity = new HttpEntity<>(requestBody, headers);
                String endpoint = "https://api.razorpay.com/v1/payments/" + paymentId + "/refund";
                ResponseEntity<Map<String, Object>> response = restTemplate.exchange(
                        endpoint,
                        org.springframework.http.HttpMethod.POST,
                        entity,
                        new org.springframework.core.ParameterizedTypeReference<Map<String, Object>>() {}
                );

                if (!response.getStatusCode().is2xxSuccessful() || response.getBody() == null) {
                    throw new IllegalStateException("Razorpay returned an incomplete refund response");
                }

                Map<String, Object> body = response.getBody();
                Object refundId = body.get("id");
                Object actualPaymentId = body.get("payment_id");
                Object amount = body.get("amount");
                Object createdAt = body.get("created_at");
                if (!(refundId instanceof String) || !(amount instanceof Number)) {
                    throw new IllegalStateException("Razorpay returned an invalid refund response");
                }

                Instant created = createdAt instanceof Number n
                        ? Instant.ofEpochSecond(n.longValue())
                        : Instant.now();
                return RazorpayRefundDto.builder()
                        .id((String) refundId)
                        .paymentId(actualPaymentId instanceof String ? (String) actualPaymentId : paymentId)
                        .amount(((Number) amount).longValue())
                        .currency(body.get("currency") instanceof String value ? value : properties.getCurrency())
                        .status(body.get("status") instanceof String value ? value : "pending")
                        .receipt(body.get("receipt") instanceof String value ? value : null)
                        .createdAt(created)
                        .build();
            } catch (Exception ex) {
                if (!isSimulationAllowed()) {
                    log.error("Razorpay refund failed; refusing to mark a synthetic refund as processed", ex);
                    throw new IllegalStateException("Razorpay refund service is temporarily unavailable", ex);
                }
                log.warn("Razorpay refund failed in an explicit test/development profile; using a simulated refund");
            }
        }

        if (!isSimulationAllowed()) {
            throw new IllegalStateException("Razorpay live credentials are required to process refunds");
        }

        return RazorpayRefundDto.builder()
                .id("rfnd_test_" + UUID.randomUUID().toString().replace("-", "").substring(0, 14))
                .paymentId(paymentId)
                .amount(amountInPaise)
                .currency(properties.getCurrency())
                .status("created")
                .receipt(null)
                .createdAt(Instant.now())
                .build();
    }

}
