package com.matching.server.matching.service;

import com.matching.server.config.MatchingProperties;
import com.matching.server.dto.PeerNodeDto;
import com.matching.server.entity.*;
import com.matching.server.matching.filter.HardFilterContext;
import com.matching.server.matching.model.ScoringContext;
import com.matching.server.matching.model.UserMatchingSnapshot;
import com.matching.server.matching.model.UserMatchingSnapshot.QuestionAnswerValue;
import com.matching.server.repository.*;
import com.matching.server.service.PeerRegistryService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Dịch vụ nạp dữ liệu chuẩn hóa của quần thể người dùng từ MySQL + PeerRegistryService
 * lên bộ nhớ theo lô (Batch Snapshot) để tránh truy vấn N+1 khi chạy thuật toán.
 */
@Service
public class MatchingSnapshotLoader {

    public record LoadedPopulationBundle(
            Map<Long, UserMatchingSnapshot> snapshotsByUserId,
            ScoringContext scoringContext,
            HardFilterContext hardFilterContext
    ) {}

    private final UserRepository userRepository;
    private final ProfileRepository profileRepository;
    private final InterestRepository interestRepository;
    private final ProfileInterestRepository profileInterestRepository;
    private final PreferenceRepository preferenceRepository;
    private final QuestionnaireAnswerRepository questionnaireAnswerRepository;
    private final UserStatsRepository userStatsRepository;
    private final UserBlockRepository userBlockRepository;
    private final SwipeRepository swipeRepository;
    private final MatchRecordRepository matchRecordRepository;
    private final ImpressionRepository impressionRepository;
    private final PeerRegistryService peerRegistryService;
    private final MatchingProperties matchingProperties;

    public MatchingSnapshotLoader(
            UserRepository userRepository,
            ProfileRepository profileRepository,
            InterestRepository interestRepository,
            ProfileInterestRepository profileInterestRepository,
            PreferenceRepository preferenceRepository,
            QuestionnaireAnswerRepository questionnaireAnswerRepository,
            UserStatsRepository userStatsRepository,
            UserBlockRepository userBlockRepository,
            SwipeRepository swipeRepository,
            MatchRecordRepository matchRecordRepository,
            ImpressionRepository impressionRepository,
            PeerRegistryService peerRegistryService,
            MatchingProperties matchingProperties
    ) {
        this.userRepository = userRepository;
        this.profileRepository = profileRepository;
        this.interestRepository = interestRepository;
        this.profileInterestRepository = profileInterestRepository;
        this.preferenceRepository = preferenceRepository;
        this.questionnaireAnswerRepository = questionnaireAnswerRepository;
        this.userStatsRepository = userStatsRepository;
        this.userBlockRepository = userBlockRepository;
        this.swipeRepository = swipeRepository;
        this.matchRecordRepository = matchRecordRepository;
        this.impressionRepository = impressionRepository;
        this.peerRegistryService = peerRegistryService;
        this.matchingProperties = matchingProperties;
    }

    @Transactional(readOnly = true)
    public Map<Long, UserMatchingSnapshot> loadSnapshotsForUsers(Collection<Long> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return Collections.emptyMap();
        }
        LocalDateTime now = LocalDateTime.now();
        List<Profile> profiles = profileRepository.findAllByUserIdIn(userIds);
        if (profiles.isEmpty()) {
            return Collections.emptyMap();
        }

        Map<Long, Interest> interestsById = interestRepository.findAll().stream()
                .collect(Collectors.toMap(Interest::getId, i -> i));
        Map<Long, List<ProfileInterest>> profileInterestsByUser = profileInterestRepository.findByUserIdIn(userIds).stream()
                .collect(Collectors.groupingBy(ProfileInterest::getUserId));
        Map<Long, Preference> prefsByUser = preferenceRepository.findAllById(userIds).stream()
                .collect(Collectors.toMap(Preference::getUserId, p -> p));
        Map<Long, List<QuestionnaireAnswer>> qaByUser = questionnaireAnswerRepository.findByUserIdIn(userIds).stream()
                .collect(Collectors.groupingBy(QuestionnaireAnswer::getUserId));
        Map<Long, UserStats> statsByUser = userStatsRepository.findAllById(userIds).stream()
                .collect(Collectors.toMap(UserStats::getUserId, s -> s));

