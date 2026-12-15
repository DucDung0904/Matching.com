import { httpClient } from '../../shared/api/httpClient';
import {
  RecommendationActionRequest,
  RecommendationActionResponse,
  TodayRecommendationsResponse,
} from '../../shared/api/types';

export async function getTodayRecommendationsApi(): Promise<TodayRecommendationsResponse> {
  const res = await httpClient.get<TodayRecommendationsResponse>('/recommendations/today');
  return res.data;
}

export async function sendRecommendationActionApi(params: {
  pickId: number;
  payload: RecommendationActionRequest;
}): Promise<RecommendationActionResponse> {
  const res = await httpClient.post<RecommendationActionResponse>(
    `/recommendations/${params.pickId}/action`,
    params.payload
  );
  return res.data;
}
