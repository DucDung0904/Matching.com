package com.matching.server.qa;

import com.matching.server.dto.AuthDtos;
import com.matching.server.dto.DailyRecommendationDtos.DailyPickCardDto;
import com.matching.server.dto.DailyRecommendationDtos.RecommendationActionRequest;
import com.matching.server.dto.LiveConnectDtos.ConnectStatusResponse;
import com.matching.server.entity.DailyPick;
import com.matching.server.entity.Gender;
import com.matching.server.entity.UserStats;
import com.matching.server.matching.connect.LiveConnectEngine;
import com.matching.server.matching.metrics.MatchingMetricsService;
import com.matching.server.matching.metrics.MatchingMetricsService.UnifiedMatchingMetricsDto;
import com.matching.server.matching.service.DailyRecommendationService;
import com.matching.server.repository.*;
import com.matching.server.service.MatchingAppService;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.flywaydb.core.Flyway;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistry;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.test.context.ActiveProfiles;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * NHÓM KIỂM THỬ J: TOÀN VẸN DỮ LIỆU, MIGRATION FLYWAY (EMPTY & LEGACY), HOÀN TÁC & ĐỐI CHIẾU METRICS
 */
@SpringBootTest
@ActiveProfiles("test")
class QaGroupJDataIntegrityAndMigrationTest {

    @Autowired private MatchingAppService matchingAppService;
    @Autowired private DailyRecommendationService dailyService;
    @Autowired private LiveConnectEngine liveConnectEngine;
    @Autowired private MatchingMetricsService metricsService;
    @Autowired private MeterRegistry meterRegistry;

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

    private static final String MYSQL_PARAMS = "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Ho_Chi_Minh&characterEncoding=UTF-8";

