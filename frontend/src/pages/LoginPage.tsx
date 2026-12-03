import React, { useState, useEffect, useCallback } from 'react';
import { Link, useNavigate, useLocation } from 'react-router-dom';
import { LogIn, Lock, Mail, AlertCircle, Eye, EyeOff, Sparkles, RefreshCw } from 'lucide-react';
import { useAuth } from '../context/AuthContext';
import { BrandLogo } from '../components/BrandLogo';
import { GoogleSignInButton } from '../components/GoogleSignInButton';
import { warmupBackend, warmupFastPing } from '../services/warmupService';

export const LoginPage: React.FC = () => {
  const navigate = useNavigate();
  const location = useLocation();
  const { login, loginWithGoogle } = useAuth();

  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [rememberMe, setRememberMe] = useState(true);
  const [showPassword, setShowPassword] = useState(false);
  const [loading, setLoading] = useState(false);
  const [slowNoticeStage, setSlowNoticeStage] = useState<number>(0);
  const [error, setError] = useState<string | null>(null);

  // Parse redirect destination safely: allow only relative internal paths to prevent open redirects
  const searchParams = new URLSearchParams(location.search);
  const redirectParam = searchParams.get('redirect') || searchParams.get('returnUrl');
  const stateFromLoc = (location.state as any)?.from;
  const stateFrom = stateFromLoc
    ? `${stateFromLoc.pathname || '/'}${stateFromLoc.search || ''}${stateFromLoc.hash || ''}`
    : null;
  const rawRedirect = redirectParam ? decodeURIComponent(redirectParam) : stateFrom;
  const from = rawRedirect && rawRedirect.startsWith('/') && !rawRedirect.startsWith('//') ? rawRedirect : '/';

  // Proactively warm up cloud backend as soon as the user opens the Login page
  useEffect(() => {
    warmupBackend();
  }, []);

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!email.trim() || !password) {
      setError('Please fill in both email and password.');
      return;
    }

    const timer1 = setTimeout(() => setSlowNoticeStage(1), 2200);
    const timer2 = setTimeout(() => setSlowNoticeStage(2), 6500);

    try {
      setLoading(true);
      setError(null);
      await login({ email: email.trim(), password, rememberMe });
      navigate(from, { replace: true });
    } catch (err: any) {
      setError(err?.message || 'Invalid email or password credentials.');
    } finally {
      clearTimeout(timer1);
      clearTimeout(timer2);
      setSlowNoticeStage(0);
      setLoading(false);
    }
  };


  const handleGoogleSuccess = useCallback(async (credential: string) => {
    try {
      setLoading(true);
      setError(null);
      await loginWithGoogle(credential, rememberMe);
      navigate(from, { replace: true });
    } catch (err: any) {
      setError(err?.message || 'Google authentication failed. Please try again.');
    } finally {
      setLoading(false);
    }
  }, [loginWithGoogle, rememberMe, navigate, from]);

  const handleGoogleError = useCallback((errorMessage: string) => {
    setError(errorMessage);
  }, []);

  return (
    <div className="max-w-md mx-auto py-10 sm:py-14 px-4">
      <div className="rounded-3xl bg-[#14161F] border border-white/10 p-7 sm:p-8 shadow-2xl space-y-6">
        <div className="text-center space-y-3">
          <BrandLogo size="xl" withLink={true} className="mx-auto justify-center" />
          <div className="space-y-1">
            <h1 className="text-2xl font-black text-white tracking-tight">Sign In to SmartTravel</h1>
            <p className="text-xs text-slate-400">Access your live flight bookings, hotels & digital boarding passes</p>
          </div>
        </div>

        {error && (
          <div className="p-3.5 rounded-xl bg-rose-500/15 border border-rose-500/30 text-rose-400 text-xs font-semibold flex items-center justify-between gap-2.5">
            <div className="flex items-center gap-2.5">
              <AlertCircle className="w-4 h-4 shrink-0 text-rose-400" />
              <span>{error}</span>
            </div>
            {error.toLowerCase().includes('retry') && !loading && (
              <button
                type="button"
                onClick={(e) => handleSubmit(e as any)}
                className="px-2.5 py-1 bg-rose-500/20 hover:bg-rose-500/30 text-rose-300 font-bold rounded-lg transition text-[11px] shrink-0"
              >
                Retry Now
              </button>
            )}
          </div>
        )}

        {/* Google One-Click Federated Sign-In */}
        <div className="space-y-4">
          <GoogleSignInButton
            onSuccess={handleGoogleSuccess}
            onError={handleGoogleError}
            disabled={loading}
            rememberMe={rememberMe}
          />

          <div className="relative flex items-center justify-center my-1">
            <div className="border-t border-white/10 w-full" />
            <span className="bg-[#14161F] px-3 text-[10px] font-semibold text-slate-400 uppercase tracking-wider whitespace-nowrap relative">
              Or continue with email
            </span>
            <div className="border-t border-white/10 w-full" />
          </div>
        </div>

        {/* Quick Demo Credentials Autofill */}
        <div className="p-3 rounded-2xl bg-[#181A22] border border-white/10 space-y-2">
          <div className="flex items-center justify-between text-[11px]">
            <span className="text-slate-400 font-medium flex items-center gap-1.5">
              <Sparkles className="w-3.5 h-3.5 text-amber-400" />
              Quick Demo Logins:
            </span>
            <span className="text-[10px] text-amber-400/80 font-mono">Click to autofill</span>
          </div>
          <div className="grid grid-cols-2 gap-2">
            <button
              type="button"
              onClick={() => {
                setEmail('user@smarttravel.com');
                setPassword('User@123');
                setError(null);
              }}
              className="px-2.5 py-1.5 rounded-lg bg-white/5 hover:bg-amber-400/10 border border-white/10 hover:border-amber-400/30 text-left transition group cursor-pointer"
            >
              <div className="text-[11px] font-bold text-white group-hover:text-amber-400">Demo User</div>
              <div className="text-[10px] text-slate-400 font-mono truncate">User@123</div>
            </button>
            <button
              type="button"
              onClick={() => {
                setEmail('admin@smarttravel.com');
                setPassword('Admin@123');
                setError(null);
              }}
              className="px-2.5 py-1.5 rounded-lg bg-white/5 hover:bg-amber-400/10 border border-white/10 hover:border-amber-400/30 text-left transition group cursor-pointer"
            >
              <div className="text-[11px] font-bold text-white group-hover:text-amber-400">Admin Account</div>
              <div className="text-[10px] text-slate-400 font-mono truncate">Admin@123</div>
            </button>
          </div>
        </div>

        <form onSubmit={handleSubmit} className="space-y-4">
          <div className="space-y-1">
            <label className="text-xs font-bold text-slate-300">Email Address</label>
            <div className="relative">
              <Mail className="w-4 h-4 text-slate-400 absolute left-3.5 top-3" />
              <input
                type="email"
                placeholder="traveler@example.com"
                value={email}
                onChange={(e) => setEmail(e.target.value)}
                onFocus={warmupFastPing}
                required
                className="w-full bg-[#181A22] border border-white/10 rounded-xl pl-10 pr-4 py-2.5 text-xs text-white placeholder-slate-500 focus:outline-none focus:border-amber-400 transition font-medium"
              />
            </div>
          </div>

          <div className="space-y-1">
            <label className="text-xs font-bold text-slate-300">Password</label>
            <div className="relative">
              <Lock className="w-4 h-4 text-slate-400 absolute left-3.5 top-3" />
              <input
                type={showPassword ? 'text' : 'password'}
                placeholder="••••••••••••"
                value={password}
                onChange={(e) => setPassword(e.target.value)}
                onFocus={warmupFastPing}
                required
                className="w-full bg-[#181A22] border border-white/10 rounded-xl pl-10 pr-10 py-2.5 text-xs text-white placeholder-slate-500 focus:outline-none focus:border-amber-400 transition font-medium"
              />
              <button
                type="button"
                onClick={() => setShowPassword(!showPassword)}
                className="absolute right-3 top-3 text-slate-400 hover:text-white transition"
                aria-label="Toggle password visibility"
              >
                {showPassword ? <EyeOff className="w-4 h-4" /> : <Eye className="w-4 h-4" />}
              </button>
            </div>
          </div>

          <div className="flex items-center justify-between pt-1 text-xs">
            <label className="flex items-center gap-2 cursor-pointer select-none text-slate-300">
              <input
                type="checkbox"
                checked={rememberMe}
                onChange={(e) => setRememberMe(e.target.checked)}
                className="rounded bg-[#181A22] border-white/20 text-amber-400 focus:ring-amber-400"
              />
              <span>Remember me</span>
            </label>
          </div>

          <button
            type="submit"
            disabled={loading}
            className="w-full py-3.5 rounded-xl bg-gradient-to-r from-amber-400 to-amber-500 hover:from-amber-300 hover:to-amber-400 text-black font-black text-xs sm:text-sm shadow-glow-gold transition flex items-center justify-center gap-2 disabled:opacity-50 cursor-pointer"
          >
            {loading ? (
              <span className="flex items-center gap-2 text-black">
                <span className="w-4 h-4 border-2 border-black/30 border-t-black rounded-full animate-spin"></span>
                <span>Authenticating...</span>
              </span>
            ) : (
              <>
                <LogIn className="w-4 h-4 text-black" />
                <span>Sign In with Email</span>
              </>
            )}
          </button>

          {slowNoticeStage === 1 && (
            <p className="text-[11px] text-amber-400 font-medium text-center animate-pulse pt-1 flex items-center justify-center gap-1.5">
              <RefreshCw className="w-3 h-3 animate-spin text-amber-400" />
              <span>Connecting securely to SmartTravel authentication service...</span>
            </p>
          )}

          {slowNoticeStage === 2 && (
            <div className="pt-2 p-3 rounded-xl bg-amber-500/10 border border-amber-500/20 text-center space-y-1.5">
              <p className="text-[11px] text-amber-300 font-bold flex items-center justify-center gap-1.5">
                <Sparkles className="w-3.5 h-3.5 text-amber-400" />
                <span>Waking cloud instance from standby...</span>
              </p>
              <p className="text-[10px] text-slate-400">
                Cloud container is spinning up. Your session is connecting and will complete automatically.
              </p>
              <div className="w-full bg-amber-500/20 h-1 rounded-full overflow-hidden">
                <div className="bg-amber-400 h-full w-2/3 animate-[pulse_1.5s_infinite]"></div>
              </div>
            </div>
          )}
        </form>

        <div className="pt-2 text-center text-xs text-slate-400">
          Don&apos;t have an account?{' '}
          <Link to={{ pathname: '/register', search: location.search }} className="text-amber-400 font-bold hover:underline">
            Register for Free
          </Link>
        </div>
      </div>
    </div>
  );
};
