import { httpClient } from '../../shared/api/httpClient';
import {
  DiscoveryFilterParams,
  ProfileDto,
  SwipeRequest,
  SwipeResponse,
} from '../../shared/api/types';

export async function getSuggestionsApi(params: DiscoveryFilterParams): Promise<ProfileDto[]> {
  const res = await httpClient.get<ProfileDto[]>('/discovery/suggestions', {
    params: {
      minAge: params.minAge,
      maxAge: params.maxAge,
      gender: params.gender,
      interest: params.interest && params.interest.trim() !== '' ? params.interest.trim() : undefined,
    },
  });
  return res.data;
}

export async function sendSwipeApi(payload: SwipeRequest): Promise<SwipeResponse> {
  const res = await httpClient.post<SwipeResponse>('/swipes', payload);
  return res.data;
}

export async function resetSwipesApi(): Promise<{ message: string }> {
  const res = await httpClient.post<{ message: string }>('/swipes/reset');
  return res.data;
}
