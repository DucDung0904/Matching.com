# GĐ0 - Thiết kế Hạ tầng Mạng LAN (1 Laptop + 1 Điện thoại phát Hotspot)

## 1. Sơ đồ mạng (Network Topology)

Trong kịch bản thực tế **1 Laptop + 1 Điện thoại (Hotspot)**:
- **Điện thoại (Smartphone)** vừa đóng vai trò **Wi-Fi Access Point / DHCP Server / Default Gateway**, vừa đóng vai trò **Thiết bị Người dùng B (User B)**.
  - Trên **Android Hotspot**: IP của Điện thoại thường là `192.168.43.1` (hoặc `192.168.137.1` / `10.x.x.1`), cấp cho Laptop IP `192.168.43.xxx/24`.
  - Trên **iPhone Hotspot**: IP của Điện thoại thường là `172.20.10.1/28`, cấp cho Laptop IP `172.20.10.2`.
  - *(Nếu cả Laptop và Điện thoại cùng bắt chung 1 Wi-Fi Router tại nhà/phòng lab: Router là `192.168.0.1`, Laptop là `192.168.0.150`, Điện thoại là `192.168.0.xxx`)*.

```text
+-----------------------------------------------------------------------------------+
|                        MẠNG LAN WI-FI / MOBILE HOTSPOT                            |
|                  (Cùng Subnet /24 - Không có AP Isolation)                        |
+-----------------------------------+-----------------------------------------------+
                                    |
         +--------------------------+--------------------------+
         | (Sóng Wi-Fi 802.11 - Gói tin IP/TCP/UDP thật)       |
         v                                                     v
+----------------------------------------+   +--------------------------------------+
| 🖥️ MÁY 1: LAPTOP (Windows)             |   | 📱 MÁY 2: ĐIỆN THOẠI (Hotspot/Client)|
| IP LAN: 192.168.x.150 (hoặc .100)      |   | IP LAN: 192.168.x.1 (hoặc .101)      |
|----------------------------------------|   |--------------------------------------|
| 1. MySQL Server (XAMPP) : TCP 3306     |   | 1. Trình duyệt (Chrome / Safari)     |
| 2. Spring Boot Server   : TCP 0.0.0.0:8080 |    -> Mở http://<IP_LAPTOP>:5173     |
|    - REST API + STOMP WS               |   |    -> Đăng nhập tài khoản User B     |
|    - UDP Discovery Resp : UDP 0.0.0.0:8888 |                                      |
|    - UDP Heartbeat Recv : UDP 0.0.0.0:8889 | 2. Peer Agent B (User B):            |
| 3. React Vite DevServer : TCP 0.0.0.0:5173 |    - Chế độ A (Android Termux):      |
|                                        |   |      Chạy trực tiếp trên Điện thoại  |
| 4. Peer Agent A (User A):              |   |      IP: <IP_ĐIỆN_THOẠI>             |
|    - WS Bridge (Local)  : TCP 127.0.0.1:9001|     TCP Chat: 9101 | TCP File: 9301 |
|    - P2P TCP Chat       : TCP 0.0.0.0:9101 |      UDP Peer: 9201 | WS: 127.0.0.1:9001|
|    - P2P UDP Presence   : UDP 0.0.0.0:9201 |    - Chế độ B (iPhone / Không Termux):|
|    - P2P TCP File       : TCP 0.0.0.0:9301 |      Chạy Instance 2 trên Laptop/WSL |
|                                        |   |      WS Bridge: 0.0.0.0:9002         |
| 5. Trình duyệt Laptop (User A)         |   |      TCP Chat: 9102 | TCP File: 9302 |
|    -> Kết nối Agent A qua 127.0.0.1:9001|  |      UDP Peer: 9202                  |
+----------------------------------------+   +--------------------------------------+
```

## 2. Bảng quy hoạch IP và Port (Port Allocation Table)

| Thành phần | Dịch vụ / Chức năng | Giao thức Tầng Transport | Địa chỉ Bind | Port | Lý do chọn địa chỉ Bind & Giao thức |
| :--- | :--- | :---: | :---: | :---: | :--- |
| **MySQL (XAMPP)** | Lưu trữ User, Profile, Swipe, Match | **TCP** | `127.0.0.1` | `3306` | Chỉ Spring Boot trên cùng Laptop truy cập DB. |
| **Spring Boot Server** | REST API (Auth, Profile, Swipe) + WebSocket/STOMP (Signaling) | **TCP** | `0.0.0.0` | `8080` | Bind `0.0.0.0` để cả Laptop và Điện thoại trong LAN gọi được. |
| **Spring Boot Server** | Lắng nghe tìm kiếm Server trong LAN (Discovery Responder) | **UDP** | `0.0.0.0` | `8888` | Nhận gói UDP Broadcast `255.255.255.255:8888` từ các Peer Agent. |
| **Spring Boot Server** | Nhận nhịp tim (Heartbeat) từ các Peer Agent | **UDP** | `0.0.0.0` | `8889` | Gói nhỏ, tần suất cao (5s/lần), không cần bắt tay 3 bước. |
| **React (Vite)** | Giao diện Web cho Laptop & Điện thoại | **TCP** | `0.0.0.0` | `5173` | Cho phép Điện thoại mở trình duyệt truy cập UI qua Wi-Fi. |
| **Peer Agent A** | Cầu nối WebSocket cục bộ (React UI <-> Agent A) | **TCP** | `127.0.0.1` | `9001` | Giao tiếp nội bộ trên cùng máy giữa trình duyệt và Agent A. |
| **Peer Agent A** | Kênh Chat P2P trực tiếp giữa 2 người đã Match | **TCP** | `0.0.0.0` | `9101` | Đảm bảo tin nhắn không mất, đúng thứ tự (Custom Framing). |
| **Peer Agent A** | Kênh trạng thái "Đang nhập...", Online & Reliable-UDP | **UDP** | `0.0.0.0` | `9201` | Độ trễ cực thấp (Low latency) giữa 2 Peer. |
| **Peer Agent A** | Kênh truyền File/Ảnh P2P theo từng Chunk + SHA-256 | **TCP** | `0.0.0.0` | `9301` | Tách riêng khỏi cổng Chat để gửi file lớn không làm nghẽn tin nhắn chat (Head-of-Line Blocking). |
| **Peer Agent B** | Bộ cổng cho User B (khi chạy Instance 2 hoặc trên ĐT) | **TCP/UDP** | `0.0.0.0` | `9002` / `9102` / `9202` / `9302` | Tránh xung đột cổng (Port Conflict) nếu chạy 2 Agent, đồng thời vẫn đi qua IP LAN thật. |
