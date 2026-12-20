export type AvatarCategory = 'girl' | 'boy' | 'scene' | 'anime';

export interface AvatarPreset {
  url: string;
  label: string;
  category: AvatarCategory;
}

export const AVATAR_PRESETS: AvatarPreset[] = [
  // Ảnh đời thực Nữ
  { url: '/avatars/girl_01.jpg', label: 'Nữ cà phê nắng', category: 'girl' },
  { url: '/avatars/girl_02.jpg', label: 'Nữ máy ảnh phim', category: 'girl' },
  { url: '/avatars/girl_03.jpg', label: 'Nữ triển lãm nghệ thuật', category: 'girl' },
  { url: '/avatars/girl_04.jpg', label: 'Nữ chạy bộ sáng', category: 'girl' },
  { url: '/avatars/girl_05.jpg', label: 'Nữ du lịch núi cao', category: 'girl' },
  { url: '/avatars/girl_06.jpg', label: 'Nữ dạo phố Gen Z', category: 'girl' },
  { url: '/avatars/girl_07.jpg', label: 'Nữ rooftop hoàng hôn', category: 'girl' },
  { url: '/avatars/girl_08.jpg', label: 'Nữ rừng thông Đà Lạt', category: 'girl' },
  { url: '/avatars/girl_09.jpg', label: 'Nữ phong cách dịu dàng', category: 'girl' },

  // Ảnh đời thực Nam
  { url: '/avatars/boy_01.jpg', label: 'Nam cà phê tối giản', category: 'boy' },
  { url: '/avatars/boy_02.jpg', label: 'Nam nhiếp ảnh phố', category: 'boy' },
  { url: '/avatars/boy_03.jpg', label: 'Nam leo núi bình minh', category: 'boy' },
  { url: '/avatars/boy_04.jpg', label: 'Nam thể thao năng động', category: 'boy' },
  { url: '/avatars/boy_05.jpg', label: 'Nam ấm áp chiều thu', category: 'boy' },
  { url: '/avatars/boy_06.jpg', label: 'Nam dạo biển hoàng hôn', category: 'boy' },
  { url: '/avatars/boy_07.jpg', label: 'Nam công nghệ trẻ trung', category: 'boy' },
  { url: '/avatars/boy_08.jpg', label: 'Nam phố đêm ấm áp', category: 'boy' },

  // Khung cảnh & Đời thực
  { url: '/avatars/scene_01.jpg', label: 'Guitar mộc & Cà phê', category: 'scene' },
  { url: '/avatars/scene_02.jpg', label: 'Biển mây bình minh', category: 'scene' },
  { url: '/avatars/scene_03.jpg', label: 'Phố đêm sau mưa', category: 'scene' },
  { url: '/avatars/scene_04.jpg', label: 'Hồ núi hoàng hôn', category: 'scene' },
  { url: '/avatars/scene_05.jpg', label: 'Sóng biển vách đá', category: 'scene' },
  { url: '/avatars/scene_06.jpg', label: 'Mây hồng chiều muộn', category: 'scene' },
  { url: '/avatars/life_01.jpg', label: 'Mèo mướp nắng sáng', category: 'scene' },
  { url: '/avatars/life_02.jpg', label: 'Tách cà phê sáng', category: 'scene' },

  // Nhân vật Anime
  { url: '/avatars/anime_f_01.jpg', label: 'Anime nữ tai nghe', category: 'anime' },
  { url: '/avatars/anime_f_02.jpg', label: 'Anime nữ dịu dàng', category: 'anime' },
  { url: '/avatars/anime_f_03.jpg', label: 'Anime nữ & mèo', category: 'anime' },
  { url: '/avatars/anime_f_04.jpg', label: 'Anime nữ bầu trời sao', category: 'anime' },
  { url: '/avatars/anime_m_01.jpg', label: 'Anime nam lạnh lùng', category: 'anime' },
  { url: '/avatars/anime_m_02.jpg', label: 'Anime nam hoàng hôn', category: 'anime' },
  { url: '/avatars/anime_m_03.jpg', label: 'Anime nam thư sinh', category: 'anime' },
];

export const AVATAR_CATEGORY_TABS: { key: 'all' | AvatarCategory; label: string }[] = [
  { key: 'all', label: 'Tất cả (32)' },
  { key: 'girl', label: 'Nữ đời thực' },
  { key: 'boy', label: 'Nam đời thực' },
  { key: 'scene', label: 'Khung cảnh & Đời thực' },
  { key: 'anime', label: 'Anime' },
];

export function pickRandomAvatarPreset(
  currentUrl?: string | null,
  category: AvatarCategory | 'all' = 'all'
): AvatarPreset {
  const pool =
    category === 'all'
      ? AVATAR_PRESETS
      : AVATAR_PRESETS.filter((item) => item.category === category);
  const candidates = pool.filter((item) => item.url !== currentUrl?.trim());
  const source = candidates.length > 0 ? candidates : pool;
  const idx = Math.floor(Math.random() * source.length);
  return source[idx];
}
