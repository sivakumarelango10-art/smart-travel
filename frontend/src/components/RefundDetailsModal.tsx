import React from 'react';
import { AlertCircle, CheckCircle2, Clock3, RefreshCw, X } from 'lucide-react';
import { RefundDetails } from '../types/payment';

interface RefundDetailsModalProps {
  bookingReference: string;
  bookingTotal: number;
  bookingType: 'Flight' | 'Hotel';
  refund: RefundDetails | null;
  loading: boolean;
  errorMessage?: string | null;
  onRetry?: () => void;
  onClose: () => void;
}

const formatTimestamp = (value?: string) => {
  if (!value) return 'Awaiting update';
  const date = new Date(value);
  return Number.isNaN(date.getTime())
    ? 'Awaiting update'
    : date.toLocaleString('en-IN', { day: '2-digit', month: 'short', year: 'numeric', hour: '2-digit', minute: '2-digit' });
};

const formatMoney = (amount: number, currency = 'INR') => {
  try {
    return new Intl.NumberFormat('en-IN', { style: 'currency', currency }).format(amount);
  } catch {
    return `₹${Number(amount || 0).toLocaleString('en-IN')}`;
  }
};

const getStatusLabel = (status: RefundDetails['status']) => {
  switch (status) {
    case 'REQUESTED': return 'Pending';
    case 'PROCESSING': return 'Processing';
    case 'COMPLETED': return 'Completed';
    case 'FAILED': return 'Failed';
    case 'REVERSED': return 'Reversed';
    case 'CANCELLED': return 'Cancelled';
    default: return status;
  }
};

const getStatusClass = (status: RefundDetails['status']) => {
  if (status === 'COMPLETED') return 'bg-emerald-500/10 text-emerald-300 border-emerald-500/30';
  if (status === 'FAILED' || status === 'REVERSED' || status === 'CANCELLED') {
    return 'bg-rose-500/10 text-rose-300 border-rose-500/30';
  }
  return 'bg-amber-400/10 text-amber-300 border-amber-400/30';
};

