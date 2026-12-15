import React from 'react';

interface EmptyStateProps {
  title: string;
  description: string;
  icon?: string;
  actionLabel?: string;
  onAction?: () => void;
  secondaryActionLabel?: string;
  onSecondaryAction?: () => void;
}

export const EmptyState: React.FC<EmptyStateProps> = ({
  title,
  description,
  icon = 'auto_awesome',
  actionLabel,
  onAction,
  secondaryActionLabel,
  onSecondaryAction,
}) => {
  return (
    <div className="max-w-lg mx-auto my-8 bg-surface-container-lowest rounded-3xl p-8 sm:p-10 text-center shadow-editorial-card border border-outline-variant/40 animate-fade-up">
      <div className="w-16 h-16 mx-auto mb-5 rounded-full bg-primary-container/12 text-primary-container dark:text-primary flex items-center justify-center shadow-inner">
        <span className="material-symbols-outlined text-[30px]">{icon}</span>
      </div>
      <h3 className="font-serif text-headline-lg-mobile text-on-surface mb-2">{title}</h3>
      <p className="font-body-md text-body-md text-on-surface-variant leading-relaxed mb-6">
        {description}
      </p>
      {(actionLabel || secondaryActionLabel) && (
        <div className="flex flex-wrap items-center justify-center gap-3">
          {actionLabel && onAction && (
            <button
              type="button"
              onClick={onAction}
              className="min-h-[44px] px-6 py-2.5 rounded-full bg-primary-container hover:bg-primary text-on-primary-container font-label-md text-label-md shadow-md transition-all active:scale-95"
            >
              {actionLabel}
            </button>
          )}
          {secondaryActionLabel && onSecondaryAction && (
            <button
              type="button"
              onClick={onSecondaryAction}
              className="min-h-[44px] px-5 py-2.5 rounded-full bg-surface-container-low hover:bg-surface-container-high text-on-surface font-label-md text-label-md border border-outline-variant/50 transition-all active:scale-95"
            >
              {secondaryActionLabel}
            </button>
          )}
        </div>
      )}
    </div>
  );
};
