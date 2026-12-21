import React, { useState } from 'react';
import { useQuery, useMutation, useQueryClient } from '@tanstack/react-query';
import { getSuggestionsApi, sendSwipeApi, resetSwipesApi } from './discoverApi';
import { DiscoveryFilterParams, Gender, MatchDto, ProfileDto } from '../../shared/api/types';
import { ProfilePortraitBanner } from '../../shared/ui/AvatarFrame';
import { ProfileDetailModal } from '../../shared/ui/ProfileDetailModal';
import { EmptyState } from '../../shared/ui/EmptyState';
import { extractApiErrorMessage } from '../../shared/api/httpClient';
import { useP2PStore } from '../chat/p2pStore';

interface DiscoverPageProps {
  onNewMatch: (match: MatchDto) => void;
}

const DEFAULT_FILTERS: DiscoveryFilterParams = {
  minAge: 18,
  maxAge: 60,
  gender: 'ALL',
  interest: '',
};

function formatGenderLabel(g: Gender): string {
  if (g === 'FEMALE') return 'Nữ';
  if (g === 'MALE') return 'Nam';
  if (g === 'OTHER') return 'Khác';
  return 'Tất cả';
}

export const DiscoverPage: React.FC<DiscoverPageProps> = ({ onNewMatch }) => {
  const queryClient = useQueryClient();
  const peerPresenceByUserId = useP2PStore((s) => s.peerPresenceByUserId);

  const [draftFilters, setDraftFilters] = useState<DiscoveryFilterParams>(DEFAULT_FILTERS);
  const [appliedFilters, setAppliedFilters] = useState<DiscoveryFilterParams>(DEFAULT_FILTERS);
  const [feedbackBanner, setFeedbackBanner] = useState<{ text: string; isError?: boolean } | null>(
    null
  );
  const [filterExpandedMobile, setFilterExpandedMobile] = useState(false);
  const [mobileDeckIndex, setMobileDeckIndex] = useState(0);
  const [mobileViewMode, setMobileViewMode] = useState<'deck' | 'grid'>('deck');
  const [detailProfile, setDetailProfile] = useState<ProfileDto | null>(null);

  const suggestionsQuery = useQuery({
    queryKey: ['discovery-suggestions', appliedFilters],
    queryFn: () => getSuggestionsApi(appliedFilters),
  });

  const swipeMutation = useMutation({
    mutationFn: sendSwipeApi,
    onSuccess: (res) => {
      queryClient.invalidateQueries({ queryKey: ['discovery-suggestions'] });
      if (res.matched && res.match) {
        queryClient.invalidateQueries({ queryKey: ['my-matches'] });
        onNewMatch(res.match);
      }
    },
    onError: (err) => {
      setFeedbackBanner({
        text: extractApiErrorMessage(err, 'Không thể gửi thao tác'),
        isError: true,
      });
    },
  });

  const resetMutation = useMutation({
    mutationFn: resetSwipesApi,
    onSuccess: (data) => {
      setMobileDeckIndex(0);
      setFeedbackBanner({ text: data.message, isError: false });
      queryClient.invalidateQueries({ queryKey: ['discovery-suggestions'] });
      queryClient.invalidateQueries({ queryKey: ['my-matches'] });
    },
    onError: (err) => {
      setFeedbackBanner({
        text: extractApiErrorMessage(err, 'Không thể làm mới lượt xem'),
        isError: true,
      });
    },
  });

  const handleApplyFilter = (e: React.FormEvent) => {
    e.preventDefault();
    setFeedbackBanner(null);
    setMobileDeckIndex(0);
    setAppliedFilters({ ...draftFilters });
    setFilterExpandedMobile(false);
  };

  const handleClearFilter = () => {
    setDraftFilters(DEFAULT_FILTERS);
    setAppliedFilters(DEFAULT_FILTERS);
    setMobileDeckIndex(0);
    setFeedbackBanner(null);
  };

  const profiles: ProfileDto[] = suggestionsQuery.data || [];
  const activeDeckProfile =
    profiles.length > 0 ? profiles[mobileDeckIndex % profiles.length] : null;

  return (
    <div className="max-w-7xl mx-auto px-4 sm:px-8">
      {/* Header & View Controls */}
      <section className="pt-2 pb-5 flex flex-col md:flex-row md:items-end justify-between gap-4">
        <div>
          <div className="inline-flex items-center gap-1.5 px-3 py-1 rounded-full bg-surface-container-low border border-outline-variant/35 text-secondary font-label-sm text-label-sm uppercase tracking-wider mb-2">
            <span className="material-symbols-outlined text-[15px]">explore</span>
            <span>Không Gian Mở Rộng</span>
          </div>
          <h1 className="font-serif text-headline-lg-mobile md:text-headline-lg text-on-surface">
            Khám Phá Cộng Đồng{' '}
            <span className="text-primary-container dark:text-secondary italic font-normal">
              ({profiles.length} hồ sơ)
            </span>
          </h1>
          <p className="font-body-md text-body-md text-on-surface-variant mt-1">
            Tìm kiếm theo độ tuổi, giới tính và sở thích chung từ các thành viên trong mạng.
          </p>
        </div>

        <div className="flex items-center gap-2 flex-wrap">
          {/* Mobile Deck / Grid Switcher */}
          <div className="md:hidden flex items-center bg-surface-container-low p-1 rounded-full border border-outline-variant/35">
            <button
              type="button"
              onClick={() => setMobileViewMode('deck')}
              className={`px-3 py-1.5 rounded-full font-label-sm text-label-sm flex items-center gap-1 transition-all ${
                mobileViewMode === 'deck'
                  ? 'bg-primary-container text-on-primary-container shadow-sm'
                  : 'text-on-surface-variant'
              }`}
            >
              <span className="material-symbols-outlined text-[15px]">style</span>
              <span>Lật thẻ</span>
            </button>
            <button
              type="button"
              onClick={() => setMobileViewMode('grid')}
              className={`px-3 py-1.5 rounded-full font-label-sm text-label-sm flex items-center gap-1 transition-all ${
                mobileViewMode === 'grid'
                  ? 'bg-primary-container text-on-primary-container shadow-sm'
                  : 'text-on-surface-variant'
              }`}
            >
              <span className="material-symbols-outlined text-[15px]">grid_view</span>
              <span>Lưới</span>
            </button>
          </div>

          <button
            type="button"
            onClick={() => setFilterExpandedMobile((v) => !v)}
            className="md:hidden px-3.5 py-2 rounded-full bg-surface-container-high text-on-surface font-label-sm text-label-sm flex items-center gap-1.5"
          >
            <span className="material-symbols-outlined text-[16px] text-secondary">tune</span>
            <span>Bộ lọc</span>
          </button>

          <button
            type="button"
            disabled={resetMutation.isPending}
            onClick={() => {
              if (
                window.confirm(
                  'Xem lại các hồ sơ bạn đã bỏ qua trước đó? (Ghép đôi và tin nhắn hiện có vẫn được giữ nguyên)'
                )
              ) {
                resetMutation.mutate();
              }
            }}
            className="px-4 py-2 rounded-full bg-surface-container-lowest hover:bg-surface-container-high border border-outline-variant/50 font-label-md text-label-md text-on-surface flex items-center gap-1.5 shadow-sm transition-colors"
          >
            <span className="material-symbols-outlined text-[17px] text-primary-container dark:text-primary">
              refresh
            </span>
            <span>Xem lại hồ sơ đã bỏ qua</span>
          </button>
        </div>
      </section>

      {/* Filter Bar (Always visible on Desktop, collapsible on Mobile) */}
      <form
        onSubmit={handleApplyFilter}
        className={`${
          filterExpandedMobile ? 'flex' : 'hidden md:flex'
        } flex-col md:flex-row md:items-end gap-3.5 p-5 rounded-3xl bg-surface-container-low border border-outline-variant/40 mb-6 shadow-sm animate-fade-up`}
      >
        <div className="w-full md:w-44">
          <label
            htmlFor="filter-gender"
            className="font-label-sm text-label-sm text-on-surface-variant uppercase tracking-wider block mb-1.5"
          >
            Giới tính
          </label>
          <select
            id="filter-gender"
            value={draftFilters.gender}
            onChange={(e) =>
              setDraftFilters({ ...draftFilters, gender: e.target.value as Gender })
            }
            className="w-full px-3.5 py-2.5 rounded-2xl bg-surface-container-lowest border border-outline-variant/50 font-body-md text-body-md text-on-surface focus:outline-none focus:ring-2 focus:ring-primary-container"
          >
            <option value="ALL">Tất cả mọi người</option>
            <option value="FEMALE">Nữ</option>
            <option value="MALE">Nam</option>
            <option value="OTHER">Khác</option>
          </select>
        </div>

        <div className="grid grid-cols-2 gap-3 w-full md:w-52">
          <div>
            <label
              htmlFor="filter-minAge"
              className="font-label-sm text-label-sm text-on-surface-variant uppercase tracking-wider block mb-1.5"
            >
              Từ tuổi
            </label>
            <input
              id="filter-minAge"
              type="number"
              min={18}
              max={99}
              value={draftFilters.minAge ?? 18}
              onChange={(e) =>
                setDraftFilters({ ...draftFilters, minAge: Number(e.target.value) || 18 })
              }
              className="w-full px-3 py-2.5 rounded-2xl bg-surface-container-lowest border border-outline-variant/50 font-body-md text-body-md text-on-surface focus:outline-none focus:ring-2 focus:ring-primary-container"
            />
          </div>

          <div>
            <label
              htmlFor="filter-maxAge"
              className="font-label-sm text-label-sm text-on-surface-variant uppercase tracking-wider block mb-1.5"
            >
              Đến tuổi
            </label>
            <input
              id="filter-maxAge"
              type="number"
              min={18}
              max={99}
              value={draftFilters.maxAge ?? 60}
              onChange={(e) =>
                setDraftFilters({ ...draftFilters, maxAge: Number(e.target.value) || 60 })
              }
              className="w-full px-3 py-2.5 rounded-2xl bg-surface-container-lowest border border-outline-variant/50 font-body-md text-body-md text-on-surface focus:outline-none focus:ring-2 focus:ring-primary-container"
            />
          </div>
        </div>

        <div className="flex-1 min-w-[200px]">
          <label
            htmlFor="filter-interest"
            className="font-label-sm text-label-sm text-on-surface-variant uppercase tracking-wider block mb-1.5"
          >
            Sở thích tìm kiếm
          </label>
          <div className="relative flex items-center">
            <span className="material-symbols-outlined absolute left-3.5 text-outline text-[19px] pointer-events-none">
              search
            </span>
            <input
              id="filter-interest"
              placeholder="VD: Music, Coffee, Travel, Coding..."
              value={draftFilters.interest || ''}
              onChange={(e) => setDraftFilters({ ...draftFilters, interest: e.target.value })}
              className="w-full pl-10 pr-4 py-2.5 rounded-2xl bg-surface-container-lowest border border-outline-variant/50 font-body-md text-body-md text-on-surface placeholder:text-outline focus:outline-none focus:ring-2 focus:ring-primary-container"
            />
          </div>
        </div>

        <div className="flex items-center gap-2">
          <button
            type="submit"
            className="min-h-[44px] px-5 py-2.5 rounded-full bg-primary-container hover:bg-primary text-on-primary-container font-label-md text-label-md shadow-sm transition-all"
          >
            Lọc Hồ Sơ
          </button>
          <button
            type="button"
            onClick={handleClearFilter}
            className="min-h-[44px] px-4 py-2.5 rounded-full bg-surface-container-lowest hover:bg-surface-container-high text-on-surface font-label-md text-label-md border border-outline-variant/50 transition-all"
          >
            Đặt Lại
          </button>
        </div>
      </form>

      {feedbackBanner && (
        <div
          className={`mb-5 px-4 py-3 rounded-2xl flex items-center justify-between gap-3 font-label-md text-label-md ${
            feedbackBanner.isError
              ? 'bg-error-container text-on-error-container'
              : 'bg-surface-container-low border border-primary-container/30 text-on-surface'
          }`}
        >
          <span>{feedbackBanner.text}</span>
          <button
            type="button"
            onClick={() => setFeedbackBanner(null)}
            className="w-8 h-8 rounded-full hover:bg-black/10 flex items-center justify-center"
          >
            ✕
          </button>
        </div>
      )}

      {/* Loading / Error / Empty / Cards */}
      {suggestionsQuery.isLoading ? (
        <div className="grid grid-cols-1 md:grid-cols-2 lg:grid-cols-3 gap-6">
          {[1, 2, 3].map((n) => (
            <div
              key={n}
              className="bg-surface-container-lowest rounded-3xl overflow-hidden border border-outline-variant/30 animate-pulse"
            >
              <div className="h-72 bg-surface-container" />
              <div className="p-6 space-y-3">
                <div className="h-5 w-1/2 bg-surface-container-high rounded-full" />
                <div className="h-4 w-full bg-surface-container rounded-full" />
                <div className="h-10 w-full bg-surface-container-low rounded-full" />
              </div>
            </div>
          ))}
        </div>
      ) : suggestionsQuery.isError ? (
        <EmptyState
          icon="cloud_off"
          title="Không thể tải danh sách khám phá"
          description={extractApiErrorMessage(suggestionsQuery.error)}
          actionLabel="Thử lại"
          onAction={() => suggestionsQuery.refetch()}
        />
      ) : profiles.length === 0 ? (
        <EmptyState
          icon="travel_explore"
          title="Không còn hồ sơ nào khớp bộ lọc"
          description="Bạn đã tương tác hết các hồ sơ hiện có hoặc tiêu chí lọc hiện tại chưa khớp với ai."
          actionLabel="Xem lại hồ sơ đã bỏ qua"
          onAction={() => resetMutation.mutate()}
          secondaryActionLabel="Đặt lại bộ lọc"
          onSecondaryAction={handleClearFilter}
        />
      ) : (
        <>
          {/* MOBILE SWIPE DECK VIEW (Stitch 13_MOBILE) */}
          {mobileViewMode === 'deck' && activeDeckProfile && (
            <div className="md:hidden flex flex-col items-center">
              <div className="w-full rounded-3xl overflow-hidden bg-surface-container-low border border-outline-variant/40 shadow-editorial-hover relative">
                <div
                  className="relative cursor-pointer"
                  onClick={() => setDetailProfile(activeDeckProfile)}
                >
                  <ProfilePortraitBanner
                    avatarUrl={activeDeckProfile.avatarUrl}
                    displayName={activeDeckProfile.displayName}
                    seedId={activeDeckProfile.userId}
                    className="h-[440px]"
                  />

                  {/* Top Badges */}
                  <div className="absolute top-3.5 inset-x-3.5 flex items-center justify-between">
                    {activeDeckProfile.compatibilityScore !== null ? (
                      <div className="flex items-center gap-1.5 px-3 py-1.5 rounded-full bg-surface-container-lowest/85 backdrop-blur-md border border-secondary/30 shadow-md">
                        <span className="material-symbols-outlined text-secondary text-[15px] icon-filled">
                          favorite
                        </span>
                        <span className="font-label-md text-label-md text-secondary font-bold">
                          {activeDeckProfile.compatibilityScore}% Phù Hợp
                        </span>
                      </div>
                    ) : (
                      <span />
                    )}

                    {(() => {
                      const livePeer =
                        peerPresenceByUserId[activeDeckProfile.userId] ||
                        activeDeckProfile.peerNode;
                      const isOnline = Boolean(livePeer?.online);
                      return (
                        <div className="flex items-center gap-1.5 px-3 py-1.5 rounded-full bg-black/50 backdrop-blur-md text-white font-label-sm text-label-sm">
                          <span
                            className={`w-2 h-2 rounded-full ${
                              isOnline ? 'bg-emerald-400 animate-pulse' : 'bg-slate-400'
                            }`}
                          />
                          <span>{isOnline ? 'Online' : 'Offline'}</span>
                        </div>
                      );
                    })()}
                  </div>

                  {/* Bottom Info Overlay */}
                  <div className="absolute bottom-0 inset-x-0 p-5 text-white space-y-2.5">
                    <div className="flex items-center justify-between gap-2">
                      <div className="flex items-baseline gap-2">
                        <h2 className="font-serif text-[28px] font-semibold leading-tight">
                          {activeDeckProfile.displayName}, {activeDeckProfile.age}
                        </h2>
                        <span className="px-2.5 py-0.5 rounded-full bg-white/15 backdrop-blur-sm font-label-sm text-[11px]">
                          {formatGenderLabel(activeDeckProfile.gender)}
                        </span>
                      </div>
                      <button
                        type="button"
                        onClick={(e) => {
                          e.stopPropagation();
                          setDetailProfile(activeDeckProfile);
                        }}
                        className="px-3 py-1.5 rounded-full bg-white/20 hover:bg-white/30 backdrop-blur-md text-white font-label-sm text-[11px] flex items-center gap-1 shrink-0"
                      >
                        <span className="material-symbols-outlined text-[15px]">
                          photo_library
                        </span>
                        <span>
                          Xem hồ sơ
                          {(activeDeckProfile.photoUrls?.length || 0) > 1
                            ? ` (${activeDeckProfile.photoUrls!.length})`
                            : ''}
                        </span>
                      </button>
                    </div>

                    <div className="p-3 rounded-2xl bg-black/45 backdrop-blur-md border border-white/15">
                      <p className="font-serif italic text-[14.5px] text-white/95 line-clamp-3">
                        “
                        {activeDeckProfile.bio && activeDeckProfile.bio.trim().length > 0
                          ? activeDeckProfile.bio
                          : 'Chưa cập nhật lời giới thiệu cá nhân.'}
                        ”
                      </p>
                    </div>

                    {activeDeckProfile.interests && activeDeckProfile.interests.length > 0 && (
                      <div className="flex flex-wrap gap-1.5 pt-0.5">
                        {activeDeckProfile.interests.map((tag, idx) => (
                          <span
                            key={idx}
                            className="px-2.5 py-1 rounded-full bg-white/15 backdrop-blur-md text-white font-label-sm text-[11px]"
                          >
                            {tag}
                          </span>
                        ))}
                      </div>
                    )}
                  </div>
                </div>

                {/* Ergonomic Action Dock */}
                <div className="p-4 bg-surface-container flex items-center justify-around gap-3">
                  <button
                    type="button"
                    aria-label="Hồ sơ trước"
                    onClick={() =>
                      setMobileDeckIndex(
                        (i) => (i - 1 + profiles.length) % Math.max(1, profiles.length)
                      )
                    }
                    className="w-11 h-11 rounded-full bg-surface-container-high border border-outline-variant/40 text-on-surface-variant flex items-center justify-center active:scale-90 transition-transform"
                  >
                    <span className="material-symbols-outlined text-[20px]">history</span>
                  </button>

                  <button
                    type="button"
                    aria-label="Bỏ qua"
                    disabled={swipeMutation.isPending}
                    onClick={() =>
                      swipeMutation.mutate({
                        targetUserId: activeDeckProfile.userId,
                        liked: false,
                      })
                    }
                    className="w-14 h-14 rounded-full bg-surface-container-high border-2 border-error/50 text-error flex items-center justify-center shadow-md active:scale-90 transition-transform"
                  >
                    <span className="material-symbols-outlined text-[26px]">close</span>
                  </button>

                  <button
                    type="button"
                    aria-label="Thả tim thích"
                    disabled={swipeMutation.isPending}
                    onClick={() =>
                      swipeMutation.mutate({
                        targetUserId: activeDeckProfile.userId,
                        liked: true,
                      })
                    }
                    className="w-16 h-16 rounded-full bg-gradient-to-tr from-primary-container to-secondary-container text-white flex items-center justify-center shadow-xl active:scale-90 transition-transform"
                  >
                    <span className="material-symbols-outlined text-[30px] icon-filled">
                      favorite
                    </span>
                  </button>

                  <button
                    type="button"
                    aria-label="Hồ sơ kế tiếp"
                    onClick={() => setMobileDeckIndex((i) => (i + 1) % Math.max(1, profiles.length))}
                    className="w-11 h-11 rounded-full bg-surface-container-high border border-outline-variant/40 text-on-surface-variant flex items-center justify-center active:scale-90 transition-transform"
                  >
                    <span className="material-symbols-outlined text-[20px]">chevron_right</span>
                  </button>
                </div>
              </div>
            </div>
          )}

          {/* DESKTOP BENTO GRID (+ MOBILE GRID MODE) */}
          <div
            className={`${
              mobileViewMode === 'grid' ? 'grid' : 'hidden md:grid'
            } grid-cols-1 md:grid-cols-2 lg:grid-cols-3 gap-6`}
          >
            {profiles.map((profile) => {
              const livePeer = peerPresenceByUserId[profile.userId] || profile.peerNode;
              const isOnline = Boolean(livePeer?.online);

              return (
                <article
                  key={profile.userId}
                  className="group bg-surface-container-lowest rounded-3xl overflow-hidden shadow-editorial-card hover:shadow-editorial-hover border border-outline-variant/35 transition-all duration-500 hover:-translate-y-1 flex flex-col justify-between"
                >
                  <div>
                    <div
                      className="relative cursor-pointer"
                      onClick={() => setDetailProfile(profile)}
                    >
                      <ProfilePortraitBanner
                        avatarUrl={profile.avatarUrl}
                        displayName={profile.displayName}
                        seedId={profile.userId}
                        className="h-72"
                      />

                      {profile.compatibilityScore !== null && (
                        <div className="absolute top-4 left-4 flex items-center gap-1.5 px-3 py-1 bg-surface-container-lowest/90 backdrop-blur-md rounded-full shadow-md">
                          <span className="w-2 h-2 rounded-full bg-secondary-container animate-pulse" />
                          <span className="font-label-md text-label-md font-bold text-secondary">
                            {profile.compatibilityScore}% Tương Hợp
                          </span>
                        </div>
                      )}

                      <div className="absolute top-4 right-4 flex items-center gap-1.5 px-2.5 py-1 bg-black/45 backdrop-blur-md rounded-full text-white font-label-sm text-label-sm">
                        <span
                          className={`w-2 h-2 rounded-full ${
                            isOnline ? 'bg-emerald-400 animate-pulse' : 'bg-slate-400'
                          }`}
                        />
                        <span>{isOnline ? 'Đang online' : 'Ngoại tuyến'}</span>
                      </div>

                      <div className="absolute bottom-4 left-4 right-4 text-white flex items-end justify-between gap-2">
                        <div>
                          <div className="flex items-center gap-2">
                            <h2 className="font-headline-md text-headline-md font-semibold">
                              {profile.displayName}, {profile.age}
                            </h2>
                          </div>
                          <p className="font-body-sm text-body-sm text-white/85 flex items-center gap-1.5 mt-0.5">
                            <span>Giới tính: {formatGenderLabel(profile.gender)}</span>
                            {livePeer?.online && (
                              <>
                                <span>•</span>
                                <span>
                                  {livePeer.lanIp &&
                                  livePeer.lanIp !== 'cloud-relay' &&
                                  livePeer.tcpChatPort > 0
                                    ? `LAN ${livePeer.lanIp}`
                                    : 'Trực tuyến (Cloud)'}
                                </span>
                              </>
                            )}
                          </p>
                        </div>

                        <span className="px-2.5 py-1 rounded-full bg-black/50 backdrop-blur-md text-white font-label-sm text-[11px] flex items-center gap-1 shrink-0 group-hover:bg-primary-container/90 transition-colors">
                          <span className="material-symbols-outlined text-[14px]">
                            photo_library
                          </span>
                          <span>
                            {Math.max(
                              1,
                              profile.photoUrls?.length || (profile.avatarUrl ? 1 : 0)
                            )}{' '}
                            ảnh
                          </span>
                        </span>
                      </div>
                    </div>

                    <div
                      className="p-6 cursor-pointer"
                      onClick={() => setDetailProfile(profile)}
                    >
                      <p className="font-body-md text-body-md text-on-surface-variant italic line-clamp-2 mb-4">
                        “
                        {profile.bio && profile.bio.trim().length > 0
                          ? profile.bio
                          : 'Chưa cập nhật lời giới thiệu.'}
                        ”
                      </p>

                      {profile.interests && profile.interests.length > 0 && (
                        <div className="flex flex-wrap gap-1.5">
                          {profile.interests.map((tag, idx) => (
                            <span
                              key={idx}
                              className="px-3 py-1 bg-surface-container text-on-surface font-label-sm text-label-sm rounded-full"
                            >
                              {tag}
                            </span>
                          ))}
                        </div>
                      )}
                    </div>
                  </div>

                  {/* Action Pod Dock */}
                  <div className="px-6 pb-6 pt-0 flex items-center justify-between gap-2.5">
                    <button
                      type="button"
                      onClick={() => setDetailProfile(profile)}
                      title="Xem chi tiết hồ sơ và bộ sưu tập ảnh"
                      aria-label={`Xem hồ sơ ${profile.displayName}`}
                      className="min-h-[46px] px-3.5 rounded-full bg-surface-container-low hover:bg-surface-container-high text-on-surface border border-outline-variant/50 font-label-md text-label-md flex items-center justify-center gap-1 transition-all shrink-0"
                    >
                      <span className="material-symbols-outlined text-[19px]">visibility</span>
                      <span className="hidden xl:inline">Hồ sơ</span>
                    </button>

                    <button
                      type="button"
                      disabled={swipeMutation.isPending}
                      onClick={() =>
                        swipeMutation.mutate({ targetUserId: profile.userId, liked: false })
                      }
                      className="min-h-[46px] flex-1 rounded-full bg-surface-container hover:bg-surface-container-high text-on-surface-variant hover:text-error font-label-md text-label-md flex items-center justify-center gap-1.5 transition-all"
                    >
                      <span className="material-symbols-outlined text-[20px]">close</span>
                      <span>Bỏ qua</span>
                    </button>

                    <button
                      type="button"
                      disabled={swipeMutation.isPending}
                      onClick={() =>
                        swipeMutation.mutate({ targetUserId: profile.userId, liked: true })
                      }
                      className="min-h-[46px] flex-[1.25] rounded-full bg-primary-container hover:bg-primary text-on-primary-container font-label-md text-label-md flex items-center justify-center gap-1.5 shadow-md transition-all"
                    >
                      <span className="material-symbols-outlined text-[19px] icon-filled">
                        favorite
                      </span>
                      <span>Thả tim</span>
                    </button>
                  </div>
                </article>
              );
            })}
          </div>
        </>
      )}

      {/* MODAL XEM CHI TIẾT HỒ SƠ & THƯ VIỆN ẢNH TỪ KHÁM PHÁ */}
      {detailProfile && (() => {
        const livePeer = peerPresenceByUserId[detailProfile.userId] || detailProfile.peerNode;
        const isOnline = Boolean(livePeer?.online);
        const onlineLabel = !isOnline
          ? 'Ngoại tuyến'
          : livePeer?.lanIp && livePeer.lanIp !== 'cloud-relay' && livePeer.tcpChatPort > 0
            ? `LAN ${livePeer.lanIp}`
            : 'Đang online';
        return (
          <ProfileDetailModal
            isOpen={Boolean(detailProfile)}
            onClose={() => setDetailProfile(null)}
            displayName={detailProfile.displayName}
            age={detailProfile.age}
            gender={detailProfile.gender}
            bio={detailProfile.bio}
            avatarUrl={detailProfile.avatarUrl}
            photoUrls={detailProfile.photoUrls}
            badgeText={
              detailProfile.compatibilityScore !== null
                ? `${detailProfile.compatibilityScore}% Tương Hợp`
                : null
            }
            isOnline={isOnline}
            onlineDetailLabel={onlineLabel}
            allInterests={detailProfile.interests}
            featureBreakdown={detailProfile.compatibilityBreakdown}
            showActions={true}
            actionLoading={swipeMutation.isPending}
            skipLabel="Bỏ Qua"
            likeLabel="Thả Tim Hồ Sơ"
            onSkip={() => {
              const uid = detailProfile.userId;
              setDetailProfile(null);
              swipeMutation.mutate({ targetUserId: uid, liked: false });
            }}
            onLike={() => {
              const uid = detailProfile.userId;
              setDetailProfile(null);
              swipeMutation.mutate({ targetUserId: uid, liked: true });
            }}
          />
        );
      })()}
    </div>
  );
};
