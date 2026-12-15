/**
 * Điểm duy nhất cấu hình và đọc địa chỉ mạng từ biến môi trường (.env.development).
 * Tuân thủ Nguyên tắc cốt lõi số 4: Không hard-code localhost hay IP tĩnh trong mã nguồn.
 */
export const ENV = {
  get API_BASE_URL(): string {
    return import.meta.env.VITE_API_BASE_URL;
  },
  get SERVER_WS_URL(): string {
    return import.meta.env.VITE_SERVER_WS_URL;
  },
  get AGENT_A_WS_URL(): string {
    return import.meta.env.VITE_DEFAULT_AGENT_A_WS;
  },
  get AGENT_B_WS_URL(): string {
    return import.meta.env.VITE_DEFAULT_AGENT_B_WS;
  },
  get LAN_SERVER_IP(): string {
    return import.meta.env.VITE_LAN_SERVER_IP;
  },
};

function normalizeAgentUrlForCurrentHost(rawUrl: string): string {
  const trimmed = (rawUrl || '').trim();
  if (!trimmed) return trimmed;
  if (typeof window === 'undefined') return trimmed;

  const host = window.location.hostname;
  const isLocalHost = host === 'localhost' || host === '127.0.0.1';
  if (!isLocalHost && ENV.LAN_SERVER_IP) {
    return trimmed
      .replace('ws://127.0.0.1:', `ws://${ENV.LAN_SERVER_IP}:`)
      .replace('ws://localhost:', `ws://${ENV.LAN_SERVER_IP}:`);
  }
  return trimmed;
}

/**
 * Trả về danh sách ứng viên WebSocket Bridge của Peer Agent theo thứ tự ưu tiên cho userId.
 * - userId lẻ (1, 3, 5, ...) ưu tiên Agent A (9001), dự phòng Agent B (9002).
 * - userId chẵn (2, 4, 6, ...) ưu tiên Agent B (9002), dự phòng Agent A (9001).
 * - Khi Agent ưu tiên đang phục vụ một user khác (AGENT_BUSY), PeerAgentClient sẽ tự chuyển sang Agent còn lại.
 */
export function resolveAgentWsCandidatesForUser(userId?: number): string[] {
  const agentA = normalizeAgentUrlForCurrentHost(ENV.AGENT_A_WS_URL);
  const agentB = normalizeAgentUrlForCurrentHost(ENV.AGENT_B_WS_URL);

  const customOverride =
    typeof sessionStorage !== 'undefined'
      ? sessionStorage.getItem('MATCHING_AGENT_WS_URL')
      : null;

  const ordered: string[] = [];
  if (customOverride && customOverride.trim().length > 0) {
    ordered.push(customOverride.trim());
  }

  const preferAgentB = typeof userId === 'number' && userId > 0 && userId % 2 === 0;
  if (preferAgentB) {
    ordered.push(agentB, agentA);
  } else {
    ordered.push(agentA, agentB);
  }

  return Array.from(new Set(ordered.filter((u) => u && u.length > 0)));
}

export function resolveAgentWsUrlForUser(userId?: number): string {
  return resolveAgentWsCandidatesForUser(userId)[0] || ENV.AGENT_A_WS_URL;
}
