package com.matching.server.matching.connect;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.matching.server.config.MatchingProperties;
import com.matching.server.dto.LiveConnectDtos.*;
import com.matching.server.dto.MatchDto;
import com.matching.server.dto.PeerNodeDto;
import com.matching.server.dto.SwipeDtos;
import com.matching.server.entity.ConnectSession;
import com.matching.server.entity.Impression;
import com.matching.server.event.SimulationInteractionEvents.LiveConnectQueueJoinedEvent;
import com.matching.server.event.SimulationInteractionEvents.LiveConnectQueueLeftEvent;
import com.matching.server.event.SimulationInteractionEvents.LiveConnectSessionStateEvent;
import com.matching.server.event.UserLifecycleEvents.UserAccountDeletedEvent;
import com.matching.server.event.UserLifecycleEvents.UserBlockedEvent;
import com.matching.server.matching.connect.GraphPairMatcher.WeightedCandidateEdge;
import com.matching.server.matching.filter.HardFilterContext;
import com.matching.server.matching.filter.HardFilterService;
import com.matching.server.matching.model.CompatibilityScoreResult;
import com.matching.server.matching.model.MatchReasonDto;
import com.matching.server.matching.model.UserMatchingSnapshot;
import com.matching.server.matching.scoring.FeatureExtractor;
import com.matching.server.matching.scoring.ScoringService;
import com.matching.server.matching.service.MatchingSnapshotLoader;
import com.matching.server.matching.service.MatchingSnapshotLoader.LoadedPopulationBundle;
import com.matching.server.repository.ConnectSessionRepository;
import com.matching.server.repository.ImpressionRepository;
import com.matching.server.service.MatchingAppService;
import com.matching.server.service.PeerRegistryService;
import com.matching.server.service.ProfileExtendedService;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * Động cơ Chế độ Kết nối Trực tiếp (Live Connect Engine - Đặc tả Mục D & Mục E):
 *
 * 1. MẪU ACTOR 1 LUỒNG DUY NHẤT (Single-Threaded Actor via BlockingQueue):
 *    - Mọi thao tác thay đổi hàng đợi (joinQueue, leaveQueue), phản hồi đề xuất (accept, decline),
 *      kết thúc phiên (endSession), xử lý mất heartbeat (onPeerDisconnected) và chu kỳ ghép (tick)
 *      đều được đẩy vào một BlockingQueue duy nhất và thực thi tuần tự bởi 1 luồng "LiveConnect-Actor-Thread".
 *    - Đảm bảo bất biến: Không bao giờ có 2 luồng cùng sửa hàng đợi; số lần một người bị ghép vào 2 phiên cùng lúc = 0 tuyệt đối!
 *
 * 2. MÁY TRẠNG THÁI PHIÊN:
 *    - QUEUED -> PROPOSED (10s) -> CONNECTED -> ENDED.
 *    - Nhánh phụ: Khi PROPOSED bị đối phương từ chối, hết hạn 10s hoặc đối phương rớt mạng,
 *      người còn lại quay về QUEUED và GIỮ NGUYÊN thời gian chờ đã tích lũy (accumulatedWaitMillis).
 *
 * 3. NGƯỠNG ĐỘNG & TRỌNG SỐ CHỐNG BỎ ĐÓI:
 *    - θ(a,b) = max(θ_min, θ_0 - γ * chờ_trung_bình(a,b))
 *    - Nếu S(a,b) >= θ(a,b): trọng_số(a,b) = S(a,b) + β * (chờ_a + chờ_b) / chờ_tối_đa
 *    - Không bao giờ nới lỏng bộ lọc cứng 2 chiều và điều kiện an toàn.
 */
@Service
public class LiveConnectEngine {

    private static final Logger log = LoggerFactory.getLogger(LiveConnectEngine.class);

    private static class QueueWaitEntry {
        final Long userId;
        final long firstEnteredEpochMs;
        long accumulatedBeforeCurrentRunMs;
        long currentRunStartedEpochMs;
        boolean pausedInProposal;
        final Set<Long> declinedPartnerIdsThisWait = new HashSet<>();

        QueueWaitEntry(Long userId, long nowMs) {
            this.userId = userId;
            this.firstEnteredEpochMs = nowMs;
            this.accumulatedBeforeCurrentRunMs = 0L;
            this.currentRunStartedEpochMs = nowMs;
            this.pausedInProposal = false;
        }

        long totalWaitMillis(long nowMs) {
            if (pausedInProposal) {
                return Math.max(0L, accumulatedBeforeCurrentRunMs);
            }
            return Math.max(0L, accumulatedBeforeCurrentRunMs + Math.max(0L, nowMs - currentRunStartedEpochMs));
        }

        double totalWaitSeconds(long nowMs) {
            return totalWaitMillis(nowMs) / 1000.0;
        }

        void pauseForProposal(long nowMs) {
            if (!pausedInProposal) {
                accumulatedBeforeCurrentRunMs += Math.max(0L, nowMs - currentRunStartedEpochMs);
                pausedInProposal = true;
            }
        }

        void resumeAfterProposalCancelled(long nowMs) {
            this.currentRunStartedEpochMs = nowMs;
            this.pausedInProposal = false;
        }
    }

    private static class ActiveSessionRuntime {
        final ConnectSession entity;
        final UserMatchingSnapshot user1Snapshot;
        final UserMatchingSnapshot user2Snapshot;
        final List<MatchReasonDto> commonReasons;
        final long proposedEpochMs;
        long connectedEpochMs;
        int maxReportedMessagesExchanged;
        boolean metricsRecordedOnClose;
        Long impression1Id;
        Long impression2Id;
        boolean mutualMatchCreated;
        MatchDto createdMatchForUser1;
        MatchDto createdMatchForUser2;

        ActiveSessionRuntime(
                ConnectSession entity,
                UserMatchingSnapshot user1Snapshot,
                UserMatchingSnapshot user2Snapshot,
                List<MatchReasonDto> commonReasons,
                long proposedEpochMs
        ) {
            this.entity = entity;
            this.user1Snapshot = user1Snapshot;
            this.user2Snapshot = user2Snapshot;
            this.commonReasons = commonReasons;
            this.proposedEpochMs = proposedEpochMs;
        }
    }

    private record ActorTask<T>(Supplier<T> action, CompletableFuture<T> future) implements Runnable {
        @Override
        public void run() {
            try {
                T result = action.get();
                future.complete(result);
            } catch (Throwable t) {
                future.completeExceptionally(t);
            }
        }
    }

    private final MatchingSnapshotLoader snapshotLoader;
    private final HardFilterService hardFilterService;
    private final ScoringService scoringService;
    private final GraphPairMatcher graphPairMatcher;
    private final ConnectSessionRepository connectSessionRepository;
    private final ImpressionRepository impressionRepository;
    private final PeerRegistryService peerRegistryService;
    private final ProfileExtendedService profileExtendedService;
    private final MatchingAppService matchingAppService;
    private final SimpMessagingTemplate messagingTemplate;
    private final MatchingProperties properties;
    private final ObjectMapper objectMapper;
    private final ApplicationEventPublisher eventPublisher;

    // Hàng đợi lệnh của Actor 1 luồng duy nhất
    private final BlockingQueue<Runnable> actorMailbox = new LinkedBlockingQueue<>();
    private Thread actorThread;
    private ScheduledExecutorService tickTriggerExecutor;
    private volatile boolean running = true;

    // Trạng thái chỉ được đọc/ghi bởi duy nhất luồng Actor (Single-Threaded Actor State)
    private final Map<Long, QueueWaitEntry> activeQueue = new LinkedHashMap<>();
    private final Map<Long, QueueWaitEntry> pausedWaitEntriesInProposal = new HashMap<>();
    private final Map<Long, ActiveSessionRuntime> activeSessionsById = new HashMap<>();
    private final Map<Long, Long> activeSessionIdByUser = new HashMap<>();
    private final Map<Long, ActiveSessionRuntime> lastRecentlyEndedSessionByUser = new HashMap<>();
    private final Set<Long> timedOutUsers = new HashSet<>();
    private final Set<Long> notifyWhenAvailableUsers = new HashSet<>();

