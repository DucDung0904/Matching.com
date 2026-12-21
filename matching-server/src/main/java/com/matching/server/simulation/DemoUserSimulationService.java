package com.matching.server.simulation;

import com.matching.server.chat.ChatAuthorizationService;
import com.matching.server.chat.ChatBatchWriteService;
import com.matching.server.chat.ChatDtos;
import com.matching.server.chat.ChatDtos.ChatMessageDto;
import com.matching.server.chat.ChatDtos.ChatSyncUploadRequest;
import com.matching.server.chat.ChatDtos.SyncMessageItem;
import com.matching.server.chat.ChatExceptions.ChatForbiddenException;
import com.matching.server.config.DemoSimulationProperties;
import com.matching.server.config.MatchingProperties;
import com.matching.server.dto.AuthDtos;
import com.matching.server.dto.ExtendedProfileDtos.PreferenceDto;
import com.matching.server.dto.ExtendedProfileDtos.QuestionAnswerDto;
import com.matching.server.dto.ExtendedProfileDtos.UpdateExtendedProfileRequest;
import com.matching.server.dto.LiveConnectDtos.ConnectStatusResponse;
import com.matching.server.dto.SwipeDtos;
import com.matching.server.entity.*;
import com.matching.server.event.SimulationInteractionEvents.ChatMessagesPersistedEvent;
import com.matching.server.event.SimulationInteractionEvents.LiveConnectQueueJoinedEvent;
import com.matching.server.event.SimulationInteractionEvents.LiveConnectQueueLeftEvent;
import com.matching.server.event.SimulationInteractionEvents.LiveConnectSessionStateEvent;
import com.matching.server.event.SimulationInteractionEvents.UserSwipedEvent;
import com.matching.server.matching.connect.LiveConnectEngine;
import com.matching.server.matching.filter.HardFilterContext;
import com.matching.server.matching.filter.HardFilterService;
import com.matching.server.matching.model.ScoringContext;
import com.matching.server.matching.model.UserMatchingSnapshot;
import com.matching.server.matching.scoring.ScoringService;
import com.matching.server.matching.service.MatchingSnapshotLoader;
import com.matching.server.matching.service.MatchingSnapshotLoader.LoadedPopulationBundle;
import com.matching.server.repository.*;
import com.matching.server.service.MatchingAppService;
import com.matching.server.service.PeerRegistryService;
import com.matching.server.service.ProfileExtendedService;
import com.matching.server.simulation.DemoPersonaCatalog.DemoPersonaSpec;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/**
 * Dịch vụ mô phỏng 24 người dùng trực tuyến liên tục (Mức 2):
 * - Khởi tạo idempotent 24 persona đa dạng (12 Nam + 12 Nữ) và duy trì hiện diện Online 24/7 trong PeerRegistryService.
 * - Phản hồi Thích lại có chọn lọc theo điểm ScoringService P(persona -> user) và mở lời khi Match.
 * - Phản hồi Ghép nối trực tiếp (Live Connect) theo yêu cầu: chỉ ghép người dùng thật với persona tương thích nhất,
 *   tự động chấp nhận đề xuất, mở lời trong phiên và đồng ý Tiếp tục kết bạn khi tương thích đạt ngưỡng.
 * - Trả lời tin nhắn tiếng Việt theo ngữ cảnh qua luồng ghi lô chuẩn (không bao giờ log nội dung tin nhắn).
 */
@Service
@ConditionalOnProperty(name = "app.demo.simulation.enabled", havingValue = "true")
public class DemoUserSimulationService {

    private static final Logger log = LoggerFactory.getLogger(DemoUserSimulationService.class);

    private final DemoSimulationProperties props;
    private final MatchingProperties matchingProperties;
    private final UserRepository userRepository;
    private final PreferenceRepository preferenceRepository;
    private final QuestionnaireAnswerRepository questionnaireAnswerRepository;
    private final UserStatsRepository userStatsRepository;
    private final SwipeRepository swipeRepository;
    private final MatchRecordRepository matchRecordRepository;
    private final UserBlockRepository userBlockRepository;
    private final DailyPickRepository dailyPickRepository;
    private final ConnectSessionRepository connectSessionRepository;
    private final MatchingAppService matchingAppService;
    private final ProfileExtendedService profileExtendedService;
    private final PeerRegistryService peerRegistryService;
    private final MatchingSnapshotLoader matchingSnapshotLoader;
    private final HardFilterService hardFilterService;
    private final ScoringService scoringService;
    private final LiveConnectEngine liveConnectEngine;
    private final ChatAuthorizationService chatAuthorizationService;
    private final ChatBatchWriteService chatBatchWriteService;
    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;

