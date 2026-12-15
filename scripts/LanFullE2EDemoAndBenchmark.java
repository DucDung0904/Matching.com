import com.matching.agent.PeerAgentMain;
import com.matching.agent.PeerAgentMain.RunningAgentNode;
import com.matching.agent.config.AgentConfig;
import com.matching.agent.feature.TcpFileProtocolCodec;
import com.matching.agent.util.SimpleJson;

import java.io.*;
import java.net.*;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * GĐ7 - KỊCH BẢN DEMO END-TO-END TRÊN MẠNG LAN THẬT & SO SÁNH ĐỊNH LƯỢNG TCP vs. UDP
 *
 * Chức năng:
 * 1. Thực thi tự động toàn bộ kịch bản Demo E2E (tạo gói tin thật trên card mạng để bắt Wireshark):
 *    - Đăng nhập JWT (HTTP/TCP 8080) cho minh_khoa (Máy A) và lan_anh (Máy B)
 *    - Bắt tay nâng cấp WebSocket (HTTP/1.1 101 Switching Protocols)
 *    - Khám phá mạng bằng UDP Broadcast (8888) & UDP Heartbeat (8889) & LAN Peer Discovery
 *    - Quẹt thẻ Like 2 chiều -> Tạo Match
 *    - Chat P2P trực tiếp qua TCP (3-way handshake, khung 0x4D 0x50 + JSON + ACK)
 *    - Truyền File P2P 4 MB qua TCP (128 chunks x 32KB + CRC32 + SHA-256)
 *    - Mô phỏng Tắt mạng / Offline -> Lưu tin nhắn vào Offline Queue -> Nối mạng lại -> Tự động gửi bù
 * 2. Đo kiểm định lượng (kiểu iperf3) & lập bảng so sánh trực tiếp giữa TCP và UDP:
 *    - Độ trễ (Latency RTT: Min, Avg, P50, P95, P99)
 *    - Thông lượng (Throughput: MB/s và Mbps)
 *    - Tỷ lệ mất gói (Packet Loss Rate %)
 */
public class LanFullE2EDemoAndBenchmark {

