import React, { useEffect, useState } from 'react';
import { Link, useParams, useSearchParams } from 'react-router-dom';
import { AlertCircle, Building2, CheckCircle2 } from 'lucide-react';
import { apiClient } from '../services/api';

interface HotelVerificationData {
  valid: boolean;
  message: string;
  bookingReference?: string;
  hotelName?: string;
  hotelCity?: string;
  roomTypeName?: string;
  checkInDate?: string;
  checkOutDate?: string;
  guestCount?: number;
  roomCount?: number;
  status?: string;
}

export const HotelVerificationPage: React.FC = () => {
  const { token: pathToken } = useParams<{ token?: string }>();
  const [searchParams] = useSearchParams();
  const token = searchParams.get('token') || searchParams.get('t') || pathToken || '';
  const [loading, setLoading] = useState(true);
  const [verification, setVerification] = useState<HotelVerificationData | null>(null);
  const [error, setError] = useState('');

  useEffect(() => {
    let active = true;
    setLoading(true);
    setVerification(null);
    setError('');
    if (!token) {
      setError('This QR code does not contain a verification token.');
      setLoading(false);
      return () => {
        active = false;
      };
    }

    const legacyReference = token.toUpperCase().startsWith('HTL-');
    const verificationPath = legacyReference
      ? `/v1/hotels/bookings/verify/by-reference/${encodeURIComponent(token)}`
      : `/v1/hotels/bookings/verify/${encodeURIComponent(token)}`;

    apiClient
      .get(verificationPath)
      .then((res) => {
        if (!active) return;
        if (res.data?.success && res.data?.data) setVerification(res.data.data);
        else setError(res.data?.message || 'The scanned hotel reservation could not be verified.');
      })
      .catch(() => {
        if (active) setError('SmartTravel could not be reached. No verification was completed. Please retry.');
      })
      .finally(() => {
        if (active) setLoading(false);
      });
    return () => {
      active = false;
    };
  }, [token]);

  const valid = verification?.valid === true;

  return (
    <div className="max-w-xl mx-auto py-16 px-4">
      <div className={`rounded-3xl border p-7 sm:p-9 text-center shadow-2xl bg-[#14161F] ${valid ? 'border-emerald-500/30' : 'border-rose-500/30'}`}>
        <div className={`w-16 h-16 rounded-2xl mx-auto flex items-center justify-center ${valid ? 'bg-emerald-500/15 text-emerald-400' : 'bg-rose-500/15 text-rose-400'}`}>
          {loading ? <div className="w-8 h-8 border-4 border-amber-400/30 border-t-amber-400 rounded-full animate-spin" /> : valid ? <CheckCircle2 className="w-9 h-9" /> : <AlertCircle className="w-9 h-9" />}
        </div>
        <div className={`mt-5 text-xs font-black uppercase tracking-widest ${valid ? 'text-emerald-400' : 'text-rose-400'}`}>
          {loading ? 'Checking reservation' : valid ? 'SmartTravel record verified' : 'Verification not completed'}
        </div>
        <h1 className="text-2xl font-black text-white mt-2">
          {loading ? 'Verifying Hotel Reservation…' : valid ? 'Hotel Reservation Valid' : 'Hotel Reservation Not Verified'}
        </h1>
        <p className="text-sm text-slate-400 mt-3">
          {loading ? 'Checking hotel booking and payment status with the server.' : verification?.message || error}
        </p>

        {valid && verification && (
          <div className="mt-7 p-5 rounded-2xl bg-black/20 border border-white/10 text-left space-y-3">
            <div className="flex items-center gap-3">
              <div className="w-10 h-10 rounded-xl bg-amber-400/15 text-amber-400 flex items-center justify-center">
                <Building2 className="w-5 h-5" />
              </div>
              <div>
                <div className="font-bold text-white">{verification.hotelName}</div>
                <div className="text-xs text-amber-400">{verification.hotelCity}</div>
              </div>
            </div>
            <div className="grid grid-cols-2 gap-4 text-sm">
              <div><div className="text-[10px] uppercase text-slate-500">Booking reference</div><div className="text-white font-mono">{verification.bookingReference}</div></div>
              <div><div className="text-[10px] uppercase text-slate-500">Room type</div><div className="text-white">{verification.roomTypeName || 'Standard'}</div></div>
              <div><div className="text-[10px] uppercase text-slate-500">Check-in</div><div className="text-white">{verification.checkInDate}</div></div>
              <div><div className="text-[10px] uppercase text-slate-500">Check-out</div><div className="text-white">{verification.checkOutDate}</div></div>
              <div><div className="text-[10px] uppercase text-slate-500">Guests / Rooms</div><div className="text-white">{verification.guestCount ?? 1} / {verification.roomCount ?? 1}</div></div>
              <div><div className="text-[10px] uppercase text-slate-500">Status</div><div className="text-emerald-400 font-semibold">{verification.status}</div></div>
            </div>
          </div>
        )}

        <Link to="/hotels" className="inline-flex mt-7 px-5 py-2.5 rounded-xl bg-[#202431] text-white text-xs font-bold border border-white/10">
          Return to SmartTravel Hotels
        </Link>
      </div>
    </div>
  );
};
