package com.matching.server.simulation;

import com.matching.server.chat.ChatBatchWriteService;
import com.matching.server.chat.ChatDtos;
import com.matching.server.chat.ChatDtos.ChatSyncUploadRequest;
import com.matching.server.chat.ChatDtos.ConversationSummaryDto;
import com.matching.server.chat.ChatDtos.KeysetHistoryResponse;
import com.matching.server.chat.ChatDtos.SyncMessageItem;
import com.matching.server.chat.ChatHistoryAndSyncService;
import com.matching.server.config.DefaultAvatarCatalog;
import com.matching.server.config.DemoSimulationProperties;
import com.matching.server.dto.AuthDtos;
import com.matching.server.dto.DailyRecommendationDtos.DailyPickCardDto;
import com.matching.server.dto.DailyRecommendationDtos.TodayRecommendationsResponse;
import com.matching.server.dto.ExtendedProfileDtos.PreferenceDto;
import com.matching.server.dto.ExtendedProfileDtos.QuestionAnswerDto;
import com.matching.server.dto.ExtendedProfileDtos.UpdateExtendedProfileRequest;
import com.matching.server.dto.LiveConnectDtos.ConnectStatusResponse;
import com.matching.server.dto.ProfileDto;
import com.matching.server.dto.SwipeDtos;
import com.matching.server.entity.*;
import com.matching.server.matching.connect.LiveConnectEngine;
import com.matching.server.matching.model.ScoringContext;
import com.matching.server.matching.model.UserMatchingSnapshot;
import com.matching.server.matching.scoring.ScoringService;
import com.matching.server.matching.service.DailyRecommendationService;
import com.matching.server.matching.service.MatchingSnapshotLoader;
import com.matching.server.matching.service.MatchingSnapshotLoader.LoadedPopulationBundle;
import com.matching.server.repository.*;
import com.matching.server.service.MatchingAppService;
import com.matching.server.service.PeerRegistryService;
import com.matching.server.service.ProfileExtendedService;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import java.time.LocalDate;
import java.util.*;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = {
        "app.seed.demo-users=false",
        "app.network.udp-enabled=false",
        "app.demo.simulation.enabled=true",
        "app.demo.simulation.purge-on-startup=false",
        "app.demo.simulation.heartbeat-interval-ms=60000",
        "app.demo.simulation.like-back-enabled=true",
        "app.demo.simulation.like-back-threshold=0.55",
        "app.demo.simulation.like-back-delay-min-ms=80",
        "app.demo.simulation.like-back-delay-max-ms=120",
        "app.demo.simulation.live-connect-enabled=true",
        "app.demo.simulation.live-connect-join-delay-ms=150",
        "app.demo.simulation.live-connect-accept-delay-ms=100",
        "app.demo.simulation.live-connect-continue-threshold=0.45",
        "app.demo.simulation.chat-reply-enabled=true",
        "app.demo.simulation.chat-reply-delay-min-ms=80",
        "app.demo.simulation.chat-reply-delay-max-ms=120",
        "app.demo.simulation.chat-max-auto-replies-per-conversation=6"
})
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class DemoUserSimulationTest {

    @Autowired private DemoUserSimulationService simulationService;
    @Autowired private DemoSimulationProperties simulationProperties;
    @Autowired private MatchingAppService matchingAppService;
    @Autowired private ProfileExtendedService profileExtendedService;
    @Autowired private DailyRecommendationService dailyRecommendationService;
    @Autowired private PeerRegistryService peerRegistryService;
    @Autowired private MatchingSnapshotLoader snapshotLoader;
    @Autowired private ScoringService scoringService;
    @Autowired private LiveConnectEngine liveConnectEngine;
    @Autowired private ChatBatchWriteService chatBatchWriteService;
    @Autowired private ChatHistoryAndSyncService chatHistoryAndSyncService;

    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private InterestRepository interestRepository;
    @Autowired private QuestionnaireAnswerRepository qaRepository;
    @Autowired private UserStatsRepository userStatsRepository;
    @Autowired private DailyPickRepository dailyPickRepository;
    @Autowired private SwipeRepository swipeRepository;
    @Autowired private MatchRecordRepository matchRecordRepository;
    @Autowired private ConnectSessionRepository connectSessionRepository;

    @BeforeAll
    void cleanLeftoverTestDataAndEnsurePersonasReady() {
        jdbcTemplate.update("DELETE FROM chat_media");
        jdbcTemplate.update("DELETE FROM messages");
        jdbcTemplate.update("DELETE FROM conversations");
        connectSessionRepository.deleteAll();
        dailyPickRepository.deleteAll();
        swipeRepository.deleteAll();
        matchRecordRepository.deleteAll();

        ensureCanonicalInterestsCatalog();

        String simSuffix = "@" + simulationProperties.getEmailDomain();
        List<User> nonSimUsers = userRepository.findAll().stream()
                .filter(u -> u.getEmail() == null || !u.getEmail().toLowerCase(Locale.ROOT).endsWith(simSuffix.toLowerCase(Locale.ROOT)))
                .toList();
        for (User realUser : nonSimUsers) {
            matchingAppService.deleteAccount(realUser.getId());
        }

        simulationService.initializeSimulatedUsers();
    }

    @Test
    @Order(1)
    @DisplayName("1. Khởi tạo idempotent 24 persona (12 Nam + 12 Nữ), phủ kín 20 sở thích & 4 mục tiêu và online 100%")
    void shouldBootstrap24DiverseOnlinePersonasIdempotently() {
        String simSuffix = "@" + simulationProperties.getEmailDomain();
        List<User> simUsers = userRepository.findByEmailEndingWithIgnoreCase(simSuffix);
        assertEquals(24, simUsers.size(), "Phải có đúng 24 tài khoản mô phỏng");
        assertEquals(24, simulationService.getSimulatedUserIds().size());

        // Gọi lại lần 2 để kiểm tra idempotent
        simulationService.initializeSimulatedUsers();
        assertEquals(24, userRepository.findByEmailEndingWithIgnoreCase(simSuffix).size());

        int maleCount = 0;
        int femaleCount = 0;
        Set<String> coveredInterests = new LinkedHashSet<>();
        Set<RelationshipGoal> coveredGoals = new LinkedHashSet<>();
        Set<String> personaAvatars = new LinkedHashSet<>();

        LoadedPopulationBundle bundle = snapshotLoader.loadPopulationBundle(Set.of(), Map.of());
        for (User u : simUsers) {
            UserMatchingSnapshot snap = bundle.snapshotsByUserId().get(u.getId());
            assertNotNull(snap, "Thiếu snapshot cho persona " + u.getUsername());
            assertTrue(snap.isOnlineNow(), "Persona phải đang ONLINE trong PeerRegistry: " + u.getUsername());
            assertTrue(peerRegistryService.hasActiveWebSession(u.getId()), "Thiếu web session cho " + u.getUsername());
            assertEquals(5, snap.getQuestionnaireAnswers().size(), "Phải đủ 5 câu trả lời bảng hỏi");
            assertEquals(1.0, snap.getProfileCompletion(), 0.01, "Độ hoàn thiện hồ sơ phải đạt 100%");
            assertNotNull(snap.getAvatarUrl(), "Thiếu avatar cho persona " + u.getUsername());
            assertTrue(snap.getAvatarUrl().startsWith("https://"),
                    "Avatar phải là URL ảnh trực tuyến https://: " + snap.getAvatarUrl());
            assertTrue(DefaultAvatarCatalog.isCuratedAvatar(snap.getAvatarUrl()),
                    "Avatar phải thuộc danh mục ảnh thật đã kiểm chứng: " + snap.getAvatarUrl());
            assertFalse(snap.getAvatarUrl().toLowerCase(Locale.ROOT).contains("dicebear"),
                    "Không được dùng DiceBear: " + snap.getAvatarUrl());
            personaAvatars.add(snap.getAvatarUrl());

            if (snap.getGender() == Gender.MALE) maleCount++;
            else if (snap.getGender() == Gender.FEMALE) femaleCount++;

            coveredInterests.addAll(snap.getInterestCodes());
            coveredGoals.add(snap.getRelationshipGoal());
        }

        assertEquals(12, maleCount, "Phải có đúng 12 Nam");
        assertEquals(12, femaleCount, "Phải có đúng 12 Nữ");
        assertEquals(20, coveredInterests.size(), "24 persona phải phủ kín cả 20 sở thích chuẩn: " + coveredInterests);
        assertEquals(4, coveredGoals.size(), "Phải phủ kín 4 mục tiêu mối quan hệ");
        assertEquals(24, personaAvatars.size(), "24 persona phải sở hữu 24 avatar riêng biệt");
    }

    @Test
    @Order(2)
    @DisplayName("2. Khám phá & 5 Gợi ý hôm nay phân hóa rõ theo từng tài khoản và bot không tiêu tốn dailyExposureCap")
    void shouldProduceDistinctPersonalizedTop5AndDiscoverAcrossDifferentAccounts() {
        Long userTechId = registerRealUserWithProfile(
                "simtest_tech", 24, Gender.MALE, Gender.FEMALE, RelationshipGoal.SERIOUS_DATING,
                "Yêu lập trình hệ thống, thiết kế sản phẩm và cà phê sáng.",
                List.of("coding", "design", "coffee", "gaming", "boardgames"),
                new int[]{3, 3, 4, 2, 4}, new int[]{2, 2, 3, 2, 2}
        );
        Long userSportsId = registerRealUserWithProfile(
                "simtest_sports", 24, Gender.MALE, Gender.FEMALE, RelationshipGoal.CASUAL,
                "Chạy bộ mỗi sáng, mê leo núi cuối tuần và thích giao lưu thể thao.",
                List.of("running", "fitness", "hiking", "badminton", "travel"),
                new int[]{5, 4, 4, 5, 4}, new int[]{3, 2, 2, 3, 2}
        );
        Long userCozyId = registerRealUserWithProfile(
                "simtest_cozy", 24, Gender.MALE, Gender.FEMALE, RelationshipGoal.LONG_TERM,
                "Thích đọc sách, tự nấu ăn tại nhà, yêu mèo và sự bình yên.",
                List.of("books", "cooking", "cats", "yoga", "coffee"),
                new int[]{1, 2, 3, 1, 2}, new int[]{3, 2, 2, 3, 2}
        );
        Long userFemaleId = registerRealUserWithProfile(
                "simtest_arts_f", 23, Gender.FEMALE, Gender.MALE, RelationshipGoal.CASUAL,
                "Thích nhạc Indie, phim nhựa, chụp ảnh đường phố và triển lãm nghệ thuật.",
                List.of("music", "photography", "art", "guitar", "coffee"),
                new int[]{3, 3, 2, 2, 3}, new int[]{2, 2, 2, 2, 2}
        );

        // Kiểm tra Khám phá (Discover)
        List<ProfileDto> discoverTech = matchingAppService.getSuggestions(userTechId, null, null, null, null);
        List<ProfileDto> discoverSports = matchingAppService.getSuggestions(userSportsId, null, null, null, null);
        List<ProfileDto> discoverCozy = matchingAppService.getSuggestions(userCozyId, null, null, null, null);
        List<ProfileDto> discoverFemale = matchingAppService.getSuggestions(userFemaleId, null, null, null, null);

        assertTrue(discoverTech.size() >= 10, "User Tech phải có >= 10 ứng viên Khám phá, thực tế=" + discoverTech.size());
        assertTrue(discoverSports.size() >= 10, "User Sports phải có >= 10 ứng viên Khám phá");
        assertTrue(discoverCozy.size() >= 10, "User Cozy phải có >= 10 ứng viên Khám phá");
        assertTrue(discoverFemale.size() >= 10, "User Nữ phải có >= 10 ứng viên Khám phá");
        assertTrue(discoverTech.stream()
                        .filter(p -> simulationService.isSimulatedUser(p.userId()))
                        .allMatch(p -> p.peerNode() != null && p.peerNode().online()),
                "Toàn bộ persona mô phỏng trả về ở Khám phá phải có trạng thái online=true");

        List<Long> top5DiscoverTech = discoverTech.stream().limit(5).map(ProfileDto::userId).toList();
        List<Long> top5DiscoverSports = discoverSports.stream().limit(5).map(ProfileDto::userId).toList();
        List<Long> top5DiscoverCozy = discoverCozy.stream().limit(5).map(ProfileDto::userId).toList();
        assertNotEquals(top5DiscoverTech, top5DiscoverSports, "Top 5 Khám phá giữa Tech và Sports phải khác nhau");
        assertNotEquals(top5DiscoverSports, top5DiscoverCozy, "Top 5 Khám phá giữa Sports và Cozy phải khác nhau");
        assertNotEquals(top5DiscoverTech, top5DiscoverCozy, "Top 5 Khám phá giữa Tech và Cozy phải khác nhau");

        // Kiểm tra 5 Gợi ý hôm nay (Daily Picks)
        TodayRecommendationsResponse recTech = dailyRecommendationService.getTodayRecommendations(userTechId);
        TodayRecommendationsResponse recSports = dailyRecommendationService.getTodayRecommendations(userSportsId);
        TodayRecommendationsResponse recCozy = dailyRecommendationService.getTodayRecommendations(userCozyId);
        TodayRecommendationsResponse recFemale = dailyRecommendationService.getTodayRecommendations(userFemaleId);

        assertEquals(5, recTech.picks().size(), "Phải trả về đủ 5 Gợi ý hôm nay cho User Tech");
        assertEquals(5, recSports.picks().size(), "Phải trả về đủ 5 Gợi ý hôm nay cho User Sports");
        assertEquals(5, recCozy.picks().size(), "Phải trả về đủ 5 Gợi ý hôm nay cho User Cozy");
        assertEquals(5, recFemale.picks().size(), "Phải trả về đủ 5 Gợi ý hôm nay cho User Nữ");

        List<Long> top5DailyTech = recTech.picks().stream().map(DailyPickCardDto::candidateUserId).toList();
        List<Long> top5DailySports = recSports.picks().stream().map(DailyPickCardDto::candidateUserId).toList();
        List<Long> top5DailyCozy = recCozy.picks().stream().map(DailyPickCardDto::candidateUserId).toList();

        assertNotEquals(top5DailyTech.get(0), top5DailySports.get(0), "Top-1 Daily Pick của Tech và Sports phải khác nhau");
        assertNotEquals(top5DailySports.get(0), top5DailyCozy.get(0), "Top-1 Daily Pick của Sports và Cozy phải khác nhau");
        assertNotEquals(top5DailyTech.get(0), top5DailyCozy.get(0), "Top-1 Daily Pick của Tech và Cozy phải khác nhau");
        assertTrue(Set.of("sim_bao_tram", "sim_minh_thu", "sim_khanh_linh")
                        .contains(recTech.picks().get(0).candidateUsername()),
                "Top-1 của Tech phải là persona cụm Tech, thực tế=" + recTech.picks().get(0).candidateUsername());
        assertTrue(Set.of("sim_gia_han", "sim_quynh_nhu", "sim_phuong_thao")
                        .contains(recSports.picks().get(0).candidateUsername()),
                "Top-1 của Sports phải là persona cụm Sports, thực tế=" + recSports.picks().get(0).candidateUsername());
        assertTrue(Set.of("sim_ngoc_diep", "sim_tuong_vy")
                        .contains(recCozy.picks().get(0).candidateUsername()),
                "Top-1 của Cozy phải là persona cụm Cozy, thực tế=" + recCozy.picks().get(0).candidateUsername());
        assertTrue(recTech.picks().stream()
                        .filter(p -> simulationService.isSimulatedUser(p.candidateUserId()))
                        .allMatch(DailyPickCardDto::online),
                "Các thẻ gợi ý mô phỏng hôm nay phải hiển thị trạng thái online=true");
        assertTrue(recTech.picks().stream().anyMatch(DailyPickCardDto::explorationSlot),
                "Với >= 10 ứng viên, Khe khám phá Softmax phải được kích hoạt");

        // Chạy lô Daily Batch và xác nhận không sinh daily_picks cho các bot với tư cách người xem
        dailyRecommendationService.runScheduledDailyBatch();
        Set<Long> simIds = simulationService.getSimulatedUserIds();
        List<DailyPick> allTodayPicks = dailyPickRepository.findByPickDate(LocalDate.now());
        long botViewerPickCount = allTodayPicks.stream()
                .filter(dp -> simIds.contains(dp.getUserId()))
                .count();
        assertEquals(0L, botViewerPickCount, "Bot không được tiêu tốn exposure cap với tư cách viewer");
    }

    @Test
    @Order(3)
    @DisplayName("3. Thích lại có chọn lọc: hợp gu -> Match thật + lời chào mở đầu; lệch gu -> tự bỏ qua")
    void shouldSimulateSelectiveLikeBackMatchAndOpeningMessage() throws Exception {
        Long realTechUserId = registerRealUserWithProfile(
                "simtest_like_high", 24, Gender.MALE, Gender.FEMALE, RelationshipGoal.SERIOUS_DATING,
                "Kỹ sư phần mềm yêu thiết kế UI/UX, thích uống cà phê và chơi board game.",
                List.of("coding", "design", "coffee", "boardgames"),
                new int[]{3, 3, 5, 2, 4}, new int[]{2, 2, 3, 2, 2}
        );
        Long realCozyUserId = registerRealUserWithProfile(
                "simtest_like_low", 24, Gender.MALE, Gender.FEMALE, RelationshipGoal.LONG_TERM,
                "Hướng nội thích đọc sách tại nhà, nấu ăn ấm cúng và yêu mèo.",
                List.of("books", "cats", "yoga"),
                new int[]{1, 1, 3, 1, 1}, new int[]{3, 2, 2, 3, 2}
        );

        Long highCompatBotId = userRepository.findByUsername("sim_bao_tram").orElseThrow().getId();
        Long lowCompatBotId = userRepository.findByUsername("sim_yen_nhi").orElseThrow().getId();

        LoadedPopulationBundle bundle = snapshotLoader.loadPopulationBundle(Set.of(), Map.of());
        double pHigh = scoringService.scoreOneWay(
                bundle.snapshotsByUserId().get(highCompatBotId),
                bundle.snapshotsByUserId().get(realTechUserId),
                bundle.scoringContext()
        );
        double pLow = scoringService.scoreOneWay(
                bundle.snapshotsByUserId().get(lowCompatBotId),
                bundle.snapshotsByUserId().get(realCozyUserId),
                bundle.scoringContext()
        );
        assertTrue(pHigh >= simulationProperties.getLikeBackThreshold(),
                "Cặp Tech kỳ vọng đạt ngưỡng Like-back, thực tế=" + pHigh);
        assertTrue(pLow < simulationProperties.getLikeBackThreshold(),
                "Cặp lệch gu kỳ vọng dưới ngưỡng Like-back, thực tế=" + pLow);

        // 1. User thật Like persona hợp gu -> Match + lời chào tự động
        matchingAppService.swipe(realTechUserId, new SwipeDtos.SwipeRequest(highCompatBotId, true));
        awaitCondition(4000, () -> matchRecordRepository.findBetweenUsers(realTechUserId, highCompatBotId).isPresent(),
                "Persona hợp gu phải tự động Thích lại để tạo MatchRecord");
        awaitCondition(4000, () -> {
            List<ConversationSummaryDto> convs = chatHistoryAndSyncService.listConversations(realTechUserId);
            return convs.stream().anyMatch(c -> Objects.equals(c.partnerUserId(), highCompatBotId) && c.lastMessageId() != null);
        }, "Persona phải gửi lời chào mở đầu sau khi Match");

        // 2. User thật Like persona lệch gu -> Bot tự động bỏ qua (SKIP), không Match
        matchingAppService.swipe(realCozyUserId, new SwipeDtos.SwipeRequest(lowCompatBotId, true));
        awaitCondition(4000, () -> swipeRepository.findBySwiperIdAndTargetId(lowCompatBotId, realCozyUserId).isPresent(),
                "Persona lệch gu phải phản hồi Swipe (SKIP)");
        Swipe botReverseSwipe = swipeRepository.findBySwiperIdAndTargetId(lowCompatBotId, realCozyUserId).orElseThrow();
        assertFalse(botReverseSwipe.isLiked(), "Persona lệch gu không được Like lại");
        assertTrue(matchRecordRepository.findBetweenUsers(realCozyUserId, lowCompatBotId).isEmpty(),
                "Không được tạo Match với persona lệch gu");
    }

    @Test
    @Order(4)
    @DisplayName("4. Ghép nối trực tiếp theo yêu cầu: ghép với bot hợp gu, mở lời, trả lời ngữ cảnh, Tiếp tục kết bạn & tự rời khi user hủy")
    void shouldSimulateFullLiveConnectLifecycleAndContextualChatReply() throws Exception {
        Long realLcUserId = registerRealUserWithProfile(
                "simtest_lc_user", 24, Gender.MALE, Gender.FEMALE, RelationshipGoal.SERIOUS_DATING,
                "Thích lập trình, cà phê sáng, thiết kế sản phẩm và chơi board game.",
                List.of("coding", "design", "coffee", "gaming", "boardgames"),
                new int[]{3, 3, 4, 2, 4}, new int[]{2, 2, 3, 2, 2}
        );

        liveConnectEngine.joinQueue(realLcUserId, "test-lc-join");

        awaitCondition(5000, () -> "PROPOSED".equalsIgnoreCase(liveConnectEngine.getCurrentStatus(realLcUserId).userState()),
                "Live Connect phải đề xuất một persona tương thích sau độ trễ cấu hình");

        ConnectStatusResponse proposed = liveConnectEngine.getCurrentStatus(realLcUserId);
        Long sessionId = proposed.activeSession().sessionId();
        Long partnerBotId = proposed.activeSession().partner().userId();
        assertTrue(simulationService.isSimulatedUser(partnerBotId), "Đối phương được ghép phải là persona mô phỏng");

        liveConnectEngine.acceptProposal(realLcUserId, sessionId, "test-lc-acc");
        awaitCondition(4000, () -> "CONNECTED".equalsIgnoreCase(liveConnectEngine.getCurrentStatus(realLcUserId).userState()),
                "Phiên Live Connect phải chuyển sang CONNECTED sau khi cả hai chấp nhận");

        // Chờ lời chào mở đầu trong phiên Live Connect
        awaitCondition(4000, () -> {
            List<ConversationSummaryDto> convs = chatHistoryAndSyncService.listConversations(realLcUserId);
            return convs.stream().anyMatch(c -> Objects.equals(c.partnerUserId(), partnerBotId) && c.lastMessageId() != null);
        }, "Persona phải mở lời khi phiên Live Connect kết nối");

        Long conversationId = chatHistoryAndSyncService.listConversations(realLcUserId).stream()
                .filter(c -> Objects.equals(c.partnerUserId(), partnerBotId))
                .findFirst().orElseThrow().conversationId();

        // Người dùng gửi 1 tin nhắn -> bot trả lời theo ngữ cảnh và không tự lặp
        chatBatchWriteService.submitSyncBatch(realLcUserId, new ChatSyncUploadRequest(List.of(
                new SyncMessageItem(
                        UUID.randomUUID().toString(),
                        partnerBotId,
                        conversationId,
                        ChatDtos.MSG_TYPE_TEXT,
                        "Chào bạn, cuối tuần này bạn thường đi đâu uống cà phê?",
                        null, null, null, null,
                        System.currentTimeMillis()
                )
        )));

        awaitCondition(4000, () -> {
            KeysetHistoryResponse hist = chatHistoryAndSyncService.getConversationHistoryKeyset(realLcUserId, conversationId, null, 30);
            return hist.messages().size() >= 3
                    && Objects.equals(hist.messages().get(hist.messages().size() - 1).senderId(), partnerBotId);
        }, "Persona phải trả lời tin nhắn của người dùng theo ngữ cảnh");

        Thread.sleep(250);
        KeysetHistoryResponse stableHist = chatHistoryAndSyncService.getConversationHistoryKeyset(realLcUserId, conversationId, null, 30);
        assertEquals(3, stableHist.messages().size(), "Không được tự phản hồi lặp lại tin nhắn của chính mình");

        // Chọn Tiếp tục kết bạn -> bot đồng thuận -> tạo MatchRecord thật
        liveConnectEngine.endSession(realLcUserId, sessionId, "CONTINUE_FRIEND", null, 3, "test-lc-cont");
        awaitCondition(4000, () -> "ENDED".equalsIgnoreCase(liveConnectEngine.getCurrentStatus(realLcUserId).userState())
                        && matchRecordRepository.findBetweenUsers(realLcUserId, partnerBotId).isPresent(),
                "Persona phải đồng thuận Tiếp tục kết bạn và tạo MatchRecord thật");

        // Kiểm tra trường hợp user vào hàng đợi rồi hủy ngay -> không còn bot kẹt trong hàng đợi
        Long quickLeaveUserId = registerRealUserWithProfile(
                "simtest_lc_leave", 25, Gender.MALE, Gender.FEMALE, RelationshipGoal.CASUAL,
                "Thích nghe nhạc Indie và nhiếp ảnh.",
                List.of("music", "photography", "coffee"),
                new int[]{3, 3, 2, 2, 3}, new int[]{2, 2, 2, 2, 2}
        );
        liveConnectEngine.joinQueue(quickLeaveUserId, "test-quick-join");
        liveConnectEngine.leaveQueue(quickLeaveUserId);
        Thread.sleep(350);
        assertEquals(0, liveConnectEngine.getMetricsSnapshot().currentQueuedUsers(),
                "Khi user rời hàng đợi, không được để sót bot nào kẹt trong hàng đợi");
    }

    @Test
    @Order(5)
    @DisplayName("5. Dọn sạch toàn bộ 24 tài khoản mô phỏng mà không ảnh hưởng dữ liệu người dùng thật")
    void shouldPurgeAllSimulatedUsersWithoutAffectingRealUsers() {
        String simSuffix = "@" + simulationProperties.getEmailDomain();
        int realCountBefore = (int) userRepository.findAll().stream()
                .filter(u -> u.getEmail() == null || !u.getEmail().toLowerCase(Locale.ROOT).endsWith(simSuffix.toLowerCase(Locale.ROOT)))
                .count();
        assertTrue(realCountBefore > 0, "Phải có người dùng thật trước khi kiểm thử dọn dẹp");

        int purged = simulationService.purgeAllSimulatedUsers();
        assertEquals(24, purged, "Phải xóa đủ 24 tài khoản mô phỏng");
        assertEquals(0, userRepository.findByEmailEndingWithIgnoreCase(simSuffix).size(),
                "Không được còn tài khoản mô phỏng nào trong CSDL");
        assertTrue(simulationService.getSimulatedUserIds().isEmpty());

        for (User remaining : userRepository.findAll()) {
            assertFalse(remaining.getEmail() != null && remaining.getEmail().endsWith(simSuffix));
        }
        assertEquals(realCountBefore, userRepository.count(),
                "Toàn bộ người dùng thật phải được giữ nguyên vẹn");
    }

    private Long registerRealUserWithProfile(
            String username,
            int age,
            Gender gender,
            Gender preferredGender,
            RelationshipGoal goal,
            String bio,
            List<String> interests,
            int[] qAnswers,
            int[] qWeights
    ) {
        AuthDtos.AuthResponse reg = matchingAppService.register(new AuthDtos.RegisterRequest(
                username,
                username + "@real.qa.local",
                "RealPass#123",
                username,
                age,
                gender,
                preferredGender,
                bio,
                String.join(",", interests),
                null
        ));

        List<QuestionAnswerDto> answerDtos = new ArrayList<>();
        for (int i = 0; i < ProfileExtendedService.CANONICAL_QUESTIONS.size(); i++) {
            answerDtos.add(new QuestionAnswerDto(
                    ProfileExtendedService.CANONICAL_QUESTIONS.get(i).code(),
                    qAnswers[i],
                    qWeights[i]
            ));
        }

        profileExtendedService.updateMyExtendedProfile(reg.userId(), new UpdateExtendedProfileRequest(
                username,
                age,
                gender,
                bio,
                DefaultAvatarCatalog.pickAvatarForUser(reg.userId(), username, gender),
                interests,
                new PreferenceDto(preferredGender, 18, 35, goal),
                answerDtos
        ));
        return reg.userId();
    }

    private void ensureCanonicalInterestsCatalog() {
        Map<String, String[]> canonical = new LinkedHashMap<>();
        canonical.put("coding", new String[]{"Lập trình & Công nghệ", "TECH"});
        canonical.put("coffee", new String[]{"Cà phê & Quán xá", "LIFESTYLE"});
        canonical.put("photography", new String[]{"Nhiếp ảnh", "ARTS"});
        canonical.put("music", new String[]{"Âm nhạc & Indie", "ARTS"});
        canonical.put("travel", new String[]{"Du lịch & Khám phá", "OUTDOORS"});
        canonical.put("art", new String[]{"Nghệ thuật & Triển lãm", "ARTS"});
        canonical.put("books", new String[]{"Đọc sách", "CULTURE"});
        canonical.put("cooking", new String[]{"Nấu ăn & Ẩm thực", "LIFESTYLE"});
        canonical.put("cats", new String[]{"Thú cưng & Yêu mèo", "LIFESTYLE"});
        canonical.put("movie", new String[]{"Điện ảnh & Phim", "ARTS"});
        canonical.put("badminton", new String[]{"Cầu lông", "SPORTS"});
        canonical.put("guitar", new String[]{"Đàn Guitar & Acoustic", "ARTS"});
        canonical.put("gaming", new String[]{"Trò chơi điện tử", "TECH"});
        canonical.put("fitness", new String[]{"Gym & Thể hình", "SPORTS"});
        canonical.put("hiking", new String[]{"Leo núi & Cắm trại", "OUTDOORS"});
        canonical.put("running", new String[]{"Chạy bộ", "SPORTS"});
        canonical.put("design", new String[]{"Thiết kế UI/UX", "TECH"});
        canonical.put("languages", new String[]{"Ngoại ngữ & Giao lưu", "CULTURE"});
        canonical.put("yoga", new String[]{"Thiền & Yoga", "SPORTS"});
        canonical.put("boardgames", new String[]{"Board Games", "LIFESTYLE"});

        for (Map.Entry<String, String[]> entry : canonical.entrySet()) {
            Interest item = interestRepository.findByCodeIgnoreCase(entry.getKey())
                    .orElseGet(() -> new Interest(entry.getKey(), entry.getValue()[0], entry.getValue()[1]));
            item.setNameVi(entry.getValue()[0]);
            item.setCategory(entry.getValue()[1]);
            interestRepository.save(item);
        }
        interestRepository.flush();
    }

    private void awaitCondition(long timeoutMs, Supplier<Boolean> condition, String failureMessage)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (Boolean.TRUE.equals(condition.get())) {
                return;
            }
            Thread.sleep(40);
        }
        assertTrue(Boolean.TRUE.equals(condition.get()), failureMessage);
    }
}
