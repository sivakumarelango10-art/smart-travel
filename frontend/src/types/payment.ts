export type PaymentStatus = 'PENDING' | 'SUCCESS' | 'FAILED' | 'REFUNDED' | 'EXPIRED';

export type RefundStatus = 'REQUESTED' | 'PROCESSING' | 'COMPLETED' | 'FAILED' | 'REVERSED' | 'CANCELLED';

export interface PaymentOrder {
  paymentId: string;
  razorpayOrderId: string;
  amount: number;
  amountInRupees?: number;
  currency: string;
  keyId?: string;
  razorpayKeyId?: string;
  bookingId?: string;
  bookingReference?: string;
  status: PaymentStatus;
}

export interface PaymentOrderRequest {
  bookingId: string;
  notes?: string;
}

export interface RefundDetails {
  id: string;
  refundNumber: string;
  paymentId: string;
  razorpayPaymentId?: string;
  bookingId: string;
  bookingReference: string;
  userId: string;
  amount: number;
  amountPaise: number;
  currency: string;
  reason: string;
  description?: string;
  status: RefundStatus;
  gatewayRefundId?: string;
  failureReason?: string;
  requestedAt?: string;
  processedAt?: string;
  completedAt?: string;
}
