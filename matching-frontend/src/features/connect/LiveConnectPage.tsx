import React, { useEffect, useMemo, useRef, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { useQuery, useMutation, useQueryClient } from '@tanstack/react-query';
import {
  acceptConnectProposalApi,
  declineConnectProposalApi,
  endConnectSessionApi,
  getConnectStatusApi,
  joinConnectQueueApi,
  leaveConnectQueueApi,
  toggleConnectNotifyOptInApi,
} from './connectApi';
import {
  getMyExtendedProfileApi,
  updateMyExtendedProfileApi,
} from '../profile/profileApi';
import {
  ensureChatConversationApi,
  getConversationHistoryKeysetApi,
} from '../chat/chatHistoryApi';
import { useP2PStore } from '../chat/p2pStore';
import { useAuthStore } from '../auth/authStore';
import {
  Gender,
  MatchDto,
  PeerNodeDto,
  RelationshipGoal,
} from '../../shared/api/types';
import { AvatarFrame } from '../../shared/ui/AvatarFrame';
import { ConnectionStatusChip } from '../../shared/ui/ConnectionStatusChip';
import { extractApiErrorMessage } from '../../shared/api/httpClient';

interface LiveConnectPageProps {
  onNewMatch: (match: MatchDto) => void;
}

const GOAL_OPTIONS: { code: RelationshipGoal; label: string; desc: string; icon: string }[] = [
  {
    code: 'SERIOUS_DATING',
    label: 'Hẹn Hò Nghiêm Túc',
    desc: 'Kết nối chân thành, hướng tới cam kết rõ ràng',
    icon: 'favorite',
  },
  {
    code: 'LONG_TERM',
    label: 'Gắn Bó Lâu Dài',
    desc: 'Tìm người đồng hành sâu sắc trong cuộc sống',
    icon: 'handshake',
  },
  {
    code: 'CASUAL',
    label: 'Bạn Tâm Giao & Sẻ Chia',
    desc: 'Trò chuyện thoải mái, lắng nghe không áp lực',
    icon: 'spa',
  },
  {
    code: 'FRIENDSHIP',
    label: 'Kết Bạn Đồng Điệu',
    desc: 'Cà phê cuối tuần, mở rộng vòng tròn sở thích',
    icon: 'diversity_1',
  },
];

function formatSecondsMMSS(totalSeconds: number): string {
  const sec = Math.max(0, Math.floor(totalSeconds));
  const m = Math.floor(sec / 60);
  const s = sec % 60;
  return `${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}`;
}

export const LiveConnectPage: React.FC<LiveConnectPageProps> = ({ onNewMatch }) => {
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const user = useAuthStore((s) => s.user);

  const stompConnected = useP2PStore((s) => s.stompConnected);
  const agentConnected = useP2PStore((s) => s.agentConnected);
  const peerPresenceByUserId = useP2PStore((s) => s.peerPresenceByUserId);
  const messagesByPartner = useP2PStore((s) => s.messagesByPartner);
  const typingByPartner = useP2PStore((s) => s.typingByPartner);
  const setActiveChatPartnerId = useP2PStore((s) => s.setActiveChatPartnerId);
  const mergeServerHistoryPage = useP2PStore((s) => s.mergeServerHistoryPage);
  const sendTextMessage = useP2PStore((s) => s.sendTextMessage);
  const sendTypingSignal = useP2PStore((s) => s.sendTypingSignal);
  const sendHeartGreeting = useP2PStore((s) => s.sendHeartGreeting);

  const [errorBanner, setErrorBanner] = useState<string>('');
  const [filterSavedMsg, setFilterSavedMsg] = useState<string>('');
  const [liveWaitSec, setLiveWaitSec] = useState<number>(0);
  const [liveProposalCountdownSec, setLiveProposalCountdownSec] = useState<number>(10);
  const [liveChatDurationSec, setLiveChatDurationSec] = useState<number>(0);
  const [chatInput, setChatInput] = useState<string>('');
  const [showReportInput, setShowReportInput] = useState<boolean>(false);
  const [reportReason, setReportReason] = useState<string>('');
  const [blindModeEnabled, setBlindModeEnabled] = useState<boolean>(true);
  const [mobileFilterOpen, setMobileFilterOpen] = useState<boolean>(false);

  // Syncable 2-way filter console state
  const [prefGender, setPrefGender] = useState<Gender>('ALL');
  const [prefMinAge, setPrefMinAge] = useState<number>(18);
  const [prefMaxAge, setPrefMaxAge] = useState<number>(35);
  const [prefGoal, setPrefGoal] = useState<RelationshipGoal>('SERIOUS_DATING');

  const chatEndRef = useRef<HTMLDivElement | null>(null);

  const statusQuery = useQuery({
    queryKey: ['connect-status'],
    queryFn: getConnectStatusApi,
    refetchInterval: 2000,
  });

  const extProfileQuery = useQuery({
    queryKey: ['my-extended-profile'],
    queryFn: getMyExtendedProfileApi,
  });

  useEffect(() => {
    if (extProfileQuery.data?.preferences) {
      const p = extProfileQuery.data.preferences;
      setPrefGender(p.preferredGender || 'ALL');
      setPrefMinAge(p.minAge ?? 18);
      setPrefMaxAge(p.maxAge ?? 35);
      setPrefGoal(p.relationshipGoal || 'SERIOUS_DATING');
    }
  }, [extProfileQuery.data]);

  const status = statusQuery.data;
  const userState = status?.userState || 'IDLE';
  const activeSession = status?.activeSession || null;
  const partner = activeSession?.partner || null;

  useEffect(() => {
    if (!status) return;
    setLiveWaitSec(status.accumulatedWaitSeconds || 0);
    if (status.activeSession) {
      setLiveProposalCountdownSec(status.activeSession.remainingAcceptSeconds ?? 10);
      setLiveChatDurationSec(status.activeSession.connectedDurationSeconds ?? 0);
    }
  }, [status]);

  useEffect(() => {
    const timer = window.setInterval(() => {
      if (userState === 'QUEUED') {
        setLiveWaitSec((prev) => prev + 1);
      } else if (userState === 'PROPOSED') {
        setLiveProposalCountdownSec((prev) => (prev > 0 ? prev - 1 : 0));
      } else if (userState === 'CONNECTED') {
        setLiveChatDurationSec((prev) => prev + 1);
      }
    }, 1000);
    return () => window.clearInterval(timer);
  }, [userState]);

  const updateCachedStatus = (next: typeof status) => {
    if (!next) return;
    queryClient.setQueryData(['connect-status'], next);
    if (
      next.activeSession?.mutualMatchCreated &&
      next.activeSession?.createdMatch
    ) {
      queryClient.invalidateQueries({ queryKey: ['my-matches'] });
      onNewMatch(next.activeSession.createdMatch);
    }
  };

  const savePrefsMutation = useMutation({
    mutationFn: async () => {
      const base = extProfileQuery.data;
      if (!base) throw new Error('Đang tải thông tin hồ sơ');
      return updateMyExtendedProfileApi({
        displayName: base.displayName,
        age: base.age,
        gender: base.gender === 'ALL' ? 'OTHER' : base.gender,
        bio: base.bio || '',
        avatarUrl: base.avatarUrl || '',
        interestCodes: base.interestCodes || [],
        preferences: {
          preferredGender: prefGender,
          minAge: Math.min(prefMinAge, prefMaxAge),
          maxAge: Math.max(prefMinAge, prefMaxAge),
          relationshipGoal: prefGoal,
        },
        questionnaireAnswers: base.questionnaireAnswers || [],
      });
    },
    onSuccess: (updated) => {
      queryClient.setQueryData(['my-extended-profile'], updated);
      queryClient.invalidateQueries({ queryKey: ['daily-recommendations'] });
      setFilterSavedMsg('Đã đồng bộ tiêu chí lọc cứng 2 chiều!');
      window.setTimeout(() => setFilterSavedMsg(''), 2800);
    },
    onError: (err) => setErrorBanner(extractApiErrorMessage(err, 'Không thể lưu bộ lọc')),
  });

  const joinMutation = useMutation({
    mutationFn: () => joinConnectQueueApi(`join-${Date.now()}`),
    onSuccess: (data) => {
      setErrorBanner('');
      updateCachedStatus(data);
    },
    onError: (err) => setErrorBanner(extractApiErrorMessage(err, 'Không thể vào hàng đợi')),
  });

  const leaveMutation = useMutation({
    mutationFn: leaveConnectQueueApi,
    onSuccess: (data) => {
      setErrorBanner('');
      updateCachedStatus(data);
    },
    onError: (err) => setErrorBanner(extractApiErrorMessage(err, 'Không thể rời hàng đợi')),
  });

  const acceptMutation = useMutation({
    mutationFn: (sessionId: number) =>
      acceptConnectProposalApi({ sessionId, idempotencyKey: `acc-${sessionId}` }),
    onSuccess: (data) => {
      setErrorBanner('');
      updateCachedStatus(data);
    },
    onError: (err) =>
      setErrorBanner(extractApiErrorMessage(err, 'Không thể chấp nhận đề xuất')),
  });

  const declineMutation = useMutation({
    mutationFn: (sessionId: number) =>
      declineConnectProposalApi({ sessionId, idempotencyKey: `dec-${sessionId}` }),
    onSuccess: (data) => {
      setErrorBanner('');
      updateCachedStatus(data);
    },
    onError: (err) =>
      setErrorBanner(extractApiErrorMessage(err, 'Không thể từ chối đề xuất')),
  });

  const endMutation = useMutation({
    mutationFn: (params: {
      sessionId: number;
      choice: 'CONTINUE_FRIEND' | 'END' | 'REPORT';
      reason?: string;
    }) =>
      endConnectSessionApi({
        ...params,
        messagesExchanged: partner ? (messagesByPartner[partner.userId] || []).length : 0,
      }),
    onSuccess: (data) => {
      setErrorBanner('');
      setShowReportInput(false);
      setReportReason('');
      updateCachedStatus(data);
    },
    onError: (err) =>
      setErrorBanner(extractApiErrorMessage(err, 'Không thể kết thúc phiên')),
  });

  const notifyOptInMutation = useMutation({
    mutationFn: toggleConnectNotifyOptInApi,
    onSuccess: (data) => updateCachedStatus(data),
  });

  const effectivePartnerPeer: PeerNodeDto | null = useMemo(() => {
    if (!partner) return null;
    return peerPresenceByUserId[partner.userId] || partner.peerNode || null;
  }, [partner, peerPresenceByUserId]);

  const isLanDirect = Boolean(
    agentConnected &&
      effectivePartnerPeer?.lanIp &&
      effectivePartnerPeer.lanIp !== 'cloud-relay' &&
      (effectivePartnerPeer.tcpChatPort || 0) > 0
  );

  const liveOnlinePeers = useMemo(() => {
    return Object.values(peerPresenceByUserId)
      .filter((p) => p.online && p.userId !== user?.userId)
      .slice(0, 3);
  }, [peerPresenceByUserId, user?.userId]);

  const currentMessages = partner ? messagesByPartner[partner.userId] || [] : [];

  useEffect(() => {
    if (userState === 'CONNECTED' && partner?.userId) {
      const partnerId = partner.userId;
      setActiveChatPartnerId(partnerId);
      if ((messagesByPartner[partnerId] || []).length === 0 && user?.userId) {
        ensureChatConversationApi(partnerId)
          .then((conv) => getConversationHistoryKeysetApi(conv.conversationId, undefined, 50))
          .then((page) => mergeServerHistoryPage(partnerId, page, user.userId))
          .catch(() => {});
      }
      return () => {
        setActiveChatPartnerId(null);
      };
    }
    return undefined;
  }, [userState, partner?.userId, user?.userId, setActiveChatPartnerId, mergeServerHistoryPage]);

  // Cơ chế Blind Match chuẩn Stitch (mỗi 5 tin nhắn tăng 25% độ nét ảnh đại diện)
  const blindRevealPercent = useMemo(() => {
    if (!blindModeEnabled) return 100;
    const steps = Math.floor(currentMessages.length / 5);
    return Math.min(100, 25 + steps * 25);
  }, [blindModeEnabled, currentMessages.length]);

  const avatarBlurPx = blindModeEnabled
    ? Math.max(0, Math.round(((100 - blindRevealPercent) / 100) * 14))
    : 0;

  useEffect(() => {
    chatEndRef.current?.scrollIntoView({ behavior: 'smooth' });
  }, [currentMessages.length]);

  const handleChatInputChange = (val: string) => {
    setChatInput(val);
    if (!partner) return;
    sendTypingSignal({
      targetUserId: partner.userId,
      targetPeer: effectivePartnerPeer,
      typing: val.length > 0,
      charCount: val.length,
    });
  };

  const handleSendChat = (e: React.FormEvent) => {
    e.preventDefault();
    if (!chatInput.trim() || !partner) return;
    sendTypingSignal({
      targetUserId: partner.userId,
      targetPeer: effectivePartnerPeer,
      typing: false,
      charCount: 0,
    });
    sendTextMessage({
      targetUserId: partner.userId,
      targetPeer: effectivePartnerPeer,
      content: chatInput.trim(),
    });
    setChatInput('');
  };

  const onlineCount = status?.onlineUsersCount ?? 1;
  const queuedCount = status?.queuedUsersCount ?? 0;
  const maxWaitSec = status?.maxWaitSeconds ?? 120;
  const thresholdPct = Math.round((status?.currentDynamicThreshold ?? 0.65) * 100);

  return (
    <div className="max-w-7xl mx-auto px-4 sm:px-8 pb-8">
      {/* =====================================================================
          1. HEADER SUB-BAR & REAL-TIME PRESENCE COUNTER (Stitch 06 & 10_MOBILE)
          ===================================================================== */}
      <div className="flex flex-col md:flex-row md:items-end justify-between gap-4 pt-2 mb-6 md:mb-8">
        <div>
          <div className="inline-flex items-center gap-2 bg-surface-container-low px-3.5 py-1 rounded-full border border-outline-variant/35 mb-2.5">
            <span className="w-2 h-2 rounded-full bg-secondary-container animate-ping" />
            <span className="font-label-sm text-label-sm text-secondary uppercase tracking-wider">
              Tín Hiệu Thực • Ngưỡng θ(t) = {thresholdPct}%
            </span>
          </div>
          <h1 className="font-serif text-headline-lg-mobile md:text-display-lg text-on-surface tracking-tight">
            Ghép Nối Tức Thì &amp; Sóng Đôi
          </h1>
          <p className="font-body-md md:text-body-lg text-on-surface-variant mt-1 max-w-xl">
            Ghép nhanh hai thành viên đang trực tuyến thỏa mãn lọc cứng hai chiều. Đề xuất xác nhận
            10 giây và mở phòng trò chuyện thời gian thực ngay lập tức.
          </p>
        </div>

        {/* Real-time UDP Presence Card */}
        <div className="flex items-center gap-3.5 bg-surface-container-lowest p-4 rounded-2xl shadow-editorial-card border border-outline-variant/40 self-start md:self-auto">
          <div className="relative flex items-center justify-center w-11 h-11 rounded-full bg-primary-container/15 text-primary-container dark:text-primary shrink-0">
            <span className="material-symbols-outlined text-[24px]">wifi_tethering</span>
            <span className="absolute top-0.5 right-0.5 w-2.5 h-2.5 bg-emerald-500 rounded-full ring-2 ring-surface-container-lowest animate-pulse" />
          </div>
          <div>
            <div className="flex items-center gap-2">
              <span className="font-headline-md text-headline-md text-on-surface font-bold">
                {onlineCount}
              </span>
              <span className="font-label-sm text-label-sm text-emerald-700 dark:text-emerald-300 bg-emerald-500/15 px-2.5 py-0.5 rounded-full">
                Trực tuyến
              </span>
            </div>
            <p className="font-body-sm text-body-sm text-on-surface-variant">
              Đang chờ trong hàng đợi: <b>{queuedCount}</b> người
            </p>
          </div>
        </div>
      </div>

      {errorBanner && (
        <div className="mb-5 px-4 py-3 rounded-2xl bg-error-container text-on-error-container font-label-md text-label-md flex items-center justify-between">
          <span>{errorBanner}</span>
          <button
            type="button"
            onClick={() => setErrorBanner('')}
            className="w-8 h-8 rounded-full hover:bg-black/10 flex items-center justify-center"
          >
            ✕
          </button>
        </div>
      )}

      {status?.statusMessage && (
        <div className="mb-5 px-4 py-3 rounded-2xl bg-surface-container-low border border-primary-container/30 font-label-md text-label-md text-on-surface flex items-center gap-2">
          <span className="material-symbols-outlined text-primary-container dark:text-primary text-[19px]">
            info
          </span>
          <span>{status.statusMessage}</span>
        </div>
      )}

      {/* =====================================================================
          2. CONNECTED STATE: FULL LIVE P2P CHAT WORKSPACE + BLIND MATCH
          ===================================================================== */}
      {userState === 'CONNECTED' && activeSession && partner ? (
        <section className="bg-surface-container-lowest rounded-3xl shadow-editorial-hover border border-outline-variant/45 overflow-hidden flex flex-col min-h-[600px] animate-fade-up">
          <header className="px-5 py-4 bg-surface-container-low/80 border-b border-outline-variant/35 flex flex-wrap items-center justify-between gap-3">
            <div className="flex items-center gap-3.5">
              <div className="relative">
                <AvatarFrame
                  avatarUrl={partner.avatarUrl}
                  displayName={partner.displayName}
                  size={52}
                  blurPx={avatarBlurPx}
                />
                {blindModeEnabled && blindRevealPercent < 100 && (
                  <span className="absolute -bottom-1 -right-1 px-1.5 py-0.5 rounded-full bg-secondary-container text-on-secondary-container font-label-sm text-[9.5px]">
                    {blindRevealPercent}%
                  </span>
                )}
              </div>

              <div>
                <div className="flex items-center gap-2 flex-wrap">
                  <h2 className="font-headline-sm text-headline-sm text-on-surface">
                    {partner.displayName}, {partner.age}
                  </h2>
                  <span className="px-2.5 py-0.5 rounded-full bg-secondary-container/20 text-secondary font-label-sm text-[11px]">
                    ♥ {activeSession.compatibilityPercent}%
                  </span>
                  <span className="px-2.5 py-0.5 rounded-full bg-primary-container/15 text-primary-container dark:text-primary font-mono font-label-sm text-[11px]">
                    ⏱ {formatSecondsMMSS(liveChatDurationSec)}
                  </span>
                </div>
                <div className="mt-1 flex items-center gap-2 flex-wrap">
                  <ConnectionStatusChip
                    agentConnected={agentConnected}
                    stompConnected={stompConnected}
                    partnerOnline={Boolean(effectivePartnerPeer?.online ?? true)}
                    compact
                  />
                  {blindModeEnabled && (
                    <button
                      type="button"
                      onClick={() => setBlindModeEnabled(false)}
                      className="font-label-sm text-[11px] text-secondary hover:underline"
                    >
                      Độ nét ảnh {blindRevealPercent}% (Tắt làm mờ)
                    </button>
                  )}
                </div>
              </div>
            </div>

            {/* Session Actions */}
            <div className="flex items-center gap-2 flex-wrap">
              <button
                type="button"
                onClick={() =>
                  sendHeartGreeting({
                    targetUserId: partner.userId,
                    targetDisplayName: partner.displayName,
                    myDisplayName: user?.profile?.displayName || user?.username || 'Bạn',
                    targetPeer: effectivePartnerPeer,
                  })
                }
                className="min-h-[42px] px-3.5 py-2 rounded-full bg-surface-container-lowest hover:bg-surface-container-high border border-outline-variant/50 font-label-md text-label-md text-on-surface flex items-center gap-1.5 transition-colors"
              >
                <span className="material-symbols-outlined text-[18px] text-tertiary-container icon-filled">
                  favorite
                </span>
                <span className="hidden sm:inline">Thả Tim</span>
              </button>

              <button
                type="button"
                disabled={
                  endMutation.isPending || activeSession.myEndChoice === 'CONTINUE_FRIEND'
                }
                onClick={() =>
                  endMutation.mutate({
                    sessionId: activeSession.sessionId,
                    choice: 'CONTINUE_FRIEND',
                  })
                }
                className="min-h-[42px] px-4 py-2 rounded-full bg-primary-container hover:bg-primary text-on-primary-container font-label-md text-label-md shadow-sm flex items-center gap-1.5 transition-all disabled:opacity-70"
              >
                <span className="material-symbols-outlined text-[18px] icon-filled">
                  handshake
                </span>
                <span>
                  {activeSession.myEndChoice === 'CONTINUE_FRIEND'
                    ? 'Đã chọn Kết bạn (Chờ đối phương)'
                    : 'Tiếp Tục Kết Bạn'}
                </span>
              </button>

              <button
                type="button"
                disabled={endMutation.isPending}
                onClick={() =>
                  endMutation.mutate({
                    sessionId: activeSession.sessionId,
                    choice: 'END',
                  })
                }
                className="min-h-[42px] px-3.5 py-2 rounded-full bg-surface-container-lowest hover:bg-surface-container-high border border-outline-variant/50 font-label-md text-label-md text-on-surface transition-colors"
              >
                Kết Thúc
              </button>

              <button
                type="button"
                onClick={() => setShowReportInput((v) => !v)}
                className="min-h-[42px] px-3 py-2 rounded-full bg-surface-container-lowest hover:bg-error-container/60 border border-outline-variant/50 font-label-md text-label-md text-error flex items-center gap-1 transition-colors"
              >
                <span className="material-symbols-outlined text-[18px]">flag</span>
                <span className="hidden sm:inline">Báo Cáo</span>
              </button>
            </div>
          </header>

          {showReportInput && (
            <div className="px-5 py-3 bg-error-container/70 text-on-error-container flex flex-col sm:flex-row gap-2.5 items-center">
              <input
                value={reportReason}
                onChange={(e) => setReportReason(e.target.value)}
                placeholder="Nhập lý do báo cáo vi phạm..."
                className="flex-1 w-full px-4 py-2 rounded-full bg-surface-container-lowest text-on-surface font-body-sm text-body-sm focus:outline-none"
              />
              <button
                type="button"
                onClick={() =>
                  endMutation.mutate({
                    sessionId: activeSession.sessionId,
                    choice: 'REPORT',
                    reason: reportReason || 'Báo cáo hành vi không phù hợp',
                  })
                }
                className="px-4 py-2 rounded-full bg-error text-on-error font-label-sm text-label-sm whitespace-nowrap"
              >
                Gửi Báo Cáo & Đóng Phiên
              </button>
            </div>
          )}

          {activeSession.partnerEndChoice === 'CONTINUE_FRIEND' &&
            activeSession.myEndChoice !== 'CONTINUE_FRIEND' && (
              <div className="px-5 py-2.5 bg-emerald-500/15 text-emerald-800 dark:text-emerald-200 font-label-md text-label-md border-b border-emerald-500/25 flex items-center gap-2">
                <span className="material-symbols-outlined text-[18px] icon-filled">
                  celebration
                </span>
                <span>
                  {partner.displayName} vừa chọn “Tiếp tục kết bạn”! Hãy bấm “Tiếp Tục Kết Bạn” để
                  lưu vào Hộp Thư.
                </span>
              </div>
            )}

          {/* Messages Feed */}
          <div className="flex-1 p-5 sm:p-6 overflow-y-auto space-y-3.5 bg-gradient-to-b from-surface-bright to-surface-container-lowest">
            {/* Common Reasons Icebreaker */}
            {(activeSession.commonReasons || []).length > 0 && (
              <div className="p-4 rounded-2xl bg-surface-container-low border border-outline-variant/35 flex items-start gap-3">
                <div className="w-9 h-9 rounded-full bg-secondary-container/20 text-secondary flex items-center justify-center shrink-0">
                  <span className="material-symbols-outlined text-[20px]">lightbulb</span>
                </div>
                <div>
                  <div className="font-label-md text-label-md text-secondary">
                    Điểm chung gợi mở câu chuyện
                  </div>
                  <ul className="mt-1 space-y-0.5 pl-4 list-disc font-body-sm text-body-sm text-on-surface-variant">
                    {(activeSession.commonReasons || []).slice(0, 3).map((r, idx) => (
                      <li key={idx}>{r.labelVi}</li>
                    ))}
                  </ul>
                </div>
              </div>
            )}

            {currentMessages.length === 0 ? (
              <div className="py-12 text-center max-w-sm mx-auto">
                <AvatarFrame
                  avatarUrl={partner.avatarUrl}
                  displayName={partner.displayName}
                  size={72}
                  blurPx={avatarBlurPx}
                  className="mx-auto mb-3"
                />
                <h3 className="font-headline-sm text-headline-sm text-on-surface">
                  Phòng trò chuyện với {partner.displayName} đã mở!
                </h3>
                <p className="font-body-sm text-body-sm text-on-surface-variant mt-1">
                  {isLanDirect
                    ? 'Tin nhắn được truyền trực tiếp qua TCP Socket giữa hai Peer Agent trong mạng LAN.'
                    : 'Tin nhắn được truyền thời gian thực bảo mật qua Cloud WebSocket (WSS) và đồng bộ lịch sử an toàn.'}
                </p>
              </div>
            ) : (
              currentMessages.map((msg) => (
                <div
                  key={msg.id}
                  className={`flex items-end gap-2 ${
                    msg.fromMe ? 'justify-end' : 'justify-start'
                  }`}
                >
                  {!msg.fromMe && (
                    <AvatarFrame
                      avatarUrl={partner.avatarUrl}
                      displayName={partner.displayName}
                      size={30}
                      blurPx={avatarBlurPx}
                    />
                  )}
                  <div className="max-w-[78%] space-y-1">
                    <div
                      className={`px-4 py-3 rounded-2xl font-body-md text-body-md shadow-sm ${
                        msg.fromMe
                          ? 'rounded-br-sm bg-primary-container text-on-primary-container'
                          : 'rounded-bl-sm bg-surface-container-low text-on-surface border border-outline-variant/30'
                      }`}
                    >
                      {msg.content}
                    </div>
                    <div
                      className={`flex items-center gap-1 font-label-sm text-[10px] text-outline ${
                        msg.fromMe ? 'justify-end pr-1' : 'pl-1'
                      }`}
                    >
                      <span>{msg.time}</span>
                      {msg.fromMe &&
                        (msg.deliveryState === 'DELIVERED_P2P' ||
                          msg.deliveryState === 'DELIVERED_CLOUD') && (
                          <span className="material-symbols-outlined text-[13px] text-primary-container dark:text-secondary">
                            done_all
                          </span>
                        )}
                    </div>
                  </div>
                </div>
              ))
            )}

            {typingByPartner[partner.userId] && (
              <div className="inline-flex items-center gap-2 px-3.5 py-1.5 rounded-full bg-surface-container-low text-secondary font-label-sm text-label-sm">
                <span className="w-1.5 h-1.5 rounded-full bg-secondary animate-ping" />
                <span>{partner.displayName} đang nhập tin nhắn...</span>
              </div>
            )}
            <div ref={chatEndRef} />
          </div>

          <form
            onSubmit={handleSendChat}
            className="p-4 bg-surface-container-lowest border-t border-outline-variant/35"
          >
            <div className="flex items-center gap-2 bg-surface-container-low rounded-full px-3 py-1.5 border border-outline-variant/40">
              <input
                value={chatInput}
                onChange={(e) => handleChatInputChange(e.target.value)}
                placeholder={`Nhắn tin trực tiếp tới ${partner.displayName}...`}
                className="flex-1 bg-transparent px-2 py-2 font-body-md text-body-md text-on-surface placeholder:text-outline focus:outline-none"
              />
              <button
                type="submit"
                className="h-10 px-5 rounded-full bg-primary-container hover:bg-primary text-on-primary-container font-label-md text-label-md flex items-center gap-1.5 shadow-md transition-all"
              >
                <span>Gửi</span>
                <span className="material-symbols-outlined text-[17px]">send</span>
              </button>
            </div>
          </form>
        </section>
      ) : (
        /* ===================================================================
           3. MAIN 12-COLUMN GRID: RADAR STAGE (8 COLS) + FILTER CONSOLE (4 COLS)
           =================================================================== */
        <div className="grid grid-cols-1 lg:grid-cols-12 gap-6 items-start">
          {/* LEFT / CENTER COLUMN: RADAR HUB & STATE STAGE */}
          <div className="lg:col-span-8">
            <div className="relative overflow-hidden bg-surface-container-lowest rounded-3xl p-6 sm:p-10 shadow-editorial-card border border-outline-variant/40 flex flex-col items-center justify-center min-h-[520px]">
              {/* Ambient Glows */}
              <div className="absolute -top-20 -left-20 w-80 h-80 rounded-full bg-secondary-container/15 blur-3xl pointer-events-none" />
              <div className="absolute -bottom-24 -right-16 w-96 h-96 rounded-full bg-primary-container/15 blur-3xl pointer-events-none" />

              {/* =============================================================
                  STATE A: PROPOSED (10s Mutual Confirmation Spotlight)
                  ============================================================= */}
              {userState === 'PROPOSED' && activeSession && partner ? (
                <div className="relative z-10 w-full max-w-md text-center animate-fade-up">
                  <div className="flex items-center justify-between gap-2 mb-3">
                    <span className="px-3.5 py-1 rounded-full bg-secondary-container/20 text-secondary font-label-md text-label-md font-bold">
                      ♥ {activeSession.compatibilityPercent}% Tương Hợp
                    </span>
                    <span className="px-3.5 py-1 rounded-full bg-tertiary-container/15 text-tertiary-container dark:text-secondary font-mono font-label-md text-label-md">
                      ⏱ Còn {liveProposalCountdownSec}s
                    </span>
                  </div>

                  <div className="w-full h-2 rounded-full bg-surface-container-high overflow-hidden mb-6">
                    <div
                      className="h-full bg-gradient-to-r from-primary-container to-secondary-container transition-all duration-500"
                      style={{
                        width: `${Math.min(
                          100,
                          Math.round((liveProposalCountdownSec * 100) / 10)
                        )}%`,
                      }}
                    />
                  </div>

                  <div className="inline-block p-1.5 rounded-full bg-gradient-to-tr from-primary-container via-secondary-container to-tertiary-container shadow-lg mb-3">
                    <AvatarFrame
                      avatarUrl={partner.avatarUrl}
                      displayName={partner.displayName}
                      size={104}
                      blurPx={blindModeEnabled ? 8 : 0}
                    />
                  </div>

                  <h2 className="font-serif text-headline-lg-mobile text-on-surface">
                    {partner.displayName}, {partner.age}
                  </h2>
                  <p className="font-label-md text-label-md text-primary-container dark:text-primary mt-0.5 mb-4">
                    🎯 {partner.relationshipGoalLabelVi}
                  </p>

                  <div className="p-4 rounded-2xl bg-surface-container-low border border-outline-variant/40 text-left mb-6">
                    <div className="font-label-sm text-label-sm uppercase tracking-wider text-secondary mb-1.5">
                      Điểm chung nổi bật giữa hai bạn
                    </div>
                    <ul className="space-y-1 pl-4 list-disc font-body-sm text-body-sm text-on-surface">
                      {(activeSession.commonReasons || []).slice(0, 3).map((r, idx) => (
                        <li key={idx}>{r.labelVi}</li>
                      ))}
                    </ul>
                  </div>

                  {activeSession.myAccepted ? (
                    <div className="p-3.5 rounded-full bg-emerald-500/15 text-emerald-700 dark:text-emerald-300 font-label-md text-label-md border border-emerald-500/30">
                      ✓ Đã xác nhận! Đang chờ {partner.displayName} đồng ý ({liveProposalCountdownSec}
                      s)...
                    </div>
                  ) : (
                    <div className="flex gap-3">
                      <button
                        type="button"
                        disabled={declineMutation.isPending}
                        onClick={() => declineMutation.mutate(activeSession.sessionId)}
                        className="flex-1 min-h-[48px] rounded-full bg-surface-container-low hover:bg-error-container/60 text-on-surface hover:text-error font-label-md text-label-md border border-outline-variant/50 transition-all"
                      >
                        ✕ Từ Chối
                      </button>
                      <button
                        type="button"
                        disabled={acceptMutation.isPending}
                        onClick={() => acceptMutation.mutate(activeSession.sessionId)}
                        className="flex-[1.3] min-h-[48px] rounded-full bg-gradient-to-r from-primary-container to-secondary-container text-white font-label-md text-label-md shadow-lg transition-all"
                      >
                        ✓ Chấp Nhận Kết Nối
                      </button>
                    </div>
                  )}
                </div>
              ) : userState === 'ENDED' ? (
                /* =============================================================
                   STATE B: ENDED SUMMARY
                   ============================================================= */
                <div className="relative z-10 max-w-md text-center animate-fade-up">
                  <div className="w-16 h-16 mx-auto mb-4 rounded-full bg-primary-container/15 text-primary-container dark:text-secondary flex items-center justify-center">
                    <span className="material-symbols-outlined text-[32px] icon-filled">
                      {activeSession?.mutualMatchCreated ? 'celebration' : 'waving_hand'}
                    </span>
                  </div>

                  <h2 className="font-serif text-headline-lg-mobile text-on-surface mb-2">
                    {activeSession?.mutualMatchCreated
                      ? `Bạn và ${partner?.displayName || 'đối phương'} đã kết bạn thành công!`
                      : 'Phiên Ghép Nối Đã Khép Lại'}
                  </h2>

                  <p className="font-body-md text-body-md text-on-surface-variant mb-6">
                    {activeSession?.mutualMatchCreated
                      ? 'Cả hai bên đã chọn Tiếp tục kết bạn. Hồ sơ đối phương đã có mặt trong mục Tin Nhắn.'
                      : activeSession?.endReason === 'PARTNER_DISCONNECTED'
                      ? 'Đối phương bị gián đoạn kết nối mạng nên phiên trò chuyện đã được đóng an toàn.'
                      : 'Cảm ơn bạn đã chia sẻ cuộc trò chuyện chân thành. Bạn có thể quét kết nối mới bất kỳ lúc nào.'}
                  </p>

                  <div className="flex flex-wrap justify-center gap-3">
                    {activeSession?.mutualMatchCreated && (
                      <button
                        type="button"
                        onClick={() => navigate('/messages')}
                        className="min-h-[48px] px-6 py-3 rounded-full bg-primary-container text-on-primary-container font-label-md text-label-md shadow-md flex items-center gap-2"
                      >
                        <span className="material-symbols-outlined text-[18px]">chat_bubble</span>
                        <span>Mở Hộp Thư Ngay</span>
                      </button>
                    )}
                    <button
                      type="button"
                      disabled={joinMutation.isPending}
                      onClick={() => joinMutation.mutate()}
                      className="min-h-[48px] px-6 py-3 rounded-full bg-surface-container-low hover:bg-surface-container-high text-on-surface font-label-md text-label-md border border-outline-variant/50"
                    >
                      ⚡ Quét Kết Nối Mới
                    </button>
                  </div>
                </div>
              ) : (
                /* =============================================================
                   STATE C: IDLE / TIMEOUT / QUEUED INTERACTIVE RADAR HUB
                   ============================================================= */
                <>
                  {/* Concentric Radar Visual Waves (Stitch 06 & 10_MOBILE) */}
                  <div className="relative w-72 h-72 sm:w-[352px] sm:h-[352px] flex items-center justify-center my-2">
                    <div className="absolute inset-0 rounded-full bg-surface-container-low/75 border border-outline-variant/35" />
                    <div
                      className={`absolute w-full h-full rounded-full bg-primary-container/15 ${
                        userState === 'QUEUED' ? 'animate-ping' : 'animate-pulse'
                      }`}
                      style={{ animationDuration: '3.2s' }}
                    />
                    <div className="absolute w-4/5 h-4/5 rounded-full border border-outline-variant/35 bg-surface-container/40" />
                    <div className="absolute w-3/5 h-3/5 rounded-full border border-outline-variant/40 bg-surface-container-high/45" />
                    <div className="absolute w-2/5 h-2/5 rounded-full bg-surface-container-highest/50" />

                    {/* Rotating Scanner Beam */}
                    <div
                      className="absolute inset-0 rounded-full radar-sweep-beam animate-spin pointer-events-none"
                      style={{ animationDuration: userState === 'QUEUED' ? '2.8s' : '6s' }}
                    />

                    {/* Orbiting Live Peer Nodes (Real UDP Presence) */}
                    {liveOnlinePeers[0] && (
                      <div className="absolute top-8 left-6 sm:left-10 z-20 flex items-center gap-1.5 bg-surface-container-lowest/95 backdrop-blur-md px-3 py-1 rounded-full shadow-md border border-outline-variant/40 animate-float-slow">
                        <span className="w-2 h-2 rounded-full bg-emerald-500" />
                        <span className="font-label-sm text-[11px] text-on-surface">
                          {liveOnlinePeers[0].username} • LAN
                        </span>
                      </div>
                    )}
                    {liveOnlinePeers[1] && (
                      <div
                        className="absolute bottom-10 right-6 sm:right-10 z-20 flex items-center gap-1.5 bg-surface-container-lowest/95 backdrop-blur-md px-3 py-1 rounded-full shadow-md border border-outline-variant/40 animate-float-slow"
                        style={{ animationDelay: '1.2s' }}
                      >
                        <span className="w-2 h-2 rounded-full bg-secondary-container" />
                        <span className="font-label-sm text-[11px] text-on-surface">
                          {liveOnlinePeers[1].username} • P2P
                        </span>
                      </div>
                    )}
                    {blindModeEnabled && (
                      <div className="absolute top-12 right-6 sm:right-10 z-20 flex items-center gap-1.5 bg-surface-container-lowest/95 backdrop-blur-md px-2.5 py-1 rounded-full shadow-sm border border-outline-variant/40">
                        <span className="w-2 h-2 rounded-full bg-primary-container" />
                        <span className="font-label-sm text-[10.5px] text-on-surface">
                          Blind Match
                        </span>
                      </div>
                    )}

                    {/* Central Radar Transmitter Core */}
                    <div className="relative z-10 w-24 h-24 sm:w-28 sm:h-28 rounded-full bg-gradient-to-tr from-primary to-secondary-container p-1 shadow-xl flex items-center justify-center">
                      <div className="w-full h-full rounded-full bg-surface-container-lowest flex flex-col items-center justify-center p-2 text-center">
                        <span className="material-symbols-outlined text-[28px] text-primary-container dark:text-secondary icon-filled">
                          {userState === 'QUEUED' ? 'radar' : 'sensors'}
                        </span>
                        <span className="font-label-sm text-[10px] uppercase tracking-wider text-primary-container dark:text-primary font-bold mt-0.5">
                          {userState === 'QUEUED'
                            ? formatSecondsMMSS(liveWaitSec)
                            : 'SẴN SÀNG'}
                        </span>
                      </div>
                    </div>
                  </div>

                  {/* Dynamic Status Copy */}
                  <div className="text-center z-10 max-w-md mt-3 mb-6">
                    <h2 className="font-headline-md text-headline-sm sm:text-headline-md text-on-surface">
                      {userState === 'QUEUED'
                        ? 'Đang dò tìm tần số tương đồng trực tuyến...'
                        : userState === 'TIMEOUT'
                        ? 'Chưa có ứng viên phù hợp trực tuyến lúc này'
                        : 'Quét các tần số tương đồng quanh bạn'}
                    </h2>
                    <p className="font-body-md text-body-md text-on-surface-variant mt-1">
                      {userState === 'QUEUED'
                        ? `Thời gian chờ tích lũy ${formatSecondsMMSS(
                            liveWaitSec
                          )} / ${formatSecondsMMSS(
                            maxWaitSec
                          )} • Ngưỡng θ(t) hiện tại: ${thresholdPct}%.`
                        : userState === 'TIMEOUT'
                        ? 'Đã hết 2 phút chờ mà chưa có người khớp đồng thời bộ lọc cứng hai chiều. Bạn có thể bật thông báo tự động hoặc thử lại.'
                        : 'Nếu một đề xuất không được đối phương xác nhận, hệ thống vẫn bảo toàn thời gian chờ tích lũy của bạn.'}
                    </p>

                    {userState === 'QUEUED' && (
                      <div className="w-full max-w-xs mx-auto mt-3">
                        <div className="w-full h-2 rounded-full bg-surface-container-high overflow-hidden">
                          <div
                            className="h-full bg-primary-container transition-all duration-500"
                            style={{
                              width: `${Math.min(
                                100,
                                Math.round((liveWaitSec * 100) / maxWaitSec)
                              )}%`,
                            }}
                          />
                        </div>
                      </div>
                    )}
                  </div>

                  {/* Primary Action Trigger */}
                  <div className="relative z-10 w-full max-w-md flex flex-col items-center gap-3">
                    {userState === 'QUEUED' ? (
                      <button
                        type="button"
                        disabled={leaveMutation.isPending}
                        onClick={() => leaveMutation.mutate()}
                        className="w-full min-h-[52px] py-3.5 px-6 rounded-full bg-error-container hover:bg-error text-on-error-container hover:text-on-error font-label-lg text-label-lg flex items-center justify-center gap-2 shadow-md transition-all"
                      >
                        <span className="material-symbols-outlined text-[20px]">close</span>
                        <span>Huỷ Dò Tìm Hàng Đợi</span>
                      </button>
                    ) : (
                      <>
                        <button
                          type="button"
                          disabled={joinMutation.isPending}
                          onClick={() => joinMutation.mutate()}
                          className="w-full min-h-[54px] py-4 px-7 rounded-full bg-gradient-to-r from-primary-container via-primary to-secondary-container text-white font-label-lg text-base font-bold shadow-lg hover:shadow-xl flex items-center justify-center gap-2.5 transition-all active:scale-[0.99] group"
                        >
                          <span className="material-symbols-outlined text-[23px] icon-filled">
                            bolt
                          </span>
                          <span>
                            {joinMutation.isPending
                              ? 'Đang vào hàng đợi...'
                              : 'Bắt Đầu Ghép Nối Ngay'}
                          </span>
                          <span className="material-symbols-outlined text-[20px] group-hover:translate-x-1 transition-transform">
                            arrow_forward
                          </span>
                        </button>

                        <button
                          type="button"
                          disabled={notifyOptInMutation.isPending}
                          onClick={() =>
                            notifyOptInMutation.mutate(!status?.notifyWhenAvailableOptIn)
                          }
                          className="min-h-[42px] px-4 py-2 rounded-full bg-surface-container-low hover:bg-surface-container-high border border-outline-variant/40 font-label-sm text-label-sm text-on-surface-variant hover:text-on-surface flex items-center gap-1.5 transition-colors"
                        >
                          <span className="material-symbols-outlined text-[17px] text-secondary">
                            {status?.notifyWhenAvailableOptIn
                              ? 'notifications_active'
                              : 'notifications'}
                          </span>
                          <span>
                            {status?.notifyWhenAvailableOptIn
                              ? 'Đang bật báo khi có người phù hợp online'
                              : 'Báo cho tôi khi có người phù hợp online'}
                          </span>
                        </button>
                      </>
                    )}
                  </div>
                </>
              )}
            </div>
          </div>

          {/* RIGHT COLUMN: MATCHING FILTER CONSOLE & BLIND MATCH POD (4 COLS) */}
          <div className="lg:col-span-4 flex flex-col gap-5">
            <div className="bg-surface-container-lowest p-6 sm:p-7 rounded-3xl shadow-editorial-card border border-outline-variant/40">
              <button
                type="button"
                onClick={() => setMobileFilterOpen((v) => !v)}
                className="w-full flex items-center justify-between text-left lg:cursor-default"
              >
                <div className="flex items-center gap-2.5">
                  <div className="w-8 h-8 rounded-full bg-surface-container-high flex items-center justify-center text-secondary">
                    <span className="material-symbols-outlined text-[18px]">tune</span>
                  </div>
                  <h3 className="font-headline-sm text-headline-sm text-on-surface">
                    Bộ Lọc Tương Thích 2 Chiều
                  </h3>
                </div>
                <span
                  className={`lg:hidden material-symbols-outlined text-outline transition-transform ${
                    mobileFilterOpen ? 'rotate-180' : ''
                  }`}
                >
                  expand_more
                </span>
              </button>

              <div
                className={`${
                  mobileFilterOpen ? 'block' : 'hidden lg:block'
                } mt-5 pt-4 border-t border-outline-variant/30 space-y-5`}
              >
                {/* Preferred Gender */}
                <div>
                  <span className="font-label-md text-label-md text-on-surface block mb-2">
                    Muốn kết nối với
                  </span>
                  <div className="grid grid-cols-3 gap-2">
                    {(
                      [
                        { code: 'ALL', label: 'Tất cả' },
                        { code: 'FEMALE', label: 'Nữ' },
                        { code: 'MALE', label: 'Nam' },
                      ] as { code: Gender; label: string }[]
                    ).map((g) => (
                      <button
                        key={g.code}
                        type="button"
                        onClick={() => setPrefGender(g.code)}
                        className={`py-2 px-2 rounded-xl font-label-sm text-label-sm transition-all ${
                          prefGender === g.code
                            ? 'bg-primary-container text-on-primary-container shadow-sm'
                            : 'bg-surface-container-low text-on-surface hover:bg-surface-container-high'
                        }`}
                      >
                        {g.label}
                      </button>
                    ))}
                  </div>
                </div>

                {/* Age Range */}
                <div>
                  <div className="flex justify-between items-center mb-2">
                    <span className="font-label-md text-label-md text-on-surface">
                      Độ tuổi mong muốn
                    </span>
                    <span className="px-2.5 py-0.5 rounded-full bg-primary-container/15 text-primary-container dark:text-secondary font-label-sm text-label-sm">
                      {prefMinAge} – {prefMaxAge} tuổi
                    </span>
                  </div>
                  <div className="grid grid-cols-2 gap-2.5">
                    <div>
                      <label className="font-label-sm text-[10.5px] text-outline block mb-1">
                        Từ tuổi
                      </label>
                      <input
                        type="number"
                        min={18}
                        max={99}
                        value={prefMinAge}
                        onChange={(e) => setPrefMinAge(Number(e.target.value) || 18)}
                        className="w-full px-3 py-2 rounded-xl bg-surface-container-low border border-outline-variant/50 font-body-sm text-body-sm text-on-surface"
                      />
                    </div>
                    <div>
                      <label className="font-label-sm text-[10.5px] text-outline block mb-1">
                        Đến tuổi
                      </label>
                      <input
                        type="number"
                        min={18}
                        max={99}
                        value={prefMaxAge}
                        onChange={(e) => setPrefMaxAge(Number(e.target.value) || 35)}
                        className="w-full px-3 py-2 rounded-xl bg-surface-container-low border border-outline-variant/50 font-body-sm text-body-sm text-on-surface"
                      />
                    </div>
                  </div>
                </div>

                {/* Relationship Intent */}
                <div>
                  <span className="font-label-md text-label-md text-on-surface block mb-2">
                    Mục tiêu kết nối
                  </span>
                  <div className="space-y-2">
                    {GOAL_OPTIONS.map((item) => {
                      const active = prefGoal === item.code;
                      return (
                        <button
                          key={item.code}
                          type="button"
                          onClick={() => setPrefGoal(item.code)}
                          className={`w-full p-3 rounded-2xl text-left flex items-center gap-3 border transition-all ${
                            active
                              ? 'bg-primary-container/12 border-primary-container text-on-surface'
                              : 'bg-surface-container-low border-transparent hover:bg-surface-container'
                          }`}
                        >
                          <span
                            className={`material-symbols-outlined text-[19px] ${
                              active
                                ? 'text-primary-container dark:text-secondary icon-filled'
                                : 'text-outline'
                            }`}
                          >
                            {item.icon}
                          </span>
                          <div className="min-w-0">
                            <div className="font-label-md text-label-md text-on-surface">
                              {item.label}
                            </div>
                            <div className="font-body-sm text-[11px] text-on-surface-variant truncate">
                              {item.desc}
                            </div>
                          </div>
                        </button>
                      );
                    })}
                  </div>
                </div>

                <button
                  type="button"
                  disabled={savePrefsMutation.isPending || !extProfileQuery.data}
                  onClick={() => savePrefsMutation.mutate()}
                  className="w-full min-h-[44px] py-2.5 px-4 rounded-full bg-primary-container hover:bg-primary text-on-primary-container font-label-md text-label-md shadow-sm transition-all disabled:opacity-60"
                >
                  {savePrefsMutation.isPending ? 'Đang lưu...' : 'Áp Dụng Bộ Lọc Tương Thích'}
                </button>

                {filterSavedMsg && (
                  <p className="font-label-sm text-label-sm text-emerald-600 dark:text-emerald-400 text-center">
                    ✓ {filterSavedMsg}
                  </p>
                )}

                {/* Blind Match Mode Toggle (Stitch 06_DESKTOP) */}
                <div className="p-4 rounded-2xl bg-secondary-fixed/40 dark:bg-surface-container-high border border-secondary/25">
                  <div className="flex items-center justify-between mb-1.5">
                    <div className="flex items-center gap-1.5">
                      <span className="material-symbols-outlined text-[19px] text-secondary">
                        auto_awesome
                      </span>
                      <span className="font-label-md text-label-md text-on-surface font-bold">
                        Cơ Chế Blind Match
                      </span>
                    </div>
                    <input
                      type="checkbox"
                      checked={blindModeEnabled}
                      onChange={(e) => setBlindModeEnabled(e.target.checked)}
                      className="w-4 h-4 accent-primary-container cursor-pointer"
                    />
                  </div>
                  <p className="font-body-sm text-body-sm text-on-surface-variant leading-relaxed">
                    Ảnh đại diện làm mờ nghệ thuật ban đầu. Cứ mỗi 5 tin nhắn P2P trao đổi, độ nét
                    tăng thêm 25% cho đến khi hai bạn nhìn thấy nhau trọn vẹn.
                  </p>
                </div>
              </div>
            </div>

            {/* Safety Notice Pod */}
            <div className="p-5 rounded-3xl bg-surface-container-lowest border border-outline-variant/35 flex items-center gap-3.5 shadow-sm">
              <div className="w-10 h-10 rounded-full bg-surface-container flex items-center justify-center text-primary-container dark:text-primary shrink-0">
                <span className="material-symbols-outlined text-[20px]">security</span>
              </div>
              <div>
                <h4 className="font-label-md text-label-md text-on-surface">
                  Không gian ẩn danh an toàn
                </h4>
                <p className="font-body-sm text-[12px] text-on-surface-variant">
                  Chỉ lưu vào danh sách bạn bè khi cả hai cùng chọn “Tiếp tục kết bạn”.
                </p>
              </div>
            </div>
          </div>
        </div>
      )}
    </div>
  );
};
