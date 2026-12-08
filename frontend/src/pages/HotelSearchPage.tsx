import React, { useState, useEffect } from 'react';
import { Link, useSearchParams } from 'react-router-dom';
import { motion } from 'framer-motion';
import { Building2, Search, Star, MapPin, ArrowRight, Compass, Sparkles, X } from 'lucide-react';
import { Hotel, SemanticHotelMatch, SemanticHotelSearchResponse } from '../types/api';
import { hotelService } from '../services/hotelService';
import { HotelCardSkeleton } from '../components/HotelCardSkeleton';
import { ImageWithFallback } from '../components/ImageWithFallback';
import { AnimatedPrice } from '../components/AnimatedPrice';
import { recommendationService } from '../services/recommendationService';
import { resolveHotelPhotos, sizedPhotoUrl } from '../utils/hotelImageRegistry';
import { staggerContainerVariants, cardEntranceVariants } from '../lib/motion';
import { resolveSafePanoramaUrl, resolveDistinctPanorama } from '../utils/panoramaRegistry';

// three.js is large; load the 360° viewer only when a tour is opened.
const Panorama360Viewer = React.lazy(() =>
  import('../components/Panorama360Viewer').then((m) => ({ default: m.Panorama360Viewer }))
);

export const HotelSearchPage: React.FC = () => {
  const [searchParams, setSearchParams] = useSearchParams();
  const initialCity = searchParams.get('city') || '';
  const initialStars = searchParams.get('minStars') ? Number(searchParams.get('minStars')) : undefined;

  const initialData = hotelService.getInstantSearch({
    city: initialCity.trim() || undefined,
    minStars: initialStars,
    page: 0,
    size: 12,
  });

  const [city, setCity] = useState(initialCity);
  const [minStars, setMinStars] = useState<number | undefined>(initialStars);
  const [only360, setOnly360] = useState(false);
  const maxPrice = undefined;
  const [hotels, setHotels] = useState<Hotel[]>(initialData.content);
  const [totalCount, setTotalCount] = useState(initialData.totalElements);
  const [loading, setLoading] = useState(initialData.content.length === 0);
  const [page, setPage] = useState(0);
  const [totalPages, setTotalPages] = useState(initialData.totalPages);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [retryAttempt, setRetryAttempt] = useState(0);
  const [reloadKey, setReloadKey] = useState(0);

  // Active 360 Panorama Modal
  const [active360, setActive360] = useState<{ url: string; title: string; subtitle?: string; category?: string } | null>(null);

  // MongoDB Atlas Voyage AI Semantic Search & Rerank State
  const [semanticQuery, setSemanticQuery] = useState('');
  const [semanticLoading, setSemanticLoading] = useState(false);
  const [semanticError, setSemanticError] = useState<string | null>(null);
  const [semanticResult, setSemanticResult] = useState<SemanticHotelSearchResponse | null>(null);

  useEffect(() => {
    let isCurrent = true;
    const searchObj = {
      city: city.trim() || undefined,
      minStars,
      maxPrice,
      page,
      size: 12,
    };

    // Instant local preview for zero-delay responsiveness
    const instantPreview = hotelService.getInstantSearch(searchObj);
    if (instantPreview.content.length > 0) {
      setHotels(instantPreview.content);
      setTotalCount(instantPreview.totalElements);
      setTotalPages(instantPreview.totalPages);
      setLoading(false);
    } else {
      setLoading(true);
    }

    setLoadError(null);
    setRetryAttempt(0);

    // The backend can take a while to wake from a cold start; retry with backoff
    // instead of showing an empty "No Hotels Found" state after a single failure.
    const fetchWithRetry = async () => {
      const delays = [0, 3000, 6000, 10000];
      let lastErr: unknown;
      for (let attempt = 0; attempt < delays.length; attempt++) {
        if (!isCurrent) return null;
        if (delays[attempt]) {
          setRetryAttempt(attempt);
          await new Promise((r) => setTimeout(r, delays[attempt]));
          if (!isCurrent) return null;
        }
        try {
          return await hotelService.searchHotels(searchObj);
        } catch (err) {
          lastErr = err;
        }
      }
      throw lastErr;
    };

    fetchWithRetry()
      .then((res) => {
        if (isCurrent && res && Array.isArray(res.content)) {
          setHotels(res.content);
          setTotalCount(res.totalElements ?? res.content.length);
          setTotalPages(res.totalPages ?? 1);

          if (city.trim()) {
            recommendationService.trackActivity({
              activityType: 'SEARCH_HOTEL',
              targetId: city.trim(),
              targetType: 'HOTEL',
              metadata: { city: city.trim() },
            });
          }
        }
      })
      .catch((err) => {
        if (isCurrent) {
          console.error('Failed to search hotels', err);
          setLoadError('We could not reach the hotel catalog. The server may still be starting up.');
        }
      })
      .finally(() => {
        if (isCurrent) {
          setLoading(false);
        }
      });

    return () => {
      isCurrent = false;
    };
  }, [city, minStars, maxPrice, page, reloadKey]);

  const handleSearchSubmit = (e: React.FormEvent) => {
    e.preventDefault();
    setPage(0);
    setSemanticResult(null);
    setSemanticError(null);
    const params: Record<string, string> = {};
    if (city.trim()) params.city = city.trim();
    if (minStars) params.minStars = String(minStars);
    setSearchParams(params);
  };

  const runSemanticSearch = async (rawQuery?: string) => {
    const q = (rawQuery ?? semanticQuery).trim();
    if (!q) return;
    if (rawQuery !== undefined) {
      setSemanticQuery(q);
    }
    setSemanticLoading(true);
    setSemanticError(null);
    try {
      const res = await hotelService.semanticSearchHotels({
        query: q,
        city: city.trim() || undefined,
        minStars,
        only360,
        limit: 12,
      });
      setSemanticResult(res);
    } catch (err) {
      console.error('Semantic hotel search failed', err);
      setSemanticError('Could not complete AI hotel search right now. Showing standard catalog.');
      setSemanticResult(null);
    } finally {
      setSemanticLoading(false);
    }
  };

  const clearSemanticSearch = () => {
    setSemanticQuery('');
    setSemanticResult(null);
    setSemanticError(null);
  };

  const cities = [
    'All Cities',
    'Delhi',
    'Mumbai',
    'Bangalore',
    'Chennai',
    'Hyderabad',
    'Goa',
    'Kochi',
    'Jaipur',
    'Udaipur',
    'Dubai',
    'Singapore',
    'Bali',
    'Maldives',
    'London',
    'Paris',
    'New York',
    'Tokyo',
  ];

  const semanticMatchesByHotelId = new Map<string, SemanticHotelMatch>();
  if (semanticResult) {
    semanticResult.results.forEach((m) => {
      if (m.hotel?.id) {
        semanticMatchesByHotelId.set(m.hotel.id, m);
      }
    });
  }

  const displayedHotels = semanticResult
    ? semanticResult.results.map((m) => m.hotel)
    : hotels;

  const filteredHotels = only360
    ? displayedHotels.filter((h) => h.virtualTour?.enabled && h.virtualTour?.panoramaUrl)
    : displayedHotels;

  const semanticPrompts = [
    'Luxury stay near airport with spa & pool',
    'Beachfront resort with breakfast included',
    'Executive suite with free cancellation',
  ];

  return (
    <div className="space-y-8 pb-16">
      {/* 1. HERO SEARCH HEADER */}
      <section className="rounded-3xl bg-[#14161F] text-white p-6 sm:p-10 shadow-2xl border border-white/10 space-y-6">
        <div className="max-w-3xl space-y-2">
          <div className="inline-flex items-center gap-2 px-3.5 py-1.5 rounded-full bg-amber-400/10 border border-amber-400/20 text-amber-400 text-xs font-bold shadow-glow-gold">
            <Building2 className="w-3.5 h-3.5" />
            <span>120+ Verified Global Stays & 360° Virtual Tours</span>
          </div>
          <h1 className="text-3xl sm:text-4xl font-black tracking-tight text-white">
            Find & Book Premium Accommodations
          </h1>
          <p className="text-xs sm:text-sm text-slate-300">
            Enjoy guaranteed room availability, interactive 360° virtual tours, and instant booking confirmation.
          </p>
        </div>

        {/* Search & Filter Form */}
        <form onSubmit={handleSearchSubmit} className="grid grid-cols-1 sm:grid-cols-12 gap-3 pt-2">
          <div className="sm:col-span-5 relative">
            <input
              type="text"
              placeholder="Search destination, city, or resort (e.g. Bali, Goa, Paris)"
              value={city}
              onChange={(e) => setCity(e.target.value)}
              className="w-full bg-[#181A22] border border-white/10 rounded-xl px-4 py-3 pl-10 text-sm text-white placeholder-slate-500 focus:outline-none focus:border-amber-400 transition font-medium"
            />
            <Search className="w-4 h-4 text-slate-400 absolute left-3.5 top-3.5 pointer-events-none" />
          </div>

          <div className="sm:col-span-3">
            <select
              value={minStars || ''}
              onChange={(e) => setMinStars(e.target.value ? Number(e.target.value) : undefined)}
              className="w-full bg-[#181A22] border border-white/10 rounded-xl px-4 py-3 text-sm text-white focus:outline-none focus:border-amber-400 transition cursor-pointer font-medium"
            >
              <option value="" className="bg-[#14161F]">All Star Ratings</option>
              <option value="5" className="bg-[#14161F]">5-Star Luxury Only</option>
              <option value="4" className="bg-[#14161F]">4-Star & Above</option>
              <option value="3" className="bg-[#14161F]">3-Star & Above</option>
            </select>
          </div>

          <div className="sm:col-span-2">
            <button
              type="button"
              onClick={() => setOnly360(!only360)}
              className={`w-full h-full min-h-[46px] rounded-xl border text-xs font-bold transition flex items-center justify-center gap-1.5 cursor-pointer ${only360
                ? 'bg-amber-400/20 border-amber-400 text-amber-400 shadow-glow-gold'
                : 'bg-[#181A22] border-white/10 text-slate-300 hover:bg-[#1F222E]'
                }`}
            >
              <Compass className="w-3.5 h-3.5" />
              <span>360° Tours</span>
            </button>
          </div>

          <div className="sm:col-span-2">
            <button
              type="submit"
              className="w-full h-full min-h-[46px] rounded-xl bg-gradient-to-r from-amber-400 to-amber-500 hover:from-amber-300 hover:to-amber-400 text-black font-extrabold text-sm shadow-glow-gold transition flex items-center justify-center gap-2 cursor-pointer"
            >
              <Search className="w-4 h-4 text-black" />
              <span>Search</span>
            </button>
          </div>
        </form>

        {/* Quick City Pills */}
        <div className="flex items-center gap-2 overflow-x-auto pb-1 scrollbar-none text-xs">
          <span className="text-slate-400 font-semibold shrink-0">Popular:</span>
          {cities.map((c) => {
            const isSelected = (c === 'All Cities' && !city) || city.toLowerCase() === c.toLowerCase();
            return (
              <button
                key={c}
                type="button"
                onClick={() => {
                  setCity(c === 'All Cities' ? '' : c);
                  setPage(0);
                  setSemanticResult(null);
                }}
                className={`px-3 py-1 rounded-full text-xs font-bold shrink-0 transition ${isSelected
                  ? 'bg-gradient-to-r from-amber-400 to-amber-500 text-black shadow-glow-gold'
                  : 'bg-[#181A22] text-slate-300 hover:bg-[#1F222E] border border-white/10'
                  }`}
              >
                {c}
              </button>
            );
          })}
        </div>
        {/* AI Semantic Search & Reranking Bar */}
        <div className="pt-3 border-t border-white/10 space-y-2.5">
          <div className="flex flex-wrap items-center gap-2">
            <span className="inline-flex items-center gap-1.5 text-xs font-extrabold text-amber-400">
              <Sparkles className="w-3.5 h-3.5" />
              AI Semantic Discovery
            </span>
            <span className="text-[11px] text-slate-400">
              Describe your ideal stay (amenities, mood, airport proximity, breakfast, refundable rooms)
            </span>
          </div>
          <div className="flex flex-col sm:flex-row gap-2.5">
            <div className="relative flex-1 min-w-0">
              <input
                type="text"
                placeholder="e.g. Quiet 5-star hotel near airport with infinity pool & breakfast"
                value={semanticQuery}
                onChange={(e) => setSemanticQuery(e.target.value)}
                onKeyDown={(e) => {
                  if (e.key === 'Enter') {
                    e.preventDefault();
                    runSemanticSearch();
                  }
                }}
                className="w-full bg-[#181A22] border border-amber-400/25 rounded-xl px-4 py-2.5 pl-10 pr-9 text-sm text-white placeholder-slate-500 focus:outline-none focus:border-amber-400 transition"
              />
              <Sparkles className="w-4 h-4 text-amber-400 absolute left-3.5 top-3 pointer-events-none" />
              {(semanticQuery || semanticResult) && (
                <button
                  type="button"
                  onClick={clearSemanticSearch}
                  aria-label="Clear AI search"
                  className="absolute right-2.5 top-2.5 p-0.5 text-slate-400 hover:text-white transition"
                >
                  <X className="w-4 h-4" />
                </button>
              )}
            </div>
            <button
              type="button"
              onClick={() => runSemanticSearch()}
              disabled={semanticLoading || !semanticQuery.trim()}
              className="px-5 py-2.5 rounded-xl bg-amber-400/15 hover:bg-amber-400/25 border border-amber-400/40 text-amber-300 font-bold text-xs sm:text-sm transition disabled:opacity-40 flex items-center justify-center gap-2 shrink-0 cursor-pointer"
            >
              <Sparkles className={`w-4 h-4 ${semanticLoading ? 'animate-spin' : ''}`} />
              <span>{semanticLoading ? 'Ranking...' : 'AI Match'}</span>
            </button>
          </div>
          <div className="flex flex-wrap items-center gap-2">
            {semanticPrompts.map((prompt) => (
              <button
                key={prompt}
                type="button"
                onClick={() => runSemanticSearch(prompt)}
                className="text-[11px] px-2.5 py-1 rounded-full bg-[#181A22] hover:bg-[#1F222E] text-slate-300 hover:text-amber-300 border border-white/10 transition cursor-pointer"
              >
                {prompt}
              </button>
            ))}
          </div>
          {semanticError && (
            <p className="text-xs text-rose-400">{semanticError}</p>
          )}
        </div>
      </section>

      {/* 2. RESULTS GRID */}
      <section className="space-y-6">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div>
            <h2 className="text-xl font-black text-white tracking-tight">
              {semanticResult
                ? `AI Matches for "${semanticResult.query}"`
                : city
                  ? `Hotels in ${city}`
                  : 'All Featured Hotels & Resorts'}
            </h2>
            <p className="text-xs text-slate-400 mt-0.5">
              {semanticResult ? (
                <>
                  {semanticResult.aiPowered
                    ? `Ranked via MongoDB Voyage AI (${semanticResult.rerankModel || 'rerank'})`
                    : 'Ranked via Smart Keyword Relevance'}{' '}
                  · {filteredHotels.length} top matches from {semanticResult.totalCandidates} stays ({semanticResult.latencyMs}ms)
                </>
              ) : (
                <>Showing {filteredHotels.length} of {totalCount} verified properties across 32 destinations</>
              )}
            </p>
          </div>
          {semanticResult && (
            <button
              type="button"
              onClick={clearSemanticSearch}
              className="px-3 py-1.5 rounded-xl bg-[#14161F] hover:bg-[#1F222E] border border-white/10 text-xs font-bold text-slate-300 hover:text-white transition"
            >
              Back to All Hotels
            </button>
          )}
        </div>

        {(loading || semanticLoading) ? (
          <div className="space-y-4">
            {retryAttempt > 0 && (
              <p className="text-xs text-amber-400 font-bold">
                Waking up the hotel server… retrying (attempt {retryAttempt + 1} of 4)
              </p>
            )}
            <div className="grid grid-cols-1 md:grid-cols-2 lg:grid-cols-3 gap-6">
              {[1, 2, 3, 4, 5, 6].map((i) => (
                <HotelCardSkeleton key={i} />
              ))}
            </div>
          </div>
        ) : loadError && filteredHotels.length === 0 ? (
          <div className="p-12 rounded-2xl bg-[#14161F] border border-white/10 text-center space-y-4 shadow-xl">
            <h3 className="text-lg font-black text-white">Hotels Are Loading Slowly</h3>
            <p className="text-xs text-slate-400 max-w-sm mx-auto">{loadError}</p>
            <button
              type="button"
              onClick={() => setReloadKey((k) => k + 1)}
              className="px-4 py-2 rounded-xl bg-gradient-to-r from-amber-400 to-amber-500 hover:from-amber-300 hover:to-amber-400 text-black text-xs font-extrabold transition shadow-glow-gold"
            >
              Try Again
            </button>
          </div>
        ) : filteredHotels.length === 0 ? (
          <div className="p-12 rounded-2xl bg-[#14161F] border border-white/10 text-center space-y-4 shadow-xl">
            <div className="w-14 h-14 rounded-2xl bg-amber-400/10 text-amber-400 border border-amber-400/20 flex items-center justify-center mx-auto shadow-glow-gold">
              <Building2 className="w-7 h-7" />
            </div>
            <h3 className="text-lg font-black text-white">No Hotels Found</h3>
            <p className="text-xs text-slate-400 max-w-sm mx-auto">
              No hotels match your search criteria. Try clearing the filter or choosing another destination city.
            </p>
            <button
              type="button"
              onClick={() => {
                setCity('');
                setMinStars(undefined);
                setOnly360(false);
              }}
              className="px-4 py-2 rounded-xl bg-gradient-to-r from-amber-400 to-amber-500 hover:from-amber-300 hover:to-amber-400 text-black text-xs font-extrabold transition shadow-glow-gold"
            >
              Reset Search
            </button>
          </div>
        ) : (
          <motion.div
            variants={staggerContainerVariants}
            initial="hidden"
            animate="visible"
            className="grid grid-cols-1 md:grid-cols-2 lg:grid-cols-3 gap-6"
          >
            {filteredHotels.map((hotel, hIdx) => {
              const photos = resolveHotelPhotos(hotel);
              const thumbnail = sizedPhotoUrl(photos[0], 640);
              const propertyPano = resolveDistinctPanorama(
                hotel.id,
                'LOBBY',
                hotel.name,
                hIdx,
                hotel.virtualTour?.panoramaUrl
              );

              const semanticMatch = semanticMatchesByHotelId.get(hotel.id);
              const matchPercent = semanticMatch ? Math.round(semanticMatch.relevanceScore * 100) : null;

              return (
                <motion.div
                  key={hotel.id}
                  variants={cardEntranceVariants}
                  whileHover={{ y: -4, transition: { duration: 0.2, ease: [0.22, 1, 0.36, 1] } }}
                  className="rounded-2xl bg-[#14161F] border border-white/10 hover:border-amber-500/40 hover:shadow-card-hover overflow-hidden group flex flex-col justify-between transition-colors duration-300"
                >
                  <div>
                    {/* Hotel Image with Badges & 360 Button */}
                    <div className="relative h-52 overflow-hidden bg-[#181A22]">
                      <ImageWithFallback
                        src={thumbnail}
                        alt={hotel.name}
                        containerClassName="w-full h-full"
                        className="w-full h-full object-cover transition-transform duration-500 group-hover:scale-105"
                      />
                      <span className="absolute top-3 left-3 px-2.5 py-1 rounded-full bg-[#0B0C10]/85 backdrop-blur-md text-amber-400 text-[11px] font-bold flex items-center gap-1 border border-white/10 shadow-md">
                        <Star className="w-3 h-3 fill-amber-400 text-amber-400" />
                        {hotel.starRating}-Star
                      </span>

                      {/* 360 Tour Interactive Badge — 100% Available for Every Hotel */}
                      <button
                        type="button"
                        onClick={(e) => {
                          e.preventDefault();
                          e.stopPropagation();
                          setActive360({
                            url: propertyPano,
                            title: hotel.name,
                            subtitle: 'Drag in 360° to explore the property perspective',
                            category: 'LOBBY',
                          });
                        }}
                        className="absolute bottom-3 left-3 px-3 py-1 rounded-full bg-black/80 hover:bg-amber-400 hover:text-black text-amber-400 border border-amber-400/40 backdrop-blur-md text-[11px] font-black flex items-center gap-1.5 shadow-glow-gold transition-all duration-200 hover:scale-105 cursor-pointer"
                        title="Click to explore 360° Virtual Tour"
                      >
                        <Compass className="w-3.5 h-3.5 animate-spin-slow" />
                        <span>360° Tour</span>
                      </button>

                      {hotel.nearestAirportCode && (
                        <span className="absolute top-3 right-3 px-2 py-0.5 rounded-md bg-[#0B0C10]/85 text-amber-400 font-mono text-[10px] font-bold border border-white/10">
                          {hotel.nearestAirportCode}
                        </span>
                      )}
                    </div>

                    {/* Content */}
                    <div className="p-5 space-y-3">
                      <div>
                        <div className="flex items-center justify-between">
                          <h3 className="text-lg font-black text-white group-hover:text-amber-400 transition line-clamp-1">
                            {hotel.name}
                          </h3>
                        </div>
                        <p className="text-xs text-slate-400 flex items-center gap-1 mt-1">
                          <MapPin className="w-3.5 h-3.5 text-amber-400 shrink-0" />
                          <span>
                            {hotel.address?.city}, {hotel.address?.country}
                          </span>
                        </p>
                      </div>

                      {/* Amenities Preview & AI Match Reasons */}
                      <div className="flex flex-wrap gap-1.5 pt-1">
                        {matchPercent !== null && (
                          <span className="text-[10px] font-black text-amber-300 bg-amber-400/15 px-2 py-0.5 rounded-md border border-amber-400/30 inline-flex items-center gap-1">
                            <Sparkles className="w-2.5 h-2.5" />
                            {matchPercent}% Match
                          </span>
                        )}
                        {(semanticMatch && semanticMatch.matchReasons.length > 0
                          ? semanticMatch.matchReasons.slice(0, 3)
                          : hotel.amenities?.slice(0, 3) || []
                        ).map((amenity) => (
                          <span
                            key={amenity}
                            className="text-[10px] font-semibold text-slate-300 bg-[#181A22] px-2 py-0.5 rounded-md border border-white/5"
                          >
                            {amenity}
                          </span>
                        ))}
                      </div>
                    </div>
                  </div>

                  {/* Pricing & CTA Footer */}
                  <div className="p-5 pt-3 border-t border-white/5 flex items-center justify-between">
                    <div>
                      <span className="text-[10px] text-slate-400 font-medium block">Starting rate</span>
                      <div className="text-xl font-black text-amber-400">
                        <AnimatedPrice value={hotel.baseNightlyRate || 0} />
                        <span className="text-xs text-slate-400 font-normal"> / night</span>
                      </div>
                    </div>

                    <Link
                      to={`/hotels/${hotel.id}`}
                      className="px-4 py-2.5 rounded-xl bg-gradient-to-r from-amber-400 to-amber-500 hover:from-amber-300 hover:to-amber-400 active:scale-95 text-black text-xs font-black flex items-center gap-1.5 transition shadow-glow-gold"
                    >
                      <span>Select Rooms</span>
                      <ArrowRight className="w-3.5 h-3.5 text-black" />
                    </Link>
                  </div>
                </motion.div>
              );
            })}
          </motion.div>
        )}

        {/* Pagination */}
        {!semanticResult && totalPages > 1 && (
          <div className="flex items-center justify-center gap-2 pt-6">
            <button
              type="button"
              disabled={page === 0}
              onClick={() => setPage((p) => Math.max(0, p - 1))}
              className="px-4 py-2 rounded-xl bg-[#14161F] border border-white/10 text-xs font-bold text-slate-300 hover:bg-[#1F222E] disabled:opacity-40 transition"
            >
              Previous
            </button>
            <span className="text-xs font-bold text-slate-400 px-3">
              Page {page + 1} of {totalPages}
            </span>
            <button
              type="button"
              disabled={page >= totalPages - 1}
              onClick={() => setPage((p) => p + 1)}
              className="px-4 py-2 rounded-xl bg-[#14161F] border border-white/10 text-xs font-bold text-slate-300 hover:bg-[#1F222E] disabled:opacity-40 transition"
            >
              Next
            </button>
          </div>
        )}
      </section>

      {/* 360 Panorama Modal Viewer */}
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
    </div>
  );
};
