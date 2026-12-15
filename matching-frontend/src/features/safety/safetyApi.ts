import { httpClient } from '../../shared/api/httpClient';
import { BlockedUserDto, SafetyActionRequest } from '../../shared/api/types';

export async function getMyBlockedUsersApi(): Promise<BlockedUserDto[]> {
  const res = await httpClient.get<BlockedUserDto[]>('/safety/blocks');
  return res.data;
}

export async function blockUserApi(
  payload: SafetyActionRequest
): Promise<{ message: string }> {
  const res = await httpClient.post<{ message: string }>('/safety/block', payload);
  return res.data;
}

export async function reportUserApi(
  payload: SafetyActionRequest
): Promise<{ message: string }> {
  const res = await httpClient.post<{ message: string }>('/safety/report', payload);
  return res.data;
}

export async function unblockUserApi(
  targetUserId: number
): Promise<{ message: string }> {
  const res = await httpClient.delete<{ message: string }>(
    `/safety/blocks/${targetUserId}`
  );
  return res.data;
}
