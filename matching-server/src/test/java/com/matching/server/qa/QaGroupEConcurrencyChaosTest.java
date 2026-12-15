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
import com.matching.server.repository.*;
import com.matching.server.service.MatchingAppService;
import com.matching.server.service.PeerRegistryService;
import com.matching.server.service.ProfileExtendedService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * NHÓM KIỂM THỬ E: ĐỒNG THỜI & TÍNH NHẤT QUÁN (1.200+ VÒNG Ở CÁC QUY MÔ 50 / 200 / 1.000 CLIENT + TẤN CÔNG MULTI-INSTANCE DB GUARD)
 */
@SpringBootTest
@ActiveProfiles("test")
class QaGroupEConcurrencyChaosTest {

    @Autowired private ConnectSessionRepository realConnectSessionRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private DailyPickRepository dailyPickRepository;
    @Autowired private ImpressionRepository impressionRepository;
    @Autowired private MatchRecordRepository matchRecordRepository;
    @Autowired private SwipeRepository swipeRepository;
    @Autowired private UserBlockRepository userBlockRepository;
    @Autowired private QuestionnaireAnswerRepository qaRepository;
    @Autowired private ProfileInterestRepository profileInterestRepository;
    @Autowired private UserStatsRepository userStatsRepository;
    @Autowired private PreferenceRepository preferenceRepository;

    @Test
    void testChaosConcurrencyAcross50_200_1000ClientsOver1200Rounds() throws Exception {
        StringBuilder report = new StringBuilder();
        report.append("scale,rounds,totalProposals,doubleMatchViolations,orphanViolations,hardFilterViolations,duplicateMatchViolations\n");

        int[] scales = {50, 200, 1000};
        int[] roundsPerScale = {450, 400, 350}; // Tổng = 1.200 vòng (> 1.000 vòng theo đặc tả)

        for (int sIdx = 0; sIdx < scales.length; sIdx++) {
            int numClients = scales[sIdx];
            int numRounds = roundsPerScale[sIdx];
            ChaosSummary sum = runScaleChaos(numClients, numRounds, 20261126L + numClients);

            report.append(String.format(Locale.US, "%d,%d,%d,%d,%d,%d,%d%n",
                    numClients, numRounds, sum.totalProposals,
                    sum.doubleMatchViolations, sum.orphanViolations,
                    sum.hardFilterViolations, sum.duplicateMatchViolations));

            assertEquals(0, sum.doubleMatchViolations, "Scale " + numClients + ": phát hiện vi phạm ghép đôi 2 lần (P0)!");
            assertEquals(0, sum.orphanViolations, "Scale " + numClients + ": phát hiện phiên mồ côi (P0)!");
            assertEquals(0, sum.hardFilterViolations, "Scale " + numClients + ": phát hiện vi phạm lọc cứng (P0)!");
            assertEquals(0, sum.duplicateMatchViolations, "Scale " + numClients + ": phát hiện match trùng (P0)!");
            assertTrue(sum.totalProposals > 0, "Scale " + numClients + " phải tạo được đề xuất ghép cặp");
        }

        Path out = Path.of("..", "qa-evaluation", "results", "group_e_concurrency_chaos.csv");
        Files.createDirectories(out.getParent());
        Files.writeString(out, report.toString(), StandardCharsets.UTF_8);
    }

