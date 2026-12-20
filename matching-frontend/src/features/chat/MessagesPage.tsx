import React, { useEffect, useMemo, useRef, useState } from 'react';
import { useNavigate, useParams } from 'react-router-dom';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { getMyMatchesApi } from '../matches/matchesApi';
import { blockUserApi, reportUserApi } from '../safety/safetyApi';
import {
  ackChatWatermarksApi,
  ensureChatConversationApi,
  fetchChatMediaBlobUrl,
  getConversationHistoryKeysetApi,
  unmatchApi,
} from './chatHistoryApi';
import { useP2PStore } from './p2pStore';
import { useAuthStore } from '../auth/authStore';
import { ChatMessageItem, MatchDto, PeerNodeDto } from '../../shared/api/types';
import { AvatarFrame } from '../../shared/ui/AvatarFrame';
import { ConnectionStatusChip } from '../../shared/ui/ConnectionStatusChip';
import { EmptyState } from '../../shared/ui/EmptyState';
import { extractApiErrorMessage } from '../../shared/api/httpClient';

type InboxFilter = 'all' | 'online' | 'unread';
type MobileTab = 'inbox' | 'chat';

function normalizeCompatibilityPercent(score?: number | null): number | null {
  if (score === null || score === undefined || Number.isNaN(score)) return null;
  if (score <= 1) return Math.max(1, Math.min(99, Math.round(score * 100)));
  return Math.max(1, Math.min(99, Math.round(score)));
}

function formatMatchedDateLabel(iso?: string): string {
  if (!iso) return 'Đã ghép đôi gần đây';
  const parsed = new Date(iso);
  if (Number.isNaN(parsed.getTime())) return 'Đã ghép đôi gần đây';
  return parsed.toLocaleDateString('vi-VN', {
    day: '2-digit',
    month: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
  });
}

function buildSmartIcebreakers(
  partnerName: string,
  sharedInterests: string[],
  partnerInterests: string[]
): { summary: string; prompts: string[] } {
  const focusList = sharedInterests.length > 0 ? sharedInterests : partnerInterests;
  const first = focusList[0];
  const second = focusList[1];

  if (sharedInterests.length >= 2) {
    return {
      summary: `Cả hai bạn đều yêu thích ${first} và ${second}! Hãy mở lời bằng một trải nghiệm gần đây để bắt nhịp tự nhiên nhé.`,
      prompts: [
        `Chào ${partnerName}! Mình thấy tụi mình đều thích ${first}, cuối tuần cậu hay dành thời gian cho nó thế nào? ✨`,
        `Ấn tượng vì cậu cũng thích ${second} đó! Gần đây cậu có khám phá được điều gì thú vị về ${second} không?`,
        `Rất vui được kết nối với ${partnerName} trên matching.com! Hôm nay của cậu thế nào rồi? ☕`,
      ],
    };
  }

  if (first) {
    return {
      summary: `${partnerName} đặc biệt quan tâm đến ${first}. Một câu hỏi chân thành về sở thích này sẽ giúp cuộc trò chuyện cởi mở ngay lập tức.`,
      prompts: [
        `Chào ${partnerName}! Mình thấy cậu thích ${first}, điều gì làm cậu mê ${first} nhất vậy?`,
        `Cuối tuần lý tưởng của ${partnerName} thường sẽ trông như thế nào nhỉ? ✨`,
        `Chào ${partnerName}, rất vui được kết nối trực tiếp P2P cùng cậu! 👋`,
      ],
    };
  }

  return {
    summary: `Hãy gửi một lời chào ấm áp hoặc chia sẻ bức ảnh đời thường để bắt đầu câu chuyện với ${partnerName}.`,
    prompts: [
      `Chào ${partnerName}! Rất vui được ghép đôi cùng cậu hôm nay ✨`,
      `Nếu chọn một quán cà phê yên tĩnh cuối tuần, ${partnerName} thích không gian như thế nào? ☕`,
      `Bài hát mà ${partnerName} đang nghe lặp lại nhiều nhất tuần này là gì thế? 🎶`,
    ],
  };
}

const SharedMediaThumb: React.FC<{ msg: ChatMessageItem }> = ({ msg }) => {
  const [url, setUrl] = useState<string | undefined>(msg.fileUrl);

  useEffect(() => {
    if (msg.fileUrl) {
      setUrl(msg.fileUrl);
      return;
    }
    if (!msg.mediaRef) return;
    let active = true;
    fetchChatMediaBlobUrl(msg.mediaRef)
      .then((u) => {
        if (active) setUrl(u);
      })
      .catch(() => {});
    return () => {
      active = false;
    };
  }, [msg.fileUrl, msg.mediaRef]);

  if (!url) {
    return (
      <div className="rounded-xl h-20 bg-surface-container border border-outline-variant/30 animate-pulse" />
    );
  }
  return (
    <a
      href={url}
      download={msg.fileName || msg.mediaRef || 'shared-image.png'}
      className="rounded-xl overflow-hidden h-20 bg-surface-container block border border-outline-variant/30 group"
    >
      <img
        src={url}
        alt={msg.fileName || 'Shared'}
        className="w-full h-full object-cover group-hover:scale-105 transition-transform duration-300"
      />
    </a>
  );
};

const ChatMediaAttachment: React.FC<{ msg: ChatMessageItem; fromMe: boolean }> = ({
  msg,
  fromMe,
}) => {
  const [resolvedUrl, setResolvedUrl] = useState<string | undefined>(msg.fileUrl);
  const [loadFailed, setLoadFailed] = useState(false);

  useEffect(() => {
    if (msg.fileUrl) {
      setResolvedUrl(msg.fileUrl);
      setLoadFailed(false);
      return;
    }
    if (!msg.mediaRef) return;
    let active = true;
    fetchChatMediaBlobUrl(msg.mediaRef)
      .then((url) => {
        if (active) {
          setResolvedUrl(url);
          setLoadFailed(false);
        }
      })
      .catch(() => {
        if (active) setLoadFailed(true);
      });
    return () => {
      active = false;
    };
  }, [msg.fileUrl, msg.mediaRef]);

  if (!msg.fileUrl && !msg.mediaRef) return null;

  const isImg =
    msg.isImage || Boolean(msg.mediaMime && msg.mediaMime.toLowerCase().startsWith('image/'));
  const displayName = msg.fileName || msg.mediaRef || 'tep-dinh-kem';

  if (loadFailed) {
    return (
      <p className="text-[11px] opacity-80 italic">
        Tệp media không còn khả dụng hoặc đã hết hạn lưu trữ.
      </p>
    );
  }

  if (!resolvedUrl) {
    return <p className="text-[11px] opacity-80">Đang tải tệp đính kèm bảo mật...</p>;
  }

  return (
    <>
      {isImg && (
        <img
          src={resolvedUrl}
          alt={displayName}
          className={`rounded-xl max-h-60 w-auto object-cover border ${
            fromMe ? 'border-white/20' : 'border-outline-variant/30'
          }`}
        />
      )}
      <div>
        <a
          href={resolvedUrl}
          download={displayName}
          className={
            fromMe
              ? 'inline-flex items-center gap-1 px-2.5 py-1 rounded-full bg-white/15 hover:bg-white/25 text-white font-label-sm text-[11px]'
              : 'inline-flex items-center gap-1 px-2.5 py-1 rounded-full bg-primary-container/10 hover:bg-primary-container/20 text-primary-container dark:text-primary font-label-sm text-[11px]'
          }
        >
          <span className="material-symbols-outlined text-[14px]">download</span>
          <span>Tải xuống {displayName}</span>
        </a>
      </div>
    </>
  );
};

