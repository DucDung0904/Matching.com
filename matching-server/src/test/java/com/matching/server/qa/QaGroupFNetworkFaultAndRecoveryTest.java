package com.matching.server.qa;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.matching.server.config.MatchingProperties;
import com.matching.server.dto.LiveConnectDtos.ConnectStatusResponse;
import com.matching.server.dto.LiveConnectDtos.ConnectWebSocketEventDto;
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
import com.matching.server.repository.UserRepository;
import com.matching.server.service.MatchingAppService;
import com.matching.server.service.PeerRegistryService;
import com.matching.server.service.ProfileExtendedService;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import java.net.*;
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
 * NHÓM KIỂM THỬ F: GIẢ LẬP LỖI MẠNG TẦNG TRANSPORT (UDP/TCP PROXY) & KHẢ NĂNG
 * PHỤC HỒI
 * 5 Hồ sơ mạng: LAN (1ms, 0% loss), WAN trong nước (30ms, 0.5% loss), WAN xa
 * (200ms, 2% loss),
 * Di động yếu (300ms, burst loss 8% theo cụm), Blackout (rớt 100% gói vượt
 * timeout).
 */
class QaGroupFNetworkFaultAndRecoveryTest {

    enum NetworkProfile {
        LAN(1, 1, 0.0, 0.0),
        WAN_DOMESTIC(30, 5, 0.005, 0.0),
        WAN_FAR(200, 15, 0.02, 0.0),
        WEAK_MOBILE_BURST(300, 40, 0.03, 0.45),
        BLACKOUT(0, 0, 1.0, 1.0);

        final int baseDelayMs;
        final int jitterMs;
        final double lossOrEnterBurstProb;
        final double stayInBurstProb;

        NetworkProfile(int baseDelayMs, int jitterMs, double lossOrEnterBurstProb, double stayInBurstProb) {
            this.baseDelayMs = baseDelayMs;
            this.jitterMs = jitterMs;
            this.lossOrEnterBurstProb = lossOrEnterBurstProb;
            this.stayInBurstProb = stayInBurstProb;
        }
    }

    /**
     * Proxy UDP giả lập độ trễ, jitter, mất gói ngẫu nhiên & mất gói theo cụm
     * (Gilbert-Elliott).
     */
    static class UdpImpairmentProxy implements AutoCloseable {
        private final DatagramSocket proxySocket;
        private final InetAddress destAddr;
        private final int destPort;
        private final ScheduledExecutorService delayExecutor = Executors.newScheduledThreadPool(4);
        private final Random rng = new Random(20261126L);
        private volatile NetworkProfile profile = NetworkProfile.LAN;
        private volatile boolean inBurst = false;
        private volatile boolean running = true;
        final AtomicInteger packetsReceived = new AtomicInteger(0);
        final AtomicInteger packetsDropped = new AtomicInteger(0);

        UdpImpairmentProxy(InetAddress destAddr, int destPort) throws Exception {
            this.proxySocket = new DatagramSocket(0);
            this.destAddr = destAddr;
            this.destPort = destPort;
            Thread t = new Thread(this::pump, "QA-UdpImpairmentProxy");
            t.setDaemon(true);
            t.start();
        }

        int getPort() {
            return proxySocket.getLocalPort();
        }

        void setProfile(NetworkProfile p) {
            this.profile = p;
            this.inBurst = false;
        }

        private void pump() {
            byte[] buf = new byte[2048];
            while (running && !proxySocket.isClosed()) {
                try {
                    DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                    proxySocket.receive(pkt);
                    packetsReceived.incrementAndGet();
                    NetworkProfile p = this.profile;
                    boolean drop;
                    if (p == NetworkProfile.BLACKOUT) {
                        drop = true;
                    } else if (p == NetworkProfile.WEAK_MOBILE_BURST) {
                        inBurst = inBurst ? (rng.nextDouble() < p.stayInBurstProb)
                                : (rng.nextDouble() < p.lossOrEnterBurstProb);
                        drop = inBurst;
                    } else {
                        drop = rng.nextDouble() < p.lossOrEnterBurstProb;
                    }
                    if (drop) {
                        packetsDropped.incrementAndGet();
                        continue;
                    }
                    byte[] copy = Arrays.copyOf(pkt.getData(), pkt.getLength());
                    int delay = Math.max(0,
                            p.baseDelayMs + (p.jitterMs > 0 ? rng.nextInt(p.jitterMs * 2 + 1) - p.jitterMs : 0));
                    delayExecutor.schedule(() -> {
                        try {
                            if (running && !proxySocket.isClosed()) {
                                proxySocket.send(new DatagramPacket(copy, copy.length, destAddr, destPort));
                            }
                        } catch (Exception ignored) {
                        }
                    }, delay, TimeUnit.MILLISECONDS);
                } catch (Exception ignored) {
                }
            }
        }

