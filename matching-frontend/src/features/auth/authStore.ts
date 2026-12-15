import { create } from 'zustand';
import { AuthResponse, ProfileDto } from '../../shared/api/types';

const TOKEN_STORAGE_KEY = 'MATCHING_JWT_TOKEN';
const USER_STORAGE_KEY = 'MATCHING_USER';

interface AuthState {
  user: AuthResponse | null;
  setSession: (auth: AuthResponse) => void;
  updateLocalProfile: (profile: ProfileDto) => void;
  clearSession: () => void;
}

function loadInitialUser(): AuthResponse | null {
  try {
    const raw = sessionStorage.getItem(USER_STORAGE_KEY);
    const token = sessionStorage.getItem(TOKEN_STORAGE_KEY);
    if (!raw || !token) return null;
    return JSON.parse(raw) as AuthResponse;
  } catch {
    return null;
  }
}

export const useAuthStore = create<AuthState>((set) => ({
  user: loadInitialUser(),

  setSession: (auth: AuthResponse) => {
    sessionStorage.setItem(TOKEN_STORAGE_KEY, auth.token);
    sessionStorage.setItem(USER_STORAGE_KEY, JSON.stringify(auth));
    set({ user: auth });
  },

  updateLocalProfile: (profile: ProfileDto) =>
    set((state) => {
      if (!state.user) return state;
      const updated: AuthResponse = { ...state.user, profile };
      sessionStorage.setItem(USER_STORAGE_KEY, JSON.stringify(updated));
      return { user: updated };
    }),

  clearSession: () => {
    sessionStorage.removeItem(TOKEN_STORAGE_KEY);
    sessionStorage.removeItem(USER_STORAGE_KEY);
    set({ user: null });
  },
}));