    @Test
    void testFlywayMigrationOnEmptyAndLegacyPopulatedSchemasPlusUndoAudit() throws Exception {
        // 1. Schema trống: clean + migrate V1, V2 & V3
        String emptyUrl = "jdbc:mysql://127.0.0.1:3306/matching_p2p_qa_mig_empty" + MYSQL_PARAMS;
        Flyway flywayEmpty = Flyway.configure()
                .dataSource(emptyUrl, "root", "")
                .locations("classpath:db/migration")
                .cleanDisabled(false)
                .load();
        flywayEmpty.clean();
        var emptyRes = flywayEmpty.migrate();
        assertEquals(5, emptyRes.migrationsExecuted, "Phải thực thi đủ V1, V2, V3, V4 và V5 trên CSDL trống");

        try (Connection conn = DriverManager.getConnection(emptyUrl, "root", "");
             Statement st = conn.createStatement()) {
            ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM interests");
            assertTrue(rs.next() && rs.getInt(1) == 20, "V2 phải khởi tạo đủ 20 sở thích chuẩn");
            ResultSet rsConv = st.executeQuery("SELECT COUNT(*) FROM conversations");
            assertTrue(rsConv.next() && rsConv.getInt(1) == 0, "V3 phải tạo bảng conversations");
            ResultSet rsMsg = st.executeQuery("SELECT COUNT(*) FROM messages");
            assertTrue(rsMsg.next() && rsMsg.getInt(1) == 0, "V3 phải tạo bảng messages");
            ResultSet rsMedia = st.executeQuery("SELECT COUNT(*) FROM chat_media");
            assertTrue(rsMedia.next() && rsMedia.getInt(1) == 0, "V3 phải tạo bảng chat_media");
        }

        // 2. Schema legacy đã có dữ liệu V1 -> migrate lên V2 & V3 không mất dữ liệu cũ và backfill preferences + user_stats
        String legacyUrl = "jdbc:mysql://127.0.0.1:3306/matching_p2p_qa_mig_legacy" + MYSQL_PARAMS;
        Flyway flywayLegacyReset = Flyway.configure()
                .dataSource(legacyUrl, "root", "")
                .locations("classpath:db/migration")
                .cleanDisabled(false)
                .load();
        flywayLegacyReset.clean();

        // Chạy duy nhất V1 trước để mô phỏng CSDL cũ trước khi nâng cấp module Matching
        Flyway flywayV1Only = Flyway.configure()
                .dataSource(legacyUrl, "root", "")
                .locations("classpath:db/migration")
                .target("1")
                .load();
        flywayV1Only.migrate();

        try (Connection conn = DriverManager.getConnection(legacyUrl, "root", "");
             Statement st = conn.createStatement()) {
            st.executeUpdate("INSERT INTO users (id, username, email, password_hash, created_at) VALUES (101, 'legacy_a', 'la@qa', 'h', NOW(6)), (102, 'legacy_b', 'lb@qa', 'h', NOW(6))");
            st.executeUpdate("INSERT INTO profiles (id, user_id, display_name, age, gender, interested_in, bio, interests, updated_at) VALUES (1, 101, 'Legacy A', 24, 'MALE', 'FEMALE', 'Bio A', 'coding', NOW(6)), (2, 102, 'Legacy B', 22, 'FEMALE', 'MALE', 'Bio B', 'coding', NOW(6))");
            st.executeUpdate("INSERT INTO swipes (swiper_id, target_id, liked, created_at) VALUES (101, 102, 1, NOW(6)), (102, 101, 1, NOW(6))");
            st.executeUpdate("INSERT INTO matches (user1_id, user2_id, matched_at) VALUES (101, 102, NOW(6))");
        }

        Flyway flywayUpgradeV2V3 = Flyway.configure()
                .dataSource(legacyUrl, "root", "")
                .locations("classpath:db/migration")
                .load();
        var upgradeRes = flywayUpgradeV2V3.migrate();
        assertEquals(4, upgradeRes.migrationsExecuted, "V2, V3, V4 và V5 phải chạy thêm trên CSDL legacy V1");

        try (Connection conn = DriverManager.getConnection(legacyUrl, "root", "");
             Statement st = conn.createStatement()) {
            ResultSet rsUsers = st.executeQuery("SELECT COUNT(*) FROM users");
            assertTrue(rsUsers.next() && rsUsers.getInt(1) == 2, "Không được làm mất dữ liệu users cũ");
            ResultSet rsMatches = st.executeQuery("SELECT COUNT(*) FROM matches");
            assertTrue(rsMatches.next() && rsMatches.getInt(1) == 1, "Không được làm mất dữ liệu matches cũ");
            ResultSet rsPrefs = st.executeQuery("SELECT COUNT(*) FROM preferences WHERE user_id IN (101,102)");
            assertTrue(rsPrefs.next() && rsPrefs.getInt(1) == 2, "V2 phải backfill preferences cho user cũ");
            ResultSet rsStats = st.executeQuery("SELECT COUNT(*) FROM user_stats WHERE user_id IN (101,102)");
            assertTrue(rsStats.next() && rsStats.getInt(1) == 2, "V2 phải backfill user_stats cho user cũ");

            // Kiểm chứng hoàn tác U3 trên schema legacy không làm mất dữ liệu V1/V2
            st.execute("DROP TABLE IF EXISTS chat_media");
            st.execute("DROP TABLE IF EXISTS messages");
            st.execute("DROP TABLE IF EXISTS conversations");
            ResultSet rsUsersAfterUndo = st.executeQuery("SELECT COUNT(*) FROM users");
            assertTrue(rsUsersAfterUndo.next() && rsUsersAfterUndo.getInt(1) == 2, "Hoàn tác U3 không được ảnh hưởng bảng users V1/V2");
        }

        // 3. Kiểm tra khả năng hoàn tác (Undo Migration scripts U1/U2) và Hibernate strict validate parity
        Resource[] undoScripts = new PathMatchingResourcePatternResolver().getResources("classpath:db/migration/U*.sql");

        String schemaValidationError = "NONE";
        StandardServiceRegistry ssr = null;
        try {
            ssr = new StandardServiceRegistryBuilder()
                    .applySetting("hibernate.connection.url", emptyUrl)
                    .applySetting("hibernate.connection.username", "root")
                    .applySetting("hibernate.connection.password", "")
                    .applySetting("hibernate.connection.driver_class", "com.mysql.cj.jdbc.Driver")
                    .applySetting("hibernate.physical_naming_strategy", "org.hibernate.boot.model.naming.CamelCaseToUnderscoresNamingStrategy")
                    .applySetting("hibernate.implicit_naming_strategy", "org.springframework.boot.orm.jpa.hibernate.SpringImplicitNamingStrategy")
                    .applySetting("hibernate.hbm2ddl.auto", "validate")
                    .build();
            MetadataSources sources = new MetadataSources(ssr);
            for (Class<?> cls : new Class<?>[]{
                    com.matching.server.entity.User.class,
                    com.matching.server.entity.Profile.class,
                    com.matching.server.entity.Preference.class,
                    com.matching.server.entity.Interest.class,
                    com.matching.server.entity.ProfileInterest.class,
                    com.matching.server.entity.QuestionnaireAnswer.class,
                    com.matching.server.entity.UserBlock.class,
                    com.matching.server.entity.UserStats.class,
                    com.matching.server.entity.Impression.class,
                    com.matching.server.entity.DailyPick.class,
                    com.matching.server.entity.ConnectSession.class,
                    com.matching.server.entity.Swipe.class,
                    com.matching.server.entity.MatchRecord.class
            }) {
                sources.addAnnotatedClass(cls);
            }
            sources.buildMetadata().buildSessionFactory().close();
        } catch (Throwable ex) {
            schemaValidationError = ex.getMessage();
            if (ex.getCause() != null) schemaValidationError += " | CAUSE: " + ex.getCause().getMessage();
        } finally {
            if (ssr != null) StandardServiceRegistryBuilder.destroy(ssr);
        }

        String migAudit = String.format(Locale.US,
                "EMPTY_MIGRATION_OK=true%nLEGACY_UPGRADE_OK=true%nUNDO_SCRIPTS_COUNT=%d%nSTRICT_HIBERNATE_VALIDATE_RESULT=%s%n",
                undoScripts.length, schemaValidationError);
        Files.writeString(Path.of("..", "qa-evaluation", "results", "group_j_migration_audit.txt"),
                migAudit, StandardCharsets.UTF_8);

        assertTrue(undoScripts.length > 0,
                "Thư mục db/migration phải có script hoàn tác (U*.sql) để rollback nếu cần.");
        assertEquals("NONE", schemaValidationError,
                "Hibernate strict validate phải khớp 100% với Flyway SQL schema!");
    }