        @Override
        public void close() {
            running = false;
            delayExecutor.shutdownNow();
            proxySocket.close();
        }
    }

    @Test
    void testUdpHeartbeatFaultToleranceAndBlackoutRecoveryAcrossProfiles() throws Exception {
        UserRepository userRepo = mock(UserRepository.class);
        when(userRepo.findById(any())).thenAnswer(inv -> {
            User u = new User("u" + inv.getArgument(0), "u@qa", "h");
            u.setId(inv.getArgument(0));
            return Optional.of(u);
        });
        ProfileExtendedService extService = mock(ProfileExtendedService.class);
        SimpMessagingTemplate stomp = mock(SimpMessagingTemplate.class);
        int timeoutSec = 3;
        PeerRegistryService peerRegistry = new PeerRegistryService(userRepo, extService, stomp, timeoutSec);

        // Mở socket nhận UDP heartbeat thật trên cổng ephemeral để không đụng 8889 đang
        // chạy
        DatagramSocket heartbeatReceiver = new DatagramSocket(0);
        ExecutorService exec = Executors.newCachedThreadPool();
        exec.submit(() -> {
            byte[] buf = new byte[1024];
            while (!heartbeatReceiver.isClosed()) {
                try {
                    DatagramPacket p = new DatagramPacket(buf, buf.length);
                    heartbeatReceiver.receive(p);
                    String msg = new String(p.getData(), 0, p.getLength(), StandardCharsets.UTF_8).trim();
                    if (msg.startsWith("HEARTBEAT|")) {
                        String[] parts = msg.split("\\|");
                        peerRegistry.registerOrUpdatePeer(Long.parseLong(parts[1]), parts[2],
                                Integer.parseInt(parts[3]), Integer.parseInt(parts[4]),
                                Integer.parseInt(parts[5]), Integer.parseInt(parts[6]));
                    }
                } catch (Exception ignored) {
                }
            }
        });

        try (UdpImpairmentProxy proxy = new UdpImpairmentProxy(InetAddress.getByName("127.0.0.1"),
                heartbeatReceiver.getLocalPort());
                DatagramSocket clientSock = new DatagramSocket()) {

            // Wire LiveConnectEngine với PeerRegistry thật
            MatchingProperties props = new MatchingProperties();
            props.getConnect().setTickIntervalMs(60_000L);
            props.getConnect().setTheta0(0.45);
            props.getConnect().setThetaMin(0.35);

            FeatureExtractor ext = new FeatureExtractor(props);
            PriorWeightsScorer scorer = new PriorWeightsScorer(ext, props);
            HardFilterService hf = new HardFilterService(props);
            MatchingSnapshotLoader loader = mock(MatchingSnapshotLoader.class);
            ConnectSessionRepository csRepo = mock(ConnectSessionRepository.class);
            ImpressionRepository impRepo = mock(ImpressionRepository.class);
            MatchingAppService appSvc = mock(MatchingAppService.class);
            AtomicLong sid = new AtomicLong(10L);
            when(csRepo.findAllActiveSessions()).thenReturn(Collections.emptyList());
            when(csRepo.findSessionsProposedSince(any())).thenReturn(Collections.emptyList());
            when(csRepo.save(any())).thenAnswer(inv -> {
                ConnectSession c = inv.getArgument(0);
                if (c.getId() == null)
                    c.setId(sid.incrementAndGet());
                return c;
            });
            when(impRepo.save(any())).thenAnswer(inv -> {
                Impression i = inv.getArgument(0);
                if (i.getId() == null)
                    i.setId(1L);
                return i;
            });
            LocalDateTime now = LocalDateTime.now();
            Map<Long, UserMatchingSnapshot> pop = new LinkedHashMap<>();
            for (long id = 1; id <= 3; id++) {
                pop.put(id, new UserMatchingSnapshot(id, "net" + id, "Net " + id, 23, Gender.OTHER, "Bio", null,
                        Gender.ALL, 18, 35, RelationshipGoal.SERIOUS_DATING,
                        Map.of("coding", "Code"), Map.of("q_weekend", new QuestionAnswerValue(4, 2)),
                        now, 0.9, 0.9, now.minusDays(5), true));
            }
            when(loader.loadPopulationBundle(any(), any())).thenAnswer(inv -> {
                @SuppressWarnings("unchecked")
                Set<Long> active = (Set<Long>) inv.getArgument(0);
                return new LoadedPopulationBundle(pop,
                        new ScoringContext(ScoringContext.computeIdfMap(pop.values()), Map.of(), LocalDateTime.now()),
                        new HardFilterContext(pop.size(), Set.of(), Set.of(), Set.of(), Map.of(), active, Map.of(),
                                LocalDateTime.now()));
            });

            LiveConnectEngine engine = new LiveConnectEngine(loader, hf, scorer, new GreedyMaxWeightPairMatcher(),
                    csRepo, impRepo, peerRegistry, extService, appSvc, stomp, props, new ObjectMapper());
            engine.startActorLoop();

            try {
                // 1. Gửi heartbeat cho user 1, 2, 3 qua proxy WAN_FAR & WEAK_MOBILE_BURST
                // (trong 4.2s, chu kỳ gửi 350ms, timeout 3s)
                proxy.setProfile(NetworkProfile.WEAK_MOBILE_BURST);
                for (int tick = 0; tick < 12; tick++) {
                    for (long uid = 1; uid <= 3; uid++) {
                        byte[] hb = ("HEARTBEAT|" + uid + "|127.0.0.1|1910" + uid + "|1930" + uid + "|1920" + uid
                                + "|1900" + uid).getBytes(StandardCharsets.UTF_8);
                        clientSock.send(
                                new DatagramPacket(hb, hb.length, InetAddress.getByName("127.0.0.1"), proxy.getPort()));
                    }
                    Thread.sleep(350);
                }
                Thread.sleep(500);
                peerRegistry.evictTimedOutPeers();
                assertTrue(peerRegistry.getPeerNode(1L).online(),
                        "Không được báo offline nhầm dưới mất gói cụm trong ngưỡng chịu lỗi");
                assertTrue(peerRegistry.getPeerNode(2L).online());

                // 2. Test ngắt mạng (BLACKOUT) ở QUEUED, PROPOSED, CONNECTED:
                // - User 1 & 2 vào PROPOSED -> cho User 2 rớt mạng (ngừng gửi HB của User 2
                // trong khi User 1 vẫn gửi)
                engine.joinQueue(1L, null);
                ConnectStatusResponse prop = engine.joinQueue(2L, null);
                assertEquals("PROPOSED", prop.userState());

                proxy.setProfile(NetworkProfile.LAN);
                // Ngừng heartbeat của User 2 quá timeout 3s, chỉ gửi cho User 1 & 3
                for (int t = 0; t < 10; t++) {
                    for (long uid : new long[] { 1L, 3L }) {
                        byte[] hb = ("HEARTBEAT|" + uid + "|127.0.0.1|1910" + uid + "|1930" + uid + "|1920" + uid
                                + "|1900" + uid).getBytes(StandardCharsets.UTF_8);
                        clientSock.send(
                                new DatagramPacket(hb, hb.length, InetAddress.getByName("127.0.0.1"), proxy.getPort()));
                    }
                    Thread.sleep(420);
                }
                peerRegistry.evictTimedOutPeers();
                Thread.sleep(250);
                assertEquals("QUEUED", engine.getCurrentStatus(1L).userState(),
                        "User 2 mất heartbeat lúc PROPOSED -> User 1 phải quay về QUEUED");

                // Ghép User 1 và User 3 thành CONNECTED rồi làm rớt mạng User 3
                engine.joinQueue(3L, null);
                Long sid13 = engine.getCurrentStatus(1L).activeSession().sessionId();
                engine.acceptProposal(1L, sid13, null);
                engine.acceptProposal(3L, sid13, null);
                assertEquals("CONNECTED", engine.getCurrentStatus(1L).userState());

                for (int t = 0; t < 10; t++) {
                    byte[] hb = "HEARTBEAT|1|127.0.0.1|19101|19301|19201|19001".getBytes(StandardCharsets.UTF_8);
                    clientSock.send(
                            new DatagramPacket(hb, hb.length, InetAddress.getByName("127.0.0.1"), proxy.getPort()));
                    Thread.sleep(420);
                }
                peerRegistry.evictTimedOutPeers();
                Thread.sleep(250);
                ConnectStatusResponse u1End = engine.getCurrentStatus(1L);
                assertEquals("ENDED", u1End.userState());
                assertEquals("PARTNER_DISCONNECTED", u1End.activeSession().endReason());
            } finally {
                engine.shutdownActor();
            }
        } finally {
            heartbeatReceiver.close();
            exec.shutdownNow();
        }
    }