    // Khử trùng lặp lệnh (Idempotency) & Giới hạn tần suất (Rate Limiting chống spam/bot)
    private final Map<String, ConnectStatusResponse> idempotencyCache = new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, ConnectStatusResponse> eldest) {
            return size() > 1000;
        }
    };
    private final Map<Long, Deque<Long>> actionTimestampsByUser = new HashMap<>();
    private final AtomicLong eventSequence = new AtomicLong(10000L);
    private long lastMatchingTickEpochMs = 0L;
    private long lastNotifyOptInCheckMs = 0L;

    // Bộ chỉ số đo lường thời gian thực của Chế độ kết nối (Connect Metrics)
    private final List<Double> recordedWaitSeconds = new CopyOnWriteArrayList<>();
    private final List<Double> recordedNotificationLatenciesMs = new CopyOnWriteArrayList<>();
    private final AtomicInteger totalProposalsCreated = new AtomicInteger(0);
    private final AtomicInteger totalProposalsAcceptedByBoth = new AtomicInteger(0);
    private final AtomicInteger totalProposalsDeclinedOrExpired = new AtomicInteger(0);
    private final AtomicInteger totalCompletedConnectedSessions = new AtomicInteger(0);
    private final AtomicInteger totalConversationsGeNMessages = new AtomicInteger(0);
    private final AtomicInteger totalGhostedSessions = new AtomicInteger(0);
    private final AtomicInteger totalSessionsEndedEarlyOrReported = new AtomicInteger(0);
    private final AtomicInteger totalSessionsMutualFriend = new AtomicInteger(0);
    private final AtomicInteger doubleMatchViolationCount = new AtomicInteger(0);

    // Cho phép kiểm thử bỏ qua kiểm tra online UDP của PeerRegistry trong Unit Test độc lập
    private volatile boolean bypassPeerRegistryOnlineCheckForTest = false;

    public LiveConnectEngine(
            MatchingSnapshotLoader snapshotLoader,
            HardFilterService hardFilterService,
            ScoringService scoringService,
            GraphPairMatcher graphPairMatcher,
            ConnectSessionRepository connectSessionRepository,
            ImpressionRepository impressionRepository,
            PeerRegistryService peerRegistryService,
            ProfileExtendedService profileExtendedService,
            MatchingAppService matchingAppService,
            SimpMessagingTemplate messagingTemplate,
            MatchingProperties properties,
            ObjectMapper objectMapper
    ) {
        this(snapshotLoader, hardFilterService, scoringService, graphPairMatcher,
                connectSessionRepository, impressionRepository, peerRegistryService,
                profileExtendedService, matchingAppService, messagingTemplate,
                properties, objectMapper, null);
    }

    @Autowired
    public LiveConnectEngine(
            MatchingSnapshotLoader snapshotLoader,
            HardFilterService hardFilterService,
            ScoringService scoringService,
            GraphPairMatcher graphPairMatcher,
            ConnectSessionRepository connectSessionRepository,
            ImpressionRepository impressionRepository,
            PeerRegistryService peerRegistryService,
            ProfileExtendedService profileExtendedService,
            MatchingAppService matchingAppService,
            SimpMessagingTemplate messagingTemplate,
            MatchingProperties properties,
            ObjectMapper objectMapper,
            ApplicationEventPublisher eventPublisher
    ) {
        this.snapshotLoader = snapshotLoader;
        this.hardFilterService = hardFilterService;
        this.scoringService = scoringService;
        this.graphPairMatcher = graphPairMatcher;
        this.connectSessionRepository = connectSessionRepository;
        this.impressionRepository = impressionRepository;
        this.peerRegistryService = peerRegistryService;
        this.profileExtendedService = profileExtendedService;
        this.matchingAppService = matchingAppService;
        this.messagingTemplate = messagingTemplate;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.eventPublisher = eventPublisher;
    }

    @PostConstruct
    public void startActorLoop() {
        cleanupOrphanActiveSessionsInDatabaseOnBoot();
        this.peerRegistryService.setOnPeerOfflineListener(this::onUserHeartbeatLost);

        actorThread = new Thread(() -> {
            while (running) {
                try {
                    Runnable task = actorMailbox.take();
                    task.run();
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (Throwable t) {
                    log.error("[LiveConnectActor] Lỗi khi thực thi lệnh trong Actor: {}", t.getMessage(), t);
                }
            }
        }, "LiveConnect-SingleActor-Thread");
        actorThread.setDaemon(true);
        actorThread.start();

        long tickMs = Math.max(250L, properties.getConnect().getTickIntervalMs());
        tickTriggerExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "LiveConnect-TickScheduler");
            t.setDaemon(true);
            return t;
        });
        tickTriggerExecutor.scheduleAtFixedRate(
                () -> submitToActor(this::executeActorMatchingTick),
                tickMs,
                tickMs,
                TimeUnit.MILLISECONDS
        );
        log.info("[LiveConnectActor] Đã khởi động Actor 1 luồng ghép trực tiếp (Chu kỳ tick={} ms, θ0={}, θ_min={}, γ={}/s, β={})",
                tickMs,
                properties.getConnect().getTheta0(),
                properties.getConnect().getThetaMin(),
                properties.getConnect().getGammaPerSecond(),
                properties.getConnect().getBetaStarvation());
    }

    /**
     * Khi Server khởi động lại sau sự cố, tự động giải phóng các phiên PROPOSED/CONNECTED bị treo từ phiên chạy trước.
     */
    private void cleanupOrphanActiveSessionsInDatabaseOnBoot() {
        try {
            List<ConnectSession> orphans = connectSessionRepository.findAllActiveSessions();
            if (!orphans.isEmpty()) {
                LocalDateTime now = LocalDateTime.now();
                for (ConnectSession cs : orphans) {
                    cs.setStatus("CANCELLED");
                    cs.setEndReason("SERVER_RESTART_RECOVERY");
                    cs.setEndedAt(now);
                    cs.clearActiveGuards();
                    connectSessionRepository.save(cs);
                }
                log.info("[LiveConnectActor] Tự phục hồi sau khởi động lại: đã dọn {} phiên treo cũ.", orphans.size());
            }
        } catch (Exception e) {
            log.warn("[LiveConnectActor] Bỏ qua bước dọn phiên cũ khi khởi động: {}", e.getMessage());
        }
    }

    private <T> CompletableFuture<T> submitToActor(Supplier<T> supplier) {
        CompletableFuture<T> future = new CompletableFuture<>();
        actorMailbox.offer(new ActorTask<>(supplier, future));
        return future;
    }

    private <T> T executeOnActorSync(Supplier<T> supplier) {
        if (Thread.currentThread() == actorThread) {
            return supplier.get();
        }
        try {
            return submitToActor(supplier).get(8, TimeUnit.SECONDS);
        } catch (ExecutionException ee) {
            Throwable cause = ee.getCause();
            if (cause instanceof RuntimeException re) throw re;
            throw new IllegalStateException(cause != null ? cause.getMessage() : "Lỗi xử lý trong Actor");
        } catch (Exception e) {
            throw new IllegalStateException("Hết thời gian chờ phản hồi từ LiveConnectActor: " + e.getMessage());
        }
    }

    // =========================================================================
    // CÁC LỆNH PUBLIC GỌI TỪ CONTROLLER & PEER REGISTRY (ĐẨY VÀO ACTOR QUEUE)
    // =========================================================================

    public ConnectStatusResponse getCurrentStatus(Long userId) {
        return executeOnActorSync(() -> buildStatusResponseInternal(userId, System.currentTimeMillis(), null));
    }

    public ConnectStatusResponse joinQueue(Long userId, String idempotencyKey) {
        return executeOnActorSync(() -> handleJoinQueueInternal(userId, idempotencyKey));
    }

    public ConnectStatusResponse leaveQueue(Long userId) {
        return executeOnActorSync(() -> handleLeaveQueueInternal(userId));
    }

    public ConnectStatusResponse acceptProposal(Long userId, Long sessionId, String idempotencyKey) {
        return executeOnActorSync(() -> handleAcceptProposalInternal(userId, sessionId, idempotencyKey));
    }

    public ConnectStatusResponse declineProposal(Long userId, Long sessionId, String idempotencyKey) {
        return executeOnActorSync(() -> handleDeclineProposalInternal(userId, sessionId, idempotencyKey));
    }

    public ConnectStatusResponse endSession(Long userId, Long sessionId, String choice, String reason, String idempotencyKey) {
        return endSession(userId, sessionId, choice, reason, null, idempotencyKey);
    }

    public ConnectStatusResponse endSession(
            Long userId,
            Long sessionId,
            String choice,
            String reason,
            Integer messagesExchanged,
            String idempotencyKey
    ) {
        return executeOnActorSync(() -> handleEndSessionInternal(userId, sessionId, choice, reason, messagesExchanged, idempotencyKey));
    }

    public ConnectStatusResponse toggleNotifyWhenAvailable(Long userId, boolean optIn) {
        return executeOnActorSync(() -> {
            if (optIn) {
                notifyWhenAvailableUsers.add(userId);
            } else {
                notifyWhenAvailableUsers.remove(userId);
            }
            return buildStatusResponseInternal(userId, System.currentTimeMillis(),
                    optIn ? "Đã bật thông báo khi có người phù hợp trực tuyến." : "Đã tắt thông báo chờ.");
        });
    }

    /**
     * Được gọi từ PeerRegistryService khi Peer Agent của userId mất heartbeat UDP hoặc ngắt kết nối.
     */
    public void onUserHeartbeatLost(Long userId) {
        if (userId == null) return;
        submitToActor(() -> {
            handleUserDisconnectedInternal(userId, System.currentTimeMillis());
            return null;
        });
    }

    /**
     * Cho phép gọi trực tiếp 1 chu kỳ ghép đồng bộ trong bài kiểm thử tự động.
     */
    public void triggerMatchingTickForTest() {
        executeOnActorSync(this::executeActorMatchingTick);
    }

    public void setBypassPeerRegistryOnlineCheckForTest(boolean bypass) {
        this.bypassPeerRegistryOnlineCheckForTest = bypass;
    }

    /**
     * Kiểm tra nhanh xem hai người dùng có đang ở cùng một phiên Live Connect hoạt động hay không.
     */
    public boolean isPairInActiveSession(Long userA, Long userB) {
        if (userA == null || userB == null) return false;
        return executeOnActorSync(() -> {
            Long sessionId = activeSessionIdByUser.get(userA);
            if (sessionId == null) return false;
            ActiveSessionRuntime rt = activeSessionsById.get(sessionId);
            return rt != null && rt.entity.involvesUser(userB);
        });
    }

    // =========================================================================
    // LOGIC XỬ LÝ TUẦN TỰ BÊN TRONG LUỒNG DUY NHẤT CỦA ACTOR
    // =========================================================================

    private ConnectStatusResponse handleJoinQueueInternal(Long userId, String idempotencyKey) {
        long nowMs = System.currentTimeMillis();
        String idemKey = normalizeIdemKey(userId, "JOIN", idempotencyKey);
        if (idemKey != null && idempotencyCache.containsKey(idemKey)) {
            return idempotencyCache.get(idemKey);
        }

        // Idempotent theo trạng thái: nếu user đã ở trong hàng đợi hoặc đã có phiên active thì trả ngay trạng thái hiện tại
        if (activeQueue.containsKey(userId) || activeSessionIdByUser.containsKey(userId)) {
            ConnectStatusResponse resp = buildStatusResponseInternal(userId, nowMs, null);
            if (idemKey != null) idempotencyCache.put(idemKey, resp);
            return resp;
        }

        checkRateLimitOrThrow(userId, nowMs);

        if (!isUserCurrentlyOnline(userId)) {
            // Đánh dấu online tạm thời cho user vừa thao tác trực tiếp trên web để không chặn người dùng khi Peer Agent đang khởi động
            profileExtendedService.touchUserOnlineHeartbeat(userId);
        }

        timedOutUsers.remove(userId);
        lastRecentlyEndedSessionByUser.remove(userId);

        QueueWaitEntry entry = pausedWaitEntriesInProposal.remove(userId);
        if (entry != null) {
            entry.resumeAfterProposalCancelled(nowMs);
        } else {
            entry = new QueueWaitEntry(userId, nowMs);
        }
        activeQueue.put(userId, entry);

        log.info("[LiveConnectActor] User {} vào hàng đợi QUEUED (Thời gian chờ tích lũy={}s)",
                userId, Math.round(entry.totalWaitSeconds(nowMs)));

        // Chạy ngay 1 lượt thử ghép tức thì để giảm độ trễ xuống < 50ms nếu đã có người phù hợp đang đợi
        // (gộp bớt tick tức thì khi có burst lớn > 30 người dùng đồng thời để tránh O(Q^3)).
        if (activeQueue.size() <= 30 || (System.currentTimeMillis() - lastMatchingTickEpochMs) >= 100L) {
            executeActorMatchingTick();
        }

        ConnectStatusResponse resp = buildStatusResponseInternal(userId, System.currentTimeMillis(),
                "Đang tìm kiếm người phù hợp đang trực tuyến...");
        if (idemKey != null) idempotencyCache.put(idemKey, resp);
        broadcastQueueStatsToAll();
        if (activeQueue.containsKey(userId)) {
            publishEventSafe(new LiveConnectQueueJoinedEvent(userId));
        }
        return resp;
    }

    private ConnectStatusResponse handleLeaveQueueInternal(Long userId) {
        long nowMs = System.currentTimeMillis();
        activeQueue.remove(userId);
        pausedWaitEntriesInProposal.remove(userId);
        timedOutUsers.remove(userId);
        broadcastQueueStatsToAll();
        publishEventSafe(new LiveConnectQueueLeftEvent(userId));
        return buildStatusResponseInternal(userId, nowMs, "Đã rời hàng đợi kết nối trực tiếp.");
    }

    private ConnectStatusResponse handleAcceptProposalInternal(Long userId, Long sessionId, String idempotencyKey) {
        long nowMs = System.currentTimeMillis();
        String idemKey = normalizeIdemKey(userId, "ACCEPT:" + sessionId, idempotencyKey);
        if (idemKey != null && idempotencyCache.containsKey(idemKey)) {
            return idempotencyCache.get(idemKey);
        }

        checkRateLimitOrThrow(userId, nowMs);

        ActiveSessionRuntime runtime = activeSessionsById.get(sessionId);
        if (runtime == null) {
            ActiveSessionRuntime ended = lastRecentlyEndedSessionByUser.get(userId);
            if (ended != null && Objects.equals(ended.entity.getId(), sessionId) && !ended.entity.involvesUser(userId)) {
                throw new IllegalArgumentException("Bạn không có quyền chấp nhận phiên của người dùng khác");
            }
            ConnectStatusResponse resp = buildStatusResponseInternal(
                    userId, nowMs, "Đề xuất vừa hết hạn hoặc đối phương chưa sẵn sàng. Hệ thống đang tiếp tục tìm kiếm cho bạn."
            );
            if (idemKey != null) idempotencyCache.put(idemKey, resp);
            return resp;
        }
        ConnectSession cs = runtime.entity;
        if (!cs.involvesUser(userId)) {
            throw new IllegalArgumentException("Bạn không có quyền chấp nhận phiên của người dùng khác");
        }

        // Idempotent: nếu phiên đã CONNECTED hoặc user này đã bấm Accept trước đó thì trả về ngay không sinh phiên mới
        if ("CONNECTED".equalsIgnoreCase(cs.getStatus())) {
            ConnectStatusResponse resp = buildStatusResponseInternal(userId, nowMs, null);
            if (idemKey != null) idempotencyCache.put(idemKey, resp);
            return resp;
        }
        if (!"PROPOSED".equalsIgnoreCase(cs.getStatus())) {
            ConnectStatusResponse resp = buildStatusResponseInternal(userId, nowMs, "Phiên không còn ở trạng thái chờ chấp nhận.");
            if (idemKey != null) idempotencyCache.put(idemKey, resp);
            return resp;
        }

        if (userId.equals(cs.getUser1Id())) {
            cs.setUser1Accepted(true);
        } else {
            cs.setUser2Accepted(true);
        }

        boolean bothAccepted = Boolean.TRUE.equals(cs.getUser1Accepted()) && Boolean.TRUE.equals(cs.getUser2Accepted());
        Long partnerId = cs.getPartnerId(userId);

        if (bothAccepted) {
            cs.setStatus("CONNECTED");
            cs.setConnectedAt(LocalDateTime.now());
            runtime.connectedEpochMs = nowMs;
            connectSessionRepository.save(cs);

            // Xóa hẳn bản ghi chờ tạm vì cả hai đã vào phiên CONNECTED thành công
            pausedWaitEntriesInProposal.remove(cs.getUser1Id());
            pausedWaitEntriesInProposal.remove(cs.getUser2Id());

            updateImpressionAction(runtime.impression1Id, "ACCEPT", null);
            updateImpressionAction(runtime.impression2Id, "ACCEPT", null);
            profileExtendedService.recordSessionInteractionOutcome(cs.getUser1Id(), true);
            profileExtendedService.recordSessionInteractionOutcome(cs.getUser2Id(), true);

            totalProposalsAcceptedByBoth.incrementAndGet();
            log.info("[LiveConnectActor] Phiên #{} chuyển sang CONNECTED giữa User {} và User {}!",
                    cs.getId(), cs.getUser1Id(), cs.getUser2Id());

            pushUserConnectEvent(cs.getUser1Id(), "STARTED", "Kết nối hai chiều thành công! Bắt đầu trò chuyện trực tiếp P2P.");
            pushUserConnectEvent(cs.getUser2Id(), "STARTED", "Kết nối hai chiều thành công! Bắt đầu trò chuyện trực tiếp P2P.");
            publishEventSafe(new LiveConnectSessionStateEvent(
                    cs.getId(), cs.getUser1Id(), cs.getUser2Id(), "CONNECTED", userId, null, cs.getCompatibilityScore()));
        } else {
            connectSessionRepository.save(cs);
            updateImpressionAction(userId.equals(cs.getUser1Id()) ? runtime.impression1Id : runtime.impression2Id, "ACCEPT", null);
            pushUserConnectEvent(userId, "ACCEPTED", "Đã ghi nhận chấp nhận của bạn. Đang chờ đối phương phản hồi...");
            if (partnerId != null) {
                pushUserConnectEvent(partnerId, "ACCEPTED", "Đối phương đã chấp nhận kết nối! Hãy bấm Chấp nhận để bắt đầu trò chuyện.");
            }
        }

        ConnectStatusResponse resp = buildStatusResponseInternal(userId, nowMs, null);
        if (idemKey != null) idempotencyCache.put(idemKey, resp);
        return resp;
    }

    private ConnectStatusResponse handleDeclineProposalInternal(Long userId, Long sessionId, String idempotencyKey) {
        long nowMs = System.currentTimeMillis();
        String idemKey = normalizeIdemKey(userId, "DECLINE:" + sessionId, idempotencyKey);
        if (idemKey != null && idempotencyCache.containsKey(idemKey)) {
            return idempotencyCache.get(idemKey);
        }

        checkRateLimitOrThrow(userId, nowMs);

        ActiveSessionRuntime runtime = activeSessionsById.get(sessionId);
        if (runtime == null) {
            ActiveSessionRuntime ended = lastRecentlyEndedSessionByUser.get(userId);
            if (ended != null && Objects.equals(ended.entity.getId(), sessionId) && !ended.entity.involvesUser(userId)) {
                throw new IllegalArgumentException("Bạn không có quyền từ chối phiên của người dùng khác");
            }
            return buildStatusResponseInternal(userId, nowMs, "Phiên đề xuất đã kết thúc.");
        }
        ConnectSession cs = runtime.entity;
        if (!cs.involvesUser(userId)) {
            throw new IllegalArgumentException("Bạn không có quyền từ chối phiên của người dùng khác");
        }
        if (!"PROPOSED".equalsIgnoreCase(cs.getStatus())) {
            throw new IllegalStateException("Không thể từ chối đề xuất khi phiên đang ở trạng thái " + cs.getStatus());
        }

        Long partnerId = cs.getPartnerId(userId);
        if (userId.equals(cs.getUser1Id())) {
            cs.setUser1Accepted(false);
            updateImpressionAction(runtime.impression1Id, "DECLINE", "USER_DECLINED_PROPOSAL");
        } else {
            cs.setUser2Accepted(false);
            updateImpressionAction(runtime.impression2Id, "DECLINE", "USER_DECLINED_PROPOSAL");
        }

        profileExtendedService.recordSessionInteractionOutcome(userId, false);
        totalProposalsDeclinedOrExpired.incrementAndGet();

        // Đóng phiên PROPOSED và xóa guard ở CSDL
        terminateActiveSessionRuntime(runtime, "CANCELLED", "DECLINED_BY_PARTNER", nowMs);

        // Người từ chối rời hàng đợi; người còn lại QUAY VỀ HÀNG ĐỢI VÀ GIỮ NGUYÊN THỜI GIAN CHỜ ĐÃ TÍCH LŨY
        QueueWaitEntry declinerEntry = pausedWaitEntriesInProposal.remove(userId);
        if (declinerEntry != null && partnerId != null) {
            declinerEntry.declinedPartnerIdsThisWait.add(partnerId);
        }

        if (partnerId != null) {
            returnPartnerToQueuePreservingWaitTime(partnerId, userId, nowMs,
                    "Đối phương chưa sẵn sàng. Bạn đã được đưa trở lại hàng đợi và giữ nguyên thời gian chờ tích lũy!");
        }

        pushUserConnectEvent(userId, "CANCELLED", "Bạn đã từ chối đề xuất kết nối.");
        broadcastQueueStatsToAll();

        ConnectStatusResponse resp = buildStatusResponseInternal(userId, nowMs, "Bạn đã từ chối đề xuất kết nối.");
        if (idemKey != null) idempotencyCache.put(idemKey, resp);
        return resp;
    }

    private ConnectStatusResponse handleEndSessionInternal(
            Long userId,
            Long sessionId,
            String rawChoice,
            String reason,
            Integer messagesExchanged,
            String idempotencyKey
    ) {
        long nowMs = System.currentTimeMillis();
        String choice = (rawChoice != null && !rawChoice.isBlank())
                ? rawChoice.trim().toUpperCase(Locale.ROOT)
                : "END";
        String idemKey = normalizeIdemKey(userId, "END:" + sessionId + ":" + choice, idempotencyKey);
        if (idemKey != null && idempotencyCache.containsKey(idemKey)) {
            return idempotencyCache.get(idemKey);
        }

        ActiveSessionRuntime runtime = activeSessionsById.get(sessionId);
        if (runtime == null) {
            runtime = lastRecentlyEndedSessionByUser.get(userId);
            if (runtime == null || !Objects.equals(runtime.entity.getId(), sessionId)) {
                ConnectStatusResponse resp = buildStatusResponseInternal(userId, nowMs, "Phiên kết nối đã kết thúc.");
                if (idemKey != null) idempotencyCache.put(idemKey, resp);
                return resp;
            }
            if (!runtime.entity.involvesUser(userId)) {
                throw new IllegalArgumentException("Bạn không có quyền kết thúc phiên của người dùng khác");
            }
            ConnectStatusResponse resp = buildStatusResponseInternal(userId, nowMs, "Phiên kết nối đã kết thúc.");
            if (idemKey != null) idempotencyCache.put(idemKey, resp);
            return resp;
        }

        if (messagesExchanged != null && messagesExchanged > runtime.maxReportedMessagesExchanged) {
            runtime.maxReportedMessagesExchanged = messagesExchanged;
        }

        ConnectSession cs = runtime.entity;
        if (!cs.involvesUser(userId)) {
            throw new IllegalArgumentException("Bạn không có quyền kết thúc phiên của người dùng khác");
        }
        if (!"CONNECTED".equalsIgnoreCase(cs.getStatus())) {
            throw new IllegalStateException("Chỉ có thể kết thúc hoặc chọn Tiếp tục kết bạn khi phiên đang ở trạng thái CONNECTED (hiện tại: " + cs.getStatus() + ")");
        }

        Long partnerId = cs.getPartnerId(userId);
        boolean isUser1 = userId.equals(cs.getUser1Id());
        if (isUser1) {
            cs.setUser1EndChoice(choice);
        } else {
            cs.setUser2EndChoice(choice);
        }

        long durationSec = runtime.connectedEpochMs > 0
                ? Math.max(0L, (nowMs - runtime.connectedEpochMs) / 1000L)
                : 0L;
        cs.setDurationSeconds(durationSec);

        // Trường hợp 1: Người dùng chọn BÁO CÁO (REPORT) -> Ghi nhãn tiêu cực, chặn 2 chiều và đóng phiên ngay
        if ("REPORT".equals(choice)) {
            if (partnerId != null) {
                profileExtendedService.blockOrReportUser(userId, partnerId, "REPORT",
                        reason != null && !reason.isBlank() ? reason : "Báo cáo từ chế độ Kết nối trực tiếp");
            }
            updateImpressionAction(isUser1 ? runtime.impression1Id : runtime.impression2Id, "REPORT", reason);
            totalSessionsEndedEarlyOrReported.incrementAndGet();

            terminateActiveSessionRuntime(runtime, "ENDED", "REPORTED", nowMs);
            lastRecentlyEndedSessionByUser.put(userId, runtime);
            if (partnerId != null) {
                lastRecentlyEndedSessionByUser.put(partnerId, runtime);
                pushUserConnectEvent(partnerId, "ENDED", "Phiên trò chuyện đã kết thúc.");
            }
            pushUserConnectEvent(userId, "ENDED", "Đã ghi nhận báo cáo và chặn tương tác hai chiều với người dùng này.");

            ConnectStatusResponse resp = buildStatusResponseInternal(userId, nowMs, "Đã báo cáo và kết thúc phiên.");
            if (idemKey != null) idempotencyCache.put(idemKey, resp);
            return resp;
        }

        // Trường hợp 2: Người dùng chọn KẾT THÚC (END) -> Nếu < 30 giây thì ghi nhãn tiêu cực EARLY_END
        if ("END".equals(choice)) {
            int earlyThreshold = properties.getConnect().getEarlyEndThresholdSeconds();
            if (durationSec < earlyThreshold) {
                updateImpressionAction(isUser1 ? runtime.impression1Id : runtime.impression2Id,
                        "EARLY_END", "DURATION_" + durationSec + "S_UNDER_" + earlyThreshold + "S");
                totalSessionsEndedEarlyOrReported.incrementAndGet();
            }

            terminateActiveSessionRuntime(runtime, "ENDED",
                    durationSec < earlyThreshold ? "EARLY_END" : "USER_ENDED", nowMs);
            lastRecentlyEndedSessionByUser.put(userId, runtime);
            if (partnerId != null) {
                lastRecentlyEndedSessionByUser.put(partnerId, runtime);
                pushUserConnectEvent(partnerId, "ENDED", "Đối phương đã kết thúc phiên trò chuyện.");
            }
            pushUserConnectEvent(userId, "ENDED", "Bạn đã kết thúc phiên trò chuyện.");

            ConnectStatusResponse resp = buildStatusResponseInternal(userId, nowMs, "Phiên trò chuyện đã kết thúc.");
            if (idemKey != null) idempotencyCache.put(idemKey, resp);
            return resp;
        }

        // Trường hợp 3: Người dùng chọn TIẾP TỤC KẾT BẠN (CONTINUE_FRIEND)
        if ("CONTINUE_FRIEND".equals(choice)) {
            updateImpressionAction(isUser1 ? runtime.impression1Id : runtime.impression2Id, "LIKE", null);
            SwipeDtos.SwipeResponse swipeRes = null;
            if (partnerId != null) {
                swipeRes = matchingAppService.swipe(userId, new SwipeDtos.SwipeRequest(partnerId, true));
            }

            boolean bothContinued = "CONTINUE_FRIEND".equalsIgnoreCase(cs.getUser1EndChoice())
                    && "CONTINUE_FRIEND".equalsIgnoreCase(cs.getUser2EndChoice());

            if (bothContinued || (swipeRes != null && swipeRes.matched())) {
                runtime.mutualMatchCreated = true;
                if (swipeRes != null && swipeRes.match() != null) {
                    if (isUser1) {
                        runtime.createdMatchForUser1 = swipeRes.match();
                    } else {
                        runtime.createdMatchForUser2 = swipeRes.match();
                    }
                }
                totalSessionsMutualFriend.incrementAndGet();
                terminateActiveSessionRuntime(runtime, "ENDED", "MUTUAL_CONTINUED_AS_FRIENDS", nowMs);
                lastRecentlyEndedSessionByUser.put(cs.getUser1Id(), runtime);
                lastRecentlyEndedSessionByUser.put(cs.getUser2Id(), runtime);

                pushUserConnectEvent(cs.getUser1Id(), "ENDED",
                        "🎉 Cả hai bạn đã chọn Tiếp tục kết bạn! Cuộc trò chuyện đã được lưu vào mục Tin Nhắn.");
                pushUserConnectEvent(cs.getUser2Id(), "ENDED",
                        "🎉 Cả hai bạn đã chọn Tiếp tục kết bạn! Cuộc trò chuyện đã được lưu vào mục Tin Nhắn.");
            } else {
                connectSessionRepository.save(cs);
                pushUserConnectEvent(userId, "ACCEPTED",
                        "Đã gửi lời mời Tiếp tục kết bạn. Đang chờ đối phương xác nhận...");
                if (partnerId != null) {
                    pushUserConnectEvent(partnerId, "ACCEPTED",
                            "💚 Đối phương muốn Tiếp tục kết bạn với bạn! Hãy chọn 'Tiếp tục kết bạn' để lưu vào mục Tin Nhắn.");
                }
                publishEventSafe(new LiveConnectSessionStateEvent(
                        cs.getId(), cs.getUser1Id(), cs.getUser2Id(), "END_CHOICE_PENDING", userId, "CONTINUE_FRIEND", cs.getCompatibilityScore()));
            }

            ConnectStatusResponse resp = buildStatusResponseInternal(userId, nowMs, null);
            if (idemKey != null) idempotencyCache.put(idemKey, resp);
            return resp;
        }

        throw new IllegalArgumentException("Lựa chọn kết thúc phiên không hợp lệ: " + choice);
    }

    /**
     * Xử lý chịu lỗi khi một người dùng mất kết nối (hết hạn UDP Heartbeat):
     * - Đang QUEUED: loại khỏi hàng đợi.
     * - Đang PROPOSED: hủy phiên và trả người còn lại về hàng đợi (giữ nguyên thời gian chờ tích lũy).
     * - Đang CONNECTED: báo người còn lại và chuyển phiên sang ENDED có lý do PARTNER_DISCONNECTED.
     */
    private void handleUserDisconnectedInternal(Long disconnectedUserId, long nowMs) {
        if (activeQueue.remove(disconnectedUserId) != null) {
            pausedWaitEntriesInProposal.remove(disconnectedUserId);
            log.info("[LiveConnectActor] Loại userId={} khỏi hàng đợi QUEUED do mất kết nối Heartbeat.", disconnectedUserId);
            pushUserConnectEvent(disconnectedUserId, "CANCELLED", "Bạn đã rời hàng đợi do mất kết nối mạng.");
            broadcastQueueStatsToAll();
            publishEventSafe(new LiveConnectQueueLeftEvent(disconnectedUserId));
        }

        Long sessionId = activeSessionIdByUser.get(disconnectedUserId);
        if (sessionId == null) return;

        ActiveSessionRuntime runtime = activeSessionsById.get(sessionId);
        if (runtime == null) return;

        ConnectSession cs = runtime.entity;
        Long remainingPartnerId = cs.getPartnerId(disconnectedUserId);
        String currentStatus = cs.getStatus();

        if ("PROPOSED".equalsIgnoreCase(currentStatus)) {
            terminateActiveSessionRuntime(runtime, "CANCELLED", "PARTNER_HEARTBEAT_LOST", nowMs);
            pausedWaitEntriesInProposal.remove(disconnectedUserId);
            if (remainingPartnerId != null) {
                returnPartnerToQueuePreservingWaitTime(
                        remainingPartnerId,
                        disconnectedUserId,
                        nowMs,
                        "Đối phương bị rớt mạng trong lúc đề xuất. Bạn đã được đưa lại vào hàng đợi và giữ nguyên thời gian chờ!"
                );
            }
            broadcastQueueStatsToAll();
        } else if ("CONNECTED".equalsIgnoreCase(currentStatus)) {
            terminateActiveSessionRuntime(runtime, "ENDED", "PARTNER_DISCONNECTED", nowMs);
            if (remainingPartnerId != null) {
                lastRecentlyEndedSessionByUser.put(remainingPartnerId, runtime);
                pushUserConnectEvent(remainingPartnerId, "ENDED",
                        "Đối phương đã mất kết nối mạng (UDP Heartbeat timeout). Phiên trò chuyện đã được đóng an toàn.");
            }
        }
    }

    /**
     * CHU KỲ GHÉP TRỰC TIẾP DUY NHẤT (Chạy định kỳ mỗi 1.5s trên luồng Actor):
     * 1. Kiểm tra các phiên PROPOSED quá hạn 10 giây -> Hết hạn thì trả bên đã chấp nhận (hoặc chưa từ chối) về hàng đợi giữ nguyên thời gian chờ.
     * 2. Kiểm tra người trong hàng đợi vượt quá maxWaitSeconds (120s) -> Báo QUEUE_TIMEOUT.
     * 3. Lọc Q = người trong hàng đợi VÀ còn online.
     * 4. Với mỗi cặp (a,b) trong Q thỏa lọc cứng 2 chiều:
     *      s = S(a,b)
     *      ngưỡng = max(θ_min, θ_0 - γ * chờ_trung_bình(a,b))
     *      nếu s >= ngưỡng:
     *          trọng_số = s + β * (chờ_a + chờ_b) / chờ_tối_đa
     *          thêm cạnh (a,b,trọng_số)
     * 5. Ghép cặp trọng số lớn nhất rời nhau (GraphPairMatcher) -> Tạo phiên PROPOSED (10s) -> Đẩy sự kiện STOMP cho cả hai bên.
     */
    private Void executeActorMatchingTick() {
        try {
            return executeActorMatchingTickInternal();
        } finally {
            this.lastMatchingTickEpochMs = System.currentTimeMillis();
        }
    }

    private Void executeActorMatchingTickInternal() {
        long nowMs = System.currentTimeMillis();

        // 1. Xử lý các phiên PROPOSED đã hết hạn 10 giây
        checkAndExpireTimedOutProposals(nowMs);

        // 2. Xử lý người chờ quá thời gian tối đa (120 giây)
        checkAndExpireMaxWaitQueueEntries(nowMs);

        if (activeQueue.isEmpty() && notifyWhenAvailableUsers.isEmpty()) {
            return null;
        }

        boolean shouldCheckOptIn = !notifyWhenAvailableUsers.isEmpty()
                && (nowMs - lastNotifyOptInCheckMs) >= 15_000L;
        if (activeQueue.size() < 2 && !shouldCheckOptIn) {
            return null;
        }

        // Nạp snapshot quần thể kèm tập user đang bận và lịch sử phiên 24 giờ gần nhất
        LocalDateTime since24h = LocalDateTime.now().minusHours(
                Math.max(1, properties.getHardFilter().getConnectPairCooldownHours())
        );
        Map<String, LocalDateTime> recentConnectPairs = new HashMap<>();
        for (ConnectSession recent : connectSessionRepository.findSessionsProposedSince(since24h)) {
            // Chỉ tính cooldown 24h cho các phiên đã thực sự kết nối hoặc bị từ chối/báo cáo
            if ("CONNECTED".equalsIgnoreCase(recent.getStatus())
                    || "ENDED".equalsIgnoreCase(recent.getStatus())
                    || "CANCELLED".equalsIgnoreCase(recent.getStatus())) {
                String key = HardFilterContext.symmetricPairKey(recent.getUser1Id(), recent.getUser2Id());
                LocalDateTime prev = recentConnectPairs.get(key);
                if (prev == null || recent.getProposedAt().isAfter(prev)) {
                    recentConnectPairs.put(key, recent.getProposedAt());
                }
            }
        }

        Set<Long> activeSessionUsers = new HashSet<>(activeSessionIdByUser.keySet());
        LoadedPopulationBundle bundle = snapshotLoader.loadPopulationBundle(activeSessionUsers, recentConnectPairs);

        // Kiểm tra thông báo cho người dùng đã đăng ký "Thông báo khi có người phù hợp online"
        if (shouldCheckOptIn || activeQueue.size() >= 2) {
            lastNotifyOptInCheckMs = nowMs;
            notifyWaitingOptInUsersIfCandidateAvailable(bundle);
        }

        if (activeQueue.size() < 2) {
            return null;
        }

        // 3. Lọc Q = người trong hàng đợi VÀ còn online
        List<QueueWaitEntry> onlineQueuedEntries = new ArrayList<>();
        List<Long> offlineToEvict = new ArrayList<>();

        for (QueueWaitEntry entry : activeQueue.values()) {
            UserMatchingSnapshot snap = bundle.snapshotsByUserId().get(entry.userId);
            if (snap == null) continue;
            boolean online = bypassPeerRegistryOnlineCheckForTest || snap.isOnlineNow() || isUserRecentlyActiveInQueue(entry, nowMs);
            if (!online) {
                offlineToEvict.add(entry.userId);
            } else {
                onlineQueuedEntries.add(entry);
            }
        }

        for (Long offId : offlineToEvict) {
            handleUserDisconnectedInternal(offId, nowMs);
        }

        if (onlineQueuedEntries.size() < 2) {
            return null;
        }

        // 4. Tính điểm S(a,b), ngưỡng động θ(a,b) và trọng số cạnh chống bỏ đói cho mọi cặp (a,b) thỏa lọc cứng
        double theta0 = properties.getConnect().getTheta0();
        double thetaMin = properties.getConnect().getThetaMin();
        double gamma = properties.getConnect().getGammaPerSecond();
        double beta = properties.getConnect().getBetaStarvation();
        double maxWaitSec = Math.max(1.0, properties.getConnect().getMaxWaitSeconds());

        List<WeightedCandidateEdge> eligibleEdges = new ArrayList<>();

        for (int i = 0; i < onlineQueuedEntries.size(); i++) {
            QueueWaitEntry entryA = onlineQueuedEntries.get(i);
            UserMatchingSnapshot snapA = enforceOnlineFlagForQueuedSnapshot(bundle.snapshotsByUserId().get(entryA.userId));

            for (int j = i + 1; j < onlineQueuedEntries.size(); j++) {
                QueueWaitEntry entryB = onlineQueuedEntries.get(j);
                UserMatchingSnapshot snapB = enforceOnlineFlagForQueuedSnapshot(bundle.snapshotsByUserId().get(entryB.userId));

                if (entryA.declinedPartnerIdsThisWait.contains(entryB.userId)
                        || entryB.declinedPartnerIdsThisWait.contains(entryA.userId)) {
                    continue;
                }

                // Lọc cứng 2 chiều (KHÔNG BAO GIỜ NỚI LỎNG)
                if (!hardFilterService.passesLiveConnectFilter(snapA, snapB, bundle.hardFilterContext())) {
                    continue;
                }

                CompatibilityScoreResult scoreRes = scoringService.scorePair(snapA, snapB, bundle.scoringContext());
                double s = scoreRes.scoreS();

                double waitA = entryA.totalWaitSeconds(nowMs);
                double waitB = entryB.totalWaitSeconds(nowMs);
                double avgWait = (waitA + waitB) / 2.0;

                double dynamicThreshold = Math.max(thetaMin, theta0 - (gamma * avgWait));
                if (s >= dynamicThreshold) {
                    double starvationTerm = beta * Math.min(2.0, (waitA + waitB) / maxWaitSec);
                    double weight = FeatureExtractor.round4(s + starvationTerm);
                    eligibleEdges.add(new WeightedCandidateEdge(
                            snapA.getUserId(),
                            snapB.getUserId(),
                            s,
                            FeatureExtractor.round4(dynamicThreshold),
                            weight,
                            scoreRes
                    ));
                }
            }
        }

        if (eligibleEdges.isEmpty()) {
            return null;
        }

        // 5. Ghép cặp trọng số lớn nhất rời nhau (GraphPairMatcher)
        List<WeightedCandidateEdge> matchedPairs = graphPairMatcher.findDisjointMatching(eligibleEdges);
        Set<Long> matchedInThisTick = new HashSet<>();

        for (WeightedCandidateEdge edge : matchedPairs) {
            long tickMatchStartNs = System.nanoTime();
            Long u1 = Math.min(edge.userAId(), edge.userBId());
            Long u2 = Math.max(edge.userAId(), edge.userBId());

            // Kiểm tra bất biến: Không một người nào được xuất hiện 2 lần hoặc đã nằm trong phiên khác
            if (!matchedInThisTick.add(u1) || !matchedInThisTick.add(u2)
                    || activeSessionIdByUser.containsKey(u1)
                    || activeSessionIdByUser.containsKey(u2)) {
                doubleMatchViolationCount.incrementAndGet();
                log.error("[LiveConnectActor] PHÁT HIỆN VI PHẠM GHÉP TRÙNG cho cặp ({}, {}) -> Đã chặn!", u1, u2);
                continue;
            }

            createProposalForMatchedPair(u1, u2, edge, bundle, nowMs, tickMatchStartNs);
        }

        broadcastQueueStatsToAll();
        return null;
    }

    private void createProposalForMatchedPair(
            Long u1,
            Long u2,
            WeightedCandidateEdge edge,
            LoadedPopulationBundle bundle,
            long nowMs,
            long tickMatchStartNs
    ) {
        QueueWaitEntry wait1 = activeQueue.remove(u1);
        QueueWaitEntry wait2 = activeQueue.remove(u2);

        if (wait1 != null) {
            wait1.pauseForProposal(nowMs);
            pausedWaitEntriesInProposal.put(u1, wait1);
            recordedWaitSeconds.add(FeatureExtractor.round4(wait1.totalWaitSeconds(nowMs)));
        }
        if (wait2 != null) {
            wait2.pauseForProposal(nowMs);
            pausedWaitEntriesInProposal.put(u2, wait2);
            recordedWaitSeconds.add(FeatureExtractor.round4(wait2.totalWaitSeconds(nowMs)));
        }

        UserMatchingSnapshot snap1 = bundle.snapshotsByUserId().get(u1);
        UserMatchingSnapshot snap2 = bundle.snapshotsByUserId().get(u2);

        boolean u1IsEdgeA = Objects.equals(u1, edge.userAId());
        List<MatchReasonDto> reasons1 = (u1IsEdgeA ? edge.scoreResult().reasonsForA() : edge.scoreResult().reasonsForB())
                .stream().limit(3).toList();
        List<MatchReasonDto> reasons2 = (u1IsEdgeA ? edge.scoreResult().reasonsForB() : edge.scoreResult().reasonsForA())
                .stream().limit(3).toList();
        String reasonsJson1 = toJsonSafe(reasons1, "[]");
        String reasonsJson2 = toJsonSafe(reasons2, "[]");

        Map<String, Double> features1To2 = u1IsEdgeA ? edge.scoreResult().featuresAToB() : edge.scoreResult().featuresBToA();
        Map<String, Double> features2To1 = u1IsEdgeA ? edge.scoreResult().featuresBToA() : edge.scoreResult().featuresAToB();
        String featuresJson1 = toJsonSafe(features1To2, "{}");
        String featuresJson2 = toJsonSafe(features2To1, "{}");

        double p1To2 = u1IsEdgeA ? edge.scoreResult().pAToB() : edge.scoreResult().pBToA();
        double p2To1 = u1IsEdgeA ? edge.scoreResult().pBToA() : edge.scoreResult().pAToB();

        LocalDateTime now = LocalDateTime.now();
        ConnectSession cs = new ConnectSession();
        cs.setUser1Id(u1);
        cs.setUser2Id(u2);
        cs.setStatus("PROPOSED");
        cs.setCompatibilityScore(edge.rawScoreS());
        cs.setCommonReasonsJson(reasonsJson1);
        cs.setFeaturesJson(featuresJson1);
        cs.setAlgoVersion(edge.scoreResult().algoVersion());
        cs.setUser1Accepted(null);
        cs.setUser2Accepted(null);
        cs.setActiveGuardUser1(u1);
        cs.setActiveGuardUser2(u2);
        cs.setProposedAt(now);
        cs = connectSessionRepository.save(cs);

        // Lưu 2 bản ghi Impression (source = CONNECT) đúng vector đặc trưng & xác suất theo từng chiều
        Impression imp1 = createConnectImpression(u1, u2, edge.scoreResult().scoreS(), p1To2, p2To1,
                edge.scoreResult().algoVersion(), featuresJson1, reasonsJson1, now);
        Impression imp2 = createConnectImpression(u2, u1, edge.scoreResult().scoreS(), p2To1, p1To2,
                edge.scoreResult().algoVersion(), featuresJson2, reasonsJson2, now);

        ActiveSessionRuntime runtime = new ActiveSessionRuntime(cs, snap1, snap2, reasons1, nowMs);
        runtime.impression1Id = imp1.getId();
        runtime.impression2Id = imp2.getId();

        activeSessionsById.put(cs.getId(), runtime);
        activeSessionIdByUser.put(u1, cs.getId());
        activeSessionIdByUser.put(u2, cs.getId());
        totalProposalsCreated.incrementAndGet();

        pushUserConnectEvent(u1, "PROPOSED",
                "Đã tìm thấy người phù hợp! Bạn có " + properties.getConnect().getProposalTimeoutSeconds() + " giây để chấp nhận.");
        pushUserConnectEvent(u2, "PROPOSED",
                "Đã tìm thấy người phù hợp! Bạn có " + properties.getConnect().getProposalTimeoutSeconds() + " giây để chấp nhận.");

        double latencyMs = FeatureExtractor.round4((System.nanoTime() - tickMatchStartNs) / 1_000_000.0);
        recordedNotificationLatenciesMs.add(latencyMs);

        log.info("[LiveConnectActor] Tạo đề xuất PROPOSED #{} giữa User {} và User {} (S={}, θ={}, weight={}, độ trễ thông báo={} ms)",
                cs.getId(), u1, u2, edge.rawScoreS(), edge.dynamicThreshold(), edge.edgeWeight(), latencyMs);
        publishEventSafe(new LiveConnectSessionStateEvent(
                cs.getId(), u1, u2, "PROPOSED", null, null, cs.getCompatibilityScore()));
    }

    private void checkAndExpireTimedOutProposals(long nowMs) {
        long timeoutMs = properties.getConnect().getProposalTimeoutSeconds() * 1000L;
        List<ActiveSessionRuntime> expiredList = new ArrayList<>();

        for (ActiveSessionRuntime rt : activeSessionsById.values()) {
            if ("PROPOSED".equalsIgnoreCase(rt.entity.getStatus())
                    && (nowMs - rt.proposedEpochMs) >= timeoutMs) {
                expiredList.add(rt);
            }
        }

        for (ActiveSessionRuntime rt : expiredList) {
            ConnectSession cs = rt.entity;
            Long u1 = cs.getUser1Id();
            Long u2 = cs.getUser2Id();
            boolean u1Acc = Boolean.TRUE.equals(cs.getUser1Accepted());
            boolean u2Acc = Boolean.TRUE.equals(cs.getUser2Accepted());

            totalProposalsDeclinedOrExpired.incrementAndGet();
            terminateActiveSessionRuntime(rt, "EXPIRED", "PROPOSAL_10S_TIMEOUT", nowMs);

            // Bên nào đã bấm Chấp nhận (hoặc cả hai nếu muốn tiếp tục) được trả về hàng đợi GIỮ NGUYÊN thời gian chờ tích lũy!
            if (u1Acc && !u2Acc) {
                pausedWaitEntriesInProposal.remove(u2);
                returnPartnerToQueuePreservingWaitTime(u1, u2, nowMs,
                        "Đối phương không phản hồi kịp trong 10 giây. Bạn đã được đưa lại vào hàng đợi và giữ nguyên thời gian chờ!");
                pushUserConnectEvent(u2, "CANCELLED", "Đề xuất kết nối đã hết hạn 10 giây.");
            } else if (u2Acc && !u1Acc) {
                pausedWaitEntriesInProposal.remove(u1);
                returnPartnerToQueuePreservingWaitTime(u2, u1, nowMs,
                        "Đối phương không phản hồi kịp trong 10 giây. Bạn đã được đưa lại vào hàng đợi và giữ nguyên thời gian chờ!");
                pushUserConnectEvent(u1, "CANCELLED", "Đề xuất kết nối đã hết hạn 10 giây.");
            } else {
                // Cả hai đều chưa kịp bấm -> Trả cả hai về hàng đợi giữ nguyên thời gian chờ nhưng đánh dấu tránh ghép lặp ngay lập tức
                returnPartnerToQueuePreservingWaitTime(u1, u2, nowMs,
                        "Đề xuất vừa hết hạn 10 giây. Hệ thống tiếp tục tìm người phù hợp khác cho bạn (giữ nguyên thời gian chờ).");
                returnPartnerToQueuePreservingWaitTime(u2, u1, nowMs,
                        "Đề xuất vừa hết hạn 10 giây. Hệ thống tiếp tục tìm người phù hợp khác cho bạn (giữ nguyên thời gian chờ).");
            }
            broadcastQueueStatsToAll();
        }
    }

    private void checkAndExpireMaxWaitQueueEntries(long nowMs) {
        long maxWaitMs = properties.getConnect().getMaxWaitSeconds() * 1000L;
        List<Long> timedOutIds = new ArrayList<>();

        for (QueueWaitEntry entry : activeQueue.values()) {
            if (entry.totalWaitMillis(nowMs) >= maxWaitMs) {
                timedOutIds.add(entry.userId);
            }
        }

        for (Long uid : timedOutIds) {
            activeQueue.remove(uid);
            pausedWaitEntriesInProposal.remove(uid);
            timedOutUsers.add(uid);
            log.info("[LiveConnectActor] User {} hết thời gian chờ tối đa ({}s) -> Chuyển trạng thái TIMEOUT.",
                    uid, properties.getConnect().getMaxWaitSeconds());
            pushUserConnectEvent(uid, "QUEUE_TIMEOUT",
                    "Chưa có ai phù hợp đang trực tuyến sau " + properties.getConnect().getMaxWaitSeconds()
                            + " giây. Bạn có thể bật thông báo khi có người phù hợp online!");
        }
        if (!timedOutIds.isEmpty()) {
            broadcastQueueStatsToAll();
        }
    }

    private void notifyWaitingOptInUsersIfCandidateAvailable(LoadedPopulationBundle bundle) {
        if (notifyWhenAvailableUsers.isEmpty()) return;
        List<Long> notified = new ArrayList<>();
        for (Long waitingUserId : notifyWhenAvailableUsers) {
            if (activeQueue.containsKey(waitingUserId) || activeSessionIdByUser.containsKey(waitingUserId)) {
                continue;
            }
            UserMatchingSnapshot viewer = bundle.snapshotsByUserId().get(waitingUserId);
            if (viewer == null) continue;
            UserMatchingSnapshot viewerOnline = enforceOnlineFlagForQueuedSnapshot(viewer);

            boolean foundEligibleOnline = false;
            for (UserMatchingSnapshot cand : bundle.snapshotsByUserId().values()) {
                if (Objects.equals(cand.getUserId(), waitingUserId)) continue;
                boolean candOnline = cand.isOnlineNow() || activeQueue.containsKey(cand.getUserId());
                if (!candOnline) continue;
                UserMatchingSnapshot candOnlineSnap = enforceOnlineFlagForQueuedSnapshot(cand);
                if (hardFilterService.passesLiveConnectFilter(viewerOnline, candOnlineSnap, bundle.hardFilterContext())) {
                    foundEligibleOnline = true;
                    break;
                }
            }

            if (foundEligibleOnline) {
                notified.add(waitingUserId);
                pushUserConnectEvent(waitingUserId, "AVAILABLE_NOTIFICATION",
                        "🔔 Đã có người dùng phù hợp với tiêu chí của bạn vừa trực tuyến! Hãy bấm 'Kết nối ngay' để ghép cặp.");
            }
        }
        notified.forEach(notifyWhenAvailableUsers::remove);
    }

    private void returnPartnerToQueuePreservingWaitTime(
            Long userToReturn,
            Long declinedOrExpiredPartnerId,
            long nowMs,
            String notificationMsg
    ) {
        QueueWaitEntry preserved = pausedWaitEntriesInProposal.remove(userToReturn);
        if (preserved == null) {
            preserved = new QueueWaitEntry(userToReturn, nowMs);
        } else {
            preserved.resumeAfterProposalCancelled(nowMs);
        }
        if (declinedOrExpiredPartnerId != null) {
            preserved.declinedPartnerIdsThisWait.add(declinedOrExpiredPartnerId);
        }
        activeQueue.put(userToReturn, preserved);
        log.info("[LiveConnectActor] Đưa User {} quay lại hàng đợi QUEUED, GIỮ NGUYÊN thời gian chờ tích lũy = {}s",
                userToReturn, Math.round(preserved.totalWaitSeconds(nowMs)));
        pushUserConnectEvent(userToReturn, "CANCELLED", notificationMsg);
    }

    private void terminateActiveSessionRuntime(
            ActiveSessionRuntime runtime,
            String terminalStatus,
            String endReason,
            long nowMs
    ) {
        ConnectSession cs = runtime.entity;
        boolean wasConnected = runtime.connectedEpochMs > 0;
        long durationSec = wasConnected ? Math.max(0L, (nowMs - runtime.connectedEpochMs) / 1000L) : 0L;

        cs.setStatus(terminalStatus);
        cs.setEndReason(endReason);
        cs.setEndedAt(LocalDateTime.now());
        if (wasConnected) {
            cs.setDurationSeconds(durationSec);
        }
        cs.clearActiveGuards();
        connectSessionRepository.save(cs);

        if (wasConnected && !runtime.metricsRecordedOnClose) {
            runtime.metricsRecordedOnClose = true;
            totalCompletedConnectedSessions.incrementAndGet();
            int minMsgs = Math.max(1, properties.getConnect().getMinMessagesForSubstantiveChat());
            if (runtime.maxReportedMessagesExchanged >= minMsgs) {
                totalConversationsGeNMessages.incrementAndGet();
            }
            int earlyThreshold = properties.getConnect().getEarlyEndThresholdSeconds();
            boolean isGhost = runtime.maxReportedMessagesExchanged == 0
                    && (durationSec < earlyThreshold || "PARTNER_DISCONNECTED".equalsIgnoreCase(endReason));
            if (isGhost) {
                totalGhostedSessions.incrementAndGet();
            }
        }

        activeSessionsById.remove(cs.getId());
        activeSessionIdByUser.remove(cs.getUser1Id(), cs.getId());
        activeSessionIdByUser.remove(cs.getUser2Id(), cs.getId());
        publishEventSafe(new LiveConnectSessionStateEvent(
                cs.getId(), cs.getUser1Id(), cs.getUser2Id(), terminalStatus, null, endReason, cs.getCompatibilityScore()));
    }

    private void publishEventSafe(Object event) {
        if (eventPublisher == null || event == null) return;
        try {
            eventPublisher.publishEvent(event);
        } catch (Exception ex) {
            log.warn("[LiveConnectActor] Lỗi khi phát sự kiện mô phỏng {}: {}",
                    event.getClass().getSimpleName(), ex.getMessage());
        }
    }

    private Impression createConnectImpression(
            Long viewerId,
            Long candidateId,
            double scoreS,
            double pViewerToCand,
            double pCandToViewer,
            String algoVersion,
            String featuresJson,
            String reasonsJson,
            LocalDateTime now
    ) {
        Impression imp = new Impression();
        imp.setUserId(viewerId);
        imp.setCandidateId(candidateId);
        imp.setSource("CONNECT");
        imp.setShownAt(now);
        imp.setDwellMs(0L);
        imp.setAction("SHOWN");
        imp.setScoreAtShow(scoreS);
        imp.setpAToB(pViewerToCand);
        imp.setpBToA(pCandToViewer);
        imp.setFeaturesJson(featuresJson);
        imp.setReasonsJson(reasonsJson);
        imp.setAlgoVersion(algoVersion);
        return impressionRepository.save(imp);
    }

    @EventListener
    public void onUserAccountDeleted(UserAccountDeletedEvent event) {
        if (event == null || event.userId() == null || !running) return;
        Long userId = event.userId();
        executeOnActorSync(() -> {
            notifyWhenAvailableUsers.remove(userId);
            timedOutUsers.remove(userId);
            lastRecentlyEndedSessionByUser.remove(userId);
            actionTimestampsByUser.remove(userId);
            handleUserDisconnectedInternal(userId, System.currentTimeMillis());
            lastRecentlyEndedSessionByUser.entrySet().removeIf(e -> e.getValue().entity.involvesUser(userId));
            return null;
        });
    }

    @EventListener
    public void onUserBlocked(UserBlockedEvent event) {
        if (event == null || event.actorId() == null || event.targetId() == null || !running) return;
        submitToActor(() -> {
            long nowMs = System.currentTimeMillis();
            Long sid = activeSessionIdByUser.get(event.actorId());
            if (sid == null) return null;
            ActiveSessionRuntime runtime = activeSessionsById.get(sid);
            if (runtime == null || !runtime.entity.involvesUser(event.targetId())) return null;

            String endReason = "REPORT".equalsIgnoreCase(event.actionType()) ? "REPORTED" : "BLOCKED";
            terminateActiveSessionRuntime(runtime, "ENDED", endReason, nowMs);
            lastRecentlyEndedSessionByUser.put(event.actorId(), runtime);
            lastRecentlyEndedSessionByUser.put(event.targetId(), runtime);
            pushUserConnectEvent(event.actorId(), "ENDED", "Đã chặn tương tác và đóng phiên trò chuyện.");
            pushUserConnectEvent(event.targetId(), "ENDED", "Phiên trò chuyện đã kết thúc.");
            return null;
        });
    }

    private void updateImpressionAction(Long impressionId, String action, String skipOrEndReason) {
        if (impressionId == null) return;
        impressionRepository.findById(impressionId).ifPresent(imp -> {
            imp.setAction(action);
            imp.setActionAt(LocalDateTime.now());
            if (skipOrEndReason != null && !skipOrEndReason.isBlank()) {
                imp.setSkipReason(skipOrEndReason);
            }
            impressionRepository.save(imp);
        });
    }

    private ConnectStatusResponse buildStatusResponseInternal(Long userId, long nowMs, String customMessage) {
        int onlineCount = countRealOnlineUsers();
        int queuedCount = activeQueue.size();
        int maxWaitSec = properties.getConnect().getMaxWaitSeconds();
        boolean optIn = notifyWhenAvailableUsers.contains(userId);

        // 1. Kiểm tra đang trong phiên PROPOSED hoặc CONNECTED
        Long activeSessionId = activeSessionIdByUser.get(userId);
        if (activeSessionId != null) {
            ActiveSessionRuntime rt = activeSessionsById.get(activeSessionId);
            if (rt != null) {
                ConnectSessionViewDto view = buildSessionViewDto(userId, rt, nowMs);
                QueueWaitEntry pausedEntry = pausedWaitEntriesInProposal.get(userId);
                long accWaitSec = pausedEntry != null ? Math.round(pausedEntry.totalWaitSeconds(nowMs)) : 0L;
                double dynTheta = computeDynamicThresholdForWaitSeconds(accWaitSec);
                return new ConnectStatusResponse(
                        rt.entity.getStatus(),
                        accWaitSec,
                        maxWaitSec,
                        dynTheta,
                        onlineCount,
                        queuedCount,
                        optIn,
                        customMessage != null ? customMessage : ("PROPOSED".equals(rt.entity.getStatus())
                                ? "Đã tìm thấy người phù hợp! Hãy xác nhận trong 10 giây."
                                : "Đang trong phiên trò chuyện trực tiếp P2P."),
                        view
                );
            }
        }

        // 2. Kiểm tra đang trong hàng đợi QUEUED
        QueueWaitEntry qEntry = activeQueue.get(userId);
        if (qEntry != null) {
            long waitSec = Math.round(qEntry.totalWaitSeconds(nowMs));
            double dynTheta = computeDynamicThresholdForWaitSeconds(waitSec);
            return new ConnectStatusResponse(
                    "QUEUED",
                    waitSec,
                    maxWaitSec,
                    dynTheta,
                    onlineCount,
                    queuedCount,
                    optIn,
                    customMessage != null ? customMessage : "Đang tìm kiếm đối phương phù hợp đang trực tuyến...",
                    null
            );
        }

        // 3. Kiểm tra vừa hết thời gian chờ tối đa (TIMEOUT)
        if (timedOutUsers.contains(userId)) {
            return new ConnectStatusResponse(
                    "TIMEOUT",
                    maxWaitSec,
                    maxWaitSec,
                    properties.getConnect().getThetaMin(),
                    onlineCount,
                    queuedCount,
                    optIn,
                    customMessage != null ? customMessage : "Chưa có người dùng phù hợp trực tuyến trong 2 phút qua.",
                    null
            );
        }

        // 4. Kiểm tra phiên vừa kết thúc (ENDED)
        ActiveSessionRuntime endedRt = lastRecentlyEndedSessionByUser.get(userId);
        if (endedRt != null) {
            ConnectSessionViewDto view = buildSessionViewDto(userId, endedRt, nowMs);
            return new ConnectStatusResponse(
                    "ENDED",
                    0L,
                    maxWaitSec,
                    properties.getConnect().getTheta0(),
                    onlineCount,
                    queuedCount,
                    optIn,
                    customMessage != null ? customMessage : "Phiên kết nối đã kết thúc.",
                    view
            );
        }

        // 5. Mặc định IDLE
        return new ConnectStatusResponse(
                "IDLE",
                0L,
                maxWaitSec,
                properties.getConnect().getTheta0(),
                onlineCount,
                queuedCount,
                optIn,
                customMessage != null ? customMessage : "Sẵn sàng ghép cặp trực tiếp với người đang online trong mạng LAN.",
                null
        );
    }

    private ConnectSessionViewDto buildSessionViewDto(Long viewerId, ActiveSessionRuntime rt, long nowMs) {
        ConnectSession cs = rt.entity;
        boolean isUser1 = viewerId.equals(cs.getUser1Id());
        UserMatchingSnapshot mySnap = isUser1 ? rt.user1Snapshot : rt.user2Snapshot;
        UserMatchingSnapshot partnerSnap = isUser1 ? rt.user2Snapshot : rt.user1Snapshot;

        boolean myAcc = isUser1 ? Boolean.TRUE.equals(cs.getUser1Accepted()) : Boolean.TRUE.equals(cs.getUser2Accepted());
        boolean partnerAcc = isUser1 ? Boolean.TRUE.equals(cs.getUser2Accepted()) : Boolean.TRUE.equals(cs.getUser1Accepted());
        String myChoice = isUser1 ? cs.getUser1EndChoice() : cs.getUser2EndChoice();
        String partnerChoice = isUser1 ? cs.getUser2EndChoice() : cs.getUser1EndChoice();

        int timeoutSec = properties.getConnect().getProposalTimeoutSeconds();
        int remainingAcceptSec = 0;
        if ("PROPOSED".equalsIgnoreCase(cs.getStatus())) {
            long elapsedSec = (nowMs - rt.proposedEpochMs) / 1000L;
            remainingAcceptSec = (int) Math.max(0L, timeoutSec - elapsedSec);
        }

        long connectedDurationSec = 0L;
        if (rt.connectedEpochMs > 0) {
            if ("CONNECTED".equalsIgnoreCase(cs.getStatus())) {
                connectedDurationSec = Math.max(0L, (nowMs - rt.connectedEpochMs) / 1000L);
            } else if (cs.getDurationSeconds() != null) {
                connectedDurationSec = cs.getDurationSeconds();
            }
        }

        List<String> sharedVi = new ArrayList<>();
        if (mySnap != null && partnerSnap != null) {
            for (Map.Entry<String, String> e : partnerSnap.getInterestNamesViByCode().entrySet()) {
                if (mySnap.getInterestCodes().contains(e.getKey())) {
                    sharedVi.add(e.getValue());
                }
            }
        }

        PeerNodeDto partnerPeer = partnerSnap != null ? peerRegistryService.getPeerNode(partnerSnap.getUserId()) : null;
        PartnerSummaryDto partnerDto = partnerSnap != null
                ? new PartnerSummaryDto(
                        partnerSnap.getUserId(),
                        partnerSnap.getUsername(),
                        partnerSnap.getDisplayName(),
                        partnerSnap.getAge(),
                        partnerSnap.getGender(),
                        partnerSnap.getRelationshipGoal(),
                        partnerSnap.getRelationshipGoal().getLabelVi(),
                        partnerSnap.getAvatarUrl(),
                        partnerSnap.getBio(),
                        sharedVi.subList(0, Math.min(3, sharedVi.size())),
                        partnerPeer
                )
                : null;

        MatchDto createdMatch = isUser1 ? rt.createdMatchForUser1 : rt.createdMatchForUser2;
        int pct = (int) Math.round(Math.max(0.0, Math.min(1.0, cs.getCompatibilityScore())) * 100.0);

        return new ConnectSessionViewDto(
                cs.getId(),
                cs.getStatus(),
                cs.getCompatibilityScore(),
                pct,
                rt.commonReasons,
                myAcc,
                partnerAcc,
                myChoice,
                partnerChoice,
                cs.getEndReason(),
                remainingAcceptSec,
                connectedDurationSec,
                rt.mutualMatchCreated,
                createdMatch,
                partnerDto
        );
    }

    private double computeDynamicThresholdForWaitSeconds(double waitSeconds) {
        double theta0 = properties.getConnect().getTheta0();
        double thetaMin = properties.getConnect().getThetaMin();
        double gamma = properties.getConnect().getGammaPerSecond();
        return FeatureExtractor.round4(Math.max(thetaMin, theta0 - (gamma * waitSeconds)));
    }

    private int countRealOnlineUsers() {
        Set<Long> onlineIds = new HashSet<>();
        for (PeerNodeDto peer : peerRegistryService.getAllPeers()) {
            if (peer.online()) {
                onlineIds.add(peer.userId());
            }
        }
        onlineIds.addAll(activeQueue.keySet());
        onlineIds.addAll(activeSessionIdByUser.keySet());
        return onlineIds.size();
    }

    private boolean isUserCurrentlyOnline(Long userId) {
        if (bypassPeerRegistryOnlineCheckForTest) return true;
        PeerNodeDto node = peerRegistryService.getPeerNode(userId);
        return node != null && node.online();
    }

    private boolean isUserRecentlyActiveInQueue(QueueWaitEntry entry, long nowMs) {
        // Nếu người dùng đang mở tab web trong hàng đợi (dưới 2 phút), vẫn coi là online nếu PeerNode chưa kịp đồng bộ
        PeerNodeDto node = peerRegistryService.getPeerNode(entry.userId);
        if (node != null) {
            return node.online();
        }
        return (nowMs - entry.currentRunStartedEpochMs) <= (properties.getConnect().getMaxWaitSeconds() * 1000L);
    }

    private UserMatchingSnapshot enforceOnlineFlagForQueuedSnapshot(UserMatchingSnapshot s) {
        if (s == null || s.isOnlineNow()) return s;
        return new UserMatchingSnapshot(
                s.getUserId(), s.getUsername(), s.getDisplayName(), s.getAge(), s.getGender(),
                s.getBio(), s.getAvatarUrl(), s.getPreferredGender(), s.getMinAge(), s.getMaxAge(),
                s.getRelationshipGoal(), s.getInterestNamesViByCode(), s.getQuestionnaireAnswers(),
                s.getLastOnlineAt(), s.getResponseRate(), s.getProfileCompletion(), s.getUserCreatedAt(),
                true
        );
    }

    private void checkRateLimitOrThrow(Long userId, long nowMs) {
        int limitPerMin = Math.max(5, properties.getConnect().getRateLimitActionsPerMinute());
        Deque<Long> deque = actionTimestampsByUser.computeIfAbsent(userId, k -> new ArrayDeque<>());
        long windowStart = nowMs - 60_000L;
        while (!deque.isEmpty() && deque.peekFirst() < windowStart) {
            deque.pollFirst();
        }
        if (deque.size() >= limitPerMin) {
            throw new IllegalArgumentException("Bạn thao tác quá nhanh (giới hạn " + limitPerMin
                    + " thao tác/phút). Vui lòng chờ vài giây rồi thử lại.");
        }
        deque.addLast(nowMs);
    }

    private String normalizeIdemKey(Long userId, String prefix, String rawKey) {
        if (rawKey == null || rawKey.isBlank()) return null;
        return userId + ":" + prefix + ":" + rawKey.trim();
    }

    private void pushUserConnectEvent(Long userId, String eventType, String message) {
        try {
            long nowMs = System.currentTimeMillis();
            ConnectStatusResponse snap = buildStatusResponseInternal(userId, nowMs, message);
            String evtId = "cevt-" + eventSequence.incrementAndGet() + "-" + nowMs;
            ConnectWebSocketEventDto payload = new ConnectWebSocketEventDto(
                    evtId,
                    eventType,
                    LocalDateTime.now(),
                    snap
            );
            messagingTemplate.convertAndSend("/topic/connect/" + userId, payload);
        } catch (Exception ignored) {}
    }

    private void broadcastQueueStatsToAll() {
        try {
            String evtId = "qevt-" + eventSequence.incrementAndGet();
            QueueStatsBroadcastDto dto = new QueueStatsBroadcastDto(
                    evtId,
                    countRealOnlineUsers(),
                    activeQueue.size(),
                    LocalDateTime.now()
            );
            messagingTemplate.convertAndSend("/topic/connect/queue-update", dto);
        } catch (Exception ignored) {}
    }

    private String toJsonSafe(Object obj, String fallback) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception e) {
            return fallback;
        }
    }

    // =========================================================================
    // CHỈ SỐ ĐO LƯỜNG CHẾ ĐỘ KẾT NỐI TRỰC TIẾP (CONNECT METRICS)
    // =========================================================================

    public record LiveConnectMetricsSnapshot(
            int currentOnlineUsers,
            int currentQueuedUsers,
            int currentActiveSessions,
            int totalProposalsCreated,
            int totalProposalsAcceptedByBoth,
            int totalProposalsDeclinedOrExpired,
            double proposalAcceptanceRate,
            double waitTimeP50Seconds,
            double waitTimeP95Seconds,
            double avgNotificationLatencyMs,
            double p95NotificationLatencyMs,
            int minMessagesThresholdN,
            int totalCompletedConnectedSessions,
            int conversationsAtLeastNCount,
            double conversationsAtLeastNRate,
            int ghostedSessionsCount,
            double ghostRate,
            int totalSessionsEndedEarlyOrReported,
            int totalSessionsMutualFriend,
            int doubleMatchViolationCount
    ) {}

    public LiveConnectMetricsSnapshot getMetricsSnapshot() {
        return executeOnActorSync(() -> {
            int props = totalProposalsCreated.get();
            int acc = totalProposalsAcceptedByBoth.get();
            double accRate = props > 0 ? (double) acc / props : 0.0;
            double p50 = computePercentile(recordedWaitSeconds, 50.0);
            double p95 = computePercentile(recordedWaitSeconds, 95.0);
            double avgLat = recordedNotificationLatenciesMs.isEmpty()
                    ? 0.0
                    : recordedNotificationLatenciesMs.stream().mapToDouble(Double::doubleValue).average().orElse(0.0);
            double p95Lat = computePercentile(recordedNotificationLatenciesMs, 95.0);

            int completedConn = totalCompletedConnectedSessions.get();
            int convGeN = totalConversationsGeNMessages.get();
            int ghostCnt = totalGhostedSessions.get();
            double convGeNRate = completedConn > 0 ? (double) convGeN / completedConn : 0.0;
            double ghostRatio = completedConn > 0 ? (double) ghostCnt / completedConn : 0.0;

            return new LiveConnectMetricsSnapshot(
                    countRealOnlineUsers(),
                    activeQueue.size(),
                    activeSessionsById.size(),
                    props,
                    acc,
                    totalProposalsDeclinedOrExpired.get(),
                    FeatureExtractor.round4(accRate),
                    FeatureExtractor.round4(p50),
                    FeatureExtractor.round4(p95),
                    FeatureExtractor.round4(avgLat),
                    FeatureExtractor.round4(p95Lat),
                    properties.getConnect().getMinMessagesForSubstantiveChat(),
                    completedConn,
                    convGeN,
                    FeatureExtractor.round4(convGeNRate),
                    ghostCnt,
                    FeatureExtractor.round4(ghostRatio),
                    totalSessionsEndedEarlyOrReported.get(),
                    totalSessionsMutualFriend.get(),
                    doubleMatchViolationCount.get()
            );
        });
    }

    public static double computePercentile(List<Double> values, double percentile) {
        if (values == null || values.isEmpty()) return 0.0;
        List<Double> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        int idx = (int) Math.ceil((percentile / 100.0) * sorted.size()) - 1;
        idx = Math.max(0, Math.min(sorted.size() - 1, idx));
        return sorted.get(idx);
    }

    @PreDestroy
    public void shutdownActor() {
        running = false;
        if (tickTriggerExecutor != null) {
            tickTriggerExecutor.shutdownNow();
        }
        if (actorThread != null) {
            actorThread.interrupt();
        }
    }
}
