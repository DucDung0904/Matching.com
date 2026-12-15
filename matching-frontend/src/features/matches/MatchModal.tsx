import React, { useEffect } from 'react';
import { MatchDto } from '../../shared/api/types';
import { AvatarFrame } from '../../shared/ui/AvatarFrame';
import { MatchingLogo } from '../../shared/ui/MatchingLogo';
import { useAuthStore } from '../auth/authStore';

interface MatchModalProps {
  match: MatchDto | null;
  onClose: () => void;
  onOpenChat: (match: MatchDto) => void;
}

export const MatchModal: React.FC<MatchModalProps> = ({ match, onClose, onOpenChat }) => {
  const user = useAuthStore((s) => s.user);

  useEffect(() => {
    if (!match) return;
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === 'Escape') onClose();
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [match, onClose]);

  if (!match) return null;

  const partner = match.partnerProfile;
  const myName = user?.profile?.displayName || user?.username || 'Bạn';

  return (
    <div
      className="fixed inset-0 z-50 bg-black/65 backdrop-blur-md flex items-center justify-center p-4 animate-fade-up"
      role="dialog"
      aria-modal="true"
      onClick={onClose}
    >
      <div
        className="relative w-full max-w-md bg-surface-container-lowest rounded-3xl p-7 sm:p-9 text-center shadow-editorial-hover border border-outline-variant/50 overflow-hidden"
        onClick={(e) => e.stopPropagation()}
      >
        {/* Ambient Glows */}
        <div className="absolute -top-16 -left-16 w-48 h-48 rounded-full bg-primary-container/20 blur-3xl pointer-events-none" />
        <div className="absolute -bottom-16 -right-16 w-48 h-48 rounded-full bg-secondary-container/20 blur-3xl pointer-events-none" />

        <div className="relative z-10">
          <div className="flex justify-center mb-3">
            <MatchingLogo size="sm" />
          </div>

          <div className="inline-flex items-center gap-1.5 px-3.5 py-1 rounded-full bg-secondary-container/15 text-secondary font-label-sm text-label-sm uppercase tracking-wider mb-3">
            <span className="material-symbols-outlined text-[15px] icon-filled">auto_awesome</span>
            <span>Tương Hợp Hai Chiều</span>
          </div>

          <h2 className="font-serif text-display-lg-mobile text-on-surface mb-2">
            Tần Số Đồng Điệu!
          </h2>

          {/* Paired Avatars */}
          <div className="flex items-center justify-center -space-x-4 my-6">
            <div className="p-1 rounded-full bg-gradient-to-tr from-primary-container to-secondary-container shadow-lg">
              <AvatarFrame
                avatarUrl={user?.profile?.avatarUrl}
                displayName={myName}
                size={88}
                className="border-2 border-surface-container-lowest"
              />
            </div>
            <div className="z-10 w-10 h-10 rounded-full bg-tertiary-container text-on-tertiary-container flex items-center justify-center shadow-lg border-2 border-surface-container-lowest">
              <span className="material-symbols-outlined text-[20px] icon-filled">favorite</span>
            </div>
            <div className="p-1 rounded-full bg-gradient-to-tr from-secondary-container to-tertiary-container shadow-lg">
              <AvatarFrame
                avatarUrl={partner.avatarUrl}
                displayName={partner.displayName}
                size={88}
                className="border-2 border-surface-container-lowest"
              />
            </div>
          </div>

          <p className="font-body-md text-body-md text-on-surface-variant leading-relaxed mb-6">
            Bạn và <strong className="text-on-surface font-semibold">{partner.displayName}</strong>{' '}
            đã cùng kết nối trên <strong className="text-primary-container dark:text-primary">matching.com</strong>. Kênh trò chuyện trực tiếp P2P đã sẵn sàng!
          </p>

          <div className="flex flex-col sm:flex-row gap-3">
            <button
              type="button"
              onClick={onClose}
              className="flex-1 min-h-[46px] px-5 py-2.5 rounded-full bg-surface-container-low hover:bg-surface-container-high text-on-surface font-label-md text-label-md border border-outline-variant/50 transition-all"
            >
              Tiếp Tục Xem
            </button>
            <button
              type="button"
              onClick={() => onOpenChat(match)}
              className="flex-1 min-h-[46px] px-5 py-2.5 rounded-full bg-primary-container hover:bg-primary text-on-primary-container font-label-md text-label-md shadow-md flex items-center justify-center gap-2 transition-all"
            >
              <span className="material-symbols-outlined text-[18px]">chat_bubble</span>
              <span>Trò Chuyện Ngay</span>
            </button>
          </div>
        </div>
      </div>
    </div>
  );
};
