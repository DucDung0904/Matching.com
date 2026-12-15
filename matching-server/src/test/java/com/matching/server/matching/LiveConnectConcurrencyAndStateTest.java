package com.matching.server.matching;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.matching.server.config.MatchingProperties;
import com.matching.server.dto.LiveConnectDtos.ConnectStatusResponse;
import com.matching.server.entity.ConnectSession;
import com.matching.server.entity.Gender;
import com.matching.server.entity.Impression;
import com.matching.server.entity.RelationshipGoal;
import com.matching.server.matching.connect.GreedyMaxWeightPairMatcher;
import com.matching.server.matching.connect.LiveConnectEngine;
import com.matching.server.matching.filter.HardFilterContext;
import com.matching.server.matching.filter.HardFilterService;
import com.matching.server.matching.model.ScoringContext;
import com.matching.server.matching.model.UserMatchingSnapshot;
import com.matching.server.matching.model.UserMatchingSnapshot.QuestionAnswerValue;
import com.matching.server.matching.scoring.FeatureExtractor;
import com.matching.server.matching.scoring.PriorWeightsScorer;
import com.matching.server.matching.service.MatchingSnapshotLoader;
import com.matching.server.matching.service.MatchingSnapshotLoader.LoadedPopulationBundle;
import com.matching.server.repository.ConnectSessionRepository;
import com.matching.server.repository.ImpressionRepository;
import com.matching.server.service.MatchingAppService;
import com.matching.server.service.PeerRegistryService;
import com.matching.server.service.ProfileExtendedService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Kiểm thử Bước 5 (Đặc tả Mục D & Mục E):
 * 1. Máy trạng thái QUEUED -> PROPOSED -> CONNECTED -> ENDED (hai pha chấp nhận).
 * 2. Khi PROPOSED bị một bên từ chối, bên còn lại quay về QUEUED và GIỮ NGUYÊN thời gian chờ đã tích lũy.
 * 3. Khi mất kết nối (Heartbeat lost) lúc đang PROPOSED hoặc CONNECTED, hệ thống tự động hủy/đóng phiên và trả người còn lại về hàng đợi.
 * 4. Kiểm thử ĐỒNG THỜI lặp lại (30 người dùng cùng vào hàng đợi / chấp nhận / từ chối trên 16 luồng song song):
 *    Chứng minh tuyệt đối KHÔNG CÓ NGƯỜI NÀO bị ghép đôi hai lần (doubleMatchViolationCount == 0).
 */
class LiveConnectConcurrencyAndStateTest {

    private MatchingProperties properties;
    private FeatureExtractor featureExtractor;
    private PriorWeightsScorer priorScorer;
    private HardFilterService hardFilterService;
    private GreedyMaxWeightPairMatcher pairMatcher;

    private MatchingSnapshotLoader snapshotLoader;
    private ConnectSessionRepository connectSessionRepository;
    private ImpressionRepository impressionRepository;
    private PeerRegistryService peerRegistryService;
    private ProfileExtendedService profileExtendedService;
    private MatchingAppService matchingAppService;
    private SimpMessagingTemplate messagingTemplate;

    private LiveConnectEngine engine;
    private Map<Long, UserMatchingSnapshot> testPopulation;
    private final AtomicLong sessionIdGenerator = new AtomicLong(100L);
    private final AtomicLong impressionIdGenerator = new AtomicLong(500L);