export const RefundDetailsModal: React.FC<RefundDetailsModalProps> = ({
  bookingReference,
  bookingTotal,
  bookingType,
  refund,
  loading,
  errorMessage,
  onRetry,
  onClose,
}) => {
  const requested = refund?.requestedAt;
  const processed = refund?.processedAt;
  const completed = refund?.completedAt;
  const isProcessing = refund?.status === 'PROCESSING' || refund?.status === 'COMPLETED';
  const isCompleted = refund?.status === 'COMPLETED';

  return (
    <div className="fixed inset-0 z-[70] flex items-center justify-center p-4 bg-black/80 backdrop-blur-md">
      <div
        role="dialog"
        aria-modal="true"
        aria-labelledby="refund-details-title"
        className="w-full max-w-lg max-h-[90vh] overflow-y-auto rounded-3xl bg-[#14161F] border border-white/10 p-5 sm:p-6 shadow-2xl space-y-5"
      >
        <div className="flex items-start justify-between gap-4 border-b border-white/10 pb-4">
          <div className="flex items-start gap-3 min-w-0">
            <div className="w-10 h-10 flex-shrink-0 rounded-xl bg-amber-400/10 text-amber-300 flex items-center justify-center">
              <RefreshCw className="w-5 h-5" />
            </div>
            <div className="min-w-0">
              <h2 id="refund-details-title" className="text-base font-extrabold text-white">Refund Details</h2>
              <p className="text-xs text-slate-400 mt-1">{bookingType} booking · <span className="font-mono text-amber-300 break-all">{bookingReference}</span></p>
            </div>
          </div>
          <button type="button" onClick={onClose} aria-label="Close refund details" className="p-2 rounded-lg text-slate-400 hover:text-white hover:bg-white/5">
            <X className="w-4 h-4" />
          </button>
        </div>

        {loading ? (
          <div className="py-10 flex flex-col items-center gap-3 text-slate-400 text-sm">
            <span className="w-7 h-7 rounded-full border-2 border-amber-400/30 border-t-amber-400 animate-spin" />
            Loading refund details…
          </div>
        ) : !refund ? (
          <div className="py-8 text-center space-y-3">
            <AlertCircle className="w-8 h-8 mx-auto text-amber-300" />
            <p className="text-sm font-bold text-white">{errorMessage ? 'Unable to load refund details' : 'Refund record not available'}</p>
            <p className="text-xs text-slate-400 max-w-sm mx-auto break-words">
              {errorMessage || 'A refund may not be applicable, or the record has not been created yet.'}
            </p>
            {errorMessage && onRetry && (
              <button
                type="button"
                onClick={onRetry}
                className="inline-flex items-center justify-center px-4 py-2 rounded-xl bg-white/5 hover:bg-white/10 text-amber-300 text-xs font-bold border border-white/10"
              >
                Try Again
              </button>
            )}
          </div>
        ) : (
          <>
            <section className="rounded-2xl bg-[#181A24] border border-white/10 p-4 space-y-3">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <span className="text-xs text-slate-400">Current status</span>
                <span className={`inline-flex px-3 py-1 rounded-full border text-xs font-bold ${getStatusClass(refund.status)}`}>
                  {getStatusLabel(refund.status)}
                </span>
              </div>
              <div className="flex items-end justify-between gap-3">
                <div className="min-w-0">
                  <p className="text-[10px] uppercase tracking-wider text-slate-500 font-bold">Refund amount</p>
                  <p className="text-2xl font-black text-emerald-300 break-words">{formatMoney(refund.amount, refund.currency)}</p>
                </div>
                <div className="text-right min-w-0">
                  <p className="text-[10px] uppercase tracking-wider text-slate-500 font-bold">Booking total</p>
                  <p className="text-sm font-bold text-white break-words">{formatMoney(bookingTotal)}</p>
                </div>
              </div>
              <div className="pt-3 border-t border-white/10 grid grid-cols-1 sm:grid-cols-2 gap-3 text-xs">
                <div className="min-w-0"><span className="block text-slate-500">Refund reference</span><span className="font-mono font-bold text-white break-all">{refund.refundNumber}</span></div>
                <div className="min-w-0"><span className="block text-slate-500">Reason</span><span className="font-semibold text-slate-200 break-words">{refund.reason?.replace(/_/g, ' ') || 'Not specified'}</span></div>
                {refund.gatewayRefundId && <div className="min-w-0 sm:col-span-2"><span className="block text-slate-500">Gateway reference</span><span className="font-mono text-slate-200 break-all">{refund.gatewayRefundId}</span></div>}
                {refund.description && <div className="min-w-0 sm:col-span-2"><span className="block text-slate-500">Details</span><span className="text-slate-200 break-words">{refund.description}</span></div>}
              </div>
            </section>

            <section className="space-y-3">
              <h3 className="text-xs font-bold uppercase tracking-wider text-slate-400">Refund timeline</h3>
              <div className="space-y-3">
                <div className="flex gap-3 items-start">
                  <CheckCircle2 className="w-5 h-5 flex-shrink-0 text-emerald-400 mt-0.5" />
                  <div className="min-w-0"><p className="text-sm font-bold text-white">Refund requested</p><p className="text-xs text-slate-400">{formatTimestamp(requested)}</p></div>
                </div>
                <div className="flex gap-3 items-start">
                  {isProcessing ? <CheckCircle2 className="w-5 h-5 flex-shrink-0 text-emerald-400 mt-0.5" /> : <Clock3 className="w-5 h-5 flex-shrink-0 text-slate-500 mt-0.5" />}
                  <div className="min-w-0"><p className={`text-sm font-bold ${isProcessing ? 'text-white' : 'text-slate-500'}`}>Processing</p><p className="text-xs text-slate-400">{formatTimestamp(processed)}</p></div>
                </div>
                <div className="flex gap-3 items-start">
                  {isCompleted ? <CheckCircle2 className="w-5 h-5 flex-shrink-0 text-emerald-400 mt-0.5" /> : <Clock3 className="w-5 h-5 flex-shrink-0 text-slate-500 mt-0.5" />}
                  <div className="min-w-0"><p className={`text-sm font-bold ${isCompleted ? 'text-white' : 'text-slate-500'}`}>Completed</p><p className="text-xs text-slate-400">{formatTimestamp(completed)}</p></div>
                </div>
              </div>
            </section>

            {refund.failureReason && (
              <div className="p-3 rounded-xl bg-rose-500/10 border border-rose-500/20 text-xs text-rose-200 break-words">
                {refund.failureReason}
              </div>
            )}
            <p className="text-[11px] text-slate-500">Refund status is retrieved from the server and remains available when you return to your bookings.</p>
          </>
        )}

        <button type="button" onClick={onClose} className="w-full py-2.5 rounded-xl bg-gradient-to-r from-amber-400 to-amber-500 text-black text-xs font-black">
          Close
        </button>
      </div>
    </div>
  );
};
