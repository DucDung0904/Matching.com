import { Client } from '@stomp/stompjs';
import { ENV } from '../config/env';
import {
  ConnectWebSocketEventDto,
  MatchDto,
  PeerNodeDto,
  QueueStatsBroadcastDto,
} from './types';

export interface StompClientCallbacks {
  userId: number;
  onStatusChange?: (connected: boolean) => void;
  onMatchEvent?: (match: MatchDto) => void;
  onPeerUpdate?: (peer: PeerNodeDto) => void;
  onConnectEvent?: (evt: ConnectWebSocketEventDto) => void;
  onQueueStatsUpdate?: (stats: QueueStatsBroadcastDto) => void;
  onChatEvent?: (evt: Record<string, unknown>) => void;
}

const seenEventIds = new Set<string>();

function rememberEventId(eventId?: string): boolean {
  if (!eventId) return true;
  if (seenEventIds.has(eventId)) return false;
  if (seenEventIds.size > 600) {
    const first = seenEventIds.values().next().value;
    if (first) seenEventIds.delete(first);
  }
  seenEventIds.add(eventId);
  return true;
}

export function createStompClient({
  userId,
  onStatusChange,
  onMatchEvent,
  onPeerUpdate,
  onConnectEvent,
  onQueueStatsUpdate,
  onChatEvent,
}: StompClientCallbacks): Client {
  // Backoff + Jitter ngẫu nhiên (2.5s .. 4.2s) để tránh bão kết nối lại đồng loạt
  const jitteredDelay = 2500 + Math.floor(Math.random() * 1700);

  const client = new Client({
    brokerURL: ENV.SERVER_WS_URL,
    reconnectDelay: jitteredDelay,
    heartbeatIncoming: 10000,
    heartbeatOutgoing: 10000,
    onConnect: () => {
      onStatusChange?.(true);

      client.subscribe(`/topic/matches/${userId}`, (message) => {
        try {
          const matchDto: MatchDto = JSON.parse(message.body);
          onMatchEvent?.(matchDto);
        } catch (err) {
          console.error('Lỗi đọc dữ liệu Match từ STOMP:', err);
        }
      });

      client.subscribe('/topic/peers', (message) => {
        try {
          const peerNode: PeerNodeDto = JSON.parse(message.body);
          onPeerUpdate?.(peerNode);
        } catch (err) {
          console.error('Lỗi đọc dữ liệu Peer từ STOMP:', err);
        }
      });

      client.subscribe(`/topic/connect/${userId}`, (message) => {
        try {
          const evt: ConnectWebSocketEventDto = JSON.parse(message.body);
          if (rememberEventId(evt.eventId)) {
            onConnectEvent?.(evt);
          }
        } catch (err) {
          console.error('Lỗi đọc sự kiện Kết nối trực tiếp từ STOMP:', err);
        }
      });

      client.subscribe('/topic/connect/queue-update', (message) => {
        try {
          const stats: QueueStatsBroadcastDto = JSON.parse(message.body);
          if (rememberEventId(stats.eventId)) {
            onQueueStatsUpdate?.(stats);
          }
        } catch (err) {
          console.error('Lỗi đọc thống kê hàng đợi từ STOMP:', err);
        }
      });

      client.subscribe(`/topic/chat-events/${userId}`, (message) => {
        try {
          const evt = JSON.parse(message.body) as Record<string, unknown>;
          onChatEvent?.(evt);
        } catch {
          // ignore malformed event
        }
      });
    },
    onWebSocketClose: () => {
      onStatusChange?.(false);
    },
    onStompError: () => {
      onStatusChange?.(false);
    },
  });

  client.activate();
  return client;
}
