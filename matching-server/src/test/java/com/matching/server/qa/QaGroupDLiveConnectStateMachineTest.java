package com.matching.server.qa;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.matching.server.config.MatchingProperties;
import com.matching.server.dto.LiveConnectDtos.ConnectStatusResponse;
import com.matching.server.dto.MatchDto;
import com.matching.server.dto.SwipeDtos;
import com.matching.server.entity.*;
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

import java.lang.reflect.Field;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * NHÓM KIỂM THỬ D: CHẾ ĐỘ KẾT NỐI TRỰC TIẾP - MÁY TRẠNG THÁI, NGƯỠNG ĐỘNG, CHỐNG BỎ ĐÓI & CHUYỂN TRẠNG THÁI BẤT HỢP LỆ
 */
class QaGroupDLiveConnectStateMachineTest {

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

    private Map<Long, UserMatchingSnapshot> pop;
    private Set<String> blockedPairs;
    private Set<String> matchedPairs;
    private Set<String> directedLikes;
    private List<ConnectSession> persistedSessions;
    private Map<Long, Impression> savedImpressions;
    private final AtomicLong sidGen = new AtomicLong(1000L);
    private final AtomicLong impGen = new AtomicLong(5000L);

    @BeforeEach
    void setUp() {
        properties = new MatchingProperties();
        properties.getConnect().setTickIntervalMs(60_000L);
        properties.getConnect().setTheta0(0.65);
        properties.getConnect().setThetaMin(0.40);
        properties.getConnect().setGammaPerSecond(0.005);
        properties.getConnect().setBetaStarvation(0.30);
        properties.getConnect().setProposalTimeoutSeconds(10);
        properties.getConnect().setMaxWaitSeconds(120);
        properties.getConnect().setEarlyEndThresholdSeconds(30);
        properties.getConnect().setRateLimitActionsPerMinute(100);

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

        blockedPairs = new HashSet<>();
        matchedPairs = new HashSet<>();
        directedLikes = new HashSet<>();
        persistedSessions = new ArrayList<>();
        savedImpressions = new HashMap<>();

        when(connectSessionRepository.findAllActiveSessions()).thenReturn(Collections.emptyList());
        when(connectSessionRepository.findSessionsProposedSince(any())).thenAnswer(inv -> {
            LocalDateTime since = inv.getArgument(0);
            return persistedSessions.stream()
                    .filter(cs -> cs.getProposedAt() != null && !cs.getProposedAt().isBefore(since))
                    .toList();
        });
        when(connectSessionRepository.save(any(ConnectSession.class))).thenAnswer(inv -> {
            ConnectSession cs = inv.getArgument(0);
            if (cs.getId() == null) {
                cs.setId(sidGen.incrementAndGet());
                persistedSessions.add(cs);
            }
            return cs;
        });
        when(impressionRepository.save(any(Impression.class))).thenAnswer(inv -> {
            Impression imp = inv.getArgument(0);
            if (imp.getId() == null) imp.setId(impGen.incrementAndGet());
            savedImpressions.put(imp.getId(), imp);
            return imp;
        });
        when(impressionRepository.findById(any())).thenAnswer(inv -> Optional.ofNullable(savedImpressions.get(inv.getArgument(0))));
        when(peerRegistryService.getAllPeers()).thenReturn(Collections.emptyList());

        LocalDateTime now = LocalDateTime.now();
        pop = new LinkedHashMap<>();
        // Users 1..4: tương thích hoàn toàn (S cao ~0.95)
        for (long id = 1; id <= 4; id++) {
            pop.put(id, new UserMatchingSnapshot(
                    id, "high" + id, "High " + id, 23, Gender.OTHER, "Bio", null,
                    Gender.ALL, 18, 35, RelationshipGoal.SERIOUS_DATING,
                    Map.of("coding", "Code", "music", "Music"),
                    Map.of("q_weekend", new QuestionAnswerValue(4, 2)),
                    now, 0.90, 0.95, now.minusDays(10), true
            ));
        }
        // User 5 & User 6: điểm trung bình (~0.48 < theta0=0.65, nhưng > thetaMin=0.40) -> cần chờ mới mở ngưỡng!
        pop.put(5L, new UserMatchingSnapshot(
                5L, "med5", "Med 5", 23, Gender.MALE, "Bio", null,
                Gender.FEMALE, 18, 35, RelationshipGoal.SERIOUS_DATING,
                Map.of("coding", "Code", "hiking", "Hiking"),
                Map.of("q_weekend", new QuestionAnswerValue(2, 2)),
                now.minusHours(24), 0.30, 0.40, now.minusDays(10), true
        ));
        pop.put(6L, new UserMatchingSnapshot(
                6L, "med6", "Med 6", 23, Gender.FEMALE, "Bio", null,
                Gender.MALE, 18, 35, RelationshipGoal.SERIOUS_DATING,
                Map.of("hiking", "Hiking", "yoga", "Yoga"),
                Map.of("q_weekend", new QuestionAnswerValue(3, 2)),
                now.minusHours(24), 0.30, 0.40, now.minusDays(10), true
        ));
        // User 7: vi phạm lọc cứng với User 5 (cùng giới MALE)
        pop.put(7L, new UserMatchingSnapshot(
                7L, "incompat7", "Incompat 7", 23, Gender.MALE, "Bio", null,
                Gender.FEMALE, 18, 35, RelationshipGoal.SERIOUS_DATING,
                Map.of("coding", "Code", "music", "Music"),
                Map.of("q_weekend", new QuestionAnswerValue(4, 2)),
                now, 0.95, 1.0, now.minusDays(10), true
        ));

        when(snapshotLoader.loadPopulationBundle(any(), any())).thenAnswer(inv -> {
            @SuppressWarnings("unchecked") Set<Long> activeUsers = (Set<Long>) inv.getArgument(0);
            @SuppressWarnings("unchecked") Map<String, LocalDateTime> recentPairs = (Map<String, LocalDateTime>) inv.getArgument(1);
            ScoringContext sCtx = new ScoringContext(ScoringContext.computeIdfMap(pop.values()), Map.of(), LocalDateTime.now());
            HardFilterContext hCtx = new HardFilterContext(
                    pop.size(), blockedPairs, matchedPairs, directedLikes, Map.of(), activeUsers, recentPairs, LocalDateTime.now()
            );
            return new LoadedPopulationBundle(pop, sCtx, hCtx);
        });

        engine = new LiveConnectEngine(
                snapshotLoader, hardFilterService, priorScorer, pairMatcher,
                connectSessionRepository, impressionRepository, peerRegistryService,
                profileExtendedService, matchingAppService, messagingTemplate,
                properties, new ObjectMapper()
        );
        engine.setBypassPeerRegistryOnlineCheckForTest(true);
        engine.startActorLoop();
    }

