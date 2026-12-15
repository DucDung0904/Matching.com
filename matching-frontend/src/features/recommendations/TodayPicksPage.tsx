import React, { useEffect, useMemo, useRef, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { useQuery, useMutation, useQueryClient } from '@tanstack/react-query';
import {
  getTodayRecommendationsApi,
  sendRecommendationActionApi,
} from './recommendationsApi';
import { getMyMatchesApi } from '../matches/matchesApi';
import { DailyPickCardDto, Gender, MatchDto } from '../../shared/api/types';
import { useP2PStore } from '../chat/p2pStore';
import { useAuthStore } from '../auth/authStore';
import { AvatarFrame, ProfilePortraitBanner } from '../../shared/ui/AvatarFrame';
import { EmptyState } from '../../shared/ui/EmptyState';
import { extractApiErrorMessage } from '../../shared/api/httpClient';

interface TodayPicksPageProps {
  onNewMatch: (match: MatchDto) => void;
}

type QuickFilterType = 'all' | 'high-match' | 'online' | 'shared-vibe';

const QUICK_SKIP_REASONS = [
  'Chưa hợp sở thích',
  'Khác mục tiêu mối quan hệ',
  'Chưa phù hợp độ tuổi',
  'Muốn tìm hiểu người khác',
];

const FEATURE_LABELS_VI: Record<string, string> = {
  interests: 'Sở thích chung (Jaccard-IDF)',
  questionnaire: 'Đồng điệu bảng hỏi lối sống',
  relationshipGoal: 'Mục tiêu mối quan hệ',
  learnedAffinity: 'Ái lực học được (Cosine)',
  activity: 'Mức độ hoạt động gần đây',
  responseRate: 'Tỉ lệ phản hồi tương tác',
  profileCompletion: 'Độ hoàn thiện hồ sơ',
};

function formatGenderLabel(g: Gender): string {
  if (g === 'FEMALE') return 'Nữ';
  if (g === 'MALE') return 'Nam';
  if (g === 'OTHER') return 'Khác';
  return 'Tất cả';
}

function formatCountdown(totalSeconds: number): string {
  const sec = Math.max(0, Math.floor(totalSeconds));
  const h = Math.floor(sec / 3600);
  const m = Math.floor((sec % 3600) / 60);
  const s = sec % 60;
  return `${String(h).padStart(2, '0')}:${String(m).padStart(2, '0')}:${String(s).padStart(
    2,
    '0'
  )}`;
}

function buildRadarPolygonPoints(values: number[]): string {
  const cx = 100;
  const cy = 100;
  const maxR = 72;
  return values
    .map((v, idx) => {
      const clamped = Math.max(0.25, Math.min(1, v));
      const angle = -Math.PI / 2 + (idx * 2 * Math.PI) / values.length;
      const r = clamped * maxR;
      const x = (cx + r * Math.cos(angle)).toFixed(1);
      const y = (cy + r * Math.sin(angle)).toFixed(1);
      return `${x},${y}`;
    })
    .join(' ');
}

export const TodayPicksPage: React.FC<TodayPicksPageProps> = ({ onNewMatch }) => {
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const user = useAuthStore((s) => s.user);
  const peerPresenceByUserId = useP2PStore((s) => s.peerPresenceByUserId);

  const [countdownSec, setCountdownSec] = useState<number>(0);
  const [quickFilter, setQuickFilter] = useState<QuickFilterType>('all');
  const [feedbackBanner, setFeedbackBanner] = useState<string>('');
  const [skipMenuForPickId, setSkipMenuForPickId] = useState<number | null>(null);
  const [detailPick, setDetailPick] = useState<DailyPickCardDto | null>(null);

  // Mobile Swipe Stack state (Stitch 13_MOBILE & 15_MOBILE)
  const [mobileActiveIdx, setMobileActiveIdx] = useState<number>(0);
  const [mobileRadarExpanded, setMobileRadarExpanded] = useState<boolean>(true);
  const [dragDeltaX, setDragDeltaX] = useState<number>(0);
  const dragStartXRef = useRef<number | null>(null);
  const detailOpenedAtRef = useRef<number>(0);

  const todayQuery = useQuery({
    queryKey: ['daily-recommendations'],
    queryFn: getTodayRecommendationsApi,
  });

  const matchesQuery = useQuery({
    queryKey: ['my-matches'],
    queryFn: getMyMatchesApi,
  });

  const matchByCandidateUserId = useMemo(() => {
    const map: Record<number, MatchDto> = {};
    for (const m of matchesQuery.data || []) {
      map[m.partnerProfile.userId] = m;
    }
    return map;
  }, [matchesQuery.data]);

  useEffect(() => {
    if (todayQuery.data) {
      setCountdownSec(todayQuery.data.secondsUntilNextBatch);
    }
  }, [todayQuery.data]);

  useEffect(() => {
    const timer = window.setInterval(() => {
      setCountdownSec((prev) => (prev > 0 ? prev - 1 : 0));
    }, 1000);
    return () => window.clearInterval(timer);
  }, []);

  const actionMutation = useMutation({
    mutationFn: sendRecommendationActionApi,
    onSuccess: (res) => {
      queryClient.invalidateQueries({ queryKey: ['daily-recommendations'] });
      queryClient.invalidateQueries({ queryKey: ['discovery-suggestions'] });
      if (res.matched && res.match) {
        queryClient.invalidateQueries({ queryKey: ['my-matches'] });
        onNewMatch(res.match);
      }
    },
    onError: (err) => {
      setFeedbackBanner(extractApiErrorMessage(err, 'Không thể thực hiện thao tác trên gợi ý'));
    },
  });

  const handleOpenDetailModal = (card: DailyPickCardDto) => {
    detailOpenedAtRef.current = Date.now();
    setDetailPick(card);
    if (card.status === 'PENDING') {
      actionMutation.mutate({
        pickId: card.pickId,
        payload: {
          action: 'VIEW',
          dwellMs: 500,
          idempotencyKey: `view-${card.pickId}`,
        },
      });
    }
  };

  const handleCloseDetailModal = () => {
    if (detailPick) {
      const dwellMs = Math.max(300, Date.now() - detailOpenedAtRef.current);
      if (detailPick.status === 'PENDING' || detailPick.status === 'VIEWED') {
        actionMutation.mutate({
          pickId: detailPick.pickId,
          payload: {
            action: 'VIEW',
            dwellMs,
          },
        });
      }
    }
    setDetailPick(null);
  };

  useEffect(() => {
    if (!detailPick) return;
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === 'Escape') handleCloseDetailModal();
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  });

  const handleLike = (card: DailyPickCardDto) => {
    setSkipMenuForPickId(null);
    const dwellMs =
      detailPick?.pickId === card.pickId
        ? Math.max(500, Date.now() - detailOpenedAtRef.current)
        : 1200;
    if (detailPick?.pickId === card.pickId) {
      setDetailPick(null);
    }
    actionMutation.mutate({
      pickId: card.pickId,
      payload: {
        action: 'LIKE',
        dwellMs,
        idempotencyKey: `like-${card.pickId}`,
      },
    });
  };

  const handleSkipWithReason = (card: DailyPickCardDto, reason?: string) => {
    setSkipMenuForPickId(null);
    const dwellMs =
      detailPick?.pickId === card.pickId
        ? Math.max(500, Date.now() - detailOpenedAtRef.current)
        : 800;
    if (detailPick?.pickId === card.pickId) {
      setDetailPick(null);
    }
    actionMutation.mutate({
      pickId: card.pickId,
      payload: {
        action: 'SKIP',
        dwellMs,
        skipReason: reason,
        idempotencyKey: `skip-${card.pickId}`,
      },
    });
  };

  const data = todayQuery.data;
  const picks = data?.picks || [];

  const filteredPicks = useMemo(() => {
    return picks.filter((card) => {
      const livePeer = peerPresenceByUserId[card.candidateUserId] || card.peerNode;
      const isOnline = Boolean(livePeer?.online ?? card.online);
      if (quickFilter === 'high-match') return card.compatibilityPercent >= 80;
      if (quickFilter === 'online') return isOnline;
      if (quickFilter === 'shared-vibe') return (card.sharedInterestsVi?.length || 0) > 0;
      return true;
    });
  }, [picks, quickFilter, peerPresenceByUserId]);

  const avgCompatibility = useMemo(() => {
    if (picks.length === 0) return 0;
    const total = picks.reduce((sum, p) => sum + p.compatibilityPercent, 0);
    return Math.round((total * 10) / picks.length) / 10;
  }, [picks]);

  const radarAxesValues = useMemo(() => {
    if (picks.length === 0) return [0.85, 0.82, 0.88, 0.8, 0.86];
    const avgOf = (key: string, fallback = 0.8) => {
      const sum = picks.reduce((acc, p) => acc + (p.featureBreakdown?.[key] ?? fallback), 0);
      return sum / picks.length;
    };
    return [
      avgOf('questionnaire', 0.84),
      avgOf('activity', 0.8),
      avgOf('relationshipGoal', 0.88),
      avgOf('interests', 0.85),
      avgOf('responseRate', 0.82),
    ];
  }, [picks]);

  if (todayQuery.isLoading) {
    return (
      <div className="max-w-7xl mx-auto px-4 sm:px-8">
        <div className="bg-surface-container-low rounded-3xl p-7 md:p-10 mb-8 animate-pulse">
          <div className="h-5 w-44 bg-surface-container-high rounded-full mb-4" />
          <div className="h-9 w-80 bg-surface-container-highest rounded-full mb-3" />
          <div className="h-4 w-2/3 bg-surface-container-high rounded-full" />
        </div>
        <div className="grid grid-cols-1 md:grid-cols-2 lg:grid-cols-3 gap-6">
          {[1, 2, 3].map((n) => (
            <div
              key={n}
              className="bg-surface-container-lowest rounded-3xl overflow-hidden border border-outline-variant/30 animate-pulse"
            >
              <div className="h-80 bg-surface-container" />
              <div className="p-6 space-y-3">
                <div className="h-5 w-1/2 bg-surface-container-high rounded-full" />
                <div className="h-4 w-full bg-surface-container rounded-full" />
                <div className="h-11 w-full bg-surface-container-low rounded-full" />
              </div>
            </div>
          ))}
        </div>
      </div>
    );
  }

  if (todayQuery.isError || !data) {
    return (
      <div className="max-w-7xl mx-auto px-4 sm:px-8">
        <EmptyState
          icon="cloud_off"
          title="Không thể tải danh sách 5 gợi ý hôm nay"
          description={extractApiErrorMessage(todayQuery.error, 'Mất kết nối tới máy chủ trung tâm.')}
          actionLabel="Thử lại ngay"
          onAction={() => todayQuery.refetch()}
        />
      </div>
    );
  }

  const totalAllocated = data.totalAllocatedToday;
  const viewedCount = data.viewedOrActedCount;
  const progressPct = totalAllocated > 0 ? Math.round((viewedCount * 100) / totalAllocated) : 0;
  const allCompleted =
    totalAllocated > 0 && picks.every((p) => p.status === 'LIKED' || p.status === 'SKIPPED');

  const safeMobileIdx =
    filteredPicks.length > 0 ? mobileActiveIdx % filteredPicks.length : 0;
  const frontMobileCard = filteredPicks[safeMobileIdx] || null;
  const nextMobileCard =
    filteredPicks.length > 1
      ? filteredPicks[(safeMobileIdx + 1) % filteredPicks.length]
      : null;

  const handleMobilePointerDown = (e: React.PointerEvent) => {
    if (!frontMobileCard) return;
    dragStartXRef.current = e.clientX;
  };

  const handleMobilePointerMove = (e: React.PointerEvent) => {
    if (dragStartXRef.current === null) return;
    setDragDeltaX(e.clientX - dragStartXRef.current);
  };

  const handleMobilePointerUp = () => {
    if (dragStartXRef.current === null || !frontMobileCard) return;
    const delta = dragDeltaX;
    dragStartXRef.current = null;
    setDragDeltaX(0);

    const isActed =
      frontMobileCard.status === 'LIKED' || frontMobileCard.status === 'SKIPPED';
    if (!isActed && delta > 95) {
      handleLike(frontMobileCard);
      setMobileActiveIdx((i) => i + 1);
    } else if (!isActed && delta < -95) {
      handleSkipWithReason(frontMobileCard);
      setMobileActiveIdx((i) => i + 1);
    } else if (Math.abs(delta) > 70) {
      setMobileActiveIdx((i) => i + 1);
    }
  };

  return (
    <div className="relative w-full max-w-7xl mx-auto px-4 sm:px-8 pb-8">
      {/* Subtle Ambient Glow Orbs (Stitch 02_DESKTOP) */}
      <div className="hidden md:block absolute -top-10 right-10 w-96 h-96 bg-secondary-container/10 rounded-full blur-3xl pointer-events-none -z-10" />
      <div className="hidden md:block absolute top-1/3 -left-20 w-80 h-80 bg-primary-container/10 rounded-full blur-3xl pointer-events-none -z-10" />

      {feedbackBanner && (
        <div className="mb-4 px-4 py-3 rounded-2xl bg-error-container text-on-error-container font-label-md text-label-md flex items-center justify-between">
          <span>{feedbackBanner}</span>
          <button
            type="button"
            onClick={() => setFeedbackBanner('')}
            className="w-8 h-8 rounded-full hover:bg-black/10 flex items-center justify-center"
          >
            ✕
          </button>
        </div>
      )}

      {/* =====================================================================
          1. DESKTOP EDITORIAL HERO BANNER (PC >= 768px - Stitch 02_DESKTOP)
          ===================================================================== */}
      <section className="hidden md:block mt-2 mb-8">
        <div className="bg-surface-container-low rounded-3xl p-8 lg:p-10 relative overflow-hidden border border-outline-variant/40 shadow-sm">
          <div className="relative z-10 flex flex-col xl:flex-row xl:items-end justify-between gap-6">
            <div className="max-w-2xl">
              <div className="inline-flex items-center gap-1.5 px-4 py-1 bg-surface-container-lowest text-secondary rounded-full shadow-sm border border-outline-variant/30 mb-4">
                <span className="material-symbols-outlined text-[16px] icon-filled">
                  auto_awesome
                </span>
                <span className="font-label-sm text-label-sm uppercase tracking-wider">
                  Tuyển Chọn Độc Quyền • Ngày {data.pickDate}
                </span>
              </div>

              <h1 className="font-serif text-headline-lg text-on-surface mb-2 tracking-tight">
                Hôm Nay Dành Cho Bạn{' '}
                <span className="text-primary-container dark:text-secondary italic font-normal text-3xl">
                  ({viewedCount}/{totalAllocated} Gợi Ý)
                </span>
              </h1>

              <p className="font-body-md text-body-md text-on-surface-variant leading-relaxed">
                Mỗi ngày hệ thống chọn lọc tối đa <b>{data.maxDailyPicks}</b> ứng viên tương hợp
                nhất từ bộ lọc cứng hai chiều và hàm điểm <b>S(A,B)</b> ({data.algoVersion}). Tải
                lại trang không làm xáo trộn danh sách trong ngày.
              </p>
            </div>

            <div className="flex flex-col sm:flex-row xl:flex-col items-start xl:items-end gap-3">
              <div className="flex items-center gap-2 bg-surface-container-lowest px-4 py-2 rounded-full shadow-sm border border-outline-variant/35">
                <span className="material-symbols-outlined text-tertiary-container dark:text-secondary text-[18px]">
                  timer
                </span>
                <span className="font-label-sm text-label-sm text-on-surface-variant">
                  Làm mới sau:{' '}
                  <strong className="font-mono text-on-surface text-[13px]">
                    {formatCountdown(countdownSec)}
                  </strong>
                </span>
              </div>

              <div className="flex items-center gap-1 bg-surface-container-high p-1 rounded-full border border-outline-variant/30">
                {(
                  [
                    { id: 'all', label: `Tất Cả (${picks.length})` },
                    { id: 'high-match', label: 'Tương Thích Cao' },
                    { id: 'online', label: 'Đang Online' },
                    { id: 'shared-vibe', label: 'Cùng Sở Thích' },
                  ] as { id: QuickFilterType; label: string }[]
                ).map((tab) => (
                  <button
                    key={tab.id}
                    type="button"
                    onClick={() => setQuickFilter(tab.id)}
                    className={`px-3.5 py-1.5 rounded-full font-label-md text-label-md transition-all ${
                      quickFilter === tab.id
                        ? 'bg-surface-container-lowest text-primary-container dark:text-primary shadow-sm'
                        : 'text-on-surface-variant hover:text-on-surface'
                    }`}
                  >
                    {tab.label}
                  </button>
                ))}
              </div>
            </div>
          </div>

          <div className="absolute -right-8 -bottom-12 opacity-5 select-none pointer-events-none">
            <span className="material-symbols-outlined text-[240px] text-primary">favorite</span>
          </div>
        </div>
      </section>

      {/* =====================================================================
          2. MOBILE SUB-HEADER & QUICK FILTER PILLS (< 768px - Stitch 13_MOBILE)
          ===================================================================== */}
      <section className="md:hidden pt-1 mb-3 space-y-3">
        <div className="flex items-center justify-between">
          <div>
            <div className="flex items-center gap-1.5">
              <span className="inline-block w-2 h-2 rounded-full bg-secondary animate-pulse" />
              <span className="font-label-sm text-label-sm text-secondary uppercase tracking-wider">
                Tuyển chọn hôm nay
              </span>
            </div>
            <div className="flex items-center gap-2 mt-0.5">
              <h1 className="font-serif text-headline-lg-mobile text-on-surface">
                Gợi ý cho bạn
              </h1>
              {filteredPicks.length > 0 && (
                <span className="px-2.5 py-0.5 rounded-full bg-surface-container-high border border-outline-variant/40 text-secondary font-label-md text-label-md font-mono">
                  {safeMobileIdx + 1}/{filteredPicks.length}
                </span>
              )}
            </div>
          </div>

          <div className="flex items-center gap-1.5 px-3 py-1.5 rounded-full bg-surface-container-high border border-outline-variant/35 shadow-sm">
            <span className="material-symbols-outlined text-[16px] text-secondary">
              hourglass_top
            </span>
            <div className="flex flex-col items-end">
              <span className="font-label-sm text-[9.5px] uppercase text-outline leading-none">
                Làm mới
              </span>
              <span className="font-label-md text-label-md text-secondary font-mono leading-tight">
                {formatCountdown(countdownSec)}
              </span>
            </div>
          </div>
        </div>

        <div className="flex items-center gap-2 overflow-x-auto no-scrollbar py-0.5">
          {(
            [
              { id: 'all', label: `Tất Cả (${picks.length})`, icon: 'tune' },
              { id: 'high-match', label: 'Tương Thích Cao', icon: 'verified' },
              { id: 'online', label: 'Đang Online', icon: 'sensors' },
              { id: 'shared-vibe', label: 'Cùng Sở Thích', icon: 'favorite' },
            ] as { id: QuickFilterType; label: string; icon: string }[]
          ).map((tab) => (
            <button
              key={tab.id}
              type="button"
              onClick={() => {
                setQuickFilter(tab.id);
                setMobileActiveIdx(0);
              }}
              className={`px-3.5 py-1.5 rounded-full font-label-md text-label-md flex items-center gap-1.5 shrink-0 transition-all ${
                quickFilter === tab.id
                  ? 'bg-primary-container text-on-primary-container shadow-sm'
                  : 'bg-surface-container text-on-surface-variant'
              }`}
            >
              <span className="material-symbols-outlined text-[15px]">{tab.icon}</span>
              <span>{tab.label}</span>
            </button>
          ))}
        </div>
      </section>

      {allCompleted && (
        <div className="mb-5 px-5 py-3.5 rounded-2xl bg-surface-container-low border border-secondary/35 flex items-center gap-2.5 font-label-md text-label-md text-on-surface">
          <span className="material-symbols-outlined text-secondary icon-filled">check_circle</span>
          <span>
            Bạn đã phản hồi xong toàn bộ <b>{totalAllocated}</b> gợi ý hôm nay! Lô tiếp theo làm mới
            sau <b>{formatCountdown(countdownSec)}</b>.
          </span>
        </div>
      )}

      {/* =====================================================================
          3. EMPTY STATE OR CANDIDATE SHOWCASE
          ===================================================================== */}
      {picks.length === 0 ? (
        <EmptyState
          icon="person_search"
          title="Chưa có ứng viên phù hợp trong ngày hôm nay"
          description={
            data.emptyStateReason ||
            'Hiện chưa có hồ sơ nào thỏa mãn đồng thời bộ lọc cứng độ tuổi và giới tính hai chiều của bạn.'
          }
          actionLabel="Mở rộng tiêu chí ở Hồ Sơ"
          onAction={() => navigate('/profile')}
          secondaryActionLabel="Sang trang Khám Phá"
          onSecondaryAction={() => navigate('/discover')}
        />
      ) : filteredPicks.length === 0 ? (
        <EmptyState
          icon="filter_alt_off"
          title="Không có gợi ý nào khớp bộ lọc nhanh"
          description="Thử chuyển về tab Tất Cả để xem trọn vẹn danh sách gợi ý hôm nay."
          actionLabel="Xem tất cả gợi ý"
          onAction={() => setQuickFilter('all')}
        />
      ) : (
        <>
          {/* =================================================================
              3A. MOBILE SWIPEABLE CARD STACK + ACCORDION + QUEUE (< 768px)
              ================================================================= */}
          {frontMobileCard && (
            <div className="md:hidden space-y-4">
              {/* Interactive Card Stack */}
              <div className="relative w-full h-[490px] flex items-center justify-center">
                {nextMobileCard && (
                  <div
                    className="absolute inset-x-2 top-3 bottom-0 rounded-3xl overflow-hidden bg-surface-container-high border border-outline-variant/40 shadow-lg pointer-events-none"
                    style={{ transform: 'scale(0.95) translateY(8px) rotate(1.2deg)', opacity: 0.7 }}
                  >
                    <ProfilePortraitBanner
                      avatarUrl={nextMobileCard.avatarUrl}
                      displayName={nextMobileCard.displayName}
                      seedId={nextMobileCard.candidateUserId}
                      className="h-full"
                    />
                  </div>
                )}

                <div
                  onPointerDown={handleMobilePointerDown}
                  onPointerMove={handleMobilePointerMove}
                  onPointerUp={handleMobilePointerUp}
                  onPointerCancel={handleMobilePointerUp}
                  className="absolute inset-0 rounded-3xl overflow-hidden bg-surface-container-low shadow-editorial-hover border border-outline-variant/50 select-none touch-pan-y"
                  style={{
                    transform:
                      dragDeltaX !== 0
                        ? `translate(${dragDeltaX}px, ${Math.abs(dragDeltaX) * 0.06}px) rotate(${
                            dragDeltaX * 0.06
                          }deg)`
                        : undefined,
                    transition: dragDeltaX === 0 ? 'transform 0.25s ease' : 'none',
                  }}
                >
                  <ProfilePortraitBanner
                    avatarUrl={frontMobileCard.avatarUrl}
                    displayName={frontMobileCard.displayName}
                    seedId={frontMobileCard.candidateUserId}
                    className="h-full"
                  />

                  {/* Dynamic Drag Stamps */}
                  {dragDeltaX > 35 && (
                    <div className="absolute top-14 left-5 px-4 py-1.5 rounded-xl border-2 border-primary text-primary font-bold text-[20px] tracking-wider uppercase -rotate-12 bg-surface-container-lowest/85 backdrop-blur-md">
                      TƯƠNG HỢP
                    </div>
                  )}
                  {dragDeltaX < -35 && (
                    <div className="absolute top-14 right-5 px-4 py-1.5 rounded-xl border-2 border-error text-error font-bold text-[20px] tracking-wider uppercase rotate-12 bg-surface-container-lowest/85 backdrop-blur-md">
                      BỎ QUA
                    </div>
                  )}

                  {/* Top Badges */}
                  <div className="absolute top-3.5 inset-x-3.5 flex items-center justify-between">
                    <div className="flex items-center gap-1.5 px-3 py-1.5 rounded-full bg-surface-container-lowest/85 backdrop-blur-md border border-secondary/30 shadow-md">
                      <span className="material-symbols-outlined text-secondary text-[16px] icon-filled">
                        favorite
                      </span>
                      <span className="font-label-md text-label-md text-secondary font-bold">
                        {frontMobileCard.compatibilityPercent}% Tương Hợp
                      </span>
                    </div>

                    <div className="flex items-center gap-1.5">
                      {(() => {
                        const livePeer =
                          peerPresenceByUserId[frontMobileCard.candidateUserId] ||
                          frontMobileCard.peerNode;
                        const isOnline = Boolean(livePeer?.online ?? frontMobileCard.online);
                        return (
                          <div className="flex items-center gap-1 px-2.5 py-1.5 rounded-full bg-black/50 backdrop-blur-md text-white font-label-sm text-label-sm">
                            <span
                              className={`w-2 h-2 rounded-full ${
                                isOnline ? 'bg-emerald-400 animate-pulse' : 'bg-slate-400'
                              }`}
                            />
                            <span>{isOnline ? 'Online' : 'Offline'}</span>
                          </div>
                        );
                      })()}
                      <div className="px-2.5 py-1.5 rounded-full bg-black/50 backdrop-blur-md text-secondary-fixed font-label-sm text-label-sm">
                        #{frontMobileCard.rankOrder}
                      </div>
                    </div>
                  </div>

                  {/* Bottom Profile Info Overlay */}
                  <div className="absolute bottom-0 inset-x-0 p-4 text-white space-y-2">
                    <div className="flex items-baseline gap-2">
                      <h2 className="font-serif text-[27px] font-semibold tracking-tight leading-none">
                        {frontMobileCard.displayName}
                      </h2>
                      <span className="font-title-lg text-title-lg text-amber-300">
                        {frontMobileCard.age}
                      </span>
                      <span className="material-symbols-outlined text-sky-300 text-[19px] icon-filled">
                        verified
                      </span>
                    </div>

                    <div className="flex items-center gap-2 text-white/85 font-body-sm text-body-sm">
                      <span>{formatGenderLabel(frontMobileCard.gender)}</span>
                      <span>•</span>
                      <span>🎯 {frontMobileCard.relationshipGoalLabelVi}</span>
                    </div>

                    {/* Editorial Quote Bio */}
                    <div className="p-2.5 rounded-2xl bg-black/45 backdrop-blur-md border border-white/15">
                      <p className="font-serif italic text-[14px] text-white/95 line-clamp-2">
                        “
                        {frontMobileCard.bio && frontMobileCard.bio.trim().length > 0
                          ? frontMobileCard.bio
                          : (frontMobileCard.reasons || [])[0]?.labelVi ||
                            'Cùng tần số kết nối hôm nay.'}
                        ”
                      </p>
                    </div>

                    {/* Tags */}
                    {frontMobileCard.allInterestsVi && frontMobileCard.allInterestsVi.length > 0 && (
                      <div className="flex flex-wrap gap-1.5 pt-0.5">
                        {frontMobileCard.allInterestsVi.slice(0, 4).map((tag, idx) => {
                          const isShared = frontMobileCard.sharedInterestsVi?.includes(tag);
                          return (
                            <span
                              key={idx}
                              className={`px-2.5 py-0.5 rounded-full font-label-sm text-[11px] backdrop-blur-md ${
                                isShared
                                  ? 'bg-secondary-container/85 text-on-secondary-container'
                                  : 'bg-white/15 text-white'
                              }`}
                            >
                              {isShared ? '★ ' : ''}
                              {tag}
                            </span>
                          );
                        })}
                      </div>
                    )}
                  </div>
                </div>
              </div>

              {/* 5 Ergonomic Floating Action Buttons Row (Stitch 13_MOBILE) */}
              {frontMobileCard.status === 'LIKED' || frontMobileCard.status === 'SKIPPED' ? (
                <div className="flex items-center justify-between gap-2 p-3 rounded-2xl bg-surface-container-low border border-outline-variant/40">
                  <span className="font-label-md text-label-md text-on-surface">
                    {frontMobileCard.status === 'LIKED'
                      ? '♥ Bạn đã thả tim hồ sơ này hôm nay'
                      : `Đã bỏ qua ${
                          frontMobileCard.skipReason ? `(${frontMobileCard.skipReason})` : ''
                        }`}
                  </span>
                  {filteredPicks.length > 1 && (
                    <button
                      type="button"
                      onClick={() => setMobileActiveIdx((i) => i + 1)}
                      className="px-3.5 py-1.5 rounded-full bg-primary-container text-on-primary-container font-label-sm text-label-sm"
                    >
                      Thẻ tiếp
                    </button>
                  )}
                </div>
              ) : (
                <div className="py-1 px-2 flex items-center justify-around gap-2">
                  <button
                    type="button"
                    aria-label="Xem thẻ trước"
                    onClick={() =>
                      setMobileActiveIdx(
                        (i) => (i - 1 + filteredPicks.length) % filteredPicks.length
                      )
                    }
                    className="w-11 h-11 rounded-full bg-surface-container-high border border-outline-variant/40 text-secondary flex items-center justify-center shadow-md active:scale-90 transition-transform"
                  >
                    <span className="material-symbols-outlined text-[20px]">history</span>
                  </button>

                  <button
                    type="button"
                    aria-label="Bỏ qua hồ sơ"
                    disabled={actionMutation.isPending}
                    onClick={() => {
                      handleSkipWithReason(frontMobileCard);
                      setMobileActiveIdx((i) => i + 1);
                    }}
                    className="w-13 h-13 p-3 rounded-full bg-surface-container-high border-2 border-error/50 text-error flex items-center justify-center shadow-lg active:scale-90 transition-transform"
                  >
                    <span className="material-symbols-outlined text-[25px]">close</span>
                  </button>

                  <button
                    type="button"
                    aria-label="Xem phân tích S(A,B)"
                    onClick={() => handleOpenDetailModal(frontMobileCard)}
                    className="w-11 h-11 rounded-full bg-surface-container-high border-2 border-tertiary/50 text-tertiary flex items-center justify-center shadow-md active:scale-90 transition-transform"
                  >
                    <span className="material-symbols-outlined text-[21px]">insights</span>
                  </button>

                  <button
                    type="button"
                    aria-label="Thả tim thích hồ sơ"
                    disabled={actionMutation.isPending}
                    onClick={() => handleLike(frontMobileCard)}
                    className="w-15 h-15 p-3.5 rounded-full bg-gradient-to-tr from-primary-container to-secondary-container text-white flex items-center justify-center shadow-xl active:scale-90 transition-transform"
                  >
                    <span className="material-symbols-outlined text-[28px] icon-filled">
                      favorite
                    </span>
                  </button>

                  <button
                    type="button"
                    aria-label="Trò chuyện hoặc xem chi tiết"
                    onClick={() => {
                      const existingMatch = matchByCandidateUserId[frontMobileCard.candidateUserId];
                      if (existingMatch) {
                        navigate(`/messages/${existingMatch.matchId}`);
                      } else {
                        handleOpenDetailModal(frontMobileCard);
                      }
                    }}
                    className="w-11 h-11 rounded-full bg-surface-container-high border border-outline-variant/50 text-primary flex items-center justify-center shadow-md active:scale-90 transition-transform"
                  >
                    <span className="material-symbols-outlined text-[20px] icon-filled">
                      chat_bubble
                    </span>
                  </button>
                </div>
              )}

              {/* Multidimensional Match Breakdown Accordion (Stitch 13_MOBILE) */}
              <div className="rounded-2xl bg-surface-container-low border border-outline-variant/35 overflow-hidden shadow-sm">
                <button
                  type="button"
                  onClick={() => setMobileRadarExpanded((v) => !v)}
                  className="w-full p-3.5 flex items-center justify-between text-left"
                >
                  <div className="flex items-center gap-2.5">
                    <span className="material-symbols-outlined text-secondary text-[20px]">
                      insights
                    </span>
                    <div>
                      <div className="font-label-md text-label-md text-on-surface">
                        Phân tích tương thích đa chiều S(A,B)
                      </div>
                      <div className="font-label-sm text-[11px] text-on-surface-variant">
                        Bạn → {frontMobileCard.displayName}:{' '}
                        {Math.round(frontMobileCard.pAToB * 100)}% • Chiều ngược lại:{' '}
                        {Math.round(frontMobileCard.pBToA * 100)}%
                      </div>
                    </div>
                  </div>
                  <span
                    className={`material-symbols-outlined text-outline transition-transform ${
                      mobileRadarExpanded ? 'rotate-180' : ''
                    }`}
                  >
                    expand_more
                  </span>
                </button>

                {mobileRadarExpanded && (
                  <div className="px-3.5 pb-3.5 pt-2 border-t border-outline-variant/25 space-y-2.5">
                    {(frontMobileCard.reasons || []).length > 0 && (
                      <ul className="space-y-1 font-body-sm text-body-sm text-on-surface-variant pl-4 list-disc">
                        {(frontMobileCard.reasons || []).slice(0, 3).map((r, i) => (
                          <li key={i}>{r.labelVi}</li>
                        ))}
                      </ul>
                    )}
                    <div className="grid grid-cols-2 gap-2">
                      {Object.entries(frontMobileCard.featureBreakdown || {})
                        .slice(0, 4)
                        .map(([key, val]) => {
                          const pct = Math.round((val || 0) * 100);
                          return (
                            <div
                              key={key}
                              className="p-2.5 rounded-xl bg-surface-container space-y-1"
                            >
                              <div className="flex justify-between items-center font-label-sm text-[10.5px]">
                                <span className="text-on-surface-variant truncate pr-1">
                                  {FEATURE_LABELS_VI[key] || key}
                                </span>
                                <span className="text-secondary font-bold">{pct}%</span>
                              </div>
                              <div className="w-full h-1.5 bg-surface-container-highest rounded-full overflow-hidden">
                                <div
                                  className="h-full bg-primary-container rounded-full"
                                  style={{ width: `${pct}%` }}
                                />
                              </div>
                            </div>
                          );
                        })}
                    </div>
                  </div>
                )}
              </div>

              {/* Queue Mini Cards (Stitch 15_MOBILE "Tiếp theo trong hôm nay") */}
              {filteredPicks.length > 1 && (
                <div className="pt-1 space-y-2.5">
                  <div className="flex items-center justify-between">
                    <span className="font-title-lg text-title-lg text-on-surface">
                      Danh sách gợi ý hôm nay
                    </span>
                    <span className="font-label-sm text-label-sm text-outline">
                      Chạm để chuyển nhanh
                    </span>
                  </div>
                  <div className="grid grid-cols-2 gap-3">
                    {filteredPicks.map((item, idx) => (
                      <button
                        key={item.pickId}
                        type="button"
                        onClick={() => setMobileActiveIdx(idx)}
                        className={`relative rounded-2xl overflow-hidden text-left border transition-all ${
                          idx === safeMobileIdx
                            ? 'border-secondary ring-2 ring-secondary/40'
                            : 'border-outline-variant/35 opacity-85'
                        }`}
                      >
                        <ProfilePortraitBanner
                          avatarUrl={item.avatarUrl}
                          displayName={item.displayName}
                          seedId={item.candidateUserId}
                          className="h-32"
                        />
                        <div className="absolute top-2 right-2 px-2 py-0.5 rounded-full bg-black/60 text-amber-300 font-label-sm text-[10px]">
                          {item.compatibilityPercent}%
                        </div>
                        <div className="absolute bottom-2 inset-x-2.5 text-white">
                          <div className="font-label-md text-label-md truncate">
                            {item.displayName}, {item.age}
                          </div>
                          <div className="font-label-sm text-[10px] text-white/75 truncate">
                            {item.status === 'LIKED'
                              ? '♥ Đã thích'
                              : item.status === 'SKIPPED'
                              ? 'Đã bỏ qua'
                              : item.relationshipGoalLabelVi}
                          </div>
                        </div>
                      </button>
                    ))}
                  </div>
                </div>
              )}
            </div>
          )}

          {/* =================================================================
              3B. DESKTOP 3-COLUMN BENTO GRID + CALLOUT POD (>= 768px)
              ================================================================= */}
          <div className="hidden md:grid grid-cols-1 md:grid-cols-2 lg:grid-cols-3 gap-6 mb-12">
            {filteredPicks.map((card) => {
              const livePeer = peerPresenceByUserId[card.candidateUserId] || card.peerNode;
              const isOnline = Boolean(livePeer?.online ?? card.online);
              const existingMatch = matchByCandidateUserId[card.candidateUserId];

              return (
                <article
                  key={card.pickId}
                  className="group bg-surface-container-lowest rounded-3xl overflow-hidden shadow-editorial-card hover:shadow-editorial-hover border border-outline-variant/35 transition-all duration-500 hover:-translate-y-1 flex flex-col justify-between"
                >
                  <div>
                    <div
                      className="relative cursor-pointer"
                      onClick={() => handleOpenDetailModal(card)}
                    >
                      <ProfilePortraitBanner
                        avatarUrl={card.avatarUrl}
                        displayName={card.displayName}
                        seedId={card.candidateUserId}
                        className="h-80"
                      />

                      {/* Match Affinity Chip */}
                      <div className="absolute top-4 left-4 flex items-center gap-1.5 px-3 py-1 bg-surface-container-lowest/90 backdrop-blur-md rounded-full shadow-md">
                        <span className="w-2 h-2 rounded-full bg-secondary-container animate-pulse" />
                        <span className="font-label-md text-label-md font-bold text-secondary">
                          {card.compatibilityPercent}% Tương Hợp
                        </span>
                      </div>

                      {/* Online Status Pill */}
                      <div className="absolute top-4 right-4 flex items-center gap-1.5 px-2.5 py-1 bg-black/45 backdrop-blur-md rounded-full text-white font-label-sm text-label-sm">
                        <span
                          className={`w-2 h-2 rounded-full ${
                            isOnline ? 'bg-emerald-400 animate-pulse' : 'bg-slate-400'
                          }`}
                        />
                        <span>{isOnline ? 'Đang online' : 'Ngoại tuyến'}</span>
                      </div>

                      {/* Bottom Candidate Identity Overlay */}
                      <div className="absolute bottom-4 left-4 right-4 text-white">
                        <div className="flex items-center justify-between gap-2">
                          <div className="flex items-center gap-2 min-w-0">
                            <h2 className="font-headline-md text-headline-md font-semibold truncate">
                              {card.displayName}, {card.age}
                            </h2>
                            <span className="material-symbols-outlined text-primary-fixed text-[19px] icon-filled shrink-0">
                              verified
                            </span>
                          </div>
                          <span className="px-2.5 py-0.5 rounded-full bg-white/15 backdrop-blur-md font-label-sm text-[10.5px] shrink-0">
                            #{card.rankOrder}
                            {card.explorationSlot ? ' • Khám phá' : ''}
                          </span>
                        </div>
                        <p className="font-body-sm text-body-sm text-white/85 flex items-center gap-1.5 mt-0.5">
                          <span>{formatGenderLabel(card.gender)}</span>
                          <span>•</span>
                          <span>🎯 {card.relationshipGoalLabelVi}</span>
                        </p>
                      </div>
                    </div>

                    {/* Card Details */}
                    <div className="p-6">
                      <p className="font-body-md text-body-md text-on-surface-variant italic line-clamp-2 mb-3.5">
                        “
                        {card.bio && card.bio.trim().length > 0
                          ? card.bio
                          : 'Chưa cập nhật lời giới thiệu.'}
                        ”
                      </p>

                      {/* Explainable Reasons */}
                      {(card.reasons || []).length > 0 && (
                        <div className="p-3 rounded-2xl bg-surface-container-low border border-outline-variant/30 mb-4">
                          <div className="font-label-sm text-[10.5px] uppercase tracking-wider text-primary-container dark:text-primary mb-1">
                            Vì sao gợi ý cho bạn
                          </div>
                          <ul className="space-y-0.5 pl-4 list-disc font-body-sm text-body-sm text-on-surface">
                            {(card.reasons || []).slice(0, 2).map((r, idx) => (
                              <li key={idx}>{r.labelVi}</li>
                            ))}
                          </ul>
                        </div>
                      )}

                      {/* Interests Chips */}
                      {card.allInterestsVi && card.allInterestsVi.length > 0 && (
                        <div className="flex flex-wrap gap-1.5">
                          {card.allInterestsVi.slice(0, 5).map((tag, idx) => {
                            const isShared = card.sharedInterestsVi?.includes(tag);
                            return (
                              <span
                                key={idx}
                                className={`px-3 py-1 rounded-full font-label-sm text-label-sm flex items-center gap-1 ${
                                  isShared
                                    ? 'bg-primary-container/12 text-primary-container dark:text-primary border border-primary-container/30'
                                    : 'bg-surface-container text-on-surface'
                                }`}
                              >
                                {isShared && <span>★</span>}
                                <span>{tag}</span>
                              </span>
                            );
                          })}
                        </div>
                      )}
                    </div>
                  </div>

                  {/* Action Pod Dock (Stitch 02_DESKTOP) */}
                  <div className="px-6 pb-6 pt-0">
                    {skipMenuForPickId === card.pickId && (
                      <div className="mb-3 p-3 rounded-2xl bg-surface-container-low border border-outline-variant/50 animate-fade-up">
                        <div className="font-label-sm text-label-sm text-on-surface-variant mb-2">
                          Chọn lý do bỏ qua (tùy chọn):
                        </div>
                        <div className="flex flex-wrap gap-1.5">
                          {QUICK_SKIP_REASONS.map((reason) => (
                            <button
                              key={reason}
                              type="button"
                              onClick={() => handleSkipWithReason(card, reason)}
                              className="px-2.5 py-1 rounded-full bg-surface-container-lowest hover:bg-surface-container-high border border-outline-variant/50 font-body-sm text-[11.5px] text-on-surface transition-colors"
                            >
                              {reason}
                            </button>
                          ))}
                          <button
                            type="button"
                            onClick={() => handleSkipWithReason(card)}
                            className="px-2.5 py-1 rounded-full bg-primary-container/15 text-primary-container dark:text-primary font-label-sm text-[11.5px]"
                          >
                            Bỏ qua nhanh
                          </button>
                        </div>
                      </div>
                    )}

                    {card.status === 'LIKED' ? (
                      <div className="flex items-center gap-2">
                        <div className="flex-1 min-h-[46px] px-4 rounded-full bg-tertiary-container/12 text-tertiary-container dark:text-secondary border border-tertiary-container/30 font-label-md text-label-md flex items-center justify-center gap-1.5">
                          <span className="material-symbols-outlined text-[18px] icon-filled">
                            favorite
                          </span>
                          <span>Đã Thích hôm nay</span>
                        </div>
                        {existingMatch && (
                          <button
                            type="button"
                            onClick={() => navigate(`/messages/${existingMatch.matchId}`)}
                            className="min-h-[46px] px-4 rounded-full bg-primary-container text-on-primary-container font-label-md text-label-md flex items-center gap-1.5 shadow-sm"
                          >
                            <span className="material-symbols-outlined text-[18px]">
                              chat_bubble
                            </span>
                            <span>Chat</span>
                          </button>
                        )}
                      </div>
                    ) : card.status === 'SKIPPED' ? (
                      <div className="min-h-[46px] px-4 rounded-full bg-surface-container-low text-outline border border-outline-variant/40 font-label-md text-label-md flex items-center justify-center">
                        Đã bỏ qua {card.skipReason ? `(${card.skipReason})` : ''}
                      </div>
                    ) : (
                      <div className="flex items-center justify-between gap-2.5">
                        <button
                          type="button"
                          aria-label="Bỏ qua"
                          disabled={actionMutation.isPending}
                          onClick={() =>
                            setSkipMenuForPickId((prev) =>
                              prev === card.pickId ? null : card.pickId
                            )
                          }
                          className="w-12 h-12 rounded-full bg-surface-container hover:bg-surface-container-high text-on-surface-variant hover:text-error flex items-center justify-center transition-all shrink-0"
                        >
                          <span className="material-symbols-outlined text-[22px]">close</span>
                        </button>

                        <button
                          type="button"
                          onClick={() => {
                            if (existingMatch) {
                              navigate(`/messages/${existingMatch.matchId}`);
                            } else {
                              handleOpenDetailModal(card);
                            }
                          }}
                          className="flex-1 h-12 rounded-full bg-primary-container hover:bg-primary text-on-primary-container font-label-md text-label-md flex items-center justify-center gap-1.5 shadow-md transition-all"
                        >
                          <span className="material-symbols-outlined text-[18px]">
                            {existingMatch ? 'chat_bubble' : 'insights'}
                          </span>
                          <span>{existingMatch ? 'Trò chuyện ngay' : 'Xem phân tích S(A,B)'}</span>
                        </button>

                        <button
                          type="button"
                          aria-label="Thả tim yêu thích"
                          disabled={actionMutation.isPending}
                          onClick={() => handleLike(card)}
                          className="w-12 h-12 rounded-full bg-tertiary-container hover:bg-tertiary text-on-tertiary-container flex items-center justify-center shadow-sm transition-all shrink-0"
                        >
                          <span className="material-symbols-outlined text-[22px] icon-filled">
                            favorite
                          </span>
                        </button>
                      </div>
                    )}
                  </div>
                </article>
              );
            })}

            {/* Slot 6 Callout Mini Pod (Stitch 02_DESKTOP) */}
            <aside className="bg-gradient-to-br from-surface-container-low via-surface-container to-surface-container-high rounded-3xl p-8 flex flex-col justify-between border border-outline-variant/40 shadow-sm relative overflow-hidden">
              <div className="relative z-10">
                <div className="w-12 h-12 rounded-full bg-primary-container text-on-primary-container flex items-center justify-center mb-5 shadow-md">
                  <span className="material-symbols-outlined text-[26px]">psychology</span>
                </div>
                <h3 className="font-headline-sm text-headline-sm text-on-surface mb-2">
                  Bạn muốn kết nối trực tiếp ngay lúc này?
                </h3>
                <p className="font-body-md text-body-md text-on-surface-variant mb-6">
                  Chế độ Ghép Nối Ngẫu Nhiên quét các thành viên đang trực tuyến thỏa mãn lọc cứng
                  hai chiều và mở phòng P2P trong 10 giây.
                </p>

                <div className="space-y-3">
                  <div>
                    <div className="flex items-center justify-between font-body-sm text-body-sm text-on-surface-variant mb-1">
                      <span>Tiến độ phản hồi hôm nay</span>
                      <span className="font-bold text-on-surface">{progressPct}%</span>
                    </div>
                    <div className="w-full bg-surface-container-highest h-2 rounded-full overflow-hidden">
                      <div
                        className="bg-primary-container h-full rounded-full transition-all duration-700"
                        style={{ width: `${progressPct}%` }}
                      />
                    </div>
                  </div>

                  <div>
                    <div className="flex items-center justify-between font-body-sm text-body-sm text-on-surface-variant mb-1">
                      <span>Tương thích trung bình lô này</span>
                      <span className="font-bold text-on-surface">{avgCompatibility}%</span>
                    </div>
                    <div className="w-full bg-surface-container-highest h-2 rounded-full overflow-hidden">
                      <div
                        className="bg-secondary-container h-full rounded-full transition-all duration-700"
                        style={{ width: `${Math.min(100, avgCompatibility)}%` }}
                      />
                    </div>
                  </div>
                </div>
              </div>

              <div className="pt-6 relative z-10">
                <button
                  type="button"
                  onClick={() => navigate('/connect')}
                  className="w-full min-h-[46px] py-2.5 px-5 bg-surface-container-lowest hover:bg-surface text-on-surface font-label-md text-label-md rounded-full shadow-sm border border-outline-variant/40 flex items-center justify-center gap-1.5 transition-all"
                >
                  <span>Thử Ghép Nối Ngẫu Nhiên</span>
                  <span className="material-symbols-outlined text-[18px]">arrow_forward</span>
                </button>
              </div>
            </aside>
          </div>

          {/* =================================================================
              4. EXPLANATORY COMPATIBILITY SECTION + RADAR SVG (Stitch 02_DESKTOP)
              ================================================================= */}
          <section className="hidden md:block bg-surface-container-low rounded-3xl p-8 lg:p-10 border border-outline-variant/35">
            <div className="flex flex-col lg:flex-row items-center justify-between gap-8">
              <div className="lg:w-7/12">
                <div className="inline-flex items-center gap-1.5 px-3.5 py-1 bg-surface-container-lowest text-primary-container dark:text-primary font-label-sm text-label-sm rounded-full mb-4 shadow-sm border border-outline-variant/30">
                  <span className="material-symbols-outlined text-[16px]">verified_user</span>
                  <span>Thuật Toán Kết Nối Hai Chiều {data.algoVersion}</span>
                </div>

                <h2 className="font-serif text-headline-lg text-on-surface tracking-tight mb-3">
                  Vì sao các gợi ý hôm nay thực sự phù hợp với bạn?
                </h2>

                <p className="font-body-md text-body-md text-on-surface-variant leading-relaxed mb-6">
                  Không giống những cú quẹt ngẫu nhiên một chiều, <b>matching.com</b> tính toán trung
                  bình điều hòa giữa xác suất bạn thích đối phương <b>P(A→B)</b> và đối phương thích
                  bạn <b>P(B→A)</b> trên 7 nhóm đặc trưng chuẩn hóa.
                </p>

                <div className="grid grid-cols-1 sm:grid-cols-2 gap-4">
                  <div className="flex items-start gap-3">
                    <div className="w-8 h-8 rounded-full bg-primary-fixed text-on-primary-fixed font-bold flex items-center justify-center shrink-0">
                      1
                    </div>
                    <div>
                      <h4 className="font-label-lg text-label-lg text-on-surface">
                        Sở thích Jaccard-IDF
                      </h4>
                      <p className="font-body-sm text-body-sm text-on-surface-variant mt-0.5">
                        Ưu tiên các đam mê đặc trưng có trọng số thông tin cao.
                      </p>
                    </div>
                  </div>

                  <div className="flex items-start gap-3">
                    <div className="w-8 h-8 rounded-full bg-secondary-fixed text-on-secondary-fixed font-bold flex items-center justify-center shrink-0">
                      2
                    </div>
                    <div>
                      <h4 className="font-label-lg text-label-lg text-on-surface">
                        Bảng hỏi phong cách sống
                      </h4>
                      <p className="font-body-sm text-body-sm text-on-surface-variant mt-0.5">
                        Đánh giá mức độ đồng điệu theo trọng số quan trọng riêng 1x–3x.
                      </p>
                    </div>
                  </div>

                  <div className="flex items-start gap-3">
                    <div className="w-8 h-8 rounded-full bg-tertiary-fixed text-on-tertiary-fixed font-bold flex items-center justify-center shrink-0">
                      3
                    </div>
                    <div>
                      <h4 className="font-label-lg text-label-lg text-on-surface">
                        Lọc cứng hai chiều 100%
                      </h4>
                      <p className="font-body-sm text-body-sm text-on-surface-variant mt-0.5">
                        Đảm bảo giới tính, khoảng tuổi và danh sách chặn luôn được tôn trọng.
                      </p>
                    </div>
                  </div>

                  <div className="flex items-start gap-3">
                    <div className="w-8 h-8 rounded-full bg-surface-container-highest text-on-surface font-bold flex items-center justify-center shrink-0">
                      4
                    </div>
                    <div>
                      <h4 className="font-label-lg text-label-lg text-on-surface">
                        Trò chuyện P2P trực tiếp
                      </h4>
                      <p className="font-body-sm text-body-sm text-on-surface-variant mt-0.5">
                        Kết nối TCP/UDP trực tiếp giữa hai Peer Agent trong mạng LAN.
                      </p>
                    </div>
                  </div>
                </div>
              </div>

              {/* Right Visual: Live Affinity Pentagram Card */}
              <div className="lg:w-5/12 w-full">
                <div className="bg-surface-container-lowest rounded-3xl p-7 shadow-editorial-float border border-outline-variant/35">
                  <div className="flex items-center justify-between mb-4">
                    <div>
                      <span className="font-label-sm text-label-sm text-outline uppercase tracking-wider">
                        Hồ Sơ Của Bạn
                      </span>
                      <h3 className="font-headline-md text-headline-md text-on-surface">
                        {user?.profile?.displayName || user?.username}
                      </h3>
                    </div>
                    <div className="w-11 h-11 rounded-full bg-primary-container/12 text-primary-container dark:text-primary flex items-center justify-center">
                      <span className="material-symbols-outlined text-[24px]">insights</span>
                    </div>
                  </div>

                  <div className="flex items-center justify-center py-2">
                    <svg className="w-52 h-52" viewBox="0 0 200 200">
                      <circle
                        className="text-surface-container-high"
                        cx="100"
                        cy="100"
                        r="72"
                        fill="none"
                        stroke="currentColor"
                        strokeWidth="1"
                      />
                      <circle
                        className="text-surface-container-high"
                        cx="100"
                        cy="100"
                        r="48"
                        fill="none"
                        stroke="currentColor"
                        strokeWidth="1"
                      />
                      <circle
                        className="text-surface-container-high"
                        cx="100"
                        cy="100"
                        r="24"
                        fill="none"
                        stroke="currentColor"
                        strokeWidth="1"
                      />
                      <polygon
                        fill="rgba(37, 99, 235, 0.2)"
                        stroke="#2563EB"
                        strokeWidth="2.2"
                        points={buildRadarPolygonPoints(radarAxesValues)}
                      />
                      <text
                        className="fill-current text-on-surface text-[9.5px] font-bold"
                        textAnchor="middle"
                        x="100"
                        y="16"
                      >
                        Bảng Hỏi
                      </text>
                      <text
                        className="fill-current text-on-surface text-[9.5px] font-bold"
                        textAnchor="start"
                        x="175"
                        y="82"
                      >
                        Hoạt Động
                      </text>
                      <text
                        className="fill-current text-on-surface text-[9.5px] font-bold"
                        textAnchor="middle"
                        x="148"
                        y="178"
                      >
                        Mục Tiêu
                      </text>
                      <text
                        className="fill-current text-on-surface text-[9.5px] font-bold"
                        textAnchor="middle"
                        x="52"
                        y="178"
                      >
                        Sở Thích
                      </text>
                      <text
                        className="fill-current text-on-surface text-[9.5px] font-bold"
                        textAnchor="end"
                        x="25"
                        y="82"
                      >
                        Phản Hồi
                      </text>
                    </svg>
                  </div>

                  <div className="bg-surface-container-low rounded-2xl p-3.5 mt-3 text-center">
                    <span className="font-body-sm text-body-sm text-on-surface-variant">
                      Chỉ số tương thích trung bình hôm nay:{' '}
                      <strong className="text-primary-container dark:text-secondary text-base">
                        {avgCompatibility}%
                      </strong>
                    </span>
                  </div>
                </div>
              </div>
            </div>
          </section>
        </>
      )}

      {/* =====================================================================
          5. MODAL CHI TIẾT HỒ SƠ & GIẢI THÍCH 7 ĐẶC TRƯNG S(A,B)
          ===================================================================== */}
      {detailPick && (
        <div
          className="fixed inset-0 z-50 bg-black/65 backdrop-blur-md flex items-center justify-center p-4 animate-fade-up"
          role="dialog"
          aria-modal="true"
          onClick={handleCloseDetailModal}
        >
          <div
            className="w-full max-w-lg max-h-[90vh] overflow-y-auto bg-surface-container-lowest rounded-3xl p-6 sm:p-8 shadow-editorial-hover border border-outline-variant/50"
            onClick={(e) => e.stopPropagation()}
          >
            <div className="flex items-center justify-between gap-2 mb-4">
              <span className="px-3.5 py-1 rounded-full bg-secondary-container/15 text-secondary font-label-sm text-label-sm">
                Gợi ý #{detailPick.rankOrder} • S(A,B) = {detailPick.compatibilityPercent}%
              </span>
              <button
                type="button"
                onClick={handleCloseDetailModal}
                aria-label="Đóng chi tiết"
                className="w-9 h-9 rounded-full bg-surface-container-low hover:bg-surface-container-high flex items-center justify-center"
              >
                ✕
              </button>
            </div>

            <div className="flex items-center gap-4 mb-4">
              <AvatarFrame
                avatarUrl={detailPick.avatarUrl}
                displayName={detailPick.displayName}
                size={80}
              />
              <div>
                <h2 className="font-serif text-headline-lg-mobile text-on-surface">
                  {detailPick.displayName}, {detailPick.age}
                </h2>
                <div className="font-label-sm text-label-sm text-primary-container dark:text-primary mt-0.5">
                  🎯 {detailPick.relationshipGoalLabelVi}
                </div>
                <div className="font-body-sm text-body-sm text-on-surface-variant mt-1">
                  Bạn → {detailPick.displayName}: <b>{Math.round(detailPick.pAToB * 100)}%</b> •{' '}
                  {detailPick.displayName} → bạn: <b>{Math.round(detailPick.pBToA * 100)}%</b>
                </div>
              </div>
            </div>

            <div className="p-4 rounded-2xl bg-surface-container-low border border-outline-variant/35 font-serif italic text-body-md text-on-surface mb-5">
              “{detailPick.bio || 'Chưa cập nhật lời giới thiệu.'}”
            </div>

            <div className="mb-6">
              <div className="font-label-md text-label-md text-on-surface mb-3">
                Chi tiết 7 đặc trưng tương thích ({detailPick.algoVersion}):
              </div>
              <div className="space-y-2.5">
                {Object.entries(detailPick.featureBreakdown || {}).map(([key, val]) => {
                  const pct = Math.round((val || 0) * 100);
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

            {detailPick.status !== 'LIKED' && detailPick.status !== 'SKIPPED' ? (
              <div className="flex gap-3">
                <button
                  type="button"
                  onClick={() => handleSkipWithReason(detailPick)}
                  className="flex-1 min-h-[46px] rounded-full bg-surface-container-low hover:bg-surface-container-high text-on-surface font-label-md text-label-md border border-outline-variant/50 transition-all"
                >
                  Bỏ Qua
                </button>
                <button
                  type="button"
                  onClick={() => handleLike(detailPick)}
                  className="flex-[1.3] min-h-[46px] rounded-full bg-primary-container hover:bg-primary text-on-primary-container font-label-md text-label-md shadow-md flex items-center justify-center gap-1.5 transition-all"
                >
                  <span className="material-symbols-outlined text-[18px] icon-filled">
                    favorite
                  </span>
                  <span>Thả Tim Hồ Sơ</span>
                </button>
              </div>
            ) : (
              <button
                type="button"
                onClick={handleCloseDetailModal}
                className="w-full min-h-[46px] rounded-full bg-surface-container-low hover:bg-surface-container-high text-on-surface font-label-md text-label-md"
              >
                Đóng
              </button>
            )}
          </div>
        </div>
      )}
    </div>
  );
};
