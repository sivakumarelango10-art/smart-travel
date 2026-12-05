package com.smarttravel.modules.payment.webhook.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttravel.common.exception.BadRequestException;
import com.smarttravel.modules.payment.service.PaymentReconciliationService;
import com.smarttravel.modules.payment.refund.service.RefundService;
import com.smarttravel.modules.payment.model.Payment;
import com.smarttravel.modules.payment.webhook.RazorpayWebhookVerifier;
import com.smarttravel.modules.payment.webhook.model.PaymentWebhookEvent;
import com.smarttravel.modules.payment.webhook.model.WebhookProcessingStatus;
import com.smarttravel.modules.payment.webhook.repository.PaymentWebhookEventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Optional;
import java.util.Set;

/**
 * Implementation of PaymentWebhookService handling signature verification, JSON parsing,
 * event deduplication, and reconciliation dispatch.
 */
@Service
public class PaymentWebhookServiceImpl implements PaymentWebhookService {

    private static final Logger log = LoggerFactory.getLogger(PaymentWebhookServiceImpl.class);

    private static final Set<String> SUCCESS_EVENTS = Set.of(
            "payment.captured",
            "order.paid"
    );

    private static final Set<String> FAILURE_EVENTS = Set.of(
            "payment.failed"
    );

    private final RazorpayWebhookVerifier webhookVerifier;
    private final PaymentWebhookEventRepository webhookEventRepository;
    private final PaymentReconciliationService reconciliationService;
    private final ObjectMapper objectMapper;
    private final RefundService refundService;

    @org.springframework.beans.factory.annotation.Autowired
    public PaymentWebhookServiceImpl(RazorpayWebhookVerifier webhookVerifier,
                                     PaymentWebhookEventRepository webhookEventRepository,
                                     PaymentReconciliationService reconciliationService,
                                     ObjectMapper objectMapper,
                                     RefundService refundService) {
        this.webhookVerifier = webhookVerifier;
        this.webhookEventRepository = webhookEventRepository;
        this.reconciliationService = reconciliationService;
        this.objectMapper = objectMapper;
        this.refundService = refundService;
    }

    public PaymentWebhookServiceImpl(RazorpayWebhookVerifier webhookVerifier,
                                     PaymentWebhookEventRepository webhookEventRepository,
                                     PaymentReconciliationService reconciliationService,
                                     ObjectMapper objectMapper) {
        this(webhookVerifier, webhookEventRepository, reconciliationService, objectMapper, null);
    }

