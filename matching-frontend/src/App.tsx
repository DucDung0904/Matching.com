import React, { useEffect, useMemo, useRef, useState } from 'react';
import {
  Routes,
  Route,
  Navigate,
  NavLink,
  useNavigate,
  useLocation,
} from 'react-router-dom';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useAuthStore } from './features/auth/authStore';
import { useP2PStore } from './features/chat/p2pStore';
import { AuthPage } from './features/auth/AuthPage';
import { TodayPicksPage } from './features/recommendations/TodayPicksPage';
import { LiveConnectPage } from './features/connect/LiveConnectPage';
import { DiscoverPage } from './features/discover/DiscoverPage';
import { MessagesPage } from './features/chat/MessagesPage';
import { ProfilePage } from './features/profile/ProfilePage';
import { MatchModal } from './features/matches/MatchModal';
import { getMyMatchesApi } from './features/matches/matchesApi';
import { getMyProfileApi } from './features/profile/profileApi';
import { createStompClient } from './shared/api/stompClient';
import { PeerAgentClient } from './shared/api/peerAgentClient';
import { registerUnauthorizedHandler } from './shared/api/httpClient';
import {
  resolveAgentWsCandidatesForUser,
  shouldAutoConnectPeerAgent,
} from './shared/config/env';
import {
  ackChatWatermarksApi,
  listChatConversationsApi,
  pullChatOfflineSyncApi,
} from './features/chat/chatHistoryApi';
import { MatchDto } from './shared/api/types';
import { AvatarFrame } from './shared/ui/AvatarFrame';
import { MatchingLogo } from './shared/ui/MatchingLogo';
import { useThemeStore, ThemeMode } from './shared/theme/themeStore';

