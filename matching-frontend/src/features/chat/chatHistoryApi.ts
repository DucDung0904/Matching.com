import { httpClient } from '../../shared/api/httpClient';
import {
  ChatClientConfigDto,
  ChatSyncPullResponseDto,
  ChatSyncUploadResponseDto,
  ConversationSummaryDto,
  KeysetHistoryResponseDto,
  MediaUploadResponseDto,
  SyncAckRequestDto,
  SyncMessageItemDto,
} from '../../shared/api/types';

const mediaBlobCache = new Map<string, string>();
const mediaBlobInflight = new Map<string, Promise<string>>();

export async function getChatSyncConfigApi(): Promise<ChatClientConfigDto> {
  const res = await httpClient.get<ChatClientConfigDto>('/chat/config');
  return res.data;
}

export async function listChatConversationsApi(): Promise<ConversationSummaryDto[]> {
  const res = await httpClient.get<ConversationSummaryDto[]>('/chat/conversations');
  return res.data;
}

export async function ensureChatConversationApi(
  partnerUserId: number
): Promise<ConversationSummaryDto> {
  const res = await httpClient.post<ConversationSummaryDto>(
    '/chat/conversations/ensure',
    null,
    { params: { partnerUserId } }
  );
  return res.data;
}

export async function getConversationHistoryKeysetApi(
  conversationId: number,
  beforeId?: number | null,
  limit = 30
): Promise<KeysetHistoryResponseDto> {
  const params: Record<string, number> = { limit };
  if (beforeId && beforeId > 0) {
    params.before = beforeId;
  }
  const res = await httpClient.get<KeysetHistoryResponseDto>(
    `/chat/conversations/${conversationId}/messages`,
    { params }
  );
  return res.data;
}

export async function uploadChatSyncBatchApi(
  messages: SyncMessageItemDto[]
): Promise<ChatSyncUploadResponseDto> {
  const res = await httpClient.post<ChatSyncUploadResponseDto>('/chat/sync', { messages });
  return res.data;
}

export async function pullChatOfflineSyncApi(
  sinceId = 0,
  limit = 100
): Promise<ChatSyncPullResponseDto> {
  const res = await httpClient.get<ChatSyncPullResponseDto>('/chat/sync', {
    params: { since: sinceId, limit },
  });
  return res.data;
}

export async function ackChatWatermarksApi(payload: SyncAckRequestDto): Promise<void> {
  await httpClient.post('/chat/sync/ack', payload);
}

export async function uploadChatMediaApi(params: {
  conversationId?: number;
  partnerUserId?: number;
  file: File;
}): Promise<MediaUploadResponseDto> {
  const form = new FormData();
  form.append('file', params.file);
  const query: Record<string, number> = {};
  if (params.conversationId) query.conversationId = params.conversationId;
  if (params.partnerUserId) query.partnerUserId = params.partnerUserId;
  const res = await httpClient.post<MediaUploadResponseDto>('/chat/media', form, {
    params: query,
    headers: { 'Content-Type': 'multipart/form-data' },
  });
  return res.data;
}

/**
 * Tải tệp media được bảo vệ bằng Bearer JWT (/api/chat/media/{mediaRef}) và tạo Blob URL có cache trong bộ nhớ.
 */
export async function fetchChatMediaBlobUrl(mediaRef: string): Promise<string> {
  const cached = mediaBlobCache.get(mediaRef);
  if (cached) return cached;

  const existingPromise = mediaBlobInflight.get(mediaRef);
  if (existingPromise) return existingPromise;

  const req = httpClient
    .get<Blob>(`/chat/media/${encodeURIComponent(mediaRef)}`, { responseType: 'blob' })
    .then((res) => {
      const objectUrl = URL.createObjectURL(res.data);
      if (mediaBlobCache.size > 120) {
        const firstKey = mediaBlobCache.keys().next().value;
        if (firstKey) {
          const oldUrl = mediaBlobCache.get(firstKey);
          if (oldUrl) URL.revokeObjectURL(oldUrl);
          mediaBlobCache.delete(firstKey);
        }
      }
      mediaBlobCache.set(mediaRef, objectUrl);
      mediaBlobInflight.delete(mediaRef);
      return objectUrl;
    })
    .catch((err) => {
      mediaBlobInflight.delete(mediaRef);
      throw err;
    });

  mediaBlobInflight.set(mediaRef, req);
  return req;
}

export async function unmatchApi(matchId: number): Promise<{ message: string }> {
  const res = await httpClient.delete<{ message: string }>(`/matches/${matchId}`);
  return res.data;
}

export async function deleteMyAccountApi(): Promise<{ message: string }> {
  const res = await httpClient.delete<{ message: string }>('/users/me');
  return res.data;
}
