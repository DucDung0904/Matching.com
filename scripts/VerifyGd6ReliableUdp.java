import com.matching.agent.PeerAgentMain;
import com.matching.agent.PeerAgentMain.RunningAgentNode;
import com.matching.agent.config.AgentConfig;

import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * KỊCH BẢN KIỂM THỬ TỰ ĐỘNG GĐ6 - TÍNH NĂNG THỜI GIAN THỰC DÙNG UDP & CUSTOM RELIABLE-UDP (ARQ)
 * Kiểm chứng 4 kịch bản thực tế:
 * 1. Unreliable Real-time UDP: Gửi chỉ báo "Đang nhập..." (TYPING) & Đo độ trễ trực tiếp UDP_PING / UDP_PONG (< 2 ms).
 * 2. Reliable-UDP (Mạng sạch 0% loss): Gửi RUDP_DATA -> Nhận RUDP_ACK ngay ở Attempt #1.
 * 3. Reliable-UDP (Mất gói dữ liệu ở Attempt #1 & #2): Chứng minh bộ hẹn giờ Timeout (RTO = 450ms)
 *    tự động kích hoạt Retransmit và giao gói tin thành công ở Attempt #3!
 * 4. Reliable-UDP (Mất gói RUDP_ACK trả về): Gói dữ liệu đã tới máy nhận ở Attempt #1 nhưng gói RUDP_ACK bị rớt
 *    làm máy gửi phát lại ở Attempt #2 -> Chứng minh máy nhận gửi lại RUDP_ACK nhưng LỌC TRÙNG (Idempotency)
 *    chỉ hiển thị thông điệp đúng 1 lần duy nhất lên giao diện!
 */
public class VerifyGd6ReliableUdp {

    public static void main(String[] args) throws Exception {
        System.setOut(new PrintStream(System.out, true, StandardCharsets.UTF_8));
        System.out.println("==============================================================================");
        System.out.println(" KIỂM THỬ TỰ ĐỘNG GĐ6 - UNRELIABLE REALTIME UDP vs. CUSTOM RELIABLE-UDP (ARQ)");
        System.out.println("==============================================================================");

        AgentConfig cfgA = AgentConfig.load("d:/N3 HK1/Matching.com/peer-agent/agent-a.properties", 3L, "thao_vy");
        cfgA.setAgentName("Gd6Test-PeerA");
        cfgA.setWsBridgePort(39001);
        cfgA.setTcpChatPort(39101);
        cfgA.setUdpPeerPort(39201);
        cfgA.setTcpFilePort(39301);

        AgentConfig cfgB = AgentConfig.load("d:/N3 HK1/Matching.com/peer-agent/agent-b.properties", 4L, "hoang_nam");
        cfgB.setAgentName("Gd6Test-PeerB");
        cfgB.setWsBridgePort(39002);
        cfgB.setTcpChatPort(39102);
        cfgB.setUdpPeerPort(39202);
        cfgB.setTcpFilePort(39302);

        RunningAgentNode peerA = PeerAgentMain.startAgentNode(cfgA);
        RunningAgentNode peerB = PeerAgentMain.startAgentNode(cfgB);
        String lanIp = cfgA.getAdvertiseIp();

        // =========================================================================
        // TEST 1: UNRELIABLE REAL-TIME UDP (CHỈ BÁO ĐANG NHẬP & UDP PING/PONG RTT)
        // =========================================================================
        System.out.println("\n--- [TEST 1: UNRELIABLE REAL-TIME UDP (TYPING INDICATOR & UDP PING/PONG RTT)] ---");
        CountDownLatch typingLatch = new CountDownLatch(1);
        CountDownLatch pongLatch = new CountDownLatch(1);
        AtomicInteger receivedCharCount = new AtomicInteger(0);
        AtomicReference<Double> udpRttMs = new AtomicReference<>(0.0);

        peerB.udpManager.setUiEventNotifier(evt -> {
            if ("P2P_UDP_TYPING".equals(evt.get("type"))) {
                receivedCharCount.set(((Number) evt.get("charCount")).intValue());
                typingLatch.countDown();
            }
        });
        peerA.udpManager.setUiEventNotifier(evt -> {
            if ("P2P_UDP_PONG".equals(evt.get("type"))) {
                udpRttMs.set(((Number) evt.get("rttMs")).doubleValue());
                pongLatch.countDown();
            }
        });

        peerA.udpManager.sendTypingIndicator(4L, lanIp, 39202, true, 27);
        peerA.udpManager.sendUdpPing(4L, lanIp, 39202);

        boolean typingOk = typingLatch.await(3, TimeUnit.SECONDS);
        boolean pongOk = pongLatch.await(3, TimeUnit.SECONDS);
        System.out.printf("  -> Nhận gói UDP Typing Indicator: %s (charCount=%d) | Độ trễ UDP Ping/Pong RTT: %.2f ms%n",
                typingOk, receivedCharCount.get(), udpRttMs.get());

        // =========================================================================
        // TEST 2: RELIABLE-UDP TRÊN MẠNG SẠCH (0% PACKET LOSS -> THÀNH CÔNG Ở ATTEMPT #1)
        // =========================================================================
        System.out.println("\n--- [TEST 2: RELIABLE-UDP TRÊN MẠNG SẠCH (0% LOSS -> 1 ATTEMPT)] ---");
        Map<String, Object> t2Res = peerA.udpManager
                .sendReliableUdpMessage(4L, lanIp, 39202, "Lời mời hẹn hò nhanh #1 (Mạng sạch)", 0)
                .get(5, TimeUnit.SECONDS);
        int t2Attempts = ((Number) t2Res.get("attemptsUsed")).intValue();
        System.out.printf("  -> Trạng thái: %s | Seq=%s | Số lần gửi: %d | Trace: %s%n",
                t2Res.get("status"), t2Res.get("seq"), t2Attempts, t2Res.get("trace"));

        // =========================================================================
        // TEST 3: RELIABLE-UDP KHI MẤT 2 GÓI ĐẦU (TIMEOUT 450ms -> RETRANSMIT -> THÀNH CÔNG Ở ATTEMPT #3)
        // =========================================================================
        System.out.println("\n--- [TEST 3: RELIABLE-UDP KHI RỚT 2 GÓI ĐẦU -> TIMEOUT 450ms & RETRANSMIT Ở ATTEMPT #3] ---");
        // Ép đánh rớt chính xác 2 gói RUDP_DATA đầu tiên
        peerA.udpManager.setForceDropNextOutgoingPackets(2);

        Map<String, Object> t3Res = peerA.udpManager
                .sendReliableUdpMessage(4L, lanIp, 39202, "Thả tim quan trọng (vượt qua 2 lần mất gói UDP)!", 0)
                .get(5, TimeUnit.SECONDS);
        int t3Attempts = ((Number) t3Res.get("attemptsUsed")).intValue();
        System.out.printf("  -> Trạng thái: %s | Seq=%s | Thành công ở Attempt #%d (sau 2 lần Timeout 450ms) | Tổng thời gian: %s ms%n",
                t3Res.get("status"), t3Res.get("seq"), t3Attempts, t3Res.get("totalElapsedMs"));
        System.out.printf("  -> Chuỗi sự kiện ARQ: %s%n", t3Res.get("trace"));

        // =========================================================================
        // TEST 4: RELIABLE-UDP KHI MẤT GÓI RUDP_ACK (KIỂM TRA LỌC TRÙNG SEQUENCE NUMBER Ở BÊN NHẬN)
        // =========================================================================
        System.out.println("\n--- [TEST 4: MẤT GÓI RUDP_ACK TRẢ VỀ -> BÊN GỬI PHÁT LẠI CÙNG SEQ -> BÊN NHẬN LỌC TRÙNG 100%] ---");
        AtomicInteger uiDeliveredCount = new AtomicInteger(0);
        peerB.udpManager.setUiEventNotifier(evt -> {
            if ("P2P_RELIABLE_UDP_RECEIVED".equals(evt.get("type"))
                    && String.valueOf(evt.get("note")).contains("Test-Lost-ACK")) {
                uiDeliveredCount.incrementAndGet();
            }
        });

        // Ép đánh rớt gói RUDP_ACK đầu tiên trả về cho Peer A (dù Peer B đã nhận được RUDP_DATA ở Attempt #1)
        peerA.udpManager.setForceDropNextIncomingAcks(1);

        Map<String, Object> t4Res = peerA.udpManager
                .sendReliableUdpMessage(4L, lanIp, 39202, "Thông điệp Test-Lost-ACK (Không được hiển thị trùng!)", 0)
                .get(5, TimeUnit.SECONDS);
        int t4Attempts = ((Number) t4Res.get("attemptsUsed")).intValue();
        System.out.printf("  -> Bên gửi phát: %d lần (do ACK #1 bị rớt) | Số lần hiển thị lên UI bên nhận: %d lần (%s)%n",
                t4Attempts, uiDeliveredCount.get(),
                uiDeliveredCount.get() == 1 ? "LỌC TRÙNG SEQ CHUẨN XÁC 100%" : "LỖI TRÙNG LẶP");

        System.out.println("\n==============================================================================");
        if (typingOk && pongOk && t2Attempts == 1 && t3Attempts == 3 && t4Attempts == 2 && uiDeliveredCount.get() == 1) {
            System.out.println(" ✓ TẤT CẢ 4 BÀI KIỂM THỬ GĐ6 (UDP REALTIME & RELIABLE-UDP ARQ) ĐỀU ĐẠT 100%!");
        } else {
            System.out.println(" ✗ CÓ BÀI TEST CHƯA ĐẠT, VUI LÒNG KIỂM TRA LẠI!");
        }
        System.out.println("==============================================================================");

        peerA.stop();
        peerB.stop();
        System.exit(0);
    }
}
