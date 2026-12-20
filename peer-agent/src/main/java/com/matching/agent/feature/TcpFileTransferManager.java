package com.matching.agent.feature;

import com.matching.agent.config.AgentConfig;
import com.matching.agent.discovery.UdpDiscoveryPresenceManager;
import com.matching.agent.discovery.UdpDiscoveryPresenceManager.PeerEndpoint;
import com.matching.agent.feature.TcpFileProtocolCodec.ChunkPayload;
import com.matching.agent.feature.TcpFileProtocolCodec.FileFrame;
import com.matching.agent.util.SimpleJson;

import java.io.*;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/**
 * GĐ5 - QUẢN LÝ TRUYỀN FILE / ẢNH P2P TRỰC TIẾP BẰNG TCP (PORT 9301 / 9302)
 *
 * Tính năng tầng Transport & Ứng dụng đầy đủ:
 * 1. Chia khối (Chunking 32 KB/chunk) truyền qua cổng TCP File riêng biệt (chống Head-of-Line Blocking với Chat).
 * 2. Kiểm tra toàn vẹn 2 lớp:
 *    - Lớp 1 (Per-Chunk): CRC32 trên từng khối 32KB; sai CRC32 -> yêu cầu phát lại đúng khối đó.
 *    - Lớp 2 (End-to-End): SHA-256 toàn bộ file sau khi ghép xong trên đĩa.
 * 3. Hiển thị tiến độ thời gian thực: %, số Chunk, tốc độ truyền (KB/s), thời gian đã trôi qua.
 * 4. Điều khiển phiên truyền:
 *    - PAUSE (Tạm dừng): Dừng truyền, đóng TCP socket, giữ nguyên file tạm (.part) trên đĩa bên nhận.
 *    - RESUME (Tiếp tục): Mở TCP socket mới, thương lượng OP_RESUME_ACK để nhảy thẳng tới đúng chunk bị ngắt!
 *    - CANCEL (Hủy): Gửi khung OP_FILE_CANCEL xóa sạch file tạm (.part) và hủy phiên ở cả 2 bên.
 */
public class TcpFileTransferManager {

    public static final int CHUNK_SIZE = 32 * 1024; // 32 KB mỗi khối

    public enum TransferState {
        TRANSFERRING, PAUSED, CANCELLED, COMPLETED, FAILED
    }

    public static class OutgoingTransferSession {
        public final String transferId;
        public final Long targetUserId;
        public final String hintIp;
        public final int hintFilePort;
        public final String fileName;
        public final String mimeType;
        public final File sourceFile;
        public final long fileSize;
        public final int totalChunks;
        public final String fullSha256;
        public final int demoThrottleMs;

        public volatile TransferState state = TransferState.TRANSFERRING;
        public volatile int lastAckedChunk = -1;
        public volatile Socket activeSocket;

        public OutgoingTransferSession(
                String transferId, Long targetUserId, String hintIp, int hintFilePort,
                String fileName, String mimeType, File sourceFile, long fileSize,
                int totalChunks, String fullSha256, int demoThrottleMs
        ) {
            this.transferId = transferId;
            this.targetUserId = targetUserId;
            this.hintIp = hintIp;
            this.hintFilePort = hintFilePort;
            this.fileName = fileName;
            this.mimeType = mimeType;
            this.sourceFile = sourceFile;
            this.fileSize = fileSize;
            this.totalChunks = totalChunks;
            this.fullSha256 = fullSha256;
            this.demoThrottleMs = demoThrottleMs;
        }
    }

    private final AgentConfig config;
    private final UdpDiscoveryPresenceManager discoveryManager;
    private final ExecutorService filePool = Executors.newCachedThreadPool();

    private final Map<String, OutgoingTransferSession> outgoingSessions = new ConcurrentHashMap<>();
    private final Path baseTransferDir;

    private volatile boolean running = true;
    private ServerSocket fileServerSocket;
    private Consumer<Map<String, Object>> uiEventNotifier;
    private Consumer<String> eventLogger = System.out::println;

    public TcpFileTransferManager(AgentConfig config, UdpDiscoveryPresenceManager discoveryManager) {
        this.config = config;
        this.discoveryManager = discoveryManager;
        String safeAgentName = config.getAgentName().replaceAll("[^a-zA-Z0-9_-]", "_");
        this.baseTransferDir = Paths.get("transfers", safeAgentName);
    }

    public void setUiEventNotifier(Consumer<Map<String, Object>> uiEventNotifier) {
        this.uiEventNotifier = uiEventNotifier;
    }

    public void setEventLogger(Consumer<String> eventLogger) {
        this.eventLogger = eventLogger;
    }

