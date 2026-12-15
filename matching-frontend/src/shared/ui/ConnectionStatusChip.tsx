import React from 'react';

interface ConnectionStatusChipProps {
  agentConnected: boolean;
  stompConnected?: boolean;
  partnerOnline?: boolean;
  partnerHasLanDirect?: boolean;
  compact?: boolean;
}

/**
 * Chip trạng thái kết nối Hybrid (LAN P2P trực tiếp <-> Cloud Internet STOMP Relay).
 */
export const ConnectionStatusChip: React.FC<ConnectionStatusChipProps> = ({
  agentConnected,
  stompConnected = false,
  partnerOnline = false,
  partnerHasLanDirect = false,
  compact = false,
}) => {
  if (agentConnected) {
    if (partnerOnline && partnerHasLanDirect) {
      return (
        <span
          className="inline-flex items-center gap-1.5 px-2.5 py-0.5 rounded-full bg-emerald-500/15 text-emerald-700 dark:text-emerald-300 font-label-sm text-[11px] border border-emerald-500/25"
          title="Hai thiết bị đang kết nối trực tiếp P2P qua mạng LAN (TCP/UDP <2ms) kèm đồng bộ lịch sử"
        >
          <span className="w-1.5 h-1.5 rounded-full bg-emerald-500 animate-pulse" />
          <span>{compact ? 'LAN P2P' : 'Kết nối LAN P2P trực tiếp'}</span>
        </span>
      );
    }
    if (partnerOnline) {
      return (
        <span
          className="inline-flex items-center gap-1.5 px-2.5 py-0.5 rounded-full bg-sky-500/15 text-sky-700 dark:text-sky-300 font-label-sm text-[11px] border border-sky-500/25"
          title="Peer Agent đã kết nối; đối phương đang trực tuyến qua Internet (Hybrid Cloud Relay)"
        >
          <span className="w-1.5 h-1.5 rounded-full bg-sky-500 animate-pulse" />
          <span>{compact ? 'Hybrid Online' : 'Hybrid • Đối phương online qua Cloud'}</span>
        </span>
      );
    }
    return (
      <span
        className="inline-flex items-center gap-1.5 px-2.5 py-0.5 rounded-full bg-surface-container-high text-on-surface-variant font-label-sm text-[11px] border border-outline-variant/40"
        title="Người này hiện ngoại tuyến. Tin nhắn gửi đi được lưu SQLite Outbox & hàng đợi Offline trên Server"
      >
        <span className="w-1.5 h-1.5 rounded-full bg-outline" />
        <span>{compact ? 'Hàng đợi Offline' : 'Ngoại tuyến • Tự gửi khi online'}</span>
      </span>
    );
  }

  // Không có Peer Agent (Internet / 4G / Điện thoại) -> Chế độ Cloud Relay qua STOMP
  if (stompConnected) {
    if (partnerOnline) {
      return (
        <span
          className="inline-flex items-center gap-1.5 px-2.5 py-0.5 rounded-full bg-emerald-500/15 text-emerald-700 dark:text-emerald-300 font-label-sm text-[11px] border border-emerald-500/25"
          title="Chế độ Internet Cloud: nhắn tin thời gian thực qua STOMP & đồng bộ lịch sử an toàn"
        >
          <span className="w-1.5 h-1.5 rounded-full bg-emerald-500 animate-pulse" />
          <span>{compact ? 'Cloud Trực tuyến' : 'Cloud Internet • Trực tuyến'}</span>
        </span>
      );
    }
    return (
      <span
        className="inline-flex items-center gap-1.5 px-2.5 py-0.5 rounded-full bg-sky-500/15 text-sky-700 dark:text-sky-300 font-label-sm text-[11px] border border-sky-500/25"
        title="Chế độ Internet Cloud: đối phương đang ngoại tuyến, tin gửi đi được lưu hàng đợi Offline 30 ngày"
      >
        <span className="w-1.5 h-1.5 rounded-full bg-sky-500" />
        <span>{compact ? 'Cloud Offline Queue' : 'Cloud Internet • Gửi bù khi online'}</span>
      </span>
    );
  }

  return (
    <span
      className="inline-flex items-center gap-1.5 px-2.5 py-0.5 rounded-full bg-secondary-container/15 text-secondary font-label-sm text-[11px] border border-secondary/25"
      title="Đang thiết lập lại kết nối tới máy chủ Matching"
    >
      <span className="w-1.5 h-1.5 rounded-full bg-amber-500 animate-pulse" />
      <span>{compact ? 'Đang kết nối...' : 'Đang kết nối máy chủ...'}</span>
    </span>
  );
};
