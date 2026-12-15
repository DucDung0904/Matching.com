import com.matching.agent.PeerAgentMain;
import com.matching.agent.PeerAgentMain.RunningAgentNode;
import com.matching.agent.chat.TcpChatFrameCodec;
import com.matching.agent.discovery.UdpDiscoveryPresenceManager.PeerEndpoint;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * BỘ CÔNG CỤ BENCHMARK & KIỂM THỬ CHUYÊN SÂU (MULTI-ROUND STRESS TEST & AUDIT
 * SUITE)
 * Đánh giá định lượng:
 * 1. Tốc độ & Tỷ lệ thành công của UDP Broadcast Server Discovery (30 vòng lặp
 * liên tiếp).
 * 2. Thời gian hội tụ (Convergence Time) của thuật toán LAN Peer-to-Peer UDP
 * Discovery.
 * 3. Thông lượng (Throughput - frames/sec & MB/sec) và Độ trễ (Latency
 * P50/P95/P99) của giao thức đóng khung TCP (500 khung liên tiếp).
 * 4. Khả năng chịu tải gói tin lớn (> 32KB, vượt xa ngưỡng MSS 1460 bytes của
 * tầng TCP/IP).
 * 5. Khả năng chống trùng lặp tin nhắn (Idempotency) và tốc độ phục hồi Offline
 * Queue khi rớt mạng đột ngột.
 */
public class BenchmarkAndAuditSuite {

