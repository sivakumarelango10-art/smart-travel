import React, { useState, useEffect } from 'react';
import QRCode from 'qrcode';

interface RealQRCodeProps {
  value: string;
  size?: number;
  className?: string;
  darkColor?: string;
  lightColor?: string;
  includeMargin?: boolean;
}

/** Renders a real, high-resolution QR code with a standards-sized quiet zone. */
export const RealQRCode: React.FC<RealQRCodeProps> = ({
  value,
  size = 160,
  className = '',
  darkColor = '#000000',
  lightColor = '#ffffff',
  includeMargin = true,
}) => {
  const [dataUrl, setDataUrl] = useState('');
  const [error, setError] = useState(false);

  useEffect(() => {
    let active = true;
    setDataUrl('');
    setError(false);

    if (!value || !value.trim()) {
      setError(true);
      return () => { active = false; };
    }

    QRCode.toDataURL(value.trim(), {
      width: Math.max(384, size * 3),
      margin: includeMargin ? 4 : 4,
      errorCorrectionLevel: 'Q',
      color: { dark: darkColor, light: lightColor },
    })
      .then((url) => { if (active) setDataUrl(url); })
      .catch((err) => {
        console.error('QR code generation failed', err);
        if (active) setError(true);
      });

    return () => { active = false; };
  }, [value, size, darkColor, lightColor, includeMargin]);

  if (error) return (
    <div role="alert" aria-label="QR code unavailable" style={{ width: size, minHeight: size }}
      className={`bg-white text-rose-700 rounded-xl flex items-center justify-center p-2 text-center text-[10px] font-semibold border border-rose-200 ${className}`}>
      QR unavailable
    </div>
  );

  if (!dataUrl) return (
    <div aria-label="Generating QR code" style={{ width: size, height: size }}
      className={`bg-white rounded-xl animate-pulse border border-slate-200 ${className}`} />
  );

  return <img src={dataUrl} alt="Scannable QR code" aria-label="Scannable QR code"
    style={{ width: size, height: size, imageRendering: 'pixelated' }}
    className={`rounded-xl block object-contain select-none shadow-sm ${className}`}
    loading="eager" decoding="sync" draggable={false} />;
};
