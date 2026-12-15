import { httpClient } from '../../shared/api/httpClient';
import {
  ChatClientConfigDto,
  ConversationSummaryDto,
  KeysetHistoryResponseDto,
  MediaUploadResponseDto,
  SyncAckRequestDto,
} from '../../shared/api/types';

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

export async function unmatchApi(matchId: number): Promise<{ message: string }> {
  const res = await httpClient.delete<{ message: string }>(`/matches/${matchId}`);
  return res.data;
}

export async function deleteMyAccountApi(): Promise<{ message: string }> {
  const res = await httpClient.delete<{ message: string }>('/users/me');
  return res.data;
}