    @AfterEach
    void tearDown() {
        if (engine != null) engine.shutdownActor();
    }

    @Test
    void testDynamicThresholdRelaxesOverWaitTimeButHardFilterNeverRelaxes() throws Exception {
        // User 5 và User 6 có S(5,6) ≈ 0.44 < theta0 (0.65) -> ban đầu KHÔNG được ghép
        engine.joinQueue(5L, null);
        ConnectStatusResponse s6Initial = engine.joinQueue(6L, null);
        assertEquals("QUEUED", s6Initial.userState(), "Ở t=0, S < theta0=0.65 nên chưa được ghép");

        // Backdate thời gian chờ của User 5 và 6 lên 60 giây -> theta = max(0.40, 0.65 - 0.005*60) = 0.40 -> PHẢI ghép!
        backdateQueuedEntry(5L, 60_000L);
        backdateQueuedEntry(6L, 60_000L);
        engine.triggerMatchingTickForTest();
        assertEquals("PROPOSED", engine.getCurrentStatus(5L).userState(), "Sau khi chờ 60s ngưỡng giảm còn 0.40 -> cặp (5,6) phải được ghép");

        // Dọn để thử trường hợp vi phạm lọc cứng (User 5 MALE seeking FEMALE vs User 7 MALE seeking FEMALE) chờ 115 giây (gần ngưỡng 120s)
        Long sid = engine.getCurrentStatus(5L).activeSession().sessionId();
        engine.declineProposal(6L, sid, null);
        engine.leaveQueue(5L);

        engine.joinQueue(5L, null);
        engine.joinQueue(7L, null);
        backdateQueuedEntry(5L, 110_000L);
        backdateQueuedEntry(7L, 110_000L);
        engine.triggerMatchingTickForTest();

        assertEquals("QUEUED", engine.getCurrentStatus(5L).userState(), "Vi phạm lọc cứng KHÔNG BAO GIỜ được ghép dù đã chờ 110s");
        assertEquals("QUEUED", engine.getCurrentStatus(7L).userState());
    }