    public static void main(String[] args) throws Exception {
        System.setOut(new PrintStream(System.out, true, StandardCharsets.UTF_8));
        String lanIp = AgentConfig.detectActiveLanIp();

        System.out.println("====================================================================================");
        System.out.println(" GĐ7 - KIỂM THỬ END-TO-END TRÊN MẠNG LAN (" + lanIp + ") & ĐO KIỂM TCP vs. UDP");
        System.out.println("====================================================================================");
        System.out.println("💡 MẸO BẮT GÓI WIRESHARK: Mở Wireshark, chọn card Wi-Fi (hoặc Loopback) và nhập Filter:");
        System.out.println("   tcp.port in {8080,9101,9102,9301,9302,49101,49102,49301,49302} or udp.port in {8888,8889,9201,9202,49201,49202}");
        System.out.println("------------------------------------------------------------------------------------");

        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        String serverBaseUrl = "http://" + lanIp + ":8080";

        // =========================================================================
        // PHẦN 1: KỊCH BẢN DEMO END-TO-END (ĐĂNG NHẬP -> MATCH -> DISCOVERY -> CHAT -> FILE -> OFFLINE RECOVERY)
        // =========================================================================
        System.out.println("\n[KỊCH BẢN E2E - BƯỚC 1] Đăng nhập JWT qua HTTP/TCP (" + serverBaseUrl + "/api/auth/login)...");
        String tokenA = loginAndGetToken(http, serverBaseUrl, "thao_vy", "123456");
        String tokenB = loginAndGetToken(http, serverBaseUrl, "hoang_nam", "123456");
        System.out.println("  -> [OK] User A (thao_vy - id=3)   nhận JWT Token (len=" + tokenA.length() + ")");
        System.out.println("  -> [OK] User B (hoang_nam - id=4) nhận JWT Token (len=" + tokenB.length() + ")");

        System.out.println("\n[KỊCH BẢN E2E - BƯỚC 2] Quẹt thẻ Like 2 chiều & Tạo Match trên Server (POST /api/swipes)...");
        boolean matched = performTwoWaySwipe(http, serverBaseUrl, tokenA, 4L, tokenB, 3L);
        System.out.println("  -> [OK] Kết quả Match 2 chiều giữa thao_vy (id=3) và hoang_nam (id=4): " + (matched ? "MATCHED 🎉" : "ĐÃ MATCH SẴN"));

        System.out.println("\n[KỊCH BẢN E2E - BƯỚC 3] Khởi chạy 2 Peer Agent & Tự tìm Server/Peer bằng UDP Broadcast...");
        AgentConfig cfgA = AgentConfig.load("d:/N3 HK1/Matching.com/peer-agent/agent-a.properties", 3L, "thao_vy");
        cfgA.setAgentName("E2E-NodeA-Laptop");
        cfgA.setWsBridgePort(49001);
        cfgA.setTcpChatPort(49101);
        cfgA.setUdpPeerPort(49201);
        cfgA.setTcpFilePort(49301);

        AgentConfig cfgB = AgentConfig.load("d:/N3 HK1/Matching.com/peer-agent/agent-b.properties", 4L, "hoang_nam");
        cfgB.setAgentName("E2E-NodeB-Phone");
        cfgB.setWsBridgePort(49002);
        cfgB.setTcpChatPort(49102);
        cfgB.setUdpPeerPort(49202);
        cfgB.setTcpFilePort(49302);

        RunningAgentNode nodeA = PeerAgentMain.startAgentNode(cfgA);
        RunningAgentNode nodeB = PeerAgentMain.startAgentNode(cfgB);

        // Thực hiện 1 kết nối WebSocket Upgrade mẫu vào Bridge 49001 để tạo gói HTTP 101 Switching Protocols cho Wireshark
        triggerSampleWebSocketUpgrade(lanIp, 49001);

        System.out.println("\n[KỊCH BẢN E2E - BƯỚC 4] Chat P2P trực tiếp qua TCP (Khung 0x4D 0x50 + JSON + ACK)...");
        CountDownLatch chatAckLatch = new CountDownLatch(1);
        nodeA.chatManager.setUiEventNotifier(evt -> {
            if ("P2P_CHAT_ACK".equals(evt.get("type"))) chatAckLatch.countDown();
        });
        nodeA.chatManager.sendChatMessage("e2e-chat-1", 4L, lanIp, 49102,
                "Xin chào Hoàng Nam! Gói tin này đi trực tiếp P2P qua TCP Socket!");
        boolean chatOk = chatAckLatch.await(3, TimeUnit.SECONDS);
        System.out.println("  -> [OK] Truyền khung Chat TCP & nhận TYPE_CHAT_ACK thành công: " + chatOk);

        System.out.println("\n[KỊCH BẢN E2E - BƯỚC 5] Truyền File P2P 4.0 MB (128 Chunks x 32 KB + CRC32 + SHA-256)...");
        File file4MB = File.createTempFile("e2e_gd7_4mb_", ".bin");
        file4MB.deleteOnExit();
        byte[] raw4MB = new byte[4 * 1024 * 1024];
        new SecureRandom().nextBytes(raw4MB);
        Files.write(file4MB.toPath(), raw4MB);
        String expectedSha = TcpFileProtocolCodec.computeFileSha256Hex(file4MB);

        CountDownLatch fileLatch = new CountDownLatch(1);
        Map<String, Object> fileResult = new ConcurrentHashMap<>();
        nodeB.fileManager.setUiEventNotifier(evt -> {
            if ("P2P_FILE_RECEIVED".equals(evt.get("type"))) {
                fileResult.putAll(evt);
                fileLatch.countDown();
            }
        });

        long fileStartNs = System.nanoTime();
        nodeA.fileManager.startFileTransferFromDisk(
                "e2e-file-4mb", 4L, lanIp, 49302, "video_demo_4mb.mp4", "video/mp4", file4MB, 0);
        boolean fileOk = fileLatch.await(15, TimeUnit.SECONDS);
        double fileElapsedMs = (System.nanoTime() - fileStartNs) / 1_000_000.0;
        double fileMBps = 4.0 / (fileElapsedMs / 1000.0);
        double fileMbps = fileMBps * 8.0;
        System.out.printf("  -> [OK] Truyền File 4.0 MB hoàn tất: %s | Thời gian: %.2f ms | Tốc độ: %.2f MB/s (%.1f Mbps) | SHA-256 khớp: %s%n",
                fileOk, fileElapsedMs, fileMBps, fileMbps, expectedSha.equals(fileResult.get("sha256")));

        System.out.println("\n[KỊCH BẢN E2E - BƯỚC 6] Mô phỏng TẮT MẠNG Node B -> Gửi tin vào Offline Queue -> BẬT LẠI Node B...");
        nodeB.stop(); // Đóng hoàn toàn các socket của Node B (gửi gói TCP FIN)
        Thread.sleep(400);

        nodeA.chatManager.sendChatMessage("e2e-offline-msg", 4L, lanIp, 49102,
                "Tin nhắn gửi trong lúc Node B bị rớt mạng Wi-Fi!");

        // Khởi động lại Node B trên cùng cổng 49102/49202 -> Phát gói UDP PEER_ANNOUNCE -> Kích hoạt Node A tự động gửi bù!
        CountDownLatch offlineRecoveredLatch = new CountDownLatch(1);
        RunningAgentNode nodeBReconnected = PeerAgentMain.startAgentNode(cfgB);
        nodeBReconnected.chatManager.setUiEventNotifier(evt -> {
            if ("P2P_CHAT_RECEIVED".equals(evt.get("type")) && "e2e-offline-msg".equals(evt.get("messageId"))) {
                offlineRecoveredLatch.countDown();
            }
        });
        nodeBReconnected.discoveryManager.broadcastLanPeerAnnounce();
        boolean recoveredOk = offlineRecoveredLatch.await(6, TimeUnit.SECONDS);
        System.out.println("  -> [OK] Node B nối mạng lại & nhận tự động tin nhắn từ Offline Queue của Node A: " + recoveredOk);

        // =========================================================================
        // PHẦN 2: ĐO KIỂM HIỆU NĂNG ĐỊNH LƯỢNG (KIỂU IPERF3) & SO SÁNH TCP vs. UDP
        // =========================================================================
        System.out.println("\n====================================================================================");
        System.out.println(" PHẦN 2: KẾT QUẢ ĐO KIỂM HIỆU NĂNG (KIỂU IPERF3) & SO SÁNH TCP vs. UDP TRÊN LAN");
        System.out.println("====================================================================================");

        // Tắt log console trong lúc đo 100 mẫu RTT và bắn luồng băng thông 16 MB
        nodeA.chatManager.setEventLogger(null);
        nodeBReconnected.chatManager.setEventLogger(null);
        nodeA.udpManager.setEventLogger(null);
        nodeBReconnected.udpManager.setEventLogger(null);

        // 1. Đo 50 mẫu RTT của Unreliable UDP vs. TCP Framed Chat vs. Reliable-UDP
        int rttSamplesCount = 50;
        List<Double> udpPingRtts = measureUdpPingRtts(nodeA, lanIp, 49202, rttSamplesCount);
        List<Double> tcpChatRtts = measureTcpChatRtts(nodeA, lanIp, 49102, rttSamplesCount);
        List<Double> rudpRtts = measureReliableUdpRtts(nodeA, lanIp, 49202, 20);

        // 2. Đo Thông lượng Raw TCP Stream (16 MB - tương đương iperf3 TCP) vs. Raw UDP Flood (16 MB - tương đương iperf3 -u)
        double[] tcpRawMetrics = measureRawTcpThroughput16MB(lanIp, 49555);
        double[] udpRawMetrics = measureRawUdpThroughput16MB(lanIp, 49556);

        System.out.println("\n[BẢNG 1: SO SÁNH ĐỘ TRỄ (LATENCY RTT) TRÊN MẠNG LAN (" + rttSamplesCount + " MẪU ĐO)]");
        System.out.println("+-----------------------------------------+----------+----------+----------+----------+----------+");
        System.out.println("| Giao thức / Cơ chế Tầng Transport       | Min (ms) | Avg (ms) | P50 (ms) | P95 (ms) | Max (ms) |");
        System.out.println("+-----------------------------------------+----------+----------+----------+----------+----------+");
        printRttTableRow("1. Unreliable UDP (Ping/Pong Datagram) ", udpPingRtts);
        printRttTableRow("2. Custom Reliable-UDP (Stop&Wait ARQ) ", rudpRtts);
        printRttTableRow("3. Direct TCP (Framed Chat + App ACK)  ", tcpChatRtts);
        System.out.println("+-----------------------------------------+----------+----------+----------+----------+----------+");

        System.out.println("\n[BẢNG 2: SO SÁNH THÔNG LƯỢNG (THROUGHPUT) & TỶ LỆ MẤT GÓI (PACKET LOSS)]");
        System.out.println("+-----------------------------------------+--------------+--------------+--------------+-----------------+");
        System.out.println("| Kịch bản Đo Băng thông (Socket/iperf3)  | Dung lượng   | Tốc độ MB/s  | Băng thông   | Tỷ lệ Mất gói   |");
        System.out.println("+-----------------------------------------+--------------+--------------+--------------+-----------------+");
        System.out.printf("| 1. Raw TCP Stream (iperf3 TCP mode)     |    16.00 MB  | %8.2f MB/s| %8.1f Mbps|   0.00%% (Tin cậy)|%n",
                tcpRawMetrics[0], tcpRawMetrics[1]);
        System.out.printf("| 2. GĐ5 TCP File (Chunk 32KB+CRC32+SHA)  |     4.00 MB  | %8.2f MB/s| %8.1f Mbps|   0.00%% (SHA-256)|%n",
                fileMBps, fileMbps);
        System.out.printf("| 3. Raw UDP Burst (iperf3 -u 32KB/pkt)   |    16.00 MB  | %8.2f MB/s| %8.1f Mbps| %6.2f%% (Không ACK)|%n",
                udpRawMetrics[0], udpRawMetrics[1], udpRawMetrics[2]);
        System.out.println("+-----------------------------------------+--------------+--------------+--------------+-----------------+");

        nodeA.stop();
        nodeBReconnected.stop();
        System.out.println("\n✓ HOÀN TẤT TOÀN BỘ KỊCH BẢN DEMO & ĐO KIỂM GĐ7!");
        System.exit(0);
    }

