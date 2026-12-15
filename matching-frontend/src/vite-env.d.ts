/// <reference types="vite/client" />

interface ImportMetaEnv {
  readonly VITE_LAN_SERVER_IP: string;
  readonly VITE_API_BASE_URL: string;
  readonly VITE_SERVER_WS_URL: string;
  readonly VITE_DEFAULT_AGENT_A_WS: string;
  readonly VITE_DEFAULT_AGENT_B_WS: string;
}

interface ImportMeta {
  readonly env: ImportMetaEnv;
}
