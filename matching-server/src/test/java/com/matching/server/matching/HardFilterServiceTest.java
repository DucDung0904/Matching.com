package com.matching.server.matching;

import com.matching.server.config.MatchingProperties;
import com.matching.server.entity.Gender;
import com.matching.server.entity.RelationshipGoal;
import com.matching.server.matching.filter.HardFilterContext;
import com.matching.server.matching.filter.HardFilterService;
import com.matching.server.matching.model.UserMatchingSnapshot;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit Test kiểm chứng toàn bộ quy tắc Lọc cứng 2 chiều (Đặc tả Mục A):
 * - Khớp giới tính & khoảng tuổi 2 chiều (A chấp nhận B và B chấp nhận A)
 * - Loại chính mình, người đã chặn/báo cáo (2 chiều), người đã match
 * - Loại người đã skip trong cửa sổ 14 ngày (và giảm xuống 7 ngày khi quần thể nhỏ)
 * - Chế độ Kết nối trực tiếp: bắt buộc online, không trong phiên khác, nghỉ 24 giờ trừ khi đã thích nhau 2 chiều.
 */
class HardFilterServiceTest {

    private MatchingProperties properties;
    private HardFilterService hardFilterService;
    private LocalDateTime now;

    @BeforeEach
    void setUp() {
        properties = new MatchingProperties();
        hardFilterService = new HardFilterService(properties);
        now = LocalDateTime.of(2026, 11, 23, 12, 0);
    }

    private UserMatchingSnapshot buildUser(
            Long id, int age, Gender gender, Gender prefGender, int minAge, int maxAge, boolean online
    ) {
        return new UserMatchingSnapshot(
                id,
                "user" + id,
                "User " + id,
                age,
                gender,
                "Bio",
                null,
                prefGender,
                minAge,
                maxAge,
                RelationshipGoal.SERIOUS_DATING,
                Map.of("coding", "Lập trình", "coffee", "Cà phê"),
                Map.of(),
                now,
                0.5,
                0.8,
                now.minusDays(5),
                online
        );
    }

    @Test
    void testTwoWayDemographicFilterRequiresMutualAcceptance() {
        UserMatchingSnapshot maleA = buildUser(1L, 22, Gender.MALE, Gender.FEMALE, 19, 25, true);
        UserMatchingSnapshot femaleB = buildUser(2L, 21, Gender.FEMALE, Gender.MALE, 20, 26, true);
        assertTrue(hardFilterService.passesReciprocalDemographicFilter(maleA, femaleB));

        // B chỉ tìm người từ 24..30 tuổi -> A (22 tuổi) không nằm trong khoảng tuổi B mong muốn -> PHẢI LOẠI
        UserMatchingSnapshot femaleStrictAge = buildUser(3L, 21, Gender.FEMALE, Gender.MALE, 24, 30, true);
        assertFalse(hardFilterService.passesReciprocalDemographicFilter(maleA, femaleStrictAge));

        // B chỉ tìm FEMALE -> không khớp giới tính của A (MALE) -> PHẢI LOẠI
        UserMatchingSnapshot femaleSeekingFemale = buildUser(4L, 21, Gender.FEMALE, Gender.FEMALE, 18, 30, true);
        assertFalse(hardFilterService.passesReciprocalDemographicFilter(maleA, femaleSeekingFemale));
    }

    @Test
    void testBlocksMatchesAndSelfAreAlwaysExcluded() {
        UserMatchingSnapshot u1 = buildUser(1L, 22, Gender.MALE, Gender.ALL, 18, 30, true);
        UserMatchingSnapshot u2 = buildUser(2L, 21, Gender.FEMALE, Gender.ALL, 18, 30, true);
        UserMatchingSnapshot u3 = buildUser(3L, 22, Gender.FEMALE, Gender.ALL, 18, 30, true);

        Set<String> blocks = Set.of(HardFilterContext.symmetricPairKey(1L, 2L));
        Set<String> matches = Set.of(HardFilterContext.symmetricPairKey(1L, 3L));

        HardFilterContext ctx = new HardFilterContext(
                20, blocks, matches, Set.of(), Map.of(), Set.of(), Map.of(), now
        );

        // Loại chính mình
        assertFalse(hardFilterService.passesDailyRecommendationFilter(u1, u1, ctx));
        // Loại người đã chặn/báo cáo (cả 2 chiều 1->2 và 2->1)
        assertFalse(hardFilterService.passesDailyRecommendationFilter(u1, u2, ctx));
        assertFalse(hardFilterService.passesDailyRecommendationFilter(u2, u1, ctx));
        // Loại người đã match
        assertFalse(hardFilterService.passesDailyRecommendationFilter(u1, u3, ctx));
    }