    @Override
    public PaymentWebhookEvent handleWebhook(byte[] rawPayloadBytes, String signatureHeader, String eventIdHeader) {
        // 1. Authenticate signature against raw body bytes
        boolean isValid = webhookVerifier.verifyWebhookSignature(rawPayloadBytes, signatureHeader);
        if (!isValid) {
            log.warn("Unauthorized webhook request rejected: Invalid or missing X-Razorpay-Signature header");
            throw new BadRequestException("Invalid webhook signature");
        }

        String payloadHash = webhookVerifier.calculatePayloadHash(rawPayloadBytes);

        // 2. Parse JSON payload
        JsonNode root;
        try {
            root = objectMapper.readTree(rawPayloadBytes);
        } catch (Exception e) {
            log.error("Failed to parse incoming webhook payload as JSON", e);
            throw new BadRequestException("Malformed JSON payload in webhook request");
        }

        String eventId;
        if (eventIdHeader != null && !eventIdHeader.isBlank()) {
            String candidate = eventIdHeader.trim();
            if (!candidate.matches("[A-Za-z0-9_-]{1,128}")) {
                throw new BadRequestException("Invalid Razorpay event ID header");
            }
            eventId = candidate;
        } else {
            eventId = root.has("event_id")
                    ? root.path("event_id").asText(null)
                    : root.path("id").asText(null);
        }
        String eventType = root.path("event").asText("");

        // 3. Extract payment and order details
        String razorpayOrderId = null;
        String razorpayPaymentId = null;
        long amount = 0L;
        String currency = null;
        String errorDescription = null;
        String gatewayRefundId = null;
        String gatewayRefundStatus = null;

        if (eventType.startsWith("payment.")) {
            JsonNode paymentEntity = root.path("payload").path("payment").path("entity");
            razorpayPaymentId = paymentEntity.path("id").asText(null);
            razorpayOrderId = paymentEntity.path("order_id").asText(null);
            amount = paymentEntity.path("amount").asLong(0L);
            String paymentCurrency = paymentEntity.path("currency").asText(null);
            currency = paymentCurrency != null && !paymentCurrency.isBlank() ? paymentCurrency : null;
            errorDescription = paymentEntity.path("error_description").asText(null);
        } else if (eventType.startsWith("refund.")) {
            JsonNode refundEntity = root.path("payload").path("refund").path("entity");
            gatewayRefundId = refundEntity.path("id").asText(null);
            razorpayPaymentId = refundEntity.path("payment_id").asText(null);
            gatewayRefundStatus = refundEntity.path("status").asText(null);
        } else if (eventType.startsWith("order.")) {
            JsonNode orderEntity = root.path("payload").path("order").path("entity");
            JsonNode paymentEntity = root.path("payload").path("payment").path("entity");
            razorpayOrderId = orderEntity.path("id").asText(null);

            // Razorpay's order.paid event includes both order.entity and payment.entity.
            // Use the payment entity for the payment ID and captured amount/currency.
            if (!paymentEntity.isMissingNode() && !paymentEntity.isNull()) {
                razorpayPaymentId = paymentEntity.path("id").asText(null);
                if (razorpayOrderId == null || razorpayOrderId.isBlank()) {
                    razorpayOrderId = paymentEntity.path("order_id").asText(null);
                }
                amount = paymentEntity.path("amount").asLong(0L);
                String paymentCurrency = paymentEntity.path("currency").asText(null);
                String orderCurrency = orderEntity.path("currency").asText(null);
                currency = paymentCurrency != null && !paymentCurrency.isBlank()
                        ? paymentCurrency
                        : (orderCurrency != null && !orderCurrency.isBlank() ? orderCurrency : null);
            } else {
                amount = orderEntity.path("amount_paid").asLong(0L);
                String orderCurrency = orderEntity.path("currency").asText(null);
                currency = orderCurrency != null && !orderCurrency.isBlank() ? orderCurrency : null;
            }
        }

        log.info("Received Razorpay Webhook Event: '{}', Event ID: {}, Order ID: {}, Payment ID: {}",
                eventType, eventId, razorpayOrderId, razorpayPaymentId);

        // 4. Enforce Webhook Idempotency (Deduplication)
        Optional<PaymentWebhookEvent> existingEvent = eventId != null && !eventId.isBlank()
                ? webhookEventRepository.findByEventId(eventId)
                : Optional.empty();
        if (existingEvent.isPresent()
                && existingEvent.get().getPayloadHash() != null
                && !existingEvent.get().getPayloadHash().equals(payloadHash)) {
            throw new BadRequestException("Razorpay event ID was already received with a different payload");
        }
        if (existingEvent.isPresent()
                && existingEvent.get().getProcessingStatus() == WebhookProcessingStatus.PROCESSED) {
            log.info("Webhook Event ID: {} already successfully processed. Returning existing record.", eventId);
            return existingEvent.get();
        }

        if (razorpayOrderId != null && !razorpayOrderId.isBlank()) {
            Optional<PaymentWebhookEvent> existingOrderEvent =
                    webhookEventRepository.findFirstByRazorpayOrderIdAndEventTypeAndProcessingStatus(
                            razorpayOrderId, eventType, WebhookProcessingStatus.PROCESSED);
            if (existingOrderEvent.isPresent()) {
                log.info("Webhook event '{}' for Order ID: {} already processed. Returning existing record.", eventType, razorpayOrderId);
                return existingOrderEvent.get();
            }
        }

        // 5. Initialize Audit Document
        PaymentWebhookEvent auditEvent = existingEvent.orElseGet(() -> PaymentWebhookEvent.builder().build());
        auditEvent.setEventId(eventId);
        auditEvent.setEventType(eventType);
        auditEvent.setRazorpayOrderId(razorpayOrderId);
        auditEvent.setRazorpayPaymentId(razorpayPaymentId);
        auditEvent.setPayloadHash(payloadHash);
        auditEvent.setReceivedAt(Instant.now());
        auditEvent.setProcessingStatus(WebhookProcessingStatus.RECEIVED);
        auditEvent.setProcessingError(null);
        auditEvent.setProcessedAt(null);

        // 6. Dispatch based on event type
        try {
            if (SUCCESS_EVENTS.contains(eventType)) {
                if (razorpayOrderId == null || razorpayOrderId.isBlank()
                        || razorpayPaymentId == null || razorpayPaymentId.isBlank()
                        || amount <= 0) {
                    throw new IllegalStateException("Successful payment webhook is missing mandatory order, payment, amount or currency data");
                }

                Payment reconciled = reconciliationService.reconcilePaymentSuccess(
                        razorpayOrderId, razorpayPaymentId, amount, currency, eventType);
                if (reconciled == null) {
                    throw new IllegalStateException("No internal payment order matches the Razorpay webhook");
                }
                if (reconciled.getFailureReason() != null && !reconciled.getFailureReason().isBlank()) {
                    throw new IllegalStateException("Payment reconciliation rejected the webhook: " + reconciled.getFailureReason());
                }
                if (reconciled.getPaymentStatus() != com.smarttravel.modules.payment.model.PaymentStatus.VERIFIED) {
                    throw new IllegalStateException("Payment was not moved to VERIFIED during webhook reconciliation");
                }
                auditEvent.setProcessingStatus(WebhookProcessingStatus.PROCESSED);
                auditEvent.setProcessedAt(Instant.now());
            } else if (FAILURE_EVENTS.contains(eventType)) {
                if ((razorpayOrderId == null || razorpayOrderId.isBlank())
                        && (razorpayPaymentId == null || razorpayPaymentId.isBlank())) {
                    throw new IllegalStateException("Failed payment webhook is missing order and payment identifiers");
                }
                Payment reconciled = reconciliationService.reconcilePaymentFailure(
                        razorpayOrderId, razorpayPaymentId, errorDescription);
                if (reconciled == null) {
                    throw new IllegalStateException("No internal payment record matches the failed payment webhook");
                }
                auditEvent.setProcessingStatus(WebhookProcessingStatus.PROCESSED);
                auditEvent.setProcessedAt(Instant.now());
            } else if ("refund.processed".equals(eventType)
                    || "refund.failed".equals(eventType)
                    || "refund.reversed".equals(eventType)) {
                if (refundService == null || gatewayRefundId == null || gatewayRefundId.isBlank()
                        || gatewayRefundStatus == null || gatewayRefundStatus.isBlank()) {
                    throw new IllegalStateException("Refund webhook is missing a refund service, refund ID, or provider status");
                }
                refundService.applyGatewayRefundStatus(gatewayRefundId, gatewayRefundStatus);
                auditEvent.setProcessingStatus(WebhookProcessingStatus.PROCESSED);
                auditEvent.setProcessedAt(Instant.now());
            } else {
                log.info("Ignoring unhandled Razorpay webhook event type: {}", eventType);
                auditEvent.setProcessingStatus(WebhookProcessingStatus.IGNORED);
                auditEvent.setProcessedAt(Instant.now());
            }
        } catch (Exception ex) {
            log.error("Error occurred while reconciling webhook event '{}' for order '{}'", eventType, razorpayOrderId, ex);
            auditEvent.setProcessingStatus(WebhookProcessingStatus.FAILED);
            auditEvent.setProcessingError(ex.getMessage());
            auditEvent.setProcessedAt(Instant.now());
        }

        return webhookEventRepository.save(auditEvent);
    }
}
