import React, { useState, useEffect } from 'react';
import { Link } from 'react-router-dom';
import {
  BookmarkCheck,
  Plane,
  Building2,
  RotateCcw,
  ArrowRight,
  RefreshCw,
  XCircle,
  FileText,
  Clock,
  ShieldCheck,
  CheckCircle2,
  X,
  CreditCard,
  Calendar,
  Users,
  BedDouble,
  MapPin,
  Compass,
  AlertCircle,
  Loader2,
  Download
} from 'lucide-react';
import { Booking, RefundDetails } from '../types/api';
import { HotelBooking, HotelRefundCalculation } from '../types/hotel';
import { bookingService } from '../services/bookingService';
import { hotelService } from '../services/hotelService';
import { paymentService } from '../services/paymentService';
import { ticketService } from '../services/ticketService';
import { BookingSkeleton } from '../components/BookingSkeleton';
import { notify } from '../utils/toast';
import { AirlineLogo } from '../components/AirlineLogo';
import { HotelInvoiceModal } from '../components/HotelInvoiceModal';
import { RefundDetailsModal } from '../components/RefundDetailsModal';

export const MyBookingsPage: React.FC = () => {
  const [bookingCategory, setBookingCategory] = useState<'FLIGHTS' | 'HOTELS'>('FLIGHTS');

  // Flight bookings state
  const [bookings, setBookings] = useState<Booking[]>([]);
  const [loading, setLoading] = useState<boolean>(true);
  const [activeTab, setActiveTab] = useState<'ALL' | 'UPCOMING' | 'COMPLETED' | 'CANCELLED'>('ALL');
  const [error, setError] = useState<string | null>(null);

  // Hotel bookings state
  const [hotelBookings, setHotelBookings] = useState<HotelBooking[]>([]);
  const [hotelLoading, setHotelLoading] = useState<boolean>(false);
  const [cancellingHotel, setCancellingHotel] = useState<HotelBooking | null>(null);
  const [hotelRefundPreview, setHotelRefundPreview] = useState<HotelRefundCalculation | null>(null);
  const [hotelCancelReason, setHotelCancelReason] = useState<string>('Personal schedule change');
  const [hotelCancelLoading, setHotelCancelLoading] = useState<boolean>(false);
  const [invoiceModalBooking, setInvoiceModalBooking] = useState<HotelBooking | null>(null);
  const [payingHotelId, setPayingHotelId] = useState<string | null>(null);

  // Flight Cancellation & Refund Modal state
  const [cancellingBooking, setCancellingBooking] = useState<Booking | null>(null);
  const [cancelReason, setCancelReason] = useState<string>('Personal schedule change');
  const [cancelLoading, setCancelLoading] = useState<boolean>(false);
  const [refundInfo, setRefundInfo] = useState<RefundDetails | null>(null);
  const [refundLoading, setRefundLoading] = useState<boolean>(false);
  const [refundError, setRefundError] = useState<string | null>(null);
  const [viewingRefundBooking, setViewingRefundBooking] = useState<Booking | null>(null);
  const [viewingHotelRefundBooking, setViewingHotelRefundBooking] = useState<HotelBooking | null>(null);
  const [downloadingTicketId, setDownloadingTicketId] = useState<string | null>(null);

  const handleDownloadTicket = async (b: Booking) => {
    try {
      setDownloadingTicketId(b.id);
      const blob = await ticketService.downloadTicketByBookingId(b.id);
      const url = window.URL.createObjectURL(blob);
      const a = document.createElement('a');
      a.href = url;
      a.download = `SmartTravel-Ticket-${b.bookingReference}.pdf`;
      document.body.appendChild(a);
      a.click();
      window.URL.revokeObjectURL(url);
      document.body.removeChild(a);
      notify('Ticket Downloaded', `E-Ticket for PNR ${b.bookingReference} downloaded successfully.`, 'SUCCESS');
    } catch (err: any) {
      notify('Download Failed', err?.message || 'Failed to download ticket PDF. Please try again.', 'ERROR');
    } finally {
      setDownloadingTicketId(null);
    }
  };

  const getCheckInState = (b: Booking) => {
    if (b.status === 'CANCELLED' || b.status === 'EXPIRED') {
      return null;
    }

    // State C: Passenger already checked in
    const isCheckedIn = b.status === 'CHECKED_IN' || b.checkedIn || Boolean(b.checkInNumber);
    if (isCheckedIn) {
      return {
        type: 'CHECKED_IN' as const,
        label: 'Check-in Completed',
        subtext: b.checkInNumber ? `Check-in No: ${b.checkInNumber}` : 'Boarding pass is ready for departure',
        buttonText: 'View Boarding Pass',
        url: `/boarding-pass/${b.id}`,
        canAct: true,
      };
    }

    // Departure time calculations
    const depTime = new Date(b.departureTime).getTime();
    const now = Date.now();
    const hoursRemaining = (depTime - now) / (1000 * 60 * 60);
    const minutesRemaining = (depTime - now) / (1000 * 60);

    // Closed: less than 60 mins before departure or departed
    if (minutesRemaining < 60) {
      return {
        type: 'CLOSED' as const,
        label: 'Online Check-in Closed',
        subtext: 'Online window closed (60m prior). Please check in at the airport counter.',
        buttonText: 'Check-in Closed',
        canAct: false,
      };
    }

    // State A: More than 48 hours before departure
    if (hoursRemaining > 48) {
      return {
        type: 'NOT_AVAILABLE' as const,
        label: 'Online Check-in',
        subtext: 'Available 48 hours before departure',
        buttonText: 'Check-in Not Available',
        canAct: false,
      };
    }

    // State B: Within 48 hours before departure
    return {
      type: 'AVAILABLE' as const,
      label: 'Online Check-in',
      subtext: 'Check-in is open! Select seats and generate boarding passes.',
      buttonText: 'Check In Now',
      url: `/check-in/${b.id}`,
      canAct: true,
    };
  };

  const CANCELLATION_REASONS = [
    'Personal schedule change',
    'Medical emergency',
    'Business requirement changed',
    'Found a better fare',
    'Visa / travel document issue',
    'Other',
  ];

  const fetchFlightBookings = async () => {
    try {
      setLoading(true);
      setError(null);
      const res = await bookingService.getMyBookings(0, 50);
      if (res.success && res.data?.content) {
        setBookings(res.data.content);
      } else {
        setBookings([]);
      }
    } catch (err: any) {
      setError(err?.message || 'Failed to load bookings');
    } finally {
      setLoading(false);
    }
  };

  const fetchHotelBookings = async () => {
    try {
      setHotelLoading(true);
      const res = await hotelService.getMyBookings(0, 50);
      setHotelBookings(res.content || []);
    } catch (err: any) {
      console.warn('Failed to load hotel bookings:', err);
    } finally {
      setHotelLoading(false);
    }
  };

  useEffect(() => {
    fetchFlightBookings();
    fetchHotelBookings();
  }, []);

  const handleCancelFlightBooking = async () => {
    if (!cancellingBooking) return;
    try {
      setCancelLoading(true);
      await bookingService.cancelBooking(cancellingBooking.id, cancelReason);
      setCancellingBooking(null);
      notify('Booking Cancelled', `Booking ${cancellingBooking.bookingReference} was cancelled successfully. Refund initiated.`, 'SUCCESS');
      await fetchFlightBookings();
    } catch (err: any) {
      notify('Cancellation Failed', err?.message || 'Please try again.', 'ERROR');
    } finally {
      setCancelLoading(false);
    }
  };

  const handleOpenHotelCancelModal = async (booking: HotelBooking) => {
    setCancellingHotel(booking);
    setHotelRefundPreview(null);
    try {
      const preview = await hotelService.getRefundPreview(booking.id);
      setHotelRefundPreview(preview);
    } catch {
      // preview calculation fallback
    }
  };

  const handleConfirmHotelCancellation = async () => {
    if (!cancellingHotel) return;
    try {
      setHotelCancelLoading(true);
      await hotelService.cancelBooking(cancellingHotel.id, hotelCancelReason);
      setCancellingHotel(null);
      notify('Hotel Booking Cancelled', `Hotel booking ${cancellingHotel.bookingReference} was cancelled.`, 'SUCCESS');
      await fetchHotelBookings();
    } catch (err: any) {
      notify('Hotel Cancellation Failed', err?.message || 'Please try again.', 'ERROR');
    } finally {
      setHotelCancelLoading(false);
    }
  };

  const handleCompletePendingHotelPayment = async (hb: HotelBooking) => {
    try {
      setPayingHotelId(hb.id);
      if (!(window as any).Razorpay) {
        await new Promise<void>((resolve, reject) => {
          const script = document.createElement('script');
          script.src = 'https://checkout.razorpay.com/v1/checkout.js';
          script.async = true;
          script.onload = () => resolve();
          script.onerror = () => reject(new Error('Failed to load Razorpay Checkout SDK'));
          document.body.appendChild(script);
        });
      }

      const orderRes = await paymentService.createPaymentOrder({
        bookingId: hb.id,
        notes: `Hotel booking ${hb.bookingReference}`,
      });
      const order = orderRes.data;
      if (!orderRes.success || !order?.razorpayOrderId) {
        throw new Error(orderRes.message || 'Unable to create Razorpay payment order');
      }

      const rzp = new (window as any).Razorpay({
        key: order.keyId || order.razorpayKeyId || (import.meta.env.VITE_RAZORPAY_KEY_ID as string) || '',
        amount: order.amount,
        currency: order.currency || 'INR',
        name: 'SmartTravel Hotels',
        description: `${hb.hotelName} (${hb.bookingReference})`,
        order_id: order.razorpayOrderId,
        prefill: {
          name: hb.primaryGuestName,
          email: hb.primaryGuestEmail,
          contact: hb.primaryGuestPhone || '9876543210',
        },
        theme: { color: '#F59E0B' },
        modal: {
          ondismiss: () => setPayingHotelId(null),
        },
        handler: async (response: any) => {
          try {
            const verifyRes = await paymentService.verifyPayment({
              razorpayOrderId: response.razorpay_order_id,
              razorpayPaymentId: response.razorpay_payment_id,
              razorpaySignature: response.razorpay_signature,
            });
            if (!verifyRes.success) {
              throw new Error(verifyRes.message || 'Payment verification failed');
            }
            notify('Hotel Payment Confirmed', `Reservation ${hb.bookingReference} is now confirmed!`, 'SUCCESS');
            await fetchHotelBookings();
          } catch (verifyErr: any) {
            notify('Payment Verification Failed', verifyErr?.message || 'Unable to confirm hotel payment.', 'ERROR');
          } finally {
            setPayingHotelId(null);
          }
        },
      });
      rzp.on('payment.failed', (resp: any) => {
        notify('Payment Failed', resp?.error?.description || 'Gateway declined payment.', 'ERROR');
        setPayingHotelId(null);
      });
      rzp.open();
    } catch (err: any) {
      notify('Payment Error', err?.message || 'Could not initiate hotel payment.', 'ERROR');
      setPayingHotelId(null);
    }
  };

  const loadRefundDetails = async (bookingId: string, bookingType: 'Flight' | 'Hotel' = 'Flight') => {
    setRefundLoading(true);
    setRefundInfo(null);
    setRefundError(null);
    try {
      // Flight bookings can repair a missing refund on demand. Hotel cancellations
      // already persist demo refund records and use their dedicated booking endpoint.
      const res = bookingType === 'Flight'
        ? await paymentService.ensureRefundForBooking(bookingId)
        : await hotelService.ensureRefundForBooking(bookingId);
      if (res.success && res.data) {
        setRefundInfo(res.data);
      } else {
        setRefundError(res.message || 'The server could not provide refund details.');
      }
    } catch (err: any) {
      const message = err?.response?.data?.message || err?.response?.data?.detail || err?.message;
      setRefundError(typeof message === 'string' && message.trim()
        ? message
        : 'Unable to retrieve refund details. Please try again.');
    } finally {
      setRefundLoading(false);
    }
  };

  const handleViewFlightRefund = async (booking: Booking) => {
    setViewingRefundBooking(booking);
    setViewingHotelRefundBooking(null);
    await loadRefundDetails(booking.id, 'Flight');
  };

  const handleViewHotelRefund = async (booking: HotelBooking) => {
    setViewingHotelRefundBooking(booking);
    setViewingRefundBooking(null);
    await loadRefundDetails(booking.id, 'Hotel');
  };

  const activeRefundBookingId = viewingRefundBooking?.id ?? viewingHotelRefundBooking?.id;

  useEffect(() => {
    if (!activeRefundBookingId || !refundInfo
      || (refundInfo.status !== 'REQUESTED' && refundInfo.status !== 'PROCESSING')) {
      return;
    }

    let refreshInProgress = false;
    const refreshRefund = async () => {
      if (refreshInProgress) return;
      refreshInProgress = true;
      try {
        const res = viewingHotelRefundBooking
          ? await hotelService.getRefundByBooking(activeRefundBookingId)
          : await paymentService.getRefundByBooking(activeRefundBookingId);
        if (res.success && res.data) setRefundInfo(res.data);
      } catch {
        // Keep the last server-confirmed refund status visible during transient failures.
      } finally {
        refreshInProgress = false;
      }
    };

    const intervalId = window.setInterval(() => { void refreshRefund(); }, 5000);
    return () => window.clearInterval(intervalId);
  }, [activeRefundBookingId, viewingHotelRefundBooking, refundInfo?.status]);

  const filteredFlightBookings = bookings.filter((b) => {
    const now = new Date().getTime();
    const depTime = new Date(b.departureTime).getTime();

    if (activeTab === 'UPCOMING') {
      return (b.status === 'CONFIRMED' || b.status === 'CHECKED_IN') && depTime >= now;
    }
    if (activeTab === 'COMPLETED') {
      return (b.status === 'CONFIRMED' || b.status === 'CHECKED_IN') && depTime < now;
    }
    if (activeTab === 'CANCELLED') {
      return b.status === 'CANCELLED';
    }
    return true;
  });

  const filteredHotelBookings = hotelBookings.filter((hb) => {
    const today = new Date().toISOString().split('T')[0];

    if (activeTab === 'UPCOMING') {
      // PENDING bookings need payment — show them as "upcoming action needed"
      return (hb.status === 'CONFIRMED' && hb.checkInDate >= today) || hb.status === 'PENDING';
    }
    if (activeTab === 'COMPLETED') {
      return hb.status === 'CONFIRMED' && hb.checkOutDate < today;
    }
    if (activeTab === 'CANCELLED') {
      return hb.status === 'CANCELLED' || hb.status === 'REFUNDED' || hb.status === 'EXPIRED';
    }
    return true;
  });

  return (
    <div className="space-y-6 pb-16 max-w-5xl mx-auto">
      {/* 1. HEADER */}
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div>
          <div className="inline-flex items-center gap-2 px-3 py-1 rounded-full bg-amber-400/10 border border-amber-400/20 text-amber-400 text-xs font-bold shadow-glow-gold mb-2">
            <BookmarkCheck className="w-3.5 h-3.5" />
            <span>Manage Your Travel Reservations</span>
          </div>
          <h1 className="text-2xl sm:text-3xl font-black text-white tracking-tight">
            My Trips & Reservations
          </h1>
          <p className="text-xs text-slate-400 mt-1">
            Access boarding passes, hotel reservation vouchers, and manage cancellations with automated refund processing.
          </p>
        </div>

        <button
          type="button"
          onClick={() => { fetchFlightBookings(); fetchHotelBookings(); }}
          className="p-2.5 rounded-xl bg-[#14161F] hover:bg-[#181A22] text-slate-300 hover:text-amber-400 border border-white/10 text-xs font-bold flex items-center gap-2 transition cursor-pointer"
          title="Refresh Bookings"
        >
          <RefreshCw className="w-4 h-4 text-amber-400" />
          <span>Refresh</span>
        </button>
      </div>

      {/* 2. CATEGORY SWITCHER (FLIGHTS VS HOTELS) */}
      <div className="flex items-center gap-2 p-1.5 rounded-2xl bg-[#14161F] border border-white/10 w-fit">
        <button
          type="button"
          onClick={() => setBookingCategory('FLIGHTS')}
          className={`flex items-center gap-2 px-5 py-2.5 rounded-xl text-xs font-extrabold transition cursor-pointer ${
            bookingCategory === 'FLIGHTS'
              ? 'bg-gradient-to-r from-amber-400 to-amber-500 text-black shadow-glow-gold'
              : 'text-slate-400 hover:text-white'
          }`}
        >
          <Plane className="w-4 h-4" />
          <span>Flight Bookings ({bookings.length})</span>
        </button>
        <button
          type="button"
          onClick={() => setBookingCategory('HOTELS')}
          className={`flex items-center gap-2 px-5 py-2.5 rounded-xl text-xs font-extrabold transition cursor-pointer ${
            bookingCategory === 'HOTELS'
              ? 'bg-gradient-to-r from-amber-400 to-amber-500 text-black shadow-glow-gold'
              : 'text-slate-400 hover:text-white'
          }`}
        >
          <Building2 className="w-4 h-4" />
          <span>Hotels & Stays ({hotelBookings.length})</span>
        </button>
      </div>

      {/* 3. STATUS FILTER TABS */}
      <div className="flex items-center gap-2 border-b border-white/10 pb-3 overflow-x-auto scrollbar-none text-xs font-bold">
        {[
          {
            id: 'ALL',
            label: `All ${bookingCategory === 'FLIGHTS' ? 'Trips' : 'Stays'} (${
              bookingCategory === 'FLIGHTS' ? bookings.length : hotelBookings.length
            })`,
          },
          {
            id: 'UPCOMING',
            label: `Upcoming (${
              bookingCategory === 'FLIGHTS'
                ? bookings.filter(
                    (b) => (b.status === 'CONFIRMED' || b.status === 'CHECKED_IN') && new Date(b.departureTime).getTime() >= Date.now()
                  ).length
                : hotelBookings.filter((hb) => hb.status === 'CONFIRMED' && hb.checkInDate >= new Date().toISOString().split('T')[0]).length
            })`,
          },
          {
            id: 'COMPLETED',
            label: `Completed (${
              bookingCategory === 'FLIGHTS'
                ? bookings.filter(
                    (b) => (b.status === 'CONFIRMED' || b.status === 'CHECKED_IN') && new Date(b.departureTime).getTime() < Date.now()
                  ).length
                : hotelBookings.filter((hb) => hb.status === 'CONFIRMED' && hb.checkOutDate < new Date().toISOString().split('T')[0]).length
            })`,
          },
          {
            id: 'CANCELLED',
            label: `Cancelled (${
              bookingCategory === 'FLIGHTS'
                ? bookings.filter((b) => b.status === 'CANCELLED').length
                : hotelBookings.filter((hb) => hb.status === 'CANCELLED' || hb.status === 'REFUNDED').length
            })`,
          },
        ].map((tab) => (
          <button
            key={tab.id}
            type="button"
            onClick={() => setActiveTab(tab.id as any)}
            className={`px-4 py-2 rounded-xl transition cursor-pointer ${
              activeTab === tab.id
                ? 'bg-[#1E222E] text-amber-400 border border-amber-400/30 shadow-glow-gold'
                : 'bg-[#14161F] text-slate-400 hover:text-white border border-white/10'
            }`}
          >
            {tab.label}
          </button>
        ))}
      </div>

      {/* 4. FLIGHTS CONTENT */}
      {bookingCategory === 'FLIGHTS' && (
        <>
          {loading ? (
            <div className="space-y-4">
              {[1, 2, 3].map((i) => (
                <BookingSkeleton key={i} />
              ))}
            </div>
          ) : error ? (
            <div className="p-12 rounded-2xl bg-[#14161F] border border-white/10 text-center space-y-4 shadow-xl">
              <div className="w-12 h-12 rounded-2xl bg-rose-500/15 text-rose-400 border border-rose-500/30 flex items-center justify-center mx-auto">
                <XCircle className="w-6 h-6" />
              </div>
              <h3 className="font-bold text-white text-base">Unable to Load Bookings</h3>
              <p className="text-xs text-slate-400 max-w-sm mx-auto">{error}</p>
              <button
                onClick={fetchFlightBookings}
                className="px-4 py-2 rounded-xl bg-gradient-to-r from-amber-400 to-amber-500 text-black text-xs font-extrabold transition shadow-glow-gold"
              >
                Try Again
              </button>
            </div>
          ) : filteredFlightBookings.length === 0 ? (
            <div className="p-16 rounded-2xl bg-[#14161F] border border-white/10 text-center space-y-4 shadow-xl">
              <div className="w-14 h-14 rounded-2xl bg-amber-400/10 text-amber-400 border border-amber-400/20 flex items-center justify-center mx-auto shadow-glow-gold">
                <Plane className="w-7 h-7 transform -rotate-45" />
              </div>
              <div className="space-y-1">
                <h3 className="font-black text-white text-lg">No Flight Bookings Found</h3>
                <p className="text-xs text-slate-400 max-w-sm mx-auto">
                  Ready to explore? Book cheap domestic and international flights today.
                </p>
              </div>
              <Link
                to="/flights"
                className="inline-flex items-center gap-2 px-5 py-2.5 rounded-xl bg-gradient-to-r from-amber-400 to-amber-500 text-black font-extrabold text-xs shadow-glow-gold transition"
              >
                <span>Search Flights Now</span>
                <ArrowRight className="w-4 h-4" />
              </Link>
            </div>
          ) : (
            <div className="space-y-4">
              {filteredFlightBookings.map((b) => {
                const isConfirmed = b.status === 'CONFIRMED';
                const isCheckedIn = b.status === 'CHECKED_IN';

                return (
                  <div
                    key={b.id}
                    className="p-6 rounded-2xl bg-[#14161F] border border-white/10 hover:border-amber-500/30 hover:shadow-card-hover space-y-5 transition-all duration-300"
                  >
                    {/* Header Row */}
                    <div className="flex flex-wrap items-center justify-between gap-4 pb-4 border-b border-white/10">
                      <div className="flex items-center gap-3">
                        <AirlineLogo airline={b.airline} size="md" />
                        <div>
                          <h3 className="font-bold text-white text-base leading-snug">{b.airline}</h3>
                          <div className="flex items-center gap-2 text-xs text-slate-400 mt-0.5">
                            <span className="font-mono text-amber-400 font-bold bg-[#181A22] px-1.5 py-0.2 rounded border border-white/10">
                              {b.flightNumber}
                            </span>
                            <span className="text-white/20">•</span>
                            <span>PNR: <strong className="font-mono text-amber-400 font-bold">{b.bookingReference}</strong></span>
                          </div>
                        </div>
                      </div>

                      <div className="flex items-center gap-2">
                        <span
                          className={`text-xs font-bold px-3 py-1 rounded-full ${
                            isConfirmed
                              ? 'bg-emerald-500/10 text-emerald-400 border border-emerald-500/20'
                              : isCheckedIn
                              ? 'bg-amber-400/10 text-amber-400 border border-amber-400/20'
                              : 'bg-rose-500/10 text-rose-400 border border-rose-500/20'
                          }`}
                        >
                          {b.status}
                        </span>
                      </div>
                    </div>

                    {/* Timings & Route */}
                    <div className="grid grid-cols-1 sm:grid-cols-3 gap-6 items-center text-center sm:text-left">
                      <div>
                        <p className="text-2xl font-black text-white whitespace-nowrap">
                          {new Date(b.departureTime).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit', hour12: true })}
                        </p>
                        <p className="text-sm font-black text-amber-400 mt-1">{b.departureAirport.code}</p>
                        <p className="text-xs text-slate-400">{b.departureAirport.city}</p>
                      </div>

                      <div className="flex flex-col items-center px-2">
                        <span className="text-xs text-slate-400 font-semibold">
                          {Math.floor(b.durationMinutes / 60)}h {b.durationMinutes % 60 > 0 ? `${b.durationMinutes % 60}m` : '00m'}
                        </span>
                        <div className="w-full flex items-center my-2">
                          <div className="h-0.5 w-full bg-white/10 relative">
                            <div className="absolute -top-1.5 left-1/2 transform -translate-x-1/2 w-3 h-3 rounded-full bg-amber-400 flex items-center justify-center shadow-glow-gold">
                              <Plane className="w-2 h-2 text-black transform rotate-45" />
                            </div>
                          </div>
                        </div>
                        <span className="text-[10px] font-bold text-amber-400 uppercase tracking-wider px-2 py-0.5 rounded-full bg-amber-400/10 border border-amber-400/20">
                          {b.cabinClass.replace('_', ' ')}
                        </span>
                      </div>

                      <div className="text-left sm:text-right">
                        <p className="text-2xl font-black text-white whitespace-nowrap">
                          {new Date(b.arrivalTime).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit', hour12: true })}
                        </p>
                        <p className="text-sm font-black text-amber-400 mt-1">{b.arrivalAirport.code}</p>
                        <p className="text-xs text-slate-400">{b.arrivalAirport.city}</p>
                      </div>
                    </div>

                    {/* Travelers & Passenger Seat Numbers */}
                    {b.passengers && b.passengers.length > 0 && (
                      <div className="pt-3 border-t border-white/5 space-y-2">
                        <div className="flex items-center gap-1.5 text-[11px] font-bold text-slate-400 uppercase tracking-wider">
                          <Users className="w-3.5 h-3.5 text-amber-400" />
                          <span>Passenger Details & Seats</span>
                        </div>
                        <div className="flex flex-wrap gap-2">
                          {b.passengers.map((pax, pIdx) => (
                            <div
                              key={pIdx}
                              className="inline-flex items-center gap-2 px-3 py-1.5 rounded-xl bg-[#181A22] border border-white/10 text-xs shadow-sm"
                            >
                              <span className="font-semibold text-white">
                                {pax.title ? `${pax.title} ` : ''}{pax.firstName} {pax.lastName}
                              </span>
                              <span className="text-white/20">•</span>
                              <span className="font-mono font-bold text-amber-400 bg-amber-400/10 px-2 py-0.5 rounded-md border border-amber-400/20 flex items-center gap-1">
                                Seat: {pax.seatNumber ? pax.seatNumber : 'Pending Check-in'}
                              </span>
                            </div>
                          ))}
                        </div>
                      </div>
                    )}

                    {/* Online Check-in Status Banner */}
                    {(() => {
                      const checkInInfo = getCheckInState(b);
                      if (!checkInInfo) return null;

                      return (
                        <div className="p-4 rounded-xl bg-[#10121A] border border-white/10 flex flex-wrap items-center justify-between gap-4">
                          <div className="flex items-center gap-3">
                            <div
                              className={`w-9 h-9 rounded-xl flex items-center justify-center shrink-0 ${
                                checkInInfo.type === 'CHECKED_IN'
                                  ? 'bg-emerald-500/15 text-emerald-400 border border-emerald-500/30'
                                  : checkInInfo.type === 'AVAILABLE'
                                  ? 'bg-amber-400/15 text-amber-400 border border-amber-400/30'
                                  : 'bg-white/5 text-slate-500 border border-white/10'
                              }`}
                            >
                              {checkInInfo.type === 'CHECKED_IN' ? (
                                <CheckCircle2 className="w-5 h-5" />
                              ) : (
                                <Plane className="w-5 h-5 transform -rotate-45" />
                              )}
                            </div>
                            <div>
                              <div className="flex items-center gap-2">
                                <span className="font-extrabold text-white text-sm">{checkInInfo.label}</span>
                                {checkInInfo.type === 'CHECKED_IN' && (
                                  <span className="px-2 py-0.5 rounded-full text-[10px] font-black bg-emerald-500/15 text-emerald-400 border border-emerald-500/30">
                                    COMPLETED
                                  </span>
                                )}
                              </div>
                              <p className="text-xs text-slate-400 mt-0.5">{checkInInfo.subtext}</p>
                            </div>
                          </div>

                          <div>
                            {checkInInfo.type === 'CHECKED_IN' ? (
                              <Link
                                to={checkInInfo.url!}
                                className="px-4 py-2 rounded-xl bg-gradient-to-r from-emerald-500 to-teal-500 hover:from-emerald-400 hover:to-teal-400 text-white font-black text-xs flex items-center gap-1.5 shadow-lg shadow-emerald-500/20 transition cursor-pointer"
                              >
                                <FileText className="w-3.5 h-3.5" />
                                <span>{checkInInfo.buttonText}</span>
                              </Link>
                            ) : checkInInfo.type === 'AVAILABLE' ? (
                              <Link
                                to={checkInInfo.url!}
                                className="px-4 py-2 rounded-xl bg-gradient-to-r from-amber-400 to-amber-500 hover:from-amber-300 hover:to-amber-400 text-black font-black text-xs flex items-center gap-1.5 shadow-glow-gold transition cursor-pointer"
                              >
                                <Plane className="w-3.5 h-3.5 transform -rotate-45" />
                                <span>{checkInInfo.buttonText}</span>
                              </Link>
                            ) : (
                              <button
                                type="button"
                                disabled
                                className="px-4 py-2 rounded-xl bg-white/5 border border-white/10 text-slate-500 font-bold text-xs cursor-not-allowed opacity-75"
                              >
                                {checkInInfo.buttonText}
                              </button>
                            )}
                          </div>
                        </div>
                      );
                    })()}

                    {/* Action Footer */}
                    <div className="pt-4 border-t border-white/10 flex flex-wrap items-center justify-between gap-3">
                      <div>
                        <span className="text-[10px] text-slate-400 block font-medium">Total Fare Paid</span>
                        <span className="text-2xl font-black text-amber-400 tracking-tight">
                          ₹{b.totalAmount.toLocaleString('en-IN')}
                        </span>
                      </div>

                      <div className="flex flex-wrap items-center gap-2">
                        {/* Download Ticket PDF Button */}
                        {b.status !== 'CANCELLED' && (
                          <button
                            type="button"
                            disabled={downloadingTicketId === b.id}
                            onClick={() => handleDownloadTicket(b)}
                            className="px-3.5 py-2 rounded-xl bg-amber-400/10 hover:bg-amber-400/20 text-amber-400 border border-amber-400/30 text-xs font-bold flex items-center gap-1.5 transition cursor-pointer disabled:opacity-50"
                            title="Download official PDF ticket"
                          >
                            {downloadingTicketId === b.id ? (
                              <Loader2 className="w-3.5 h-3.5 animate-spin text-amber-400" />
                            ) : (
                              <Download className="w-3.5 h-3.5 text-amber-400" />
                            )}
                            <span>{downloadingTicketId === b.id ? 'Downloading...' : 'Download Ticket (PDF)'}</span>
                          </button>
                        )}

                        {/* View Ticket Link */}
                        <Link
                          to={`/ticket/${b.id}`}
                          className="px-3.5 py-2 rounded-xl bg-[#181A22] hover:bg-[#1F222E] text-slate-300 text-xs font-bold flex items-center gap-1.5 border border-white/10 transition"
                        >
                          <FileText className="w-3.5 h-3.5 text-slate-400" />
                          <span>View Ticket</span>
                        </Link>

                        {b.status === 'CONFIRMED' && (
                          <button
                            type="button"
                            onClick={() => setCancellingBooking(b)}
                            className="px-3.5 py-2 rounded-xl bg-rose-500/10 hover:bg-rose-500/20 text-rose-400 text-xs font-bold border border-rose-500/20 transition cursor-pointer"
                          >
                            Cancel Flight
                          </button>
                        )}
                        {b.status === 'CANCELLED' && (
                          <button
                            type="button"
                            onClick={() => handleViewFlightRefund(b)}
                            className="px-3.5 py-2 rounded-xl bg-emerald-500/10 hover:bg-emerald-500/20 text-emerald-400 text-xs font-bold border border-emerald-500/20 flex items-center gap-1.5 transition cursor-pointer"
                          >
                            <RotateCcw className="w-3.5 h-3.5" />
                            <span>View Refund</span>
                          </button>
                        )}
                      </div>
                    </div>
                  </div>
                );
              })}
            </div>
          )}
        </>
      )}

      {/* 5. HOTELS & STAYS CONTENT */}
      {bookingCategory === 'HOTELS' && (
        <>
          {hotelLoading ? (
            <div className="space-y-4">
              {[1, 2, 3].map((i) => (
                <BookingSkeleton key={i} />
              ))}
            </div>
          ) : filteredHotelBookings.length === 0 ? (
            <div className="p-16 rounded-2xl bg-[#14161F] border border-white/10 text-center space-y-4 shadow-xl">
              <div className="w-14 h-14 rounded-2xl bg-amber-400/10 text-amber-400 border border-amber-400/20 flex items-center justify-center mx-auto shadow-glow-gold">
                <Building2 className="w-7 h-7" />
              </div>
              <div className="space-y-1">
                <h3 className="font-black text-white text-lg">No Hotel Reservations Found</h3>
                <p className="text-xs text-slate-400 max-w-sm mx-auto">
                  Explore luxury palaces, beachside resorts, and city hotels with 360° virtual tours.
                </p>
              </div>
              <Link
                to="/hotels"
                className="inline-flex items-center gap-2 px-5 py-2.5 rounded-xl bg-gradient-to-r from-amber-400 to-amber-500 text-black font-extrabold text-xs shadow-glow-gold transition"
              >
                <span>Browse Hotels & Stays</span>
                <ArrowRight className="w-4 h-4" />
              </Link>
            </div>
          ) : (
            <div className="space-y-4">
              {filteredHotelBookings.map((hb) => {
                const isPending   = hb.status === 'PENDING';
                const isConfirmed = hb.status === 'CONFIRMED';
                const isCancelled = hb.status === 'CANCELLED' || hb.status === 'REFUNDED';

                return (
                  <div
                    key={hb.id}
                    className="p-6 rounded-2xl bg-[#14161F] border border-white/10 hover:border-amber-500/30 hover:shadow-card-hover space-y-5 transition-all duration-300"
                  >
                    {/* Hotel Header Row */}
                    <div className="flex flex-wrap items-center justify-between gap-4 pb-4 border-b border-white/10">
                      <div className="flex items-center gap-3">
                        <div className="w-12 h-12 rounded-xl bg-[#181A24] border border-white/10 overflow-hidden flex-shrink-0 flex items-center justify-center">
                          {hb.hotelImageUrl ? (
                            <img src={hb.hotelImageUrl} alt={hb.hotelName} className="w-full h-full object-cover" />
                          ) : (
                            <Building2 className="w-6 h-6 text-amber-400" />
                          )}
                        </div>
                        <div>
                          <h3 className="font-bold text-white text-base leading-snug">{hb.hotelName}</h3>
                          <div className="flex items-center gap-2 text-xs text-slate-400 mt-0.5">
                            <span className="text-amber-400 font-semibold">{hb.hotelCity}</span>
                            <span className="text-white/20">•</span>
                            <span>PNR: <strong className="font-mono text-amber-400 font-bold">{hb.bookingReference}</strong></span>
                          </div>
                        </div>
                      </div>

                      <div className="flex items-center gap-2">
                        <span
                          className={`text-xs font-bold px-3 py-1 rounded-full ${
                            isPending
                              ? 'bg-amber-400/15 text-amber-300 border border-amber-400/30'
                              : isConfirmed
                              ? 'bg-emerald-500/10 text-emerald-400 border border-emerald-500/20'
                              : 'bg-rose-500/10 text-rose-400 border border-rose-500/20'
                          }`}
                        >
                          {isPending ? '⏳ Payment Pending' : isConfirmed ? '✅ Confirmed' : hb.status}
                        </span>
                      </div>
                    </div>

                    {/* Room & Stay Details */}
                    <div className="grid grid-cols-1 sm:grid-cols-3 gap-6 items-center text-center sm:text-left">
                      <div>
                        <span className="text-[10px] uppercase font-bold text-amber-400 tracking-wider">Check-in</span>
                        <p className="text-lg font-black text-white mt-0.5">{hb.checkInDate}</p>
                        <p className="text-xs text-slate-400">Primary Guest: {hb.primaryGuestName}</p>
                      </div>

                      <div className="flex flex-col items-center px-2">
                        <span className="text-xs text-slate-400 font-semibold">
                          {hb.nights} Night{hb.nights > 1 ? 's' : ''} Stay
                        </span>
                        <div className="w-full flex items-center my-2">
                          <div className="h-0.5 w-full bg-white/10 relative">
                            <div className="absolute -top-1.5 left-1/2 transform -translate-x-1/2 w-3 h-3 rounded-full bg-amber-400 flex items-center justify-center shadow-glow-gold">
                              <Building2 className="w-2 h-2 text-black" />
                            </div>
                          </div>
                        </div>
                        <span className="text-[10px] font-bold text-amber-400 uppercase tracking-wider px-2 py-0.5 rounded-full bg-amber-400/10 border border-amber-400/20">
                          {hb.roomTypeName || hb.roomCategory}
                        </span>
                      </div>

                      <div className="text-left sm:text-right">
                        <span className="text-[10px] uppercase font-bold text-amber-400 tracking-wider">Check-out</span>
                        <p className="text-lg font-black text-white mt-0.5">{hb.checkOutDate}</p>
                        <p className="text-xs text-slate-400">{hb.guestCount} Guests, {hb.roomCount} Room</p>
                      </div>
                    </div>

                    {/* Action Footer */}
                    <div className="pt-4 border-t border-white/10 flex flex-wrap items-center justify-between gap-3">
                      <div>
                        <span className="text-[10px] text-slate-400 block font-medium">
                          {isPending ? 'Total Amount Due' : 'Total Paid (Taxes Included)'}
                        </span>
                        <span className={`text-2xl font-black tracking-tight ${
                          isPending ? 'text-amber-300' : 'text-amber-400'
                        }`}>
                          ₹{hb.totalAmount.toLocaleString('en-IN')}
                        </span>
                      </div>

                      <div className="flex flex-wrap items-center gap-2">
                        {/* Complete Payment CTA for PENDING bookings */}
                        {isPending && (
                          <button
                            type="button"
                            disabled={payingHotelId === hb.id}
                            onClick={() => handleCompletePendingHotelPayment(hb)}
                            className="px-4 py-2 rounded-xl bg-gradient-to-r from-amber-400 to-amber-500 hover:from-amber-300 hover:to-amber-400 text-black font-extrabold text-xs flex items-center gap-1.5 shadow-glow-gold transition-transform hover:scale-105 cursor-pointer disabled:opacity-50"
                          >
                            {payingHotelId === hb.id ? (
                              <Loader2 className="w-3.5 h-3.5 animate-spin" />
                            ) : (
                              <CreditCard className="w-3.5 h-3.5" />
                            )}
                            <span>{payingHotelId === hb.id ? 'Opening Razorpay...' : 'Complete Payment'}</span>
                          </button>
                        )}

                        {isPending && (
                          <button
                            type="button"
                            onClick={() => handleOpenHotelCancelModal(hb)}
                            className="px-3.5 py-2 rounded-xl bg-rose-500/10 hover:bg-rose-500/20 text-rose-400 text-xs font-bold border border-rose-500/20 transition cursor-pointer"
                          >
                            Release Hold
                          </button>
                        )}

                        <Link
                          to={`/hotels/${hb.hotelId}`}
                          className="px-3.5 py-2 rounded-xl bg-[#181A22] hover:bg-[#1F222E] text-slate-300 text-xs font-bold flex items-center gap-1.5 border border-white/10 transition"
                        >
                          <Compass className="w-3.5 h-3.5 text-amber-400" />
                          <span>View Property / 360°</span>
                        </Link>

                        {isConfirmed && (
                          <button
                            type="button"
                            onClick={() => setInvoiceModalBooking(hb)}
                            className="px-3.5 py-2 rounded-xl bg-amber-400/10 hover:bg-amber-400/20 text-amber-300 text-xs font-bold flex items-center gap-1.5 border border-amber-400/20 transition cursor-pointer"
                          >
                            <FileText className="w-3.5 h-3.5 text-amber-400" />
                            <span>View Tax Bill</span>
                          </button>
                        )}
                        {isConfirmed && (
                          <button
                            type="button"
                            onClick={() => handleOpenHotelCancelModal(hb)}
                            className="px-3.5 py-2 rounded-xl bg-rose-500/10 hover:bg-rose-500/20 text-rose-400 text-xs font-bold border border-rose-500/20 transition cursor-pointer"
                          >
                            Cancel Reservation
                          </button>
                        )}
                        {isCancelled && (
                          <div className="flex flex-wrap items-center gap-2">
                            {typeof hb.refundAmount === 'number' && hb.refundAmount > 0 && (
                              <div className="px-3 py-1.5 rounded-xl bg-emerald-500/10 text-emerald-400 border border-emerald-500/20 text-xs font-bold">
                                Refund ₹{hb.refundAmount.toLocaleString()}
                              </div>
                            )}
                            <button
                              type="button"
                              onClick={() => handleViewHotelRefund(hb)}
                              className="px-3.5 py-2 rounded-xl bg-emerald-500/10 hover:bg-emerald-500/20 text-emerald-300 text-xs font-bold border border-emerald-500/20 flex items-center gap-1.5 transition cursor-pointer"
                            >
                              <RotateCcw className="w-3.5 h-3.5" />
                              <span>{typeof hb.refundAmount === 'number' && hb.refundAmount > 0 ? 'View Refund Status' : 'Check Refund Details'}</span>
                            </button>
                          </div>
                        )}
                      </div>
                    </div>
                  </div>
                );
              })}
            </div>
          )}
        </>
      )}

      {/* Flight Cancellation Modal */}
      {cancellingBooking && (
        <div className="fixed inset-0 z-50 flex items-center justify-center p-4 bg-black/80 backdrop-blur-md animate-fade-in">
          <div className="w-full max-w-md rounded-3xl bg-[#14161F] border border-white/10 p-6 shadow-2xl space-y-5">
            <div className="flex items-center justify-between border-b border-white/10 pb-3">
              <div className="flex items-center gap-2">
                <AlertCircle className="w-5 h-5 text-rose-400" />
                <h3 className="text-base font-bold text-white">Confirm Flight Cancellation</h3>
              </div>
              <button
                type="button"
                onClick={() => setCancellingBooking(null)}
                className="p-1 rounded-lg text-slate-400 hover:text-white cursor-pointer"
              >
                <X className="w-4 h-4" />
              </button>
            </div>

            <p className="text-xs text-slate-300">
              Are you sure you want to cancel booking <strong className="text-amber-400 font-mono">{cancellingBooking.bookingReference}</strong> ({cancellingBooking.airline} {cancellingBooking.flightNumber})?
            </p>

            <div>
              <label className="block text-xs font-semibold text-slate-400 mb-1.5">Reason for Cancellation</label>
              <select
                value={cancelReason}
                onChange={(e) => setCancelReason(e.target.value)}
                className="w-full px-3.5 py-2.5 rounded-xl bg-[#181A22] border border-white/10 text-white text-xs focus:outline-none focus:border-amber-400"
              >
                {CANCELLATION_REASONS.map((r) => (
                  <option key={r} value={r}>{r}</option>
                ))}
              </select>
            </div>

            <div className="flex items-center gap-3 pt-2">
              <button
                type="button"
                disabled={cancelLoading}
                onClick={handleCancelFlightBooking}
                className="flex-1 py-2.5 rounded-xl bg-rose-600 hover:bg-rose-700 text-white font-bold text-xs shadow-sm transition disabled:opacity-50 cursor-pointer"
              >
                {cancelLoading ? 'Cancelling...' : 'Confirm Cancellation'}
              </button>

              <button
                type="button"
                onClick={() => setCancellingBooking(null)}
                className="px-4 py-2.5 rounded-xl bg-[#181A22] hover:bg-[#1F222E] text-slate-300 text-xs font-bold transition border border-white/10 cursor-pointer"
              >
                Keep Booking
              </button>
            </div>
          </div>
        </div>
      )}

      {/* Hotel Cancellation Modal */}
      {cancellingHotel && (
        <div className="fixed inset-0 z-50 flex items-center justify-center p-4 bg-black/80 backdrop-blur-md animate-fade-in">
          <div className="w-full max-w-md rounded-3xl bg-[#14161F] border border-white/10 p-6 shadow-2xl space-y-5">
            <div className="flex items-center justify-between border-b border-white/10 pb-3">
              <div className="flex items-center gap-2">
                <AlertCircle className="w-5 h-5 text-rose-400" />
                <h3 className="text-base font-bold text-white">Cancel Hotel Reservation</h3>
              </div>
              <button
                type="button"
                onClick={() => setCancellingHotel(null)}
                className="p-1 rounded-lg text-slate-400 hover:text-white cursor-pointer"
              >
                <X className="w-4 h-4" />
              </button>
            </div>

            <div className="p-3.5 rounded-2xl bg-[#181A24] border border-white/10 space-y-1.5 text-xs">
              <div className="flex justify-between">
                <span className="text-slate-400">Property:</span>
                <span className="font-bold text-white">{cancellingHotel.hotelName}</span>
              </div>
              <div className="flex justify-between">
                <span className="text-slate-400">Reference:</span>
                <span className="font-mono font-bold text-amber-400">{cancellingHotel.bookingReference}</span>
              </div>
              <div className="flex justify-between">
                <span className="text-slate-400">Total Paid:</span>
                <span className="font-bold text-white">₹{cancellingHotel.totalAmount.toLocaleString()}</span>
              </div>
              {hotelRefundPreview && (
                <div className="pt-2 border-t border-white/10 flex justify-between items-center">
                  <span className="text-slate-300">Refund Amount ({hotelRefundPreview.refundPercentage}%):</span>
                  <span className="text-emerald-400 font-extrabold text-sm">₹{hotelRefundPreview.refundAmount.toLocaleString()}</span>
                </div>
              )}
            </div>

            {hotelRefundPreview && (
              <div className="p-3 rounded-xl bg-emerald-500/10 border border-emerald-500/20 text-emerald-400 text-xs flex items-center gap-2">
                <ShieldCheck className="w-4 h-4 flex-shrink-0" />
                <span>{hotelRefundPreview.policyApplied}</span>
              </div>
            )}

            <div>
              <label className="block text-xs font-semibold text-slate-400 mb-1.5">Reason for Cancellation</label>
              <select
                value={hotelCancelReason}
                onChange={(e) => setHotelCancelReason(e.target.value)}
                className="w-full px-3.5 py-2.5 rounded-xl bg-[#181A22] border border-white/10 text-white text-xs focus:outline-none focus:border-amber-400"
              >
                {CANCELLATION_REASONS.map((r) => (
                  <option key={r} value={r}>{r}</option>
                ))}
              </select>
            </div>

            <div className="flex items-center gap-3 pt-2">
              <button
                type="button"
                disabled={hotelCancelLoading}
                onClick={handleConfirmHotelCancellation}
                className="flex-1 py-2.5 rounded-xl bg-rose-600 hover:bg-rose-700 text-white font-bold text-xs shadow-sm transition disabled:opacity-50 cursor-pointer"
              >
                {hotelCancelLoading ? 'Cancelling...' : 'Confirm Cancellation'}
              </button>

              <button
                type="button"
                onClick={() => setCancellingHotel(null)}
                className="px-4 py-2.5 rounded-xl bg-[#181A22] hover:bg-[#1F222E] text-slate-300 text-xs font-bold transition border border-white/10 cursor-pointer"
              >
                Keep Stay
              </button>
            </div>
          </div>
        </div>
      )}

      {/* Shared Flight & Hotel Refund Details */}
      {(viewingRefundBooking || viewingHotelRefundBooking) && (
        <RefundDetailsModal
          bookingReference={viewingRefundBooking?.bookingReference ?? viewingHotelRefundBooking?.bookingReference ?? ''}
          bookingTotal={viewingRefundBooking?.totalAmount ?? viewingHotelRefundBooking?.totalAmount ?? 0}
          bookingType={viewingRefundBooking ? 'Flight' : 'Hotel'}
          refund={refundInfo}
          loading={refundLoading}
          errorMessage={refundError}
          onRetry={() => {
            const bookingId = viewingRefundBooking?.id ?? viewingHotelRefundBooking?.id;
            if (bookingId) void loadRefundDetails(bookingId, viewingHotelRefundBooking ? 'Hotel' : 'Flight');
          }}
          onClose={() => {
            setViewingRefundBooking(null);
            setViewingHotelRefundBooking(null);
            setRefundInfo(null);
            setRefundError(null);
          }}
        />
      )}

      {/* Official Tax Invoice & Bill Modal */}
      {invoiceModalBooking && (
        <HotelInvoiceModal
          booking={invoiceModalBooking}
          onClose={() => setInvoiceModalBooking(null)}
        />
      )}
    </div>
  );
};
