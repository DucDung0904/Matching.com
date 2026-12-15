import { httpClient } from '../../shared/api/httpClient';
import {
  ExtendedProfileDto,
  ProfileCatalogResponse,
  ProfileDto,
  UpdateExtendedProfileRequest,
  UpdateProfileRequest,
} from '../../shared/api/types';

export async function getMyProfileApi(): Promise<ProfileDto> {
  const res = await httpClient.get<ProfileDto>('/profiles/me');
  return res.data;
}

export async function updateMyProfileApi(payload: UpdateProfileRequest): Promise<ProfileDto> {
  const res = await httpClient.put<ProfileDto>('/profiles/me', payload);
  return res.data;
}

export async function getProfileCatalogApi(): Promise<ProfileCatalogResponse> {
  const res = await httpClient.get<ProfileCatalogResponse>('/profiles/catalog');
  return res.data;
}

export async function getMyExtendedProfileApi(): Promise<ExtendedProfileDto> {
  const res = await httpClient.get<ExtendedProfileDto>('/profiles/me/extended');
  return res.data;
}

export async function updateMyExtendedProfileApi(
  payload: UpdateExtendedProfileRequest
): Promise<ExtendedProfileDto> {
  const res = await httpClient.put<ExtendedProfileDto>('/profiles/me/extended', payload);
  return res.data;
}