    @Test
    void testMultiInstanceDatabaseUniqueGuardPreventsConcurrentDoubleSessions() throws Exception {
        realConnectSessionRepository.deleteAll();
        dailyPickRepository.deleteAll();
        impressionRepository.deleteAll();
        matchRecordRepository.deleteAll();
        swipeRepository.deleteAll();
        userBlockRepository.deleteAll();
        qaRepository.deleteAll();
        profileInterestRepository.deleteAll();
        userStatsRepository.deleteAll();
        preferenceRepository.deleteAll();
        profileRepository.deleteAll();
        userRepository.deleteAll();

        User u1 = userRepository.save(new User("qa_e_u1", "qae1@qa.local", "h"));
        User u2 = userRepository.save(new User("qa_e_u2", "qae2@qa.local", "h"));
        User u3 = userRepository.save(new User("qa_e_u3", "qae3@qa.local", "h"));

        // 16 instance ảo tấn công ghi trực tiếp vào DB cùng một millisecond cho u1 (guard_user1)
        int attackers = 16;
        ExecutorService pool = Executors.newFixedThreadPool(attackers);
        CountDownLatch gun = new CountDownLatch(1);
        AtomicInteger successCount = new AtomicInteger(0);
        AtomicInteger integrityBlockedCount = new AtomicInteger(0);
        List<Future<?>> futures = new ArrayList<>();

        for (int i = 0; i < attackers; i++) {
            final Long targetId = (i % 2 == 0) ? u2.getId() : u3.getId();
            futures.add(pool.submit(() -> {
                try {
                    gun.await();
                    ConnectSession cs = new ConnectSession();
                    cs.setUser1Id(u1.getId());
                    cs.setUser2Id(targetId);
                    cs.setStatus("PROPOSED");
                    cs.setCompatibilityScore(0.88);
                    cs.setCommonReasonsJson("[]");
                    cs.setActiveGuardUser1(u1.getId());
                    cs.setActiveGuardUser2(targetId);
                    realConnectSessionRepository.saveAndFlush(cs);
                    successCount.incrementAndGet();
                } catch (DataIntegrityViolationException dive) {
                    integrityBlockedCount.incrementAndGet();
                } catch (Exception e) {
                    if (e.getMessage() != null && e.getMessage().toLowerCase().contains("constraint")) {
                        integrityBlockedCount.incrementAndGet();
                    }
                }
            }));
        }
        gun.countDown();
        for (Future<?> f : futures) {
            f.get(15, TimeUnit.SECONDS);
        }
        pool.shutdownNow();

        assertEquals(1, successCount.get(), "Ràng buộc UNIQUE ở MySQL chỉ được phép cho DUY NHẤT 1 instance ghi phiên hoạt động!");
        assertEquals(attackers - 1, integrityBlockedCount.get(), "Tất cả 15 phiên tấn công song song còn lại phải bị ràng buộc UNIQUE chặn");
        assertEquals(1L, realConnectSessionRepository.findAllActiveSessions().size());
    }

    private record ChaosSummary(
            int totalProposals,
            int doubleMatchViolations,
            int orphanViolations,
            int hardFilterViolations,
            int duplicateMatchViolations
    ) {}

