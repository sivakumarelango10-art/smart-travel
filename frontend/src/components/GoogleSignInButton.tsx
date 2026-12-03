import React, { useCallback, useEffect, useRef, useState } from 'react';
import { AlertCircle, RefreshCw } from 'lucide-react';

interface GoogleSignInButtonProps {
  onSuccess: (credential: string) => void | Promise<void>;
  onError?: (errorMessage: string) => void;
  disabled?: boolean;
  text?: 'signin_with' | 'signup_with' | 'continue_with';
  rememberMe?: boolean;
}

interface GoogleCredentialResponse {
  credential?: string;
  select_by?: string;
  clientId?: string;
}

declare global {
  interface Window {
    google?: {
      accounts: {
        id: {
          initialize: (config: {
            client_id: string;
            callback: (response: GoogleCredentialResponse) => void;
            auto_select?: boolean;
            cancel_on_tap_outside?: boolean;
            context?: 'signin' | 'signup' | 'use';
            ux_mode?: 'popup' | 'redirect';
            itp_support?: boolean;
          }) => void;
          renderButton: (
            parent: HTMLElement,
            options: {
              type?: 'standard' | 'icon';
              theme?: 'outline' | 'filled_blue' | 'filled_black';
              size?: 'large' | 'medium' | 'small';
              text?: 'signin_with' | 'signup_with' | 'continue_with' | 'signin';
              shape?: 'rectangular' | 'pill' | 'circle' | 'square';
              logo_alignment?: 'left' | 'center';
              width?: number;
            }
          ) => void;
          prompt: (notification?: (notification: any) => void) => void;
          disableAutoSelect: () => void;
        };
      };
    };
  }
}

const GSI_SCRIPT_ID = 'google-gsi-script';
const GSI_SCRIPT_SRC = 'https://accounts.google.com/gsi/client';

// Module-level guards prevent duplicate google.accounts.id.initialize() calls across StrictMode and route transitions
let initializedClientId: string | null = null;
let activeCredentialHandler: ((response: GoogleCredentialResponse) => void) | null = null;

