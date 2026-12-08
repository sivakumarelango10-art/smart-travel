import React, { useState, useEffect, useMemo } from 'react';
import { createPortal } from 'react-dom';
import { useParams, Link } from 'react-router-dom';
import {
  Star,
  MapPin,
  Coffee,
  Check,
  ArrowLeft,
  BedDouble,
  Users,
  Maximize2,
  Lock,
  AlertCircle,
  CheckCircle2,
  Radio,
  Eye,
  Sparkles,
  Compass,
  Image as ImageIcon,
  ShieldCheck,
  Calendar,
  Clock,
  Phone,
  Mail,
  ExternalLink,
  X,
} from 'lucide-react';
import { Hotel, RoomType, RoomAvailabilityEvent } from '../types/api';
import { hotelService } from '../services/hotelService';
import { StarRating } from '../components/StarRating';
import { ReviewSection } from '../components/ReviewSection';
import { RecommendationsSection } from '../components/RecommendationsSection';
import { ImageWithFallback } from '../components/ImageWithFallback';
import { HotelReservationModal } from '../components/HotelReservationModal';
import { recommendationService } from '../services/recommendationService';
import { useAuth } from '../context/AuthContext';
import { resolveHotelPhotos } from '../utils/hotelImageRegistry';
import { useHotelRoomWebSocket } from '../hooks/useHotelRoomWebSocket';
import { resolveSafePanoramaUrl, resolveDistinctPanorama } from '../utils/panoramaRegistry';

// three.js is large; load the 360° viewer only when a tour is opened.
const Panorama360Viewer = React.lazy(() =>
  import('../components/Panorama360Viewer').then((m) => ({ default: m.Panorama360Viewer }))
);

