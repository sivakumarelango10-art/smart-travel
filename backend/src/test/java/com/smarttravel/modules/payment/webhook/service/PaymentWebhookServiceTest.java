package com.smarttravel.modules.payment.webhook.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttravel.common.exception.BadRequestException;

import com.smarttravel.modules.payment.service.PaymentReconciliationService;
import com.smarttravel.modules.payment.refund.service.RefundService;
import com.smarttravel.modules.payment.model.Payment;
import com.smarttravel.modules.payment.model.PaymentStatus;
import com.smarttravel.modules.payment.webhook.RazorpayWebhookVerifier;
import com.smarttravel.modules.payment.webhook.model.PaymentWebhookEvent;
import com.smarttravel.modules.payment.webhook.model.WebhookProcessingStatus;
import com.smarttravel.modules.payment.webhook.repository.PaymentWebhookEventRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.charset.StandardCharsets;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PaymentWebhookServiceTest {

    @Mock
    private RazorpayWebhookVerifier webhookVerifier;

    @Mock
    private PaymentWebhookEventRepository webhookEventRepository;

    @Mock
    private PaymentReconciliationService reconciliationService;

    @Mock
    private RefundService refundService;

    private ObjectMapper objectMapper;
    private PaymentWebhookService webhookService;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        webhookService = new PaymentWebhookServiceImpl(
                webhookVerifier,
                webhookEventRepository,
                reconciliationService,
                objectMapper,
                refundService
        );
    }

    @Test
    @DisplayName("Handle Webhook: Invalid signature throws BadRequestException")
    void testHandleWebhook_InvalidSignature() {
        byte[] payload = "{}".getBytes(StandardCharsets.UTF_8);
        when(webhookVerifier.verifyWebhookSignature(payload, "bad_sig")).thenReturn(false);

        assertThatThrownBy(() -> webhookService.handleWebhook(payload, "bad_sig"))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("Invalid webhook signature");
    }

    @Test
    @DisplayName("Handle Webhook: payment.captured event reconciles payment and records PROCESSED event")
    void testHandleWebhook_PaymentCaptured_Success() {
        String json = """
                {
                  "event_id": "evt_12345",
                  "event": "payment.captured",
                  "payload": {
                    "payment": {
                      "entity": {
                        "id": "pay_98765",
                        "order_id": "order_54321",
                        "amount": 575000,
                        "currency": "INR",
                        "status": "captured"
                      }
                    }
                  }
                }
                """;
        byte[] payload = json.getBytes(StandardCharsets.UTF_8);

        when(webhookVerifier.verifyWebhookSignature(payload, "valid_sig")).thenReturn(true);
        when(webhookVerifier.calculatePayloadHash(payload)).thenReturn("abc123hash");
        when(webhookEventRepository.findByEventId("evt_12345")).thenReturn(Optional.empty());
        when(webhookEventRepository.findFirstByRazorpayOrderIdAndEventTypeAndProcessingStatus(
                "order_54321", "payment.captured", WebhookProcessingStatus.PROCESSED)).thenReturn(Optional.empty());
        when(reconciliationService.reconcilePaymentSuccess("order_54321", "pay_98765", 575000L, "INR", "payment.captured"))
                .thenReturn(Payment.builder().paymentStatus(PaymentStatus.VERIFIED).build());
        when(webhookEventRepository.save(any(PaymentWebhookEvent.class))).thenAnswer(i -> i.getArgument(0));

        PaymentWebhookEvent event = webhookService.handleWebhook(payload, "valid_sig");

        assertThat(event).isNotNull();
        assertThat(event.getProcessingStatus()).isEqualTo(WebhookProcessingStatus.PROCESSED);
        assertThat(event.getEventId()).isEqualTo("evt_12345");
        assertThat(event.getEventType()).isEqualTo("payment.captured");
        assertThat(event.getRazorpayOrderId()).isEqualTo("order_54321");
        assertThat(event.getRazorpayPaymentId()).isEqualTo("pay_98765");

        verify(reconciliationService).reconcilePaymentSuccess(
                eq("order_54321"), eq("pay_98765"), eq(575000L), eq("INR"), eq("payment.captured"));
    }

    @Test
    @DisplayName("Handle Webhook: order.paid extracts payment details and uses provider event ID header")
    void testOrderPaidUsesProviderEventIdAndNestedPaymentEntity() {
        String json = """
                {
                  "event": "order.paid",
                  "contains": ["payment", "order"],
                  "payload": {
                    "payment": {
                      "entity": {
                        "id": "pay_order_paid_1",
                        "order_id": "order_order_paid_1",
                        "amount": 575000,
                        "currency": "INR",
                        "status": "captured"
                      }
                    },
                    "order": {
                      "entity": {
                        "id": "order_order_paid_1",
                        "amount_paid": 575000,
                        "currency": "INR",
                        "status": "paid"
                      }
                    }
                  }
                }
                """;
        byte[] payload = json.getBytes(StandardCharsets.UTF_8);
        when(webhookVerifier.verifyWebhookSignature(payload, "valid_sig")).thenReturn(true);
        when(webhookVerifier.calculatePayloadHash(payload)).thenReturn("order-paid-hash");
        when(webhookEventRepository.findByEventId("evt_header_1")).thenReturn(Optional.empty());
        when(webhookEventRepository.findFirstByRazorpayOrderIdAndEventTypeAndProcessingStatus(
                "order_order_paid_1", "order.paid", WebhookProcessingStatus.PROCESSED)).thenReturn(Optional.empty());
        when(reconciliationService.reconcilePaymentSuccess(
                "order_order_paid_1", "pay_order_paid_1", 575000L, "INR", "order.paid"))
                .thenReturn(Payment.builder().paymentStatus(PaymentStatus.VERIFIED).build());
        when(webhookEventRepository.save(any(PaymentWebhookEvent.class))).thenAnswer(i -> i.getArgument(0));

        PaymentWebhookEvent event = webhookService.handleWebhook(payload, "valid_sig", "evt_header_1");

        assertThat(event.getEventId()).isEqualTo("evt_header_1");
        assertThat(event.getRazorpayOrderId()).isEqualTo("order_order_paid_1");
        assertThat(event.getRazorpayPaymentId()).isEqualTo("pay_order_paid_1");
        assertThat(event.getProcessingStatus()).isEqualTo(WebhookProcessingStatus.PROCESSED);
        verify(reconciliationService).reconcilePaymentSuccess(
                "order_order_paid_1", "pay_order_paid_1", 575000L, "INR", "order.paid");
    }

    @Test
    @DisplayName("Handle Webhook: a failed prior event record is reused when provider retries the event")
    void testRetryReusesExistingFailedEventRecord() {
        String json = """
                {
                  "event": "payment.captured",
                  "payload": {
                    "payment": {
                      "entity": {
                        "id": "pay_retry_1",
                        "order_id": "order_retry_1",
                        "amount": 10000,
                        "currency": "INR"
                      }
                    }
                  }
                }
                """;
        byte[] payload = json.getBytes(StandardCharsets.UTF_8);
        PaymentWebhookEvent previous = PaymentWebhookEvent.builder()
                .eventId("evt_retry_1")
                .eventType("payment.captured")
                .processingStatus(WebhookProcessingStatus.FAILED)
                .processingError("temporary database issue")
                .build();

        when(webhookVerifier.verifyWebhookSignature(payload, "valid_sig")).thenReturn(true);
        when(webhookVerifier.calculatePayloadHash(payload)).thenReturn("retry-hash");
        when(webhookEventRepository.findByEventId("evt_retry_1")).thenReturn(Optional.of(previous));
        when(webhookEventRepository.findFirstByRazorpayOrderIdAndEventTypeAndProcessingStatus(
                "order_retry_1", "payment.captured", WebhookProcessingStatus.PROCESSED)).thenReturn(Optional.empty());
        when(reconciliationService.reconcilePaymentSuccess(
                "order_retry_1", "pay_retry_1", 10000L, "INR", "payment.captured"))
                .thenReturn(Payment.builder().paymentStatus(PaymentStatus.VERIFIED).build());
        when(webhookEventRepository.save(any(PaymentWebhookEvent.class))).thenAnswer(i -> i.getArgument(0));

        PaymentWebhookEvent event = webhookService.handleWebhook(payload, "valid_sig", "evt_retry_1");

        assertThat(event).isSameAs(previous);
        assertThat(event.getProcessingStatus()).isEqualTo(WebhookProcessingStatus.PROCESSED);
        assertThat(event.getProcessingError()).isNull();
        assertThat(event.getPayloadHash()).isEqualTo("retry-hash");
    }

    @Test
    @DisplayName("Handle Webhook: payment.failed event reconciles failure and records PROCESSED event")
    void testHandleWebhook_PaymentFailed_Success() {
        String json = """
                {
                  "event_id": "evt_fail_1",
                  "event": "payment.failed",
                  "payload": {
                    "payment": {
                      "entity": {
                        "id": "pay_fail_123",
                        "order_id": "order_54321",
                        "amount": 575000,
                        "currency": "INR",
                        "error_description": "Bank system timeout"
                      }
                    }
                  }
                }
                """;
        byte[] payload = json.getBytes(StandardCharsets.UTF_8);

        when(webhookVerifier.verifyWebhookSignature(payload, "valid_sig")).thenReturn(true);
        when(webhookEventRepository.findByEventId("evt_fail_1")).thenReturn(Optional.empty());
        when(reconciliationService.reconcilePaymentFailure("order_54321", "pay_fail_123", "Bank system timeout"))
                .thenReturn(Payment.builder().paymentStatus(PaymentStatus.FAILED).build());
        when(webhookEventRepository.save(any(PaymentWebhookEvent.class))).thenAnswer(i -> i.getArgument(0));

        PaymentWebhookEvent event = webhookService.handleWebhook(payload, "valid_sig");

        assertThat(event).isNotNull();
        assertThat(event.getProcessingStatus()).isEqualTo(WebhookProcessingStatus.PROCESSED);
        verify(reconciliationService).reconcilePaymentFailure(eq("order_54321"), eq("pay_fail_123"), eq("Bank system timeout"));
    }

    @Test
    @DisplayName("Handle Webhook: payment.authorized must not confirm a booking")
    void testAuthorizedEventIsNotTreatedAsCapturedPayment() {
        String json = """
                {
                  "event_id": "evt_auth_1",
                  "event": "payment.authorized",
                  "payload": {
                    "payment": {
                      "entity": {
                        "id": "pay_auth_123",
                        "order_id": "order_auth_123",
                        "amount": 575000,
                        "currency": "INR"
                      }
                    }
                  }
                }
                """;
        byte[] payload = json.getBytes(StandardCharsets.UTF_8);
        when(webhookVerifier.verifyWebhookSignature(payload, "valid_sig")).thenReturn(true);
        when(webhookEventRepository.save(any(PaymentWebhookEvent.class))).thenAnswer(i -> i.getArgument(0));

        PaymentWebhookEvent event = webhookService.handleWebhook(payload, "valid_sig");

        assertThat(event.getProcessingStatus()).isEqualTo(WebhookProcessingStatus.IGNORED);
        verify(reconciliationService, never()).reconcilePaymentSuccess(anyString(), anyString(), anyLong(), anyString(), anyString());
    }

    @Test
    @DisplayName("Handle Webhook: a success event without an internal payment is marked FAILED")
    void testUnmatchedSuccessEventIsFailedForRetry() {
        String json = """
                {
                  "event_id": "evt_orphan_1",
                  "event": "payment.captured",
                  "payload": {
                    "payment": {
                      "entity": {
                        "id": "pay_orphan_123",
                        "order_id": "order_orphan_123",
                        "amount": 575000,
                        "currency": "INR"
                      }
                    }
                  }
                }
                """;
        byte[] payload = json.getBytes(StandardCharsets.UTF_8);
        when(webhookVerifier.verifyWebhookSignature(payload, "valid_sig")).thenReturn(true);
        when(webhookEventRepository.findByEventId("evt_orphan_1")).thenReturn(Optional.empty());
        when(webhookEventRepository.findFirstByRazorpayOrderIdAndEventTypeAndProcessingStatus(
                "order_orphan_123", "payment.captured", WebhookProcessingStatus.PROCESSED)).thenReturn(Optional.empty());
        when(reconciliationService.reconcilePaymentSuccess(
                "order_orphan_123", "pay_orphan_123", 575000L, "INR", "payment.captured")).thenReturn(null);
        when(webhookEventRepository.save(any(PaymentWebhookEvent.class))).thenAnswer(i -> i.getArgument(0));

        PaymentWebhookEvent event = webhookService.handleWebhook(payload, "valid_sig");

        assertThat(event.getProcessingStatus()).isEqualTo(WebhookProcessingStatus.FAILED);
        assertThat(event.getProcessingError()).contains("No internal payment order");
    }

    @Test
    @DisplayName("Handle Webhook: Duplicate event ID returns existing record without repeating reconciliation")
    void testHandleWebhook_DuplicateEventId() {
        String json = """
                {
                  "event_id": "evt_dup_999",
                  "event": "payment.captured",
                  "payload": {
                    "payment": {
                      "entity": {
                        "id": "pay_98765",
                        "order_id": "order_54321"
                      }
                    }
                  }
                }
                """;
        byte[] payload = json.getBytes(StandardCharsets.UTF_8);

        PaymentWebhookEvent existing = PaymentWebhookEvent.builder()
                .eventId("evt_dup_999")
                .eventType("payment.captured")
                .processingStatus(WebhookProcessingStatus.PROCESSED)
                .build();

        when(webhookVerifier.verifyWebhookSignature(payload, "valid_sig")).thenReturn(true);
        when(webhookEventRepository.findByEventId("evt_dup_999")).thenReturn(Optional.of(existing));

        PaymentWebhookEvent event = webhookService.handleWebhook(payload, "valid_sig");

        assertThat(event).isEqualTo(existing);
        verify(reconciliationService, never()).reconcilePaymentSuccess(anyString(), anyString(), anyLong(), anyString(), anyString());
        verify(webhookEventRepository, never()).save(any());
    }

    @Test
    @DisplayName("Handle Webhook: refund.processed updates the matching local refund")
    void testRefundProcessedWebhookIsReconciled() {
        String json = """
                {
                  "event_id": "evt_refund_1",
                  "event": "refund.processed",
                  "payload": {
                    "refund": {
                      "entity": {
                        "id": "rfnd_12345",
                        "payment_id": "pay_12345",
                        "amount": 10000,
                        "currency": "INR",
                        "status": "processed"
                      }
                    }
                  }
                }
                """;
        byte[] payload = json.getBytes(StandardCharsets.UTF_8);

        when(webhookVerifier.verifyWebhookSignature(payload, "valid_sig")).thenReturn(true);
        when(webhookVerifier.calculatePayloadHash(payload)).thenReturn("refund-payload-hash");
        when(webhookEventRepository.findByEventId("evt_refund_1")).thenReturn(Optional.empty());
        when(webhookEventRepository.save(any(PaymentWebhookEvent.class))).thenAnswer(i -> i.getArgument(0));

        PaymentWebhookEvent event = webhookService.handleWebhook(payload, "valid_sig");

        assertThat(event).isNotNull();
        assertThat(event.getProcessingStatus()).isEqualTo(WebhookProcessingStatus.PROCESSED);
        assertThat(event.getRazorpayPaymentId()).isEqualTo("pay_12345");
        verify(refundService).applyGatewayRefundStatus("rfnd_12345", "processed");
        verify(reconciliationService, never()).reconcilePaymentSuccess(anyString(), anyString(), anyLong(), anyString(), anyString());
    }

    @Test
    @DisplayName("Handle Webhook: refund.failed and refund.reversed update the matching local refund")
    void testRefundFailedAndReversedWebhooksAreReconciled() {
        for (String[] pair : new String[][]{
                {"evt_refund_fail_1", "refund.failed", "rfnd_fail_1", "failed"},
                {"evt_refund_rev_1", "refund.reversed", "rfnd_rev_1", "reversed"}
        }) {
            String json = """
                    {
                      "event_id": "%s",
                      "event": "%s",
                      "payload": {
                        "refund": {
                          "entity": {
                            "id": "%s",
                            "payment_id": "pay_12345",
                            "amount": 10000,
                            "currency": "INR",
                            "status": "%s"
                          }
                        }
                      }
                    }
                    """.formatted(pair[0], pair[1], pair[2], pair[3]);
            byte[] payload = json.getBytes(StandardCharsets.UTF_8);

            when(webhookVerifier.verifyWebhookSignature(payload, "valid_sig")).thenReturn(true);
            when(webhookVerifier.calculatePayloadHash(payload)).thenReturn("hash-" + pair[0]);
            when(webhookEventRepository.findByEventId(pair[0])).thenReturn(Optional.empty());
            when(webhookEventRepository.save(any(PaymentWebhookEvent.class))).thenAnswer(i -> i.getArgument(0));

            PaymentWebhookEvent event = webhookService.handleWebhook(payload, "valid_sig");

            assertThat(event.getProcessingStatus()).isEqualTo(WebhookProcessingStatus.PROCESSED);
            verify(refundService).applyGatewayRefundStatus(pair[2], pair[3]);
        }
    }
}