    private final Map<Long, DemoPersonaSpec> personasByUserId = new ConcurrentHashMap<>();
    private final Map<Long, Long> pendingLiveConnectBotByRealUser = new ConcurrentHashMap<>();
    private final Map<Long, AtomicInteger> autoRepliesByConversation = new ConcurrentHashMap<>();
    private final Map<Long, ScheduledFuture<?>> pendingReplyTasksByConversation = new ConcurrentHashMap<>();

    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(2, r -> {
        Thread t = new Thread(r, "demo-sim-worker");
        t.setDaemon(true);
        return t;
    });

    private volatile boolean running = true;
    private ScheduledFuture<?> heartbeatFuture;

    public DemoUserSimulationService(
            DemoSimulationProperties props,
            MatchingProperties matchingProperties,
            UserRepository userRepository,
            PreferenceRepository preferenceRepository,
            QuestionnaireAnswerRepository questionnaireAnswerRepository,
            UserStatsRepository userStatsRepository,
            SwipeRepository swipeRepository,
            MatchRecordRepository matchRecordRepository,
            UserBlockRepository userBlockRepository,
            DailyPickRepository dailyPickRepository,
            ConnectSessionRepository connectSessionRepository,
            MatchingAppService matchingAppService,
            ProfileExtendedService profileExtendedService,
            PeerRegistryService peerRegistryService,
            MatchingSnapshotLoader matchingSnapshotLoader,
            HardFilterService hardFilterService,
            ScoringService scoringService,
            LiveConnectEngine liveConnectEngine,
            ChatAuthorizationService chatAuthorizationService,
            ChatBatchWriteService chatBatchWriteService,
            JdbcTemplate jdbcTemplate,
            PlatformTransactionManager transactionManager
    ) {
        this.props = props;
        this.matchingProperties = matchingProperties;
        this.userRepository = userRepository;
        this.preferenceRepository = preferenceRepository;
        this.questionnaireAnswerRepository = questionnaireAnswerRepository;
        this.userStatsRepository = userStatsRepository;
        this.swipeRepository = swipeRepository;
        this.matchRecordRepository = matchRecordRepository;
        this.userBlockRepository = userBlockRepository;
        this.dailyPickRepository = dailyPickRepository;
        this.connectSessionRepository = connectSessionRepository;
        this.matchingAppService = matchingAppService;
        this.profileExtendedService = profileExtendedService;
        this.peerRegistryService = peerRegistryService;
        this.matchingSnapshotLoader = matchingSnapshotLoader;
        this.hardFilterService = hardFilterService;
        this.scoringService = scoringService;
        this.liveConnectEngine = liveConnectEngine;
        this.chatAuthorizationService = chatAuthorizationService;
        this.chatBatchWriteService = chatBatchWriteService;
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    @EventListener(ApplicationReadyEvent.class)
    public synchronized void initializeSimulatedUsers() {
        if (!running) {
            return;
        }
        String domain = normalizeDomain(props.getEmailDomain());
        int newlyCreatedCount = 0;

        for (DemoPersonaSpec spec : DemoPersonaCatalog.all()) {
            try {
                Optional<User> existingOpt = userRepository.findByUsername(spec.username());
                Long userId;
                boolean createdNow = false;
                if (existingOpt.isEmpty()) {
                    AuthDtos.AuthResponse created = matchingAppService.register(new AuthDtos.RegisterRequest(
                            spec.username(),
                            spec.username() + "@" + domain,
                            props.getPersonaPassword(),
                            spec.displayName(),
                            spec.age(),
                            spec.gender(),
                            spec.preferredGender(),
                            spec.bio(),
                            String.join(",", spec.interestCodes()),
                            spec.avatarUrl()
                    ));
                    userId = created.userId();
                    createdNow = true;
                    newlyCreatedCount++;
                } else {
                    userId = existingOpt.get().getId();
                    syncExistingPersonaAvatarIfNeeded(userId, spec.avatarUrl());
                }

                boolean needsExtendedSync = createdNow
                        || preferenceRepository.findById(userId).isEmpty()
                        || questionnaireAnswerRepository.findByUserId(userId).size()
                                < ProfileExtendedService.CANONICAL_QUESTIONS.size();

                if (needsExtendedSync) {
                    applyFullExtendedProfile(userId, spec);
                }
                if (createdNow) {
                    initializePersonaStats(userId, spec.initialResponseRate());
                }

                personasByUserId.put(userId, spec);
                peerRegistryService.registerWebPresence(userId, "sim-session-" + userId);
            } catch (Exception ex) {
                log.warn("[DemoSimulation] Không thể khởi tạo persona {}: {}", spec.username(), ex.getMessage());
            }
        }

        if (newlyCreatedCount > 0 && props.isRefreshPendingDailyPicksOnBoot()) {
            refreshUndersizedDailyPicksForRealUsers();
        }

        startHeartbeatSchedulerIfNeeded();
        log.info("[DemoSimulation] Đã kích hoạt {} persona mô phỏng trực tuyến (tạo mới: {}, likeBack={}, liveConnect={}, chatReply={}).",
                personasByUserId.size(), newlyCreatedCount,
                props.isLikeBackEnabled(), props.isLiveConnectEnabled(), props.isChatReplyEnabled());
    }

    @PreDestroy
    public void shutdown() {
        running = false;
        if (heartbeatFuture != null) {
            heartbeatFuture.cancel(false);
        }
        pendingReplyTasksByConversation.values().forEach(f -> f.cancel(false));
        pendingReplyTasksByConversation.clear();
        scheduler.shutdownNow();
        for (Long uid : new ArrayList<>(personasByUserId.keySet())) {
            try {
                peerRegistryService.unregisterWebPresence(uid, "sim-session-" + uid);
            } catch (Exception ignored) {}
        }
    }

    public boolean isSimulatedUser(Long userId) {
        return userId != null && personasByUserId.containsKey(userId);
    }

    public Set<Long> getSimulatedUserIds() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(personasByUserId.keySet()));
    }

    /**
     * Xóa sạch toàn bộ tài khoản mô phỏng theo hậu tố email riêng, hoàn toàn không chạm tới người dùng thật.
     */
    public synchronized int purgeAllSimulatedUsers() {
        pendingReplyTasksByConversation.values().forEach(f -> f.cancel(false));
        pendingReplyTasksByConversation.clear();
        pendingLiveConnectBotByRealUser.clear();
        autoRepliesByConversation.clear();

        String suffix = "@" + normalizeDomain(props.getEmailDomain());
        List<User> simUsers = userRepository.findByEmailEndingWithIgnoreCase(suffix);
        int deleted = 0;
        for (User u : simUsers) {
            try {
                personasByUserId.remove(u.getId());
                matchingAppService.deleteAccount(u.getId());
                deleted++;
            } catch (Exception ex) {
                log.warn("[DemoSimulation] Lỗi khi dọn user mô phỏng userId={}: {}", u.getId(), ex.getMessage());
            }
        }
        log.info("[DemoSimulation] Đã dọn sạch {} tài khoản mô phỏng ({}).", deleted, suffix);
        return deleted;
    }

    // =========================================================================
    // PHẢN ỨNG MỨC 2.1: THÍCH LẠI CÓ CHỌN LỌC & MỞ LỜI SAU KHI MATCH
    // =========================================================================

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onUserSwiped(UserSwipedEvent event) {
        if (!running || !props.isLikeBackEnabled() || event == null) {
            return;
        }
        if (!event.liked() || event.matched()) {
            return;
        }
        Long realUserId = event.swiperId();
        Long botId = event.targetId();
        if (isSimulatedUser(realUserId) || !isSimulatedUser(botId)) {
            return;
        }

        long delayMs = randomDelayBetween(props.getLikeBackDelayMinMs(), props.getLikeBackDelayMaxMs());
        scheduleAfterDelay(delayMs, () -> reactToLikeFromRealUser(realUserId, botId));
    }

    private void reactToLikeFromRealUser(Long realUserId, Long botId) {
        if (!running || !isSimulatedUser(botId)) {
            return;
        }
        try {
            if (liveConnectEngine.isPairInActiveSession(realUserId, botId)) {
                return;
            }
            if (userBlockRepository.findBlockedPartnerIdsBidirectional(botId).contains(realUserId)) {
                return;
            }
            if (matchRecordRepository.findBetweenUsers(realUserId, botId).isPresent()) {
                return;
            }
            if (swipeRepository.findBySwiperIdAndTargetId(botId, realUserId).isPresent()) {
                return;
            }

            LoadedPopulationBundle bundle = matchingSnapshotLoader.loadPopulationBundle(Set.of(), Map.of());
            UserMatchingSnapshot botSnap = bundle.snapshotsByUserId().get(botId);
            UserMatchingSnapshot realSnap = bundle.snapshotsByUserId().get(realUserId);
            if (botSnap == null || realSnap == null) {
                return;
            }

            if (!hardFilterService.passesReciprocalDemographicFilter(botSnap, realSnap)) {
                matchingAppService.swipe(botId, new SwipeDtos.SwipeRequest(realUserId, false));
                return;
            }

            double pBotToReal = scoringService.scoreOneWay(botSnap, realSnap, bundle.scoringContext());
            boolean acceptLike = pBotToReal >= props.getLikeBackThreshold();
            SwipeDtos.SwipeResponse swipeResp = matchingAppService.swipe(
                    botId,
                    new SwipeDtos.SwipeRequest(realUserId, acceptLike)
            );
            log.info("[DemoSimulation] Persona {} phản hồi Swipe {} đối với userId={} (pBotToReal={})",
                    botId, acceptLike ? "LIKE" : "SKIP", realUserId, pBotToReal);

            if (acceptLike && swipeResp.matched() && props.isChatReplyEnabled()) {
                long chatDelay = randomDelayBetween(props.getChatReplyDelayMinMs(), props.getChatReplyDelayMaxMs());
                scheduleAfterDelay(chatDelay, () -> sendOpeningChatMessageSafe(botId, realUserId, false));
            }
        } catch (Exception ex) {
            log.warn("[DemoSimulation] Lỗi phản hồi Like cho cặp (real={}, bot={}): {}",
                    realUserId, botId, ex.getMessage());
        }
    }

    // =========================================================================
    // PHẢN ỨNG MỨC 2.2: GHÉP NỐI TRỰC TIẾP (LIVE CONNECT) THEO YÊU CẦU
    // =========================================================================

    @EventListener
    public void onLiveConnectQueueJoined(LiveConnectQueueJoinedEvent event) {
        if (!running || !props.isLiveConnectEnabled() || event == null || event.userId() == null) {
            return;
        }
        Long realUserId = event.userId();
        if (isSimulatedUser(realUserId)) {
            return;
        }

        long joinDelay = Math.max(50L, props.getLiveConnectJoinDelayMs());
        scheduleAfterDelay(joinDelay, () -> tryJoinBestSimulatedPartnerForRealUser(realUserId));
    }

    @EventListener
    public void onLiveConnectQueueLeft(LiveConnectQueueLeftEvent event) {
        if (!running || event == null || event.userId() == null) {
            return;
        }
        Long botId = pendingLiveConnectBotByRealUser.remove(event.userId());
        if (botId != null && isSimulatedUser(botId)) {
            scheduleAfterDelay(50L, () -> leaveQueueIfBotStillQueued(botId));
        }
    }

    @EventListener
    public void onLiveConnectSessionState(LiveConnectSessionStateEvent event) {
        if (!running || !props.isLiveConnectEnabled() || event == null) {
            return;
        }
        Long u1 = event.user1Id();
        Long u2 = event.user2Id();
        boolean sim1 = isSimulatedUser(u1);
        boolean sim2 = isSimulatedUser(u2);
        if (!sim1 && !sim2) {
            return;
        }

        if (sim1 && sim2) {
            // Phòng vệ tuyệt đối: không bao giờ để hai persona tự ghép với nhau
            scheduleAfterDelay(20L, () -> {
                safeDeclineOrLeaveBot(u1, event.sessionId());
                safeDeclineOrLeaveBot(u2, event.sessionId());
            });
            return;
        }

        Long botId = sim1 ? u1 : u2;
        Long realId = sim1 ? u2 : u1;
        String kind = event.eventKind() != null ? event.eventKind().toUpperCase(Locale.ROOT) : "";

        switch (kind) {
            case "PROPOSED" -> {
                pendingLiveConnectBotByRealUser.remove(realId, botId);
                long acceptDelay = Math.max(50L, props.getLiveConnectAcceptDelayMs());
                scheduleAfterDelay(acceptDelay, () -> safeAcceptProposal(botId, event.sessionId()));
            }
            case "CONNECTED" -> {
                if (props.isChatReplyEnabled()) {
                    long msgDelay = Math.max(80L, props.getChatReplyDelayMinMs());
                    scheduleAfterDelay(msgDelay, () -> sendOpeningChatMessageSafe(botId, realId, true));
                }
            }
            case "END_CHOICE_PENDING" -> {
                if ("CONTINUE_FRIEND".equalsIgnoreCase(event.choice()) && Objects.equals(event.actorUserId(), realId)) {
                    long replyDelay = Math.max(50L, props.getLiveConnectAcceptDelayMs());
                    scheduleAfterDelay(replyDelay, () -> respondToContinueFriendChoice(botId, event.sessionId(), event.compatibilityScore()));
                }
            }
            default -> {
                // ENDED / CANCELLED / EXPIRED -> bảo đảm persona rời hàng đợi ngay nếu vừa được trả lại hàng đợi
                pendingLiveConnectBotByRealUser.remove(realId, botId);
                scheduleAfterDelay(50L, () -> leaveQueueIfBotStillQueued(botId));
            }
        }
    }

    private void tryJoinBestSimulatedPartnerForRealUser(Long realUserId) {
        if (!running || !props.isLiveConnectEnabled()) {
            return;
        }
        try {
            ConnectStatusResponse currentStatus = liveConnectEngine.getCurrentStatus(realUserId);
            if (!"QUEUED".equalsIgnoreCase(currentStatus.userState())) {
                return;
            }

            Set<Long> activeUsers = new HashSet<>();
            for (ConnectSession active : connectSessionRepository.findAllActiveSessions()) {
                activeUsers.add(active.getUser1Id());
                activeUsers.add(active.getUser2Id());
            }

            LocalDateTime since24h = LocalDateTime.now().minusHours(
                    Math.max(1, matchingProperties.getHardFilter().getConnectPairCooldownHours()));
            Map<String, LocalDateTime> recentConnectPairs = new HashMap<>();
            for (ConnectSession recent : connectSessionRepository.findSessionsProposedSince(since24h)) {
                if ("CONNECTED".equalsIgnoreCase(recent.getStatus())
                        || "ENDED".equalsIgnoreCase(recent.getStatus())
                        || "CANCELLED".equalsIgnoreCase(recent.getStatus())) {
                    String key = HardFilterContext.symmetricPairKey(recent.getUser1Id(), recent.getUser2Id());
                    recentConnectPairs.merge(key, recent.getProposedAt(),
                            (a, b) -> a.isAfter(b) ? a : b);
                }
            }

            LoadedPopulationBundle bundle = matchingSnapshotLoader.loadPopulationBundle(activeUsers, recentConnectPairs);
            UserMatchingSnapshot rawRealSnap = bundle.snapshotsByUserId().get(realUserId);
            if (rawRealSnap == null) {
                return;
            }
            UserMatchingSnapshot realSnapOnline = withOnlineFlagTrue(rawRealSnap);
            double minThreshold = matchingProperties.getConnect().getThetaMin();

            Long bestBotId = null;
            double bestScore = -1.0;

            for (Long botId : personasByUserId.keySet()) {
                if (activeUsers.contains(botId)) {
                    continue;
                }
                ConnectStatusResponse botStatus = liveConnectEngine.getCurrentStatus(botId);
                if (!isIdleLikeStatus(botStatus.userState())) {
                    continue;
                }
                UserMatchingSnapshot botSnap = bundle.snapshotsByUserId().get(botId);
                if (botSnap == null || !botSnap.isOnlineNow()) {
                    continue;
                }
                if (!hardFilterService.passesLiveConnectFilter(realSnapOnline, botSnap, bundle.hardFilterContext())) {
                    continue;
                }

                double scoreS = scoringService.scorePair(realSnapOnline, botSnap, bundle.scoringContext()).scoreS();
                if (scoreS >= minThreshold && scoreS > bestScore) {
                    bestScore = scoreS;
                    bestBotId = botId;
                }
            }

            if (bestBotId == null) {
                return;
            }

            // Kiểm tra lại một lần nữa ngay trước khi đưa bot vào hàng đợi
            if (!"QUEUED".equalsIgnoreCase(liveConnectEngine.getCurrentStatus(realUserId).userState())) {
                return;
            }

            Long chosenBotId = bestBotId;
            pendingLiveConnectBotByRealUser.put(realUserId, chosenBotId);
            liveConnectEngine.joinQueue(
                    chosenBotId,
                    "sim-lc-" + realUserId + "-" + chosenBotId + "-" + System.currentTimeMillis()
            );

            long safetyDelayMs = (Math.max(5L, matchingProperties.getConnect().getMaxWaitSeconds()) + 5L) * 1000L;
            scheduleAfterDelay(safetyDelayMs, () -> leaveQueueIfBotStillQueued(chosenBotId));

            log.info("[DemoSimulation] Đưa persona {} vào hàng đợi Live Connect hỗ trợ userId={} (S={}).",
                    chosenBotId, realUserId, bestScore);
        } catch (Exception ex) {
            log.warn("[DemoSimulation] Lỗi khi chọn persona Live Connect cho userId={}: {}", realUserId, ex.getMessage());
        }
    }

    private void safeAcceptProposal(Long botId, Long sessionId) {
        if (!running || !isSimulatedUser(botId)) return;
        try {
            ConnectStatusResponse status = liveConnectEngine.getCurrentStatus(botId);
            if ("PROPOSED".equalsIgnoreCase(status.userState())
                    && status.activeSession() != null
                    && Objects.equals(status.activeSession().sessionId(), sessionId)) {
                liveConnectEngine.acceptProposal(botId, sessionId, "sim-acc-" + sessionId);
            }
        } catch (Exception ex) {
            log.warn("[DemoSimulation] Lỗi acceptProposal cho bot={}, session={}: {}", botId, sessionId, ex.getMessage());
        }
    }

    private void respondToContinueFriendChoice(Long botId, Long sessionId, double compatibilityScore) {
        if (!running || !isSimulatedUser(botId)) return;
        try {
            ConnectStatusResponse status = liveConnectEngine.getCurrentStatus(botId);
            if (!"CONNECTED".equalsIgnoreCase(status.userState())
                    || status.activeSession() == null
                    || !Objects.equals(status.activeSession().sessionId(), sessionId)) {
                return;
            }
            if (compatibilityScore >= props.getLiveConnectContinueThreshold()) {
                liveConnectEngine.endSession(botId, sessionId, "CONTINUE_FRIEND", null, null, "sim-cont-" + sessionId);
            } else {
                liveConnectEngine.endSession(botId, sessionId, "END", "NOT_COMPATIBLE", null, "sim-end-" + sessionId);
            }
        } catch (Exception ex) {
            log.warn("[DemoSimulation] Lỗi phản hồi CONTINUE_FRIEND cho bot={}, session={}: {}", botId, sessionId, ex.getMessage());
        }
    }

    private void safeDeclineOrLeaveBot(Long botId, Long sessionId) {
        if (!isSimulatedUser(botId)) return;
        try {
            ConnectStatusResponse status = liveConnectEngine.getCurrentStatus(botId);
            if ("PROPOSED".equalsIgnoreCase(status.userState()) && status.activeSession() != null) {
                liveConnectEngine.declineProposal(botId, status.activeSession().sessionId(), "sim-dec-" + sessionId);
            }
        } catch (Exception ignored) {}
        leaveQueueIfBotStillQueued(botId);
    }

    private void leaveQueueIfBotStillQueued(Long botId) {
        if (!running || !isSimulatedUser(botId)) return;
        try {
            ConnectStatusResponse status = liveConnectEngine.getCurrentStatus(botId);
            if ("QUEUED".equalsIgnoreCase(status.userState())) {
                liveConnectEngine.leaveQueue(botId);
            }
        } catch (Exception ignored) {}
    }

    private boolean isIdleLikeStatus(String status) {
        if (status == null) return true;
        String upper = status.toUpperCase(Locale.ROOT);
        return !"QUEUED".equals(upper) && !"PROPOSED".equals(upper) && !"CONNECTED".equals(upper);
    }

    // =========================================================================
    // PHẢN ỨNG MỨC 2.3: TRẢ LỜI TIN NHẮN TIẾNG VIỆT THEO NGỮ CẢNH
    // =========================================================================

    @EventListener
    public void onChatMessagesPersisted(ChatMessagesPersistedEvent event) {
        if (!running || !props.isChatReplyEnabled() || event == null || event.messages() == null || event.messages().isEmpty()) {
            return;
        }
        Long realSenderId = event.senderId();
        Long botId = event.recipientId();
        if (isSimulatedUser(realSenderId) || !isSimulatedUser(botId)) {
            return;
        }

        ChatMessageDto latestRelevant = null;
        for (ChatMessageDto msg : event.messages()) {
            if (msg.type() == ChatDtos.MSG_TYPE_TEXT
                    || msg.type() == ChatDtos.MSG_TYPE_HEART
                    || msg.type() == ChatDtos.MSG_TYPE_IMAGE
                    || msg.type() == ChatDtos.MSG_TYPE_FILE) {
                latestRelevant = msg;
            }
        }
        if (latestRelevant == null) {
            return;
        }

        Long convId = event.conversationId();
        AtomicInteger counter = autoRepliesByConversation.computeIfAbsent(convId, k -> new AtomicInteger(0));
        if (counter.get() >= Math.max(1, props.getChatMaxAutoRepliesPerConversation())) {
            return;
        }

        String incomingPreview = extractIncomingTextForMatching(latestRelevant);
        long delayMs = randomDelayBetween(props.getChatReplyDelayMinMs(), props.getChatReplyDelayMaxMs());

        ScheduledFuture<?> previous = pendingReplyTasksByConversation.get(convId);
        if (previous != null) {
            previous.cancel(false);
        }

        ScheduledFuture<?> nextTask = scheduler.schedule(
                () -> sendContextualReplySafe(botId, realSenderId, convId, incomingPreview),
                delayMs,
                TimeUnit.MILLISECONDS
        );
        pendingReplyTasksByConversation.put(convId, nextTask);
    }

    private void sendOpeningChatMessageSafe(Long botId, Long realUserId, boolean liveConnectMode) {
        if (!running || !isSimulatedUser(botId)) {
            return;
        }
        DemoPersonaSpec spec = personasByUserId.get(botId);
        if (spec == null) {
            return;
        }
        try {
            chatAuthorizationService.assertCanCommunicate(botId, realUserId);
            Map<Long, UserMatchingSnapshot> snaps = matchingSnapshotLoader.loadSnapshotsForUsers(List.of(botId, realUserId));
            UserMatchingSnapshot botSnap = snaps.get(botId);
            UserMatchingSnapshot realSnap = snaps.get(realUserId);
            List<String> sharedVi = extractSharedInterestsVi(botSnap, realSnap);
            String partnerName = realSnap != null ? realSnap.getDisplayName() : null;

            String greeting = DemoReplyGenerator.buildOpeningGreeting(spec, partnerName, sharedVi, liveConnectMode);
            submitBotMessage(botId, realUserId, null, greeting);
        } catch (ChatForbiddenException ignored) {
            // Hội thoại đã đóng hoặc đã chặn hai chiều -> dừng âm thầm
        } catch (Exception ex) {
            log.warn("[DemoSimulation] Không thể gửi lời chào từ bot={} tới user={}: {}",
                    botId, realUserId, ex.getMessage());
        }
    }

    private void sendContextualReplySafe(Long botId, Long realUserId, Long convId, String incomingText) {
        pendingReplyTasksByConversation.remove(convId);
        if (!running || !isSimulatedUser(botId)) {
            return;
        }
        DemoPersonaSpec spec = personasByUserId.get(botId);
        if (spec == null) {
            return;
        }

        try {
            chatAuthorizationService.assertCanCommunicate(botId, realUserId);

            AtomicInteger counter = autoRepliesByConversation.computeIfAbsent(convId, k -> new AtomicInteger(0));
            int limit = Math.max(1, props.getChatMaxAutoRepliesPerConversation());
            int turnIdx = counter.getAndIncrement();
            if (turnIdx >= limit) {
                counter.decrementAndGet();
                return;
            }

            Map<Long, UserMatchingSnapshot> snaps = matchingSnapshotLoader.loadSnapshotsForUsers(List.of(botId, realUserId));
            List<String> sharedVi = extractSharedInterestsVi(snaps.get(botId), snaps.get(realUserId));

            String replyText = DemoReplyGenerator.buildContextualReply(spec, sharedVi, incomingText, turnIdx);
            submitBotMessage(botId, realUserId, convId, replyText);
        } catch (ChatForbiddenException ignored) {
            // Đã unmatch, block hoặc hết phiên Live Connect
        } catch (Exception ex) {
            log.warn("[DemoSimulation] Lỗi gửi phản hồi chat cho convId={}, bot={}: {}",
                    convId, botId, ex.getMessage());
        }
    }

    private void submitBotMessage(Long botId, Long realUserId, Long conversationId, String body) {
        SyncMessageItem item = new SyncMessageItem(
                UUID.randomUUID().toString(),
                realUserId,
                conversationId,
                ChatDtos.MSG_TYPE_TEXT,
                body,
                null,
                null,
                null,
                null,
                System.currentTimeMillis()
        );
        chatBatchWriteService.submitSyncBatch(botId, new ChatSyncUploadRequest(List.of(item)));
    }

    // =========================================================================
    // KHỞI TẠO HỒ SƠ & DUY TRÌ HEARTBEAT ONLINE LIÊN TỤC
    // =========================================================================

    private void applyFullExtendedProfile(Long userId, DemoPersonaSpec spec) {
        List<QuestionAnswerDto> answers = new ArrayList<>();
        int count = ProfileExtendedService.CANONICAL_QUESTIONS.size();
        for (int i = 0; i < count; i++) {
            String qCode = ProfileExtendedService.CANONICAL_QUESTIONS.get(i).code();
            int val = i < spec.questionnaireAnswers().length ? spec.questionnaireAnswers()[i] : 3;
            int weight = i < spec.questionnaireWeights().length ? spec.questionnaireWeights()[i] : 2;
            answers.add(new QuestionAnswerDto(qCode, val, weight));
        }

        UpdateExtendedProfileRequest req = new UpdateExtendedProfileRequest(
                spec.displayName(),
                spec.age(),
                spec.gender(),
                spec.bio(),
                spec.avatarUrl(),
                spec.interestCodes(),
                new PreferenceDto(spec.preferredGender(), spec.minAge(), spec.maxAge(), spec.relationshipGoal()),
                answers
        );
        profileExtendedService.updateMyExtendedProfile(userId, req);
    }

    private void initializePersonaStats(Long userId, double responseRate) {
        transactionTemplate.executeWithoutResult(status ->
                userStatsRepository.findById(userId).ifPresent(stats -> {
                    stats.setResponseRate(responseRate);
                    stats.setLastOnlineAt(LocalDateTime.now());
                    stats.setUpdatedAt(LocalDateTime.now());
                    userStatsRepository.save(stats);
                })
        );
    }

    private void refreshUndersizedDailyPicksForRealUsers() {
        transactionTemplate.executeWithoutResult(status -> {
            LocalDate today = LocalDate.now();
            int targetPicks = Math.max(1, matchingProperties.getDaily().getPicksCount());
            Map<Long, List<DailyPick>> byUser = dailyPickRepository.findByPickDate(today).stream()
                    .collect(Collectors.groupingBy(DailyPick::getUserId));
            List<DailyPick> toDelete = new ArrayList<>();
            for (Map.Entry<Long, List<DailyPick>> entry : byUser.entrySet()) {
                if (personasByUserId.containsKey(entry.getKey())) {
                    continue;
                }
                List<DailyPick> list = entry.getValue();
                boolean allUntouched = list.stream().allMatch(dp ->
                        "PENDING".equalsIgnoreCase(dp.getStatus()) || "VIEWED".equalsIgnoreCase(dp.getStatus()));
                if (allUntouched && list.size() < targetPicks) {
                    toDelete.addAll(list);
                }
            }
            if (!toDelete.isEmpty()) {
                dailyPickRepository.deleteAll(toDelete);
                dailyPickRepository.flush();
                log.info("[DemoSimulation] Đã làm mới {} gợi ý ngày {} cho người dùng thật sau khi bổ sung 24 persona.",
                        toDelete.size(), today);
            }
        });
    }

    private void startHeartbeatSchedulerIfNeeded() {
        if (heartbeatFuture != null && !heartbeatFuture.isCancelled()) {
            return;
        }
        long intervalMs = Math.max(5000L, props.getHeartbeatIntervalMs());
        heartbeatFuture = scheduler.scheduleAtFixedRate(
                this::keepSimulatedUsersOnline,
                intervalMs,
                intervalMs,
                TimeUnit.MILLISECONDS
        );
    }

    private void keepSimulatedUsersOnline() {
        if (!running || personasByUserId.isEmpty()) {
            return;
        }
        try {
            List<Long> ids = new ArrayList<>(personasByUserId.keySet());
            for (Long uid : ids) {
                if (!peerRegistryService.hasActiveWebSession(uid)) {
                    peerRegistryService.registerWebPresence(uid, "sim-session-" + uid);
                }
            }
            String placeholders = String.join(",", Collections.nCopies(ids.size(), "?"));
            jdbcTemplate.update(
                    "UPDATE user_stats SET last_online_at = NOW(6), updated_at = NOW(6) WHERE user_id IN (" + placeholders + ")",
                    ids.toArray()
            );
        } catch (Exception ex) {
            log.warn("[DemoSimulation] Lỗi khi cập nhật heartbeat trực tuyến cho persona: {}", ex.getMessage());
        }
    }

    // =========================================================================
    // HÀM TIỆN ÍCH NỘI BỘ
    // =========================================================================

    private void scheduleAfterDelay(long delayMs, Runnable task) {
        if (!running) return;
        scheduler.schedule(() -> {
            if (!running) return;
            try {
                task.run();
            } catch (Exception ex) {
                log.warn("[DemoSimulation] Lỗi tác vụ mô phỏng nền: {}", ex.getMessage());
            }
        }, Math.max(0L, delayMs), TimeUnit.MILLISECONDS);
    }

    private long randomDelayBetween(long minMs, long maxMs) {
        long safeMin = Math.max(10L, minMs);
        long safeMax = Math.max(safeMin, maxMs);
        if (safeMin == safeMax) {
            return safeMin;
        }
        return ThreadLocalRandom.current().nextLong(safeMin, safeMax + 1L);
    }

    private List<String> extractSharedInterestsVi(UserMatchingSnapshot botSnap, UserMatchingSnapshot realSnap) {
        if (botSnap == null || realSnap == null) {
            return List.of();
        }
        List<String> shared = new ArrayList<>();
        for (String code : botSnap.getInterestCodes()) {
            if (realSnap.getInterestCodes().contains(code)) {
                String vi = botSnap.getInterestNamesViByCode().getOrDefault(
                        code, realSnap.getInterestNamesViByCode().getOrDefault(code, code));
                shared.add(vi);
            }
        }
        return shared;
    }

    private String extractIncomingTextForMatching(ChatMessageDto msg) {
        if (msg.type() == ChatDtos.MSG_TYPE_HEART) {
            return "làm quen";
        }
        if (msg.type() == ChatDtos.MSG_TYPE_IMAGE || msg.type() == ChatDtos.MSG_TYPE_FILE) {
            return "ảnh kỷ niệm";
        }
        return msg.body() != null ? msg.body() : "";
    }

    private UserMatchingSnapshot withOnlineFlagTrue(UserMatchingSnapshot s) {
        if (s.isOnlineNow()) {
            return s;
        }
        return new UserMatchingSnapshot(
                s.getUserId(), s.getUsername(), s.getDisplayName(), s.getAge(), s.getGender(),
                s.getBio(), s.getAvatarUrl(), s.getPreferredGender(), s.getMinAge(), s.getMaxAge(),
                s.getRelationshipGoal(), s.getInterestNamesViByCode(), s.getQuestionnaireAnswers(),
                s.getLastOnlineAt(), s.getResponseRate(), s.getProfileCompletion(), s.getUserCreatedAt(),
                true, s.getPhotoUrls()
        );
    }

    private void syncExistingPersonaAvatarIfNeeded(Long userId, String targetAvatarUrl) {
        if (userId == null || targetAvatarUrl == null || targetAvatarUrl.isBlank()) {
            return;
        }
        try {
            List<String> currentUrls = jdbcTemplate.query(
                    "SELECT avatar_url FROM profiles WHERE user_id = ?",
                    (rs, rowNum) -> rs.getString("avatar_url"),
                    userId
            );
            String current = currentUrls.isEmpty() ? null : currentUrls.get(0);
            if (!Objects.equals(current, targetAvatarUrl)) {
                jdbcTemplate.update(
                        "UPDATE profiles SET avatar_url = ?, updated_at = NOW() WHERE user_id = ?",
                        targetAvatarUrl,
                        userId
                );
            }
        } catch (Exception ex) {
            log.warn("[DemoSimulation] Không thể đồng bộ avatar mới cho persona userId={}: {}", userId, ex.getMessage());
        }
    }

    private String normalizeDomain(String rawDomain) {
        if (rawDomain == null || rawDomain.isBlank()) {
            return "sim.matching.local";
        }
        String d = rawDomain.trim();
        return d.startsWith("@") ? d.substring(1) : d;
    }
}