export const HotelDetailsPage: React.FC = () => {
  const { hotelId } = useParams<{ hotelId: string }>();
  const { user } = useAuth();

  const cleanHotelId = useMemo(() => {
    return hotelId ? decodeURIComponent(hotelId).trim() : '';
  }, [hotelId]);

  const instantHotel = useMemo(() => {
    return cleanHotelId ? hotelService.getInstantHotel(cleanHotelId) : null;
  }, [cleanHotelId]);

  const [hotel, setHotel] = useState<Hotel | null>(instantHotel);
  const [loading, setLoading] = useState(!instantHotel);
  const [error, setError] = useState<string | null>(null);
  const [activePhotoIndex, setActivePhotoIndex] = useState(0);
  const [errorCode, setErrorCode] = useState<number | null>(null);

  // Reservation dates & guests state
  const defaultCheckIn = useMemo(() => {
    const d = new Date(Date.now() + 86400000);
    return d.toISOString().split('T')[0];
  }, []);

  const defaultCheckOut = useMemo(() => {
    const d = new Date(Date.now() + 86400000 * 3);
    return d.toISOString().split('T')[0];
  }, []);

  const [checkInDate, setCheckInDate] = useState<string>(defaultCheckIn);
  const [checkOutDate, setCheckOutDate] = useState<string>(defaultCheckOut);
  const [guestCount, setGuestCount] = useState<number>(2);
  const [roomCount, setRoomCount] = useState<number>(1);

  const stayNights = useMemo(() => {
    try {
      const inMs = new Date(checkInDate).getTime();
      const outMs = new Date(checkOutDate).getTime();
      const diff = Math.round((outMs - inMs) / (1000 * 60 * 60 * 24));
      return diff > 0 ? diff : 1;
    } catch {
      return 1;
    }
  }, [checkInDate, checkOutDate]);

  // Selected room for reservation modal
  const [selectedRoomForBooking, setSelectedRoomForBooking] = useState<RoomType | null>(null);
  const [authPromptOpen, setAuthPromptOpen] = useState<boolean>(false);

  // 360 Panorama Modal State
  const [active360, setActive360] = useState<{ url: string; title: string; subtitle?: string; category?: string } | null>(null);

  // Real-time room availability notification
  const [roomUpdateNotice, setRoomUpdateNotice] = useState<string | null>(null);

  // Real-time WebSocket connection to /topic/hotels/{hotelId}/rooms
  useHotelRoomWebSocket({
    hotelId,
    onRoomUpdate: (event: RoomAvailabilityEvent) => {
      if (event && event.roomTypeId) {
        setHotel((prev) => {
          if (!prev) return null;
          return {
            ...prev,
            roomTypes: prev.roomTypes.map((rt) =>
              rt.id === event.roomTypeId
                ? { ...rt, availableRooms: event.availableRooms, totalRooms: event.totalRooms || rt.totalRooms }
                : rt
            ),
          };
        });
        setRoomUpdateNotice(`Live inventory update: ${event.roomTypeName || 'Room'} (${event.availableRooms} left)`);
        setTimeout(() => setRoomUpdateNotice(null), 4000);
      }
    },
    enabled: !!hotelId,
  });

  useEffect(() => {
    if (!cleanHotelId) return;

    // Check instant catalog or memory cache first
    const instant = hotelService.getInstantHotel(cleanHotelId);
    if (instant) {
      setHotel(instant);
      setLoading(false);
    } else {
      setLoading(true);
    }
    setError(null);
    setErrorCode(null);

    hotelService
      .getHotel(cleanHotelId)
      .then((data) => {
        if (data) {
          setHotel(data);
          // Track view activity
          recommendationService.trackActivity({
            activityType: 'VIEW_HOTEL',
            targetId: cleanHotelId,
            targetType: 'HOTEL',
            metadata: { name: data.name, city: data.address?.city },
          });
        }
      })
      .catch((err: any) => {
        if (!hotel && !instant) {
          const status = err.status || err.response?.status || err.response?.data?.status || 0;
          setErrorCode(status);
          const msg = err.response?.data?.message || err.message || 'Hotel property not found in catalog.';
          setError(msg);
        }
      })
      .finally(() => {
        setLoading(false);
      });
  }, [cleanHotelId]);

  const userPreferredRoomType = user?.preferences?.preferredRoomType;

  const photos = useMemo(() => {
    if (!hotel) return [];
    return resolveHotelPhotos(hotel);
  }, [hotel]);

  // Base price computation for delta display
  const baseRoomPrice = useMemo(() => {
    if (!hotel?.roomTypes || hotel.roomTypes.length === 0) return 0;
    return Math.min(...hotel.roomTypes.map((r) => r.nightlyRate || 0));
  }, [hotel]);

  if (loading) {
    return (
      <div className="max-w-7xl mx-auto px-4 sm:px-6 lg:px-8 py-10 space-y-8 animate-pulse">
        <div className="h-96 bg-[#14161F] border border-white/10 rounded-3xl" />
        <div className="grid grid-cols-1 md:grid-cols-3 gap-6">
          <div className="h-64 bg-[#14161F] border border-white/10 rounded-2xl" />
          <div className="h-64 bg-[#14161F] border border-white/10 rounded-2xl" />
          <div className="h-64 bg-[#14161F] border border-white/10 rounded-2xl" />
        </div>
      </div>
    );
  }

  if (error || !hotel) {
    let title = 'Hotel Not Found';
    let description = error || 'The requested hotel could not be found in our catalog.';

    if (errorCode === 401) {
      title = 'Authentication Required';
      description = 'Please sign in to access this hotel listing.';
    } else if (errorCode === 403) {
      title = 'Access Denied';
      description = 'You do not have permission to access this resource.';
    } else if (errorCode === 500) {
      title = 'Server Error';
      description = 'Unable to load hotel details. Please try again.';
    } else if (errorCode === 0 || errorCode === 408) {
      title = 'Connection Error';
      description = 'Unable to connect to SmartTravel. Please try again.';
    }

    return (
      <div className="max-w-xl mx-auto my-16 p-8 text-center bg-[#14161F] border border-white/10 rounded-3xl shadow-xl space-y-4">
        <div className="w-12 h-12 rounded-2xl bg-rose-500/15 text-rose-400 border border-rose-500/30 flex items-center justify-center mx-auto">
          <AlertCircle className="w-6 h-6" />
        </div>
        <h2 className="text-xl font-bold text-white">{title}</h2>
        <p className="text-xs text-slate-400">{description}</p>
        <div className="flex items-center justify-center gap-3 pt-2">
          <Link
            to="/hotels"
            className="inline-flex items-center gap-2 px-5 py-2.5 rounded-xl bg-[#1E222D] hover:bg-[#282D3C] text-slate-200 font-bold text-xs border border-white/10 transition-colors"
          >
            <ArrowLeft className="w-4 h-4" />
            <span>Return to Hotel Search</span>
          </Link>
          {errorCode === 401 && (
            <Link
              to="/login"
              className="inline-flex items-center gap-2 px-5 py-2.5 rounded-xl bg-gradient-to-r from-amber-400 to-amber-500 text-black font-extrabold text-xs shadow-glow-gold transition-transform hover:scale-105"
            >
              <span>Sign In</span>
            </Link>
          )}
        </div>
      </div>
    );
  }

  const hotelPano = resolveDistinctPanorama(
    hotel.id || cleanHotelId,
    'LOBBY',
    hotel.name,
    0,
    hotel.virtualTour?.panoramaUrl
  );

  return (
    <div className="max-w-7xl mx-auto px-4 sm:px-6 lg:px-8 py-8 space-y-8">
      {/* Top Navigation & Live Telemetry Banner */}
      <div className="flex flex-wrap items-center justify-between gap-4">
        <Link
          to="/hotels"
          className="inline-flex items-center gap-2 text-xs font-bold text-slate-300 hover:text-amber-400 transition"
        >
          <ArrowLeft className="w-4 h-4" />
          <span>Back to All Stays</span>
        </Link>

        {roomUpdateNotice && (
          <div className="inline-flex items-center gap-2 px-3 py-1 rounded-full bg-amber-400/10 border border-amber-400/20 text-amber-400 text-xs font-semibold animate-fade-in shadow-glow-gold">
            <Radio className="w-3.5 h-3.5 animate-pulse" />
            <span>{roomUpdateNotice}</span>
          </div>
        )}
      </div>

      {/* 1. HERO PHOTO SHOWCASE WITH 360 LAUNCH BUTTON */}
      <section className="space-y-4">
        <div className="relative h-[340px] sm:h-[480px] rounded-3xl overflow-hidden shadow-2xl border border-white/10 bg-[#12131A] group">
          <ImageWithFallback
            src={photos[activePhotoIndex] || photos[0]}
            alt={hotel.name}
            containerClassName="w-full h-full"
            className="w-full h-full object-cover transition-transform duration-700 group-hover:scale-105"
          />
          <div className="absolute inset-0 bg-gradient-to-t from-[#0B0C10] via-transparent to-transparent pointer-events-none" />

          {/* Hero Overlay Info */}
          <div className="absolute inset-0 p-6 sm:p-8 flex flex-col justify-between pointer-events-none">
            <div className="flex items-center justify-between">
              <span className="inline-flex items-center gap-1.5 text-xs font-bold text-amber-400 bg-[#0B0C10]/85 px-3 py-1.5 rounded-lg border border-amber-500/20 shadow-md pointer-events-auto">
                <Star className="w-3.5 h-3.5 fill-amber-400 text-amber-400" />
                {hotel.starRating}-Star Luxury Property
              </span>

              {/* 360 CTA in Hero Header — 100% Available on Every Hotel */}
              <button
                type="button"
                onClick={() => {
                  setActive360({
                    url: hotelPano,
                    title: hotel.name,
                    subtitle: 'Drag in 360° to explore the property perspective',
                    category: 'LOBBY',
                  });
                }}
                className="pointer-events-auto px-4 py-2 rounded-xl bg-amber-400 hover:bg-amber-300 text-black font-extrabold text-xs flex items-center gap-2 shadow-glow-gold transition-all duration-200 hover:scale-105 cursor-pointer"
              >
                <Compass className="w-4 h-4 animate-spin-slow text-black" />
                <span>Explore in 360° Virtual Tour</span>
              </button>
            </div>

            <div>
              <h1 className="text-3xl sm:text-4xl font-black text-white drop-shadow-lg tracking-tight">
                {hotel.name}
              </h1>
              <div className="flex items-center gap-2 text-sm text-slate-200 mt-2">
                <MapPin className="w-4 h-4 text-amber-400 shrink-0" />
                <span>
                  {hotel.address?.line1}, {hotel.address?.city}, {hotel.address?.state}, {hotel.address?.country}
                </span>
              </div>
            </div>
          </div>
        </div>

        {/* Photo Thumbnail Ribbon */}
        {photos.length > 1 && (
          <div className="flex items-center gap-3 overflow-x-auto pb-2 scrollbar-none">
            {photos.map((imgUrl, idx) => (
              <button
                key={idx}
                type="button"
                onClick={() => setActivePhotoIndex(idx)}
                className={`relative w-24 h-16 sm:w-32 sm:h-20 rounded-xl overflow-hidden shrink-0 border-2 transition duration-200 ${
                  activePhotoIndex === idx
                    ? 'border-amber-400 shadow-glow-gold scale-105'
                    : 'border-white/10 opacity-60 hover:opacity-100'
                }`}
              >
                <ImageWithFallback
                  src={imgUrl}
                  alt={`${hotel.name} thumbnail ${idx + 1}`}
                  containerClassName="w-full h-full"
                />
              </button>
            ))}
          </div>
        )}
      </section>

      {/* 2. HOTEL INFORMATION, POLICIES & AMENITIES */}
      <div className="relative overflow-hidden rounded-3xl bg-[#14161F] border border-white/10 p-8 shadow-2xl backdrop-blur-xl">
        <div className="flex flex-wrap items-start justify-between gap-6">
          <div className="max-w-2xl space-y-4">
            <h2 className="text-xl font-extrabold text-white">About the Property</h2>
            <p className="text-sm text-slate-300 leading-relaxed">
              {hotel.description}
            </p>

            {/* Check-in / Policy Badges */}
            <div className="grid grid-cols-2 sm:grid-cols-3 gap-3 pt-2">
              <div className="p-3 bg-[#181A22] rounded-xl border border-white/5 flex items-center gap-2.5">
                <Clock className="w-4 h-4 text-amber-400 shrink-0" />
                <div>
                  <span className="text-[10px] text-slate-400 block">Check-in</span>
                  <strong className="text-xs text-white">2:00 PM</strong>
                </div>
              </div>
              <div className="p-3 bg-[#181A22] rounded-xl border border-white/5 flex items-center gap-2.5">
                <Clock className="w-4 h-4 text-amber-400 shrink-0" />
                <div>
                  <span className="text-[10px] text-slate-400 block">Check-out</span>
                  <strong className="text-xs text-white">12:00 PM</strong>
                </div>
              </div>
              <div className="p-3 bg-[#181A22] rounded-xl border border-white/5 flex items-center gap-2.5">
                <ShieldCheck className="w-4 h-4 text-emerald-400 shrink-0" />
                <div>
                  <span className="text-[10px] text-slate-400 block">Cancellation</span>
                  <strong className="text-xs text-emerald-400">Free before 24h</strong>
                </div>
              </div>
            </div>
          </div>

          {/* Right Card: Quick summary & rating */}
          <div className="p-5 bg-[#181A22] border border-white/10 rounded-2xl text-right min-w-[240px]">
            <div className="text-xs text-slate-400 mb-1">Guest Review Score</div>
            <div className="flex items-center justify-end gap-2">
              <span className="text-3xl font-black text-amber-400">
                {hotel.averageRating.toFixed(1)}
              </span>
              <div>
                <StarRating rating={hotel.averageRating} size="sm" />
                <span className="text-[11px] text-slate-400 block">
                  {hotel.totalReviews} verified reviews
                </span>
              </div>
            </div>

            <div className="mt-4 pt-3 border-t border-white/10 text-left">
              <span className="text-[10px] text-slate-400 block">Starting Nightly Rate</span>
              <span className="text-2xl font-black text-white">
                ₹{hotel.baseNightlyRate?.toLocaleString()}
              </span>
              <span className="text-xs text-slate-400"> / night</span>
            </div>
          </div>
        </div>

        {/* Amenities Grid */}
        <div className="mt-8 pt-6 border-t border-white/10">
          <h3 className="text-xs font-semibold text-slate-300 uppercase tracking-wider mb-3">
            Included Amenities & Perks
          </h3>
          <div className="flex flex-wrap gap-2">
            {hotel.amenities?.map((amenity) => (
              <span
                key={amenity}
                className="flex items-center gap-1.5 px-3 py-1.5 bg-[#181A22] border border-white/10 rounded-lg text-xs font-medium text-slate-200"
              >
                <Check className="w-3.5 h-3.5 text-amber-400" />
                {amenity}
              </span>
            ))}
          </div>
        </div>
      </div>

      {/* 3. INTERACTIVE STAY DATES & GUESTS SELECTION BAR */}
      <section className="p-6 rounded-3xl bg-[#14161F] border border-white/10 shadow-xl space-y-4">
        <div className="flex flex-wrap items-center justify-between gap-4">
          <div>
            <h2 className="text-lg font-bold text-white flex items-center gap-2">
              <Calendar className="w-5 h-5 text-amber-400" />
              <span>Configure Your Stay Dates & Guests</span>
            </h2>
            <p className="text-xs text-slate-400 mt-0.5">
              Live pricing and room rates automatically adjust based on selected duration and party size.
            </p>
          </div>
          <div className="inline-flex items-center gap-2 px-3.5 py-1.5 rounded-xl bg-[#1E222D] border border-white/10 text-xs font-bold text-amber-400">
            <Clock className="w-4 h-4" />
            <span>{stayNights} Night{stayNights > 1 ? 's' : ''} Stay</span>
          </div>
        </div>

        <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-4 pt-2">
          {/* Check-In */}
          <div className="p-3.5 rounded-2xl bg-[#181A24] border border-white/10">
            <label className="block text-[11px] font-semibold text-slate-400 mb-1">Check-in Date</label>
            <input
              type="date"
              value={checkInDate}
              min={new Date().toISOString().split('T')[0]}
              onChange={(e) => {
                const newIn = e.target.value;
                setCheckInDate(newIn);
                if (new Date(checkOutDate) <= new Date(newIn)) {
                  const nextDay = new Date(new Date(newIn).getTime() + 86400000).toISOString().split('T')[0];
                  setCheckOutDate(nextDay);
                }
              }}
              className="w-full bg-transparent text-xs text-white font-bold focus:outline-none cursor-pointer"
            />
          </div>

          {/* Check-Out */}
          <div className="p-3.5 rounded-2xl bg-[#181A24] border border-white/10">
            <label className="block text-[11px] font-semibold text-slate-400 mb-1">Check-out Date</label>
            <input
              type="date"
              value={checkOutDate}
              min={new Date(new Date(checkInDate).getTime() + 86400000).toISOString().split('T')[0]}
              onChange={(e) => setCheckOutDate(e.target.value)}
              className="w-full bg-transparent text-xs text-white font-bold focus:outline-none cursor-pointer"
            />
          </div>

          {/* Guests */}
          <div className="p-3.5 rounded-2xl bg-[#181A24] border border-white/10 flex items-center justify-between">
            <div>
              <div className="text-[11px] font-semibold text-slate-400">Total Guests</div>
              <div className="text-xs text-white font-bold">{guestCount} Guests</div>
            </div>
            <div className="flex items-center gap-2">
              <button
                type="button"
                disabled={guestCount <= 1}
                onClick={() => setGuestCount((g) => Math.max(1, g - 1))}
                className="w-7 h-7 rounded-lg bg-white/10 hover:bg-white/20 text-white text-xs font-bold flex items-center justify-center disabled:opacity-40"
              >
                -
              </button>
              <button
                type="button"
                disabled={guestCount >= 10}
                onClick={() => setGuestCount((g) => Math.min(10, g + 1))}
                className="w-7 h-7 rounded-lg bg-white/10 hover:bg-white/20 text-white text-xs font-bold flex items-center justify-center disabled:opacity-40"
              >
                +
              </button>
            </div>
          </div>

          {/* Rooms */}
          <div className="p-3.5 rounded-2xl bg-[#181A24] border border-white/10 flex items-center justify-between">
            <div>
              <div className="text-[11px] font-semibold text-slate-400">Number of Rooms</div>
              <div className="text-xs text-white font-bold">{roomCount} Room{roomCount > 1 ? 's' : ''}</div>
            </div>
            <div className="flex items-center gap-2">
              <button
                type="button"
                disabled={roomCount <= 1}
                onClick={() => setRoomCount((r) => Math.max(1, r - 1))}
                className="w-7 h-7 rounded-lg bg-white/10 hover:bg-white/20 text-white text-xs font-bold flex items-center justify-center disabled:opacity-40"
              >
                -
              </button>
              <button
                type="button"
                disabled={roomCount >= 5}
                onClick={() => setRoomCount((r) => Math.min(5, r + 1))}
                className="w-7 h-7 rounded-lg bg-white/10 hover:bg-white/20 text-white text-xs font-bold flex items-center justify-center disabled:opacity-40"
              >
                +
              </button>
            </div>
          </div>
        </div>
      </section>

      {/* 4. ROOM SELECTION GRID WITH 360 TOURS & INSTANT RESERVATION */}
      <section>
        <div className="flex flex-wrap items-center justify-between gap-4 mb-6">
          <div>
            <h2 className="text-2xl font-bold text-white flex items-center gap-2">
              <BedDouble className="w-6 h-6 text-amber-400" />
              Select Your Room Category
            </h2>
            <p className="text-xs text-slate-400 mt-1">
              Atomic room inventory guarantees instant reservation and zero double-booking.
            </p>
          </div>

          {userPreferredRoomType && (
            <div className="inline-flex items-center gap-1.5 px-3.5 py-1.5 rounded-full bg-amber-400/10 border border-amber-400/20 text-amber-400 text-xs font-semibold shadow-glow-gold">
              <Sparkles className="w-3.5 h-3.5 text-amber-400" />
              Your Saved Preference: <strong className="text-white uppercase">{userPreferredRoomType}</strong>
            </div>
          )}
        </div>

        <div className="grid grid-cols-1 md:grid-cols-3 gap-6">
          {hotel.roomTypes?.map((room, roomIdx) => {
            const isAvailable = room.availableRooms > 0;
            const matchesPref = userPreferredRoomType && room.category === userPreferredRoomType;
            const nightlyRate = room.totalNightlyRate || room.nightlyRate || 0;
            const totalStayEstimated = nightlyRate * stayNights * roomCount;
            const upgradeDelta = (room.nightlyRate || 0) - baseRoomPrice;
            const roomPano = resolveDistinctPanorama(
              hotel.id || cleanHotelId,
              room.category,
              `${hotel.name} ${room.name}`,
              roomIdx,
              room.virtualTour?.panoramaUrl
            );

            return (
              <div
                key={room.id}
                className={`rounded-2xl border flex flex-col justify-between overflow-hidden transition-all duration-300 ${
                  matchesPref
                    ? 'bg-[#14161F] border-2 border-amber-400 shadow-xl shadow-amber-500/10'
                    : isAvailable
                    ? 'bg-[#14161F] hover:border-amber-500/40 border-white/10 hover:shadow-card-hover'
                    : 'bg-[#0B0C10] border-white/5 opacity-60'
                }`}
              >
                <div>
                  {/* Room Category Header */}
                  <div className="p-5 border-b border-white/10 bg-[#181A22]/50">
                    <div className="flex items-center justify-between gap-2 mb-1">
                      <span className="text-[10px] font-semibold uppercase tracking-wider text-amber-400 bg-amber-400/10 px-2.5 py-0.5 rounded border border-amber-400/20">
                        {room.category}
                      </span>
                      <span
                        className={`text-xs font-medium px-2 py-0.5 rounded ${
                          isAvailable
                            ? 'bg-emerald-500/10 text-emerald-400 border border-emerald-500/20'
                            : 'bg-rose-500/10 text-rose-400 border border-rose-500/20'
                        }`}
                      >
                        {isAvailable ? `${room.availableRooms} left` : 'Sold Out'}
                      </span>
                    </div>

                    {matchesPref && (
                      <div className="mt-2 inline-flex items-center gap-1 text-[11px] font-bold text-amber-400 bg-amber-400/10 border border-amber-400/20 px-2 py-0.5 rounded-md">
                        <Sparkles className="w-3 h-3 text-amber-400" /> Recommended based on your preferences
                      </div>
                    )}

                    <h3 className="text-lg font-bold text-white mt-2">{room.name}</h3>
                    <p className="text-xs text-slate-400 mt-1 line-clamp-2">{room.description}</p>
                  </div>

                  {/* Room Specs */}
                  <div className="p-5 space-y-3 text-xs border-b border-white/10">
                    <div className="grid grid-cols-2 gap-2 text-slate-300">
                      <div className="flex items-center gap-1.5">
                        <Users className="w-3.5 h-3.5 text-amber-400" />
                        <span>Up to {room.maxOccupancy} Guests</span>
                      </div>
                      <div className="flex items-center gap-1.5">
                        <BedDouble className="w-3.5 h-3.5 text-amber-400" />
                        <span>{room.bedType} Bed</span>
                      </div>
                      {room.sizeInSqFt && (
                        <div className="flex items-center gap-1.5">
                          <Maximize2 className="w-3.5 h-3.5 text-amber-400" />
                          <span>{room.sizeInSqFt} sq. ft.</span>
                        </div>
                      )}
                      {room.breakfastIncluded && (
                        <div className="flex items-center gap-1.5 text-emerald-400 font-medium">
                          <Coffee className="w-3.5 h-3.5" />
                          <span>Free Breakfast</span>
                        </div>
                      )}
                    </div>

                    {/* Amenities List */}
                    <div className="flex flex-wrap gap-1.5 pt-2">
                      {room.amenities?.map((a) => (
                        <span
                          key={a}
                          className="text-[10px] font-medium text-slate-300 bg-[#181A22] px-2 py-0.5 rounded border border-white/5"
                        >
                          {a}
                        </span>
                      ))}
                    </div>

                    {/* 360 Virtual Tour Launch Button — 100% Guaranteed for Every Room */}
                    <div className="pt-2">
                      <button
                        type="button"
                        onClick={() => {
                          setActive360({
                            url: roomPano,
                            title: `${hotel.name} — ${room.name}`,
                            subtitle: 'Interactive 360° Room Perspective • Drag to look around',
                            category: room.category,
                          });
                        }}
                        className="w-full py-2 px-3 rounded-xl bg-[#181A22] hover:bg-amber-400 hover:text-black border border-amber-400/30 text-amber-400 text-xs font-bold flex items-center justify-center gap-2 transition hover:scale-[1.02] shadow-glow-gold cursor-pointer"
                      >
                        <Compass className="w-4 h-4 animate-spin-slow" />
                        <span>Explore Room in 360°</span>
                      </button>
                    </div>
                  </div>
                </div>

                {/* Room Pricing & Reserve CTA */}
                <div className="p-5 bg-[#181A22]/70 flex items-center justify-between gap-4">
                  <div>
                    <div className="text-[10px] text-slate-400">
                      ₹{nightlyRate.toLocaleString()}/night
                    </div>
                    <div className="text-xl font-black text-amber-400">
                      ₹{totalStayEstimated.toLocaleString()}
                    </div>
                    <div className="text-[10px] text-slate-400">
                      For {stayNights} night{stayNights > 1 ? 's' : ''} ({roomCount} room)
                    </div>
                  </div>

                  <button
                    type="button"
                    disabled={!isAvailable}
                    onClick={() => {
                      if (!user) {
                        setAuthPromptOpen(true);
                      } else {
                        setSelectedRoomForBooking(room);
                      }
                    }}
                    className={`px-5 py-2.5 rounded-xl font-extrabold text-xs flex items-center gap-1.5 transition ${
                      isAvailable
                        ? 'bg-gradient-to-r from-amber-400 to-amber-500 hover:from-amber-300 hover:to-amber-400 text-black shadow-glow-gold hover:scale-105 cursor-pointer'
                        : 'bg-[#181A22] text-slate-500 cursor-not-allowed'
                    }`}
                  >
                    <Lock className="w-3.5 h-3.5 text-black" />
                    <span>{isAvailable ? 'Reserve Room' : 'Sold Out'}</span>
                  </button>
                </div>
              </div>
            );
          })}
        </div>
      </section>

      {/* 5. 360° VIRTUAL TOUR GALLERY */}
      {(() => {
        // Collect all available panorama tours (hotel-level + per-room)
        const allTours: Array<{ url: string; title: string; subtitle: string; thumbnail?: string; label?: string }> = [];

        if (hotel.virtualTour?.enabled && hotel.virtualTour?.panoramaUrl) {
          allTours.push({
            url: hotel.virtualTour.panoramaUrl,
            thumbnail: hotel.virtualTour.thumbnailUrl || hotel.virtualTour.panoramaUrl,
            title: hotel.name,
            subtitle: 'Hotel-wide 360° Virtual Experience',
            label: '🏨 Hotel Tour',
          });
        }

        hotel.roomTypes?.forEach((room) => {
          const pano = room.virtualTour?.panoramaUrl;
          if (pano) {
            allTours.push({
              url: pano,
              thumbnail: room.virtualTour?.thumbnailUrl || pano,
              title: `${room.name}`,
              subtitle: `${hotel.name} · ${room.category} Category`,
              label: room.category,
            });
          }
        });

        if (allTours.length === 0) return null;

        return (
          <section className="space-y-5">
            {/* Section Header */}
            <div className="flex flex-wrap items-center justify-between gap-4">
              <div>
                <div className="inline-flex items-center gap-2 px-3 py-1 rounded-full bg-amber-400/10 border border-amber-400/30 text-amber-400 text-xs font-bold mb-2">
                  <Compass className="w-3.5 h-3.5 animate-spin-slow" />
                  <span>INTERACTIVE 360° VIRTUAL TOURS</span>
                </div>
                <h2 className="text-2xl font-bold text-white flex items-center gap-2">
                  <Eye className="w-6 h-6 text-amber-400" />
                  Explore Every Space in 360°
                </h2>
                <p className="text-xs text-slate-400 mt-1">
                  Drag, zoom, and explore {hotel.name} from any angle before you book.
                </p>
              </div>
              <div className="inline-flex items-center gap-2 px-4 py-2 rounded-xl bg-[#14161F] border border-amber-400/20 text-amber-400 text-xs font-bold">
                <Sparkles className="w-3.5 h-3.5" />
                <span>{allTours.length} Panoramic Tour{allTours.length > 1 ? 's' : ''} Available</span>
              </div>
            </div>

            {/* Tour Cards Grid */}
            <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-3 gap-5">
              {allTours.map((tour, idx) => (
                <button
                  key={idx}
                  type="button"
                  onClick={() => setActive360({ url: tour.url, title: tour.title, subtitle: tour.subtitle })}
                  className="group relative rounded-2xl overflow-hidden border border-white/10 hover:border-amber-400/60 bg-[#14161F] transition-all duration-300 hover:shadow-xl hover:shadow-amber-500/10 hover:scale-[1.02] text-left w-full"
                  id={`tour-card-${idx}`}
                >
                  {/* Panorama Thumbnail */}
                  <div className="relative h-44 overflow-hidden bg-[#0B0C10]">
                    <ImageWithFallback
                      src={tour.thumbnail || ''}
                      alt={tour.title}
                      containerClassName="w-full h-full"
                      className="w-full h-full object-cover transition-transform duration-700 group-hover:scale-110"
                    />
                    {/* Dark overlay */}
                    <div className="absolute inset-0 bg-gradient-to-t from-black/80 via-black/20 to-transparent" />

                    {/* 360° Badge */}
                    <div className="absolute top-3 right-3 px-2.5 py-1 rounded-lg bg-amber-400 text-black text-[10px] font-black tracking-wider shadow-glow-gold">
                      360°
                    </div>

                    {/* Play Overlay on Hover */}
                    <div className="absolute inset-0 flex items-center justify-center opacity-0 group-hover:opacity-100 transition-opacity duration-200">
                      <div className="w-14 h-14 rounded-full bg-amber-400/90 flex items-center justify-center shadow-glow-gold">
                        <Compass className="w-7 h-7 text-black animate-spin" />
                      </div>
                    </div>

                    {/* Category label */}
                    {tour.label && (
                      <div className="absolute bottom-3 left-3 px-2.5 py-1 rounded-lg bg-black/70 backdrop-blur-sm text-amber-400 text-[10px] font-bold border border-amber-400/20">
                        {tour.label}
                      </div>
                    )}
                  </div>

                  {/* Tour Info */}
                  <div className="p-4">
                    <h3 className="text-sm font-bold text-white truncate">{tour.title}</h3>
                    <p className="text-[11px] text-slate-400 mt-0.5 truncate">{tour.subtitle}</p>
                    <div className="mt-3 flex items-center gap-1.5 text-amber-400 text-xs font-bold">
                      <Eye className="w-3.5 h-3.5" />
                      <span>Launch 360° Tour</span>
                    </div>
                  </div>
                </button>
              ))}
            </div>
          </section>
        );
      })()}

      {/* 6. VERIFIED GUEST REVIEWS */}
      <ReviewSection
        targetId={hotel.id}
        targetType="HOTEL"
        targetName={hotel.name}
      />

      {/* 7. CONTEXTUAL HOTEL RECOMMENDATIONS */}
      <RecommendationsSection
        context="HOTEL_DETAILS"
        destination={hotel.address?.city}
        title="Similar Stays You May Love"
        subtitle={`Handpicked luxury retreats and hotels similar to ${hotel.name}`}
        limit={4}
        showCategoryFilters={false}
      />

      {/* 360° EQUIRECTANGULAR PANORAMA VIEWER MODAL */}
      {active360 && (
        <React.Suspense fallback={null}>
          <Panorama360Viewer
            isOpen={!!active360}
            panoramaUrl={active360.url}
            title={active360.title}
            subtitle={active360.subtitle}
            roomCategory={active360.category}
            onClose={() => setActive360(null)}
          />
        </React.Suspense>
      )}

      {/* HOTEL RESERVATION MODAL (LOGGED IN) */}
      {selectedRoomForBooking && (
        <HotelReservationModal
          hotel={hotel}
          room={selectedRoomForBooking}
          checkInDate={checkInDate}
          checkOutDate={checkOutDate}
          guestCount={guestCount}
          roomCount={roomCount}
          onClose={() => setSelectedRoomForBooking(null)}
        />
      )}

      {/* GUEST AUTHENTICATION PROMPT MODAL (LOGGED OUT) */}
      {authPromptOpen && typeof document !== 'undefined' && createPortal(
        <div
          className="fixed inset-0 z-50 flex items-center justify-center p-4 bg-black/80 backdrop-blur-md animate-fade-in"
          onClick={(e) => {
            if (e.target === e.currentTarget) setAuthPromptOpen(false);
          }}
          role="dialog"
          aria-modal="true"
          aria-labelledby="auth-prompt-title"
        >
          <div
            className="relative w-full max-w-md bg-[#14161F] border border-white/15 rounded-3xl p-6 shadow-2xl space-y-5 text-center my-auto"
            onClick={(e) => e.stopPropagation()}
          >
            <button
              type="button"
              onClick={() => setAuthPromptOpen(false)}
              aria-label="Close sign in dialog"
              className="absolute top-4 right-4 p-2 rounded-xl bg-white/5 hover:bg-white/10 text-slate-400 hover:text-white transition"
            >
              <X className="w-5 h-5" />
            </button>

            <div className="w-14 h-14 rounded-2xl bg-amber-400/15 text-amber-400 border border-amber-400/30 flex items-center justify-center mx-auto shadow-glow-gold">
              <Lock className="w-7 h-7" />
            </div>

            <div>
              <h3 id="auth-prompt-title" className="text-xl font-bold text-white">Sign In to Complete Reservation</h3>
              <p className="text-xs text-slate-400 mt-1.5 leading-relaxed">
                Log in to securely book <strong>{hotel.name}</strong>, lock in exclusive member rates, and receive your instant confirmation voucher.
              </p>
            </div>

            <div className="flex flex-col gap-2.5 pt-2">
              <Link
                to={`/login?redirect=/hotels/${encodeURIComponent(cleanHotelId)}`}
                className="w-full py-3 rounded-xl bg-gradient-to-r from-amber-400 to-amber-500 hover:from-amber-300 hover:to-amber-400 text-black font-extrabold text-xs shadow-glow-gold transition-transform hover:scale-[1.02] flex items-center justify-center gap-2"
              >
                <span>Sign In with Email</span>
                <ArrowLeft className="w-4 h-4 rotate-180" />
              </Link>
              <Link
                to={`/register?redirect=/hotels/${encodeURIComponent(cleanHotelId)}`}
                className="w-full py-3 rounded-xl bg-[#1E222E] hover:bg-[#282D3C] text-slate-200 font-bold text-xs border border-white/10 transition flex items-center justify-center gap-2"
              >
                <span>Create a Free Account</span>
              </Link>
            </div>
          </div>
        </div>,
        document.body
      )}
    </div>
  );
};