    @BeforeEach
    void setUp() {
        properties = new MatchingProperties();
        properties.getConnect().setTickIntervalMs(60_000L); // Tắt tự động tick nền để chủ động điều khiển tick trong test
        properties.getConnect().setTheta0(0.45);
        properties.getConnect().setThetaMin(0.35);
        properties.getConnect().setRateLimitActionsPerMinute(200);

        featureExtractor = new FeatureExtractor(properties);
        priorScorer = new PriorWeightsScorer(featureExtractor, properties);
        hardFilterService = new HardFilterService(properties);
        pairMatcher = new GreedyMaxWeightPairMatcher();

        snapshotLoader = mock(MatchingSnapshotLoader.class);
        connectSessionRepository = mock(ConnectSessionRepository.class);
        impressionRepository = mock(ImpressionRepository.class);
        peerRegistryService = mock(PeerRegistryService.class);
        profileExtendedService = mock(ProfileExtendedService.class);
        matchingAppService = mock(MatchingAppService.class);
        messagingTemplate = mock(SimpMessagingTemplate.class);

        when(connectSessionRepository.findAllActiveSessions()).thenReturn(Collections.emptyList());
        when(connectSessionRepository.findSessionsProposedSince(any())).thenReturn(Collections.emptyList());
        when(connectSessionRepository.save(any(ConnectSession.class))).thenAnswer(inv -> {
            ConnectSession cs = inv.getArgument(0);
            if (cs.getId() == null) {
                cs.setId(sessionIdGenerator.incrementAndGet());
            }
            return cs;
        });
        when(impressionRepository.save(any(Impression.class))).thenAnswer(inv -> {
            Impression imp = inv.getArgument(0);
            if (imp.getId() == null) {
                imp.setId(impressionIdGenerator.incrementAndGet());
            }
            return imp;
        });
        when(impressionRepository.findById(any())).thenReturn(Optional.empty());
        when(peerRegistryService.getAllPeers()).thenReturn(Collections.emptyList());

        LocalDateTime now = LocalDateTime.now();
        testPopulation = new LinkedHashMap<>();
        for (long uid = 1; uid <= 30; uid++) {
            testPopulation.put(uid, new UserMatchingSnapshot(
                    uid, "user" + uid, "User " + uid, 22, Gender.OTHER, "Bio", null,
                    Gender.ALL, 18, 35, RelationshipGoal.SERIOUS_DATING,
                    Map.of("coding", "Lập trình", "coffee", "Cà phê", "music", "Âm nhạc"),
                    Map.of("q_weekend", new QuestionAnswerValue(4, 2)),
                    now, 0.85, 0.90, now.minusDays(5), true
            ));
        }

        when(snapshotLoader.loadPopulationBundle(any(), any())).thenAnswer(inv -> {
            @SuppressWarnings("unchecked")
            Set<Long> activeUsers = (Set<Long>) inv.getArgument(0);
            @SuppressWarnings("unchecked")
            Map<String, LocalDateTime> recentPairs = (Map<String, LocalDateTime>) inv.getArgument(1);

            ScoringContext sCtx = new ScoringContext(
                    ScoringContext.computeIdfMap(testPopulation.values()), Map.of(), LocalDateTime.now()
            );
            HardFilterContext hCtx = new HardFilterContext(
                    testPopulation.size(), Set.of(), Set.of(), Set.of(), Map.of(),
                    activeUsers, recentPairs, LocalDateTime.now()
            );
            return new LoadedPopulationBundle(testPopulation, sCtx, hCtx);
        });

        engine = new LiveConnectEngine(
                snapshotLoader,
                hardFilterService,
                priorScorer,
                pairMatcher,
                connectSessionRepository,
                impressionRepository,
                peerRegistryService,
                profileExtendedService,
                matchingAppService,
                messagingTemplate,
                properties,
                new ObjectMapper()
        );
        engine.setBypassPeerRegistryOnlineCheckForTest(true);
        engine.startActorLoop();
    }

    @AfterEach
    void tearDown() {
        if (engine != null) {
            engine.shutdownActor();
        }
    }

