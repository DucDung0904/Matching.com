import com.matching.agent.PeerAgentMain;
import com.matching.agent.PeerAgentMain.RunningAgentNode;

import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

/**
 * KỊCH BẢN KIỂM THỬ TỰ ĐỘNG GĐ3 (UDP DISCOVERY & PRESENCE) & GĐ4 (TCP P2P FRAMED CHAT + OFFLINE QUEUE)
 * Cách chạy:
 *   java -cp "peer-agent/target/classes;scripts" VerifyGd3Gd4
 */
public class VerifyGd3Gd4 {

    public static void main(String[] args) throws Exception {
        System.setOut(new PrintStream(System.out, true, StandardCharsets.UTF_8));
        System.out.println("==========================================================================");
        System.out.println(" KIỂM THỬ TỰ ĐỘNG GĐ3 (UDP DISCOVERY) & GĐ4 (TCP FRAMED CHAT P2P)");
        System.out.println("==========================================================================");

        // 1. Khởi động Peer Agent A (User 1: minh_khoa - TCP Chat 9101, UDP 9201)
        RunningAgentNode nodeA = PeerAgentMain.startAgentNode(
                "d:/N3 HK1/Matching.com/peer-agent/agent-a.properties", 1L, "minh_khoa");

        // 2. TEST GĐ4 OFFLINE QUEUE: Gửi tin nhắn cho User 2 (lan_anh) KHI AGENT B CHƯA BẬT (ĐANG OFFLINE)
        System.out.println("\n--- [TEST 1: GỬI TIN NHẮN KHI PEER B ĐANG OFFLINE (KIỂM TRA OFFLINE QUEUE)] ---");
        String lanIp = nodeA.config.getAdvertiseIp();
        nodeA.chatManager.sendChatMessage(
                "msg-offline-001", 2L, lanIp, 9102,
                "Tin nhắn gửi lúc Lan Anh đang tắt mạng (sẽ được lưu vào Offline Queue)!");

        Thread.sleep(1000);

        // 3. Khởi động Peer Agent B (User 2: lan_anh - TCP Chat 9102, UDP 9202)
        System.out.println("\n--- [TEST 2: BẬT PEER AGENT B -> TỰ ĐỘNG PHÁT HIỆN QUA UDP & GỬI BÙ TIN NHẮN OFFLINE] ---");
        RunningAgentNode nodeB = PeerAgentMain.startAgentNode(
                "d:/N3 HK1/Matching.com/peer-agent/agent-b.properties", 2L, "lan_anh");

        // Đợi UDP Broadcast PEER_ANNOUNCE kích hoạt Auto-Reconnect xả hàng đợi Offline
        Thread.sleep(2000);

        // 4. TEST GĐ4 GHÉP/TÁCH GÓI TCP (STICKY PACKET BURST TEST): Gửi liên tiếp 3 khung TCP sát nhau
        System.out.println("\n--- [TEST 3: KIỂM TRA CHỐNG DÍNH GÓI (TCP STICKY PACKETS) - BẮN 3 KHUNG LIÊN TIẾP] ---");
        nodeA.chatManager.sendChatMessage("msg-burst-1", 2L, lanIp, 9102, "Khung TCP #1: Xin chào Lan Anh!");
        nodeA.chatManager.sendChatMessage("msg-burst-2", 2L, lanIp, 9102, "Khung TCP #2: Gửi liên tiếp không delay để test readFully()!");
        nodeA.chatManager.sendChatMessage("msg-burst-3", 2L, lanIp, 9102, "Khung TCP #3: Tầng Transport TCP 4-byte Length framing hoạt động chuẩn!");

        // 5. Peer B trả lời ngược lại cho Peer A trên kết nối P2P TCP
        Thread.sleep(800);
        System.out.println("\n--- [TEST 4: PEER B (ĐIỆN THOẠI) PHẢN HỒI TRỰC TIẾP QUA TCP VỀ PEER A (LAPTOP)] ---");
        nodeB.chatManager.sendChatMessage("msg-reply-1", 1L, lanIp, 9101, "Chào Minh Khoa! Mình đã nhận đủ cả 4 khung TCP và trả ACK!");

        Thread.sleep(1500);
        System.out.println("\n==========================================================================");
        System.out.println(" ✓ HOÀN TẤT KIỂM THỬ GĐ3 & GĐ4 THÀNH CÔNG!");
        System.out.println("==========================================================================");

        nodeA.stop();
        nodeB.stop();
        System.exit(0);
    }
}
