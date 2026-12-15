/**
 * Điểm duy nhất cấu hình và đọc địa chỉ mạng từ biến môi trường (LAN .env.development hoặc Vercel Cloud env).
 * Hỗ trợ chế độ Hybrid:
 * - LAN (HTTP): tự kết nối Peer Agent cục bộ (9001/9002) cho P2P TCP/UDP + SQLite.
 * - Cloud Internet (HTTPS / Vercel): tự suy diễn WSS từ VITE_API_BASE_URL và chạy Cloud Relay (STOMP + /api/chat/sync)
 *   mà không gây lỗi Mixed Content ws:// trên trình duyệt di động.
 */
function deriveWsUrlFromApiBase(apiBase: string): string {
  const trimmed = (apiBase || '').trim().replace(/\/+$/, '');
  if (!trimmed) return '';
  const withoutApi = trimmed.endsWith('/api') ? trimmed.slice(0, -4) : trimmed;
  if (withoutApi.startsWith('https://')) {
    return `wss://${withoutApi.slice(8)}/ws-matching`;
  }
  if (withoutApi.startsWith('http://')) {
    return `ws://${withoutApi.slice(7)}/ws-matching`;
  }
  return '';
}

export const ENV = {
  get API_BASE_URL(): string {
    return (import.meta.env.VITE_API_BASE_URL || 'http://127.0.0.1:8080/api').trim();
  },
  get SERVER_WS_URL(): string {
    const explicit = (import.meta.env.VITE_SERVER_WS_URL || '').trim();
    if (explicit) return explicit;
    return deriveWsUrlFromApiBase(this.API_BASE_URL) || 'ws://127.0.0.1:8080/ws-matching';
  },
  get AGENT_A_WS_URL(): string {
    return (import.meta.env.VITE_DEFAULT_AGENT_A_WS || '').trim();
  },
  get AGENT_B_WS_URL(): string {
    return (import.meta.env.VITE_DEFAULT_AGENT_B_WS || '').trim();
  },
  get LAN_SERVER_IP(): string {
    return (import.meta.env.VITE_LAN_SERVER_IP || '').trim();
  },
};

export function isHttpsOrigin(): boolean {
  return typeof window !== 'undefined' && window.location.protocol === 'https:';
}

export function shouldAutoConnectPeerAgent(): boolean {
  const customOverride =
    typeof sessionStorage !== 'undefined'
      ? (sessionStorage.getItem('MATCHING_AGENT_WS_URL') || '').trim()
      : '';
  if (customOverride.length > 0) {
    return true;
  }
  // Trên HTTPS Cloud (Vercel / Cloudflare Pages), không tự gọi ws:// LAN để tránh lỗi Mixed Content;
  // hệ thống chạy trực tiếp chế độ Cloud Relay (STOMP + /api/chat/sync).
  if (isHttpsOrigin()) {
    return false;
  }
  return Boolean(ENV.AGENT_A_WS_URL || ENV.AGENT_B_WS_URL);
}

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
 * Trả về danh sách ứng viên WebSocket Bridge của Peer Agent theo thứ tự ưu tiên cho userId (chế độ LAN).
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

  if (!isHttpsOrigin()) {
    const preferAgentB = typeof userId === 'number' && userId > 0 && userId % 2 === 0;
    if (preferAgentB) {
      ordered.push(agentB, agentA);
    } else {
      ordered.push(agentA, agentB);
    }
  }

  return Array.from(new Set(ordered.filter((u) => u && u.length > 0)));
}

export function resolveAgentWsUrlForUser(userId?: number): string {
  return resolveAgentWsCandidatesForUser(userId)[0] || ENV.AGENT_A_WS_URL;
}
