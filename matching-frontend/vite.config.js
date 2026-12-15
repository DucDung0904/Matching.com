import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';

// Cấu hình Vite cho mạng LAN (GĐ0 & GĐ2)
export default defineConfig({
  plugins: [react()],
  server: {
    // Bind 0.0.0.0 để Điện thoại kết nối cùng Hotspot/Wi-Fi truy cập được qua http://<IP_LAPTOP>:5173
    host: '0.0.0.0',
    port: 5173,
    strictPort: true,
    cors: true,
  },
});
