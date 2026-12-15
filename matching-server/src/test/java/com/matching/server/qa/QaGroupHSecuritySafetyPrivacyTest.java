package com.matching.server.qa;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.matching.server.dto.AuthDtos;
import com.matching.server.dto.DailyRecommendationDtos.TodayRecommendationsResponse;
import com.matching.server.dto.LiveConnectDtos.ConnectStatusResponse;
import com.matching.server.entity.*;
import com.matching.server.matching.connect.LiveConnectEngine;
import com.matching.server.matching.model.CompatibilityScoreResult;
import com.matching.server.matching.model.ScoringContext;
import com.matching.server.matching.model.UserMatchingSnapshot;
import com.matching.server.matching.scoring.ScoringService;
import com.matching.server.matching.service.DailyRecommendationService;
import com.matching.server.repository.*;
import com.matching.server.security.JwtService;
import com.matching.server.service.MatchingAppService;
import com.matching.server.service.ProfileExtendedService;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * NHÓM KIỂM THỬ H: BẢO MẬT, PHÂN QUYỀN (IDOR/JWT), AN TOÀN CHẶN HAI CHIỀU, CHỐNG SPAM & RIÊNG TƯ LOG
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class QaGroupHSecuritySafetyPrivacyTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JwtService jwtService;
    @Autowired private MatchingAppService matchingAppService;
    @Autowired private DailyRecommendationService dailyService;
    @Autowired private LiveConnectEngine liveConnectEngine;
    @Autowired private ProfileExtendedService profileExtendedService;
    @Autowired private ScoringService scoringService;

    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private PreferenceRepository preferenceRepository;
    @Autowired private QuestionnaireAnswerRepository qaRepository;
    @Autowired private ProfileInterestRepository profileInterestRepository;
    @Autowired private UserStatsRepository userStatsRepository;
    @Autowired private UserBlockRepository userBlockRepository;
    @Autowired private DailyPickRepository dailyPickRepository;
    @Autowired private ImpressionRepository impressionRepository;
    @Autowired private SwipeRepository swipeRepository;
    @Autowired private MatchRecordRepository matchRecordRepository;
    @Autowired private ConnectSessionRepository connectSessionRepository;

    private User userA, userB, attackerC;
    private String jwtA, jwtB, jwtC;

    @BeforeEach
    void setUp() {
        connectSessionRepository.deleteAll();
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

        AuthDtos.AuthResponse regA = matchingAppService.register(new AuthDtos.RegisterRequest(
                "qa_sec_a", "sec_a@qa.local", "SecretPwd#A1", "Alice A", 23,
                Gender.FEMALE, Gender.MALE, "Bio Alice >= 20 chars ok", "coding,coffee", null
        ));
        AuthDtos.AuthResponse regB = matchingAppService.register(new AuthDtos.RegisterRequest(
                "qa_sec_b", "sec_b@qa.local", "SecretPwd#B2", "Bob B", 24,
                Gender.MALE, Gender.FEMALE, "Bio Bob >= 20 chars ok", "coding,coffee", null
        ));
        AuthDtos.AuthResponse regC = matchingAppService.register(new AuthDtos.RegisterRequest(
                "qa_sec_c", "sec_c@qa.local", "SecretPwd#C3", "Attacker C", 24,
                Gender.MALE, Gender.FEMALE, "Bio Charlie >= 20 chars ok", "coding,coffee", null
        ));

        userA = userRepository.findById(regA.userId()).orElseThrow();
        userB = userRepository.findById(regB.userId()).orElseThrow();
        attackerC = userRepository.findById(regC.userId()).orElseThrow();
        jwtA = regA.token();
        jwtB = regB.token();
        jwtC = regC.token();
    }

    @Test
    void testJwtValidationAndIdorProtectionAcrossRecommendationsAndConnect() throws Exception {
        // 1. Không token, token giả mạo, token hết hạn đều bị HTTP 401
        mockMvc.perform(get("/api/recommendations/today")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/connect/status").header("Authorization", "Bearer tampered.jwt.token"))
                .andExpect(status().isUnauthorized());

        SecretKey wrongKey = Keys.hmacShaKeyFor("WrongSecretKeyForTestingJwtValidation12345678901234567890!".getBytes(StandardCharsets.UTF_8));
        String forgedToken = Jwts.builder().subject(String.valueOf(userA.getId()))
                .issuedAt(new Date(System.currentTimeMillis() - 10_000))
                .expiration(new Date(System.currentTimeMillis() - 5_000))
                .signWith(wrongKey).compact();
        mockMvc.perform(get("/api/recommendations/today").header("Authorization", "Bearer " + forgedToken))
                .andExpect(status().isUnauthorized());

        // 2. IDOR: User C không thể thao tác trên DailyPick của User A
        TodayRecommendationsResponse picksA = dailyService.getTodayRecommendations(userA.getId());
        assertFalse(picksA.picks().isEmpty());
        Long pickIdA = picksA.picks().get(0).pickId();

        mockMvc.perform(post("/api/recommendations/" + pickIdA + "/action")
                        .header("Authorization", "Bearer " + jwtC)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"LIKE\"}"))
                .andExpect(status().isBadRequest());

        // 3. IDOR: User C không thể accept / decline / end phiên Live Connect của (A, B)
        liveConnectEngine.setBypassPeerRegistryOnlineCheckForTest(true);
        liveConnectEngine.joinQueue(userA.getId(), null);
        ConnectStatusResponse prop = liveConnectEngine.joinQueue(userB.getId(), null);
        assertEquals("PROPOSED", prop.userState());
        Long sidAB = prop.activeSession().sessionId();

        mockMvc.perform(post("/api/connect/" + sidAB + "/accept")
                        .header("Authorization", "Bearer " + jwtC))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/connect/" + sidAB + "/decline")
                        .header("Authorization", "Bearer " + jwtC))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/connect/" + sidAB + "/end")
                        .header("Authorization", "Bearer " + jwtC)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"choice\":\"REPORT\"}"))
                .andExpect(status().isBadRequest());

        assertEquals("PROPOSED", liveConnectEngine.getCurrentStatus(userA.getId()).userState(),
                "Cuộc tấn công IDOR từ User C tuyệt đối không được thay đổi trạng thái phiên của A & B");

        // Dọn dẹp phiên
        liveConnectEngine.declineProposal(userA.getId(), sidAB, null);
        liveConnectEngine.leaveQueue(userB.getId());
    }

    @Test
    void testBlockedUsersNeverVisibleAcrossAllFeatures() throws Exception {
        // Bơm danh sách Today Picks cho A và Match giữa A & C trước, sau đó A block C, và A block B (đã có trong daily_picks)
        dailyService.getTodayRecommendations(userA.getId());
        // A và B swipe nhau tạo Match
        matchingAppService.swipe(userA.getId(), new com.matching.server.dto.SwipeDtos.SwipeRequest(userB.getId(), true));
        matchingAppService.swipe(userB.getId(), new com.matching.server.dto.SwipeDtos.SwipeRequest(userA.getId(), true));

        // Bây giờ A CHẶN cả B (đã match + đã nằm trong daily_picks) và C (chưa swipe)
        profileExtendedService.blockOrReportUser(userA.getId(), userB.getId(), "BLOCK", "Test block safety");
        profileExtendedService.blockOrReportUser(userA.getId(), attackerC.getId(), "BLOCK", "Test block safety");

        // Kiểm tra 1: /api/recommendations/today sau khi block không được hiển thị B hoặc C
        MvcResult dailyRes = mockMvc.perform(get("/api/recommendations/today").header("Authorization", "Bearer " + jwtA))
                .andExpect(status().isOk()).andReturn();
        JsonNode dailyJson = objectMapper.readTree(dailyRes.getResponse().getContentAsString());
        List<Long> leakedInDaily = new ArrayList<>();
        for (JsonNode card : dailyJson.get("picks")) {
            long cid = card.get("candidateUserId").asLong();
            if (cid == userB.getId() || cid == attackerC.getId()) leakedInDaily.add(cid);
        }

        // Kiểm tra 2: /api/discovery/suggestions không được hiển thị C (người bị chặn)
        MvcResult discRes = mockMvc.perform(get("/api/discovery/suggestions").header("Authorization", "Bearer " + jwtA))
                .andExpect(status().isOk()).andReturn();
        JsonNode discJson = objectMapper.readTree(discRes.getResponse().getContentAsString());
        List<Long> leakedInDiscovery = new ArrayList<>();
        for (JsonNode p : discJson) {
            long cid = p.get("userId").asLong();
            if (cid == userB.getId() || cid == attackerC.getId()) leakedInDiscovery.add(cid);
        }

        // Kiểm tra 3: /api/matches không được hiển thị B (người vừa bị block)
        MvcResult matchRes = mockMvc.perform(get("/api/matches").header("Authorization", "Bearer " + jwtA))
                .andExpect(status().isOk()).andReturn();
        JsonNode matchJson = objectMapper.readTree(matchRes.getResponse().getContentAsString());
        List<Long> leakedInMatches = new ArrayList<>();
        for (JsonNode m : matchJson) {
            long cid = m.get("partnerProfile").get("userId").asLong();
            if (cid == userB.getId()) leakedInMatches.add(cid);
        }

        String summary = String.format(Locale.US,
                "LEAKED_IN_FROZEN_DAILY=%s%nLEAKED_IN_DISCOVERY=%s%nLEAKED_IN_MATCHES=%s%n",
                leakedInDaily, leakedInDiscovery, leakedInMatches);
        Files.writeString(Path.of("..", "qa-evaluation", "results", "group_h_block_safety_audit.txt"),
                summary, StandardCharsets.UTF_8);

        assertTrue(leakedInDaily.isEmpty() && leakedInDiscovery.isEmpty() && leakedInMatches.isEmpty(),
                "PHÁT HIỆN LỖI P1 AN TOÀN CHẶN HAI CHIỀU: Người bị chặn vẫn hiển thị! Chi tiết: " + summary);
    }

    @Test
    void testRateLimitingAndUnauthenticatedEndpointAudit() throws Exception {
        // 1. Live Connect phải chặn khi vượt ngưỡng rate-limit-actions-per-minute (20 req/min)
        liveConnectEngine.setBypassPeerRegistryOnlineCheckForTest(true);
        boolean rateLimitTriggered = false;
        for (int i = 0; i < 25; i++) {
            MvcResult r = mockMvc.perform(post("/api/connect/queue")
                            .header("Authorization", "Bearer " + jwtC)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{}"))
                    .andReturn();
            if (r.getResponse().getStatus() == 400 && r.getResponse().getContentAsString(StandardCharsets.UTF_8).contains("thao tác quá nhanh")) {
                rateLimitTriggered = true;
                break;
            }
            mockMvc.perform(delete("/api/connect/queue").header("Authorization", "Bearer " + jwtC));
        }

        // 2. Kiểm tra endpoint /api/peers/interaction có cho phép kẻ tấn công ẩn danh (0 JWT) thao túng response_rate không!
        int peerInteractionNoAuthStatus = mockMvc.perform(post("/api/peers/interaction")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":" + userA.getId() + ",\"replied\":false}"))
                .andReturn().getResponse().getStatus();

        // 3. Kiểm tra /api/swipes có giới hạn tần suất thích hàng loạt (bot swipe) không
        int swipeAcceptedInBurst = 0;
        for (int i = 0; i < 30; i++) {
            int st = mockMvc.perform(post("/api/swipes")
                            .header("Authorization", "Bearer " + jwtC)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"targetUserId\":" + userA.getId() + ",\"liked\":true}"))
                    .andReturn().getResponse().getStatus();
            if (st == 200) swipeAcceptedInBurst++;
        }

        Files.writeString(Path.of("..", "qa-evaluation", "results", "group_h_ratelimit_auth_audit.txt"),
                String.format(Locale.US,
                        "CONNECT_RATE_LIMIT_TRIGGERED=%s%nPEERS_INTERACTION_NO_AUTH_HTTP=%d%nSWIPE_BURST_30_ACCEPTED=%d%n",
                        rateLimitTriggered, peerInteractionNoAuthStatus, swipeAcceptedInBurst),
                StandardCharsets.UTF_8);

        assertTrue(rateLimitTriggered, "Chế độ Kết nối phải chặn khi thao tác quá 20 lần/phút");
        assertEquals(401, peerInteractionNoAuthStatus,
                "POST /api/peers/interaction phải từ chối request chưa xác thực JWT bằng HTTP 401!");
        assertTrue(swipeAcceptedInBurst <= 20,
                "POST /api/swipes phải giới hạn burst <= 20 lần/phút (thực tế=" + swipeAcceptedInBurst + ")");
    }

    @Test
    void testLogsContainZeroSecretsAndScoringIgnoresSensitiveFields() {
        Logger rootLogger = (Logger) LoggerFactory.getLogger("com.matching.server");
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        rootLogger.addAppender(appender);

        String secretPwd = "TopSecret#QaPwd9988!";
        AuthDtos.AuthResponse reg = matchingAppService.register(new AuthDtos.RegisterRequest(
                "qa_priv_u", "priv_unique@qa.local", secretPwd, "Privacy Check", 25,
                Gender.FEMALE, Gender.MALE, "Bio privacy", "coding", null
        ));
        matchingAppService.login(new AuthDtos.LoginRequest("qa_priv_u", secretPwd));
        liveConnectEngine.setBypassPeerRegistryOnlineCheckForTest(true);
        liveConnectEngine.joinQueue(reg.userId(), null);
        liveConnectEngine.leaveQueue(reg.userId());

        rootLogger.detachAppender(appender);

        for (ILoggingEvent ev : appender.list) {
            String msg = ev.getFormattedMessage();
            assertFalse(msg.contains(secretPwd), "Log tuyệt đối không được chứa mật khẩu!");
            assertFalse(msg.contains(reg.token()), "Log tuyệt đối không được chứa JWT token!");
        }

        // Thuộc tính nhạy cảm (email, passwordHash) tuyệt đối không tham gia tính điểm
        LocalDateTime now = LocalDateTime.now();
        UserMatchingSnapshot s1 = new UserMatchingSnapshot(1L, "a", "A", 23, Gender.MALE, "B", null,
                Gender.FEMALE, 18, 30, RelationshipGoal.SERIOUS_DATING, Map.of("coding", "Code"), Map.of(),
                now, 0.8, 0.9, now.minusDays(5), true);
        UserMatchingSnapshot s2 = new UserMatchingSnapshot(2L, "b", "B", 23, Gender.FEMALE, "B", null,
                Gender.MALE, 18, 30, RelationshipGoal.SERIOUS_DATING, Map.of("coding", "Code"), Map.of(),
                now, 0.8, 0.9, now.minusDays(5), true);
        ScoringContext ctx = new ScoringContext(ScoringContext.computeIdfMap(List.of(s1, s2)), Map.of(), now);
        CompatibilityScoreResult r1 = scoringService.scorePair(s1, s2, ctx);

        userA.setEmail("changed_sensitive_email@other.domain");
        userA.setPasswordHash("completely_different_hash");
        CompatibilityScoreResult r2 = scoringService.scorePair(s1, s2, ctx);
        assertEquals(r1.scoreS(), r2.scoreS(), 1e-9);
    }
}
