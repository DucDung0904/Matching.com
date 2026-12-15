import { create } from 'zustand';
import {
  ChatMessageItem,
  DeliveryState,
  FileTransferProgress,
  KeysetHistoryResponseDto,
  PeerNodeDto,
  ServerSyncState,
} from '../../shared/api/types';
import { PeerAgentClient } from '../../shared/api/peerAgentClient';

export interface PartnerHistoryCursor {
  localLoaded: boolean;
  hasMoreLocal: boolean;
  oldestLocalSentAt: number | null;
  hasMoreServer: boolean;
  oldestServerId: number | null;
}

interface P2PState {
  stompConnected: boolean;
  agentConnected: boolean;
  peerPresenceByUserId: Record<number, PeerNodeDto>;
  messagesByPartner: Record<number, ChatMessageItem[]>;
  conversationIdByPartner: Record<number, number>;
  historyCursorByPartner: Record<number, PartnerHistoryCursor>;
  partnerReadWatermarkByPartner: Record<number, number>;
  unreadByPartner: Record<number, number>;
  activeChatPartnerId: number | null;
  typingByPartner: Record<number, boolean>;
  activeTransfers: Record<string, FileTransferProgress>;
  agentClient: PeerAgentClient | null;

  setStompConnected: (connected: boolean) => void;
  setAgentConnected: (connected: boolean) => void;
  setAgentClient: (client: PeerAgentClient | null) => void;
  setActiveChatPartnerId: (partnerUserId: number | null) => void;
  markPartnerRead: (partnerUserId: number) => void;
  markAllRead: () => void;
  upsertPeerPresence: (peer: PeerNodeDto) => void;
  appendMessage: (partnerUserId: number, msg: ChatMessageItem) => void;
  mergeMessages: (partnerUserId: number, incoming: ChatMessageItem[], countUnread?: boolean) => void;
  mergeServerHistoryPage: (
    partnerUserId: number,
    page: KeysetHistoryResponseDto,
    myUserId: number
  ) => void;
  updateMessageDelivery: (messageId: string, state: DeliveryState) => void;
  markMessagesServerSynced: (
    items: Array<{ clientMsgId: string; serverId: number; conversationId: number }>
  ) => void;
  setPartnerTyping: (partnerUserId: number, typing: boolean) => void;
  upsertTransferProgress: (progress: FileTransferProgress) => void;
  removeTransferProgress: (transferId: string) => void;
  removePartnerChatState: (partnerUserId: number) => void;
  handleIncomingAgentEvent: (evt: Record<string, unknown>, currentUserId?: number) => void;

  requestLocalHistory: (partnerUserId: number, beforeSentAt?: number | null, limit?: number) => boolean;
  sendReadWatermark: (params: {
    partnerUserId: number;
    targetPeer: PeerNodeDto | null;
    conversationId?: number;
    lastReadServerId?: number;
    lastReadClientMsgId?: string;
  }) => void;
  sendTextMessage: (params: {
    targetUserId: number;
    targetPeer: PeerNodeDto | null;
    content: string;
    conversationId?: number;
  }) => void;
  sendTypingSignal: (params: {
    targetUserId: number;
    targetPeer: PeerNodeDto | null;
    typing: boolean;
    charCount: number;
  }) => void;
  sendHeartGreeting: (params: {
    targetUserId: number;
    targetDisplayName: string;
    myDisplayName: string;
    targetPeer: PeerNodeDto | null;
  }) => void;
  sendFile: (params: {
    targetUserId: number;
    targetPeer: PeerNodeDto | null;
    file: File;
  }) => void;
  pauseFileTransfer: (transferId: string) => void;
  resumeFileTransfer: (transferId: string) => void;
  cancelFileTransfer: (transferId: string) => void;
  resetP2PState: () => void;
}

const typingAutoClearTimers = new Map<number, number>();

function clearTypingAutoTimer(partnerUserId: number): void {
  const existing = typingAutoClearTimers.get(partnerUserId);
  if (existing !== undefined) {
    window.clearTimeout(existing);
    typingAutoClearTimers.delete(partnerUserId);
  }
}

function clearAllTypingAutoTimers(): void {
  for (const handle of typingAutoClearTimers.values()) {
    window.clearTimeout(handle);
  }
  typingAutoClearTimers.clear();
}