    public void start() throws IOException {
        Files.createDirectories(baseTransferDir.resolve("outbox"));
        Files.createDirectories(baseTransferDir.resolve("incoming"));
        Files.createDirectories(baseTransferDir.resolve("received"));

        fileServerSocket = new ServerSocket();
        fileServerSocket.setReuseAddress(true);
        fileServerSocket.bind(new InetSocketAddress(config.getBindIp(), config.getTcpFilePort()));
        log("[GĐ5 TCP-File] P2P TCP File ServerSocket đang lắng nghe tại "
                + config.getBindIp() + ":" + config.getTcpFilePort()
                + " (Chunk=" + (CHUNK_SIZE / 1024) + "KB, CRC32 + SHA-256 + Pause/Resume/Cancel)");

        Thread acceptThread = new Thread(() -> {
            while (running && !fileServerSocket.isClosed()) {
                try {
                    Socket client = fileServerSocket.accept();
                    client.setTcpNoDelay(true);
                    filePool.submit(() -> handleIncomingFileConnection(client));
                } catch (IOException e) {
                    if (running) {
                        log("[GĐ5 TCP-File] Lỗi accept kết nối file: " + e.getMessage());
                    }
                }
            }
        }, "P2P-TCP-File-Acceptor-" + config.getTcpFilePort());
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    /**
     * Khởi tạo phiên gửi file mới từ React (Base64) -> lưu vào outbox trên đĩa để hỗ trợ Resume.
     */
    public String startFileTransferFromBase64(
            String requestedTransferId,
            Long targetUserId,
            String hintIp,
            int hintFilePort,
            String fileName,
            String mimeType,
            String base64Data,
            int demoThrottleMs
    ) {
        String transferId = (requestedTransferId != null && !requestedTransferId.isBlank())
                ? requestedTransferId
                : ("ft-" + System.currentTimeMillis() + "-" + (int) (Math.random() * 1000));

        filePool.submit(() -> {
            try {
                byte[] fileBytes = Base64.getDecoder().decode(base64Data);
                File outFile = baseTransferDir.resolve("outbox").resolve(transferId + "_" + sanitizeFileName(fileName)).toFile();
                Files.write(outFile.toPath(), fileBytes);

                startFileTransferFromDisk(
                        transferId, targetUserId, hintIp, hintFilePort,
                        fileName, mimeType != null && !mimeType.isBlank() ? mimeType : guessMimeType(fileName),
                        outFile, demoThrottleMs
                );
            } catch (Exception e) {
                log("[GĐ5 TCP-File] Lỗi giải mã dữ liệu file gửi đi: " + e.getMessage());
                emitTransferStatus(transferId, "OUTGOING", targetUserId, fileName, 0, 1, 0, 0, "FAILED", e.getMessage(), "");
            }
        });
        return transferId;
    }

    /**
     * Khởi tạo phiên gửi file trực tiếp từ file trên đĩa (dùng cho cả CLI/Test lẫn React).
     */
    public OutgoingTransferSession startFileTransferFromDisk(
            String transferId,
            Long targetUserId,
            String hintIp,
            int hintFilePort,
            String fileName,
            String mimeType,
            File sourceFile,
            int demoThrottleMs
    ) throws Exception {
        long fileSize = sourceFile.length();
        int totalChunks = Math.max(1, (int) Math.ceil((double) fileSize / CHUNK_SIZE));
        String fullSha256 = TcpFileProtocolCodec.computeFileSha256Hex(sourceFile);

        OutgoingTransferSession session = new OutgoingTransferSession(
                transferId, targetUserId, hintIp, hintFilePort,
                fileName, mimeType, sourceFile, fileSize, totalChunks, fullSha256, demoThrottleMs
        );
        outgoingSessions.put(transferId, session);
        filePool.submit(() -> executeOutgoingTransferLoop(session));
        return session;
    }

    /**
     * Tạm dừng phiên truyền đang chạy (giữ lại file tạm .part trên đĩa bên nhận để Resume).
     */
    public boolean pauseTransfer(String transferId) {
        OutgoingTransferSession session = outgoingSessions.get(transferId);
        if (session == null || session.state != TransferState.TRANSFERRING) return false;

        session.state = TransferState.PAUSED;
        log("[GĐ5 PAUSE] Đã tạm dừng phiên truyền " + transferId + " (" + session.fileName
                + ") tại Chunk #" + (session.lastAckedChunk + 1) + "/" + session.totalChunks);
        return true;
    }

    /**
     * Tiếp tục phiên truyền đã tạm dừng hoặc bị rớt mạng từ đúng Chunk bên nhận đã có!
     */
    public boolean resumeTransfer(String transferId) {
        OutgoingTransferSession session = outgoingSessions.get(transferId);
        if (session == null) return false;
        if (session.state == TransferState.COMPLETED || session.state == TransferState.CANCELLED) return false;
        if (session.state == TransferState.TRANSFERRING) return true;

        session.state = TransferState.TRANSFERRING;
        log("[GĐ5 RESUME] Mở kết nối TCP mới để tiếp tục phiên " + transferId + " (" + session.fileName + ")...");
        filePool.submit(() -> executeOutgoingTransferLoop(session));
        return true;
    }

    /**
     * Hủy hoàn toàn phiên truyền & gửi lệnh OP_FILE_CANCEL xóa file tạm (.part) ở bên nhận.
     */
    public boolean cancelTransfer(String transferId) {
        OutgoingTransferSession session = outgoingSessions.get(transferId);
        if (session == null) return false;

        boolean wasPaused = (session.state == TransferState.PAUSED || session.state == TransferState.FAILED);
        session.state = TransferState.CANCELLED;
        log("[GĐ5 CANCEL] Yêu cầu hủy phiên truyền " + transferId + " (" + session.fileName + ")");

        // Nếu đang ở trạng thái PAUSED (socket cũ đã đóng), mở 1 socket nhanh gửi OP_FILE_CANCEL để xóa file .part bên nhận
        if (wasPaused) {
            filePool.submit(() -> sendStandaloneCancelPacket(session));
        }
        return true;
    }

    private void sendStandaloneCancelPacket(OutgoingTransferSession session) {
        try {
            PeerEndpoint ep = discoveryManager.resolvePeerEndpoint(session.targetUserId, session.hintIp, 0, session.hintFilePort, 0);
            int port = ep.tcpFilePort() > 0 ? ep.tcpFilePort() : session.hintFilePort;
            try (Socket sock = new Socket()) {
                sock.connect(new InetSocketAddress(ep.lanIp(), port), 2000);
                DataOutputStream out = new DataOutputStream(new BufferedOutputStream(sock.getOutputStream()));
                Map<String, Object> cancelJson = new LinkedHashMap<>();
                cancelJson.put("transferId", session.transferId);
                cancelJson.put("fileName", session.fileName);
                cancelJson.put("reason", "USER_CANCELLED_WHILE_PAUSED");
                TcpFileProtocolCodec.writeJsonFrame(out, TcpFileProtocolCodec.OP_FILE_CANCEL, SimpleJson.toJson(cancelJson));
            }
        } catch (Exception ignored) {}
        emitTransferStatus(session.transferId, "OUTGOING", session.targetUserId, session.fileName,
                Math.max(0, session.lastAckedChunk + 1), session.totalChunks, session.fileSize, 0,
                "CANCELLED", "Đã hủy truyền file và xóa file tạm ở máy nhận", session.fullSha256);
    }

    /**
     * Vòng lặp truyền file phía Sender (hỗ trợ thương lượng RESUME_ACK, gửi từng chunk + CRC32, Pause/Cancel).
     */
    private void executeOutgoingTransferLoop(OutgoingTransferSession session) {
        PeerEndpoint ep = discoveryManager.resolvePeerEndpoint(session.targetUserId, session.hintIp, 0, session.hintFilePort, 0);
        String ip = ep.lanIp();
        int filePort = ep.tcpFilePort() > 0 ? ep.tcpFilePort() : session.hintFilePort;
        Long myUserId = config.getCurrentUserId() != null ? config.getCurrentUserId() : 0L;

        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(ip, filePort), 3000);
            socket.setTcpNoDelay(true);
            session.activeSocket = socket;

            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream(), 65536));
            DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream(), 65536));

            // 1. Gửi OP_FILE_INIT mang đầy đủ metadata + SHA-256 toàn file
            Map<String, Object> initMap = new LinkedHashMap<>();
            initMap.put("transferId", session.transferId);
            initMap.put("senderUserId", myUserId);
            initMap.put("fileName", session.fileName);
            initMap.put("mimeType", session.mimeType);
            initMap.put("fileSize", session.fileSize);
            initMap.put("chunkSize", CHUNK_SIZE);
            initMap.put("totalChunks", session.totalChunks);
            initMap.put("fullSha256", session.fullSha256);
            TcpFileProtocolCodec.writeJsonFrame(out, TcpFileProtocolCodec.OP_FILE_INIT, SimpleJson.toJson(initMap));

            // 2. Nhận OP_RESUME_ACK từ máy nhận để biết bắt đầu từ Chunk nào!
            FileFrame resumeFrame = TcpFileProtocolCodec.readFrame(in);
            if (resumeFrame.opcode() != TcpFileProtocolCodec.OP_RESUME_ACK) {
                throw new IOException("Phản hồi khởi tạo file không hợp lệ: opcode=" + resumeFrame.opcode());
            }
            Map<String, String> resumeInfo = SimpleJson.parseFlatJson(resumeFrame.payloadAsUtf8());
            int startChunk = Integer.parseInt(resumeInfo.getOrDefault("resumeFromChunk", "0"));

            if (startChunk > 0) {
                log("[GĐ5 RESUME-ACK] Máy nhận (" + ip + ":" + filePort + ") đã có sẵn " + startChunk
                        + "/" + session.totalChunks + " chunks -> Tiếp tục truyền từ Chunk #" + startChunk + "!");
            } else {
                log("[GĐ5 FILE-INIT] Bắt đầu truyền \"" + session.fileName + "\" (" + session.fileSize
                        + " bytes, " + session.totalChunks + " chunks) tới " + ip + ":" + filePort);
            }

            // 3. Đọc từng khối từ đĩa bằng RandomAccessFile từ vị trí startChunk * CHUNK_SIZE
            long startTimeNs = System.nanoTime();
            long bytesSentThisRun = 0;

            try (RandomAccessFile raf = new RandomAccessFile(session.sourceFile, "r")) {
                byte[] chunkBuf = new byte[CHUNK_SIZE];

                for (int chunkIdx = startChunk; chunkIdx < session.totalChunks; chunkIdx++) {
                    // Kiểm tra cờ điều khiển PAUSE hoặc CANCEL trước mỗi chunk
                    if (session.state == TransferState.PAUSED) {
                        int percent = (int) ((chunkIdx * 100.0) / session.totalChunks);
                        emitTransferStatus(session.transferId, "OUTGOING", session.targetUserId, session.fileName,
                                chunkIdx, session.totalChunks, session.fileSize, 0, "PAUSED",
                                "Đã tạm dừng tại " + percent + "% (Chunk " + chunkIdx + "/" + session.totalChunks + ") — Bấm Tiếp tục để truyền tiếp!",
                                session.fullSha256);
                        return;
                    }
                    if (session.state == TransferState.CANCELLED) {
                        Map<String, Object> cancelJson = new LinkedHashMap<>();
                        cancelJson.put("transferId", session.transferId);
                        cancelJson.put("fileName", session.fileName);
                        cancelJson.put("reason", "USER_CANCELLED");
                        TcpFileProtocolCodec.writeJsonFrame(out, TcpFileProtocolCodec.OP_FILE_CANCEL, SimpleJson.toJson(cancelJson));
                        emitTransferStatus(session.transferId, "OUTGOING", session.targetUserId, session.fileName,
                                chunkIdx, session.totalChunks, session.fileSize, 0, "CANCELLED",
                                "Đã hủy truyền file và yêu cầu máy nhận xóa file tạm", session.fullSha256);
                        return;
                    }

                    long offset = (long) chunkIdx * CHUNK_SIZE;
                    raf.seek(offset);
                    int toRead = (int) Math.min(CHUNK_SIZE, session.fileSize - offset);
                    raf.readFully(chunkBuf, 0, toRead);

                    // Gửi OP_FILE_CHUNK (tối đa 3 lần nếu bên nhận báo lỗi CRC32)
                    boolean chunkAccepted = false;
                    for (int retry = 0; retry < 3; retry++) {
                        TcpFileProtocolCodec.writeChunkFrame(out, session.transferId, chunkIdx, chunkBuf, toRead);
                        FileFrame ackFrame = TcpFileProtocolCodec.readFrame(in);
                        if (ackFrame.opcode() == TcpFileProtocolCodec.OP_CHUNK_ACK) {
                            Map<String, String> ackMap = SimpleJson.parseFlatJson(ackFrame.payloadAsUtf8());
                            if ("OK".equals(ackMap.get("status"))) {
                                chunkAccepted = true;
                                break;
                            } else {
                                log("[GĐ5 CRC32-RETRY] Chunk #" + chunkIdx + " sai CRC32 -> Phát lại lần " + (retry + 1));
                            }
                        } else if (ackFrame.opcode() == TcpFileProtocolCodec.OP_FILE_CANCEL) {
                            session.state = TransferState.CANCELLED;
                            emitTransferStatus(session.transferId, "OUTGOING", session.targetUserId, session.fileName,
                                    chunkIdx, session.totalChunks, session.fileSize, 0, "CANCELLED",
                                    "Máy nhận đã hủy phiên truyền file", session.fullSha256);
                            return;
                        }
                    }

                    if (!chunkAccepted) {
                        throw new IOException("Chunk #" + chunkIdx + " thất bại CRC32 sau 3 lần thử lại");
                    }

                    session.lastAckedChunk = chunkIdx;
                    bytesSentThisRun += toRead;

                    double elapsedSec = Math.max(0.001, (System.nanoTime() - startTimeNs) / 1_000_000_000.0);
                    double speedKBps = (bytesSentThisRun / 1024.0) / elapsedSec;

                    // Phát sự kiện tiến độ lên React UI (mỗi chunk khi bật demoThrottle hoặc mỗi 2 chunk / chunk cuối)
                    if (session.demoThrottleMs > 0 || chunkIdx == session.totalChunks - 1 || chunkIdx % 2 == 0) {
                        String note = startChunk > 0
                                ? ("Đang tiếp tục từ Chunk #" + startChunk + " (CRC32 OK)")
                                : "Đang truyền qua TCP Socket riêng (CRC32 OK)";
                        emitTransferStatus(session.transferId, "OUTGOING", session.targetUserId, session.fileName,
                                chunkIdx + 1, session.totalChunks, session.fileSize, speedKBps,
                                "TRANSFERRING", note, session.fullSha256);
                    }

                    if (session.demoThrottleMs > 0) {
                        Thread.sleep(session.demoThrottleMs);
                    }
                }
            }

            // 4. Đợi OP_FILE_VERIFY xác nhận SHA-256 toàn file từ máy nhận
            FileFrame verifyFrame = TcpFileProtocolCodec.readFrame(in);
            Map<String, String> verifyMap = SimpleJson.parseFlatJson(verifyFrame.payloadAsUtf8());
            String verifyStatus = verifyMap.getOrDefault("status", "UNKNOWN");
            double totalSec = Math.max(0.001, (System.nanoTime() - startTimeNs) / 1_000_000_000.0);
            double avgKBps = (bytesSentThisRun / 1024.0) / totalSec;

            if ("SHA256_VERIFIED_OK".equals(verifyStatus)) {
                session.state = TransferState.COMPLETED;
                log(String.format("[GĐ5 COMPLETE ->] Truyền xong \"%s\" (%d bytes, resumedFrom=%d) | SHA-256=%s... | Tốc độ=%.1f KB/s",
                        session.fileName, session.fileSize, startChunk,
                        session.fullSha256.substring(0, 12), avgKBps));
                emitTransferStatus(session.transferId, "OUTGOING", session.targetUserId, session.fileName,
                        session.totalChunks, session.totalChunks, session.fileSize, avgKBps, "COMPLETED",
                        String.format("Hoàn tất! Khớp 100%% SHA-256 (%.1f KB/s)", avgKBps), session.fullSha256);
            } else {
                session.state = TransferState.FAILED;
                emitTransferStatus(session.transferId, "OUTGOING", session.targetUserId, session.fileName,
                        session.totalChunks, session.totalChunks, session.fileSize, avgKBps, "FAILED",
                        "Lỗi toàn vẹn SHA-256 tại máy nhận!", session.fullSha256);
            }
        } catch (Exception e) {
            if (session.state == TransferState.PAUSED) {
                return;
            }
            if (session.state == TransferState.CANCELLED) {
                return;
            }
            session.state = TransferState.FAILED;
            log("[GĐ5 TCP-File Gián đoạn] Phiên " + session.transferId + " bị gián đoạn: " + e.getMessage()
                    + " (Có thể bấm Resume để truyền tiếp!)");
            emitTransferStatus(session.transferId, "OUTGOING", session.targetUserId, session.fileName,
                    Math.max(0, session.lastAckedChunk + 1), session.totalChunks, session.fileSize, 0, "PAUSED",
                    "Kết nối bị gián đoạn (" + e.getMessage() + ") — Bấm Tiếp tục (Resume) để nối lại!", session.fullSha256);
        } finally {
            session.activeSocket = null;
        }
    }

    /**
     * Xử lý luồng nhận file phía Receiver (kiểm tra file .part để Resume, xác thực CRC32 từng chunk + SHA-256 toàn file).
     */
    private void handleIncomingFileConnection(Socket socket) {
        String currentTransferId = null;
        File partFile = null;
        try (socket;
             DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream(), 65536));
             DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream(), 65536))) {

            FileFrame firstFrame = TcpFileProtocolCodec.readFrame(in);

            // Trường hợp bên gửi mở kết nối chỉ để hủy phiên đang PAUSED (OP_FILE_CANCEL)
            if (firstFrame.opcode() == TcpFileProtocolCodec.OP_FILE_CANCEL) {
                Map<String, String> cMap = SimpleJson.parseFlatJson(firstFrame.payloadAsUtf8());
                String tid = sanitizeTransferId(cMap.get("transferId"));
                String fname = sanitizeFileName(cMap.getOrDefault("fileName", "file"));
                deletePartFileQuietly(tid);
                log("[GĐ5 CANCEL <-] Nhận lệnh hủy phiên " + tid + " -> Đã xóa file tạm .part");
                emitTransferStatus(tid, "INCOMING", 0L, fname, 0, 1, 0, 0, "CANCELLED",
                        "Bên gửi đã hủy phiên truyền file", "");
                return;
            }

            if (firstFrame.opcode() != TcpFileProtocolCodec.OP_FILE_INIT) {
                return;
            }

            Map<String, String> init = SimpleJson.parseFlatJson(firstFrame.payloadAsUtf8());
            currentTransferId = sanitizeTransferId(init.get("transferId"));
            long senderUserId = Long.parseLong(init.getOrDefault("senderUserId", "0"));
            String fileName = sanitizeFileName(init.getOrDefault("fileName", "received.bin"));
            String mimeType = init.getOrDefault("mimeType", guessMimeType(fileName));
            long fileSize = Long.parseLong(init.getOrDefault("fileSize", "0"));
            int totalChunks = Integer.parseInt(init.getOrDefault("totalChunks", "1"));
            String expectedSha256 = init.getOrDefault("fullSha256", "");

            if (fileSize < 0 || fileSize > 50L * 1024 * 1024 || totalChunks < 1 || totalChunks > 2048) {
                log("[GĐ5 TCP-File] Từ chối tệp vượt giới hạn an toàn: fileSize=" + fileSize + ", totalChunks=" + totalChunks);
                return;
            }

            partFile = resolveSafeSubPath("incoming", currentTransferId + ".part").toFile();

            // Kiểm tra xem đã nhận dở trước đó chưa để tính chính xác vị trí Resume
            int resumeFromChunk = 0;
            if (partFile.exists()) {
                long existingLen = partFile.length();
                resumeFromChunk = (int) Math.min(totalChunks, existingLen / CHUNK_SIZE);
                long validBytes = (long) resumeFromChunk * CHUNK_SIZE;
                if (existingLen != validBytes) {
                    try (RandomAccessFile raf = new RandomAccessFile(partFile, "rw")) {
                        raf.setLength(validBytes);
                    }
                }
            }

            // Gửi OP_RESUME_ACK báo cho bên gửi nhảy thẳng đến resumeFromChunk
            Map<String, Object> resumeAck = new LinkedHashMap<>();
            resumeAck.put("transferId", currentTransferId);
            resumeAck.put("resumeFromChunk", resumeFromChunk);
            resumeAck.put("receivedBytes", (long) resumeFromChunk * CHUNK_SIZE);
            TcpFileProtocolCodec.writeJsonFrame(out, TcpFileProtocolCodec.OP_RESUME_ACK, SimpleJson.toJson(resumeAck));

            if (resumeFromChunk > 0) {
                log("[GĐ5 RESUME <-] Đã tìm thấy file tạm (" + resumeFromChunk + "/" + totalChunks
                        + " chunks) cho \"" + fileName + "\" -> Yêu cầu gửi tiếp từ Chunk #" + resumeFromChunk);
            }

            long startNs = System.nanoTime();
            long bytesRecvThisRun = 0;

            try (RandomAccessFile raf = new RandomAccessFile(partFile, "rw")) {
                for (int expectedIdx = resumeFromChunk; expectedIdx < totalChunks; expectedIdx++) {
                    FileFrame frame;
                    try {
                        frame = TcpFileProtocolCodec.readFrame(in);
                    } catch (EOFException eof) {
                        // Bên gửi bấm PAUSE hoặc rớt mạng -> giữ nguyên file .part trên đĩa để lần sau Resume!
                        log("[GĐ5 PAUSED <-] Kết nối truyền \"" + fileName + "\" tạm ngắt tại Chunk "
                                + expectedIdx + "/" + totalChunks + " (Đã lưu giữ file tạm .part để Resume)");
                        emitTransferStatus(currentTransferId, "INCOMING", senderUserId, fileName,
                                expectedIdx, totalChunks, fileSize, 0, "PAUSED",
                                "Tạm dừng tại Chunk " + expectedIdx + "/" + totalChunks + " (Giữ file .part chờ tiếp tục)",
                                expectedSha256);
                        return;
                    }

                    if (frame.opcode() == TcpFileProtocolCodec.OP_FILE_CANCEL) {
                        raf.close();
                        deletePartFileQuietly(currentTransferId);
                        log("[GĐ5 CANCEL <-] Bên gửi hủy phiên \"" + fileName + "\" -> Đã xóa sạch file tạm .part");
                        emitTransferStatus(currentTransferId, "INCOMING", senderUserId, fileName,
                                expectedIdx, totalChunks, fileSize, 0, "CANCELLED",
                                "Bên gửi đã hủy phiên truyền file", expectedSha256);
                        return;
                    }

                    if (frame.opcode() != TcpFileProtocolCodec.OP_FILE_CHUNK) {
                        continue;
                    }

                    ChunkPayload chunk = TcpFileProtocolCodec.decodeChunkPayload(frame.payload());
                    if (chunk.chunkIndex() < 0 || chunk.chunkIndex() >= totalChunks) {
                        throw new IOException("Chunk index ngoài phạm vi: " + chunk.chunkIndex());
                    }
                    long actualCrc = TcpFileProtocolCodec.computeCrc32(chunk.data(), 0, chunk.data().length);

                    if (actualCrc != chunk.crc32()) {
                        // Phát hiện hỏng bit ở khối này -> yêu cầu gửi lại đúng khối đó!
                        log("[GĐ5 CRC32-FAIL] Khối #" + chunk.chunkIndex() + " sai CRC32! Kỳ vọng="
                                + chunk.crc32() + ", Thực tế=" + actualCrc);
                        Map<String, Object> nack = new LinkedHashMap<>();
                        nack.put("chunkIndex", chunk.chunkIndex());
                        nack.put("status", "CRC_ERROR");
                        TcpFileProtocolCodec.writeJsonFrame(out, TcpFileProtocolCodec.OP_CHUNK_ACK, SimpleJson.toJson(nack));
                        expectedIdx--; // Đợi nhận lại chính chunk này
                        continue;
                    }

                    // Ghi khối đúng vị trí byte offset vào file .part
                    raf.seek((long) chunk.chunkIndex() * CHUNK_SIZE);
                    raf.write(chunk.data());
                    bytesRecvThisRun += chunk.data().length;

                    Map<String, Object> ack = new LinkedHashMap<>();
                    ack.put("chunkIndex", chunk.chunkIndex());
                    ack.put("status", "OK");
                    TcpFileProtocolCodec.writeJsonFrame(out, TcpFileProtocolCodec.OP_CHUNK_ACK, SimpleJson.toJson(ack));

                    double elapsedSec = Math.max(0.001, (System.nanoTime() - startNs) / 1_000_000_000.0);
                    double speedKBps = (bytesRecvThisRun / 1024.0) / elapsedSec;
                    if (expectedIdx == totalChunks - 1 || expectedIdx % 2 == 0) {
                        emitTransferStatus(currentTransferId, "INCOMING", senderUserId, fileName,
                                expectedIdx + 1, totalChunks, fileSize, speedKBps, "TRANSFERRING",
                                resumeFromChunk > 0
                                        ? ("Đang nhận tiếp từ Chunk #" + resumeFromChunk + " (CRC32 OK)")
                                        : "Đang nhận qua TCP Socket riêng (CRC32 OK)",
                                expectedSha256);
                    }
                }
            }

            // Đủ 100% chunks -> Kiểm tra toàn vẹn SHA-256 toàn file
            String actualSha256 = TcpFileProtocolCodec.computeFileSha256Hex(partFile);
            boolean shaOk = expectedSha256.equalsIgnoreCase(actualSha256);
            double totalSec = Math.max(0.001, (System.nanoTime() - startNs) / 1_000_000_000.0);
            double avgKBps = (bytesRecvThisRun / 1024.0) / totalSec;

            Map<String, Object> verifyReply = new LinkedHashMap<>();
            verifyReply.put("transferId", currentTransferId);
            verifyReply.put("status", shaOk ? "SHA256_VERIFIED_OK" : "SHA256_MISMATCH");
            verifyReply.put("actualSha256", actualSha256);
            TcpFileProtocolCodec.writeJsonFrame(out, TcpFileProtocolCodec.OP_FILE_VERIFY, SimpleJson.toJson(verifyReply));

            log(String.format("[GĐ5 VERIFY <-] Nhận xong \"%s\" (%d bytes, resumedFrom=%d) | SHA-256: %s | %.1f KB/s",
                    fileName, partFile.length(), resumeFromChunk, shaOk ? "KHỚP 100%" : "SAI CHECKSUM", avgKBps));

            if (shaOk) {
                Path finalPath = resolveSafeSubPath("received", currentTransferId + "_" + sanitizeFileName(fileName));
                Files.move(partFile.toPath(), finalPath, StandardCopyOption.REPLACE_EXISTING);

                Long myUserId = config.getCurrentUserId();
                if (myUserId != null && myUserId.equals(senderUserId)) {
                    return;
                }

                emitTransferStatus(currentTransferId, "INCOMING", senderUserId, fileName,
                        totalChunks, totalChunks, fileSize, avgKBps, "COMPLETED",
                        String.format("Hoàn tất! Đã xác thực SHA-256 (%.1f KB/s)", avgKBps), actualSha256);

                // Nếu file <= 12MB thì gửi DataURL lên giao diện React để xem ảnh trực tiếp hoặc tải xuống ngay
                String dataUrl = "";
                if (finalPath.toFile().length() <= 12 * 1024 * 1024) {
                    byte[] finalBytes = Files.readAllBytes(finalPath);
                    dataUrl = "data:" + mimeType + ";base64," + Base64.getEncoder().encodeToString(finalBytes);
                }

                Map<String, Object> receivedEvt = new LinkedHashMap<>();
                receivedEvt.put("type", "P2P_FILE_RECEIVED");
                receivedEvt.put("transferId", currentTransferId);
                receivedEvt.put("senderUserId", senderUserId);
                receivedEvt.put("fileName", fileName);
                receivedEvt.put("mimeType", mimeType);
                receivedEvt.put("fileSize", finalPath.toFile().length());
                receivedEvt.put("resumedFromChunk", resumeFromChunk);
                receivedEvt.put("sha256", actualSha256);
                receivedEvt.put("speedKBps", Math.round(avgKBps * 10.0) / 10.0);
                receivedEvt.put("savedPath", finalPath.toAbsolutePath().toString());
                receivedEvt.put("dataUrl", dataUrl);
                notifyUi(receivedEvt);
            } else {
                emitTransferStatus(currentTransferId, "INCOMING", senderUserId, fileName,
                        totalChunks, totalChunks, fileSize, avgKBps, "FAILED",
                        "Cảnh báo: Sai mã băm SHA-256 toàn file!", actualSha256);
            }
        } catch (Exception e) {
            if (running) {
                log("[GĐ5 TCP-File] Kết nối nhận file đóng đột ngột (" + currentTransferId + "): " + e.getMessage());
            }
        }
    }

    private void emitTransferStatus(
            String transferId, String direction, Long partnerUserId, String fileName,
            int chunkIndex, int totalChunks, long fileSize, double speedKBps,
            String status, String message, String sha256
    ) {
        int percent = totalChunks > 0 ? Math.min(100, (int) Math.round((chunkIndex * 100.0) / totalChunks)) : 0;
        Map<String, Object> evt = new LinkedHashMap<>();
        evt.put("type", "P2P_FILE_PROGRESS");
        evt.put("transferId", transferId);
        evt.put("direction", direction);
        evt.put("partnerUserId", partnerUserId);
        evt.put("fileName", fileName);
        evt.put("chunkIndex", chunkIndex);
        evt.put("totalChunks", totalChunks);
        evt.put("fileSize", fileSize);
        evt.put("percent", percent);
        evt.put("speedKBps", Math.round(speedKBps * 10.0) / 10.0);
        evt.put("status", status);
        evt.put("message", message);
        evt.put("sha256", sha256 != null && sha256.length() >= 16 ? sha256.substring(0, 16) + "..." : sha256);
        notifyUi(evt);
    }

    public File getPartFile(String transferId) {
        return resolveSafeSubPath("incoming", sanitizeTransferId(transferId) + ".part").toFile();
    }

    private void deletePartFileQuietly(String transferId) {
        if (transferId == null || transferId.isBlank()) return;
        try {
            Files.deleteIfExists(resolveSafeSubPath("incoming", sanitizeTransferId(transferId) + ".part"));
        } catch (Exception ignored) {}
    }

    public static String sanitizeTransferId(String raw) {
        if (raw == null || raw.isBlank()) {
            return "ft-" + System.currentTimeMillis();
        }
        String cleaned = raw.replaceAll("[^a-zA-Z0-9_-]", "");
        if (cleaned.length() > 80) {
            cleaned = cleaned.substring(0, 80);
        }
        return cleaned.isBlank() ? "ft-" + System.currentTimeMillis() : cleaned;
    }

    private Path resolveSafeSubPath(String subFolder, String fileName) {
        Path root = baseTransferDir.resolve(subFolder).toAbsolutePath().normalize();
        Path resolved = root.resolve(fileName).normalize();
        if (!resolved.startsWith(root)) {
            throw new SecurityException("Phát hiện đường dẫn vượt phạm vi thư mục truyền tệp!");
        }
        return resolved;
    }

    private String sanitizeFileName(String name) {
        return name == null ? "file.bin" : name.replaceAll("[^a-zA-Z0-9._-]", "_");
    }

    private String guessMimeType(String fileName) {
        String lower = fileName != null ? fileName.toLowerCase() : "";
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".gif")) return "image/gif";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".pdf")) return "application/pdf";
        if (lower.endsWith(".txt")) return "text/plain";
        return "application/octet-stream";
    }

    private void notifyUi(Map<String, Object> evt) {
        if (uiEventNotifier != null) uiEventNotifier.accept(evt);
    }

    private void log(String msg) {
        if (eventLogger != null) eventLogger.accept(msg);
    }

    public void stop() {
        running = false;
        filePool.shutdownNow();
        for (OutgoingTransferSession s : outgoingSessions.values()) {
            try {
                if (s.activeSocket != null) s.activeSocket.close();
            } catch (Exception ignored) {}
        }
        try {
            if (fileServerSocket != null) fileServerSocket.close();
        } catch (Exception ignored) {}
    }
}
