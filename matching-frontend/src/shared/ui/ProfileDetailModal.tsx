import React, { useEffect, useMemo, useState } from 'react';
import { Gender, MatchReasonDto } from '../api/types';

const FEATURE_LABELS_VI: Record<string, string> = {
  interests: 'Sở thích chung (Jaccard-IDF)',
  questionnaire: 'Đồng điệu bảng hỏi lối sống',
  relationshipGoal: 'Mục tiêu mối quan hệ',
  learnedAffinity: 'Ái lực học được (Cosine)',
  activity: 'Mức độ hoạt động gần đây',
  responseRate: 'Tỉ lệ phản hồi tương tác',
  profileCompletion: 'Độ hoàn thiện hồ sơ',
  f1_interests_idf: 'Sở thích chung (Jaccard-IDF)',
  f2_questionnaire: 'Đồng điệu bảng hỏi lối sống',
  f3_relationship_goal: 'Mục tiêu mối quan hệ',
  f4_learned_affinity: 'Ái lực học được (Cosine)',
  f5_activity: 'Mức độ hoạt động gần đây',
  f6_response_rate: 'Tỉ lệ phản hồi tương tác',
  f7_profile_completion: 'Độ hoàn thiện hồ sơ',
};

function formatGenderVi(gender?: Gender | null): string {
  if (gender === 'MALE') return 'Nam';
  if (gender === 'FEMALE') return 'Nữ';
  if (gender === 'OTHER') return 'Khác';
  return 'Tất cả';
}

export interface ProfileDetailModalProps {
  isOpen: boolean;
  onClose: () => void;
  displayName: string;
  age: number;
  gender?: Gender | null;
  bio?: string | null;
  avatarUrl?: string | null;
  photoUrls?: string[] | null;
  badgeText?: string | null;
  isOnline?: boolean;
  onlineDetailLabel?: string | null;
  relationshipGoalLabelVi?: string | null;
  pAToB?: number | null;
  pBToA?: number | null;
  algoVersion?: string | null;
  sharedInterests?: string[] | null;
  allInterests?: string[] | null;
  reasons?: MatchReasonDto[] | null;
  featureBreakdown?: Record<string, number> | null;
  showActions?: boolean;
  actionLoading?: boolean;
  skipLabel?: string;
  likeLabel?: string;
  onSkip?: () => void;
  onLike?: () => void;
}

