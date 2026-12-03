import React, { useEffect, useState } from 'react';
import { Link, useParams, useSearchParams } from 'react-router-dom';
import { AlertCircle, CheckCircle2 } from 'lucide-react';
import { apiClient } from '../services/api';
import { AirlineLogo } from '../components/AirlineLogo';

interface VerificationData {
  valid: boolean;
  message: string;
  boardingPassNumber?: string;
  bookingReference?: string;
  passengerName?: string;
  flightNumber?: string;
  airline?: string;
  seatNumber?: string;
  cabinClass?: string;
  departureAirport?: { code?: string; city?: string; name?: string };
  arrivalAirport?: { code?: string; city?: string; name?: string };
  departureTime?: string;
  boardingTime?: string;
  gate?: string;
  terminal?: string;
  boardingGroup?: string;
  status?: string;
}

export const BoardingPassVerificationPage: React.FC = () => {
  const { token: pathToken } = useParams<{ token?: string }>();
  const [searchParams] = useSearchParams();
  const token = searchParams.get('token') || searchParams.get('t') || pathToken || '';
  const [loading, setLoading] = useState(true);
  const [verification, setVerification] = useState<VerificationData | null>(null);
  const [error, setError] = useState('');

  useEffect(() => {
    let active = true;
    setLoading(true); setVerification(null); setError('');
    if (!token) {
      setError('This QR code does not contain a verification token.');
      setLoading(false);
      return () => { active = false; };
    }
    apiClient.get('/v1/boarding-passes/verify', { params: { token } })
      .then((res) => {
        if (!active) return;
        if (res.data?.success && res.data?.data) setVerification(res.data.data);
        else setError(res.data?.message || 'The scanned pass could not be verified.');
      })
      .catch(() => {
        if (active) setError('SmartTravel could not be reached. No verification was completed. Please retry.');
      })
      .finally(() => { if (active) setLoading(false); });
    return () => { active = false; };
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
        <h1 className="text-2xl font-black text-white mt-2">{loading ? 'Verifying Boarding Pass…' : valid ? 'Boarding Pass Record Valid' : 'Boarding Pass Not Verified'}</h1>
        <p className="text-sm text-slate-400 mt-3">{loading ? 'Checking pass, booking, ticket, and payment records with the server.' : verification?.message || error}</p>
        {valid && verification && (
          <div className="mt-7 p-5 rounded-2xl bg-black/20 border border-white/10 text-left space-y-3">
            <div className="flex items-center gap-3"><AirlineLogo airline={verification.airline} size="md" /><div><div className="font-bold text-white">{verification.airline}</div><div className="text-xs text-amber-400 font-mono">{verification.flightNumber}</div></div></div>
            <div className="grid grid-cols-2 gap-4 text-sm">
              <div><div className="text-[10px] uppercase text-slate-500">Booking reference</div><div className="text-white font-mono">{verification.bookingReference}</div></div>
              <div><div className="text-[10px] uppercase text-slate-500">Boarding pass</div><div className="text-white font-mono">{verification.boardingPassNumber}</div></div>
              <div><div className="text-[10px] uppercase text-slate-500">Passenger</div><div className="text-white">{verification.passengerName}</div></div>
              <div><div className="text-[10px] uppercase text-slate-500">Seat</div><div className="text-white">{verification.seatNumber}</div></div>
              <div><div className="text-[10px] uppercase text-slate-500">From</div><div className="text-white">{verification.departureAirport?.code} · {verification.departureAirport?.city}</div></div>
              <div><div className="text-[10px] uppercase text-slate-500">To</div><div className="text-white">{verification.arrivalAirport?.code} · {verification.arrivalAirport?.city}</div></div>
            </div>
          </div>
        )}
        <p className="text-[11px] text-slate-500 mt-6">This verifies a SmartTravel booking record only. It is not an airline-issued boarding authorisation or airport security clearance.</p>
        <Link to="/" className="inline-flex mt-7 px-5 py-2.5 rounded-xl bg-[#202431] text-white text-xs font-bold border border-white/10">Return to SmartTravel</Link>
      </div>
    </div>
  );
};
