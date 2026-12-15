import React from 'react';

interface MatchingLogoProps {
  size?: 'sm' | 'md' | 'lg';
  showBadgeIcon?: boolean;
}

/**
 * Logo thương hiệu "matching.com" đồng bộ chuẩn thiết kế Google Stitch:
 * Biểu tượng vòng kết nối vô cực / sóng đôi đặt cạnh chữ serif Newsreader "matching.com".
 */
export const MatchingLogo: React.FC<MatchingLogoProps> = ({
  size = 'md',
  showBadgeIcon = true,
}) => {
  const iconSize = size === 'sm' ? 'w-8 h-8' : size === 'lg' ? 'w-12 h-12' : 'w-9 h-9';
  const symbolSize = size === 'sm' ? 'text-[18px]' : size === 'lg' ? 'text-[26px]' : 'text-[20px]';
  const textClass =
    size === 'sm'
      ? 'text-[20px]'
      : size === 'lg'
      ? 'text-[34px] sm:text-[40px]'
      : 'text-[23px]';

  return (
    <span className="inline-flex items-center gap-2.5 select-none">
      {showBadgeIcon && (
        <span
          className={`${iconSize} rounded-full bg-gradient-to-tr from-primary-container to-secondary-container p-[1.5px] inline-flex items-center justify-center shadow-sm shrink-0`}
        >
          <span className="w-full h-full rounded-full bg-surface-container-lowest dark:bg-surface-container-lowest inline-flex items-center justify-center">
            <span className={`material-symbols-outlined ${symbolSize} text-primary-container dark:text-primary`}>
              all_inclusive
            </span>
          </span>
        </span>
      )}
      <span className={`font-serif font-semibold tracking-tight leading-none text-on-surface ${textClass}`}>
        matching
        <span className="text-primary-container dark:text-secondary font-semibold">.com</span>
      </span>
    </span>
  );
};