export const ProfileDetailModal: React.FC<ProfileDetailModalProps> = ({
  isOpen,
  onClose,
  displayName,
  age,
  gender,
  bio,
  avatarUrl,
  photoUrls,
  badgeText,
  isOnline,
  onlineDetailLabel,
  relationshipGoalLabelVi,
  pAToB,
  pBToA,
  algoVersion,
  sharedInterests,
  allInterests,
  reasons,
  featureBreakdown,
  showActions = true,
  actionLoading = false,
  skipLabel = 'Bỏ Qua',
  likeLabel = 'Thả Tim Hồ Sơ',
  onSkip,
  onLike,
}) => {
  const photos = useMemo(() => {
    const seen = new Set<string>();
    const list: string[] = [];
    const pushUrl = (raw?: string | null) => {
      const clean = raw?.trim();
      if (clean && !seen.has(clean)) {
        seen.add(clean);
        list.push(clean);
      }
    };
    pushUrl(avatarUrl);
    if (photoUrls) {
      for (const u of photoUrls) {
        pushUrl(u);
      }
    }
    return list;
  }, [avatarUrl, photoUrls]);

  const [activeIndex, setActiveIndex] = useState(0);
  const [lightboxOpen, setLightboxOpen] = useState(false);
  const [failedUrls, setFailedUrls] = useState<Record<string, boolean>>({});

  useEffect(() => {
    if (isOpen) {
      setActiveIndex(0);
      setLightboxOpen(false);
      setFailedUrls({});
    }
  }, [isOpen, displayName, avatarUrl]);

  useEffect(() => {
    if (!isOpen) return;
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === 'Escape') {
        if (lightboxOpen) {
          setLightboxOpen(false);
        } else {
          onClose();
        }
      } else if (photos.length > 1 && e.key === 'ArrowRight') {
        setActiveIndex((prev) => (prev + 1) % photos.length);
      } else if (photos.length > 1 && e.key === 'ArrowLeft') {
        setActiveIndex((prev) => (prev - 1 + photos.length) % photos.length);
      }
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [isOpen, lightboxOpen, photos.length, onClose]);

  if (!isOpen) return null;

  const safeIndex = Math.min(activeIndex, Math.max(0, photos.length - 1));
  const currentPhoto = photos[safeIndex] || '';
  const currentFailed = !currentPhoto || Boolean(failedUrls[currentPhoto]);

  const sharedSet = new Set((sharedInterests || []).map((s) => s.toLowerCase()));
  const mergedInterests = useMemo(() => {
    const out: string[] = [];
    const seen = new Set<string>();
    for (const item of [...(sharedInterests || []), ...(allInterests || [])]) {
      const clean = item?.trim();
      if (!clean) continue;
      const key = clean.toLowerCase();
      if (!seen.has(key)) {
        seen.add(key);
        out.push(clean);
      }
    }
    return out;
  }, [sharedInterests, allInterests]);

  const breakdownEntries = Object.entries(featureBreakdown || {});

  const handlePrevPhoto = (e: React.MouseEvent) => {
    e.stopPropagation();
    if (photos.length <= 1) return;
    setActiveIndex((prev) => (prev - 1 + photos.length) % photos.length);
  };

  const handleNextPhoto = (e: React.MouseEvent) => {
    e.stopPropagation();
    if (photos.length <= 1) return;
    setActiveIndex((prev) => (prev + 1) % photos.length);
  };

  return (
    <>
      <div
        className="fixed inset-0 z-50 bg-black/65 backdrop-blur-md flex items-center justify-center p-3 sm:p-4 animate-fade-up"
        role="dialog"
        aria-modal="true"
        aria-label={`Chi tiết hồ sơ ${displayName}`}
        onClick={onClose}
      >
        <div
          className="w-full max-w-xl max-h-[92vh] overflow-y-auto bg-surface-container-lowest rounded-3xl shadow-editorial-hover border border-outline-variant/50 overflow-x-hidden"
          onClick={(e) => e.stopPropagation()}
        >
          {/* 1. KHUNG THƯ VIỆN ẢNH LỚN (HERO PHOTO GALLERY) */}
          <div className="relative w-full h-72 sm:h-80 bg-surface-container-high select-none overflow-hidden">
            {!currentFailed ? (
              <img
                src={currentPhoto}
                alt={`${displayName} - ảnh ${safeIndex + 1}`}
                referrerPolicy="no-referrer"
                onClick={() => setLightboxOpen(true)}
                onError={() =>
                  setFailedUrls((prev) => ({ ...prev, [currentPhoto]: true }))
                }
                className="w-full h-full object-cover object-top cursor-zoom-in transition-all duration-300"
              />
            ) : (
              <div className="w-full h-full flex flex-col items-center justify-center bg-gradient-to-br from-primary-container/20 via-surface-container to-secondary-container/20 text-on-surface-variant">
                <span className="material-symbols-outlined text-[48px] opacity-60">
                  photo_camera
                </span>
                <span className="font-label-sm text-label-sm mt-1">
                  Không tải được hình ảnh
                </span>
              </div>
            )}

            {/* Lớp chuyển sắc dịu giúp đọc nhãn trên ảnh rõ nét */}
            <div className="absolute inset-x-0 top-0 h-20 bg-gradient-to-b from-black/55 to-transparent pointer-events-none" />
            <div className="absolute inset-x-0 bottom-0 h-28 bg-gradient-to-t from-black/80 via-black/35 to-transparent pointer-events-none" />

            {/* Thanh tiến trình Story ở mép trên ảnh */}
            {photos.length > 1 && (
              <div className="absolute top-2.5 inset-x-3 flex gap-1.5 z-10">
                {photos.map((_, idx) => (
                  <button
                    key={idx}
                    type="button"
                    aria-label={`Xem ảnh ${idx + 1}`}
                    onClick={(e) => {
                      e.stopPropagation();
                      setActiveIndex(idx);
                    }}
                    className={`h-1 flex-1 rounded-full transition-all ${
                      idx === safeIndex
                        ? 'bg-white shadow-sm'
                        : 'bg-white/40 hover:bg-white/70'
                    }`}
                  />
                ))}
              </div>
            )}

            {/* Thanh badge trên ảnh + nút Zoom & Đóng */}
            <div className="absolute top-5 inset-x-4 flex items-center justify-between gap-2 z-10">
              <div className="flex items-center gap-2 flex-wrap">
                {badgeText && (
                  <span className="px-3 py-1 rounded-full bg-surface-container-lowest/90 backdrop-blur-md text-secondary font-label-sm text-label-sm font-bold shadow-sm">
                    {badgeText}
                  </span>
                )}
                {photos.length > 0 && (
                  <span className="px-2.5 py-1 rounded-full bg-black/55 backdrop-blur-md text-white font-label-sm text-[11px] flex items-center gap-1">
                    <span className="material-symbols-outlined text-[14px]">
                      photo_library
                    </span>
                    <span>
                      {safeIndex + 1}/{photos.length}
                    </span>
                  </span>
                )}
              </div>

              <div className="flex items-center gap-2">
                {!currentFailed && (
                  <button
                    type="button"
                    onClick={() => setLightboxOpen(true)}
                    aria-label="Phóng to hình ảnh"
                    title="Phóng to toàn màn hình"
                    className="w-9 h-9 rounded-full bg-black/55 hover:bg-black/75 backdrop-blur-md text-white flex items-center justify-center transition-colors"
                  >
                    <span className="material-symbols-outlined text-[19px]">
                      zoom_in
                    </span>
                  </button>
                )}
                <button
                  type="button"
                  onClick={onClose}
                  aria-label="Đóng chi tiết hồ sơ"
                  className="w-9 h-9 rounded-full bg-black/55 hover:bg-black/75 backdrop-blur-md text-white flex items-center justify-center transition-colors"
                >
                  <span className="material-symbols-outlined text-[20px]">close</span>
                </button>
              </div>
            </div>

            {/* Nút chuyển ảnh Trái / Phải */}
            {photos.length > 1 && (
              <>
                <button
                  type="button"
                  onClick={handlePrevPhoto}
                  aria-label="Ảnh trước"
                  className="absolute left-3 top-1/2 -translate-y-1/2 w-9 h-9 rounded-full bg-black/45 hover:bg-black/70 backdrop-blur-sm text-white flex items-center justify-center transition-all z-10"
                >
                  <span className="material-symbols-outlined text-[22px]">
                    chevron_left
                  </span>
                </button>
                <button
                  type="button"
                  onClick={handleNextPhoto}
                  aria-label="Ảnh kế tiếp"
                  className="absolute right-3 top-1/2 -translate-y-1/2 w-9 h-9 rounded-full bg-black/45 hover:bg-black/70 backdrop-blur-sm text-white flex items-center justify-center transition-all z-10"
                >
                  <span className="material-symbols-outlined text-[22px]">
                    chevron_right
                  </span>
                </button>
              </>
            )}

            {/* Tên, tuổi và trạng thái phủ gọn góc dưới ảnh */}
            <div className="absolute bottom-3.5 inset-x-5 flex items-end justify-between gap-3 text-white z-10 pointer-events-none">
              <div>
                <div className="flex items-baseline gap-2 flex-wrap">
                  <h2 className="font-serif text-[26px] sm:text-[30px] font-semibold leading-tight drop-shadow-sm">
                    {displayName}, {age}
                  </h2>
                  {gender && (
                    <span className="px-2.5 py-0.5 rounded-full bg-white/20 backdrop-blur-sm font-label-sm text-[11px]">
                      {formatGenderVi(gender)}
                    </span>
                  )}
                </div>
                {relationshipGoalLabelVi && (
                  <div className="font-label-sm text-label-sm text-amber-200 mt-0.5">
                    🎯 {relationshipGoalLabelVi}
                  </div>
                )}
              </div>

              {typeof isOnline === 'boolean' && (
                <div className="flex items-center gap-1.5 px-3 py-1 rounded-full bg-black/50 backdrop-blur-md text-white font-label-sm text-[11px] shrink-0">
                  <span
                    className={`w-2 h-2 rounded-full ${
                      isOnline ? 'bg-emerald-400 animate-pulse' : 'bg-slate-400'
                    }`}
                  />
                  <span>
                    {onlineDetailLabel || (isOnline ? 'Đang online' : 'Ngoại tuyến')}
                  </span>
                </div>
              )}
            </div>
          </div>

          {/* 2. DẢI ẢNH THU NHỎ (THUMBNAIL GALLERY) */}
          {photos.length > 1 && (
            <div className="px-5 sm:px-7 pt-4">
              <div className="flex items-center justify-between mb-2">
                <span className="font-label-sm text-[11px] uppercase tracking-wider text-on-surface-variant font-semibold">
                  Bộ sưu tập hình ảnh ({photos.length})
                </span>
                <button
                  type="button"
                  onClick={() => setLightboxOpen(true)}
                  className="font-label-sm text-[11px] text-primary-container dark:text-primary hover:underline flex items-center gap-1"
                >
                  <span className="material-symbols-outlined text-[14px]">
                    fullscreen
                  </span>
                  <span>Xem phóng to</span>
                </button>
              </div>
              <div className="flex gap-2.5 overflow-x-auto pb-1">
                {photos.map((url, idx) => {
                  const active = idx === safeIndex;
                  return (
                    <button
                      key={`${url}-${idx}`}
                      type="button"
                      onClick={() => setActiveIndex(idx)}
                      className={`relative w-16 h-16 sm:w-[72px] sm:h-[72px] rounded-2xl overflow-hidden shrink-0 bg-surface-container-high transition-all ${
                        active
                          ? 'ring-2 ring-primary-container ring-offset-2 ring-offset-surface-container-lowest scale-[1.03]'
                          : 'opacity-75 hover:opacity-100'
                      }`}
                    >
                      <img
                        src={url}
                        alt={`${displayName} thumbnail ${idx + 1}`}
                        referrerPolicy="no-referrer"
                        loading="lazy"
                        className="w-full h-full object-cover object-top"
                      />
                    </button>
                  );
                })}
              </div>
            </div>
          )}

          {/* 3. NỘI DUNG CHI TIẾT HỒ SƠ */}
          <div className="p-5 sm:p-7 space-y-5">
            {typeof pAToB === 'number' && typeof pBToA === 'number' && (
              <div className="flex flex-wrap items-center justify-between gap-2 px-4 py-2.5 rounded-2xl bg-primary-container/8 dark:bg-primary/10 border border-primary-container/20 font-body-sm text-body-sm text-on-surface-variant">
                <span>
                  Bạn → {displayName}:{' '}
                  <strong className="text-on-surface">
                    {Math.round(pAToB * 100)}%
                  </strong>
                </span>
                <span className="text-outline">•</span>
                <span>
                  {displayName} → bạn:{' '}
                  <strong className="text-on-surface">
                    {Math.round(pBToA * 100)}%
                  </strong>
                </span>
              </div>
            )}

            {/* Lời giới thiệu */}
            <div className="p-4 rounded-2xl bg-surface-container-low border border-outline-variant/35 font-serif italic text-body-md text-on-surface leading-relaxed">
              “
              {bio && bio.trim().length > 0
                ? bio
                : 'Chưa cập nhật lời giới thiệu cá nhân.'}
              ”
            </div>

            {/* Sở thích */}
            {mergedInterests.length > 0 && (
              <div>
                <div className="font-label-md text-label-md text-on-surface mb-2.5 flex items-center gap-1.5">
                  <span className="material-symbols-outlined text-[18px] text-primary-container dark:text-primary">
                    interests
                  </span>
                  <span>Sở thích</span>
                </div>
                <div className="flex flex-wrap gap-2">
                  {mergedInterests.map((tag, idx) => {
                    const isShared = sharedSet.has(tag.toLowerCase());
                    return (
                      <span
                        key={`${tag}-${idx}`}
                        className={`px-3 py-1 rounded-full font-label-sm text-label-sm ${
                          isShared
                            ? 'bg-secondary-container/20 text-secondary border border-secondary/35 font-semibold'
                            : 'bg-surface-container text-on-surface border border-outline-variant/35'
                        }`}
                      >
                        {isShared ? `★ ${tag}` : tag}
                      </span>
                    );
                  })}
                </div>
              </div>
            )}

            {/* Lý do tương hợp nổi bật (nếu có) */}
            {reasons && reasons.length > 0 && (
              <div>
                <div className="font-label-md text-label-md text-on-surface mb-2">
                  Điểm tương đồng nổi bật:
                </div>
                <div className="flex flex-wrap gap-2">
                  {reasons.map((r, idx) => (
                    <span
                      key={`${r.code}-${idx}`}
                      className="px-3 py-1.5 rounded-xl bg-surface-container-low border border-outline-variant/40 font-body-sm text-body-sm text-on-surface"
                    >
                      ✨ {r.labelVi}
                    </span>
                  ))}
                </div>
              </div>
            )}

            {/* Chi tiết 7 đặc trưng tương thích */}
            {breakdownEntries.length > 0 && (
              <div>
                <div className="font-label-md text-label-md text-on-surface mb-3">
                  Chi tiết 7 đặc trưng tương thích
                  {algoVersion ? ` (${algoVersion})` : ''}:
                </div>
                <div className="space-y-2.5">
                  {breakdownEntries.map(([key, val]) => {
                    const pct = Math.round(Math.max(0, Math.min(1, val || 0)) * 100);
                    return (
                      <div key={key}>
                        <div className="flex justify-between font-body-sm text-body-sm text-on-surface-variant mb-1">
                          <span>{FEATURE_LABELS_VI[key] || key}</span>
                          <strong className="text-on-surface">{pct}%</strong>
                        </div>
                        <div className="w-full h-2 rounded-full bg-surface-container-high overflow-hidden">
                          <div
                            className="h-full rounded-full bg-primary-container transition-all duration-500"
                            style={{ width: `${pct}%` }}
                          />
                        </div>
                      </div>
                    );
                  })}
                </div>
              </div>
            )}

            {/* Nút hành động */}
            {showActions && (onSkip || onLike) ? (
              <div className="flex gap-3 pt-1">
                {onSkip && (
                  <button
                    type="button"
                    disabled={actionLoading}
                    onClick={onSkip}
                    className="flex-1 min-h-[46px] rounded-full bg-surface-container-low hover:bg-surface-container-high text-on-surface font-label-md text-label-md border border-outline-variant/50 transition-all disabled:opacity-50"
                  >
                    {skipLabel}
                  </button>
                )}
                {onLike && (
                  <button
                    type="button"
                    disabled={actionLoading}
                    onClick={onLike}
                    className="flex-[1.3] min-h-[46px] rounded-full bg-primary-container hover:bg-primary text-on-primary-container font-label-md text-label-md shadow-md flex items-center justify-center gap-1.5 transition-all disabled:opacity-50"
                  >
                    <span className="material-symbols-outlined text-[18px] icon-filled">
                      favorite
                    </span>
                    <span>{likeLabel}</span>
                  </button>
                )}
              </div>
            ) : (
              <button
                type="button"
                onClick={onClose}
                className="w-full min-h-[46px] rounded-full bg-surface-container-low hover:bg-surface-container-high text-on-surface font-label-md text-label-md"
              >
                Đóng
              </button>
            )}
          </div>
        </div>
      </div>

      {/* LIGHTBOX PHÓNG TO TOÀN MÀN HÌNH */}
      {lightboxOpen && !currentFailed && (
        <div
          className="fixed inset-0 z-[70] bg-black/92 backdrop-blur-md flex flex-col items-center justify-center p-4"
          role="dialog"
          aria-modal="true"
          aria-label={`Xem phóng to ảnh của ${displayName}`}
          onClick={() => setLightboxOpen(false)}
        >
          <div className="w-full max-w-4xl flex items-center justify-between text-white mb-3">
            <span className="font-label-md text-label-md">
              {displayName}, {age} — Ảnh {safeIndex + 1} / {photos.length}
            </span>
            <button
              type="button"
              onClick={() => setLightboxOpen(false)}
              className="w-10 h-10 rounded-full bg-white/15 hover:bg-white/25 text-white flex items-center justify-center"
              aria-label="Đóng xem phóng to"
            >
              <span className="material-symbols-outlined text-[22px]">close</span>
            </button>
          </div>

          <div
            className="relative flex-1 w-full max-w-4xl flex items-center justify-center min-h-0"
            onClick={(e) => e.stopPropagation()}
          >
            <img
              src={currentPhoto}
              alt={`${displayName} phóng to ${safeIndex + 1}`}
              referrerPolicy="no-referrer"
              className="max-h-[78vh] max-w-full rounded-2xl object-contain shadow-2xl"
            />
            {photos.length > 1 && (
              <>
                <button
                  type="button"
                  onClick={handlePrevPhoto}
                  aria-label="Ảnh trước"
                  className="absolute left-2 sm:left-4 top-1/2 -translate-y-1/2 w-11 h-11 rounded-full bg-black/60 hover:bg-black/80 text-white flex items-center justify-center"
                >
                  <span className="material-symbols-outlined text-[26px]">
                    chevron_left
                  </span>
                </button>
                <button
                  type="button"
                  onClick={handleNextPhoto}
                  aria-label="Ảnh kế tiếp"
                  className="absolute right-2 sm:right-4 top-1/2 -translate-y-1/2 w-11 h-11 rounded-full bg-black/60 hover:bg-black/80 text-white flex items-center justify-center"
                >
                  <span className="material-symbols-outlined text-[26px]">
                    chevron_right
                  </span>
                </button>
              </>
            )}
          </div>

          {photos.length > 1 && (
            <div
              className="flex gap-2 mt-4 overflow-x-auto max-w-full pb-1"
              onClick={(e) => e.stopPropagation()}
            >
              {photos.map((url, idx) => (
                <button
                  key={`lb-${url}-${idx}`}
                  type="button"
                  onClick={() => setActiveIndex(idx)}
                  className={`w-14 h-14 rounded-xl overflow-hidden shrink-0 transition-all ${
                    idx === safeIndex
                      ? 'ring-2 ring-white scale-105 opacity-100'
                      : 'opacity-50 hover:opacity-90'
                  }`}
                >
                  <img
                    src={url}
                    alt={`Thumbnail ${idx + 1}`}
                    referrerPolicy="no-referrer"
                    className="w-full h-full object-cover object-top"
                  />
                </button>
              ))}
            </div>
          )}
        </div>
      )}
    </>
  );
};
