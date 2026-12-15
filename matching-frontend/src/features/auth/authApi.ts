import { httpClient } from '../../shared/api/httpClient';
import { AuthResponse, LoginRequest, RegisterRequest } from '../../shared/api/types';

export async function loginApi(payload: LoginRequest): Promise<AuthResponse> {
  const res = await httpClient.post<AuthResponse>('/auth/login', payload);
  return res.data;
}

export async function registerApi(payload: RegisterRequest): Promise<AuthResponse> {
  const res = await httpClient.post<AuthResponse>('/auth/register', payload);
  return res.data;
}