    @Test
    void testProposal10sExpirationReturnsAcceptedPartnerPreservingWaitTime() throws Exception {
        engine.joinQueue(1L, null);
        backdateQueuedEntry(1L, 35_000L); // User 1 đã tích lũy 35s
        ConnectStatusResponse prop = engine.joinQueue(2L, null);
        Long sid = prop.activeSession().sessionId();

        // User 1 accept, User 2 im lặng
        engine.acceptProposal(1L, sid, "acc1");
        assertEquals("PROPOSED", engine.getCurrentStatus(1L).userState());

        // Đẩy proposedEpochMs lùi 11 giây -> quá hạn 10s
        backdateProposalSession(sid, 11_000L);
        engine.triggerMatchingTickForTest();

        ConnectStatusResponse u1After = engine.getCurrentStatus(1L);
        ConnectStatusResponse u2After = engine.getCurrentStatus(2L);
        assertEquals("QUEUED", u1After.userState(), "User 1 đã bấm Chấp nhận phải quay về QUEUED");
        assertTrue(u1After.accumulatedWaitSeconds() >= 34L,
                "Phải GIỮ NGUYÊN thời gian chờ đã tích lũy (>= 34s), thực tế=" + u1After.accumulatedWaitSeconds());
        assertEquals("IDLE", u2After.userState(), "User 2 không bấm xác nhận phải rời hàng đợi");
    }

    @Test
    void testQueueTimeoutAt120sAnd24HourPairCooldownUnlessMutualLike() throws Exception {
        // Test Timeout 120s khi ở một mình
        engine.joinQueue(1L, null);
        backdateQueuedEntry(1L, 121_000L);
        engine.triggerMatchingTickForTest();
        assertEquals("TIMEOUT", engine.getCurrentStatus(1L).userState());
        engine.leaveQueue(1L);

        // Test Cooldown 24h sau 1 phiên ENDED
        engine.joinQueue(1L, null);
        ConnectStatusResponse prop = engine.joinQueue(2L, null);
        Long sid = prop.activeSession().sessionId();
        engine.acceptProposal(1L, sid, null);
        engine.acceptProposal(2L, sid, null);
        engine.endSession(1L, sid, "END", null, null);

        // Nhãn EARLY_END (< 30s) phải được ghi vào Impression
        assertTrue(savedImpressions.values().stream().anyMatch(i -> "EARLY_END".equals(i.getAction())),
                "Kết thúc < 30 giây phải ghi nhãn tiêu cực EARLY_END");

        // Vào lại hàng đợi ngay (< 24h) khi CHƯA like nhau -> KHÔNG ghép lại cặp (1,2)
        engine.joinQueue(1L, null);
        engine.joinQueue(2L, null);
        engine.triggerMatchingTickForTest();
        assertEquals("QUEUED", engine.getCurrentStatus(1L).userState(),
                "Cặp vừa kết thúc < 24h không được ghép lặp lại nếu chưa mutual-like");

        // Nếu hai bên đã thích nhau 2 chiều -> ĐƯỢC phép ghép lại ngay
        directedLikes.add(HardFilterContext.directedPairKey(1L, 2L));
        directedLikes.add(HardFilterContext.directedPairKey(2L, 1L));
        engine.triggerMatchingTickForTest();
        assertEquals("PROPOSED", engine.getCurrentStatus(1L).userState(),
                "Cặp đã mutual-like phải được miễn cooldown 24h");
    }

    @Test
    void testContinueFriendCreatesRealMatchAndReportBlocksBothWays() {
        when(matchingAppService.swipe(eq(1L), any())).thenReturn(new SwipeDtos.SwipeResponse(2L, true, false, null));
        when(matchingAppService.swipe(eq(2L), any())).thenAnswer(inv -> {
            matchedPairs.add(HardFilterContext.symmetricPairKey(1L, 2L));
            return new SwipeDtos.SwipeResponse(1L, true, true, mock(MatchDto.class));
        });

        engine.joinQueue(1L, null);
        ConnectStatusResponse prop = engine.joinQueue(2L, null);
        Long sid = prop.activeSession().sessionId();
        engine.acceptProposal(1L, sid, null);
        engine.acceptProposal(2L, sid, null);

        ConnectStatusResponse c1 = engine.endSession(1L, sid, "CONTINUE_FRIEND", null, 5, "cf1");
        assertEquals("CONNECTED", c1.userState(), "Chỉ 1 bên chọn Tiếp tục kết bạn thì vẫn chờ đối phương");
        ConnectStatusResponse c2 = engine.endSession(2L, sid, "CONTINUE_FRIEND", null, 5, "cf2");
        assertEquals("ENDED", c2.userState());
        assertTrue(c2.activeSession().mutualMatchCreated(), "Cả hai chọn Tiếp tục kết bạn phải tạo Match thật");

        // Kiểm tra cặp (3, 4): REPORT ghi nhãn tiêu cực và gọi block 2 chiều
        engine.joinQueue(3L, null);
        ConnectStatusResponse prop34 = engine.joinQueue(4L, null);
        Long sid34 = prop34.activeSession().sessionId();
        engine.acceptProposal(3L, sid34, null);
        engine.acceptProposal(4L, sid34, null);
        ConnectStatusResponse rep3 = engine.endSession(3L, sid34, "REPORT", "Quấy rối", 1, "rep3");
        assertEquals("ENDED", rep3.userState());
        verify(profileExtendedService).blockOrReportUser(eq(3L), eq(4L), eq("REPORT"), eq("Quấy rối"));
        assertTrue(savedImpressions.values().stream().anyMatch(i -> "REPORT".equals(i.getAction())));
    }

