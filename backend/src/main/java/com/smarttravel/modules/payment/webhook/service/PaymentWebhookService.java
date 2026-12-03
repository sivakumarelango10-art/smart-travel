package com.smarttravel.modules.payment.webhook.service;

import com.smarttravel.modules.payment.webhook.model.PaymentWebhookEvent;

/**
 * Service processing incoming Razorpay webhook payloads.
 */
public interface PaymentWebhookService {

    /**
     * Authenticates and processes a webhook using the provider-issued event ID
     * header when present. The header is used for event-level deduplication.
     */
    PaymentWebhookEvent handleWebhook(byte[] rawPayloadBytes, String signatureHeader, String eventIdHeader);

    /**
     * Backward-compatible overload for callers without the provider event ID header.
     */
    default PaymentWebhookEvent handleWebhook(byte[] rawPayloadBytes, String signatureHeader) {
        return handleWebhook(rawPayloadBytes, signatureHeader, null);
    }
}