    @Test
    void testDataConsistencyZeroOrphansAndMetricsParityWithManualCounts() throws Exception {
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

        AuthDtos.AuthResponse u1 = matchingAppService.register(new AuthDtos.RegisterRequest(
                "qa_j1", "j1@qa.local", "123456", "J1", 23, Gender.MALE, Gender.FEMALE, "Bio J1 >= 20 characters", "coding,coffee", null));
        AuthDtos.AuthResponse u2 = matchingAppService.register(new AuthDtos.RegisterRequest(
                "qa_j2", "j2@qa.local", "123456", "J2", 22, Gender.FEMALE, Gender.MALE, "Bio J2 >= 20 characters", "coding,coffee", null));
        AuthDtos.AuthResponse u3 = matchingAppService.register(new AuthDtos.RegisterRequest(
                "qa_j3", "j3@qa.local", "123456", "J3", 24, Gender.FEMALE, Gender.MALE, "Bio J3 >= 20 characters", "music,travel", null));

        // 1. Luồng Daily Picks: u1 LIKE u2, u1 SKIP u3
        List<DailyPickCardDto> picksU1 = dailyService.getTodayRecommendations(u1.userId()).picks();
        assertEquals(2, picksU1.size());
        for (DailyPickCardDto c : picksU1) {
            if (c.candidateUserId().equals(u2.userId())) {
                dailyService.recordAction(u1.userId(), c.pickId(), new RecommendationActionRequest("LIKE", 1200L, null, "like-u2"));
            } else {
                dailyService.recordAction(u1.userId(), c.pickId(), new RecommendationActionRequest("SKIP", 800L, "Chưa hợp", "skip-u3"));
            }
        }

        // 2. Đối chiếu bảng daily_picks, impressions, user_stats không có mồ côi
        List<DailyPick> dpList = dailyPickRepository.findByPickDate(LocalDate.now());
        for (DailyPick dp : dpList) {
            assertNotNull(dp.getImpressionId());
            var impOpt = impressionRepository.findById(dp.getImpressionId());
            assertTrue(impOpt.isPresent(), "daily_pick không được trỏ tới impression không tồn tại");
            assertEquals(dp.getCandidateId(), impOpt.get().getCandidateId());
        }
        UserStats u2Stats = userStatsRepository.findById(u2.userId()).orElseThrow();
        assertTrue(u2Stats.getImpressionsToday() >= 1 && u2Stats.getImpressionsTotal() >= 1);

        // 3. Luồng Live Connect với u4 (người chưa bị Skip) tạo 1 phiên thật và kiểm tra active_guard được dọn sạch
        AuthDtos.AuthResponse u4 = matchingAppService.register(new AuthDtos.RegisterRequest(
                "qa_j4", "j4@qa.local", "123456", "J4", 23, Gender.FEMALE, Gender.MALE, "Bio J4 >= 20 characters", "coding,coffee", null));
        liveConnectEngine.setBypassPeerRegistryOnlineCheckForTest(true);
        liveConnectEngine.joinQueue(u1.userId(), null);
        ConnectStatusResponse prop = liveConnectEngine.joinQueue(u4.userId(), null);
        assertEquals("PROPOSED", prop.userState());
        Long sid = prop.activeSession().sessionId();
        liveConnectEngine.acceptProposal(u1.userId(), sid, null);
        liveConnectEngine.acceptProposal(u4.userId(), sid, null);
        liveConnectEngine.endSession(u1.userId(), sid, "END", null, 4, null);
        assertTrue(connectSessionRepository.findAllActiveSessions().isEmpty(), "Phiên ENDED phải xóa sạch guard ở DB");

        // 4. Đối chiếu tất cả chỉ số từ MatchingMetricsService + Micrometer Gauges với số tự đếm
        UnifiedMatchingMetricsDto unified = metricsService.computeUnifiedMetrics(LocalDate.now());
        assertEquals(4, unified.dailyRecommendations().totalUsersInPopulation());
        assertEquals(1, unified.dailyRecommendations().usersWithDailyPicks());
        assertEquals(2, unified.dailyRecommendations().totalPicksAllocated());
        assertEquals(2, unified.dailyRecommendations().totalActedPicks());
        assertEquals(1, unified.dailyRecommendations().likePicksCount());
        assertEquals(1.0, unified.dailyRecommendations().hitAt5Rate(), 1e-6);
        assertEquals(0.5, unified.dailyRecommendations().oneWayLikeRateOnActed(), 1e-6);
        assertEquals(0, unified.liveConnect().doubleMatchViolationCount());
        assertTrue(unified.liveConnect().totalCompletedConnectedSessions() >= 1);
        assertTrue(unified.liveConnect().conversationsAtLeastNCount() >= 1);

        Gauge hitGauge = meterRegistry.find("matching.daily.hit_at_5").gauge();
        Gauge doubleMatchGauge = meterRegistry.find("matching.connect.double_match_violations").gauge();
        assertNotNull(hitGauge, "Micrometer Gauge matching.daily.hit_at_5 phải được đăng ký");
        assertNotNull(doubleMatchGauge, "Micrometer Gauge matching.connect.double_match_violations phải được đăng ký");
        assertEquals(unified.dailyRecommendations().hitAt5Rate(), hitGauge.value(), 1e-4);
        assertEquals(0.0, doubleMatchGauge.value(), 1e-6);

        Files.writeString(Path.of("..", "qa-evaluation", "results", "group_j_metrics_parity.txt"),
                String.format(Locale.US,
                        "DAILY_HIT_AT_5=%.4f (GAUGE=%.4f)%nONE_WAY_LIKE=%.4f%nCOMPLETED_CONNECT=%d%nGE_N_CONV=%d%nDOUBLE_MATCH_VIOLATIONS=%.0f%n",
                        unified.dailyRecommendations().hitAt5Rate(), hitGauge.value(),
                        unified.dailyRecommendations().oneWayLikeRateOnActed(),
                        unified.liveConnect().totalCompletedConnectedSessions(),
                        unified.liveConnect().conversationsAtLeastNCount(),
                        doubleMatchGauge.value()),
                StandardCharsets.UTF_8);
    }
}
