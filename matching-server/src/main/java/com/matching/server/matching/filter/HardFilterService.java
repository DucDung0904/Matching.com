package com.matching.server.matching.filter;

import com.matching.server.config.MatchingProperties;
import com.matching.server.entity.Gender;
import com.matching.server.matching.model.UserMatchingSnapshot;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;

/**
 * Bộ Lọc Cứng 2 Chiều (Hard Filter Service - Đặc tả Mục A):
 * Áp dụng TRƯỚC mọi bước chấm điểm cho cả 2 tính năng (5 Gợi ý mỗi ngày & Kết nối trực tiếp).
 * Nguyên tắc #6: Không bao giờ nới lỏng bộ lọc cứng và điều kiện an toàn dưới bất kỳ điều kiện nào.
 */
@Service
public class HardFilterService {

    private final MatchingProperties properties;

    public HardFilterService(MatchingProperties properties) {
        this.properties = properties;
    }

    /**
     * Kiểm tra khớp giới tính và khoảng tuổi mong muốn HAI CHIỀU:
     * A chấp nhận giới tính + tuổi của B VÀ B chấp nhận giới tính + tuổi của A.
     */
    public boolean passesReciprocalDemographicFilter(UserMatchingSnapshot userA, UserMatchingSnapshot userB) {
        if (userA == null || userB == null) return false;
        return acceptsDemographicsOneWay(userA, userB) && acceptsDemographicsOneWay(userB, userA);
    }

    public boolean acceptsDemographicsOneWay(UserMatchingSnapshot viewer, UserMatchingSnapshot candidate) {
        Gender pref = viewer.getPreferredGender();
        boolean genderOk = (pref == null || pref == Gender.ALL || pref == candidate.getGender());
        boolean ageOk = (candidate.getAge() >= viewer.getMinAge() && candidate.getAge() <= viewer.getMaxAge());
        return genderOk && ageOk;
    }

    /**
     * Số ngày ẩn người đã Bỏ qua (Skip):
     * - Mặc định: skipCooldownDays (14 ngày)
     * - Khi quần thể nhỏ (<= smallPoolThreshold, mặc định 15 người): smallPoolSkipCooldownDays (7 ngày)
     */
    public int resolveEffectiveSkipCooldownDays(int totalPopulationSize) {
        MatchingProperties.HardFilter hf = properties.getHardFilter();
        if (totalPopulationSize > 0 && totalPopulationSize <= hf.getSmallPoolThreshold()) {
            return hf.getSmallPoolSkipCooldownDays();
        }
        return hf.getSkipCooldownDays();
    }

    /**
     * Lọc cứng cho Tính năng 1 (Gợi ý 5 người mỗi ngày cho user A):
     * - Không phải chính mình
     * - Không bị chặn/báo cáo (2 chiều)
     * - Chưa Match với nhau
     * - A chưa Like B trước đó
     * - A chưa Skip B trong cửa sổ gần đây (14 ngày, hoặc 7 ngày khi quần thể nhỏ)
     * - Khớp giới tính & khoảng tuổi mong muốn HAI CHIỀU
     */
    public boolean passesDailyRecommendationFilter(
            UserMatchingSnapshot userA,
            UserMatchingSnapshot candidateB,
            HardFilterContext context
    ) {
        if (userA == null || candidateB == null || context == null) return false;
        Long idA = userA.getUserId();
        Long idB = candidateB.getUserId();

        if (Objects.equals(idA, idB)) return false;
        if (context.isBlockedEitherWay(idA, idB)) return false;
        if (context.isAlreadyMatched(idA, idB)) return false;
        if (context.hasUserLiked(idA, idB)) return false;

        int skipWindowDays = resolveEffectiveSkipCooldownDays(context.getTotalPopulationSize());
        if (context.wasSkippedWithinDays(idA, idB, skipWindowDays)) return false;

        return passesReciprocalDemographicFilter(userA, candidateB);
    }

    /**
     * Lọc danh sách toàn bộ ứng viên thỏa lọc cứng cho userA trong Tính năng 1.
     */
    public List<UserMatchingSnapshot> filterCandidatesForDaily(
            UserMatchingSnapshot userA,
            Collection<UserMatchingSnapshot> allUsers,
            HardFilterContext context
    ) {
        List<UserMatchingSnapshot> eligible = new ArrayList<>();
        if (userA == null || allUsers == null) return eligible;
        for (UserMatchingSnapshot candidate : allUsers) {
            if (passesDailyRecommendationFilter(userA, candidate, context)) {
                eligible.add(candidate);
            }
        }
        return eligible;
    }

    /**
     * Lọc cứng cho Tính năng 2 (Chế độ kết nối trực tiếp giữa 2 người A và B trong hàng đợi):
     * - Không phải chính mình
     * - Không bị chặn/báo cáo (2 chiều)
     * - Chưa Match với nhau
     * - Không ai vừa Skip người kia trong cửa sổ gần đây (14 ngày / 7 ngày)
     * - Khớp giới tính & khoảng tuổi mong muốn HAI CHIỀU
     * - Cả A và B đều đang ONLINE (heartbeat UDP còn hạn)
     * - Cả A và B đều KHÔNG nằm trong phiên kết nối khác đang hoạt động
     * - Không trong thời gian nghỉ 24 giờ với cùng đối phương (TRỪ KHI hai bên đã thích nhau)
     */
    public boolean passesLiveConnectFilter(
            UserMatchingSnapshot userA,
            UserMatchingSnapshot userB,
            HardFilterContext context
    ) {
        if (userA == null || userB == null || context == null) return false;
        Long idA = userA.getUserId();
        Long idB = candidateId(userB);

        if (Objects.equals(idA, idB)) return false;
        if (!userA.isOnlineNow() || !userB.isOnlineNow()) return false;
        if (context.isInActiveConnectSession(idA) || context.isInActiveConnectSession(idB)) return false;
        if (context.isBlockedEitherWay(idA, idB)) return false;
        if (context.isAlreadyMatched(idA, idB)) return false;

        int skipWindowDays = resolveEffectiveSkipCooldownDays(context.getTotalPopulationSize());
        if (context.wasSkippedWithinDays(idA, idB, skipWindowDays)
                || context.wasSkippedWithinDays(idB, idA, skipWindowDays)) {
            return false;
        }

        if (!passesReciprocalDemographicFilter(userA, userB)) {
            return false;
        }

        int cooldownHours = properties.getHardFilter().getConnectPairCooldownHours();
        if (context.hadConnectSessionWithinHours(idA, idB, cooldownHours) && !context.isMutualLike(idA, idB)) {
            return false;
        }

        return true;
    }

    private Long candidateId(UserMatchingSnapshot u) {
        return u.getUserId();
    }
}