    @Test
    void testIdempotencyRepeatedActions() {
        ConnectStatusResponse j1 = engine.joinQueue(1L, "idem-j1");
        ConnectStatusResponse j2 = engine.joinQueue(1L, "idem-j1");
        ConnectStatusResponse j3 = engine.joinQueue(1L, "other-key-still-queued");
        assertEquals("QUEUED", j1.userState());
        assertEquals("QUEUED", j2.userState());
        assertEquals(j1.queuedUsersCount(), j3.queuedUsersCount());

        ConnectStatusResponse prop = engine.joinQueue(2L, "idem-j2");
        Long sid = prop.activeSession().sessionId();
        ConnectStatusResponse a1 = engine.acceptProposal(1L, sid, "idem-a1");
        ConnectStatusResponse a2 = engine.acceptProposal(1L, sid, "idem-a1");
        assertEquals(a1.activeSession().sessionId(), a2.activeSession().sessionId());
        assertEquals(1, engine.getMetricsSnapshot().totalProposalsCreated());
    }

    @Test
    void testInvalidStateTransitionEndDuringProposedShouldBeRejected() {
        engine.joinQueue(1L, null);
        ConnectStatusResponse prop = engine.joinQueue(2L, null);
        Long sid = prop.activeSession().sessionId();

        // Chuyển trạng thái bất hợp lệ: gọi endSession (CONTINUE_FRIEND) khi phiên mới đang ở trạng thái PROPOSED (chưa CONNECTED!)
        assertThrows(IllegalStateException.class, () ->
                engine.endSession(1L, sid, "CONTINUE_FRIEND", null, null, null),
                "PHÁT HIỆN LỖI P1: LiveConnectEngine.handleEndSessionInternal không kiểm tra status == CONNECTED nên cho phép kết thúc/Continue-Friend ngay khi phiên đang ở PROPOSED!");
    }

    @Test
    void testInvalidStateTransitionDeclineDuringConnectedShouldBeRejected() {
        engine.joinQueue(1L, null);
        ConnectStatusResponse prop = engine.joinQueue(2L, null);
        Long sid = prop.activeSession().sessionId();
        engine.acceptProposal(1L, sid, null);
        engine.acceptProposal(2L, sid, null);
        assertEquals("CONNECTED", engine.getCurrentStatus(1L).userState());

        // Chuyển trạng thái bất hợp lệ: gọi declineProposal khi phiên ĐÃ ở trạng thái CONNECTED!
        assertThrows(IllegalStateException.class, () ->
                engine.declineProposal(1L, sid, null),
                "PHÁT HIỆN LỖI P1: LiveConnectEngine.handleDeclineProposalInternal không kiểm tra status == PROPOSED nên cho phép hủy phiên CONNECTED bằng API decline!");
    }

    @SuppressWarnings("unchecked")
    private void backdateQueuedEntry(Long userId, long deltaMs) throws Exception {
        Field f = LiveConnectEngine.class.getDeclaredField("activeQueue");
        f.setAccessible(true);
        Map<Long, Object> q = (Map<Long, Object>) f.get(engine);
        Object entry = q.get(userId);
        assertNotNull(entry, "Expected QueueWaitEntry for userId=" + userId);
        Field acc = entry.getClass().getDeclaredField("accumulatedBeforeCurrentRunMs");
        acc.setAccessible(true);
        acc.setLong(entry, acc.getLong(entry) + deltaMs);
    }

    @SuppressWarnings("unchecked")
    private void backdateProposalSession(Long sessionId, long deltaMs) throws Exception {
        Field f = LiveConnectEngine.class.getDeclaredField("activeSessionsById");
        f.setAccessible(true);
        Map<Long, Object> sessions = (Map<Long, Object>) f.get(engine);
        Object rt = sessions.get(sessionId);
        assertNotNull(rt);
        Field pField = rt.getClass().getDeclaredField("proposedEpochMs");
        pField.setAccessible(true);
        pField.setLong(rt, pField.getLong(rt) - deltaMs);
    }
}