function formatTimeLabel(epochMs?: number): string {
  const d = epochMs && epochMs > 0 ? new Date(epochMs) : new Date();
  return d.toLocaleTimeString('vi-VN', { hour: '2-digit', minute: '2-digit' });
}

export function generateClientMsgId(): string {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID();
  }
  const hex = () => Math.floor((1 + Math.random()) * 0x10000).toString(16).slice(1);
  return `${hex()}${hex()}-${hex()}-4${hex().slice(1)}-a${hex().slice(1)}-${hex()}${hex()}${hex()}`;
}

function mergeAndSortMessages(
  existing: ChatMessageItem[],
  incoming: ChatMessageItem[]
): { merged: ChatMessageItem[]; addedPartnerCount: number } {
  const byId = new Map<string, ChatMessageItem>();
  for (const m of existing) {
    byId.set(m.id, m);
  }

  let addedPartnerCount = 0;
  for (const m of incoming) {
    const prev = byId.get(m.id);
    if (!prev) {
      byId.set(m.id, m);
      if (!m.fromMe) addedPartnerCount++;
    } else {
      byId.set(m.id, {
        ...prev,
        ...m,
        fileUrl: m.fileUrl || prev.fileUrl,
        fileName: m.fileName || prev.fileName,
        isImage: m.isImage ?? prev.isImage,
        serverId: m.serverId ?? prev.serverId,
        conversationId: m.conversationId ?? prev.conversationId,
        syncState: m.syncState || prev.syncState,
        deliveryState:
          prev.deliveryState === 'DELIVERED_P2P' ? 'DELIVERED_P2P' : m.deliveryState || prev.deliveryState,
      });
    }
  }

  const merged = Array.from(byId.values()).sort((a, b) => {
    const ta = a.sentAt || 0;
    const tb = b.sentAt || 0;
    if (ta !== tb) return ta - tb;
    const sa = a.serverId || 0;
    const sb = b.serverId || 0;
    if (sa !== sb) return sa - sb;
    return a.id.localeCompare(b.id);
  });

  return { merged, addedPartnerCount };
}

