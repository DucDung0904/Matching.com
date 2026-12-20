export type AvatarCategory = 'girl' | 'boy' | 'scene' | 'anime';

export interface AvatarPreset {
  url: string;
  label: string;
  category: AvatarCategory;
}

export const AVATAR_PRESETS: AvatarPreset[] = [
  // Ảnh đời thực Nữ (Unsplash & Wallhaven)
  {
    url: 'https://images.unsplash.com/photo-1534528741775-53994a69daeb?auto=format&fit=crop&w=800&q=80',
    label: 'Chân dung nữ ánh sáng studio',
    category: 'girl',
  },
  {
    url: 'https://w.wallhaven.cc/full/rd/wallhaven-rdl7k7.jpg',
    label: 'Nữ bên khung cửa nắng',
    category: 'girl',
  },
  {
    url: 'https://w.wallhaven.cc/full/m9/wallhaven-m9xyg8.jpg',
    label: 'Nữ váy trắng chiều phố',
    category: 'girl',
  },
  {
    url: 'https://images.unsplash.com/photo-1494790108377-be9c29b29330?auto=format&fit=crop&w=800&q=80',
    label: 'Nữ nụ cười rạng rỡ',
    category: 'girl',
  },
  {
    url: 'https://images.unsplash.com/photo-1517841905240-472988babdf9?auto=format&fit=crop&w=800&q=80',
    label: 'Nữ năng động áo khoác jean',
    category: 'girl',
  },
  {
    url: 'https://w.wallhaven.cc/full/v9/wallhaven-v9w635.jpg',
    label: 'Nữ Á Đông dịu dàng',
    category: 'girl',
  },
  {
    url: 'https://images.unsplash.com/photo-1520813792240-56fc4a3765a7?auto=format&fit=crop&w=800&q=80',
    label: 'Nữ cá tính nụ cười ấm',
    category: 'girl',
  },
  {
    url: 'https://w.wallhaven.cc/full/kx/wallhaven-kx9qqd.jpg',
    label: 'Nữ phong cách thanh lịch',
    category: 'girl',
  },
  {
    url: 'https://images.unsplash.com/photo-1544005313-94ddf0286df2?auto=format&fit=crop&w=800&q=80',
    label: 'Nữ hoàng hôn nhẹ nhàng',
    category: 'girl',
  },

  // Ảnh đời thực Nam (Pexels & Unsplash)
  {
    url: 'https://images.pexels.com/photos/17894651/pexels-photo-17894651.jpeg?auto=compress&cs=tinysrgb&w=800',
    label: 'Nam áo denim dạo phố',
    category: 'boy',
  },
  {
    url: 'https://images.pexels.com/photos/6636777/pexels-photo-6636777.jpeg?auto=compress&cs=tinysrgb&w=800',
    label: 'Nam cầm cà phê đá phong cách',
    category: 'boy',
  },
  {
    url: 'https://images.unsplash.com/photo-1492562080023-ab3db95bfbce?auto=format&fit=crop&w=800&q=80',
    label: 'Nam nắng chiều thiên nhiên',
    category: 'boy',
  },
  {
    url: 'https://images.unsplash.com/photo-1507003211169-0a1dd7228f2d?auto=format&fit=crop&w=800&q=80',
    label: 'Nam áo thun trắng thân thiện',
    category: 'boy',
  },
  {
    url: 'https://images.pexels.com/photos/36061625/pexels-photo-36061625.jpeg?auto=compress&cs=tinysrgb&w=800',
    label: 'Nam Việt Nam quán cà phê sáng',
    category: 'boy',
  },
  {
    url: 'https://images.pexels.com/photos/3864115/pexels-photo-3864115.jpeg?auto=compress&cs=tinysrgb&w=800',
    label: 'Nam dạo biển vách đá',
    category: 'boy',
  },
  {
    url: 'https://images.pexels.com/photos/7490461/pexels-photo-7490461.jpeg?auto=compress&cs=tinysrgb&w=800',
    label: 'Nam dev bên laptop',
    category: 'boy',
  },
  {
    url: 'https://images.unsplash.com/photo-1539571696357-5a69c17a67c6?auto=format&fit=crop&w=800&q=80',
    label: 'Nam trẻ trung đội mũ tối giản',
    category: 'boy',
  },

  // Khung cảnh & Đời thực
  {
    url: 'https://w.wallhaven.cc/full/0p/wallhaven-0pogmn.jpg',
    label: 'Cà phê nóng bên cửa sổ sớm',
    category: 'scene',
  },
  {
    url: 'https://w.wallhaven.cc/full/nm/wallhaven-nmxme9.jpg',
    label: 'Ruộng bậc thang núi Việt Nam',
    category: 'scene',
  },
  {
    url: 'https://w.wallhaven.cc/full/nr/wallhaven-nr2jgw.jpg',
    label: 'Phố đêm neon rực rỡ',
    category: 'scene',
  },
  {
    url: 'https://w.wallhaven.cc/full/l8/wallhaven-l82kpr.jpg',
    label: 'Hồ núi hoàng hôn dịu mắt',
    category: 'scene',
  },
  {
    url: 'https://w.wallhaven.cc/full/nr/wallhaven-nr7zq0.jpg',
    label: 'Đỉnh núi sương mù xanh',
    category: 'scene',
  },
  {
    url: 'https://w.wallhaven.cc/full/5y/wallhaven-5ym379.jpg',
    label: 'Mây hồng chiều muộn',
    category: 'scene',
  },
  {
    url: 'https://w.wallhaven.cc/full/o3/wallhaven-o3xvyp.jpg',
    label: 'Mèo mướp mùa lá đỏ',
    category: 'scene',
  },
  {
    url: 'https://w.wallhaven.cc/full/ey/wallhaven-eyv7xl.jpg',
    label: 'Tách cà phê đen tối giản',
    category: 'scene',
  },

  // Nhân vật Anime (Wallhaven & AniList)
  {
    url: 'https://w.wallhaven.cc/full/gp/wallhaven-gp7v2e.jpg',
    label: 'Anime nữ ánh sáng ấm',
    category: 'anime',
  },
  {
    url: 'https://s4.anilist.co/file/anilistcdn/character/large/b176754-PCnpqIOkjhFk.png',
    label: 'Frieren',
    category: 'anime',
  },
  {
    url: 'https://s4.anilist.co/file/anilistcdn/character/large/b126824-MqsCncTO1qpv.png',
    label: 'Maomao',
    category: 'anime',
  },
  {
    url: 'https://w.wallhaven.cc/full/q6/wallhaven-q6vemq.jpg',
    label: 'Violet Evergarden',
    category: 'anime',
  },
  {
    url: 'https://w.wallhaven.cc/full/m9/wallhaven-m9opdm.jpg',
    label: 'Gojo Satoru',
    category: 'anime',
  },
  {
    url: 'https://s4.anilist.co/file/anilistcdn/character/large/b27-Z5O02kQUydpT.jpg',
    label: 'Killua Zoldyck',
    category: 'anime',
  },
  {
    url: 'https://s4.anilist.co/file/anilistcdn/character/large/b45627-CR68RyZmddGG.png',
    label: 'Levi Ackerman',
    category: 'anime',
  },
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