    @Test
    void testTwoPhaseStateMachineAndPreservedWaitTimeWhenPartnerDeclines() throws Exception {
        // User 1 vào hàng đợi trước và chờ 120ms để tích lũy thời gian chờ
        ConnectStatusResponse s1Join = engine.joinQueue(1L, "join-1");
        assertEquals("QUEUED", s1Join.userState());
        Thread.sleep(120);

        // User 2 vào hàng đợi -> Kích hoạt ghép cặp ngay lập tức sang PROPOSED
        ConnectStatusResponse s2Join = engine.joinQueue(2L, "join-2");
        assertEquals("PROPOSED", s2Join.userState());
        assertNotNull(s2Join.activeSession());

        Long sessionId = s2Join.activeSession().sessionId();
        ConnectStatusResponse s1Proposed = engine.getCurrentStatus(1L);
        assertEquals("PROPOSED", s1Proposed.userState());
        assertEquals(sessionId, s1Proposed.activeSession().sessionId());

        // User 1 bấm Chấp nhận (nhưng User 2 chưa bấm -> vẫn ở trạng thái PROPOSED)
        ConnectStatusResponse s1Acc = engine.acceptProposal(1L, sessionId, "acc-1");
        assertEquals("PROPOSED", s1Acc.userState());
        assertTrue(s1Acc.activeSession().myAccepted());
        assertFalse(s1Acc.activeSession().partnerAccepted());

        // Bấm Chấp nhận lần 2 với cùng idempotencyKey -> không lỗi, giữ nguyên trạng thái
        ConnectStatusResponse s1AccDup = engine.acceptProposal(1L, sessionId, "acc-1");
        assertEquals(sessionId, s1AccDup.activeSession().sessionId());

        // User 2 bấm Từ chối -> User 2 về IDLE, còn User 1 QUAY LẠI HÀNG ĐỢI VÀ GIỮ NGUYÊN THỜI GIAN CHỜ
        ConnectStatusResponse s2Dec = engine.declineProposal(2L, sessionId, "dec-2");
        assertEquals("IDLE", s2Dec.userState());

        ConnectStatusResponse s1Returned = engine.getCurrentStatus(1L);
        assertEquals("QUEUED", s1Returned.userState(), "Người còn lại phải được trả về hàng đợi QUEUED");

        // Bây giờ User 3 vào hàng đợi -> Ghép với User 1 -> Cả hai cùng bấm Chấp nhận -> CONNECTED -> ENDED
        ConnectStatusResponse s3Join = engine.joinQueue(3L, "join-3");
        assertEquals("PROPOSED", s3Join.userState());
        Long session2Id = s3Join.activeSession().sessionId();

        engine.acceptProposal(1L, session2Id, "acc-1-s2");
        ConnectStatusResponse connectedState = engine.acceptProposal(3L, session2Id, "acc-3-s2");
        assertEquals("CONNECTED", connectedState.userState());

        ConnectStatusResponse endedState = engine.endSession(1L, session2Id, "END", null, "end-1");
        assertEquals("ENDED", endedState.userState());
    }

    @Test
    void testHeartbeatLossDuringProposedAndConnectedRecoversCleanly() {
        engine.joinQueue(1L, null);
        ConnectStatusResponse proposed = engine.joinQueue(2L, null);
        assertEquals("PROPOSED", proposed.userState());
        Long session1Id = proposed.activeSession().sessionId();

        // Giả lập User 2 bị mất kết nối mạng (UDP Heartbeat timeout) khi đang ở trạng thái PROPOSED
        engine.onUserHeartbeatLost(2L);
        engine.triggerMatchingTickForTest();

        // User 1 phải tự động được trả về QUEUED mà không bị treo phiên!
        ConnectStatusResponse u1AfterDrop = engine.getCurrentStatus(1L);
        assertEquals("QUEUED", u1AfterDrop.userState(), "Khi đối phương rớt mạng lúc PROPOSED, bên còn lại phải về QUEUED");

        // Tiếp theo User 3 vào ghép với User 1 và cả hai cùng CONNECTED
        ConnectStatusResponse prop2 = engine.joinQueue(3L, null);
        Long session2Id = prop2.activeSession().sessionId();
        engine.acceptProposal(1L, session2Id, null);
        engine.acceptProposal(3L, session2Id, null);
        assertEquals("CONNECTED", engine.getCurrentStatus(1L).userState());

        // Giả lập User 3 bị rớt mạng lúc đang CONNECTED -> Phiên của User 1 chuyển sang ENDED với lý do PARTNER_DISCONNECTED
        engine.onUserHeartbeatLost(3L);
        ConnectStatusResponse u1Ended = engine.getCurrentStatus(1L);
        assertEquals("ENDED", u1Ended.userState());
        assertEquals("PARTNER_DISCONNECTED", u1Ended.activeSession().endReason());
    }

