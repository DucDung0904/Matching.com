import React, { useEffect, useState } from 'react';

interface AvatarFrameProps {
  avatarUrl?: string | null;
  displayName: string;
  size?: number;
  className?: string;
  blurPx?: number;
}

function getInitials(displayName: string): string {
  return (displayName || '?')
    .trim()
    .split(/\s+/)
    .slice(0, 2)
    .map((part) => part.charAt(0).toUpperCase())
    .join('');
}

/**
 * Khung ảnh đại diện tròn chuẩn Stitch (Warm Modern Connection & Nocturne Intimacy).
 * Hỗ trợ hiệu ứng làm mờ nghệ thuật (blurPx) cho chế độ Blind Match.
 */
export const AvatarFrame: React.FC<AvatarFrameProps> = ({
  avatarUrl,
  displayName,
  size = 48,
  className = '',
  blurPx = 0,
}) => {
  const [imgError, setImgError] = useState(false);

  useEffect(() => {
    setImgError(false);
  }, [avatarUrl]);

  const initials = getInitials(displayName);
  const showImage = Boolean(avatarUrl && avatarUrl.trim().length > 0 && !imgError);

  return (
    <div
      className={`rounded-full overflow-hidden bg-surface-container-high border border-outline-variant/50 inline-flex items-center justify-center shrink-0 select-none ${className}`}
      style={{ width: size, height: size }}
    >
      {showImage ? (
        <img
          src={avatarUrl!}
          alt={displayName}
          referrerPolicy="no-referrer"
          onError={() => setImgError(true)}
          className="w-full h-full object-cover transition-all duration-500"
          style={blurPx > 0 ? { filter: `blur(${blurPx}px) scale(1.08)` } : undefined}
        />
      ) : (
        <span
          className="font-serif font-bold text-primary-container dark:text-primary tracking-tight"
          style={{
            fontSize: Math.max(12, Math.round(size * 0.36)),
            filter: blurPx > 0 ? `blur(${Math.min(6, blurPx / 2)}px)` : undefined,
          }}
        >
          {initials}
        </span>
      )}
    </div>
  );
};

interface ProfilePortraitBannerProps {
  avatarUrl?: string | null;
  displayName: string;
  seedId?: number;
  className?: string;
}

const WARM_GRADIENTS = [
  'from-amber-200/70 via-rose-100/60 to-blue-200/70 dark:from-indigo-950 dark:via-slate-900 dark:to-amber-950/70',
  'from-blue-200/70 via-indigo-100/60 to-amber-100/70 dark:from-slate-900 dark:via-indigo-950 dark:to-purple-950/80',
  'from-rose-200/65 via-amber-100/65 to-orange-100/70 dark:from-zinc-900 dark:via-rose-950/70 dark:to-indigo-950',
  'from-emerald-100/70 via-amber-100/60 to-blue-100/70 dark:from-slate-950 dark:via-teal-950/60 dark:to-indigo-950',
];

/**
 * Khung ảnh chân dung lớn (Editorial Portrait Viewport) cho thẻ Gợi ý Hôm nay & Khám phá.
 * Tự động xử lý mượt mà cả ảnh chụp thật, avatar SVG (DiceBear) và chữ cái đầu.
 */
export const ProfilePortraitBanner: React.FC<ProfilePortraitBannerProps> = ({
  avatarUrl,
  displayName,
  seedId = 1,
  className = 'h-80',
}) => {
  const [imgError, setImgError] = useState(false);

  useEffect(() => {
    setImgError(false);
  }, [avatarUrl]);

  const cleanUrl = avatarUrl?.trim() || '';
  const hasImage = cleanUrl.length > 0 && !imgError;
  const isSvgAvatar = cleanUrl.includes('dicebear.com') || cleanUrl.endsWith('.svg');
  const gradientClass = WARM_GRADIENTS[Math.abs(seedId) % WARM_GRADIENTS.length];
  const initials = getInitials(displayName);

  return (
    <div
      className={`relative w-full overflow-hidden bg-gradient-to-br ${gradientClass} ${className}`}
    >
      {hasImage ? (
        isSvgAvatar ? (
          <div className="w-full h-full flex items-center justify-center p-6 pb-14">
            <div className="w-40 h-40 rounded-full bg-surface-container-lowest/80 backdrop-blur-md p-2 shadow-xl border border-white/40 overflow-hidden group-hover:scale-105 transition-transform duration-700">
              <img
                src={cleanUrl}
                alt={displayName}
                referrerPolicy="no-referrer"
                onError={() => setImgError(true)}
                className="w-full h-full object-cover rounded-full"
              />
            </div>
          </div>
        ) : (
          <img
            src={cleanUrl}
            alt={displayName}
            referrerPolicy="no-referrer"
            onError={() => setImgError(true)}
            className="w-full h-full object-cover object-top group-hover:scale-105 transition-transform duration-700 ease-out"
          />
        )
      ) : (
        <div className="w-full h-full flex items-center justify-center pb-10">
          <div className="w-32 h-32 rounded-full bg-surface-container-lowest/85 backdrop-blur-md shadow-xl border border-outline-variant/40 flex items-center justify-center group-hover:scale-105 transition-transform duration-500">
            <span className="font-serif text-4xl font-semibold text-primary-container dark:text-primary">
              {initials}
            </span>
          </div>
        </div>
      )}
      <div className="absolute inset-0 bg-gradient-to-t from-black/80 via-black/25 to-transparent pointer-events-none" />
    </div>
  );
};
