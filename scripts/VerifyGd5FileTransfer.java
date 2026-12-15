import com.matching.agent.PeerAgentMain;
import com.matching.agent.PeerAgentMain.RunningAgentNode;
import com.matching.agent.config.AgentConfig;
import com.matching.agent.feature.TcpFileProtocolCodec;
import com.matching.agent.feature.TcpFileTransferManager.OutgoingTransferSession;

import java.io.File;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.SecureRandom;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * KỊCH BẢN KIỂM THỬ TỰ ĐỘNG GĐ5 - TRUYỀN FILE / ẢNH P2P BẰNG TCP
 * Kiểm chứng 4 kịch bản thực tế:
 * 1. Truyền file 2 MB (64 chunks x 32 KB) ở tốc độ tối đa -> đo tốc độ MB/s & xác thực CRC32 + SHA-256 100%.
 * 2. PAUSE giữa chừng (~35%) -> đóng kết nối TCP -> RESUME mở kết nối TCP mới -> chứng minh nhảy thẳng từ chunk đã nhận (OP_RESUME_ACK) và vẫn khớp SHA-256 100%!
 * 3. CANCEL giữa chừng -> chứng minh bên nhận nhận OP_FILE_CANCEL và xóa sạch file tạm .part trên đĩa!
 * 4. Kiểm tra toàn vẹn tầng Chunk (CRC32 Detection): làm sai 1 bit dữ liệu -> CRC32 lập tức phát hiện!
 */
public class VerifyGd5FileTransfer {