export default function App() {
  const navigate = useNavigate();
  const location = useLocation();
  const queryClient = useQueryClient();

  const user = useAuthStore((s) => s.user);
  const clearSession = useAuthStore((s) => s.clearSession);
  const updateLocalProfile = useAuthStore((s) => s.updateLocalProfile);

  const stompConnected = useP2PStore((s) => s.stompConnected);
  const agentConnected = useP2PStore((s) => s.agentConnected);
  const unreadByPartner = useP2PStore((s) => s.unreadByPartner);
  const setStompConnected = useP2PStore((s) => s.setStompConnected);
  const setStompClient = useP2PStore((s) => s.setStompClient);
  const setAgentConnected = useP2PStore((s) => s.setAgentConnected);
  const setAgentClient = useP2PStore((s) => s.setAgentClient);
  const upsertPeerPresence = useP2PStore((s) => s.upsertPeerPresence);
  const hydrateConversationSummaries = useP2PStore((s) => s.hydrateConversationSummaries);
  const removePartnerChatState = useP2PStore((s) => s.removePartnerChatState);
  const handleIncomingAgentEvent = useP2PStore((s) => s.handleIncomingAgentEvent);
  const handleIncomingServerChatEvent = useP2PStore((s) => s.handleIncomingServerChatEvent);
  const resetP2PState = useP2PStore((s) => s.resetP2PState);
  const cloudSyncCursorRef = useRef<number>(0);

  const themeMode = useThemeStore((s) => s.mode);
  const isDarkResolved = useThemeStore((s) => s.isDarkResolved);
  const setThemeMode = useThemeStore((s) => s.setMode);
  const cycleThemeMode = useThemeStore((s) => s.cycleMode);
  const syncViewportTheme = useThemeStore((s) => s.syncViewportTheme);

  const [matchPopup, setMatchPopup] = useState<MatchDto | null>(null);
  const [openMenu, setOpenMenu] = useState<'notifications' | 'settings' | null>(null);
  const [agentReconnectNonce, setAgentReconnectNonce] = useState(0);
  const [agentWsOverrideInput, setAgentWsOverrideInput] = useState(
    () => (typeof sessionStorage !== 'undefined' ? sessionStorage.getItem('MATCHING_AGENT_WS_URL') || '' : '')
  );
  const desktopMenuRef = useRef<HTMLDivElement | null>(null);
  const mobileMenuRef = useRef<HTMLDivElement | null>(null);

  useEffect(() => {
    syncViewportTheme();
    const onResize = () => syncViewportTheme();
    window.addEventListener('resize', onResize);
    return () => window.removeEventListener('resize', onResize);
  }, [syncViewportTheme]);

  useEffect(() => {
    setOpenMenu(null);
  }, [location.pathname]);

  useEffect(() => {
    if (!openMenu) return;
    const onPointerDown = (e: MouseEvent) => {
      const target = e.target as Node;
      const insideDesktop = desktopMenuRef.current?.contains(target) ?? false;
      const insideMobile = mobileMenuRef.current?.contains(target) ?? false;
      if (!insideDesktop && !insideMobile) {
        setOpenMenu(null);
      }
    };
    window.addEventListener('mousedown', onPointerDown);
    return () => window.removeEventListener('mousedown', onPointerDown);
  }, [openMenu]);

  useEffect(() => {
    registerUnauthorizedHandler(() => {
      clearSession();
      resetP2PState();
      queryClient.clear();
      navigate('/login', { replace: true });
    });
  }, [clearSession, resetP2PState, queryClient, navigate]);

  useEffect(() => {
    if (!user?.userId) return;
    let cancelled = false;
    getMyProfileApi()
      .then((fresh) => {
        if (cancelled) return;
        const current = useAuthStore.getState().user?.profile;
        if (
          !current ||
          fresh.avatarUrl !== current.avatarUrl ||
          fresh.displayName !== current.displayName
        ) {
          updateLocalProfile(fresh);
        }
      })
      .catch(() => {});
    return () => {
      cancelled = true;
    };
  }, [user?.userId, updateLocalProfile]);

  useEffect(() => {
    if (!user) return;
    cloudSyncCursorRef.current = 0;

    listChatConversationsApi()
      .then((summaries) => hydrateConversationSummaries(summaries))
      .catch(() => {});

    const runCloudOfflineCatchUp = async () => {
      // Khi đang ở chế độ Internet/Cloud không có Peer Agent cục bộ, kéo bù các tin nhắn bị lỡ sau khi kết nối/kết nối lại STOMP
      if (useP2PStore.getState().agentConnected) return;
      try {
        const res = await pullChatOfflineSyncApi(cloudSyncCursorRef.current, 100);
        if (res.nextSinceId && res.nextSinceId > cloudSyncCursorRef.current) {
          cloudSyncCursorRef.current = res.nextSinceId;
        }
        if (res.messages && res.messages.length > 0) {
          handleIncomingServerChatEvent(
            { eventType: 'CHAT_MESSAGES_RELAY', messages: res.messages },
            user.userId
          );
          // ACK delivered cho từng hội thoại đã kéo bù
          const maxByConv = new Map<number, number>();
          for (const m of res.messages) {
            if (m.senderId !== user.userId && m.conversationId > 0 && m.id > 0) {
              maxByConv.set(m.conversationId, Math.max(maxByConv.get(m.conversationId) || 0, m.id));
            }
          }
          for (const [convId, maxId] of maxByConv.entries()) {
            ackChatWatermarksApi({ conversationId: convId, deliveredMessageId: maxId }).catch(() => {});
          }
        }
        if (res.expiredNotifications && res.expiredNotifications.length > 0) {
          handleIncomingServerChatEvent(
            { eventType: 'OFFLINE_MESSAGES_EXPIRED', notices: res.expiredNotifications },
            user.userId
          );
        }
      } catch {
        // Bỏ qua nếu app.chat.sync.enabled=false hoặc mạng tạm gián đoạn
      }
    };

    const stomp = createStompClient({
      userId: user.userId,
      authToken: user.token,
      onStatusChange: setStompConnected,
      onConnected: () => {
        runCloudOfflineCatchUp();
      },
      onMatchEvent: (newMatch) => {
        setMatchPopup(newMatch);
        queryClient.invalidateQueries({ queryKey: ['my-matches'] });
        queryClient.invalidateQueries({ queryKey: ['discovery-suggestions'] });
        queryClient.invalidateQueries({ queryKey: ['daily-recommendations'] });
      },
      onPeerUpdate: (peerNode) => {
        upsertPeerPresence(peerNode);
        queryClient.invalidateQueries({ queryKey: ['my-matches'] });
        queryClient.invalidateQueries({ queryKey: ['discovery-suggestions'] });
      },
      onConnectEvent: (evt) => {
        if (evt.statusSnapshot) {
          queryClient.setQueryData(['connect-status'], evt.statusSnapshot);
          if (
            evt.statusSnapshot.activeSession?.mutualMatchCreated &&
            evt.statusSnapshot.activeSession?.createdMatch
          ) {
            setMatchPopup(evt.statusSnapshot.activeSession.createdMatch);
            queryClient.invalidateQueries({ queryKey: ['my-matches'] });
          }
        } else {
          queryClient.invalidateQueries({ queryKey: ['connect-status'] });
        }
      },
      onQueueStatsUpdate: () => {
        queryClient.invalidateQueries({ queryKey: ['connect-status'] });
      },
      onChatEvent: (evt) => {
        const evtType = String(evt.eventType || '');
        if (evtType === 'UNMATCHED') {
          const pid = Number(evt.partnerUserId || 0);
          if (pid > 0) {
            removePartnerChatState(pid);
          }
          queryClient.invalidateQueries({ queryKey: ['my-matches'] });
          queryClient.invalidateQueries({ queryKey: ['daily-recommendations'] });
        } else {
          handleIncomingServerChatEvent(evt, user.userId);
        }
      },
    });
    setStompClient(stomp);

    let agent: PeerAgentClient | null = null;
    if (shouldAutoConnectPeerAgent()) {
      const agentWsUrls = resolveAgentWsCandidatesForUser(user.userId);
      agent = new PeerAgentClient({
        wsUrls: agentWsUrls,
        userId: user.userId,
        username: user.username,
        authToken: user.token,
        onStatusChange: setAgentConnected,
        onEvent: (evt) => handleIncomingAgentEvent(evt, user.userId),
      });
      agent.connect();
      setAgentClient(agent);
    } else {
      setAgentConnected(false);
      setAgentClient(null);
    }

    return () => {
      stomp.deactivate();
      setStompClient(null);
      if (agent) {
        agent.disconnect();
      }
      setAgentClient(null);
    };
  }, [
    user,
    agentReconnectNonce,
    setStompConnected,
    setStompClient,
    setAgentConnected,
    setAgentClient,
    upsertPeerPresence,
    hydrateConversationSummaries,
    removePartnerChatState,
    handleIncomingAgentEvent,
    handleIncomingServerChatEvent,
    queryClient,
  ]);

  const matchesQuery = useQuery({
    queryKey: ['my-matches'],
    queryFn: getMyMatchesApi,
    enabled: Boolean(user),
  });

  const totalUnreadCount = useMemo(
    () => Object.values(unreadByPartner).reduce((sum, count) => sum + count, 0),
    [unreadByPartner]
  );

  const handleLogout = () => {
    setOpenMenu(null);
    clearSession();
    resetP2PState();
    queryClient.clear();
    navigate('/login', { replace: true });
  };

  const handleSaveAgentWsOverride = (e: React.FormEvent) => {
    e.preventDefault();
    const trimmed = agentWsOverrideInput.trim();
    if (trimmed) {
      sessionStorage.setItem('MATCHING_AGENT_WS_URL', trimmed);
    } else {
      sessionStorage.removeItem('MATCHING_AGENT_WS_URL');
    }
    setAgentReconnectNonce((n) => n + 1);
    setOpenMenu(null);
  };

  if (!user) {
    return (
      <Routes>
        <Route path="/login" element={<AuthPage mode="login" />} />
        <Route path="/register" element={<AuthPage mode="register" />} />
        <Route path="*" element={<Navigate to="/login" replace />} />
      </Routes>
    );
  }

  const displayName = user.profile?.displayName || user.username;
  const recentMatches = (matchesQuery.data || []).slice(0, 4);
  const isMessagesRoute = location.pathname.startsWith('/messages');

  const themeIcon =
    themeMode === 'auto'
      ? 'hdr_auto'
      : isDarkResolved
      ? 'dark_mode'
      : 'light_mode';

  const renderPopovers = () => {
    if (!openMenu) return null;

    if (openMenu === 'notifications') {
      return (
        <div className="absolute right-0 top-14 w-80 sm:w-96 bg-surface-container-lowest rounded-3xl p-5 shadow-editorial-hover border border-outline-variant/50 z-50 animate-fade-up">
          <div className="flex items-center justify-between pb-3 mb-3 border-b border-outline-variant/30">
            <span className="font-headline-sm text-headline-sm text-on-surface">
              Hoạt Động & Tín Hiệu
            </span>
            <span className="px-2.5 py-0.5 rounded-full bg-surface-container-low font-label-sm text-label-sm text-primary-container dark:text-secondary">
              Trực tiếp
            </span>
          </div>

          <div className="space-y-2.5 mb-4">
            <div className="p-3 rounded-2xl bg-surface-container-low flex items-center justify-between">
              <div className="flex items-center gap-2.5">
                <span
                  className={`w-2.5 h-2.5 rounded-full ${
                    stompConnected ? 'bg-emerald-500 animate-pulse' : 'bg-amber-500'
                  }`}
                />
                <span className="font-label-md text-label-md text-on-surface">
                  Máy chủ Matching STOMP
                </span>
              </div>
              <span className="font-body-sm text-body-sm text-on-surface-variant">
                {stompConnected ? 'Đã kết nối' : 'Đang kết nối...'}
              </span>
            </div>

            <div className="p-3 rounded-2xl bg-surface-container-low flex items-center justify-between">
              <div className="flex items-center gap-2.5">
                <span
                  className={`w-2.5 h-2.5 rounded-full ${
                    agentConnected
                      ? 'bg-emerald-500 animate-pulse'
                      : stompConnected
                      ? 'bg-sky-500'
                      : 'bg-amber-500'
                  }`}
                />
                <span className="font-label-md text-label-md text-on-surface">
                  Chế độ truyền tin Hybrid
                </span>
              </div>
              <span className="font-body-sm text-body-sm text-on-surface-variant">
                {agentConnected
                  ? 'LAN P2P (TCP/UDP)'
                  : stompConnected
                  ? 'Cloud Relay (Internet)'
                  : 'Đang chờ kết nối'}
              </span>
            </div>
          </div>

          <div className="mb-2">
            <div className="flex items-center justify-between mb-2">
              <span className="font-label-sm text-label-sm uppercase tracking-wider text-outline">
                Tương hợp gần đây ({matchesQuery.data?.length || 0})
              </span>
              {totalUnreadCount > 0 && (
                <span className="font-label-sm text-label-sm text-primary-container dark:text-secondary">
                  {totalUnreadCount} tin nhắn mới
                </span>
              )}
            </div>

            {recentMatches.length === 0 ? (
              <p className="font-body-sm text-body-sm text-on-surface-variant py-3 text-center">
                Chưa có kết nối mới. Hãy xem 5 gợi ý hôm nay hoặc quét radar!
              </p>
            ) : (
              <div className="space-y-1.5 max-h-52 overflow-y-auto no-scrollbar">
                {recentMatches.map((m) => {
                  const unread = unreadByPartner[m.partnerProfile.userId] || 0;
                  return (
                    <button
                      key={m.matchId}
                      type="button"
                      onClick={() => {
                        setOpenMenu(null);
                        navigate(`/messages/${m.matchId}`);
                      }}
                      className="w-full p-2.5 rounded-2xl hover:bg-surface-container-low flex items-center gap-3 text-left transition-colors"
                    >
                      <AvatarFrame
                        avatarUrl={m.partnerProfile.avatarUrl}
                        displayName={m.partnerProfile.displayName}
                        size={40}
                      />
                      <div className="flex-1 min-w-0">
                        <div className="font-label-md text-label-md text-on-surface truncate">
                          {m.partnerProfile.displayName}, {m.partnerProfile.age}
                        </div>
                        <div className="font-body-sm text-body-sm text-on-surface-variant truncate">
                          {unread > 0
                            ? `${unread} tin nhắn mới đang chờ bạn`
                            : 'Nhấn để mở phòng trò chuyện P2P'}
                        </div>
                      </div>
                      {unread > 0 && (
                        <span className="w-5 h-5 rounded-full bg-primary-container text-on-primary-container font-label-sm text-[10px] flex items-center justify-center">
                          {unread}
                        </span>
                      )}
                    </button>
                  );
                })}
              </div>
            )}
          </div>
        </div>
      );
    }

    return (
      <div className="absolute right-0 top-14 w-80 sm:w-96 bg-surface-container-lowest rounded-3xl p-5 shadow-editorial-hover border border-outline-variant/50 z-50 animate-fade-up">
        <div className="flex items-center justify-between pb-3 mb-4 border-b border-outline-variant/30">
          <span className="font-headline-sm text-headline-sm text-on-surface">
            Giao Diện & Thiết Bị P2P
          </span>
          <span className="font-label-sm text-label-sm text-outline">#{user.userId}</span>
        </div>

        {/* Chế độ giao diện Stitch */}
        <div className="mb-4">
          <span className="font-label-sm text-label-sm uppercase tracking-wider text-outline block mb-2">
            Chế độ màu sắc (Stitch Dual Theme)
          </span>
          <div className="grid grid-cols-3 gap-1.5 bg-surface-container-low p-1 rounded-full">
            {(
              [
                { id: 'auto', label: 'Tự động', icon: 'hdr_auto' },
                { id: 'light', label: 'Sáng ấm', icon: 'light_mode' },
                { id: 'dark', label: 'Tối đêm', icon: 'dark_mode' },
              ] as { id: ThemeMode; label: string; icon: string }[]
            ).map((opt) => (
              <button
                key={opt.id}
                type="button"
                onClick={() => setThemeMode(opt.id)}
                className={`py-2 px-2 rounded-full font-label-sm text-label-sm flex items-center justify-center gap-1 transition-all ${
                  themeMode === opt.id
                    ? 'bg-primary-container text-on-primary-container shadow-sm'
                    : 'text-on-surface-variant hover:text-on-surface'
                }`}
              >
                <span className="material-symbols-outlined text-[15px]">{opt.icon}</span>
                <span>{opt.label}</span>
              </button>
            ))}
          </div>
          <p className="font-body-sm text-[11.5px] text-on-surface-variant mt-1.5">
            Chế độ Tự động hiển thị <b>Warm Cream</b> trên PC và <b>Nocturne Dark</b> trên Điện thoại đúng chuẩn Stitch.
          </p>
        </div>

        {/* Tùy chỉnh cầu nối WebSocket Peer Agent */}
        <form onSubmit={handleSaveAgentWsOverride} className="mb-4">
          <label className="font-label-sm text-label-sm uppercase tracking-wider text-outline block mb-1.5">
            Cầu nối Peer Agent (Tùy chọn)
          </label>
          <div className="flex gap-2">
            <input
              type="text"
              value={agentWsOverrideInput}
              onChange={(e) => setAgentWsOverrideInput(e.target.value)}
              placeholder="Mặc định tự chọn 9001 / 9002"
              className="flex-1 bg-surface-container-low border border-outline-variant/50 rounded-full px-3.5 py-2 font-body-sm text-body-sm text-on-surface placeholder:text-outline focus:outline-none focus:ring-2 focus:ring-primary-container/30"
            />
            <button
              type="submit"
              className="px-4 py-2 rounded-full bg-surface-container-high hover:bg-primary-container hover:text-on-primary-container font-label-sm text-label-sm text-on-surface transition-colors"
            >
              Lưu
            </button>
          </div>
        </form>

        <button
          type="button"
          onClick={handleLogout}
          className="w-full min-h-[44px] py-2.5 px-4 rounded-full bg-error-container/70 hover:bg-error-container text-on-error-container font-label-md text-label-md flex items-center justify-center gap-2 transition-colors"
        >
          <span className="material-symbols-outlined text-[18px]">logout</span>
          <span>Đăng xuất khỏi {user.username}</span>
        </button>
      </div>
    );
  };

  return (
    <div className="min-h-screen flex flex-col bg-surface text-on-surface relative">
      {/* =====================================================================
          1. DESKTOP FULL-WIDTH TOP NAVBAR (PC Web >= 768px)
          ===================================================================== */}
      <header className="hidden md:block fixed top-0 inset-x-0 z-40 w-full bg-surface-container-lowest/92 backdrop-blur-xl border-b border-outline-variant/35 shadow-editorial-float">
        <div className="w-full h-[76px] px-6 lg:px-10 2xl:px-14 flex items-center justify-between xl:grid xl:grid-cols-[1fr_auto_1fr] gap-4 lg:gap-8">
          <div className="flex items-center justify-start shrink-0">
            <NavLink to="/today" className="shrink-0">
              <MatchingLogo size="md" />
            </NavLink>
          </div>

          <nav className="flex items-center justify-center bg-surface-container-low/90 p-1.5 rounded-full gap-1.5 lg:gap-2.5 2xl:gap-3.5 border border-outline-variant/30">
            <NavLink
              to="/today"
              className={({ isActive }) =>
                `px-3.5 lg:px-4 xl:px-5 py-2.5 rounded-full font-label-md text-label-md transition-all flex items-center gap-2 whitespace-nowrap ${
                  isActive
                    ? 'bg-primary-container text-on-primary-container shadow-sm'
                    : 'text-on-surface-variant hover:bg-surface-container/70 hover:text-on-surface'
                }`
              }
            >
              <span className="material-symbols-outlined text-[18px]">auto_awesome</span>
              <span className="hidden xl:inline">Hôm Nay (5 Gợi Ý)</span>
              <span className="xl:hidden">Hôm Nay</span>
            </NavLink>

            <NavLink
              to="/connect"
              className={({ isActive }) =>
                `px-3.5 lg:px-4 xl:px-5 py-2.5 rounded-full font-label-md text-label-md transition-all flex items-center gap-2 whitespace-nowrap ${
                  isActive
                    ? 'bg-primary-container text-on-primary-container shadow-sm'
                    : 'text-on-surface-variant hover:bg-surface-container/70 hover:text-on-surface'
                }`
              }
            >
              <span className="material-symbols-outlined text-[18px]">radar</span>
              <span className="hidden xl:inline">Ghép Nối Ngẫu Nhiên</span>
              <span className="xl:hidden">Ghép Nối</span>
            </NavLink>

            <NavLink
              to="/discover"
              className={({ isActive }) =>
                `px-3.5 lg:px-4 xl:px-5 py-2.5 rounded-full font-label-md text-label-md transition-all flex items-center gap-2 whitespace-nowrap ${
                  isActive
                    ? 'bg-primary-container text-on-primary-container shadow-sm'
                    : 'text-on-surface-variant hover:bg-surface-container/70 hover:text-on-surface'
                }`
              }
            >
              <span className="material-symbols-outlined text-[18px]">explore</span>
              <span>Khám Phá</span>
            </NavLink>

            <NavLink
              to="/messages"
              className={({ isActive }) =>
                `px-3.5 lg:px-4 xl:px-5 py-2.5 rounded-full font-label-md text-label-md transition-all flex items-center gap-2 whitespace-nowrap ${
                  isActive
                    ? 'bg-primary-container text-on-primary-container shadow-sm'
                    : 'text-on-surface-variant hover:bg-surface-container/70 hover:text-on-surface'
                }`
              }
            >
              <span className="material-symbols-outlined text-[18px]">chat_bubble</span>
              <span>Tin Nhắn</span>
              {totalUnreadCount > 0 && (
                <span className="min-w-[18px] h-[18px] px-1 rounded-full bg-secondary-container text-on-secondary-container font-label-sm text-[10px] flex items-center justify-center">
                  {totalUnreadCount}
                </span>
              )}
            </NavLink>

            <NavLink
              to="/profile"
              className={({ isActive }) =>
                `px-3.5 lg:px-4 xl:px-5 py-2.5 rounded-full font-label-md text-label-md transition-all flex items-center gap-2 whitespace-nowrap ${
                  isActive
                    ? 'bg-primary-container text-on-primary-container shadow-sm'
                    : 'text-on-surface-variant hover:bg-surface-container/70 hover:text-on-surface'
                }`
              }
            >
              <span className="material-symbols-outlined text-[18px]">person</span>
              <span className="hidden xl:inline">Hồ Sơ Của Tôi</span>
              <span className="xl:hidden">Hồ Sơ</span>
            </NavLink>
          </nav>

          <div
            className="flex items-center justify-end gap-2 lg:gap-2.5 xl:gap-3 relative shrink-0"
            ref={desktopMenuRef}
          >
            <button
              type="button"
              onClick={cycleThemeMode}
              title={`Chế độ giao diện: ${themeMode.toUpperCase()}`}
              className="w-10 h-10 rounded-full flex items-center justify-center text-on-surface-variant hover:bg-surface-container-high hover:text-on-surface transition-colors"
            >
              <span className="material-symbols-outlined text-[20px]">{themeIcon}</span>
            </button>

            <button
              type="button"
              aria-label="Thông báo & Tín hiệu"
              onClick={() =>
                setOpenMenu((prev) => (prev === 'notifications' ? null : 'notifications'))
              }
              className="relative w-10 h-10 rounded-full flex items-center justify-center text-on-surface-variant hover:bg-surface-container-high hover:text-on-surface transition-colors"
            >
              <span className="material-symbols-outlined text-[20px]">notifications</span>
              {totalUnreadCount > 0 ? (
                <span className="absolute -top-0.5 -right-0.5 min-w-[18px] h-[18px] px-1 rounded-full bg-secondary text-on-secondary font-label-sm text-[10px] flex items-center justify-center">
                  {totalUnreadCount > 99 ? '99+' : totalUnreadCount}
                </span>
              ) : (
                <span
                  className={`absolute top-2 right-2 w-2 h-2 rounded-full ${
                    stompConnected || agentConnected ? 'bg-emerald-500' : 'bg-amber-500'
                  }`}
                />
              )}
            </button>

            <button
              type="button"
              aria-label="Cài đặt"
              onClick={() =>
                setOpenMenu((prev) => (prev === 'settings' ? null : 'settings'))
              }
              className="w-10 h-10 rounded-full flex items-center justify-center text-on-surface-variant hover:bg-surface-container-high hover:text-on-surface transition-colors"
            >
              <span className="material-symbols-outlined text-[20px]">settings</span>
            </button>

            <button
              type="button"
              onClick={() => navigate('/profile')}
              className="flex items-center gap-2.5 pl-1.5 py-1 pr-4 bg-surface-container-low hover:bg-surface-container-high rounded-full border border-outline-variant/35 transition-colors"
            >
              <AvatarFrame
                avatarUrl={user.profile?.avatarUrl}
                displayName={displayName}
                size={34}
              />
              <span className="font-label-md text-label-md text-on-surface max-w-[140px] truncate hidden lg:inline-block">
                {displayName}
              </span>
            </button>

            <button
              type="button"
              onClick={handleLogout}
              title="Đăng xuất"
              className="w-10 h-10 rounded-full flex items-center justify-center text-on-surface-variant hover:bg-error-container/60 hover:text-error transition-colors"
            >
              <span className="material-symbols-outlined text-[20px]">logout</span>
            </button>

            {renderPopovers()}
          </div>
        </div>
      </header>

      {/* =====================================================================
          2. MOBILE GLASSMORPHIC TOP HEADER (Điện thoại < 768px)
          ===================================================================== */}
      <header className="md:hidden fixed top-0 inset-x-0 z-40 pt-safe bg-surface/85 backdrop-blur-xl border-b border-outline-variant/25 shadow-sm">
        <div className="h-16 px-4 flex items-center justify-between relative" ref={mobileMenuRef}>
          <NavLink to="/today">
            <MatchingLogo size="sm" />
          </NavLink>

          <div className="flex items-center gap-1.5">
            <button
              type="button"
              onClick={cycleThemeMode}
              aria-label="Đổi chế độ Sáng/Tối"
              className="w-10 h-10 rounded-full bg-surface-container-low/80 flex items-center justify-center text-on-surface-variant hover:text-on-surface transition-colors"
            >
              <span className="material-symbols-outlined text-[20px]">{themeIcon}</span>
            </button>

            <button
              type="button"
              aria-label="Thông báo"
              onClick={() =>
                setOpenMenu((prev) => (prev === 'notifications' ? null : 'notifications'))
              }
              className="relative w-10 h-10 rounded-full bg-surface-container-low/80 flex items-center justify-center text-on-surface-variant hover:text-on-surface transition-colors"
            >
              <span className="material-symbols-outlined text-[20px]">notifications</span>
              {totalUnreadCount > 0 ? (
                <span className="absolute -top-0.5 -right-0.5 min-w-[18px] h-[18px] px-1 rounded-full bg-secondary text-on-secondary font-label-sm text-[10px] flex items-center justify-center">
                  {totalUnreadCount > 99 ? '99+' : totalUnreadCount}
                </span>
              ) : (
                <span
                  className={`absolute top-2 right-2 w-2 h-2 rounded-full ${
                    stompConnected || agentConnected ? 'bg-emerald-500' : 'bg-amber-500'
                  }`}
                />
              )}
            </button>

            <button
              type="button"
              aria-label="Cài đặt & Đăng xuất"
              onClick={() =>
                setOpenMenu((prev) => (prev === 'settings' ? null : 'settings'))
              }
              className="w-10 h-10 rounded-full bg-surface-container-low/80 flex items-center justify-center text-on-surface-variant hover:text-on-surface transition-colors"
            >
              <span className="material-symbols-outlined text-[20px]">settings</span>
            </button>

            <button
              type="button"
              onClick={() => navigate('/profile')}
              className="ml-0.5 rounded-full p-[1.5px] bg-gradient-to-tr from-primary-container to-secondary-container"
            >
              <AvatarFrame
                avatarUrl={user.profile?.avatarUrl}
                displayName={displayName}
                size={34}
              />
            </button>
          </div>

          {renderPopovers()}
        </div>
      </header>

      {/* =====================================================================
          3. MAIN WORKSPACE CONTENT
          ===================================================================== */}
      <main className="flex-1 w-full pt-16 md:pt-24 pb-24 md:pb-12">
        <Routes>
          <Route
            path="/today"
            element={<TodayPicksPage onNewMatch={(m) => setMatchPopup(m)} />}
          />
          <Route
            path="/connect"
            element={<LiveConnectPage onNewMatch={(m) => setMatchPopup(m)} />}
          />
          <Route
            path="/discover"
            element={<DiscoverPage onNewMatch={(m) => setMatchPopup(m)} />}
          />
          <Route path="/messages" element={<MessagesPage />} />
          <Route path="/messages/:matchId" element={<MessagesPage />} />
          <Route path="/profile" element={<ProfilePage />} />
          <Route path="*" element={<Navigate to="/today" replace />} />
        </Routes>
      </main>

      {/* =====================================================================
          4. EDITORIAL FOOTER ON DESKTOP
          ===================================================================== */}
      {!isMessagesRoute && (
        <footer className="hidden md:block w-full bg-surface-container-low border-t border-outline-variant/30 mt-auto">
          <div className="max-w-7xl mx-auto px-8 py-7 flex flex-col lg:flex-row items-center justify-between gap-4">
            <div className="flex items-center gap-3">
              <MatchingLogo size="sm" showBadgeIcon={false} />
              <span className="text-outline-variant">|</span>
              <p className="font-serif italic text-body-md text-on-surface-variant">
                “Kết nối chân thành, sẻ chia khoảnh khắc qua mạng P2P trực tiếp”
              </p>
            </div>
            <div className="flex items-center gap-6 font-label-sm text-label-sm text-on-surface-variant">
              <button
                type="button"
                onClick={() => navigate('/today')}
                className="hover:text-on-surface transition-colors"
              >
                5 Gợi Ý Hôm Nay
              </button>
              <button
                type="button"
                onClick={() => navigate('/connect')}
                className="hover:text-on-surface transition-colors"
              >
                Ghép Nối Sóng Đôi
              </button>
              <button
                type="button"
                onClick={() => navigate('/profile')}
                className="hover:text-on-surface transition-colors"
              >
                An Toàn & Tiêu Chí S(A,B)
              </button>
            </div>
          </div>
        </footer>
      )}

      {/* =====================================================================
          5. MOBILE FIXED BOTTOM NAVIGATION BAR (Điện thoại < 768px)
          ===================================================================== */}
      <nav className="md:hidden fixed bottom-0 inset-x-0 z-40 pb-safe bg-surface/90 backdrop-blur-xl border-t border-outline-variant/30 shadow-[0_-4px_20px_rgba(0,0,0,0.2)]">
        <div className="grid grid-cols-5 h-16 px-1">
          <NavLink
            to="/today"
            className={({ isActive }) =>
              `relative flex flex-col items-center justify-center h-full transition-colors ${
                isActive ? 'text-primary-container dark:text-primary' : 'text-on-surface-variant'
              }`
            }
          >
            {({ isActive }) => (
              <>
                <span
                  className={`material-symbols-outlined text-[23px] ${
                    isActive ? 'icon-filled' : ''
                  }`}
                >
                  auto_awesome
                </span>
                <span className="font-label-sm text-[10.5px] mt-0.5">Hôm Nay</span>
                {isActive && (
                  <span className="absolute bottom-1 w-1.5 h-1.5 rounded-full bg-secondary-container dark:bg-secondary" />
                )}
              </>
            )}
          </NavLink>

          <NavLink
            to="/connect"
            className={({ isActive }) =>
              `relative flex flex-col items-center justify-center h-full transition-colors ${
                isActive ? 'text-primary-container dark:text-primary' : 'text-on-surface-variant'
              }`
            }
          >
            {({ isActive }) => (
              <>
                <span
                  className={`material-symbols-outlined text-[23px] ${
                    isActive ? 'icon-filled' : ''
                  }`}
                >
                  radar
                </span>
                <span className="font-label-sm text-[10.5px] mt-0.5">Ghép Nối</span>
                {isActive && (
                  <span className="absolute bottom-1 w-1.5 h-1.5 rounded-full bg-secondary-container dark:bg-secondary" />
                )}
              </>
            )}
          </NavLink>

          <NavLink
            to="/discover"
            className={({ isActive }) =>
              `relative flex flex-col items-center justify-center h-full transition-colors ${
                isActive ? 'text-primary-container dark:text-primary' : 'text-on-surface-variant'
              }`
            }
          >
            {({ isActive }) => (
              <>
                <span
                  className={`material-symbols-outlined text-[23px] ${
                    isActive ? 'icon-filled' : ''
                  }`}
                >
                  explore
                </span>
                <span className="font-label-sm text-[10.5px] mt-0.5">Khám Phá</span>
                {isActive && (
                  <span className="absolute bottom-1 w-1.5 h-1.5 rounded-full bg-secondary-container dark:bg-secondary" />
                )}
              </>
            )}
          </NavLink>

          <NavLink
            to="/messages"
            className={({ isActive }) =>
              `relative flex flex-col items-center justify-center h-full transition-colors ${
                isActive ? 'text-primary-container dark:text-primary' : 'text-on-surface-variant'
              }`
            }
          >
            {({ isActive }) => (
              <>
                <div className="relative flex items-center justify-center">
                  <span
                    className={`material-symbols-outlined text-[23px] ${
                      isActive ? 'icon-filled' : ''
                    }`}
                  >
                    chat_bubble
                  </span>
                  {totalUnreadCount > 0 && (
                    <span className="absolute -top-1 -right-2 min-w-[16px] h-4 px-1 rounded-full bg-secondary-container text-on-secondary-container font-label-sm text-[10px] leading-none flex items-center justify-center font-bold">
                      {totalUnreadCount}
                    </span>
                  )}
                </div>
                <span className="font-label-sm text-[10.5px] mt-0.5">Tin Nhắn</span>
                {isActive && (
                  <span className="absolute bottom-1 w-1.5 h-1.5 rounded-full bg-secondary-container dark:bg-secondary" />
                )}
              </>
            )}
          </NavLink>

          <NavLink
            to="/profile"
            className={({ isActive }) =>
              `relative flex flex-col items-center justify-center h-full transition-colors ${
                isActive ? 'text-primary-container dark:text-primary' : 'text-on-surface-variant'
              }`
            }
          >
            {({ isActive }) => (
              <>
                <span
                  className={`material-symbols-outlined text-[23px] ${
                    isActive ? 'icon-filled' : ''
                  }`}
                >
                  person
                </span>
                <span className="font-label-sm text-[10.5px] mt-0.5">Hồ Sơ</span>
                {isActive && (
                  <span className="absolute bottom-1 w-1.5 h-1.5 rounded-full bg-secondary-container dark:bg-secondary" />
                )}
              </>
            )}
          </NavLink>
        </div>
      </nav>

      <MatchModal
        match={matchPopup}
        onClose={() => setMatchPopup(null)}
        onOpenChat={(m) => {
          setMatchPopup(null);
          navigate(`/messages/${m.matchId}`);
        }}
      />
    </div>
  );
}
