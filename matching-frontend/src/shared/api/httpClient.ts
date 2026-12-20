import axios, { AxiosError } from 'axios';
import { ENV } from '../config/env';
import { ApiErrorResponse } from './types';

const TOKEN_STORAGE_KEY = 'MATCHING_JWT_TOKEN';
const USER_STORAGE_KEY = 'MATCHING_USER';

let unauthorizedHandler: (() => void) | null = null;

export function registerUnauthorizedHandler(handler: () => void) {
  unauthorizedHandler = handler;
}

export const httpClient = axios.create({
  timeout: 65000,
});

httpClient.interceptors.request.use((config) => {
  config.baseURL = ENV.API_BASE_URL;
  const token = sessionStorage.getItem(TOKEN_STORAGE_KEY);
  if (token && config.headers) {
    config.headers.Authorization = `Bearer ${token}`;
  }
  return config;
});

httpClient.interceptors.response.use(
  (response) => response,
  (error: AxiosError<ApiErrorResponse>) => {
    if (error.response?.status === 401) {
      sessionStorage.removeItem(TOKEN_STORAGE_KEY);
      sessionStorage.removeItem(USER_STORAGE_KEY);
      if (unauthorizedHandler) {
        unauthorizedHandler();
      }
    }
    return Promise.reject(error);
  }
);

export function extractApiErrorMessage(err: unknown, fallback = 'Đã xảy ra lỗi khi kết nối máy chủ'): string {
  if (axios.isAxiosError(err)) {
    if (err.code === 'ECONNABORTED' || err.message?.toLowerCase().includes('timeout')) {
      return 'Máy chủ Cloud đang thức dậy sau thời gian nghỉ, vui lòng thử lại sau vài giây.';
    }
    const data = err.response?.data as ApiErrorResponse | undefined;
    if (data?.message) {
      return data.message;
    }
  }
  if (err instanceof Error) {
    return err.message;
  }
  return fallback;
}
