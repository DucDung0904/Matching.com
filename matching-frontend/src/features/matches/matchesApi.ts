import { httpClient } from '../../shared/api/httpClient';
import { MatchDto } from '../../shared/api/types';

export async function getMyMatchesApi(): Promise<MatchDto[]> {
  const res = await httpClient.get<MatchDto[]>('/matches');
  return res.data;
}
