package com.matching.agent.feature;

import com.matching.agent.config.AgentConfig;
import com.matching.agent.discovery.UdpDiscoveryPresenceManager;
import com.matching.agent.discovery.UdpDiscoveryPresenceManager.PeerEndpoint;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.zip.CRC32;

/**
 * GĐ6 - TÍNH NĂNG THỜI GIAN THỰC DÙNG UDP & TỰ CÀI LỚP TIN CẬY TRÊN UDP (RELIABLE-UDP ARQ)
 *
 * Làm rõ sự khác biệt giữa 2 mô hình trên cùng cổng UDP Peer (9201 / 9202):
 *
 * 1. UNRELIABLE REAL-TIME UDP (Fire-and-Forget, 0 Handshake, 0 Retransmit):
 *    - Chỉ báo "Đang nhập..." (TYPING|senderUserId|isTyping|charCount): Cần độ trễ cực thấp (< 1ms),
 *      chấp nhận mất gói vì vài trăm ms sau khi gõ phím tiếp theo sẽ có trạng thái mới thay thế.
 *    - Đo độ trễ trực tiếp giữa 2 Peer (UDP_PING / UDP_PONG).
 *
 * 2. CUSTOM RELIABLE-UDP (Stop-and-Wait ARQ tự cài đặt trên nền UDP để chứng minh hiểu cơ chế TCP):
 *    - Khung dữ liệu : RUDP_DATA|<seq>|<attempt>|<senderUserId>|<crc32Hex>|<note>
 *    - Khung xác nhận: RUDP_ACK|<seq>|<receiverUserId>|<status>
 *    - 5 cơ chế tin cậy được cài đặt:
 *      (a) Sequence Number (seq tăng dần nguyên tử từ 1001)
 *      (b) CRC32 Payload Checksum (phát hiện hỏng bit trên gói UDP)
 *      (c) Positive Acknowledgment (RUDP_ACK|<seq>)
 *      (d) Retransmission Timeout (RTO = 450ms) & Retransmit tối đa 4 lần (Attempt #1..#4)
 *      (e) Receiver Duplicate Sequence Filtering (Idempotency khi mất gói ACK làm bên gửi phát lại cùng seq)
 *    - Tích hợp sẵn Bộ giả lập mất gói (simulatedLossRatePercent) để minh họa trực quan Timeout & Retransmit!
 */
public class UdpRealtimeAndReliableManager {

    public static final int RTO_TIMEOUT_MS = 450;
    public static final int MAX_ATTEMPTS = 4;

    private final AgentConfig config;
    private final UdpDiscoveryPresenceManager discoveryManager;
    private final AtomicInteger sequenceGenerator = new AtomicInteger(1000);
    private final ConcurrentMap<Integer, CompletableFuture<String>> pendingAcks = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, Long> pendingPingsNs = new ConcurrentHashMap<>();
    private final ExecutorService rudpExecutor = Executors.newCachedThreadPool();