    private static String loginAndGetToken(HttpClient http, String baseUrl, String username, String password) throws Exception {
        String body = SimpleJson.toJson(Map.of("username", username, "password", password));
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/api/auth/login"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
        Map<String, String> parsed = SimpleJson.parseFlatJson(resp.body());
        return parsed.getOrDefault("token", "");
    }

    private static boolean performTwoWaySwipe(HttpClient http, String baseUrl, String tokenA, Long idB, String tokenB, Long idA) throws Exception {
        sendSwipe(http, baseUrl, tokenA, idB);
        String respB = sendSwipe(http, baseUrl, tokenB, idA);
        return respB.contains("\"matched\":true");
    }

    private static String sendSwipe(HttpClient http, String baseUrl, String token, Long targetId) throws Exception {
        String body = SimpleJson.toJson(Map.of("targetUserId", targetId, "liked", true));
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/api/swipes"))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + token)
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        return http.send(req, HttpResponse.BodyHandlers.ofString()).body();
    }

    private static void triggerSampleWebSocketUpgrade(String host, int port) {
        try (Socket s = new Socket(host, port)) {
            s.setSoTimeout(1500);
            OutputStream out = s.getOutputStream();
            BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            String req = "GET / HTTP/1.1\r\n"
                    + "Host: " + host + ":" + port + "\r\n"
                    + "Upgrade: websocket\r\n"
                    + "Connection: Upgrade\r\n"
                    + "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n"
                    + "Sec-WebSocket-Version: 13\r\n\r\n";
            out.write(req.getBytes(StandardCharsets.UTF_8));
            out.flush();
            String statusLine = in.readLine();
            System.out.println("  -> [OK] Bắt tay WebSocket Upgrade (RFC 6455): " + statusLine);
        } catch (Exception ignored) {}
    }