        Map<Long, UserMatchingSnapshot> snapshots = new LinkedHashMap<>();
        for (Profile p : profiles) {
            User u = p.getUser();
            Long uid = u.getId();
            snapshots.put(uid, buildSnapshot(
                    p, u, prefsByUser.get(uid), statsByUser.get(uid),
                    interestsById,
                    profileInterestsByUser.getOrDefault(uid, Collections.emptyList()),
                    qaByUser.getOrDefault(uid, Collections.emptyList()),
                    now
            ));
        }
        return snapshots;
    }

    @Transactional(readOnly = true)
    public LoadedPopulationBundle loadPopulationBundle(
            Set<Long> activeConnectSessionUsers,
            Map<String, LocalDateTime> lastConnectSessionAtSymmetric
    ) {
        LocalDateTime now = LocalDateTime.now();

        Map<Long, User> usersById = userRepository.findAll().stream()
                .collect(Collectors.toMap(User::getId, u -> u));
        List<Profile> profiles = profileRepository.findAll();

        Map<Long, Interest> interestsById = interestRepository.findAll().stream()
                .collect(Collectors.toMap(Interest::getId, i -> i));

        Map<Long, List<ProfileInterest>> profileInterestsByUser = profileInterestRepository.findAll().stream()
                .collect(Collectors.groupingBy(ProfileInterest::getUserId));

        Map<Long, Preference> prefsByUser = preferenceRepository.findAll().stream()
                .collect(Collectors.toMap(Preference::getUserId, p -> p));

        Map<Long, List<QuestionnaireAnswer>> qaByUser = questionnaireAnswerRepository.findAll().stream()
                .collect(Collectors.groupingBy(QuestionnaireAnswer::getUserId));

        Map<Long, UserStats> statsByUser = userStatsRepository.findAll().stream()
                .collect(Collectors.toMap(UserStats::getUserId, s -> s));

        Map<Long, UserMatchingSnapshot> snapshots = new LinkedHashMap<>();

        for (Profile p : profiles) {
            Long uid = p.getUser().getId();
            snapshots.put(uid, buildSnapshot(
                    p,
                    usersById.getOrDefault(uid, p.getUser()),
                    prefsByUser.get(uid),
                    statsByUser.get(uid),
                    interestsById,
                    profileInterestsByUser.getOrDefault(uid, Collections.emptyList()),
                    qaByUser.getOrDefault(uid, Collections.emptyList()),
                    now
            ));
        }

        // Xây dựng HardFilterContext & lịch sử Like cho ScoringContext
        Set<String> blockedSymmetric = new HashSet<>();
        for (UserBlock b : userBlockRepository.findAll()) {
            blockedSymmetric.add(HardFilterContext.symmetricPairKey(b.getActorId(), b.getTargetId()));
        }

        Set<String> matchedSymmetric = new HashSet<>();
        for (MatchRecord m : matchRecordRepository.findAll()) {
            matchedSymmetric.add(HardFilterContext.symmetricPairKey(m.getUser1().getId(), m.getUser2().getId()));
        }

        Set<String> directedLikes = new HashSet<>();
        Map<String, LocalDateTime> directedLastSkipAt = new HashMap<>();
        Map<Long, Set<Long>> likedTargetIdsByUser = new HashMap<>();

        for (Swipe s : swipeRepository.findAll()) {
            Long swiperId = s.getSwiper().getId();
            Long targetId = s.getTarget().getId();
            if (s.isLiked()) {
                directedLikes.add(HardFilterContext.directedPairKey(swiperId, targetId));
                likedTargetIdsByUser.computeIfAbsent(swiperId, k -> new LinkedHashSet<>()).add(targetId);
            } else {
                String key = HardFilterContext.directedPairKey(swiperId, targetId);
                LocalDateTime prev = directedLastSkipAt.get(key);
                if (prev == null || s.getCreatedAt().isAfter(prev)) {
                    directedLastSkipAt.put(key, s.getCreatedAt());
                }
            }
        }

        // Bổ sung hành động LIKE / SKIP từ bảng impressions (truy vấn nhẹ 5 cột, bỏ qua TEXT JSON)
        for (Object[] row : impressionRepository.findLightweightSignals()) {
            if (row == null || row.length < 5 || row[0] == null || row[1] == null) continue;
            Long uid = ((Number) row[0]).longValue();
            Long cid = ((Number) row[1]).longValue();
            String action = row[2] != null ? String.valueOf(row[2]) : "";
            LocalDateTime actionAt = row[3] instanceof LocalDateTime dt ? dt : null;
            LocalDateTime shownAt = row[4] instanceof LocalDateTime dt ? dt : null;
            if ("LIKE".equalsIgnoreCase(action) || "ACCEPT".equalsIgnoreCase(action)) {
                directedLikes.add(HardFilterContext.directedPairKey(uid, cid));
                likedTargetIdsByUser.computeIfAbsent(uid, k -> new LinkedHashSet<>()).add(cid);
            } else if ("SKIP".equalsIgnoreCase(action)) {
                String key = HardFilterContext.directedPairKey(uid, cid);
                LocalDateTime ts = actionAt != null ? actionAt : shownAt;
                LocalDateTime prev = directedLastSkipAt.get(key);
                if (prev == null || (ts != null && ts.isAfter(prev))) {
                    directedLastSkipAt.put(key, ts);
                }
            }
        }

        Map<Long, List<UserMatchingSnapshot>> likedSnapshotsByUser = new HashMap<>();
        for (Map.Entry<Long, Set<Long>> entry : likedTargetIdsByUser.entrySet()) {
            List<UserMatchingSnapshot> list = new ArrayList<>();
            for (Long tid : entry.getValue()) {
                UserMatchingSnapshot snap = snapshots.get(tid);
                if (snap != null) list.add(snap);
            }
            likedSnapshotsByUser.put(entry.getKey(), list);
        }

        Map<String, Double> idfMap = ScoringContext.computeIdfMap(snapshots.values());
        ScoringContext scoringContext = new ScoringContext(idfMap, likedSnapshotsByUser, now);

        HardFilterContext hardFilterContext = new HardFilterContext(
                snapshots.size(),
                blockedSymmetric,
                matchedSymmetric,
                directedLikes,
                directedLastSkipAt,
                activeConnectSessionUsers != null ? activeConnectSessionUsers : Collections.emptySet(),
                lastConnectSessionAtSymmetric != null ? lastConnectSessionAtSymmetric : Collections.emptyMap(),
                now
        );

        return new LoadedPopulationBundle(snapshots, scoringContext, hardFilterContext);
    }

    private UserMatchingSnapshot buildSnapshot(
            Profile p,
            User u,
            Preference pref,
            UserStats stats,
            Map<Long, Interest> interestsById,
            List<ProfileInterest> links,
            List<QuestionnaireAnswer> qaAnswers,
            LocalDateTime now
    ) {
        Long uid = u.getId();
        PeerNodeDto peerNode = peerRegistryService.getPeerNode(uid);
        boolean onlineNow = peerNode != null && peerNode.online();

        Map<String, String> interestNamesVi = new LinkedHashMap<>();
        for (ProfileInterest pi : links) {
            Interest interest = interestsById.get(pi.getInterestId());
            if (interest != null) {
                interestNamesVi.put(interest.getCode().toLowerCase(Locale.ROOT), interest.getNameVi());
            }
        }
        // Dự phòng nếu chưa đồng bộ vào profile_interests thì đọc từ chuỗi CSV
        if (interestNamesVi.isEmpty() && p.getInterests() != null && !p.getInterests().isBlank()) {
            for (String token : p.getInterests().split(",")) {
                String clean = token.trim();
                if (!clean.isEmpty()) {
                    interestNamesVi.put(clean.toLowerCase(Locale.ROOT), clean);
                }
            }
        }

        Map<String, QuestionAnswerValue> qMap = new LinkedHashMap<>();
        for (QuestionnaireAnswer qa : qaAnswers) {
            qMap.put(qa.getQuestionCode(), new QuestionAnswerValue(qa.getAnswerValue(), qa.getImportanceWeight()));
        }

        Gender prefGender = pref != null ? pref.getPreferredGender()
                : (p.getInterestedIn() != null ? p.getInterestedIn() : Gender.ALL);
        int minAge = pref != null ? pref.getMinAge() : Math.max(18, p.getAge() - 5);
        int maxAge = pref != null ? pref.getMaxAge() : Math.min(60, p.getAge() + 7);
        RelationshipGoal goal = pref != null ? pref.getRelationshipGoal() : RelationshipGoal.SERIOUS_DATING;

        LocalDateTime lastOnline = onlineNow
                ? now
                : (stats != null && stats.getLastOnlineAt() != null ? stats.getLastOnlineAt() : p.getUpdatedAt());
        double responseRate = stats != null && stats.getResponseRate() != null
                ? stats.getResponseRate()
                : matchingProperties.getScoring().getDefaultResponseRate();
        double completion = stats != null && stats.getProfileCompletion() != null
                ? stats.getProfileCompletion()
                : 0.70;

        return new UserMatchingSnapshot(
                uid, u.getUsername(), p.getDisplayName(), p.getAge(), p.getGender(),
                p.getBio(), p.getAvatarUrl(), prefGender, minAge, maxAge, goal,
                interestNamesVi, qMap, lastOnline, responseRate, completion,
                u.getCreatedAt(), onlineNow, p.getPhotoUrlList()
        );
    }
}
