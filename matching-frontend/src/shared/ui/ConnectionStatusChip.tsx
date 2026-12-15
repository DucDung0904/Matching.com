import React from 'react';

interface ConnectionStatusChipProps {
  agentConnected: boolean;
  partnerOnline?: boolean;
  compact?: boolean;
}

/**
 * Chip trạng thái kết nối P2P thời gian thực theo chuẩn Stitch.
 * Phản ánh trung thực trạng thái cầu nối Peer Agent và sự hiện diện UDP của đối phương.
 */
export const ConnectionStatusChip: React.FC<ConnectionStatusChipProps> = ({
  agentConnected,
  partnerOnline = false,
  compact = false,
}) => {
  if (!agentConnected) {
    return (
      <span
        className="inline-flex items-center gap-1.5 px-2.5 py-0.5 rounded-full bg-secondary-container/15 text-secondary font-label-sm text-[11px] border border-secondary/25"
        title="Đang chờ kết nối với dịch vụ Peer Agent trên thiết bị của bạn"
      >
        <span className="w-1.5 h-1.5 rounded-full bg-amber-500 animate-pulse" />
        <span>{compact ? 'Chờ Peer Agent' : 'Đang chờ kết nối Peer Agent'}</span>
      </span>
    );
  }

  if (partnerOnline) {
    return (
      <span
        className="inline-flex items-center gap-1.5 px-2.5 py-0.5 rounded-full bg-emerald-500/15 text-emerald-700 dark:text-emerald-300 font-label-sm text-[11px] border border-emerald-500/25"
        title="Hai thiết bị đã kết nối trực tiếp P2P qua mạng LAN để nhắn tin và truyền tệp tức thì"
      >
        <span className="w-1.5 h-1.5 rounded-full bg-emerald-500 animate-pulse" />
        <span>{compact ? 'P2P Trực tuyến' : 'Đã kết nối P2P trực tiếp'}</span>
      </span>
    );
  }

  return (
    <span
      className="inline-flex items-center gap-1.5 px-2.5 py-0.5 rounded-full bg-surface-container-high text-on-surface-variant font-label-sm text-[11px] border border-outline-variant/40"
      title="Người này hiện ngoại tuyến. Tin nhắn gửi đi được lưu hàng đợi cục bộ và tự chuyển khi họ trực tuyến"
    >
      <span className="w-1.5 h-1.5 rounded-full bg-outline" />
      <span>{compact ? 'Hàng đợi Offline' : 'Ngoại tuyến • Tự gửi khi online'}</span>
    </span>
  );
};