export const MessagesPage: React.FC = () => {
  const { matchId } = useParams<{ matchId?: string }>();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const user = useAuthStore((s) => s.user);

  const stompConnected = useP2PStore((s) => s.stompConnected);
  const agentConnected = useP2PStore((s) => s.agentConnected);
  const peerPresenceByUserId = useP2PStore((s) => s.peerPresenceByUserId);
  const messagesByPartner = useP2PStore((s) => s.messagesByPartner);
  const conversationIdByPartner = useP2PStore((s) => s.conversationIdByPartner);
  const historyCursorByPartner = useP2PStore((s) => s.historyCursorByPartner);
  const partnerReadWatermarkByPartner = useP2PStore((s) => s.partnerReadWatermarkByPartner);
  const unreadByPartner = useP2PStore((s) => s.unreadByPartner);
  const typingByPartner = useP2PStore((s) => s.typingByPartner);
  const activeTransfers = useP2PStore((s) => s.activeTransfers);

  const setActiveChatPartnerId = useP2PStore((s) => s.setActiveChatPartnerId);
  const markAllRead = useP2PStore((s) => s.markAllRead);
  const requestLocalHistory = useP2PStore((s) => s.requestLocalHistory);
  const mergeServerHistoryPage = useP2PStore((s) => s.mergeServerHistoryPage);
  const sendReadWatermark = useP2PStore((s) => s.sendReadWatermark);
  const removePartnerChatState = useP2PStore((s) => s.removePartnerChatState);
  const sendTextMessage = useP2PStore((s) => s.sendTextMessage);
  const sendTypingSignal = useP2PStore((s) => s.sendTypingSignal);
  const sendHeartGreeting = useP2PStore((s) => s.sendHeartGreeting);
  const sendFile = useP2PStore((s) => s.sendFile);
  const pauseFileTransfer = useP2PStore((s) => s.pauseFileTransfer);
  const resumeFileTransfer = useP2PStore((s) => s.resumeFileTransfer);
  const cancelFileTransfer = useP2PStore((s) => s.cancelFileTransfer);
  const removeTransferProgress = useP2PStore((s) => s.removeTransferProgress);

  const [chatInput, setChatInput] = useState('');
  const [searchQuery, setSearchQuery] = useState('');
  const [inboxFilter, setInboxFilter] = useState<InboxFilter>('all');
  const [mobileTab, setMobileTab] = useState<MobileTab>(() => (matchId ? 'chat' : 'inbox'));
  const [inspectorOpen, setInspectorOpen] = useState(false);
  const [showIcebreaker, setShowIcebreaker] = useState(true);
  const [safetyModalMode, setSafetyModalMode] = useState<'report' | 'block' | 'unmatch' | null>(
    null
  );
  const [safetyReason, setSafetyReason] = useState('');
  const [safetyFeedback, setSafetyFeedback] = useState<{ text: string; isError: boolean } | null>(
    null
  );
  const [loadingHistory, setLoadingHistory] = useState(false);

  const typingTimerRef = useRef<number | null>(null);
  const effectivePartnerPeerRef = useRef<PeerNodeDto | null>(null);
  const messagesEndRef = useRef<HTMLDivElement | null>(null);
  const inputRef = useRef<HTMLInputElement | null>(null);
  const serverBackfilledPartnerRef = useRef<Set<number>>(new Set());

  const matchesQuery = useQuery({
    queryKey: ['my-matches'],
    queryFn: getMyMatchesApi,
  });

  const matches: MatchDto[] = matchesQuery.data || [];

  useEffect(() => {
    if (matchId) {
      setMobileTab('chat');
    }
  }, [matchId]);

  const selectedMatch: MatchDto | null = useMemo(() => {
    if (matches.length === 0) return null;
    if (matchId) {
      const found = matches.find((m) => String(m.matchId) === matchId);
      if (found) return found;
    }
    return matches[0];
  }, [matches, matchId]);

  const partnerProfile = selectedMatch?.partnerProfile || null;

  const effectivePartnerPeer: PeerNodeDto | null = useMemo(() => {
    if (!partnerProfile) return null;
    return (
      peerPresenceByUserId[partnerProfile.userId] ||
      selectedMatch?.partnerPeer ||
      partnerProfile.peerNode ||
      null
    );
  }, [partnerProfile, peerPresenceByUserId, selectedMatch]);

  const partnerOnline = Boolean(effectivePartnerPeer?.online);
  const partnerHasLanDirect = Boolean(
    effectivePartnerPeer?.online && effectivePartnerPeer.tcpChatPort > 0
  );

  const currentMessages = partnerProfile
    ? messagesByPartner[partnerProfile.userId] || []
    : [];
  const currentConvId = partnerProfile ? conversationIdByPartner[partnerProfile.userId] : undefined;
  const currentCursor = partnerProfile ? historyCursorByPartner[partnerProfile.userId] : undefined;
  const partnerReadWatermark = partnerProfile
    ? partnerReadWatermarkByPartner[partnerProfile.userId] || 0
    : 0;

  // 1. LOCAL-FIRST: đọc SQLite qua Peer Agent trước khi mở hội thoại;
  //    nếu thiết bị mới (không có Agent) hoặc kho cục bộ ít tin -> tự động nạp bổ sung từ Server bằng Keyset
  useEffect(() => {
    if (!partnerProfile || !user) return;
    const pid = partnerProfile.userId;

    if (agentConnected) {
      requestLocalHistory(pid, null, 30);
    }

    if (serverBackfilledPartnerRef.current.has(pid)) {
      return;
    }

    let cancelled = false;
    const timer = window.setTimeout(async () => {
      const existingCount = (useP2PStore.getState().messagesByPartner[pid] || []).length;
      if (existingCount >= 30 && agentConnected) {
        serverBackfilledPartnerRef.current.add(pid);
        return;
      }
      setLoadingHistory(true);
      try {
        const conv = await ensureChatConversationApi(pid);
        const page = await getConversationHistoryKeysetApi(conv.conversationId, null, 30);
        if (!cancelled) {
          mergeServerHistoryPage(pid, page, user.userId);
          serverBackfilledPartnerRef.current.add(pid);
        }
      } catch {
        // Nếu app.chat.sync.enabled=false hoặc mạng tạm ngắt -> vẫn giữ đường chat P2P cục bộ
      } finally {
        if (!cancelled) setLoadingHistory(false);
      }
    }, agentConnected ? 220 : 20);

    return () => {
      cancelled = true;
      window.clearTimeout(timer);
    };
  }, [partnerProfile, user, agentConnected, requestLocalHistory, mergeServerHistoryPage]);

  // 2. Gửi dấu "đã đọc" theo mốc (watermark), không theo từng tin
  useEffect(() => {
    if (!partnerProfile || currentMessages.length === 0) return;
    const isMobileInboxHiddenChat =
      typeof window !== 'undefined' && window.innerWidth < 1024 && mobileTab === 'inbox';
    if (isMobileInboxHiddenChat) return;

    const latest = currentMessages[currentMessages.length - 1];
    const maxServerId = currentMessages.reduce((acc, m) => Math.max(acc, m.serverId || 0), 0);
    if (agentConnected) {
      sendReadWatermark({
        partnerUserId: partnerProfile.userId,
        targetPeer: effectivePartnerPeerRef.current,
        conversationId: currentConvId,
        lastReadServerId: maxServerId > 0 ? maxServerId : undefined,
        lastReadClientMsgId: latest.id,
      });
    } else if (currentConvId && maxServerId > 0) {
      ackChatWatermarksApi({
        conversationId: currentConvId,
        deliveredMessageId: maxServerId,
        readMessageId: maxServerId,
      }).catch(() => {});
    }
  }, [
    partnerProfile,
    currentMessages.length,
    currentConvId,
    agentConnected,
    mobileTab,
    sendReadWatermark,
  ]);

  const handleLoadOlderMessages = async () => {
    if (!partnerProfile || !user || loadingHistory) return;
    const pid = partnerProfile.userId;

    // Ưu tiên tải trang cũ hơn từ kho SQLite cục bộ trước
    if (agentConnected && currentCursor?.hasMoreLocal && currentCursor.oldestLocalSentAt) {
      requestLocalHistory(pid, currentCursor.oldestLocalSentAt, 30);
      return;
    }

    // Hết dữ liệu cục bộ -> tải phân trang KEYSET từ Server (before=<oldestServerId>)
    setLoadingHistory(true);
    try {
      const convId =
        currentConvId || (await ensureChatConversationApi(pid)).conversationId;
      const beforeId = currentCursor?.oldestServerId || null;
      const page = await getConversationHistoryKeysetApi(convId, beforeId, 30);
      mergeServerHistoryPage(pid, page, user.userId);
    } catch {
      // Giữ nguyên dữ liệu hiện có nếu server sync đang tắt
    } finally {
      setLoadingHistory(false);
    }
  };

  // Đồng bộ activeChatPartnerId để tự động xóa badge tin nhắn chưa đọc khi mở phòng chat
  useEffect(() => {
    const isMobileInboxHiddenChat =
      typeof window !== 'undefined' && window.innerWidth < 1024 && mobileTab === 'inbox';
    if (partnerProfile && !isMobileInboxHiddenChat) {
      setActiveChatPartnerId(partnerProfile.userId);
    } else {
      setActiveChatPartnerId(null);
    }
    return () => {
      setActiveChatPartnerId(null);
    };
  }, [partnerProfile, mobileTab, setActiveChatPartnerId]);

  useEffect(() => {
    effectivePartnerPeerRef.current = effectivePartnerPeer;
  }, [effectivePartnerPeer]);

  useEffect(() => {
    messagesEndRef.current?.scrollIntoView({ behavior: 'smooth' });
  }, [currentMessages.length, partnerProfile?.userId, mobileTab]);

  useEffect(() => {
    const activePartnerId = partnerProfile?.userId;
    setChatInput('');
    setSafetyModalMode(null);
    setSafetyReason('');
    setSafetyFeedback(null);

    return () => {
      if (typingTimerRef.current !== null) {
        window.clearTimeout(typingTimerRef.current);
        typingTimerRef.current = null;
        if (activePartnerId) {
          sendTypingSignal({
            targetUserId: activePartnerId,
            targetPeer: effectivePartnerPeerRef.current,
            typing: false,
            charCount: 0,
          });
        }
      }
    };
  }, [partnerProfile?.userId, sendTypingSignal]);

  const onlineMatchesCount = useMemo(() => {
    return matches.filter((m) => {
      const livePeer =
        peerPresenceByUserId[m.partnerProfile.userId] ||
        m.partnerPeer ||
        m.partnerProfile.peerNode;
      return Boolean(livePeer?.online);
    }).length;
  }, [matches, peerPresenceByUserId]);

  const unreadThreadsCount = useMemo(() => {
    return matches.filter((m) => (unreadByPartner[m.partnerProfile.userId] || 0) > 0).length;
  }, [matches, unreadByPartner]);

  const filteredMatches = useMemo(() => {
    const q = searchQuery.trim().toLowerCase();
    return matches.filter((m) => {
      const p = m.partnerProfile;
      const livePeer = peerPresenceByUserId[p.userId] || m.partnerPeer || p.peerNode;
      const isOnline = Boolean(livePeer?.online);
      const unread = unreadByPartner[p.userId] || 0;
      const msgList = messagesByPartner[p.userId] || [];
      const lastMsg = msgList[msgList.length - 1];

      if (inboxFilter === 'online' && !isOnline) return false;
      if (inboxFilter === 'unread' && unread <= 0) return false;

      if (!q) return true;
      const inName = p.displayName.toLowerCase().includes(q) || p.username.toLowerCase().includes(q);
      const inMsg = lastMsg ? lastMsg.content.toLowerCase().includes(q) : false;
      return inName || inMsg;
    });
  }, [matches, searchQuery, inboxFilter, peerPresenceByUserId, unreadByPartner, messagesByPartner]);

  const sharedInterests = useMemo(() => {
    if (!partnerProfile) return [];
    const mySet = new Set(
      (user?.profile?.interests || []).map((item) => item.trim().toLowerCase())
    );
    return (partnerProfile.interests || []).filter((item) =>
      mySet.has(item.trim().toLowerCase())
    );
  }, [partnerProfile, user?.profile?.interests]);

  const icebreakerData = useMemo(() => {
    if (!partnerProfile) return { summary: '', prompts: [] };
    return buildSmartIcebreakers(
      partnerProfile.displayName,
      sharedInterests,
      partnerProfile.interests || []
    );
  }, [partnerProfile, sharedInterests]);

  const sharedImages = useMemo(
    () =>
      currentMessages.filter((m) =>
        Boolean(
          (m.isImage || (m.mediaMime && m.mediaMime.toLowerCase().startsWith('image/'))) &&
            (m.fileUrl || m.mediaRef)
        )
      ),
    [currentMessages]
  );

  const compatPercent = normalizeCompatibilityPercent(partnerProfile?.compatibilityScore);

  const reportMutation = useMutation({
    mutationFn: reportUserApi,
    onSuccess: () => {
      if (partnerProfile) {
        removePartnerChatState(partnerProfile.userId);
      }
      queryClient.invalidateQueries({ queryKey: ['my-matches'] });
      queryClient.invalidateQueries({ queryKey: ['discovery-suggestions'] });
      queryClient.invalidateQueries({ queryKey: ['daily-recommendations'] });
      queryClient.invalidateQueries({ queryKey: ['blocked-users'] });
      setSafetyModalMode(null);
      setSafetyReason('');
      setInspectorOpen(false);
      setMobileTab('inbox');
      navigate('/messages');
    },
    onError: (err) => {
      setSafetyFeedback({
        text: extractApiErrorMessage(err, 'Không thể gửi báo cáo lúc này'),
        isError: true,
      });
    },
  });

  const blockMutation = useMutation({
    mutationFn: blockUserApi,
    onSuccess: () => {
      if (partnerProfile) {
        removePartnerChatState(partnerProfile.userId);
      }
      queryClient.invalidateQueries({ queryKey: ['my-matches'] });
      queryClient.invalidateQueries({ queryKey: ['discovery-suggestions'] });
      queryClient.invalidateQueries({ queryKey: ['daily-recommendations'] });
      queryClient.invalidateQueries({ queryKey: ['blocked-users'] });
      setSafetyModalMode(null);
      setSafetyReason('');
      setInspectorOpen(false);
      setMobileTab('inbox');
      navigate('/messages');
    },
    onError: (err) => {
      setSafetyFeedback({
        text: extractApiErrorMessage(err, 'Không thể chặn người dùng này'),
        isError: true,
      });
    },
  });

  const unmatchMutation = useMutation({
    mutationFn: unmatchApi,
    onSuccess: () => {
      if (partnerProfile) {
        removePartnerChatState(partnerProfile.userId);
      }
      queryClient.invalidateQueries({ queryKey: ['my-matches'] });
      queryClient.invalidateQueries({ queryKey: ['discovery-suggestions'] });
      setSafetyModalMode(null);
      setSafetyReason('');
      setInspectorOpen(false);
      setMobileTab('inbox');
      navigate('/messages');
    },
    onError: (err) => {
      setSafetyFeedback({
        text: extractApiErrorMessage(err, 'Không thể hủy ghép đôi lúc này'),
        isError: true,
      });
    },
  });

  const handleSelectMatch = (m: MatchDto) => {
    navigate(`/messages/${m.matchId}`);
    setMobileTab('chat');
  };

  const handleInputChange = (value: string) => {
    setChatInput(value);
    if (!partnerProfile) return;

    sendTypingSignal({
      targetUserId: partnerProfile.userId,
      targetPeer: effectivePartnerPeer,
      typing: value.length > 0,
      charCount: value.length,
    });

    if (typingTimerRef.current !== null) {
      window.clearTimeout(typingTimerRef.current);
      typingTimerRef.current = null;
    }
    if (value.length > 0) {
      typingTimerRef.current = window.setTimeout(() => {
        typingTimerRef.current = null;
        sendTypingSignal({
          targetUserId: partnerProfile.userId,
          targetPeer: effectivePartnerPeer,
          typing: false,
          charCount: 0,
        });
      }, 1500);
    }
  };

  const dispatchMessageContent = (rawText: string) => {
    const trimmed = rawText.trim();
    if (!trimmed || !partnerProfile) return;

    if (typingTimerRef.current !== null) {
      window.clearTimeout(typingTimerRef.current);
      typingTimerRef.current = null;
    }
    sendTypingSignal({
      targetUserId: partnerProfile.userId,
      targetPeer: effectivePartnerPeer,
      typing: false,
      charCount: 0,
    });

    sendTextMessage({
      targetUserId: partnerProfile.userId,
      targetPeer: effectivePartnerPeer,
      content: trimmed,
    });
    setChatInput('');
  };

  const handleSendSubmit = (e: React.FormEvent) => {
    e.preventDefault();
    dispatchMessageContent(chatInput);
  };

  const handleInsertPrompt = (promptText: string) => {
    setChatInput(promptText);
    inputRef.current?.focus();
  };

  const handleFileChange = (e: React.ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    if (!file || !partnerProfile) return;
    if (file.size > 10 * 1024 * 1024) {
      setSafetyFeedback({
        text: 'Tệp đính kèm vượt quá dung lượng tối đa 10 MB.',
        isError: true,
      });
      e.target.value = '';
      return;
    }
    sendFile({
      targetUserId: partnerProfile.userId,
      targetPeer: effectivePartnerPeer,
      file,
    });
    e.target.value = '';
  };

  const handleSafetySubmit = (e: React.FormEvent) => {
    e.preventDefault();
    if (!partnerProfile || !safetyModalMode) return;
    if (safetyModalMode === 'unmatch' && selectedMatch) {
      unmatchMutation.mutate(selectedMatch.matchId);
      return;
    }
    const payload = {
      targetUserId: partnerProfile.userId,
      reason: safetyReason.trim() || undefined,
    };
    if (safetyModalMode === 'report') {
      reportMutation.mutate(payload);
    } else {
      blockMutation.mutate(payload);
    }
  };

  if (matchesQuery.isLoading) {
    return (
      <div className="max-w-7xl mx-auto px-4 sm:px-6 lg:px-8 py-8">
        <div className="bg-surface-container-lowest rounded-3xl p-12 shadow-editorial-card border border-outline-variant/30 flex flex-col items-center justify-center gap-3 text-center">
          <div className="w-12 h-12 rounded-full bg-primary-container/15 text-primary-container dark:text-primary flex items-center justify-center animate-pulse">
            <span className="material-symbols-outlined text-[26px]">forum</span>
          </div>
          <p className="font-headline-sm text-headline-sm text-on-surface">
            Đang đồng bộ danh sách hội thoại P2P...
          </p>
          <p className="font-body-sm text-body-sm text-on-surface-variant">
            Kiểm tra trạng thái hiện diện trực tiếp từ máy chủ điều phối & Peer Agent
          </p>
        </div>
      </div>
    );
  }

  if (matchesQuery.isError) {
    return (
      <div className="max-w-5xl mx-auto px-4 sm:px-6 lg:px-8 py-8">
        <EmptyState
          icon="cloud_off"
          title="Không thể tải danh sách hội thoại"
          description={extractApiErrorMessage(matchesQuery.error)}
          actionLabel="Thử lại"
          onAction={() => matchesQuery.refetch()}
        />
      </div>
    );
  }

  if (matches.length === 0) {
    return (
      <div className="max-w-5xl mx-auto px-4 sm:px-6 lg:px-8 py-8">
        <EmptyState
          icon="chat_bubble"
          title="Chưa có cuộc hội thoại nào"
          description="Khi bạn và một người dùng khác cùng nhấn Thích nhau ở trang 5 Gợi Ý Hôm Nay, Khám Phá hoặc Ghép Nối Ngẫu Nhiên, kênh trò chuyện P2P trực tiếp sẽ mở tại đây."
          actionLabel="Xem 5 Gợi Ý Hôm Nay"
          onAction={() => navigate('/today')}
        />
      </div>
    );
  }

  const transferList = Object.values(activeTransfers).filter(
    (tr) => !partnerProfile || tr.partnerUserId === 0 || tr.partnerUserId === partnerProfile.userId
  );

  const renderPartnerInspectorContent = () => {
    if (!partnerProfile) return null;

    const breakdown = partnerProfile.compatibilityBreakdown;
    const interestScore =
      breakdown && breakdown.interests !== undefined
        ? Math.round(breakdown.interests * 100)
        : compatPercent;
    const lifestyleScore =
      breakdown && breakdown.questionnaire !== undefined
        ? Math.round(breakdown.questionnaire * 100)
        : compatPercent;
    const vibeScore =
      breakdown &&
      (breakdown.relationshipGoal !== undefined || breakdown.activity !== undefined)
        ? Math.round(
            (((breakdown.relationshipGoal ?? 0.5) + (breakdown.activity ?? 0.5)) / 2) * 100
          )
        : compatPercent;

    return (
      <div className="flex flex-col gap-4 h-full">
        {/* Thẻ chân dung đối phương */}
        <div className="relative flex flex-col items-center text-center p-4 bg-surface-container-low rounded-2xl border border-outline-variant/25">
          <div className="relative mb-3">
            <div className="p-1 rounded-full bg-gradient-to-tr from-primary-container via-secondary-container to-tertiary-container shadow-md">
              <AvatarFrame
                avatarUrl={partnerProfile.avatarUrl}
                displayName={partnerProfile.displayName}
                size={84}
                className="border-2 border-surface-container-lowest"
              />
            </div>
            <span
              className={`absolute bottom-1 right-1 w-4 h-4 rounded-full border-2 border-surface-container-lowest ${
                partnerOnline ? 'bg-emerald-500' : 'bg-outline'
              }`}
              title={partnerOnline ? 'Đang trực tuyến P2P' : 'Ngoại tuyến'}
            />
          </div>

          <h3 className="font-serif text-xl font-semibold text-on-surface">
            {partnerProfile.displayName}, {partnerProfile.age}
          </h3>
          <p className="font-label-sm text-label-sm text-primary-container dark:text-secondary mt-0.5">
            @{partnerProfile.username} •{' '}
            {partnerProfile.gender === 'FEMALE'
              ? 'Nữ'
              : partnerProfile.gender === 'MALE'
              ? 'Nam'
              : 'Khác'}
          </p>
          <p className="font-body-sm text-[11.5px] text-on-surface-variant mt-1">
            {formatMatchedDateLabel(selectedMatch?.matchedAt)}
          </p>

          <div className="mt-3 w-full p-3 rounded-xl bg-surface-container-lowest text-on-surface-variant font-serif italic text-body-sm text-left border border-outline-variant/25">
            “
            {partnerProfile.bio && partnerProfile.bio.trim().length > 0
              ? partnerProfile.bio
              : `${partnerProfile.displayName} mong muốn kết nối chân thành và trò chuyện cởi mở cùng bạn.`}
            ”
          </div>
        </div>

        {/* Chỉ số tương thích trực quan */}
        <div className="p-4 rounded-2xl bg-surface-container-low border border-outline-variant/25 flex flex-col gap-2.5">
          <div className="flex items-center justify-between">
            <span className="font-label-md text-label-md text-on-surface">Chỉ Số Đồng Điệu</span>
            <span className="px-2.5 py-0.5 rounded-full bg-secondary-container/20 text-secondary font-label-sm text-label-sm">
              {compatPercent ? `${compatPercent}% Match` : 'Tương hợp hai chiều'}
            </span>
          </div>

          <div className="space-y-2.5 pt-1">
            <div>
              <div className="flex justify-between font-label-sm text-[11px] text-on-surface-variant mb-1">
                <span>Sở thích & Đam mê</span>
                <span className="text-on-surface">
                  {interestScore !== null ? `${interestScore}%` : '—'}
                </span>
              </div>
              <div className="w-full h-1.5 rounded-full bg-surface-container-highest overflow-hidden">
                <div
                  className="h-full rounded-full bg-primary-container"
                  style={{ width: `${interestScore ?? 0}%` }}
                />
              </div>
            </div>

            <div>
              <div className="flex justify-between font-label-sm text-[11px] text-on-surface-variant mb-1">
                <span>Lối sống & Tính cách</span>
                <span className="text-on-surface">
                  {lifestyleScore !== null ? `${lifestyleScore}%` : '—'}
                </span>
              </div>
              <div className="w-full h-1.5 rounded-full bg-surface-container-highest overflow-hidden">
                <div
                  className="h-full rounded-full bg-secondary-container"
                  style={{ width: `${lifestyleScore ?? 0}%` }}
                />
              </div>
            </div>

            <div>
              <div className="flex justify-between font-label-sm text-[11px] text-on-surface-variant mb-1">
                <span>Mục tiêu & Nhịp độ</span>
                <span className="text-on-surface">
                  {vibeScore !== null ? `${vibeScore}%` : '—'}
                </span>
              </div>
              <div className="w-full h-1.5 rounded-full bg-surface-container-highest overflow-hidden">
                <div
                  className="h-full rounded-full bg-tertiary-container"
                  style={{ width: `${vibeScore ?? 0}%` }}
                />
              </div>
            </div>
          </div>
        </div>

        {/* Điểm chung & Sở thích */}
        <div className="flex flex-col gap-2">
          <div className="flex items-center justify-between">
            <span className="font-label-md text-label-md text-on-surface">
              {sharedInterests.length > 0
                ? `Điểm Chung Nổi Bật (${sharedInterests.length})`
                : `Sở Thích Của ${partnerProfile.displayName}`}
            </span>
          </div>
          <div className="flex flex-wrap gap-1.5">
            {(partnerProfile.interests && partnerProfile.interests.length > 0
              ? partnerProfile.interests
              : ['Trò chuyện sâu sắc', 'Cà phê cuối tuần']
            ).map((interest) => {
              const isShared = sharedInterests.some(
                (s) => s.toLowerCase() === interest.toLowerCase()
              );
              return (
                <span
                  key={interest}
                  className={`px-3 py-1 rounded-full font-body-sm text-[12px] flex items-center gap-1 border ${
                    isShared
                      ? 'bg-secondary-container/15 text-secondary border-secondary/30 font-semibold'
                      : 'bg-surface-container-low text-on-surface-variant border-outline-variant/30'
                  }`}
                >
                  {isShared && (
                    <span className="material-symbols-outlined text-[13px] icon-filled">
                      auto_awesome
                    </span>
                  )}
                  <span>{interest}</span>
                </span>
              );
            })}
          </div>
        </div>

        {/* Khoảnh khắc hình ảnh đã chia sẻ trong phiên P2P */}
        <div className="flex flex-col gap-2">
          <div className="flex items-center justify-between">
            <span className="font-label-md text-label-md text-on-surface">
              Ảnh Đã Chia Sẻ P2P
            </span>
            <span className="font-label-sm text-[11px] text-outline">
              {sharedImages.length} ảnh
            </span>
          </div>
          {sharedImages.length > 0 ? (
            <div className="grid grid-cols-2 gap-2">
              {sharedImages.slice(-4).map((imgMsg) => (
                <SharedMediaThumb key={imgMsg.id} msg={imgMsg} />
              ))}
            </div>
          ) : (
            <div className="p-3 rounded-xl bg-surface-container-low border border-dashed border-outline-variant/50 text-center">
              <p className="font-body-sm text-[12px] text-on-surface-variant">
                Chưa có ảnh nào trong phiên này. Nhấn biểu tượng ảnh ở thanh chat để truyền tệp P2P trực tiếp!
              </p>
            </div>
          )}
        </div>

        {/* Chẩn đoán nút mạng P2P trực tiếp (TCP Chat / TCP File / UDP Presence) */}
        <div className="p-3.5 rounded-2xl bg-surface-container-low border border-outline-variant/30 space-y-1.5">
          <div className="flex items-center justify-between">
            <span className="font-label-sm text-[10.5px] uppercase tracking-wider text-outline flex items-center gap-1">
              <span className="material-symbols-outlined text-[14px] text-primary-container dark:text-primary">
                hub
              </span>
              Nút Mạng P2P LAN
            </span>
            <span
              className={`font-label-sm text-[10.5px] ${
                partnerOnline ? 'text-emerald-600 dark:text-emerald-400' : 'text-outline'
              }`}
            >
              {partnerOnline ? 'Trực tiếp' : 'Hàng đợi lưu tạm'}
            </span>
          </div>
          {effectivePartnerPeer ? (
            effectivePartnerPeer.lanIp === 'cloud-relay' ||
            effectivePartnerPeer.tcpChatPort === 0 ? (
              <p className="font-body-sm text-[11.5px] text-on-surface-variant">
                Đang sử dụng <b>Hybrid Cloud Relay (WebSocket + HTTPS)</b> do đối phương kết nối qua Internet không mở cổng LAN trực tiếp.
              </p>
            ) : (
              <div className="grid grid-cols-2 gap-1.5 font-body-sm text-[11.5px] text-on-surface-variant">
                <div className="bg-surface-container-lowest px-2.5 py-1.5 rounded-lg truncate">
                  IP: <b className="text-on-surface">{effectivePartnerPeer.lanIp}</b>
                </div>
                <div className="bg-surface-container-lowest px-2.5 py-1.5 rounded-lg truncate">
                  TCP Chat: <b className="text-on-surface">{effectivePartnerPeer.tcpChatPort}</b>
                </div>
                <div className="bg-surface-container-lowest px-2.5 py-1.5 rounded-lg truncate">
                  TCP File: <b className="text-on-surface">{effectivePartnerPeer.tcpFilePort}</b>
                </div>
                <div className="bg-surface-container-lowest px-2.5 py-1.5 rounded-lg truncate">
                  UDP: <b className="text-on-surface">{effectivePartnerPeer.udpPeerPort}</b>
                </div>
              </div>
            )
          ) : (
            <p className="font-body-sm text-[11.5px] text-on-surface-variant">
              Chưa ghi nhận địa chỉ Peer Agent của đối phương. Tin nhắn sẽ tự động chuyển khi họ mở ứng dụng.
            </p>
          )}
        </div>

        {/* Thông báo kết quả Báo cáo / Chặn */}
        {safetyFeedback && (
          <div
            className={`p-3 rounded-2xl font-body-sm text-body-sm border ${
              safetyFeedback.isError
                ? 'bg-error-container/60 text-on-error-container border-error/30'
                : 'bg-emerald-500/15 text-emerald-700 dark:text-emerald-300 border-emerald-500/30'
            }`}
          >
            {safetyFeedback.text}
          </div>
        )}

        {/* Biểu mẫu xác nhận Báo cáo hoặc Chặn */}
        {safetyModalMode && (
          <form
            onSubmit={handleSafetySubmit}
            className="p-3.5 rounded-2xl bg-surface-container border border-outline-variant/50 space-y-2.5 animate-fade-up"
          >
            <div className="flex items-center justify-between">
              <span className="font-label-md text-label-md text-error flex items-center gap-1">
                <span className="material-symbols-outlined text-[16px]">
                  {safetyModalMode === 'block'
                    ? 'block'
                    : safetyModalMode === 'unmatch'
                    ? 'heart_broken'
                    : 'flag'}
                </span>
                {safetyModalMode === 'block'
                  ? `Chặn ${partnerProfile.displayName}?`
                  : safetyModalMode === 'unmatch'
                  ? `Hủy ghép đôi & xóa lịch sử với ${partnerProfile.displayName}?`
                  : `Báo cáo ${partnerProfile.displayName}`}
              </span>
              <button
                type="button"
                onClick={() => setSafetyModalMode(null)}
                className="text-outline hover:text-on-surface"
              >
                <span className="material-symbols-outlined text-[16px]">close</span>
              </button>
            </div>
            {safetyModalMode !== 'unmatch' ? (
              <input
                type="text"
                value={safetyReason}
                onChange={(e) => setSafetyReason(e.target.value)}
                placeholder={
                  safetyModalMode === 'block'
                    ? 'Lý do chặn (tùy chọn)...'
                    : 'Mô tả hành vi không phù hợp...'
                }
                className="w-full bg-surface-container-lowest border border-outline-variant/50 rounded-xl px-3 py-2 font-body-sm text-body-sm text-on-surface placeholder:text-outline focus:outline-none focus:ring-2 focus:ring-error/30"
              />
            ) : (
              <p className="font-body-sm text-[12px] text-on-surface-variant">
                Hành động này sẽ xóa ngay toàn bộ lịch sử trò chuyện và tệp đính kèm trên server.
              </p>
            )}
            <div className="flex gap-2">
              <button
                type="button"
                onClick={() => setSafetyModalMode(null)}
                className="flex-1 py-2 rounded-full bg-surface-container-lowest text-on-surface-variant font-label-sm text-label-sm"
              >
                Hủy
              </button>
              <button
                type="submit"
                disabled={
                  reportMutation.isPending || blockMutation.isPending || unmatchMutation.isPending
                }
                className="flex-1 py-2 rounded-full bg-error text-on-error font-label-sm text-label-sm shadow-sm disabled:opacity-60"
              >
                {safetyModalMode === 'block'
                  ? 'Xác nhận chặn'
                  : safetyModalMode === 'unmatch'
                  ? 'Hủy ghép đôi'
                  : 'Gửi báo cáo'}
              </button>
            </div>
          </form>
        )}

        {/* Nút An toàn & Kiểm duyệt (Stitch 03_DESKTOP) */}
        <div className="mt-auto pt-2 flex flex-col gap-2">
          <button
            type="button"
            onClick={() => {
              setSafetyFeedback(null);
              setSafetyModalMode((prev) => (prev === 'unmatch' ? null : 'unmatch'));
            }}
            className="w-full min-h-[40px] py-2 rounded-full bg-surface-container-low hover:bg-error-container/50 text-on-surface-variant hover:text-error font-label-sm text-label-sm flex items-center justify-center gap-1.5 transition-colors border border-outline-variant/30"
          >
            <span className="material-symbols-outlined text-[16px]">heart_broken</span>
            <span>Hủy ghép đôi & Xóa lịch sử</span>
          </button>

          <div className="grid grid-cols-2 gap-2">
            <button
              type="button"
              onClick={() => {
                setSafetyFeedback(null);
                setSafetyModalMode((prev) => (prev === 'report' ? null : 'report'));
              }}
              className="min-h-[40px] py-2 rounded-full bg-surface-container-low hover:bg-error-container/50 text-on-surface-variant hover:text-error font-label-sm text-label-sm flex items-center justify-center gap-1.5 transition-colors border border-outline-variant/30"
            >
              <span className="material-symbols-outlined text-[16px]">flag</span>
              <span>Báo cáo</span>
            </button>

            <button
              type="button"
              onClick={() => {
                setSafetyFeedback(null);
                setSafetyModalMode((prev) => (prev === 'block' ? null : 'block'));
              }}
              className="min-h-[40px] py-2 rounded-full bg-surface-container-low hover:bg-error-container/50 text-on-surface-variant hover:text-error font-label-sm text-label-sm flex items-center justify-center gap-1.5 transition-colors border border-outline-variant/30"
            >
              <span className="material-symbols-outlined text-[16px]">block</span>
              <span>Chặn</span>
            </button>
          </div>
        </div>
      </div>
    );
  };

  return (
    <div className="max-w-[1440px] w-full mx-auto px-4 sm:px-6 lg:px-8 py-2 md:py-3">
      {/* =====================================================================
          DESKTOP STATUS & E2E/P2P HEADER STRIP (Stitch 03_DESKTOP)
          ===================================================================== */}
      <div className="hidden lg:flex items-center justify-between mb-3.5">
        <div className="flex items-center gap-2.5">
          <span className="font-label-sm text-label-sm text-on-surface-variant uppercase tracking-wider">
            Kênh Trò Chuyện Hybrid (LAN P2P & Cloud)
          </span>
          <span className="w-1 h-1 rounded-full bg-outline-variant" />
          <ConnectionStatusChip
            agentConnected={agentConnected}
            stompConnected={stompConnected}
            partnerOnline={partnerOnline}
            partnerHasLanDirect={partnerHasLanDirect}
          />
        </div>

        {partnerProfile && (
          <div className="flex items-center gap-2 text-on-surface-variant font-body-sm text-body-sm">
            <span>Đang mở phòng trò chuyện với</span>
            <strong className="text-on-surface font-headline-sm text-[15px]">
              {partnerProfile.displayName}
            </strong>
          </div>
        )}
      </div>

      {/* =====================================================================
          MOBILE TOP SEGMENTED VIEW SWITCHER (Stitch 14_MOBILE Nocturne Dark)
          ===================================================================== */}
      <div className="lg:hidden flex items-center justify-between py-1.5 mb-3">
        <div className="flex items-center gap-1 bg-surface-container-low p-1 rounded-full border border-outline-variant/30 shadow-inner">
          <button
            type="button"
            onClick={() => {
              setMobileTab('inbox');
              navigate('/messages');
            }}
            className={`px-4 py-1.5 rounded-full font-label-md text-label-md transition-all flex items-center gap-1.5 ${
              mobileTab === 'inbox'
                ? 'bg-primary-container text-on-primary-container shadow-sm'
                : 'text-on-surface-variant hover:text-on-surface'
            }`}
          >
            <span className="material-symbols-outlined text-[16px]">all_inbox</span>
            <span>Hộp Thư</span>
            {unreadThreadsCount > 0 && (
              <span className="w-2 h-2 rounded-full bg-secondary-container dark:bg-secondary inline-block" />
            )}
          </button>

          <button
            type="button"
            onClick={() => setMobileTab('chat')}
            className={`px-4 py-1.5 rounded-full font-label-md text-label-md transition-all flex items-center gap-1.5 ${
              mobileTab === 'chat'
                ? 'bg-primary-container text-on-primary-container shadow-sm'
                : 'text-on-surface-variant hover:text-on-surface'
            }`}
          >
            <span className="material-symbols-outlined text-[16px]">forum</span>
            <span>Đang Trò Chuyện</span>
          </button>
        </div>

        <button
          type="button"
          onClick={() => matchesQuery.refetch()}
          aria-label="Làm mới hội thoại"
          className="w-9 h-9 rounded-full bg-surface-container-high text-on-surface-variant hover:text-on-surface flex items-center justify-center transition-colors"
        >
          <span className="material-symbols-outlined text-[18px]">refresh</span>
        </button>
      </div>

      {/* =====================================================================
          MAIN 3-COLUMN WORKSPACE (PC 3 Cols / Mobile Segmented Switch)
          ===================================================================== */}
      <div className="grid grid-cols-12 gap-5 lg:h-[calc(100vh-176px)] lg:min-h-[560px]">
        {/* ===================================================================
            COLUMN 1: INBOX SIDEBAR + STORY CIRCLES (3 COLS XL / 4 COLS LG)
            =================================================================== */}
        <aside
          className={`col-span-12 lg:col-span-4 xl:col-span-3 flex-col bg-surface-container-lowest rounded-3xl p-4 shadow-editorial-card border border-outline-variant/30 overflow-hidden ${
            mobileTab === 'inbox' ? 'flex' : 'hidden lg:flex'
          }`}
        >
          {/* Header & Search */}
          <div className="flex flex-col gap-2.5 pb-2.5 border-b border-outline-variant/25">
            <div className="flex items-center justify-between">
              <h1 className="font-serif text-2xl font-semibold text-on-surface">Hộp Thư</h1>
              <div className="flex items-center gap-1.5">
                {unreadThreadsCount > 0 && (
                  <button
                    type="button"
                    onClick={markAllRead}
                    className="px-2.5 py-1 rounded-full bg-surface-container-low hover:bg-surface-container text-on-surface-variant hover:text-on-surface font-label-sm text-[11px] transition-colors"
                  >
                    Đã đọc tất cả
                  </button>
                )}
                <button
                  type="button"
                  onClick={() => matchesQuery.refetch()}
                  title="Làm mới danh sách"
                  className="w-8 h-8 rounded-full bg-surface-container-low flex items-center justify-center text-on-surface-variant hover:text-on-surface hover:bg-surface-container transition-colors"
                >
                  <span className="material-symbols-outlined text-[18px]">refresh</span>
                </button>
              </div>
            </div>

            {/* Ô tìm kiếm hội thoại */}
            <div className="relative flex items-center">
              <span className="material-symbols-outlined absolute left-3.5 text-outline text-[19px] pointer-events-none">
                search
              </span>
              <input
                type="text"
                value={searchQuery}
                onChange={(e) => setSearchQuery(e.target.value)}
                placeholder="Tìm theo tên hoặc nội dung..."
                className="w-full bg-surface-container-low text-on-surface placeholder:text-outline font-body-sm text-body-sm pl-10 pr-8 py-2.5 rounded-full border border-outline-variant/30 outline-none focus:bg-surface-container-lowest focus:ring-2 focus:ring-primary-container/25 transition-all"
              />
              {searchQuery && (
                <button
                  type="button"
                  onClick={() => setSearchQuery('')}
                  className="absolute right-3 text-outline hover:text-on-surface"
                >
                  <span className="material-symbols-outlined text-[16px]">close</span>
                </button>
              )}
            </div>

            {/* Category Filter Pills */}
            <div className="flex items-center gap-1.5 overflow-x-auto no-scrollbar pt-0.5">
              <button
                type="button"
                onClick={() => setInboxFilter('all')}
                className={`px-3 py-1 rounded-full font-label-sm text-label-sm whitespace-nowrap transition-all ${
                  inboxFilter === 'all'
                    ? 'bg-primary-container text-on-primary-container shadow-sm'
                    : 'bg-surface-container-low text-on-surface-variant hover:text-on-surface'
                }`}
              >
                Tất cả ({matches.length})
              </button>

              <button
                type="button"
                onClick={() => setInboxFilter('online')}
                className={`px-3 py-1 rounded-full font-label-sm text-label-sm whitespace-nowrap transition-all ${
                  inboxFilter === 'online'
                    ? 'bg-primary-container text-on-primary-container shadow-sm'
                    : 'bg-surface-container-low text-on-surface-variant hover:text-on-surface'
                }`}
              >
                Đang online ({onlineMatchesCount})
              </button>

              <button
                type="button"
                onClick={() => setInboxFilter('unread')}
                className={`px-3 py-1 rounded-full font-label-sm text-label-sm whitespace-nowrap transition-all ${
                  inboxFilter === 'unread'
                    ? 'bg-primary-container text-on-primary-container shadow-sm'
                    : 'bg-surface-container-low text-on-surface-variant hover:text-on-surface'
                }`}
              >
                Chưa đọc ({unreadThreadsCount})
              </button>
            </div>
          </div>

          {/* Tương Thích Mới — Horizontal Story Circles Rail (Stitch 03_DESKTOP & 14_MOBILE) */}
          <div className="py-3 border-b border-outline-variant/20">
            <div className="flex items-center justify-between mb-2">
              <span className="font-label-sm text-label-sm text-on-surface-variant uppercase tracking-wider flex items-center gap-1">
                <span className="material-symbols-outlined text-[15px] text-secondary">bolt</span>
                Tương Thích Mới ({matches.length})
              </span>
              <button
                type="button"
                onClick={() => navigate('/discover')}
                className="font-label-sm text-[11px] text-primary-container dark:text-primary hover:underline"
              >
                Khám phá thêm
              </button>
            </div>

            <div className="flex items-center gap-3 overflow-x-auto pb-1 no-scrollbar">
              {/* Nút Radar Tìm Mới */}
              <button
                type="button"
                onClick={() => navigate('/connect')}
                className="flex flex-col items-center gap-1 shrink-0 group"
              >
                <div className="w-14 h-14 rounded-full bg-secondary-container/20 border border-secondary/30 flex items-center justify-center text-secondary group-hover:scale-105 transition-transform">
                  <span className="material-symbols-outlined text-[24px]">radar</span>
                </div>
                <span className="font-label-sm text-[11px] text-on-surface-variant">Tìm mới</span>
              </button>

              {matches.slice(0, 8).map((m) => {
                const p = m.partnerProfile;
                const livePeer = peerPresenceByUserId[p.userId] || m.partnerPeer || p.peerNode;
                const isOnline = Boolean(livePeer?.online);
                const isSelected = selectedMatch?.matchId === m.matchId;
                const scorePct = normalizeCompatibilityPercent(p.compatibilityScore);

                return (
                  <button
                    key={`story-${m.matchId}`}
                    type="button"
                    onClick={() => handleSelectMatch(m)}
                    className="flex flex-col items-center gap-1 shrink-0 group text-center max-w-[64px]"
                  >
                    <div
                      className={`relative p-[2px] rounded-full transition-transform group-hover:scale-105 ${
                        isSelected || isOnline
                          ? 'bg-gradient-to-tr from-primary-container via-secondary-container to-tertiary-container'
                          : 'bg-surface-container-highest'
                      }`}
                    >
                      <div className="p-0.5 rounded-full bg-surface-container-lowest">
                        <AvatarFrame avatarUrl={p.avatarUrl} displayName={p.displayName} size={48} />
                      </div>
                      {isOnline ? (
                        <span className="absolute bottom-0 right-0.5 w-3.5 h-3.5 rounded-full bg-emerald-500 border-2 border-surface-container-lowest" />
                      ) : scorePct ? (
                        <span className="absolute -bottom-1 -right-0.5 px-1.5 py-0.5 rounded-full bg-surface-container-highest text-secondary font-label-sm text-[9px]">
                          {scorePct}%
                        </span>
                      ) : null}
                    </div>
                    <span
                      className={`font-label-sm text-[11px] truncate w-full ${
                        isSelected ? 'text-primary-container dark:text-primary' : 'text-on-surface'
                      }`}
                    >
                      {p.displayName}
                    </span>
                  </button>
                );
              })}
            </div>
          </div>

          {/* Danh sách cuộc hội thoại */}
          <div className="flex-1 overflow-y-auto pt-2.5 space-y-1.5 no-scrollbar">
            {filteredMatches.length === 0 ? (
              <div className="py-10 px-4 text-center">
                <p className="font-label-md text-label-md text-on-surface">
                  Không tìm thấy cuộc trò chuyện phù hợp
                </p>
                <p className="font-body-sm text-body-sm text-on-surface-variant mt-1">
                  Thử xóa từ khóa tìm kiếm hoặc chuyển sang bộ lọc Tất cả.
                </p>
              </div>
            ) : (
              filteredMatches.map((m) => {
                const p = m.partnerProfile;
                const livePeer = peerPresenceByUserId[p.userId] || m.partnerPeer || p.peerNode;
                const isOnline = Boolean(livePeer?.online);
                const isSelected = selectedMatch?.matchId === m.matchId;
                const msgList = messagesByPartner[p.userId] || [];
                const lastMsg = msgList[msgList.length - 1];
                const unread = unreadByPartner[p.userId] || 0;
                const isTyping = Boolean(typingByPartner[p.userId]);
                const scorePct = normalizeCompatibilityPercent(p.compatibilityScore);

                return (
                  <button
                    key={m.matchId}
                    type="button"
                    onClick={() => handleSelectMatch(m)}
                    className={`w-full relative flex items-center gap-3 p-3 rounded-2xl text-left transition-all ${
                      isSelected
                        ? 'bg-surface-container-low shadow-sm border border-primary-container/25'
                        : 'hover:bg-surface-container-low/70 border border-transparent'
                    }`}
                  >
                    {isSelected && (
                      <span className="absolute left-0 top-3 bottom-3 w-1 rounded-r-full bg-primary-container dark:bg-primary" />
                    )}

                    <div className="relative shrink-0">
                      <AvatarFrame avatarUrl={p.avatarUrl} displayName={p.displayName} size={48} />
                      <span
                        className={`absolute bottom-0 right-0 w-3 h-3 rounded-full border-2 border-surface-container-lowest ${
                          isOnline ? 'bg-emerald-500' : 'bg-surface-container-highest'
                        }`}
                      />
                    </div>

                    <div className="flex-1 min-w-0">
                      <div className="flex items-center justify-between gap-1">
                        <div className="flex items-center gap-1.5 min-w-0">
                          <span
                            className={`font-label-md text-label-md truncate ${
                              unread > 0 || isSelected
                                ? 'text-on-surface font-bold'
                                : 'text-on-surface'
                            }`}
                          >
                            {p.displayName}, {p.age}
                          </span>
                          {scorePct && (
                            <span className="px-1.5 py-0.5 rounded-full bg-secondary-container/20 text-secondary font-label-sm text-[10px] shrink-0">
                              {scorePct}%
                            </span>
                          )}
                        </div>
                        <span className="font-label-sm text-[10.5px] text-outline shrink-0">
                          {lastMsg ? lastMsg.time : isOnline ? 'Online' : ''}
                        </span>
                      </div>

                      <p
                        className={`font-body-sm text-body-sm truncate mt-0.5 ${
                          isTyping
                            ? 'text-emerald-600 dark:text-emerald-400 font-medium'
                            : unread > 0
                            ? 'text-on-surface font-semibold'
                            : 'text-on-surface-variant'
                        }`}
                      >
                        {isTyping
                          ? 'Đang nhập tin nhắn...'
                          : lastMsg
                          ? `${lastMsg.fromMe ? 'Bạn: ' : ''}${lastMsg.content}`
                          : isOnline
                          ? 'Đang trực tuyến • Nhấn để bắt đầu P2P'
                          : 'Đã ghép đôi • Gửi lời chào đầu tiên'}
                      </p>
                    </div>

                    {unread > 0 && (
                      <span className="min-w-[20px] h-5 px-1.5 rounded-full bg-primary-container text-on-primary-container font-label-sm text-[10px] flex items-center justify-center shrink-0 shadow-sm">
                        {unread}
                      </span>
                    )}
                  </button>
                );
              })
            )}
          </div>
        </aside>

        {/* ===================================================================
            COLUMN 2: MAIN P2P CHAT WORKSPACE (6 COLS XL / 8 COLS LG)
            =================================================================== */}
        <section
          className={`col-span-12 lg:col-span-8 xl:col-span-6 flex-col bg-surface-container-lowest rounded-3xl shadow-editorial-card border border-outline-variant/30 overflow-hidden h-[calc(100dvh-148px)] lg:h-auto lg:min-h-0 ${
            mobileTab === 'chat' ? 'flex' : 'hidden lg:flex'
          }`}
        >
          {partnerProfile ? (
            <>
              {/* Chat Header */}
              <header className="px-4 sm:px-6 py-3.5 bg-surface-container-low/80 backdrop-blur-md border-b border-outline-variant/25 flex items-center justify-between gap-3">
                <div className="flex items-center gap-3 min-w-0">
                  <button
                    type="button"
                    onClick={() => {
                      setMobileTab('inbox');
                      navigate('/messages');
                    }}
                    aria-label="Quay lại Hộp thư"
                    className="lg:hidden w-9 h-9 rounded-full bg-surface-container-lowest text-on-surface flex items-center justify-center border border-outline-variant/30 shrink-0"
                  >
                    <span className="material-symbols-outlined text-[20px]">arrow_back</span>
                  </button>

                  <div className="relative shrink-0">
                    <AvatarFrame
                      avatarUrl={partnerProfile.avatarUrl}
                      displayName={partnerProfile.displayName}
                      size={46}
                    />
                    <span
                      className={`absolute bottom-0 right-0 w-3.5 h-3.5 rounded-full border-2 border-surface-container-lowest ${
                        partnerOnline ? 'bg-emerald-500' : 'bg-outline'
                      }`}
                    />
                  </div>

                  <div className="min-w-0">
                    <div className="flex items-center gap-2 flex-wrap">
                      <h2 className="font-headline-sm text-headline-sm text-on-surface truncate">
                        {partnerProfile.displayName}, {partnerProfile.age}
                      </h2>
                      {compatPercent && (
                        <span className="hidden sm:inline-flex items-center gap-1 px-2 py-0.5 rounded-full bg-secondary-container/20 text-secondary font-label-sm text-[10.5px]">
                          <span className="material-symbols-outlined text-[12px] icon-filled">
                            favorite
                          </span>
                          {compatPercent}% Tương thích
                        </span>
                      )}
                    </div>
                    <div className="mt-0.5">
                      <ConnectionStatusChip
                        agentConnected={agentConnected}
                        stompConnected={stompConnected}
                        partnerOnline={partnerOnline}
                        partnerHasLanDirect={partnerHasLanDirect}
                        compact
                      />
                    </div>
                  </div>
                </div>

                {/* Action Toolbar: Reliable UDP Heart + TCP File Attach + Partner Inspector */}
                <div className="flex items-center gap-1.5 shrink-0">
                  <button
                    type="button"
                    onClick={() =>
                      sendHeartGreeting({
                        targetUserId: partnerProfile.userId,
                        targetDisplayName: partnerProfile.displayName,
                        myDisplayName: user?.profile?.displayName || user?.username || 'Bạn',
                        targetPeer: effectivePartnerPeer,
                      })
                    }
                    title="Gửi lời chào Thả Tim qua Reliable UDP"
                    className="h-10 px-3 sm:px-3.5 rounded-full bg-tertiary-container/15 hover:bg-tertiary-container text-tertiary dark:text-rose-400 hover:text-white font-label-sm text-label-sm flex items-center gap-1.5 transition-all border border-tertiary-container/25"
                  >
                    <span className="material-symbols-outlined text-[18px] icon-filled">
                      favorite
                    </span>
                    <span className="hidden sm:inline">Thả Tim</span>
                  </button>

                  <label
                    title="Truyền Ảnh / Tệp theo mảnh (Chunked TCP P2P)"
                    className="w-10 h-10 rounded-full bg-surface-container-lowest hover:bg-surface-container text-on-surface-variant hover:text-primary-container dark:hover:text-primary flex items-center justify-center cursor-pointer transition-colors border border-outline-variant/30"
                  >
                    <span className="material-symbols-outlined text-[20px]">
                      add_photo_alternate
                    </span>
                    <input type="file" className="hidden" onChange={handleFileChange} />
                  </label>

                  <button
                    type="button"
                    onClick={() => setInspectorOpen(true)}
                    title="Xem hồ sơ & An toàn"
                    className="xl:hidden w-10 h-10 rounded-full bg-surface-container-lowest hover:bg-surface-container text-on-surface-variant hover:text-on-surface flex items-center justify-center transition-colors border border-outline-variant/30"
                  >
                    <span className="material-symbols-outlined text-[20px]">account_circle</span>
                  </button>
                </div>
              </header>

              {/* Thanh tiến độ truyền Ảnh / Tệp Chunked TCP (Pause / Resume / Cancel) */}
              {transferList.length > 0 && (
                <div className="px-4 py-2.5 bg-surface-container-low border-b border-outline-variant/30 space-y-2">
                  {transferList.map((tr) => {
                    const barColor =
                      tr.status === 'PAUSED'
                        ? 'bg-secondary-container'
                        : tr.status === 'COMPLETED'
                        ? 'bg-emerald-500'
                        : tr.status === 'CANCELLED' || tr.status === 'FAILED'
                        ? 'bg-error'
                        : 'bg-primary-container';

                    return (
                      <div
                        key={tr.transferId}
                        className="p-3 rounded-2xl bg-surface-container-lowest border border-outline-variant/40 shadow-sm space-y-1.5"
                      >
                        <div className="flex items-center justify-between gap-2 flex-wrap">
                          <div className="flex items-center gap-2 min-w-0">
                            <span className="material-symbols-outlined text-[18px] text-primary-container dark:text-primary">
                              {tr.direction === 'OUTGOING' ? 'upload_file' : 'downloading'}
                            </span>
                            <span className="font-label-md text-label-md text-on-surface truncate">
                              {tr.direction === 'OUTGOING' ? 'Đang gửi' : 'Đang nhận'}:{' '}
                              {tr.fileName}
                            </span>
                            <span className="font-label-sm text-label-sm text-primary-container dark:text-secondary">
                              {tr.percent}%
                            </span>
                          </div>

                          <div className="flex items-center gap-1.5">
                            {tr.direction === 'OUTGOING' && tr.status === 'TRANSFERRING' && (
                              <button
                                type="button"
                                onClick={() => pauseFileTransfer(tr.transferId)}
                                className="px-2.5 py-1 rounded-full bg-surface-container-high hover:bg-surface-container-highest text-on-surface font-label-sm text-[11px]"
                              >
                                Tạm dừng
                              </button>
                            )}
                            {tr.direction === 'OUTGOING' && tr.status === 'PAUSED' && (
                              <button
                                type="button"
                                onClick={() => resumeFileTransfer(tr.transferId)}
                                className="px-2.5 py-1 rounded-full bg-primary-container text-on-primary-container font-label-sm text-[11px]"
                              >
                                Tiếp tục
                              </button>
                            )}
                            {tr.direction === 'OUTGOING' &&
                              (tr.status === 'TRANSFERRING' || tr.status === 'PAUSED') && (
                                <button
                                  type="button"
                                  onClick={() => cancelFileTransfer(tr.transferId)}
                                  className="px-2.5 py-1 rounded-full bg-error-container text-on-error-container font-label-sm text-[11px]"
                                >
                                  Hủy
                                </button>
                              )}
                            {(tr.status === 'COMPLETED' ||
                              tr.status === 'CANCELLED' ||
                              tr.status === 'FAILED') && (
                              <button
                                type="button"
                                onClick={() => removeTransferProgress(tr.transferId)}
                                className="px-2.5 py-1 rounded-full bg-surface-container-high text-on-surface-variant font-label-sm text-[11px]"
                              >
                                Đóng
                              </button>
                            )}
                          </div>
                        </div>

                        <div className="w-full h-2 rounded-full bg-surface-container-highest overflow-hidden">
                          <div
                            className={`h-full rounded-full transition-all duration-200 ${barColor}`}
                            style={{ width: `${tr.percent || 0}%` }}
                          />
                        </div>

                        <div className="flex items-center justify-between font-body-sm text-[11px] text-on-surface-variant">
                          <span>{tr.message}</span>
                          {tr.speedKBps > 0 && <span>{tr.speedKBps.toFixed(0)} KB/s</span>}
                        </div>
                      </div>
                    );
                  })}
                </div>
              )}

              {/* Message Timeline Canvas */}
              <div className="flex-1 p-4 sm:p-6 overflow-y-auto space-y-4 no-scrollbar bg-gradient-to-b from-surface/50 to-surface-container-lowest">
                {/* Match Date Pill + Nút tải lịch sử cũ hơn (Local-First -> Keyset Server) */}
                <div className="flex flex-col items-center gap-2">
                  <span className="px-4 py-1 rounded-full bg-surface-container-low border border-outline-variant/30 font-label-sm text-[11px] text-on-surface-variant">
                    Hai bạn đã kết nối • {formatMatchedDateLabel(selectedMatch?.matchedAt)}
                  </span>
                  {(currentCursor?.hasMoreLocal || currentCursor?.hasMoreServer) && (
                    <button
                      type="button"
                      disabled={loadingHistory}
                      onClick={handleLoadOlderMessages}
                      className="px-4 py-1.5 rounded-full bg-surface-container-low hover:bg-surface-container text-primary-container dark:text-primary font-label-sm text-[11.5px] border border-outline-variant/35 transition-colors disabled:opacity-50"
                    >
                      {loadingHistory
                        ? 'Đang tải lịch sử...'
                        : currentCursor?.hasMoreLocal
                        ? 'Tải tin cũ hơn (Kho cục bộ SQLite)'
                        : 'Tải tin cũ hơn từ Server (Keyset)'}
                    </button>
                  )}
                </div>

                {/* Smart Icebreaker Card (Stitch 03_DESKTOP & 14_MOBILE) */}
                {showIcebreaker && (
                  <div className="p-4 rounded-2xl bg-gradient-to-r from-surface-container-low via-surface-container to-surface-container-low border border-outline-variant/35 shadow-sm flex items-start gap-3">
                    <div className="w-9 h-9 rounded-full bg-secondary-container/20 text-secondary flex items-center justify-center shrink-0 mt-0.5">
                      <span className="material-symbols-outlined text-[20px]">psychology</span>
                    </div>
                    <div className="flex-1 min-w-0">
                      <div className="flex items-center justify-between gap-2">
                        <span className="font-label-md text-label-md text-secondary">
                          Gợi Ý Phá Băng matching.com
                        </span>
                        <button
                          type="button"
                          onClick={() => setShowIcebreaker(false)}
                          className="font-label-sm text-[11px] text-outline hover:text-on-surface"
                        >
                          Ẩn
                        </button>
                      </div>
                      <p className="font-body-sm text-body-sm text-on-surface-variant mt-1">
                        {icebreakerData.summary}
                      </p>
                      <div className="mt-2.5 flex flex-wrap gap-1.5">
                        {icebreakerData.prompts.slice(0, 2).map((prompt, idx) => (
                          <button
                            key={idx}
                            type="button"
                            onClick={() => handleInsertPrompt(prompt)}
                            className="px-3 py-1.5 rounded-full bg-surface-container-lowest hover:bg-primary-container hover:text-on-primary-container font-body-sm text-[12px] text-on-surface border border-outline-variant/35 transition-colors text-left"
                          >
                            “{prompt}”
                          </button>
                        ))}
                      </div>
                    </div>
                  </div>
                )}

                {/* Messages or Empty Conversation Prompt */}
                {currentMessages.length === 0 ? (
                  <div className="py-10 flex flex-col items-center text-center px-4">
                    <AvatarFrame
                      avatarUrl={partnerProfile.avatarUrl}
                      displayName={partnerProfile.displayName}
                      size={72}
                      className="mb-3 shadow-md"
                    />
                    <h3 className="font-serif text-xl font-semibold text-on-surface">
                      Bắt đầu trò chuyện với {partnerProfile.displayName}
                    </h3>
                    <p className="font-body-sm text-body-sm text-on-surface-variant max-w-md mt-1">
                      {agentConnected
                        ? 'Đang kết nối LAN P2P trực tiếp kèm đồng bộ lịch sử an toàn với máy chủ.'
                        : 'Đang trò chuyện qua Internet Cloud Relay (STOMP) kèm đồng bộ lịch sử & hàng đợi Offline.'}
                    </p>
                  </div>
                ) : (
                  currentMessages.map((msg) => {
                    if (msg.fromMe) {
                      return (
                        <div key={msg.id} className="flex items-end justify-end gap-2 animate-fade-up">
                          <div className="max-w-[82%] sm:max-w-[75%] space-y-1 flex flex-col items-end">
                            <div className="p-3.5 rounded-2xl rounded-br-sm bg-gradient-to-tr from-primary-container to-indigo-600 text-on-primary-container font-body-md text-body-md shadow-sm space-y-2 text-left">
                              <p className="whitespace-pre-wrap break-words">{msg.content}</p>
                              <ChatMediaAttachment msg={msg} fromMe />
                            </div>

                            <div className="flex items-center gap-1 pr-1 text-outline">
                              <span className="font-label-sm text-[10px]">{msg.time}</span>
                              {msg.deliveryState === 'DELIVERED_P2P' && (
                                <span
                                  className="material-symbols-outlined text-[14px] text-primary-container dark:text-secondary"
                                  title="Đã chuyển trực tiếp LAN P2P"
                                >
                                  done_all
                                </span>
                              )}
                              {msg.deliveryState === 'DELIVERED_CLOUD' && (
                                <span
                                  className="material-symbols-outlined text-[14px] text-sky-600 dark:text-sky-400"
                                  title="Đã gửi qua Cloud Relay & lưu trên Server"
                                >
                                  done_all
                                </span>
                              )}
                              {msg.deliveryState === 'SENDING' && (
                                <span
                                  className="material-symbols-outlined text-[14px]"
                                  title="Đang gửi..."
                                >
                                  done
                                </span>
                              )}
                              {msg.deliveryState === 'QUEUED_OFFLINE' && (
                                <span
                                  className="inline-flex items-center gap-0.5 font-label-sm text-[10px] text-secondary"
                                  title="Đã lưu SQLite Outbox & đồng bộ hàng đợi Offline trên Server"
                                >
                                  <span className="material-symbols-outlined text-[13px]">
                                    schedule
                                  </span>
                                  {msg.syncState === 'SYNCED' ? 'Đã lưu Server (Chờ online)' : 'Chờ online'}
                                </span>
                              )}
                              {msg.deliveryState === 'EXPIRED' && (
                                <span
                                  className="inline-flex items-center gap-0.5 font-label-sm text-[10px] text-error"
                                  title="Tin nhắn offline đã quá thời hạn TTL chưa thể giao"
                                >
                                  <span className="material-symbols-outlined text-[13px]">
                                    timer_off
                                  </span>
                                  Hết hạn giao
                                </span>
                              )}
                              {msg.serverId && partnerReadWatermark >= msg.serverId && (
                                <span className="font-label-sm text-[10px] text-primary-container dark:text-secondary ml-0.5">
                                  • Đã xem
                                </span>
                              )}
                            </div>
                          </div>
                        </div>
                      );
                    }

                    return (
                      <div key={msg.id} className="flex items-end gap-2.5 animate-fade-up">
                        <AvatarFrame
                          avatarUrl={partnerProfile.avatarUrl}
                          displayName={partnerProfile.displayName}
                          size={32}
                          className="mb-4"
                        />
                        <div className="max-w-[82%] sm:max-w-[75%] space-y-1">
                          <div className="p-3.5 rounded-2xl rounded-bl-sm bg-surface-container-low dark:bg-surface-container-high text-on-surface font-body-md text-body-md shadow-sm border border-outline-variant/25 space-y-2">
                            <p className="whitespace-pre-wrap break-words">{msg.content}</p>
                            <ChatMediaAttachment msg={msg} fromMe={false} />
                          </div>
                          <span className="font-label-sm text-[10px] text-outline pl-1 block">
                            {msg.time}
                          </span>
                        </div>
                      </div>
                    );
                  })
                )}

                {typingByPartner[partnerProfile.userId] && (
                  <div className="inline-flex items-center gap-2 px-3.5 py-2 rounded-full bg-surface-container-low border border-outline-variant/30">
                    <span className="w-2 h-2 rounded-full bg-emerald-500 animate-pulse" />
                    <span className="font-label-sm text-[11px] text-emerald-600 dark:text-emerald-400">
                      {partnerProfile.displayName} đang nhập tin nhắn...
                    </span>
                  </div>
                )}

                <div ref={messagesEndRef} />
              </div>

              {/* Composer Dock (Stitch 03_DESKTOP & 14_MOBILE) */}
              <div className="p-3.5 sm:p-4 bg-surface-container-lowest border-t border-outline-variant/25">
                <form onSubmit={handleSendSubmit} className="flex flex-col gap-2">
                  {/* Quick Reply Pills */}
                  <div className="flex items-center gap-2 overflow-x-auto no-scrollbar pb-0.5">
                    {icebreakerData.prompts.map((qPrompt, idx) => (
                      <button
                        key={`quick-${idx}`}
                        type="button"
                        onClick={() => dispatchMessageContent(qPrompt)}
                        className="px-3 py-1 rounded-full bg-surface-container-low hover:bg-surface-container text-on-surface-variant hover:text-on-surface font-label-sm text-[11px] whitespace-nowrap transition-colors border border-outline-variant/25"
                      >
                        ✨ {qPrompt.length > 44 ? `${qPrompt.slice(0, 44)}...` : qPrompt}
                      </button>
                    ))}
                  </div>

                  {/* Pill Input Bar */}
                  <div className="flex items-center gap-1.5 bg-surface-container-low dark:bg-surface-container-high rounded-full px-2 py-1.5 border border-outline-variant/35 focus-within:ring-2 focus-within:ring-primary-container/30 transition-all">
                    <label
                      title={
                        agentConnected
                          ? 'Gửi ảnh hoặc tệp qua LAN P2P TCP'
                          : 'Gửi ảnh hoặc tệp qua Cloud Relay (JPEG/PNG/WEBP/GIF/PDF/TXT, tối đa 10 MB)'
                      }
                      className="w-9 h-9 rounded-full flex items-center justify-center text-on-surface-variant hover:text-primary-container dark:hover:text-secondary hover:bg-surface-container-lowest cursor-pointer transition-colors shrink-0"
                    >
                      <span className="material-symbols-outlined text-[20px]">image</span>
                      <input
                        type="file"
                        accept="image/jpeg,image/png,image/webp,image/gif,.pdf,.txt"
                        className="hidden"
                        onChange={handleFileChange}
                      />
                    </label>

                    <button
                      type="button"
                      onClick={() =>
                        sendHeartGreeting({
                          targetUserId: partnerProfile.userId,
                          targetDisplayName: partnerProfile.displayName,
                          myDisplayName: user?.profile?.displayName || user?.username || 'Bạn',
                          targetPeer: effectivePartnerPeer,
                        })
                      }
                      title="Thả tim nhanh (Reliable UDP)"
                      className="w-9 h-9 rounded-full flex items-center justify-center text-tertiary hover:bg-surface-container-lowest transition-colors shrink-0"
                    >
                      <span className="material-symbols-outlined text-[20px] icon-filled">
                        favorite
                      </span>
                    </button>

                    <input
                      ref={inputRef}
                      type="text"
                      maxLength={2000}
                      value={chatInput}
                      onChange={(e) => handleInputChange(e.target.value)}
                      placeholder={`Nhập tin nhắn chân thành tới ${partnerProfile.displayName}...`}
                      className="flex-1 min-w-0 bg-transparent text-on-surface placeholder:text-outline font-body-md text-body-md px-2 py-2 outline-none"
                    />

                    <button
                      type="submit"
                      disabled={!chatInput.trim()}
                      className="h-10 px-4 sm:px-5 rounded-full bg-primary-container hover:bg-primary text-on-primary-container font-label-md text-label-md flex items-center gap-1.5 shadow-sm disabled:opacity-50 transition-all shrink-0"
                    >
                      <span className="hidden sm:inline">Gửi</span>
                      <span className="material-symbols-outlined text-[18px]">send</span>
                    </button>
                  </div>
                </form>
              </div>
            </>
          ) : (
            <div className="flex-1 flex items-center justify-center p-8 text-center text-on-surface-variant">
              Chọn một cuộc hội thoại ở Hộp thư bên trái để bắt đầu trò chuyện.
            </div>
          )}
        </section>

        {/* ===================================================================
            COLUMN 3: PARTNER INSPECTOR & SAFETY (3 COLS XL ON DESKTOP)
            =================================================================== */}
        <aside className="hidden xl:flex xl:col-span-3 flex-col bg-surface-container-lowest rounded-3xl p-4 shadow-editorial-card border border-outline-variant/30 overflow-y-auto no-scrollbar">
          {renderPartnerInspectorContent()}
        </aside>
      </div>

      {/* =====================================================================
          SLIDE-OVER PARTNER INSPECTOR DRAWER FOR < XL (TABLET & MOBILE)
          ===================================================================== */}
      {inspectorOpen && partnerProfile && (
        <div className="xl:hidden fixed inset-0 z-50 flex justify-end bg-black/50 backdrop-blur-sm animate-fade-up">
          <div className="w-full max-w-sm bg-surface-container-lowest h-full p-5 overflow-y-auto shadow-2xl border-l border-outline-variant/40 flex flex-col gap-4">
            <div className="flex items-center justify-between pb-2 border-b border-outline-variant/30">
              <span className="font-headline-sm text-headline-sm text-on-surface">
                Thông Tin Kết Nối & An Toàn
              </span>
              <button
                type="button"
                onClick={() => setInspectorOpen(false)}
                className="w-9 h-9 rounded-full bg-surface-container-low flex items-center justify-center text-on-surface-variant hover:text-on-surface"
              >
                <span className="material-symbols-outlined text-[20px]">close</span>
              </button>
            </div>
            {renderPartnerInspectorContent()}
          </div>
        </div>
      )}
    </div>
  );
};