export const GoogleSignInButton: React.FC<GoogleSignInButtonProps> = ({
  onSuccess,
  onError,
  disabled = false,
  text = 'continue_with',
}) => {
  const wrapperRef = useRef<HTMLDivElement>(null);
  const googleBtnContainerRef = useRef<HTMLDivElement>(null);
  const onSuccessRef = useRef(onSuccess);
  const onErrorRef = useRef(onError);
  const lastRenderedWidthRef = useRef<number>(0);

  const [scriptStatus, setScriptStatus] = useState<'loading' | 'ready' | 'error'>(() =>
    typeof window !== 'undefined' && window.google?.accounts?.id ? 'ready' : 'loading'
  );
  const [isProcessing, setIsProcessing] = useState<boolean>(false);
  const [initError, setInitError] = useState<string | null>(null);
  const [containerWidth, setContainerWidth] = useState<number>(320);
  const [reloadNonce, setReloadNonce] = useState<number>(0);

  const clientId = (import.meta.env.VITE_GOOGLE_CLIENT_ID || '').trim();

  useEffect(() => {
    onSuccessRef.current = onSuccess;
  }, [onSuccess]);

  useEffect(() => {
    onErrorRef.current = onError;
  }, [onError]);

  // Track responsive container width for official Google button rendering (Google supports 200..400px)
  useEffect(() => {
    const el = wrapperRef.current;
    if (!el) return;

    const updateWidth = () => {
      const measured = Math.floor(el.getBoundingClientRect().width);
      if (measured > 0) {
        const clamped = Math.min(400, Math.max(220, measured));
        setContainerWidth((prev) => (Math.abs(prev - clamped) >= 4 ? clamped : prev));
      }
    };

    updateWidth();
    if (typeof ResizeObserver !== 'undefined') {
      const observer = new ResizeObserver(updateWidth);
      observer.observe(el);
      return () => observer.disconnect();
    }
    window.addEventListener('resize', updateWidth);
    return () => window.removeEventListener('resize', updateWidth);
  }, []);

  // Load Google Identity Services script cleanly with timeout & cleanup
  useEffect(() => {
    if (!clientId) {
      return;
    }

    if (window.google?.accounts?.id) {
      setScriptStatus('ready');
      return;
    }

    setScriptStatus('loading');
    setInitError(null);

    let cancelled = false;
    const handleLoad = () => {
      if (cancelled) return;
      if (window.google?.accounts?.id) {
        setScriptStatus('ready');
      } else {
        setScriptStatus('error');
        setInitError('Google Sign-In failed to initialize.');
      }
    };

    const handleError = () => {
      if (cancelled) return;
      setScriptStatus('error');
      setInitError('Unable to load Google Sign-In. Please check your network or ad blocker.');
    };

    let script = document.getElementById(GSI_SCRIPT_ID) as HTMLScriptElement | null;
    if (!script) {
      script = document.createElement('script');
      script.id = GSI_SCRIPT_ID;
      script.src = GSI_SCRIPT_SRC;
      script.async = true;
      script.defer = true;
      document.head.appendChild(script);
    }

    script.addEventListener('load', handleLoad);
    script.addEventListener('error', handleError);

    const timeoutId = window.setTimeout(() => {
      if (!cancelled && !window.google?.accounts?.id) {
        setScriptStatus('error');
        setInitError('Google Sign-In timed out while loading. Please retry.');
      }
    }, 8000);

    return () => {
      cancelled = true;
      window.clearTimeout(timeoutId);
      script?.removeEventListener('load', handleLoad);
      script?.removeEventListener('error', handleError);
    };
  }, [clientId, reloadNonce]);

  // Register active credential callback and initialize GSI once per clientId
  useEffect(() => {
    activeCredentialHandler = async (response: GoogleCredentialResponse) => {
      if (!response?.credential || !response.credential.trim()) {
        onErrorRef.current?.('Google did not return a sign-in credential. Please try again.');
        return;
      }

      setIsProcessing(true);
      try {
        await onSuccessRef.current(response.credential);
      } catch (err: any) {
        onErrorRef.current?.(err?.message || 'Google authentication failed.');
      } finally {
        setIsProcessing(false);
      }
    };

    return () => {
      activeCredentialHandler = null;
    };
  }, []);

  useEffect(() => {
    if (scriptStatus !== 'ready' || !window.google?.accounts?.id || !clientId) {
      return;
    }

    let originCheckTimeoutId: number | undefined;
    try {
      if (initializedClientId !== clientId) {
        window.google.accounts.id.initialize({
          client_id: clientId,
          callback: (response: GoogleCredentialResponse) => {
            if (activeCredentialHandler) {
              activeCredentialHandler(response);
            }
          },
          auto_select: false,
          cancel_on_tap_outside: true,
          ux_mode: 'popup',
          itp_support: true,
        });
        initializedClientId = clientId;
      }

      const container = googleBtnContainerRef.current;
      if (container && lastRenderedWidthRef.current !== containerWidth) {
        container.innerHTML = '';
        window.google.accounts.id.renderButton(container, {
          type: 'standard',
          theme: 'filled_black',
          size: 'large',
          text,
          shape: 'rectangular',
          logo_alignment: 'left',
          width: containerWidth,
        });
        lastRenderedWidthRef.current = containerWidth;
      }
      setInitError(null);

      // Detect if Google GSI rejected the current origin (leaves iframe collapsed at 0x0)
      originCheckTimeoutId = window.setTimeout(() => {
        const renderedIframe = container?.querySelector('iframe');
        if (renderedIframe) {
          const rect = renderedIframe.getBoundingClientRect();
          if (rect.width === 0 && rect.height === 0) {
            const origin = window.location.origin;
            const msg = `Google Sign-In is not authorized for ${origin}. Add it to Authorized JavaScript Origins or use email sign-in.`;
            setInitError(msg);
          }
        }
      }, 2500);
    } catch (err: any) {
      const msg = err?.message || 'Failed to initialize Google Sign-In button.';
      setInitError(msg);
      onErrorRef.current?.(msg);
    }

    return () => {
      if (originCheckTimeoutId) {
        window.clearTimeout(originCheckTimeoutId);
      }
    };
  }, [scriptStatus, clientId, text, containerWidth]);

  // Ensure initial renderButton runs even if containerWidth didn't change on remount
  useEffect(() => {
    lastRenderedWidthRef.current = 0;
  }, [text]);

  const handleRetryScript = useCallback(() => {
    const existing = document.getElementById(GSI_SCRIPT_ID);
    if (existing) {
      existing.remove();
    }
    initializedClientId = null;
    lastRenderedWidthRef.current = 0;
    setInitError(null);
    setReloadNonce((n) => n + 1);
  }, []);

  if (!clientId) {
    return (
      <div className="w-full rounded-xl bg-[#181A22] border border-white/10 px-4 py-2.5 text-xs text-slate-400 flex items-center justify-center gap-2">
        <AlertCircle className="w-4 h-4 text-amber-400 shrink-0" />
        <span>Google Sign-In is unavailable (missing OAuth Client ID configuration).</span>
      </div>
    );
  }

  if (scriptStatus === 'error' || initError) {
    return (
      <div className="w-full rounded-xl bg-rose-500/10 border border-rose-500/25 px-3.5 py-2.5 text-xs text-rose-300 flex items-center justify-between gap-2">
        <span className="flex items-center gap-2">
          <AlertCircle className="w-4 h-4 text-rose-400 shrink-0" />
          <span>{initError || 'Google Sign-In could not be loaded.'}</span>
        </span>
        <button
          type="button"
          onClick={handleRetryScript}
          className="px-2.5 py-1 rounded-lg bg-white/10 hover:bg-white/20 text-white font-semibold flex items-center gap-1 shrink-0 transition cursor-pointer"
        >
          <RefreshCw className="w-3 h-3" />
          <span>Retry</span>
        </button>
      </div>
    );
  }

  return (
    <div ref={wrapperRef} className="w-full relative flex flex-col items-center justify-center">
      {scriptStatus === 'loading' && (
        <div className="w-full min-h-[44px] py-2.5 px-4 rounded-xl bg-[#181A22] border border-white/15 text-slate-300 text-xs font-medium flex items-center justify-center gap-2">
          <span className="w-3.5 h-3.5 border-2 border-amber-400/30 border-t-amber-400 rounded-full animate-spin" />
          <span>Loading Google Sign-In...</span>
        </div>
      )}

      {/* Official Google Identity Services Button (Visible & Interactive Across Desktop/iOS/Android) */}
      <div
        ref={googleBtnContainerRef}
        className={`w-full flex justify-center overflow-hidden rounded-xl transition-opacity ${
          scriptStatus === 'loading' ? 'hidden' : ''
        } ${disabled || isProcessing ? 'opacity-50 pointer-events-none' : ''}`}
      />

      {isProcessing && (
        <div className="mt-2 flex items-center justify-center gap-2 text-amber-400 text-xs font-semibold">
          <span className="w-3.5 h-3.5 border-2 border-amber-400/30 border-t-amber-400 rounded-full animate-spin" />
          <span>Verifying Google account...</span>
        </div>
      )}
    </div>
  );
};