    public static void main(String[] args) throws Exception {
        System.setOut(new PrintStream(System.out, true, StandardCharsets.UTF_8));
        System.out.println("==============================================================================");
        System.out.println(" KIỂM THỬ TỰ ĐỘNG GĐ5 - TRUYỀN FILE P2P BẰNG TCP (CHUNK + CRC32 + SHA-256 + RESUME)");
        System.out.println("==============================================================================");

        AgentConfig cfgA = AgentConfig.load("d:/N3 HK1/Matching.com/peer-agent/agent-a.properties", 3L, "thao_vy");
        cfgA.setAgentName("Gd5Test-SenderA");
        cfgA.setWsBridgePort(29001);
        cfgA.setTcpChatPort(29101);
        cfgA.setUdpPeerPort(29201);
        cfgA.setTcpFilePort(29301);

        AgentConfig cfgB = AgentConfig.load("d:/N3 HK1/Matching.com/peer-agent/agent-b.properties", 4L, "hoang_nam");
        cfgB.setAgentName("Gd5Test-ReceiverB");
        cfgB.setWsBridgePort(29002);
        cfgB.setTcpChatPort(29102);
        cfgB.setUdpPeerPort(29202);
        cfgB.setTcpFilePort(29302);

        RunningAgentNode sender = PeerAgentMain.startAgentNode(cfgA);
        RunningAgentNode receiver = PeerAgentMain.startAgentNode(cfgB);
        String lanIp = cfgA.getAdvertiseIp();

        // Tạo 1 file nhị phân ngẫu nhiên 2 MB (2,097,152 bytes = 64 chunks x 32KB)
        File testFile = File.createTempFile("matching_p2p_gd5_", ".bin");
        testFile.deleteOnExit();
        byte[] randomData = new byte[2 * 1024 * 1024];
        new SecureRandom().nextBytes(randomData);
        Files.write(testFile.toPath(), randomData);
        String expectedSha256 = TcpFileProtocolCodec.computeFileSha256Hex(testFile);
        System.out.println("[Setup] Đã tạo file mẫu 2.0 MB (64 chunks x 32 KB) | SHA-256 gốc: " + expectedSha256);

        // =========================================================================
        // TEST 1: TRUYỀN FILE 2 MB TỐC ĐỘ TỐI ĐA & KIỂM TRA SHA-256
        // =========================================================================
        System.out.println("\n--- [TEST 1: TRUYỀN FILE 2 MB (64 CHUNKS) TỐC ĐỘ TỐI ĐA + SHA-256] ---");
        CountDownLatch t1Done = new CountDownLatch(1);
        AtomicReference<Map<String, Object>> t1Received = new AtomicReference<>();

        receiver.fileManager.setUiEventNotifier(evt -> {
            if ("P2P_FILE_RECEIVED".equals(evt.get("type")) && "gd5-test-1".equals(evt.get("transferId"))) {
                t1Received.set(evt);
                t1Done.countDown();
            }
        });

        long t1Start = System.nanoTime();
        sender.fileManager.startFileTransferFromDisk(
                "gd5-test-1", 4L, lanIp, 29302, "sample_2mb.bin", "application/octet-stream", testFile, 0);

        boolean t1Ok = t1Done.await(15, TimeUnit.SECONDS);
        double t1Ms = (System.nanoTime() - t1Start) / 1_000_000.0;
        double t1MBps = (2.0 / (t1Ms / 1000.0));
        boolean t1ShaMatch = t1Received.get() != null && expectedSha256.equals(t1Received.get().get("sha256"));
        System.out.printf("  -> Kết quả TEST 1: %s | Thời gian: %.2f ms (Tốc độ thực: %.2f MB/s) | SHA-256 khớp: %s%n",
                t1Ok ? "THÀNH CÔNG" : "THẤT BẠI", t1Ms, t1MBps, t1ShaMatch);

        // =========================================================================
        // TEST 2: PAUSE GIỮA CHỪNG (~25%-45%) -> ĐÓNG SOCKET -> RESUME TỪ CHUNK ĐÃ NHẬN
        // =========================================================================
        System.out.println("\n--- [TEST 2: PAUSE GIỮA CHỪNG -> ĐÓNG TCP SOCKET -> RESUME TỪ ĐÚNG CHUNK OFFSET] ---");
        CountDownLatch t2Paused = new CountDownLatch(1);
        CountDownLatch t2ResumedDone = new CountDownLatch(1);
        AtomicInteger resumedChunkReported = new AtomicInteger(-1);
        AtomicReference<String> t2ActualSha = new AtomicReference<>("");

        sender.fileManager.setUiEventNotifier(evt -> {
            if ("P2P_FILE_PROGRESS".equals(evt.get("type")) && "gd5-test-2".equals(evt.get("transferId"))) {
                int pct = ((Number) evt.get("percent")).intValue();
                String status = String.valueOf(evt.get("status"));
                if ("TRANSFERRING".equals(status) && pct >= 30 && t2Paused.getCount() > 0) {
                    sender.fileManager.pauseTransfer("gd5-test-2");
                }
                if ("PAUSED".equals(status)) {
                    t2Paused.countDown();
                }
            }
        });

        receiver.fileManager.setUiEventNotifier(evt -> {
            if ("P2P_FILE_RECEIVED".equals(evt.get("type")) && "gd5-test-2".equals(evt.get("transferId"))) {
                resumedChunkReported.set(((Number) evt.get("resumedFromChunk")).intValue());
                t2ActualSha.set(String.valueOf(evt.get("sha256")));
                t2ResumedDone.countDown();
            }
        });

        // Bật throttle nhẹ 12ms/chunk để kịp Pause đúng khoảng 30%-45%
        OutgoingTransferSession s2 = sender.fileManager.startFileTransferFromDisk(
                "gd5-test-2", 4L, lanIp, 29302, "resume_photo_2mb.bin", "application/octet-stream", testFile, 12);

        boolean pausedOk = t2Paused.await(10, TimeUnit.SECONDS);
        File partFileAtPause = receiver.fileManager.getPartFile("gd5-test-2");
        System.out.printf("  -> Đã PAUSE thành công: %s | File tạm .part trên đĩa bên nhận: %d bytes (Chunk #%d/%d)%n",
                pausedOk, partFileAtPause.exists() ? partFileAtPause.length() : 0,
                s2.lastAckedChunk + 1, s2.totalChunks);

        // Chờ 500ms rồi bấm RESUME mở socket TCP mới
        Thread.sleep(500);
        sender.fileManager.resumeTransfer("gd5-test-2");
        boolean resumedOk = t2ResumedDone.await(15, TimeUnit.SECONDS);
        System.out.printf("  -> Đã RESUME hoàn tất: %s | Máy nhận xác nhận tiếp tục từ Chunk #%d (KHÔNG truyền lại từ 0!) | SHA-256 khớp: %s%n",
                resumedOk, resumedChunkReported.get(), expectedSha256.equals(t2ActualSha.get()));

        // =========================================================================
        // TEST 3: CANCEL GIỮA CHỪNG -> XÓA SẠCH FILE TẠM .part Ở MÁY NHẬN
        // =========================================================================
        System.out.println("\n--- [TEST 3: CANCEL GIỮA CHỪNG -> XÓA SẠCH FILE TẠM .part Ở MÁY NHẬN] ---");
        CountDownLatch t3CancelledAtReceiver = new CountDownLatch(1);
        sender.fileManager.setUiEventNotifier(evt -> {
            if ("P2P_FILE_PROGRESS".equals(evt.get("type")) && "gd5-test-3".equals(evt.get("transferId"))) {
                int pct = ((Number) evt.get("percent")).intValue();
                if ("TRANSFERRING".equals(evt.get("status")) && pct >= 20) {
                    sender.fileManager.cancelTransfer("gd5-test-3");
                }
            }
        });
        receiver.fileManager.setUiEventNotifier(evt -> {
            if ("P2P_FILE_PROGRESS".equals(evt.get("type"))
                    && "gd5-test-3".equals(evt.get("transferId"))
                    && "CANCELLED".equals(evt.get("status"))) {
                t3CancelledAtReceiver.countDown();
            }
        });

        sender.fileManager.startFileTransferFromDisk(
                "gd5-test-3", 4L, lanIp, 29302, "cancel_demo.bin", "application/octet-stream", testFile, 15);
        boolean cancelOk = t3CancelledAtReceiver.await(10, TimeUnit.SECONDS);
        boolean partDeleted = !receiver.fileManager.getPartFile("gd5-test-3").exists();
        System.out.printf("  -> Máy nhận nhận lệnh OP_FILE_CANCEL: %s | File tạm .part đã bị xóa sạch: %s%n",
                cancelOk, partDeleted);

        // =========================================================================
        // TEST 4: KIỂM CHỨNG PHÁT HIỆN HỎNG BIT BẰNG CRC32 TRÊN 1 CHUNK 32 KB
        // =========================================================================
        System.out.println("\n--- [TEST 4: KIỂM TRA PHÁT HIỆN LỖI BIT (BIT-FLIP) BẰNG CRC32 TRÊN 1 CHUNK] ---");
        byte[] sampleChunk = new byte[32768];
        System.arraycopy(randomData, 0, sampleChunk, 0, sampleChunk.length);
        long originalCrc = TcpFileProtocolCodec.computeCrc32(sampleChunk, 0, sampleChunk.length);
        sampleChunk[12345] ^= 0x01; // Đảo đúng 1 bit tại byte thứ 12.345
        long corruptedCrc = TcpFileProtocolCodec.computeCrc32(sampleChunk, 0, sampleChunk.length);
        System.out.printf("  -> CRC32 gốc: 0x%08X | CRC32 sau khi đảo 1 bit: 0x%08X -> Phát hiện lỗi: %s%n",
                originalCrc, corruptedCrc, (originalCrc != corruptedCrc) ? "PHÁT HIỆN CHÍNH XÁC 100%" : "KHÔNG PHÁT HIỆN");

        System.out.println("\n==============================================================================");
        if (t1Ok && t1ShaMatch && pausedOk && resumedOk && resumedChunkReported.get() > 0
                && expectedSha256.equals(t2ActualSha.get()) && cancelOk && partDeleted && originalCrc != corruptedCrc) {
            System.out.println(" ✓ TẤT CẢ 4 BÀI KIỂM THỬ GĐ5 ĐỀU ĐẠT 100% YÊU CẦU!");
        } else {
            System.out.println(" ✗ CÓ BÀI TEST CHƯA ĐẠT, VUI LÒNG KIỂM TRA LẠI LOG!");
        }
        System.out.println("==============================================================================");

        sender.stop();
        receiver.stop();
        System.exit(0);
    }
}