    @Test
    void testHighConcurrencyStressProvesZeroDoubleMatches() throws Exception {
        int numUsers = 30;
        int numRounds = 4;
        ExecutorService pool = Executors.newFixedThreadPool(16);

        for (int round = 1; round <= numRounds; round++) {
            final int r = round;
            CountDownLatch startGun = new CountDownLatch(1);
            List<Future<?>> futures = new ArrayList<>();

            // 30 người dùng đồng thời bấm vào hàng đợi cùng 1 micro-giây
            for (long uid = 1; uid <= numUsers; uid++) {
                final long userId = uid;
                futures.add(pool.submit(() -> {
                    try {
                        startGun.await();
                        engine.joinQueue(userId, "round-" + r + "-u-" + userId);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                    }
                }));
            }
            startGun.countDown();
            for (Future<?> f : futures) {
                f.get(10, TimeUnit.SECONDS);
            }

            engine.triggerMatchingTickForTest();

            // Kiểm tra bất biến: tại bất kỳ thời điểm nào, mỗi user chỉ xuất hiện trong TỐI ĐA 1 phiên PROPOSED/CONNECTED
            Map<Long, Set<Long>> usersPerSession = new HashMap<>();
            Set<Long> allAssignedUsers = new HashSet<>();

            for (long uid = 1; uid <= numUsers; uid++) {
                ConnectStatusResponse st = engine.getCurrentStatus(uid);
                if ("PROPOSED".equals(st.userState()) || "CONNECTED".equals(st.userState())) {
                    assertNotNull(st.activeSession());
                    Long sid = st.activeSession().sessionId();
                    Long partnerId = st.activeSession().partner().userId();
                    assertNotEquals(uid, partnerId, "Không bao giờ được tự ghép với chính mình");

                    usersPerSession.computeIfAbsent(sid, k -> new HashSet<>()).add(uid);
                    assertTrue(allAssignedUsers.add(uid),
                            "User " + uid + " xuất hiện trùng lặp trong nhiều trạng thái ở vòng " + r);
                }
            }

            for (Map.Entry<Long, Set<Long>> entry : usersPerSession.entrySet()) {
                assertEquals(2, entry.getValue().size(),
                        "Phiên #" + entry.getKey() + " phải có đúng 2 người (không được ghép 3 người vào 1 phiên)");
            }

            // Đồng thời cho các cặp chấp nhận hoặc kết thúc để chuẩn bị cho vòng tiếp theo
            List<Future<?>> endFutures = new ArrayList<>();
            for (long uid = 1; uid <= numUsers; uid++) {
                final long userId = uid;
                endFutures.add(pool.submit(() -> {
                    ConnectStatusResponse st = engine.getCurrentStatus(userId);
                    if (st.activeSession() != null && "PROPOSED".equals(st.userState())) {
                        if (userId % 3 == 0) {
                            engine.declineProposal(userId, st.activeSession().sessionId(), null);
                        } else {
                            engine.acceptProposal(userId, st.activeSession().sessionId(), null);
                        }
                    }
                    ConnectStatusResponse st2 = engine.getCurrentStatus(userId);
                    if (st2.activeSession() != null && "CONNECTED".equals(st2.userState())) {
                        engine.endSession(userId, st2.activeSession().sessionId(), "END", null, null);
                    }
                    engine.leaveQueue(userId);
                }));
            }
            for (Future<?> f : endFutures) {
                f.get(10, TimeUnit.SECONDS);
            }
        }

        pool.shutdownNow();
        LiveConnectEngine.LiveConnectMetricsSnapshot metrics = engine.getMetricsSnapshot();
        assertEquals(0, metrics.doubleMatchViolationCount(),
                "Số lần một người bị ghép đôi hai lần (doubleMatchViolationCount) PHẢI BẰNG 0 tuyệt đối!");
        assertTrue(metrics.totalProposalsCreated() > 0);
    }
}
