import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;

/**
 * GĐ0 - CÔNG CỤ KIỂM THỬ HẠ TẦNG MẠNG LAN (TCP & UDP SOCKET PROBE)
 * Chạy trực tiếp bằng Java 17+ không cần biên dịch thủ công:
 *     java scripts/LanNetworkProbe.java
 *
 * Chức năng:
 * 1. Mở TCP Port 8080 (0.0.0.0): Cung cấp trang web chẩn đoán LAN để Điện thoại truy cập thử.
 *    Ghi nhận IP thật và Ephemeral Port (cổng nguồn tạm thời) của Điện thoại khi kết nối vào.
 * 2. Mở TCP Port 9101 (TCP Chat) & 9301 (TCP File) trên 0.0.0.0 để kiểm tra bằng nmap / netstat.
 * 3. Mở UDP Port 8888 (0.0.0.0) với cờ SO_BROADCAST = true:
 *    Lắng nghe gói UDP Broadcast "DISCOVER_MATCHING_SERVER" và phản hồi Unicast.
 */
public class LanNetworkProbe {

    private static final int HTTP_SERVER_PORT = 8080;
    private static final int TCP_CHAT_PORT = 9101;
    private static final int TCP_FILE_PORT = 9301;
    private static final int UDP_DISCOVERY_PORT = 8888;

    private static final List<String> eventLogs = new CopyOnWriteArrayList<>();
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss");