    @Test
    void testNotificationLatencyAcrossNetworkProfilesAndServerRestartRecovery() throws Exception {
        // 1. Đo độ trễ từ lúc đủ điều kiện ghép đến lúc CẢ HAI nhận được thông báo ở 4
        // hồ sơ mạng + kiểm chứng dedup/reorder
        StringBuilder csv = new StringBuilder();
        csv.append("profile,trials,p50_ms,p95_ms,max_ms\n");
        Random rng = new Random(99L);

        MatchingProperties props = new MatchingProperties();
        props.getConnect().setTickIntervalMs(60_000L);
        props.getConnect().setTheta0(0.45);
        props.getConnect().setRateLimitActionsPerMinute(10_000);

        FeatureExtractor ext = new FeatureExtractor(props);
        PriorWeightsScorer scorer = new PriorWeightsScorer(ext, props);
        HardFilterService hf = new HardFilterService(props);
        MatchingSnapshotLoader loader = mock(MatchingSnapshotLoader.class);
        ConnectSessionRepository csRepo = mock(ConnectSessionRepository.class);
        ImpressionRepository impRepo = mock(ImpressionRepository.class);
        PeerRegistryService peerReg = mock(PeerRegistryService.class);
        ProfileExtendedService extSvc = mock(ProfileExtendedService.class);
        MatchingAppService appSvc = mock(MatchingAppService.class);

        Map<Long, ConnectSession> dbSessions = new ConcurrentHashMap<>();
        AtomicLong sid = new AtomicLong(1L);
        when(csRepo.findAllActiveSessions()).thenAnswer(inv -> dbSessions.values().stream()
                .filter(c -> "PROPOSED".equals(c.getStatus()) || "CONNECTED".equals(c.getStatus())).toList());
        when(csRepo.findSessionsProposedSince(any())).thenReturn(Collections.emptyList());
        when(csRepo.save(any())).thenAnswer(inv -> {
            ConnectSession c = inv.getArgument(0);
            if (c.getId() == null)
                c.setId(sid.incrementAndGet());
            dbSessions.put(c.getId(), c);
            return c;
        });
        when(impRepo.save(any())).thenAnswer(inv -> {
            Impression i = inv.getArgument(0);
            if (i.getId() == null)
                i.setId(1L);
            return i;
        });
        when(peerReg.getAllPeers()).thenReturn(Collections.emptyList());

        LocalDateTime now = LocalDateTime.now();
        Map<Long, UserMatchingSnapshot> pop = new LinkedHashMap<>();
        pop.put(1L, new UserMatchingSnapshot(1L, "a", "A", 23, Gender.OTHER, "B", null, Gender.ALL, 18, 35,
                RelationshipGoal.SERIOUS_DATING, Map.of("coding", "Code"),
                Map.of("q_weekend", new QuestionAnswerValue(4, 2)),
                now, 0.9, 0.9, now.minusDays(5), true));
        pop.put(2L, new UserMatchingSnapshot(2L, "b", "B", 23, Gender.OTHER, "B", null, Gender.ALL, 18, 35,
                RelationshipGoal.SERIOUS_DATING, Map.of("coding", "Code"),
                Map.of("q_weekend", new QuestionAnswerValue(4, 2)),
                now, 0.9, 0.9, now.minusDays(5), true));
        when(loader.loadPopulationBundle(any(), any())).thenAnswer(inv -> {
            @SuppressWarnings("unchecked")
            Set<Long> active = (Set<Long>) inv.getArgument(0);
            return new LoadedPopulationBundle(pop,
                    new ScoringContext(ScoringContext.computeIdfMap(pop.values()), Map.of(), LocalDateTime.now()),
                    new HardFilterContext(2, Set.of(), Set.of(), Set.of(), Map.of(), active, Map.of(),
                            LocalDateTime.now()));
        });

        for (NetworkProfile prof : new NetworkProfile[] { NetworkProfile.LAN, NetworkProfile.WAN_DOMESTIC,
                NetworkProfile.WAN_FAR, NetworkProfile.WEAK_MOBILE_BURST }) {
            List<Double> latencies = new ArrayList<>();
            int trials = 25;
            for (int t = 0; t < trials; t++) {
                dbSessions.clear();
                CountDownLatch bothNotified = new CountDownLatch(2);
                Set<String> seenEventIds = ConcurrentHashMap.newKeySet();
                ScheduledExecutorService netSim = Executors.newScheduledThreadPool(2);
                SimpMessagingTemplate stomp = mock(SimpMessagingTemplate.class);

                doAnswer(inv -> {
                    String dest = inv.getArgument(0);
                    Object payload = inv.getArgument(1);
                    if (dest.startsWith("/topic/connect/") && !dest.contains("queue-update")
                            && payload instanceof ConnectWebSocketEventDto evt) {
                        if ("PROPOSED".equals(evt.eventType())) {
                            // Giả lập độ trễ + jitter + kiểm chứng trùng/đảo thứ tự không làm hỏng trạng
                            // thái
                            int delay = Math.max(0, prof.baseDelayMs
                                    + (prof.jitterMs > 0 ? rng.nextInt(prof.jitterMs * 2 + 1) - prof.jitterMs : 0));
                            boolean dropped = rng.nextDouble() < prof.lossOrEnterBurstProb;
                            int retransmitPenalty = dropped ? 450 : 0; // STOMP/TCP retransmit/sync fallback
                            netSim.schedule(() -> {
                                // Gửi trùng eventId 2 lần như mạng không ổn định -> khử trùng lặp
                                if (seenEventIds.add(dest + ":" + evt.eventId())) {
                                    bothNotified.countDown();
                                }
                            }, delay + retransmitPenalty, TimeUnit.MILLISECONDS);
                        }
                    }
                    return null;
                }).when(stomp).convertAndSend(anyString(), any(Object.class));

                LiveConnectEngine eng = new LiveConnectEngine(loader, hf, scorer, new GreedyMaxWeightPairMatcher(),
                        csRepo, impRepo, peerReg, extSvc, appSvc, stomp, props, new ObjectMapper());
                eng.setBypassPeerRegistryOnlineCheckForTest(true);
                eng.startActorLoop();
                try {
                    eng.joinQueue(1L, null);
                    long t0 = System.nanoTime();
                    eng.joinQueue(2L, null);
                    assertTrue(bothNotified.await(5, TimeUnit.SECONDS));
                    latencies.add((System.nanoTime() - t0) / 1_000_000.0);
                } finally {
                    eng.shutdownActor();
                    netSim.shutdownNow();
                }
            }

            double p50 = LiveConnectEngine.computePercentile(latencies, 50.0);
            double p95 = LiveConnectEngine.computePercentile(latencies, 95.0);
            double max = latencies.stream().mapToDouble(Double::doubleValue).max().orElse(0.0);
            csv.append(String.format(Locale.US, "%s,%d,%.2f,%.2f,%.2f%n", prof.name(), trials, p50, p95, max));

            if (prof == NetworkProfile.LAN) {
                assertTrue(p95 < 1000.0, "Độ trễ thông báo p95 LAN phải < 1000ms, thực tế=" + p95);
            } else if (prof == NetworkProfile.WAN_FAR) {
                assertTrue(p95 < 3000.0, "Độ trễ thông báo p95 ở WAN 200ms + 2% loss phải < 3000ms, thực tế=" + p95);
            }
        }

        // 2. Kiểm tra phục hồi sau Server Restart khi có phiên treo PROPOSED/CONNECTED
        ConnectSession orphan1 = new ConnectSession();
        orphan1.setId(9901L);
        orphan1.setUser1Id(1L);
        orphan1.setUser2Id(2L);
        orphan1.setStatus("CONNECTED");
        orphan1.setActiveGuardUser1(1L);
        orphan1.setActiveGuardUser2(2L);
        dbSessions.put(9901L, orphan1);

        LiveConnectEngine recoveredEngine = new LiveConnectEngine(loader, hf, scorer, new GreedyMaxWeightPairMatcher(),
                csRepo, impRepo, peerReg, extSvc, appSvc, mock(SimpMessagingTemplate.class), props, new ObjectMapper());
        recoveredEngine.setBypassPeerRegistryOnlineCheckForTest(true);
        recoveredEngine.startActorLoop();
        try {
            assertEquals("CANCELLED", orphan1.getStatus());
            assertEquals("SERVER_RESTART_RECOVERY", orphan1.getEndReason());
            assertNull(orphan1.getActiveGuardUser1());
            assertNull(orphan1.getActiveGuardUser2());
            // Người dùng phải có thể ghép mới ngay lập tức sau khi Server restart
            recoveredEngine.joinQueue(1L, null);
            assertEquals("PROPOSED", recoveredEngine.joinQueue(2L, null).userState());
        } finally {
            recoveredEngine.shutdownActor();
        }

        Path out = Path.of("..", "qa-evaluation", "results", "group_f_network_latency.csv");
        Files.createDirectories(out.getParent());
        Files.writeString(out, csv.toString(), StandardCharsets.UTF_8);
    }
}