    @Test
    void testAdaptiveSkipCooldownWindowBetweenSmallAndLargePopulations() {
        UserMatchingSnapshot u1 = buildUser(1L, 22, Gender.MALE, Gender.ALL, 18, 30, true);
        UserMatchingSnapshot u2 = buildUser(2L, 21, Gender.FEMALE, Gender.ALL, 18, 30, true);

        // u1 đã Skip u2 cách đây 10 ngày
        Map<String, LocalDateTime> skips = Map.of(
                HardFilterContext.directedPairKey(1L, 2L), now.minusDays(10)
        );

        // Quần thể lớn (30 người > 15): cửa sổ ẩn = 14 ngày -> 10 ngày vẫn bị ẩn
        HardFilterContext largePoolCtx = new HardFilterContext(
                30, Set.of(), Set.of(), Set.of(), skips, Set.of(), Map.of(), now
        );
        assertFalse(hardFilterService.passesDailyRecommendationFilter(u1, u2, largePoolCtx));

        // Quần thể nhỏ (6 người <= 15): cửa sổ ẩn rút xuống 7 ngày -> sau 10 ngày được phép hiện lại
        HardFilterContext smallPoolCtx = new HardFilterContext(
                6, Set.of(), Set.of(), Set.of(), skips, Set.of(), Map.of(), now
        );
        assertTrue(hardFilterService.passesDailyRecommendationFilter(u1, u2, smallPoolCtx));
    }

    @Test
    void testLiveConnectRequiresOnlineNoActiveSessionAnd24hCooldownUnlessMutualLike() {
        UserMatchingSnapshot u1Online = buildUser(1L, 22, Gender.MALE, Gender.ALL, 18, 30, true);
        UserMatchingSnapshot u2Online = buildUser(2L, 21, Gender.FEMALE, Gender.ALL, 18, 30, true);
        UserMatchingSnapshot u3Offline = buildUser(3L, 21, Gender.FEMALE, Gender.ALL, 18, 30, false);

        // 1. Offline bị loại
        HardFilterContext cleanCtx = new HardFilterContext(
                10, Set.of(), Set.of(), Set.of(), Map.of(), Set.of(), Map.of(), now
        );
        assertTrue(hardFilterService.passesLiveConnectFilter(u1Online, u2Online, cleanCtx));
        assertFalse(hardFilterService.passesLiveConnectFilter(u1Online, u3Offline, cleanCtx));

        // 2. Đang trong phiên khác bị loại
        HardFilterContext busyCtx = new HardFilterContext(
                10, Set.of(), Set.of(), Set.of(), Map.of(), Set.of(2L), Map.of(), now
        );
        assertFalse(hardFilterService.passesLiveConnectFilter(u1Online, u2Online, busyCtx));

        // 3. Vừa ghép cách đây 5 giờ (< 24h) và CHƯA thích nhau 2 chiều -> Bị chặn bởi thời gian nghỉ 24h
        Map<String, LocalDateTime> recentConnect = Map.of(
                HardFilterContext.symmetricPairKey(1L, 2L), now.minusHours(5)
        );
        HardFilterContext cooldownCtx = new HardFilterContext(
                10, Set.of(), Set.of(), Set.of(), Map.of(), Set.of(), recentConnect, now
        );
        assertFalse(hardFilterService.passesLiveConnectFilter(u1Online, u2Online, cooldownCtx));

        // 4. Vừa ghép cách đây 5 giờ NHƯNG hai bên đã thích nhau -> Được miễn thời gian nghỉ 24h
        Set<String> mutualLikes = Set.of(
                HardFilterContext.directedPairKey(1L, 2L),
                HardFilterContext.directedPairKey(2L, 1L)
        );
        HardFilterContext mutualLikeCtx = new HardFilterContext(
                10, Set.of(), Set.of(), mutualLikes, Map.of(), Set.of(), recentConnect, now
        );
        assertTrue(hardFilterService.passesLiveConnectFilter(u1Online, u2Online, mutualLikeCtx));
    }
}