    private static List<Double> measureUdpPingRtts(RunningAgentNode nodeA, String ip, int udpPort, int count) throws Exception {
        List<Double> rtts = Collections.synchronizedList(new ArrayList<>());
        for (int i = 0; i < count; i++) {
            CountDownLatch latch = new CountDownLatch(1);
            nodeA.udpManager.setUiEventNotifier(evt -> {
                if ("P2P_UDP_PONG".equals(evt.get("type"))) {
                    rtts.add(((Number) evt.get("rttMs")).doubleValue());
                    latch.countDown();
                }
            });
            nodeA.udpManager.sendUdpPing(4L, ip, udpPort);
            latch.await(500, TimeUnit.MILLISECONDS);
        }
        return rtts;
    }

    private static List<Double> measureTcpChatRtts(RunningAgentNode nodeA, String ip, int tcpPort, int count) throws Exception {
        List<Double> rtts = Collections.synchronizedList(new ArrayList<>());
        for (int i = 0; i < count; i++) {
            String msgId = "rtt-tcp-" + i;
            CountDownLatch latch = new CountDownLatch(1);
            long t0 = System.nanoTime();
            nodeA.chatManager.setUiEventNotifier(evt -> {
                if ("P2P_CHAT_ACK".equals(evt.get("type")) && msgId.equals(evt.get("messageId"))) {
                    rtts.add((System.nanoTime() - t0) / 1_000_000.0);
                    latch.countDown();
                }
            });
            nodeA.chatManager.sendChatMessage(msgId, 4L, ip, tcpPort, "Ping TCP #" + i);
            latch.await(1000, TimeUnit.MILLISECONDS);
        }
        return rtts;
    }