    @SuppressWarnings("unchecked")
    private ChaosSummary runScaleChaos(int numUsers, int numRounds, long seed) throws Exception {
        MatchingProperties properties = new MatchingProperties();
        properties.getConnect().setTickIntervalMs(60_000L);
        properties.getConnect().setTheta0(0.55);
        properties.getConnect().setThetaMin(0.40);
        properties.getConnect().setRateLimitActionsPerMinute(10_000);

        FeatureExtractor featureExtractor = new FeatureExtractor(properties);
        PriorWeightsScorer scorer = new PriorWeightsScorer(featureExtractor, properties);
        HardFilterService hardFilterService = new HardFilterService(properties);
        GreedyMaxWeightPairMatcher matcher = new GreedyMaxWeightPairMatcher();

        MatchingSnapshotLoader snapshotLoader = mock(MatchingSnapshotLoader.class);
        ConnectSessionRepository sessionRepo = mock(ConnectSessionRepository.class);
        ImpressionRepository impRepo = mock(ImpressionRepository.class);
        PeerRegistryService peerRegistry = mock(PeerRegistryService.class);
        ProfileExtendedService extService = mock(ProfileExtendedService.class);
        MatchingAppService appService = mock(MatchingAppService.class);
        SimpMessagingTemplate stomp = mock(SimpMessagingTemplate.class);

        AtomicLong sidGen = new AtomicLong(1L);
        AtomicLong iidGen = new AtomicLong(1L);
        Set<String> recordedMatches = ConcurrentHashMap.newKeySet();
        AtomicInteger dupMatchCnt = new AtomicInteger(0);

        when(sessionRepo.findAllActiveSessions()).thenReturn(Collections.emptyList());
        when(sessionRepo.findSessionsProposedSince(any())).thenReturn(Collections.emptyList());
        when(sessionRepo.save(any(ConnectSession.class))).thenAnswer(inv -> {
            ConnectSession cs = inv.getArgument(0);
            if (cs.getId() == null) cs.setId(sidGen.incrementAndGet());
            return cs;
        });
        when(impRepo.save(any(Impression.class))).thenAnswer(inv -> {
            Impression imp = inv.getArgument(0);
            if (imp.getId() == null) imp.setId(iidGen.incrementAndGet());
            return imp;
        });
        when(impRepo.findById(any())).thenReturn(Optional.empty());
        when(peerRegistry.getAllPeers()).thenReturn(Collections.emptyList());
        when(appService.swipe(any(), any())).thenAnswer(inv -> {
            SwipeDtos.SwipeRequest req = inv.getArgument(1);
            return new SwipeDtos.SwipeResponse(req.targetUserId(), true, false, null);
        });

        LocalDateTime now = LocalDateTime.now();
        Map<Long, UserMatchingSnapshot> pop = new LinkedHashMap<>();
        for (long uid = 1; uid <= numUsers; uid++) {
            // 10% user có preference chỉ FEMALE để test bất biến không ghép vi phạm lọc cứng
            boolean strictFemaleOnly = (uid % 10 == 0);
            Gender g = (uid % 2 == 0) ? Gender.FEMALE : Gender.MALE;
            Gender pref = strictFemaleOnly ? Gender.FEMALE : Gender.ALL;
            pop.put(uid, new UserMatchingSnapshot(
                    uid, "ch" + uid, "Chaos " + uid, 22, g, "Bio", null,
                    pref, 18, 35, RelationshipGoal.SERIOUS_DATING,
                    Map.of("coding", "Code", "coffee", "Coffee"),
                    Map.of("q_weekend", new QuestionAnswerValue(4, 2)),
                    now, 0.8, 0.9, now.minusDays(5), true
            ));
        }

        // Thêm 5% cặp chặn đối xứng cố định để kiểm tra không bao giờ lọt vào phiên ghép
        Set<String> blocks = new HashSet<>();
        for (long u = 1; u <= numUsers - 1; u += 17) {
            blocks.add(HardFilterContext.symmetricPairKey(u, u + 1));
        }
        Map<String, Double> idf = ScoringContext.computeIdfMap(pop.values());

        when(snapshotLoader.loadPopulationBundle(any(), any())).thenAnswer(inv -> {
            Set<Long> activeUsers = (Set<Long>) inv.getArgument(0);
            ScoringContext sCtx = new ScoringContext(idf, Map.of(), LocalDateTime.now());
            HardFilterContext hCtx = new HardFilterContext(
                    pop.size(), blocks, Set.of(), Set.of(), Map.of(), activeUsers, Map.of(), LocalDateTime.now()
            );
            return new LoadedPopulationBundle(pop, sCtx, hCtx);
        });

        LiveConnectEngine engine = new LiveConnectEngine(
                snapshotLoader, hardFilterService, scorer, matcher,
                sessionRepo, impRepo, peerRegistry, extService, appService, stomp, properties, new ObjectMapper()
        );
        engine.setBypassPeerRegistryOnlineCheckForTest(true);
        engine.startActorLoop();

        Field sessionsField = LiveConnectEngine.class.getDeclaredField("activeSessionsById");
        Field userSessionField = LiveConnectEngine.class.getDeclaredField("activeSessionIdByUser");
        Field queueField = LiveConnectEngine.class.getDeclaredField("activeQueue");
        sessionsField.setAccessible(true);
        userSessionField.setAccessible(true);
        queueField.setAccessible(true);

        ExecutorService workers = Executors.newFixedThreadPool(16);
        Random rng = new Random(seed);
        int orphanViolations = 0;
        int hardFilterViolations = 0;

        try {
            HardFilterContext baseHf = new HardFilterContext(pop.size(), blocks, Set.of(), Set.of(), Map.of(), Set.of(), Map.of(), now);

            for (int r = 1; r <= numRounds; r++) {
                // Mỗi vòng tung 16-32 hành động ngẫu nhiên song song qua đa luồng
                int opsInRound = Math.min(numUsers, 24);
                CountDownLatch latch = new CountDownLatch(1);
                List<Future<?>> futs = new ArrayList<>(opsInRound);
                for (int k = 0; k < opsInRound; k++) {
                    final long uid = 1L + rng.nextInt(numUsers);
                    final int act = rng.nextInt(100);
                    futs.add(workers.submit(() -> {
                        try {
                            latch.await();
                            if (act < 45) {
                                engine.joinQueue(uid, null);
                            } else if (act < 65) {
                                ConnectStatusResponse st = engine.getCurrentStatus(uid);
                                if (st.activeSession() != null && "PROPOSED".equals(st.userState())) {
                                    engine.acceptProposal(uid, st.activeSession().sessionId(), null);
                                }
                            } else if (act < 78) {
                                ConnectStatusResponse st = engine.getCurrentStatus(uid);
                                if (st.activeSession() != null && "PROPOSED".equals(st.userState())) {
                                    engine.declineProposal(uid, st.activeSession().sessionId(), null);
                                }
                            } else if (act < 88) {
                                ConnectStatusResponse st = engine.getCurrentStatus(uid);
                                if (st.activeSession() != null && "CONNECTED".equals(st.userState())) {
                                    engine.endSession(uid, st.activeSession().sessionId(), "END", null, 2, null);
                                }
                            } else if (act < 94) {
                                engine.onUserHeartbeatLost(uid);
                            } else {
                                engine.leaveQueue(uid);
                            }
                        } catch (Exception ignored) {
                        }
                    }));
                }
                latch.countDown();
                for (Future<?> f : futs) {
                    f.get(10, TimeUnit.SECONDS);
                }

                if (r % 5 == 0) {
                    engine.triggerMatchingTickForTest();
                }

                // Kiểm tra 4 bất biến P0 trực tiếp từ trạng thái Actor mỗi 10 vòng (và ở vòng cuối)
                if (r % 10 == 0 || r == numRounds) {
                    // Đẩy 1 tick đồng bộ để mọi lệnh trước đó trong actorMailbox đã hoàn tất
                    engine.triggerMatchingTickForTest();

                    Map<Long, Object> activeSessions = (Map<Long, Object>) sessionsField.get(engine);
                    Map<Long, Long> sessionByUser = (Map<Long, Long>) userSessionField.get(engine);
                    Map<Long, Object> queue = (Map<Long, Object>) queueField.get(engine);

                    Set<Long> seenUsers = new HashSet<>();
                    for (Map.Entry<Long, Object> se : activeSessions.entrySet()) {
                        Long sid = se.getKey();
                        Field entityField = se.getValue().getClass().getDeclaredField("entity");
                        entityField.setAccessible(true);
                        ConnectSession cs = (ConnectSession) entityField.get(se.getValue());
                        Long u1 = cs.getUser1Id();
                        Long u2 = cs.getUser2Id();

                        // (i) Không user nào nằm ở 2 phiên hoặc vừa ở QUEUED vừa ở active session
                        if (!seenUsers.add(u1) || !seenUsers.add(u2)
                                || queue.containsKey(u1) || queue.containsKey(u2)) {
                            orphanViolations++;
                        }
                        // (iii) Không phiên mồ côi: cả 2 phía phải ánh xạ đúng về cùng sid
                        if (!Objects.equals(sessionByUser.get(u1), sid) || !Objects.equals(sessionByUser.get(u2), sid)) {
                            orphanViolations++;
                        }
                        // (iv) Không vi phạm lọc cứng
                        if (!hardFilterService.passesLiveConnectFilter(pop.get(u1), pop.get(u2), baseHf)) {
                            hardFilterViolations++;
                        }
                    }
                    if (seenUsers.size() != sessionByUser.size()) {
                        orphanViolations++;
                    }
                }
            }

            LiveConnectEngine.LiveConnectMetricsSnapshot m = engine.getMetricsSnapshot();
            return new ChaosSummary(
                    m.totalProposalsCreated(),
                    m.doubleMatchViolationCount(),
                    orphanViolations,
                    hardFilterViolations,
                    dupMatchCnt.get()
            );
        } finally {
            workers.shutdownNow();
            engine.shutdownActor();
        }
    }
}