    // Bộ lọc chống trùng lặp Sequence Number ở phía nhận (khi gói RUDP_ACK bị rớt làm bên gửi retransmit)
    private final Set<String> receivedRudSeqKeys = Collections.synchronizedSet(
            Collections.newSetFromMap(new LinkedHashMap<String, Boolean>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
                    return size() > 1000;
                }
            })
    );

    // Tỷ lệ giả lập mất gói UDP (0 - 100%) phục vụ Demo trực quan cơ chế Timeout & Retransmit
    private volatile int simulatedLossRatePercent = 0;
    // Cho phép ép rớt chính xác N lần thử đầu tiên trong bài kiểm thử tự động (Deterministic Test Drop)
    private final AtomicInteger forceDropNextOutgoingPackets = new AtomicInteger(0);
    private final AtomicInteger forceDropNextIncomingAcks = new AtomicInteger(0);

    private volatile boolean running = true;
    private DatagramSocket peerUdpSocket;
    private Consumer<Map<String, Object>> uiEventNotifier;
    private Consumer<String> eventLogger = System.out::println;

    public UdpRealtimeAndReliableManager(AgentConfig config, UdpDiscoveryPresenceManager discoveryManager) {
        this.config = config;
        this.discoveryManager = discoveryManager;
    }

    public void setUiEventNotifier(Consumer<Map<String, Object>> uiEventNotifier) {
        this.uiEventNotifier = uiEventNotifier;
    }

    public void setEventLogger(Consumer<String> eventLogger) {
        this.eventLogger = eventLogger;
    }

    public void setSimulatedLossRatePercent(int percent) {
        this.simulatedLossRatePercent = Math.max(0, Math.min(95, percent));
        log("[GĐ6 UDP-Loss-Simulator] Đã đặt tỷ lệ giả lập rớt gói UDP = " + this.simulatedLossRatePercent + "%");
    }

    public int getSimulatedLossRatePercent() {
        return simulatedLossRatePercent;
    }

    public void setForceDropNextOutgoingPackets(int count) {
        this.forceDropNextOutgoingPackets.set(count);
    }

    public void setForceDropNextIncomingAcks(int count) {
        this.forceDropNextIncomingAcks.set(count);
    }

    public void start() throws Exception {
        peerUdpSocket = new DatagramSocket(null);
        peerUdpSocket.setReuseAddress(true);
        peerUdpSocket.setBroadcast(true);
        peerUdpSocket.bind(new InetSocketAddress(config.getBindIp(), config.getUdpPeerPort()));

        log("[GĐ3/GĐ6 UDP-Peer] P2P UDP Socket đang lắng nghe tại "
                + config.getBindIp() + ":" + config.getUdpPeerPort());

        Thread recvThread = new Thread(() -> {
            byte[] buf = new byte[4096];
            while (running && !peerUdpSocket.isClosed()) {
                try {
                    DatagramPacket packet = new DatagramPacket(buf, buf.length);
                    peerUdpSocket.receive(packet);

                    String raw = new String(packet.getData(), 0, packet.getLength(), StandardCharsets.UTF_8).trim();
                    String senderIp = packet.getAddress().getHostAddress();
                    int senderPort = packet.getPort();

                    if (raw.startsWith("PEER_ANNOUNCE|") || raw.startsWith("PEER_ANNOUNCE_ACK|")) {
                        // GĐ3: Khám phá Peer trực tiếp trong mạng LAN qua UDP Broadcast + Phản hồi Unicast tức thì
                        discoveryManager.onPeerAnnounceReceived(raw, senderIp, peerUdpSocket);

                    } else if (raw.startsWith("TYPING|")) {
                        // GĐ6 (Unreliable UDP): Chỉ báo đang nhập (TYPING|senderUserId|isTyping|charCount[|targetUserId])
                        String[] parts = raw.split("\\|");
                        if (parts.length >= 3) {
                            Long senderUserId = Long.parseLong(parts[1]);
                            boolean isTyping = Boolean.parseBoolean(parts[2]);
                            int charCount = parts.length >= 4 ? Integer.parseInt(parts[3]) : 0;
                            Long targetUserId = parts.length >= 5 ? Long.parseLong(parts[4]) : 0L;
                            Long myId = config.getCurrentUserId();

                            // Chặn tuyệt đối trường hợp tự nhận lại gói typing của chính mình hoặc gửi nhầm user
                            if (myId != null && senderUserId.equals(myId)) {
                                continue;
                            }
                            if (targetUserId > 0 && myId != null && !targetUserId.equals(myId)) {
                                continue;
                            }

                            Map<String, Object> evt = new LinkedHashMap<>();
                            evt.put("type", "P2P_UDP_TYPING");
                            evt.put("senderUserId", senderUserId);
                            evt.put("targetUserId", targetUserId);
                            evt.put("typing", isTyping);
                            evt.put("charCount", charCount);
                            evt.put("senderIp", senderIp);
                            notifyUi(evt);
                        }

                    } else if (raw.startsWith("UDP_PING|")) {
                        // GĐ6: Nhận gói đo độ trễ UDP_PING|pingId|senderUserId -> Phản hồi ngay UDP_PONG|pingId
                        String[] parts = raw.split("\\|");
                        if (parts.length >= 2) {
                            String pong = "UDP_PONG|" + parts[1] + "|" + (config.getCurrentUserId() != null ? config.getCurrentUserId() : 0);
                            byte[] pongBytes = pong.getBytes(StandardCharsets.UTF_8);
                            peerUdpSocket.send(new DatagramPacket(pongBytes, pongBytes.length, packet.getAddress(), senderPort));
                        }

                    } else if (raw.startsWith("UDP_PONG|")) {
                        String[] parts = raw.split("\\|");
                        if (parts.length >= 2) {
                            String pingId = parts[1];
                            Long t0 = pendingPingsNs.remove(pingId);
                            if (t0 != null) {
                                double rttMs = Math.round(((System.nanoTime() - t0) / 1_000_000.0) * 100.0) / 100.0;
                                log(String.format("[GĐ6 UDP-PingPong] RTT UDP trực tiếp từ %s:%d = %.2f ms", senderIp, senderPort, rttMs));
                                Map<String, Object> evt = new LinkedHashMap<>();
                                evt.put("type", "P2P_UDP_PONG");
                                evt.put("pingId", pingId);
                                evt.put("rttMs", rttMs);
                                evt.put("remoteEndpoint", senderIp + ":" + senderPort);
                                notifyUi(evt);
                            }
                        }

                    } else if (raw.startsWith("RUDP_DATA|")) {
                        // GĐ6 (Reliable-UDP): RUDP_DATA|<seq>|<attempt>|<senderUserId>|<crc32Hex>|<note>
                        handleIncomingReliableUdpData(raw, packet.getAddress(), senderPort);

                    } else if (raw.startsWith("RUDP_ACK|")) {
                        // GĐ6 (Reliable-UDP ACK): RUDP_ACK|<seq>|<receiverUserId>|<status>
                        if (forceDropNextIncomingAcks.getAndDecrement() > 0) {
                            log("[GĐ6 SIMULATED-ACK-LOSS] Giả lập đánh rớt gói phản hồi " + raw + " để kiểm tra Idempotency!");
                            continue;
                        }
                        String[] parts = raw.split("\\|");
                        if (parts.length >= 2) {
                            int ackSeq = Integer.parseInt(parts[1]);
                            CompletableFuture<String> future = pendingAcks.remove(ackSeq);
                            if (future != null) {
                                future.complete(raw);
                            }
                        }
                    }
                } catch (Exception e) {
                    if (running) {
                        log("[UDP-Peer] Lỗi nhận gói UDP: " + e.getMessage());
                    }
                }
            }
        }, "P2P-UDP-Peer-Listener-" + config.getUdpPeerPort());
        recvThread.setDaemon(true);
        recvThread.start();
    }

    private void handleIncomingReliableUdpData(String raw, InetAddress senderAddr, int senderPort) throws Exception {
        String[] parts = raw.split("\\|", 6);
        if (parts.length < 6) return;

        int seq = Integer.parseInt(parts[1]);
        int attempt = Integer.parseInt(parts[2]);
        Long senderUserId = Long.parseLong(parts[3]);
        String expectedCrcHex = parts[4];
        String note = parts[5];

        // 1. Kiểm tra toàn vẹn CRC32 của payload
        String actualCrcHex = computeCrc32Hex(note);
        if (!expectedCrcHex.equalsIgnoreCase(actualCrcHex)) {
            log("[GĐ6 Reliable-UDP CRC-FAIL] Gói Seq=" + seq + " bị lỗi bit (Kỳ vọng CRC="
                    + expectedCrcHex + ", Thực tế=" + actualCrcHex + ") -> Bỏ qua không gửi ACK để bên gửi Retransmit!");
            return;
        }

        // 2. Luôn gửi trả RUDP_ACK|<seq> về cho bên gửi (kể cả khi đây là gói phát lại do lần trước mất ACK)
        Long myId = config.getCurrentUserId() != null ? config.getCurrentUserId() : 0L;
        String ack = String.format("RUDP_ACK|%d|%d|OK", seq, myId);
        byte[] ackBytes = ack.getBytes(StandardCharsets.UTF_8);
        DatagramPacket ackPkt = new DatagramPacket(ackBytes, ackBytes.length, senderAddr, senderPort);
        peerUdpSocket.send(ackPkt);

        // 3. Kiểm tra chống trùng lặp Sequence Number (Idempotency Deduplication)
        String dedupKey = senderUserId + ":" + seq;
        if (!receivedRudSeqKeys.add(dedupKey)) {
            log("[GĐ6 Reliable-UDP DEDUP <-] Nhận gói phát lại Seq=" + seq + " (Attempt #" + attempt
                    + ") từ userId=" + senderUserId + " -> Đã gửi lại RUDP_ACK|" + seq + " và lọc trùng không đẩy lại lên UI!");
            return;
        }

        if (myId > 0 && senderUserId.equals(myId)) {
            return;
        }

        log("[GĐ6 Reliable-UDP <-] Nhận thành công RUDP_DATA Seq=" + seq + " (Attempt #" + attempt
                + ", CRC32=" + actualCrcHex + ") từ " + senderAddr.getHostAddress() + ":" + senderPort
                + " -> Đã phản hồi RUDP_ACK|" + seq);

        Map<String, Object> evt = new LinkedHashMap<>();
        evt.put("type", "P2P_RELIABLE_UDP_RECEIVED");
        evt.put("seq", seq);
        evt.put("attempt", attempt);
        evt.put("crc32", actualCrcHex);
        evt.put("senderUserId", senderUserId);
        evt.put("senderIp", senderAddr.getHostAddress());
        evt.put("note", note);
        notifyUi(evt);
    }

    private boolean isSelfUdpTarget(String targetIp, int targetUdpPort) {
        if (targetUdpPort != config.getUdpPeerPort()) return false;
        return Objects.equals(targetIp, config.getAdvertiseIp())
                || "127.0.0.1".equals(targetIp)
                || "localhost".equalsIgnoreCase(targetIp);
    }

    /**
     * GĐ6 (Unreliable UDP): Gửi chỉ báo "Đang nhập..." bằng UDP thuần (Fire-and-forget, không cần ACK).
     */
    public void sendTypingIndicator(Long targetUserId, String hintIp, int hintUdpPort, boolean isTyping, int charCount) {
        try {
            Long myId = config.getCurrentUserId() != null ? config.getCurrentUserId() : 0L;
            if (targetUserId == null || targetUserId <= 0 || targetUserId.equals(myId)) return;

            PeerEndpoint ep = discoveryManager.resolvePeerEndpoint(targetUserId, hintIp, 0, 0, hintUdpPort);
            String ip = ep.lanIp();
            int udpPort = ep.udpPeerPort() > 0 ? ep.udpPeerPort() : hintUdpPort;
            if (udpPort <= 0 || isSelfUdpTarget(ip, udpPort)) return;

            String msg = "TYPING|" + myId + "|" + isTyping + "|" + charCount + "|" + targetUserId;
            byte[] data = msg.getBytes(StandardCharsets.UTF_8);
            DatagramPacket pkt = new DatagramPacket(data, data.length, InetAddress.getByName(ip), udpPort);
            peerUdpSocket.send(pkt);
        } catch (Exception ignored) {}
    }

    public void sendTypingIndicator(Long targetUserId, String hintIp, int hintUdpPort, boolean isTyping) {
        sendTypingIndicator(targetUserId, hintIp, hintUdpPort, isTyping, 0);
    }

    /**
     * GĐ6 (Unreliable UDP Ping/Pong): Đo độ trễ RTT trực tiếp giữa 2 Peer qua UDP Datagram.
     */
    public void sendUdpPing(Long targetUserId, String hintIp, int hintUdpPort) {
        try {
            PeerEndpoint ep = discoveryManager.resolvePeerEndpoint(targetUserId, hintIp, 0, 0, hintUdpPort);
            String ip = ep.lanIp();
            int udpPort = ep.udpPeerPort() > 0 ? ep.udpPeerPort() : hintUdpPort;
            Long myId = config.getCurrentUserId() != null ? config.getCurrentUserId() : 0L;
            if (udpPort <= 0 || isSelfUdpTarget(ip, udpPort)) return;

            String pingId = "ping-" + System.currentTimeMillis();
            pendingPingsNs.put(pingId, System.nanoTime());

            String msg = "UDP_PING|" + pingId + "|" + myId;
            byte[] data = msg.getBytes(StandardCharsets.UTF_8);
            DatagramPacket pkt = new DatagramPacket(data, data.length, InetAddress.getByName(ip), udpPort);
            peerUdpSocket.send(pkt);
        } catch (Exception ignored) {}
    }

    /**
     * GĐ6 (Custom Reliable-UDP ARQ):
     * Gửi thông điệp quan trọng trên UDP có Sequence Number + CRC32 + Chờ RUDP_ACK + Timeout 450ms + Retransmit tối đa 4 lần.
     */
    public CompletableFuture<Map<String, Object>> sendReliableUdpMessage(
            Long targetUserId, String hintIp, int hintUdpPort, String note, Integer customLossRatePercent
    ) {
        CompletableFuture<Map<String, Object>> resultFuture = new CompletableFuture<>();
        int effectiveLossRate = customLossRatePercent != null ? customLossRatePercent : this.simulatedLossRatePercent;

        rudpExecutor.submit(() -> {
            PeerEndpoint ep = discoveryManager.resolvePeerEndpoint(targetUserId, hintIp, 0, 0, hintUdpPort);
            String ip = ep.lanIp();
            int udpPort = ep.udpPeerPort() > 0 ? ep.udpPeerPort() : hintUdpPort;
            Long myId = config.getCurrentUserId() != null ? config.getCurrentUserId() : 0L;
            if (udpPort <= 0 || isSelfUdpTarget(ip, udpPort)) {
                Map<String, Object> failEvt = new LinkedHashMap<>();
                failEvt.put("type", "P2P_RELIABLE_UDP_FAILED");
                failEvt.put("targetUserId", targetUserId);
                failEvt.put("status", "PEER_OFFLINE_OR_SELF");
                resultFuture.complete(failEvt);
                return;
            }

            int seq = sequenceGenerator.incrementAndGet();
            String crcHex = computeCrc32Hex(note);
            List<String> arqTrace = new ArrayList<>();
            long totalStartNs = System.nanoTime();

            for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
                String payload = String.format("RUDP_DATA|%d|%d|%d|%s|%s", seq, attempt, myId, crcHex, note);
                byte[] data = payload.getBytes(StandardCharsets.UTF_8);

                CompletableFuture<String> ackFuture = new CompletableFuture<>();
                pendingAcks.put(seq, ackFuture);

                try {
                    long attemptStartNs = System.nanoTime();

                    // Kiểm tra xem có rơi vào kịch bản giả lập mất gói không
                    boolean forceDrop = forceDropNextOutgoingPackets.getAndDecrement() > 0;
                    boolean randomDrop = (effectiveLossRate > 0)
                            && (attempt < MAX_ATTEMPTS) // Đảm bảo lần thử cuối cùng không bị random drop để demo luôn thành công
                            && (ThreadLocalRandom.current().nextInt(100) < effectiveLossRate);

                    if (forceDrop || randomDrop) {
                        String dropReason = forceDrop ? "Deterministic Test Loss" : ("Simulated " + effectiveLossRate + "% Loss");
                        log(String.format("[GĐ6 Reliable-UDP ->] Seq=%d (Attempt #%d/%d) -> [GIẢ LẬP MẤT GÓI UDP TRÊN MẠNG - %s]",
                                seq, attempt, MAX_ATTEMPTS, dropReason));
                        arqTrace.add(String.format("Attempt #%d: MẤT GÓI (%s)", attempt, dropReason));
                    } else {
                        DatagramPacket pkt = new DatagramPacket(data, data.length, InetAddress.getByName(ip), udpPort);
                        peerUdpSocket.send(pkt);
                        log(String.format("[GĐ6 Reliable-UDP ->] Đã gửi RUDP_DATA Seq=%d (Attempt #%d/%d, CRC32=%s) tới %s:%d",
                                seq, attempt, MAX_ATTEMPTS, crcHex, ip, udpPort));
                    }

                    // Chờ RUDP_ACK|<seq> trong thời gian RTO_TIMEOUT_MS (450ms)
                    String ackRaw = ackFuture.get(RTO_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                    if (ackRaw != null) {
                        double attemptRttMs = Math.round(((System.nanoTime() - attemptStartNs) / 1_000_000.0) * 100.0) / 100.0;
                        double totalElapsedMs = Math.round(((System.nanoTime() - totalStartNs) / 1_000_000.0) * 100.0) / 100.0;
                        arqTrace.add(String.format("Attempt #%d: NHẬN RUDP_ACK|%d (RTT=%.2f ms)", attempt, seq, attemptRttMs));

                        String traceSummary = String.join(" -> ", arqTrace);
                        log(String.format("[GĐ6 Reliable-UDP ACK ✓] Hoàn tất Seq=%d ở Attempt #%d/%d (RTT=%.2f ms, Tổng=%.2f ms) | %s",
                                seq, attempt, MAX_ATTEMPTS, attemptRttMs, totalElapsedMs, traceSummary));

                        Map<String, Object> ackEvt = new LinkedHashMap<>();
                        ackEvt.put("type", "P2P_RELIABLE_UDP_ACK");
                        ackEvt.put("seq", seq);
                        ackEvt.put("targetUserId", targetUserId);
                        ackEvt.put("attemptsUsed", attempt);
                        ackEvt.put("rttMs", attemptRttMs);
                        ackEvt.put("totalElapsedMs", totalElapsedMs);
                        ackEvt.put("crc32", crcHex);
                        ackEvt.put("trace", traceSummary);
                        ackEvt.put("status", "DELIVERED_RELIABLE_UDP");
                        notifyUi(ackEvt);
                        resultFuture.complete(ackEvt);
                        return;
                    }
                } catch (TimeoutException te) {
                    log(String.format("[GĐ6 Reliable-UDP TIMEOUT ⏱️] Quá %dms chưa nhận RUDP_ACK cho Seq=%d (Attempt #%d) -> Kích hoạt Retransmit!",
                            RTO_TIMEOUT_MS, seq, attempt));
                    arqTrace.add(String.format("Timeout %dms -> Retransmit", RTO_TIMEOUT_MS));

                    Map<String, Object> retryEvt = new LinkedHashMap<>();
                    retryEvt.put("type", "P2P_RELIABLE_UDP_RETRY");
                    retryEvt.put("seq", seq);
                    retryEvt.put("targetUserId", targetUserId);
                    retryEvt.put("attempt", attempt);
                    retryEvt.put("timeoutMs", RTO_TIMEOUT_MS);
                    notifyUi(retryEvt);
                } catch (Exception e) {
                    log("[GĐ6 Reliable-UDP Lỗi] " + e.getMessage());
                } finally {
                    pendingAcks.remove(seq);
                }
            }

            String failTrace = String.join(" -> ", arqTrace);
            log("[GĐ6 Reliable-UDP FAILED ✗] Đã hết " + MAX_ATTEMPTS + " lần thử cho Seq=" + seq + " nhưng không nhận được RUDP_ACK!");
            Map<String, Object> failEvt = new LinkedHashMap<>();
            failEvt.put("type", "P2P_RELIABLE_UDP_FAILED");
            failEvt.put("seq", seq);
            failEvt.put("targetUserId", targetUserId);
            failEvt.put("attemptsUsed", MAX_ATTEMPTS);
            failEvt.put("trace", failTrace);
            failEvt.put("status", "FAILED_AFTER_MAX_RETRIES");
            notifyUi(failEvt);
            resultFuture.complete(failEvt);
        });

        return resultFuture;
    }

    public CompletableFuture<Map<String, Object>> sendReliableUdpMessage(Long targetUserId, String hintIp, int hintUdpPort, String note) {
        return sendReliableUdpMessage(targetUserId, hintIp, hintUdpPort, note, null);
    }

    public static String computeCrc32Hex(String text) {
        CRC32 crc = new CRC32();
        byte[] bytes = (text != null ? text : "").getBytes(StandardCharsets.UTF_8);
        crc.update(bytes, 0, bytes.length);
        return String.format("%08X", crc.getValue());
    }

    private void notifyUi(Map<String, Object> evt) {
        if (uiEventNotifier != null) uiEventNotifier.accept(evt);
    }

    private void log(String msg) {
        if (eventLogger != null) eventLogger.accept(msg);
    }

    public void stop() {
        running = false;
        rudpExecutor.shutdownNow();
        if (peerUdpSocket != null && !peerUdpSocket.isClosed()) {
            peerUdpSocket.close();
        }
    }
}