    public static void main(String[] args) throws Exception {
        System.setOut(new PrintStream(System.out, true, StandardCharsets.UTF_8));
        System.out.println("==================================================================");
        System.out.println(" GĐ0 - LAN NETWORK PROBE (KIỂM TRA TẦNG TRANSPORT TCP/UDP)");
        System.out.println("==================================================================");

        List<String> lanIps = detectLanIpv4Addresses();
        String primaryIp = lanIps.isEmpty() ? "127.0.0.1" : lanIps.get(0);

        System.out.println("[+] Danh sách IPv4 LAN phát hiện trên Laptop:");
        for (String ip : lanIps) {
            System.out.println("    -> " + ip);
        }

        // 1. Khởi tạo UDP Discovery Listener trên 0.0.0.0:8888
        startUdpDiscoveryResponder(primaryIp);

        // 2. Khởi tạo các TCP ServerSocket mẫu (9101 - Chat, 9301 - File) để test Nmap & Firewall
        startDummyTcpSocket(TCP_CHAT_PORT, "P2P-TCP-Chat-Probe");
        startDummyTcpSocket(TCP_FILE_PORT, "P2P-TCP-File-Probe");

        // 3. Khởi tạo HTTP Diagnostic Server trên 0.0.0.0:8080
        HttpServer httpServer = HttpServer.create(new InetSocketAddress("0.0.0.0", HTTP_SERVER_PORT), 0);
        httpServer.createContext("/", exchange -> {
            InetSocketAddress remote = exchange.getRemoteAddress();
            String clientIp = remote.getAddress().getHostAddress();
            int clientPort = remote.getPort();
            String userAgent = exchange.getRequestHeaders().getFirst("User-Agent");

            String logMsg = String.format("[%s] HTTP/TCP Kết nối từ IP: %s (Ephemeral Source Port: %d) | UA: %s",
                    LocalTime.now().format(TIME_FMT), clientIp, clientPort,
                    userAgent != null && userAgent.length() > 50 ? userAgent.substring(0, 50) + "..." : userAgent);
            logEvent(logMsg);

            String html = buildDiagnosticHtml(primaryIp, lanIps, clientIp, clientPort);
            byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/html; charset=UTF-8");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });

        // Endpoint kích hoạt gửi thử gói UDP Broadcast từ giao diện web
        httpServer.createContext("/trigger-udp", exchange -> {
            String result = sendSelfTestUdpBroadcast();
            byte[] bytes = result.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=UTF-8");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });

        httpServer.setExecutor(Executors.newCachedThreadPool());
        httpServer.start();

        logEvent("Đã mở TCP HTTP Probe tại 0.0.0.0:" + HTTP_SERVER_PORT);
        System.out.println("------------------------------------------------------------------");
        System.out.println(">>> HƯỚNG DẪN KIỂM THỬ TRÊN ĐIỆN THOẠI (CÙNG HOTSPOT / WI-FI):");
        System.out.println("    Mở trình duyệt Chrome/Safari trên Điện thoại và truy cập:");
        System.out.println("    👉 http://" + primaryIp + ":" + HTTP_SERVER_PORT);
        System.out.println("------------------------------------------------------------------");
        System.out.println("Nhấn Ctrl + C để dừng Probe sau khi kiểm tra xong GĐ0.");

        // Gửi 1 gói UDP Broadcast tự kiểm tra sau khi khởi động 1 giây
        Thread.sleep(1000);
        sendSelfTestUdpBroadcast();
    }

    private static void startUdpDiscoveryResponder(String primaryIp) {
        Thread udpThread = new Thread(() -> {
            try (DatagramSocket udpSocket = new DatagramSocket(null)) {
                udpSocket.setReuseAddress(true);
                udpSocket.setBroadcast(true);
                udpSocket.bind(new InetSocketAddress("0.0.0.0", UDP_DISCOVERY_PORT));
                logEvent("Đã mở UDP Socket (SO_BROADCAST=true) tại 0.0.0.0:" + UDP_DISCOVERY_PORT);

                byte[] buf = new byte[1024];
                while (!Thread.currentThread().isInterrupted()) {
                    DatagramPacket packet = new DatagramPacket(buf, buf.length);
                    udpSocket.receive(packet);

                    String payload = new String(packet.getData(), 0, packet.getLength(), StandardCharsets.UTF_8).trim();
                    String senderIp = packet.getAddress().getHostAddress();
                    int senderPort = packet.getPort();

                    logEvent(String.format("[%s] Nhận UDP Datagram từ %s:%d -> \"%s\"",
                            LocalTime.now().format(TIME_FMT), senderIp, senderPort, payload));

                    if (payload.startsWith("DISCOVER_MATCHING_SERVER")) {
                        String reply = "MATCHING_SERVER_HERE|" + primaryIp + ":" + HTTP_SERVER_PORT;
                        byte[] replyBytes = reply.getBytes(StandardCharsets.UTF_8);
                        DatagramPacket replyPacket = new DatagramPacket(
                                replyBytes, replyBytes.length, packet.getAddress(), senderPort);
                        udpSocket.send(replyPacket);
                        logEvent(String.format("[%s] Đã phản hồi UDP Unicast tới %s:%d -> \"%s\"",
                                LocalTime.now().format(TIME_FMT), senderIp, senderPort, reply));
                    }
                }
            } catch (IOException e) {
                logEvent("[LỖI UDP " + UDP_DISCOVERY_PORT + "] " + e.getMessage());
            }
        }, "UDP-Discovery-Responder");
        udpThread.setDaemon(true);
        udpThread.start();
    }

    private static void startDummyTcpSocket(int port, String name) {
        Thread tcpThread = new Thread(() -> {
            try (ServerSocket serverSocket = new ServerSocket()) {
                serverSocket.setReuseAddress(true);
                serverSocket.bind(new InetSocketAddress("0.0.0.0", port));
                logEvent("Đã mở TCP ServerSocket (" + name + ") tại 0.0.0.0:" + port);

                while (!Thread.currentThread().isInterrupted()) {
                    Socket client = serverSocket.accept();
                    String remote = client.getInetAddress().getHostAddress() + ":" + client.getPort();
                    logEvent(String.format("[%s] TCP Handshake thành công vào cổng %d (%s) từ %s",
                            LocalTime.now().format(TIME_FMT), port, name, remote));
                    String banner = "MATCHING_P2P_PROBE_OK|" + name + "|PORT=" + port + "\n";
                    client.getOutputStream().write(banner.getBytes(StandardCharsets.UTF_8));
                    client.getOutputStream().flush();
                    client.close();
                }
            } catch (IOException e) {
                logEvent("[LỖI TCP " + port + "] " + e.getMessage());
            }
        }, name);
        tcpThread.setDaemon(true);
        tcpThread.start();
    }

    private static String sendSelfTestUdpBroadcast() {
        try (DatagramSocket sender = new DatagramSocket()) {
            sender.setBroadcast(true);
            sender.setSoTimeout(2000);

            String msg = "DISCOVER_MATCHING_SERVER|PROBE_TEST";
            byte[] data = msg.getBytes(StandardCharsets.UTF_8);

            // Gửi tới Limited Broadcast 255.255.255.255:8888
            DatagramPacket broadcastPacket = new DatagramPacket(
                    data, data.length, InetAddress.getByName("255.255.255.255"), UDP_DISCOVERY_PORT);
            sender.send(broadcastPacket);

            // Đợi phản hồi Unicast từ UDP Responder
            byte[] recvBuf = new byte[1024];
            DatagramPacket resp = new DatagramPacket(recvBuf, recvBuf.length);
            sender.receive(resp);
            String reply = new String(resp.getData(), 0, resp.getLength(), StandardCharsets.UTF_8);
            return "UDP Broadcast Test THÀNH CÔNG! Phản hồi nhận được: " + reply;
        } catch (Exception e) {
            return "UDP Broadcast Test thất bại: " + e.getMessage();
        }
    }

    private static List<String> detectLanIpv4Addresses() throws SocketException {
        List<String> result = new ArrayList<>();
        Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
        while (interfaces.hasMoreElements()) {
            NetworkInterface nif = interfaces.nextElement();
            if (!nif.isUp() || nif.isLoopback() || nif.isVirtual()) continue;
            String displayName = nif.getDisplayName().toLowerCase();
            if (displayName.contains("wsl") || displayName.contains("hyper-v") || displayName.contains("virtual")) {
                continue;
            }
            Enumeration<InetAddress> addrs = nif.getInetAddresses();
            while (addrs.hasMoreElements()) {
                InetAddress addr = addrs.nextElement();
                if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                    result.add(addr.getHostAddress());
                }
            }
        }
        return result;
    }

    private static void logEvent(String msg) {
        System.out.println(msg);
        eventLogs.add(0, msg);
        if (eventLogs.size() > 25) {
            eventLogs.remove(eventLogs.size() - 1);
        }
    }

    private static String buildDiagnosticHtml(String primaryIp, List<String> lanIps, String clientIp, int clientPort) {
        StringBuilder logsHtml = new StringBuilder();
        for (String log : eventLogs) {
            logsHtml.append("<li><code>").append(log.replace("<", "&lt;")).append("</code></li>");
        }
        return """
                <!DOCTYPE html>
                <html lang="vi">
                <head>
                    <meta charset="UTF-8">
                    <meta name="viewport" content="width=device-width, initial-scale=1.0">
                    <title>GĐ0 - Kiểm tra Hạ tầng LAN P2P Hybrid</title>
                    <style>
                        body { font-family: system-ui, -apple-system, sans-serif; background: #0f172a; color: #f8fafc; padding: 16px; max-width: 720px; margin: 0 auto; }
                        .card { background: #1e293b; border: 1px solid #334155; border-radius: 12px; padding: 16px; margin-bottom: 16px; }
                        .badge-ok { background: #10b981; color: #052e16; padding: 4px 10px; border-radius: 999px; font-weight: 700; font-size: 13px; }
                        h1 { font-size: 20px; color: #38bdf8; margin-top: 0; }
                        .ip-box { font-size: 18px; font-weight: bold; color: #fbbf24; }
                        button { background: #ec4899; color: white; border: none; padding: 12px 18px; border-radius: 8px; font-weight: bold; cursor: pointer; font-size: 15px; }
                        button:hover { background: #db2777; }
                        ul { padding-left: 18px; font-size: 13px; line-height: 1.6; color: #cbd5e1; }
                    </style>
                </head>
                <body>
                    <div class="card">
                        <span class="badge-ok">✓ KẾT NỐI LAN THÀNH CÔNG (GĐ0)</span>
                        <h1 style="margin-top:12px;">Hệ thống Matching Date P2P Hybrid</h1>
                        <p>Thiết bị của bạn đã kết nối TCP 3-way Handshake thành công tới Laptop Server qua mạng LAN!</p>
                        <hr style="border-color:#334155"/>
                        <p>🖥️ <b>IP LAN của Laptop (Server):</b> <span class="ip-box">%s</span></p>
                        <p>📱 <b>IP Thiết bị của bạn (Client):</b> <span class="ip-box">%s</span></p>
                        <p>🔌 <b>Cổng nguồn tạm thời (Client Ephemeral TCP Port):</b> <code>%d</code></p>
                        <p>📡 <b>Các cổng đang lắng nghe trên 0.0.0.0:</b> TCP <code>8080</code>, TCP <code>9101</code>, TCP <code>9301</code>, UDP <code>8888</code></p>
                        <button onclick="testUdp()">🚀 Bắn gói UDP Broadcast Discovery (Port 8888)</button>
                        <p id="udpResult" style="color:#34d399; font-weight:bold;"></p>
                    </div>
                    <div class="card">
                        <h3>Nhật ký Gói tin Tầng Transport (Real-time)</h3>
                        <ul>%s</ul>
                    </div>
                    <script>
                        async function testUdp() {
                            const res = await fetch('/trigger-udp');
                            const text = await res.text();
                            document.getElementById('udpResult').innerText = text;
                            setTimeout(() => location.reload(), 800);
                        }
                    </script>
                </body>
                </html>
                """.formatted(primaryIp, clientIp, clientPort, logsHtml.toString());
    }
}