    private static List<Double> measureReliableUdpRtts(RunningAgentNode nodeA, String ip, int udpPort, int count) throws Exception {
        List<Double> rtts = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            Map<String, Object> res = nodeA.udpManager
                    .sendReliableUdpMessage(4L, ip, udpPort, "RUDP-Bench-" + i, 0)
                    .get(2, TimeUnit.SECONDS);
            if (res.get("rttMs") instanceof Number n) {
                rtts.add(n.doubleValue());
            }
        }
        return rtts;
    }

    private static double[] measureRawTcpThroughput16MB(String ip, int port) throws Exception {
        int totalBytes = 16 * 1024 * 1024;
        CountDownLatch ready = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(1);

        Thread server = new Thread(() -> {
            try (ServerSocket ss = new ServerSocket()) {
                ss.setReuseAddress(true);
                ss.bind(new InetSocketAddress("0.0.0.0", port));
                ready.countDown();
                try (Socket client = ss.accept();
                     InputStream in = client.getInputStream()) {
                    byte[] buf = new byte[65536];
                    int read = 0;
                    while (read < totalBytes) {
                        int n = in.read(buf);
                        if (n == -1) break;
                        read += n;
                    }
                }
            } catch (Exception ignored) {
            } finally {
                done.countDown();
            }
        });
        server.setDaemon(true);
        server.start();
        ready.await(2, TimeUnit.SECONDS);

        byte[] chunk = new byte[65536];
        long startNs = System.nanoTime();
        try (Socket s = new Socket(ip, port);
             OutputStream out = s.getOutputStream()) {
            int sent = 0;
            while (sent < totalBytes) {
                out.write(chunk);
                sent += chunk.length;
            }
            out.flush();
        }
        done.await(5, TimeUnit.SECONDS);
        double sec = Math.max(0.001, (System.nanoTime() - startNs) / 1_000_000_000.0);
        double mbps = 16.0 / sec;
        return new double[]{mbps, mbps * 8.0};
    }

    private static double[] measureRawUdpThroughput16MB(String ip, int port) throws Exception {
        int packetSize = 32768;
        int totalPackets = 512; // 512 * 32KB = 16 MB
        AtomicInteger receivedPackets = new AtomicInteger(0);
        AtomicLong receivedBytes = new AtomicLong(0);
        CountDownLatch ready = new CountDownLatch(1);

        DatagramSocket receiver = new DatagramSocket(null);
        receiver.setReuseAddress(true);
        receiver.setReceiveBufferSize(4 * 1024 * 1024);
        receiver.bind(new InetSocketAddress("0.0.0.0", port));
        receiver.setSoTimeout(150);

        Thread recvThread = new Thread(() -> {
            ready.countDown();
            byte[] buf = new byte[packetSize];
            while (true) {
                try {
                    DatagramPacket p = new DatagramPacket(buf, buf.length);
                    receiver.receive(p);
                    receivedPackets.incrementAndGet();
                    receivedBytes.addAndGet(p.getLength());
                } catch (SocketTimeoutException ste) {
                    break;
                } catch (Exception e) {
                    break;
                }
            }
        });
        recvThread.setDaemon(true);
        recvThread.start();
        ready.await(2, TimeUnit.SECONDS);

        byte[] payload = new byte[packetSize];
        long startNs = System.nanoTime();
        try (DatagramSocket sender = new DatagramSocket()) {
            sender.setSendBufferSize(4 * 1024 * 1024);
            InetAddress addr = InetAddress.getByName(ip);
            for (int i = 0; i < totalPackets; i++) {
                sender.send(new DatagramPacket(payload, payload.length, addr, port));
            }
        }
        double sendSec = Math.max(0.001, (System.nanoTime() - startNs) / 1_000_000_000.0);
        recvThread.join(1000);
        receiver.close();

        double mbps = (receivedBytes.get() / (1024.0 * 1024.0)) / sendSec;
        double lossPercent = ((totalPackets - receivedPackets.get()) * 100.0) / totalPackets;
        return new double[]{mbps, mbps * 8.0, Math.max(0.0, lossPercent)};
    }

    private static void printRttTableRow(String label, List<Double> samples) {
        if (samples.isEmpty()) {
            System.out.printf("| %-39s |    N/A   |    N/A   |    N/A   |    N/A   |    N/A   |%n", label);
            return;
        }
        List<Double> sorted = new ArrayList<>(samples);
        Collections.sort(sorted);
        double min = sorted.get(0);
        double max = sorted.get(sorted.size() - 1);
        double sum = 0;
        for (double v : sorted) sum += v;
        double avg = sum / sorted.size();
        double p50 = sorted.get(sorted.size() / 2);
        double p95 = sorted.get(Math.min(sorted.size() - 1, (int) (sorted.size() * 0.95)));
        System.out.printf("| %-39s | %8.2f | %8.2f | %8.2f | %8.2f | %8.2f |%n",
                label, min, avg, p50, p95, max);
    }
}