    public static void main(String[] args) throws Exception {
        System.setOut(new PrintStream(System.out, true, StandardCharsets.UTF_8));
        System.out.println("================================================================================");
        System.out.println(" BỘ KIỂM THỬ ĐỊNH LƯỢNG & ĐÁNH GIÁ ĐỘ ỔN ĐỊNH HỆ THỐNG P2P HYBRID (MULTI-ROUND)");
        System.out.println("================================================================================");

        com.matching.agent.config.AgentConfig cfgA = com.matching.agent.config.AgentConfig.load(
                "d:/N3 HK1/Matching.com/peer-agent/agent-a.properties", 3L, "thao_vy");
        cfgA.setAgentName("BenchNode-A");
        cfgA.setWsBridgePort(19001);
        cfgA.setTcpChatPort(19101);
        cfgA.setUdpPeerPort(19201);
        cfgA.setTcpFilePort(19301);

        com.matching.agent.config.AgentConfig cfgB = com.matching.agent.config.AgentConfig.load(
                "d:/N3 HK1/Matching.com/peer-agent/agent-b.properties", 4L, "hoang_nam");
        cfgB.setAgentName("BenchNode-B");
        cfgB.setWsBridgePort(19002);
        cfgB.setTcpChatPort(19102);
        cfgB.setUdpPeerPort(19202);
        cfgB.setTcpFilePort(19302);

        RunningAgentNode nodeA = PeerAgentMain.startAgentNode(cfgA);
        RunningAgentNode nodeB = PeerAgentMain.startAgentNode(cfgB);

        nodeA.discoveryManager.setEventLogger(null);
        nodeB.discoveryManager.setEventLogger(null);
        nodeA.chatManager.setEventLogger(null);
        nodeB.chatManager.setEventLogger(null);

        Thread.sleep(600);

        // -------------------------------------------------------------------------
        // BÀI TEST 1: ĐO ĐỘ TRỄ & TỶ LỆ THÀNH CÔNG UDP BROADCAST SERVER DISCOVERY (30
        // LẦN)
        // -------------------------------------------------------------------------
        System.out.println("\n[BENCHMARK 1] Kiểm thử UDP Broadcast Server Discovery (30 vòng liên tiếp)...");
        int discoveryRounds = 30;
        int discoverySuccess = 0;
        List<Double> discoveryRtts = new ArrayList<>();

        for (int i = 0; i < discoveryRounds; i++) {
            long t0 = System.nanoTime();
            boolean ok = nodeA.discoveryManager.discoverServerViaUdpBroadcast();
            double elapsedMs = (System.nanoTime() - t0) / 1_000_000.0;
            if (ok) {
                discoverySuccess++;
                discoveryRtts.add(elapsedMs);
            }
        }
        printLatencyStats("UDP Broadcast Server Discovery (Port 8888)", discoveryRounds, discoverySuccess,
                discoveryRtts);

        // -------------------------------------------------------------------------
        // BÀI TEST 2: ĐO THỜI GIAN HỘI TỤ (CONVERGENCE TIME) CỦA PEER-TO-PEER LAN
        // DISCOVERY
        // -------------------------------------------------------------------------
        System.out.println("\n[BENCHMARK 2] Đo thời gian hội tụ 2 chiều của LAN Peer Discovery (10 vòng)...");
        int peerRounds = 10;
        int immediateBidirectionalCount = 0;
        List<Double> peerDiscoveryTimes = new ArrayList<>();

        for (int i = 0; i < peerRounds; i++) {
            nodeA.discoveryManager.getDiscoveredLanPeers().clear();
            nodeB.discoveryManager.getDiscoveredLanPeers().clear();

            long t0 = System.nanoTime();
            // Chỉ cho Node B phát 1 gói PEER_ANNOUNCE, kiểm tra xem cả A biết B VÀ B biết A
            // ngay lập tức không
            nodeB.discoveryManager.broadcastLanPeerAnnounce();

            long deadline = System.currentTimeMillis() + 300; // Đợi tối đa 300ms
            boolean bothKnowEachOther = false;
            while (System.currentTimeMillis() < deadline) {
                PeerEndpoint aKnowsB = nodeA.discoveryManager.getDiscoveredLanPeers().get(4L);
                PeerEndpoint bKnowsA = nodeB.discoveryManager.getDiscoveredLanPeers().get(3L);
                if (aKnowsB != null && bKnowsA != null) {
                    bothKnowEachOther = true;
                    break;
                }
                Thread.sleep(2);
            }
            double elapsedMs = (System.nanoTime() - t0) / 1_000_000.0;
            if (bothKnowEachOther) {
                immediateBidirectionalCount++;
                peerDiscoveryTimes.add(elapsedMs);
            }
        }
        System.out.printf("  -> Tỷ lệ hội tụ 2 chiều tức thì (< 300ms) sau 1 lần phát: %d/%d (%d%%)%n",
                immediateBidirectionalCount, peerRounds, (immediateBidirectionalCount * 100 / peerRounds));
        if (!peerDiscoveryTimes.isEmpty()) {
            printLatencyStats("LAN Peer Bidirectional Discovery", peerRounds, immediateBidirectionalCount,
                    peerDiscoveryTimes);
        } else {
            System.out.println(
                    "  -> [PHÁT HIỆN HẠN CHẾ #1] Node A nhận được PEER_ANNOUNCE của Node B nhưng KHÔNG phản hồi");
            System.out.println(
                    "     Unicast PEER_ANNOUNCE_ACK ngay lập tức, làm Node B phải đợi chu kỳ 5.000ms tiếp theo!");
        }

        // -------------------------------------------------------------------------
        // BÀI TEST 3: STRESS TEST 500 KHUNG TCP CHAT LIÊN TIẾP (ĐO THROUGHPUT & STICKY
        // PACKETS)
        // -------------------------------------------------------------------------
        System.out
                .println("\n[BENCHMARK 3] Stress Test 500 khung TCP P2P liên tiếp (Chống dính gói & Đo Throughput)...");
        int totalFrames = 500;
        CountDownLatch recvLatch = new CountDownLatch(totalFrames);
        CountDownLatch ackLatch = new CountDownLatch(totalFrames);
        AtomicInteger duplicateOrCorruptCount = new AtomicInteger(0);
        Set<String> receivedIds = ConcurrentHashMap.newKeySet();
        Map<String, Long> sendTimestampsNs = new ConcurrentHashMap<>();
        List<Double> ackRtts = Collections.synchronizedList(new ArrayList<>());

        nodeB.chatManager.setUiEventNotifier(evt -> {
            if ("P2P_CHAT_RECEIVED".equals(evt.get("type"))) {
                String id = String.valueOf(evt.get("messageId"));
                if (!receivedIds.add(id)) {
                    duplicateOrCorruptCount.incrementAndGet();
                }
                recvLatch.countDown();
            }
        });

        nodeA.chatManager.setUiEventNotifier(evt -> {
            if ("P2P_CHAT_ACK".equals(evt.get("type"))) {
                String id = String.valueOf(evt.get("messageId"));
                Long t0 = sendTimestampsNs.get(id);
                if (t0 != null) {
                    ackRtts.add((System.nanoTime() - t0) / 1_000_000.0);
                }
                ackLatch.countDown();
            }
        });

        String lanIp = nodeA.config.getAdvertiseIp();
        long burstStartNs = System.nanoTime();
        for (int i = 1; i <= totalFrames; i++) {
            String msgId = "stress-msg-" + i;
            sendTimestampsNs.put(msgId, System.nanoTime());
            nodeA.chatManager.sendChatMessage(msgId, 4L, lanIp, 19102,
                    "Nội dung kiểm thử tải cao khung #" + i + " - Kiểm tra tách/ghép gói TCP Byte-Stream!");
        }

        boolean allReceived = recvLatch.await(10, TimeUnit.SECONDS);
        boolean allAcked = ackLatch.await(10, TimeUnit.SECONDS);
        double totalBurstMs = (System.nanoTime() - burstStartNs) / 1_000_000.0;
        double throughputMsgsPerSec = (totalFrames * 1000.0) / totalBurstMs;

        System.out.printf("  -> Đã nhận đủ tại Peer B : %d/%d khung (Lỗi dính/hỏng gói: %d)%n",
                totalFrames - recvLatch.getCount(), totalFrames, duplicateOrCorruptCount.get());
        System.out.printf("  -> Đã nhận đủ TCP ACK    : %d/%d khung%n",
                totalFrames - ackLatch.getCount(), totalFrames);
        System.out.printf("  -> Tổng thời gian xử lý  : %.2f ms (Thông lượng: %.0f khung tin/giây)%n",
                totalBurstMs, throughputMsgsPerSec);
        printLatencyStats("Round-Trip Time (TCP Chat Frame + Application ACK)", totalFrames, ackRtts.size(), ackRtts);

        // -------------------------------------------------------------------------
        // BÀI TEST 4: KIỂM THỬ PHÂN MẢNH TCP (FRAGMENTATION) VỚI PAYLOAD LỚN > 40 KB (>
        // 28 TCP MSS)
        // -------------------------------------------------------------------------
        System.out.println(
                "\n[BENCHMARK 4] Kiểm thử Phân mảnh TCP (TCP Fragmentation) với 20 bản tin lớn (40 KB/tin)...");
        int largeMsgCount = 20;
        CountDownLatch largeLatch = new CountDownLatch(largeMsgCount);
        AtomicInteger intactLargeCount = new AtomicInteger(0);
        String largeText = "A".repeat(40_000); // ~40 KB > 27 lần MSS (1460 bytes)

        nodeB.chatManager.setUiEventNotifier(evt -> {
            if ("P2P_CHAT_RECEIVED".equals(evt.get("type"))) {
                String content = String.valueOf(evt.get("content"));
                if (content.length() == 40_000) {
                    intactLargeCount.incrementAndGet();
                }
                largeLatch.countDown();
            }
        });

        long largeStartNs = System.nanoTime();
        for (int i = 1; i <= largeMsgCount; i++) {
            nodeA.chatManager.sendChatMessage("large-msg-" + i, 4L, lanIp, 19102, largeText);
        }
        largeLatch.await(10, TimeUnit.SECONDS);
        double largeElapsedMs = (System.nanoTime() - largeStartNs) / 1_000_000.0;
        System.out.printf("  -> Nhận nguyên vẹn 100%% độ dài 40.000 bytes: %d/%d bản tin trong %.2f ms%n",
                intactLargeCount.get(), largeMsgCount, largeElapsedMs);

        // -------------------------------------------------------------------------
        // BÀI TEST 5: KIỂM TRA CHỐNG TRÙNG LẶP TIN NHẮN (IDEMPOTENCY / DEDUPLICATION)
        // -------------------------------------------------------------------------
        System.out.println(
                "\n[BENCHMARK 5] Kiểm tra khả năng lọc tin nhắn trùng lặp (Duplicate MessageId) khi mạng chập chờn...");
        AtomicInteger duplicateDeliveredToUi = new AtomicInteger(0);
        nodeB.chatManager.setUiEventNotifier(evt -> {
            if ("P2P_CHAT_RECEIVED".equals(evt.get("type")) && "dup-test-999".equals(evt.get("messageId"))) {
                duplicateDeliveredToUi.incrementAndGet();
            }
        });
        // Giả lập bên A gửi lại cùng 1 messageId "dup-test-999" 2 lần do rớt gói ACK
        nodeA.chatManager.sendChatMessage("dup-test-999", 4L, lanIp, 19102, "Tin nhắn gửi lại do mất ACK");
        nodeA.chatManager.sendChatMessage("dup-test-999", 4L, lanIp, 19102, "Tin nhắn gửi lại do mất ACK");
        Thread.sleep(300);
        System.out.printf("  -> Số lần hiển thị lên UI khi nhận 2 khung trùng messageId: %d lần %s%n",
                duplicateDeliveredToUi.get(),
                duplicateDeliveredToUi.get() > 1
                        ? "([PHÁT HIỆN HẠN CHẾ #2] Chưa có bộ lọc Deduplication theo messageId ở bên nhận!)"
                        : "(Đã lọc trùng chuẩn xác!)");

        nodeA.stop();
        nodeB.stop();
        System.exit(0);
    }

