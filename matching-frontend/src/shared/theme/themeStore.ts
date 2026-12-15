import { create } from 'zustand';

export type ThemeMode = 'auto' | 'light' | 'dark';

const THEME_STORAGE_KEY = 'MATCHING_THEME_MODE';

interface ThemeState {
  mode: ThemeMode;
  isDarkResolved: boolean;
  setMode: (mode: ThemeMode) => void;
  cycleMode: () => void;
  syncViewportTheme: () => void;
}

function loadInitialMode(): ThemeMode {
  try {
    const saved = localStorage.getItem(THEME_STORAGE_KEY);
    if (saved === 'light' || saved === 'dark' || saved === 'auto') {
      return saved;
    }
  } catch {
    // ignore storage errors
  }
  return 'auto';
}

function computeIsDark(mode: ThemeMode): boolean {
  if (mode === 'dark') return true;
  if (mode === 'light') return false;
  if (typeof window === 'undefined') return false;
  // Theo đúng thiết kế Stitch: Web PC (>= 768px) mặc định Light "Warm Modern Connection",
  // Điện thoại (< 768px) mặc định Dark "Nocturne Intimacy".
  return window.innerWidth < 768;
}

function applyDomTheme(isDark: boolean): void {
  if (typeof document === 'undefined') return;
  const root = document.documentElement;
  if (isDark) {
    root.classList.add('dark');
  } else {
    root.classList.remove('dark');
  }
}

const initialMode = loadInitialMode();
const initialDark = computeIsDark(initialMode);
applyDomTheme(initialDark);

export const useThemeStore = create<ThemeState>((set, get) => ({
  mode: initialMode,
  isDarkResolved: initialDark,

  setMode: (mode) => {
    try {
      localStorage.setItem(THEME_STORAGE_KEY, mode);
    } catch {
      // ignore
    }
    const isDark = computeIsDark(mode);
    applyDomTheme(isDark);
    set({ mode, isDarkResolved: isDark });
  },

  cycleMode: () => {
    const current = get().mode;
    const next: ThemeMode =
      current === 'auto' ? 'dark' : current === 'dark' ? 'light' : 'auto';
    get().setMode(next);
  },

  syncViewportTheme: () => {
    const { mode, isDarkResolved } = get();
    const nextDark = computeIsDark(mode);
    if (nextDark !== isDarkResolved) {
      applyDomTheme(nextDark);
      set({ isDarkResolved: nextDark });
    } else {
      applyDomTheme(nextDark);
    }
  },
}));
