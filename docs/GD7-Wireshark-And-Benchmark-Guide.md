# GĐ7 - Hướng dẫn Bắt gói Wireshark & Phân tích Kết quả Đo kiểm TCP vs. UDP trên LAN

## 1. Bộ lọc Wireshark (Wireshark Display Filters) cho từng tính năng của Đồ án

Khi mở **Wireshark** trên Laptop:
- Nếu bắt gói giữa **Laptop (`172.20.10.2`)** và **Điện thoại (`172.20.10.1`)**: Chọn card mạng **`Wi-Fi`**.
- Nếu bắt gói giữa **Agent A (`9101/9201/9301`)** và **Agent B (`9102/9202/9302`)** chạy chế độ Dual Mode trên cùng Laptop: Chọn thêm card **`Adapter for loopback traffic capture` (Npcap Loopback)**.

### Bảng 6 Bộ lọc Wireshark cần chụp ảnh đưa vào Báo cáo:

| STT | Mục cần bắt gói & chú thích | Câu lệnh lọc nhập vào ô Display Filter của Wireshark | Dấu hiệu nhận biết & Chú thích trên ảnh chụp |
| :-: | :--- | :--- | :--- |
| **1** | **Tổng hợp toàn bộ gói tin của Đồ án** | `tcp.port in {8080, 9001, 9002, 9101, 9102, 9301, 9302} or udp.port in {8888, 8889, 9201, 9202}` | Thấy đồng thời cả lưu lượng Server (`8080`, `8888`, `8889`) và lưu lượng P2P trực tiếp (`9101-9302`). |
| **2** | **TCP 3-Way Handshake & 4-Way FIN Teardown** | `tcp.port in {9101, 9102} and (tcp.flags.syn == 1 or tcp.flags.fin == 1)` | - **3-Way Handshake**: Gói 1 `[SYN] Seq=0`, Gói 2 `[SYN, ACK] Seq=0 Ack=1`, Gói 3 `[ACK] Seq=1 Ack=1`.<br>- **Đóng kết nối**: Các gói `[FIN, ACK]` và `[ACK]` khi tắt Agent. |
| **3** | **WebSocket Upgrade Handshake (RFC 6455)** | `http and (tcp.port == 8080 or tcp.port == 9001 or tcp.port == 9002)` | - Gói Request: `GET /ws-matching HTTP/1.1` (hoặc `GET / HTTP/1.1` ở cổng `9001`) có header `Upgrade: websocket`, `Sec-WebSocket-Key`.<br>- Gói Response: `HTTP/1.1 101 Switching Protocols` có `Sec-WebSocket-Accept`. |
| **4** | **UDP Broadcast Discovery & UDP Heartbeat** | `udp.port == 8888 or udp.port == 8889` | - Cổng `8888`: Gói `DISCOVER_MATCHING_SERVER` gửi tới `255.255.255.255` hoặc `172.20.10.15` và gói trả lời Unicast `MATCHING_SERVER_HERE`.<br>- Cổng `8889`: Gói `HEARTBEAT|1|172.20.10.2|...` mỗi 5 giây. |
| **5** | **Khung Chat P2P TCP (`0x4D 0x50` = `'MP'`)** | `tcp.port in {9101, 9102} and tcp.len > 0` | Mở phần **TCP Payload (Data)** ở khung dưới Wireshark sẽ thấy đúng 2 byte đầu là `4d 50` (`MP`), byte thứ 3 là `01` (`TYPE_CHAT_MESSAGE`) hoặc `02` (`TYPE_CHAT_ACK`), 4 byte tiếp theo là độ dài Big-Endian, theo sau là chuỗi JSON UTF-8. |
| **6** | **GĐ6 Unreliable UDP vs. Reliable-UDP ARQ** | `udp.port in {9201, 9202}` | - Gói `TYPING|1|true|18` (chỉ có 1 chiều, không có ACK).<br>- Gói `RUDP_DATA|1001|1|...` luôn có gói `RUDP_ACK|1001|2|OK` đi chiều ngược lại. |