    private static void printLatencyStats(String title, int total, int success, List<Double> samples) {
        if (samples.isEmpty()) {
            System.out.printf("  [%s] Thành công: %d/%d (Không có mẫu đo)%n", title, success, total);
            return;
        }
        List<Double> sorted = new ArrayList<>(samples);
        Collections.sort(sorted);
        double min = sorted.get(0);
        double max = sorted.get(sorted.size() - 1);
        double sum = 0;
        for (double v : sorted)
            sum += v;
        double avg = sum / sorted.size();
        double p50 = sorted.get((int) (sorted.size() * 0.50));
        double p95 = sorted.get(Math.min(sorted.size() - 1, (int) (sorted.size() * 0.95)));
        double p99 = sorted.get(Math.min(sorted.size() - 1, (int) (sorted.size() * 0.99)));

        System.out.printf("  [%s]%n", title);
        System.out.printf("    + Tỷ lệ thành công : %d/%d (%.1f%%)%n", success, total, (success * 100.0 / total));
        System.out.printf(
                "    + Độ trễ (ms)      : Min=%.2f ms | Avg=%.2f ms | P50=%.2f ms | P95=%.2f ms | P99=%.2f ms | Max=%.2f ms%n",
                min, avg, p50, p95, p99, max);
    }
}
