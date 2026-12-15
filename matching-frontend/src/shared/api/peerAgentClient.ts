export interface PeerAgentClientOptions {
  wsUrl?: string;
  wsUrls?: string[];
  userId: number;
  username: string;
  authToken?: string;
  onStatusChange?: (connected: boolean) => void;
  onEvent?: (event: Record<string, unknown>) => void;
}

export class PeerAgentClient {
  private wsUrls: string[];
  private currentUrlIndex = 0;
  private busyHops = 0;
  private userId: number;
  private username: string;
  private authToken?: string;
  private onStatusChange?: (connected: boolean) => void;
  private onEvent?: (event: Record<string, unknown>) => void;
  private ws: WebSocket | null = null;
  private shouldReconnect = true;
  private reconnectTimer: number | null = null;

  constructor(options: PeerAgentClientOptions) {
    const candidates =
      options.wsUrls && options.wsUrls.length > 0
        ? options.wsUrls
        : options.wsUrl
        ? [options.wsUrl]
        : [];
    this.wsUrls = Array.from(new Set(candidates.filter(Boolean)));
    this.userId = options.userId;
    this.username = options.username;
    this.authToken = options.authToken;
    this.onStatusChange = options.onStatusChange;
    this.onEvent = options.onEvent;
  }

  connect(): void {
    this.cleanup();
    if (this.wsUrls.length === 0) {
      this.onStatusChange?.(false);
      return;
    }

    const activeUrl = this.wsUrls[this.currentUrlIndex % this.wsUrls.length];
    let didOpen = false;
    let switchedDueToBusy = false;

    try {
      this.ws = new WebSocket(activeUrl);

      this.ws.onopen = () => {
        didOpen = true;
        this.send({
          type: 'BIND_USER',
          userId: this.userId,
          username: this.username,
          ...(this.authToken ? { authToken: this.authToken } : {}),
        });
      };

      this.ws.onmessage = (evt) => {
        try {
          const parsed = JSON.parse(evt.data) as Record<string, unknown>;
          const type = String(parsed.type || '');

          if (type === 'AGENT_BOUND') {
            this.busyHops = 0;
            this.onStatusChange?.(true);
            this.onEvent?.(parsed);
            return;
          }

          if (type === 'AGENT_BUSY') {
            switchedDueToBusy = true;
            this.onStatusChange?.(false);
            this.cleanup();

            if (this.shouldReconnect && this.wsUrls.length > 1) {
              this.currentUrlIndex = (this.currentUrlIndex + 1) % this.wsUrls.length;
              this.busyHops += 1;
              const delayMs = this.busyHops < this.wsUrls.length ? 80 : 4000;
              if (this.busyHops >= this.wsUrls.length) {
                this.busyHops = 0;
              }
              this.reconnectTimer = window.setTimeout(() => this.connect(), delayMs);
            }
            return;
          }

          this.onEvent?.(parsed);
        } catch (err) {
          console.error('Lỗi đọc gói tin từ Peer Agent:', err);
        }
      };

      this.ws.onclose = () => {
        if (switchedDueToBusy) return;
        this.onStatusChange?.(false);
        if (this.shouldReconnect) {
          if (!didOpen && this.wsUrls.length > 1) {
            this.currentUrlIndex = (this.currentUrlIndex + 1) % this.wsUrls.length;
          }
          this.reconnectTimer = window.setTimeout(() => this.connect(), didOpen ? 3000 : 1200);
        }
      };

      this.ws.onerror = () => {
        // Bỏ qua lỗi kết nối khi Agent đang khởi động lại hoặc chuyển sang Agent dự phòng
      };
    } catch {
      this.onStatusChange?.(false);
    }
  }

  send(payload: Record<string, unknown>): boolean {
    if (this.ws && this.ws.readyState === WebSocket.OPEN) {
      this.ws.send(JSON.stringify(payload));
      return true;
    }
    return false;
  }

  private cleanup(): void {
    if (this.reconnectTimer !== null) {
      window.clearTimeout(this.reconnectTimer);
      this.reconnectTimer = null;
    }
    if (this.ws) {
      this.ws.onopen = null;
      this.ws.onmessage = null;
      this.ws.onclose = null;
      this.ws.onerror = null;
      try {
        this.ws.close();
      } catch {
        // ignore
      }
      this.ws = null;
    }
  }

  disconnect(): void {
    this.shouldReconnect = false;
    this.cleanup();
  }
}