export const useP2PStore = create<P2PState>((set, get) => ({
  stompConnected: false,
  agentConnected: false,
  peerPresenceByUserId: {},
  messagesByPartner: {},
  conversationIdByPartner: {},
  historyCursorByPartner: {},
  partnerReadWatermarkByPartner: {},
  unreadByPartner: {},
  activeChatPartnerId: null,
  typingByPartner: {},
  activeTransfers: {},
  agentClient: null,

  setStompConnected: (connected) => set({ stompConnected: connected }),
  setAgentConnected: (connected) => set({ agentConnected: connected }),
  setAgentClient: (client) => set({ agentClient: client }),

  setActiveChatPartnerId: (partnerUserId) =>
    set((state) => {
      if (!partnerUserId) {
        return { activeChatPartnerId: null };
      }
      const nextUnread = { ...state.unreadByPartner };
      delete nextUnread[partnerUserId];
      return {
        activeChatPartnerId: partnerUserId,
        unreadByPartner: nextUnread,
      };
    }),

  markPartnerRead: (partnerUserId) =>
    set((state) => {
      if (!state.unreadByPartner[partnerUserId]) return state;
      const next = { ...state.unreadByPartner };
      delete next[partnerUserId];
      return { unreadByPartner: next };
    }),

  markAllRead: () => set({ unreadByPartner: {} }),

  upsertPeerPresence: (peer) =>
    set((state) => ({
      peerPresenceByUserId: {
        ...state.peerPresenceByUserId,
        [peer.userId]: peer,
      },
    })),

  appendMessage: (partnerUserId, msg) =>
    get().mergeMessages(partnerUserId, [msg], true),

  mergeMessages: (partnerUserId, incoming, countUnread = false) =>
    set((state) => {
      const existing = state.messagesByPartner[partnerUserId] || [];
      const { merged, addedPartnerCount } = mergeAndSortMessages(existing, incoming);
      const shouldCountUnread =
        countUnread && addedPartnerCount > 0 && state.activeChatPartnerId !== partnerUserId;
      const nextUnread = shouldCountUnread
        ? {
            ...state.unreadByPartner,
            [partnerUserId]: (state.unreadByPartner[partnerUserId] || 0) + addedPartnerCount,
          }
        : state.unreadByPartner;

      let convId = state.conversationIdByPartner[partnerUserId];
      for (const item of incoming) {
        if (item.conversationId && item.conversationId > 0) {
          convId = item.conversationId;
        }
      }

      return {
        messagesByPartner: {
          ...state.messagesByPartner,
          [partnerUserId]: merged,
        },
        conversationIdByPartner: convId
          ? { ...state.conversationIdByPartner, [partnerUserId]: convId }
          : state.conversationIdByPartner,
        unreadByPartner: nextUnread,
      };
    }),

  mergeServerHistoryPage: (partnerUserId, page, myUserId) =>
    set((state) => {
      const mapped: ChatMessageItem[] = page.messages.map((m) => ({
        id: m.clientMsgId,
        serverId: m.id,
        conversationId: m.conversationId,
        fromMe: m.senderId === myUserId,
        content: m.body,
        time: formatTimeLabel(m.sentAtEpochMs),
        sentAt: m.sentAtEpochMs,
        deliveryState: 'DELIVERED_P2P',
        syncState: 'SYNCED',
        mediaRef: m.mediaRef || undefined,
        mediaMime: m.mediaMime || undefined,
        mediaSize: m.mediaSize || undefined,
        sha256: m.mediaSha256 || undefined,
        isImage: Boolean(m.mediaMime && m.mediaMime.startsWith('image/')),
      }));

      const existing = state.messagesByPartner[partnerUserId] || [];
      const { merged } = mergeAndSortMessages(existing, mapped);
      const prevCursor = state.historyCursorByPartner[partnerUserId] || {
        localLoaded: false,
        hasMoreLocal: false,
        oldestLocalSentAt: null,
        hasMoreServer: true,
        oldestServerId: null,
      };

      return {
        messagesByPartner: {
          ...state.messagesByPartner,
          [partnerUserId]: merged,
        },
        conversationIdByPartner: {
          ...state.conversationIdByPartner,
          [partnerUserId]: page.conversationId,
        },
        partnerReadWatermarkByPartner: {
          ...state.partnerReadWatermarkByPartner,
          [partnerUserId]: Math.max(
            state.partnerReadWatermarkByPartner[partnerUserId] || 0,
            page.partnerLastReadMessageId || 0
          ),
        },
        historyCursorByPartner: {
          ...state.historyCursorByPartner,
          [partnerUserId]: {
            ...prevCursor,
            hasMoreServer: page.hasMore,
            oldestServerId:
              page.nextBeforeId !== null
                ? prevCursor.oldestServerId !== null
                  ? Math.min(prevCursor.oldestServerId, page.nextBeforeId)
                  : page.nextBeforeId
                : prevCursor.oldestServerId,
          },
        },
      };
    }),

  updateMessageDelivery: (messageId, deliveryState) =>
    set((state) => {
      const updatedMap: Record<number, ChatMessageItem[]> = {};
      for (const [uidStr, list] of Object.entries(state.messagesByPartner)) {
        const uid = Number(uidStr);
        updatedMap[uid] = list.map((m) =>
          m.id === messageId
            ? {
                ...m,
                deliveryState,
                syncState: deliveryState === 'EXPIRED' ? 'EXPIRED' : m.syncState,
              }
            : m
        );
      }
      return { messagesByPartner: updatedMap };
    }),

  markMessagesServerSynced: (items) =>
    set((state) => {
      if (!items || items.length === 0) return state;
      const byClientId = new Map(items.map((it) => [it.clientMsgId, it]));
      const updatedMap: Record<number, ChatMessageItem[]> = {};
      const nextConvByPartner = { ...state.conversationIdByPartner };

      for (const [uidStr, list] of Object.entries(state.messagesByPartner)) {
        const uid = Number(uidStr);
        updatedMap[uid] = list.map((m) => {
          const hit = byClientId.get(m.id);
          if (!hit) return m;
          if (hit.conversationId > 0) {
            nextConvByPartner[uid] = hit.conversationId;
          }
          return {
            ...m,
            serverId: hit.serverId,
            conversationId: hit.conversationId,
            syncState: 'SYNCED' as ServerSyncState,
          };
        });
      }
      return {
        messagesByPartner: updatedMap,
        conversationIdByPartner: nextConvByPartner,
      };
    }),

  setPartnerTyping: (partnerUserId, typing) => {
    clearTypingAutoTimer(partnerUserId);
    if (typing) {
      const handle = window.setTimeout(() => {
        typingAutoClearTimers.delete(partnerUserId);
        set((state) => ({
          typingByPartner: {
            ...state.typingByPartner,
            [partnerUserId]: false,
          },
        }));
      }, 3000);
      typingAutoClearTimers.set(partnerUserId, handle);
    }
    set((state) => ({
      typingByPartner: {
        ...state.typingByPartner,
        [partnerUserId]: typing,
      },
    }));
  },

  upsertTransferProgress: (progress) =>
    set((state) => ({
      activeTransfers: {
        ...state.activeTransfers,
        [progress.transferId]: progress,
      },
    })),

  removeTransferProgress: (transferId) =>
    set((state) => {
      const next = { ...state.activeTransfers };
      delete next[transferId];
      return { activeTransfers: next };
    }),

  removePartnerChatState: (partnerUserId) =>
    set((state) => {
      const nextMsgs = { ...state.messagesByPartner };
      const nextConv = { ...state.conversationIdByPartner };
      const nextCursor = { ...state.historyCursorByPartner };
      const nextUnread = { ...state.unreadByPartner };
      delete nextMsgs[partnerUserId];
      delete nextConv[partnerUserId];
      delete nextCursor[partnerUserId];
      delete nextUnread[partnerUserId];
      return {
        messagesByPartner: nextMsgs,
        conversationIdByPartner: nextConv,
        historyCursorByPartner: nextCursor,
        unreadByPartner: nextUnread,
      };
    }),

  handleIncomingAgentEvent: (evt, currentUserId) => {
    const type = String(evt.type || '');
    const myUserId = currentUserId || 0;
    const targetUserId = Number(evt.targetUserId || 0);

    if (type === 'P2P_CHAT_RECEIVED') {
      const senderUserId = Number(evt.senderUserId || 0);
      if (senderUserId <= 0 || (myUserId > 0 && senderUserId === myUserId)) return;
      if (targetUserId > 0 && myUserId > 0 && targetUserId !== myUserId) return;

      const sentAt = Number(evt.sentAt || Date.now());
      get().setPartnerTyping(senderUserId, false);
      get().appendMessage(senderUserId, {
        id: String(evt.clientMsgId || evt.messageId || generateClientMsgId()),
        conversationId: evt.conversationId ? Number(evt.conversationId) : undefined,
        fromMe: false,
        content: String(evt.content || ''),
        time: formatTimeLabel(sentAt),
        sentAt,
        deliveryState: 'DELIVERED_P2P',
        syncState: 'SYNCED',
        mediaRef: evt.mediaRef ? String(evt.mediaRef) : undefined,
      });
    } else if (type === 'P2P_CHAT_OFFLINE_PULLED') {
      const partnerUserId = Number(evt.partnerUserId || 0);
      if (partnerUserId <= 0) return;
      const sentAt = Number(evt.sentAt || Date.now());
      const fromMe = Boolean(evt.fromMe);
      get().mergeMessages(
        partnerUserId,
        [
          {
            id: String(evt.clientMsgId || evt.messageId || generateClientMsgId()),
            serverId: evt.serverId ? Number(evt.serverId) : undefined,
            conversationId: evt.conversationId ? Number(evt.conversationId) : undefined,
            fromMe,
            content: String(evt.content || ''),
            time: formatTimeLabel(sentAt),
            sentAt,
            deliveryState: 'DELIVERED_P2P',
            syncState: 'SYNCED',
            mediaRef: evt.mediaRef ? String(evt.mediaRef) : undefined,
            mediaMime: evt.mediaMime ? String(evt.mediaMime) : undefined,
            mediaSize: evt.mediaSize ? Number(evt.mediaSize) : undefined,
            sha256: evt.mediaSha256 ? String(evt.mediaSha256) : undefined,
          },
        ],
        !fromMe
      );
    } else if (type === 'LOCAL_HISTORY_RESULT') {
      const partnerUserId = Number(evt.partnerUserId || 0);
      if (partnerUserId <= 0) return;
      const rawMessages = Array.isArray(evt.messages)
        ? (evt.messages as Array<Record<string, unknown>>)
        : [];
      const mapped: ChatMessageItem[] = rawMessages.map((m) => {
        const sentAt = Number(m.sentAt || Date.now());
        const p2pState = String(m.p2pState || 'DELIVERED_P2P');
        const syncState = (String(m.syncState || 'UNSYNCED') as ServerSyncState);
        return {
          id: String(m.clientMsgId || m.messageId),
          serverId: m.serverId ? Number(m.serverId) : undefined,
          conversationId: m.conversationId ? Number(m.conversationId) : undefined,
          fromMe: Boolean(m.fromMe),
          content: String(m.content || ''),
          time: formatTimeLabel(sentAt),
          sentAt,
          deliveryState:
            syncState === 'EXPIRED'
              ? 'EXPIRED'
              : p2pState === 'QUEUED_OFFLINE'
              ? 'QUEUED_OFFLINE'
              : p2pState === 'PENDING'
              ? 'SENDING'
              : 'DELIVERED_P2P',
          syncState,
          mediaRef: m.mediaRef ? String(m.mediaRef) : undefined,
          mediaMime: m.mediaMime ? String(m.mediaMime) : undefined,
          mediaSize: m.mediaSize ? Number(m.mediaSize) : undefined,
        };
      });

      get().mergeMessages(partnerUserId, mapped, false);
      set((state) => {
        const prev = state.historyCursorByPartner[partnerUserId] || {
          localLoaded: false,
          hasMoreLocal: false,
          oldestLocalSentAt: null,
          hasMoreServer: true,
          oldestServerId: null,
        };
        const oldestLocalSentAt = evt.oldestSentAt ? Number(evt.oldestSentAt) : prev.oldestLocalSentAt;
        const oldestServerId = evt.oldestServerId ? Number(evt.oldestServerId) : prev.oldestServerId;
        return {
          historyCursorByPartner: {
            ...state.historyCursorByPartner,
            [partnerUserId]: {
              ...prev,
              localLoaded: true,
              hasMoreLocal: Boolean(evt.hasMoreLocal),
              oldestLocalSentAt,
              oldestServerId:
                oldestServerId !== null && prev.oldestServerId !== null
                  ? Math.min(oldestServerId, prev.oldestServerId)
                  : oldestServerId ?? prev.oldestServerId,
            },
          },
        };
      });
    } else if (type === 'P2P_CHAT_BATCH_SYNCED') {
      const rawItems = Array.isArray(evt.acceptedItems)
        ? (evt.acceptedItems as Array<Record<string, unknown>>)
        : [];
      const mapped = rawItems
        .map((it) => ({
          clientMsgId: String(it.clientMsgId || ''),
          serverId: Number(it.serverId || 0),
          conversationId: Number(it.conversationId || 0),
        }))
        .filter((it) => it.clientMsgId && it.serverId > 0);
      get().markMessagesServerSynced(mapped);
    } else if (type === 'P2P_CHAT_ACK') {
      const msgId = String(evt.clientMsgId || evt.messageId || '');
      if (msgId) {
        get().updateMessageDelivery(msgId, 'DELIVERED_P2P');
      }
    } else if (type === 'P2P_CHAT_QUEUED_OFFLINE') {
      const msgId = String(evt.clientMsgId || evt.messageId || '');
      if (msgId) {
        get().updateMessageDelivery(msgId, 'QUEUED_OFFLINE');
      }
    } else if (type === 'P2P_CHAT_EXPIRED') {
      const msgId = String(evt.clientMsgId || '');
      if (msgId) {
        get().updateMessageDelivery(msgId, 'EXPIRED');
      }
    } else if (type === 'P2P_READ_RECEIPT') {
      const readerId = Number(evt.readerUserId || 0);
      const readServerId = Number(evt.lastReadServerId || 0);
      if (readerId > 0 && readServerId > 0) {
        set((state) => ({
          partnerReadWatermarkByPartner: {
            ...state.partnerReadWatermarkByPartner,
            [readerId]: Math.max(state.partnerReadWatermarkByPartner[readerId] || 0, readServerId),
          },
        }));
      }
    } else if (type === 'P2P_UDP_TYPING') {
      const senderUserId = Number(evt.senderUserId || 0);
      const isTyping = Boolean(evt.typing);
      if (senderUserId <= 0 || (myUserId > 0 && senderUserId === myUserId)) return;
      if (targetUserId > 0 && myUserId > 0 && targetUserId !== myUserId) return;

      get().setPartnerTyping(senderUserId, isTyping);
    } else if (type === 'P2P_RELIABLE_UDP_RECEIVED') {
      const senderUserId = Number(evt.senderUserId || 0);
      if (senderUserId <= 0 || (myUserId > 0 && senderUserId === myUserId)) return;

      const sentAt = Date.now();
      get().appendMessage(senderUserId, {
        id: `heart-in-${evt.seq || sentAt}`,
        fromMe: false,
        content: `❤️ ${String(evt.note || '')}`,
        time: formatTimeLabel(sentAt),
        sentAt,
        deliveryState: 'DELIVERED_P2P',
      });
    } else if (type === 'P2P_FILE_PROGRESS') {
      const progress: FileTransferProgress = {
        transferId: String(evt.transferId || ''),
        direction: (evt.direction as 'OUTGOING' | 'INCOMING') || 'INCOMING',
        partnerUserId: Number(evt.partnerUserId || 0),
        fileName: String(evt.fileName || ''),
        chunkIndex: Number(evt.chunkIndex || 0),
        totalChunks: Number(evt.totalChunks || 1),
        fileSize: Number(evt.fileSize || 0),
        percent: Number(evt.percent || 0),
        speedKBps: Number(evt.speedKBps || 0),
        status: (evt.status as FileTransferProgress['status']) || 'TRANSFERRING',
        message: String(evt.message || ''),
        sha256: evt.sha256 ? String(evt.sha256) : undefined,
      };
      get().upsertTransferProgress(progress);
    } else if (type === 'P2P_FILE_RECEIVED') {
      const senderUserId = Number(evt.senderUserId || 0);
      const transferId = String(evt.transferId || `file-${Date.now()}`);
      const fileName = String(evt.fileName || 'file');
      const mimeType = String(evt.mimeType || '');
      const fileSize = Number(evt.fileSize || 0);
      const isImage = mimeType.startsWith('image/');
      const dataUrl = evt.dataUrl ? String(evt.dataUrl) : undefined;
      const sentAt = Date.now();

      if (senderUserId > 0 && (myUserId === 0 || senderUserId !== myUserId)) {
        get().appendMessage(senderUserId, {
          id: transferId,
          fromMe: false,
          content: isImage
            ? `Đã gửi ảnh: ${fileName}`
            : `Đã gửi tệp: ${fileName} (${Math.max(1, Math.round(fileSize / 1024))} KB)`,
          time: formatTimeLabel(sentAt),
          sentAt,
          deliveryState: 'DELIVERED_P2P',
          fileUrl: dataUrl,
          fileName,
          isImage,
          sha256: evt.sha256 ? String(evt.sha256) : undefined,
        });
      }
      get().removeTransferProgress(transferId);
    }
  },

  requestLocalHistory: (partnerUserId, beforeSentAt = null, limit = 30) => {
    const client = get().agentClient;
    if (!client) return false;
    return client.send({
      type: 'LOCAL_HISTORY_LOAD',
      partnerUserId,
      beforeSentAt: beforeSentAt || 0,
      limit,
    });
  },

  sendReadWatermark: ({
    partnerUserId,
    targetPeer,
    conversationId,
    lastReadServerId,
    lastReadClientMsgId,
  }) => {
    const client = get().agentClient;
    if (!client) return;
    client.send({
      type: 'CHAT_MARK_READ',
      partnerUserId,
      targetIp: targetPeer?.lanIp || '',
      targetTcpPort: targetPeer?.tcpChatPort || 0,
      conversationId: conversationId || 0,
      lastReadServerId: lastReadServerId || 0,
      lastReadClientMsgId: lastReadClientMsgId || '',
    });
  },

  sendTextMessage: ({ targetUserId, targetPeer, content, conversationId }) => {
    const client = get().agentClient;
    const clientMsgId = generateClientMsgId();
    const sentAt = Date.now();
    const targetIp = targetPeer?.lanIp || '';
    const targetTcpPort = targetPeer?.tcpChatPort || 0;
    const effectiveConvId = conversationId || get().conversationIdByPartner[targetUserId];

    const sent = client?.send({
      type: 'P2P_CHAT_SEND',
      messageId: clientMsgId,
      clientMsgId,
      conversationId: effectiveConvId || 0,
      targetUserId,
      targetIp,
      targetTcpPort,
      msgType: 1,
      content,
      sentAt,
    });

    get().appendMessage(targetUserId, {
      id: clientMsgId,
      conversationId: effectiveConvId,
      fromMe: true,
      content,
      time: formatTimeLabel(sentAt),
      sentAt,
      deliveryState: sent ? 'SENDING' : 'QUEUED_OFFLINE',
      syncState: 'UNSYNCED',
    });
  },

  sendTypingSignal: ({ targetUserId, targetPeer, typing, charCount }) => {
    const client = get().agentClient;
    if (!client) return;
    const targetIp = targetPeer?.lanIp || '';
    const targetUdpPort = targetPeer?.udpPeerPort || 0;

    client.send({
      type: 'P2P_TYPING_UDP',
      targetUserId,
      targetIp,
      targetUdpPort,
      typing,
      charCount,
    });
  },

  sendHeartGreeting: ({ targetUserId, targetDisplayName, myDisplayName, targetPeer }) => {
    const client = get().agentClient;
    const targetIp = targetPeer?.lanIp || '';
    const targetUdpPort = targetPeer?.udpPeerPort || 0;
    const note = `${myDisplayName} vừa gửi lời chào thả tim cho bạn!`;
    const sentAt = Date.now();

    const sent = client?.send({
      type: 'P2P_RELIABLE_UDP_POKE',
      targetUserId,
      targetIp,
      targetUdpPort,
      simulatedLossPercent: 0,
      note,
    });

    get().appendMessage(targetUserId, {
      id: `heart-out-${sentAt}`,
      fromMe: true,
      content: `❤️ Đã gửi thả tim tới ${targetDisplayName}`,
      time: formatTimeLabel(sentAt),
      sentAt,
      deliveryState: sent ? 'DELIVERED_P2P' : 'QUEUED_OFFLINE',
    });
  },

  sendFile: ({ targetUserId, targetPeer, file }) => {
    const client = get().agentClient;
    const transferId = `ft-${Date.now()}`;
    const mimeType = file.type || 'application/octet-stream';
    const isImage = mimeType.startsWith('image/');
    const targetIp = targetPeer?.lanIp || '';
    const targetFilePort = targetPeer?.tcpFilePort || 0;

    const reader = new FileReader();
    reader.onload = () => {
      const dataUrl = String(reader.result || '');
      const base64Data = dataUrl.includes(',') ? dataUrl.split(',')[1] : '';
      const sentAt = Date.now();

      const sent = client?.send({
        type: 'P2P_FILE_SEND',
        transferId,
        targetUserId,
        targetIp,
        targetFilePort,
        fileName: file.name,
        mimeType,
        fileSize: file.size,
        demoThrottleMs: 0,
        base64Data,
      });

      get().appendMessage(targetUserId, {
        id: `file-out-${transferId}`,
        fromMe: true,
        content: isImage
          ? `Đã gửi ảnh: ${file.name}`
          : `Đã gửi tệp: ${file.name} (${Math.max(1, Math.round(file.size / 1024))} KB)`,
        time: formatTimeLabel(sentAt),
        sentAt,
        deliveryState: sent ? 'DELIVERED_P2P' : 'QUEUED_OFFLINE',
        fileUrl: isImage ? dataUrl : undefined,
        fileName: file.name,
        isImage,
      });
    };
    reader.readAsDataURL(file);
  },

  pauseFileTransfer: (transferId) => {
    get().agentClient?.send({ type: 'P2P_FILE_PAUSE', transferId });
  },

  resumeFileTransfer: (transferId) => {
    get().agentClient?.send({ type: 'P2P_FILE_RESUME', transferId });
  },

  cancelFileTransfer: (transferId) => {
    get().agentClient?.send({ type: 'P2P_FILE_CANCEL', transferId });
  },

  resetP2PState: () => {
    clearAllTypingAutoTimers();
    set({
      stompConnected: false,
      agentConnected: false,
      peerPresenceByUserId: {},
      messagesByPartner: {},
      conversationIdByPartner: {},
      historyCursorByPartner: {},
      partnerReadWatermarkByPartner: {},
      unreadByPartner: {},
      activeChatPartnerId: null,
      typingByPartner: {},
      activeTransfers: {},
    });
  },
}));
