package com.matching.server.matching.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.matching.server.config.DemoSimulationProperties;
import com.matching.server.config.MatchingProperties;
import com.matching.server.entity.User;
import com.matching.server.dto.DailyRecommendationDtos.*;
import com.matching.server.dto.PeerNodeDto;
import com.matching.server.dto.SwipeDtos;
import com.matching.server.entity.DailyPick;
import com.matching.server.entity.Impression;
import com.matching.server.entity.UserStats;
import com.matching.server.matching.daily.DailyPickAllocator;
import com.matching.server.matching.daily.DailyPickAllocator.CandidateAllocation;
import com.matching.server.matching.filter.HardFilterService;
import com.matching.server.matching.model.CompatibilityScoreResult;
import com.matching.server.matching.model.MatchReasonDto;
import com.matching.server.matching.model.UserMatchingSnapshot;
import com.matching.server.matching.scoring.ScoringService;
import com.matching.server.matching.service.MatchingSnapshotLoader.LoadedPopulationBundle;
import com.matching.server.repository.DailyPickRepository;
import com.matching.server.repository.ImpressionRepository;
import com.matching.server.repository.UserBlockRepository;
import com.matching.server.repository.UserRepository;
import com.matching.server.repository.UserStatsRepository;
import com.matching.server.service.MatchingAppService;
import com.matching.server.service.PeerRegistryService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.*;
import java.util.*;

/**
 * Dịch vụ Tính năng 1: Gợi ý 5 người mỗi ngày (Daily Recommendations):
 * - Đóng băng danh sách gợi ý trong ngày (lưu vào bảng daily_picks + impressions).
 * - Tải lại trang giữ nguyên danh sách và thứ hạng trong ngày.
 * - Mỗi gợi ý lưu đầy đủ điểm S(A,B), P(A->B), P(B->A), vector đặc trưng JSON, lý do cấu trúc JSON và algo_version.
 * - Khi quần thể nhỏ thiếu ứng viên (< 5), hiển thị trung thực số ứng viên thực tế thỏa lọc cứng (không bịa dữ liệu).
 * - Chạy theo lô mỗi ngày lúc 00:05 (cron cấu hình) và sinh tức thì cho người dùng chưa có danh sách hôm nay.
 */
@Service
public class DailyRecommendationService {

    private static final Logger log = LoggerFactory.getLogger(DailyRecommendationService.class);

    private static final int MAX_IDEMPOTENCY_CACHE_SIZE = 1000;

    private final MatchingSnapshotLoader snapshotLoader;
    private final HardFilterService hardFilterService;
    private final ScoringService scoringService;
    private final DailyPickAllocator dailyPickAllocator;
    private final DailyPickRepository dailyPickRepository;
    private final ImpressionRepository impressionRepository;
    private final UserStatsRepository userStatsRepository;
    private final UserBlockRepository userBlockRepository;
    private final PeerRegistryService peerRegistryService;
    private final MatchingAppService matchingAppService;
    private final MatchingProperties properties;
    private final ObjectMapper objectMapper;
    private final DemoSimulationProperties demoSimulationProperties;
    private final UserRepository userRepository;

    // Lưu tối đa 1.000 idempotencyKey gần nhất theo LRU (tránh rò rỉ bộ nhớ khi soak dài ngày)
    private final Map<String, RecommendationActionResponse> processedIdempotencyKeys =
            Collections.synchronizedMap(new LinkedHashMap<>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, RecommendationActionResponse> eldest) {
                    return size() > MAX_IDEMPOTENCY_CACHE_SIZE;
                }
            });

    public DailyRecommendationService(
            MatchingSnapshotLoader snapshotLoader,
            HardFilterService hardFilterService,
            ScoringService scoringService,
            DailyPickAllocator dailyPickAllocator,
            DailyPickRepository dailyPickRepository,
            ImpressionRepository impressionRepository,
            UserStatsRepository userStatsRepository,
            UserBlockRepository userBlockRepository,
            PeerRegistryService peerRegistryService,
            MatchingAppService matchingAppService,
            MatchingProperties properties,
            ObjectMapper objectMapper
    ) {
        this(snapshotLoader, hardFilterService, scoringService, dailyPickAllocator,
                dailyPickRepository, impressionRepository, userStatsRepository, userBlockRepository,
                peerRegistryService, matchingAppService, properties, objectMapper, null, null);
    }

    @Autowired
    public DailyRecommendationService(
            MatchingSnapshotLoader snapshotLoader,
            HardFilterService hardFilterService,
            ScoringService scoringService,
            DailyPickAllocator dailyPickAllocator,
            DailyPickRepository dailyPickRepository,
            ImpressionRepository impressionRepository,
            UserStatsRepository userStatsRepository,
            UserBlockRepository userBlockRepository,
            PeerRegistryService peerRegistryService,
            MatchingAppService matchingAppService,
            MatchingProperties properties,
            ObjectMapper objectMapper,
            DemoSimulationProperties demoSimulationProperties,
            UserRepository userRepository
    ) {
        this.snapshotLoader = snapshotLoader;
        this.hardFilterService = hardFilterService;
        this.scoringService = scoringService;
        this.dailyPickAllocator = dailyPickAllocator;
        this.dailyPickRepository = dailyPickRepository;
        this.impressionRepository = impressionRepository;
        this.userStatsRepository = userStatsRepository;
        this.userBlockRepository = userBlockRepository;
        this.peerRegistryService = peerRegistryService;
        this.matchingAppService = matchingAppService;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.demoSimulationProperties = demoSimulationProperties;
        this.userRepository = userRepository;
    }

    /**
     * Lô chạy tự động mỗi ngày theo biểu thức cron trong application.yml (mặc định 00:05:00).
     * Sử dụng DailyPickAllocator.allocateDailyBatch để phân bổ công bằng toàn cục (cap=8), đa dạng hóa MMR và Softmax Exploration.
     */
    @Scheduled(cron = "${app.matching.daily.cron:0 5 0 * * *}")
    @Transactional
    public void runScheduledDailyBatch() {
        LocalDate today = LocalDate.now();
        log.info("[DailyRecommendations] Bắt đầu chạy lô gợi ý 5 người/ngày ({}) cho ngày {}...",
                dailyPickAllocator.getStrategyName(), today);
        LoadedPopulationBundle bundle = snapshotLoader.loadPopulationBundle(Set.of(), Map.of());
        Map<Long, Integer> existingExposures = loadCandidateExposureCountsForDate(today);
        Set<Long> simulatedUserIds = resolveSimulatedUserIds();

        // Chỉ phân bổ cho những người dùng thật chưa có danh sách đóng băng trong ngày
        // (người dùng mô phỏng vẫn nằm trong population làm ứng viên nhưng không tiêu tốn dailyExposureCap)
        Map<Long, UserMatchingSnapshot> pendingViewers = new LinkedHashMap<>();
        for (Map.Entry<Long, UserMatchingSnapshot> e : bundle.snapshotsByUserId().entrySet()) {
            if (simulatedUserIds.contains(e.getKey())) {
                continue;
            }
            List<DailyPick> existing = dailyPickRepository.findByUserIdAndPickDateOrderByRankOrderAsc(e.getKey(), today);
            if (existing.isEmpty()) {
                pendingViewers.put(e.getKey(), e.getValue());
            }
        }

        if (pendingViewers.isEmpty()) {
            log.info("[DailyRecommendations] Không có người dùng thật mới cần phân bổ lô ngày {}.", today);
            return;
        }

        Map<Long, List<CandidateAllocation>> batchAllocations = dailyPickAllocator.allocateDailyBatch(
                bundle.snapshotsByUserId(),
                pendingViewers.keySet(),
                bundle.hardFilterContext(),
                bundle.scoringContext(),
                existingExposures,
                today.toEpochDay()
        );

        int generatedUsers = 0;
        for (Long userId : pendingViewers.keySet()) {
            List<CandidateAllocation> allocations = batchAllocations.getOrDefault(userId, Collections.emptyList());
            if (!allocations.isEmpty()) {
                persistFrozenAllocations(userId, today, allocations);
                generatedUsers++;
            }
        }
        log.info("[DailyRecommendations] Hoàn tất lô gợi ý ngày {} cho {} người dùng.", today, generatedUsers);
    }

    private Set<Long> resolveSimulatedUserIds() {
        if (demoSimulationProperties == null || userRepository == null) {
            return Collections.emptySet();
        }
        String domain = demoSimulationProperties.getEmailDomain();
        if (domain == null || domain.isBlank()) {
            return Collections.emptySet();
        }
        Set<Long> ids = new HashSet<>();
        for (User u : userRepository.findByEmailEndingWithIgnoreCase("@" + domain.trim())) {
            ids.add(u.getId());
        }
        return ids;
    }

    /**
     * Lấy danh sách tối đa 5 gợi ý đã đóng băng trong ngày hôm nay của userId.
     * Nếu userId chưa có danh sách hôm nay (VD: người dùng mới vừa hoàn tất hồ sơ hoặc lần đầu mở ứng dụng trong ngày),
     * hệ thống sinh ngay và đóng băng vào bảng daily_picks.
     */
    @Transactional
    public TodayRecommendationsResponse getTodayRecommendations(Long userId) {
        LocalDate today = LocalDate.now();
        List<DailyPick> picks = dailyPickRepository.findByUserIdAndPickDateOrderByRankOrderAsc(userId, today);
        Set<Long> blockedIds = userBlockRepository.findBlockedPartnerIdsBidirectional(userId);

        Map<Long, UserMatchingSnapshot> snapshotsById;
        if (picks.isEmpty()) {
            LoadedPopulationBundle bundle = snapshotLoader.loadPopulationBundle(Set.of(), Map.of());
            if (!bundle.snapshotsByUserId().containsKey(userId)) {
                throw new IllegalArgumentException("Không tìm thấy hồ sơ người dùng userId=" + userId);
            }
            picks = generateAndFreezePicksForUser(userId, today, bundle);
            snapshotsById = bundle.snapshotsByUserId();
        } else {
            // Fast path khi danh sách hôm nay đã đóng băng: chỉ nạp đúng snapshot của viewer và <= 5 ứng viên
            Set<Long> neededUserIds = new LinkedHashSet<>();
            neededUserIds.add(userId);
            for (DailyPick pick : picks) {
                if (!blockedIds.contains(pick.getCandidateId())) {
                    neededUserIds.add(pick.getCandidateId());
                }
            }
            snapshotsById = snapshotLoader.loadSnapshotsForUsers(neededUserIds);
            if (!snapshotsById.containsKey(userId)) {
                throw new IllegalArgumentException("Không tìm thấy hồ sơ người dùng userId=" + userId);
            }
        }
        UserMatchingSnapshot viewer = snapshotsById.get(userId);

        List<DailyPickCardDto> cards = new ArrayList<>();
        int actedOrViewed = 0;
        int pendingCount = 0;

        for (DailyPick pick : picks) {
            if (blockedIds.contains(pick.getCandidateId())) {
                continue;
            }
            UserMatchingSnapshot candidate = snapshotsById.get(pick.getCandidateId());
            if ("PENDING".equalsIgnoreCase(pick.getStatus())
                    && candidate != null
                    && !hardFilterService.passesReciprocalDemographicFilter(viewer, candidate)) {
                continue;
            }
            if (!"PENDING".equalsIgnoreCase(pick.getStatus())) {
                actedOrViewed++;
            } else {
                pendingCount++;
            }
            if (candidate != null) {
                cards.add(toCardDto(pick, viewer, candidate));
            }
        }

        LocalDateTime now = LocalDateTime.now();
        LocalDateTime nextBatchAt = computeNextBatchTimestamp(now, properties.getDaily().getCron());
        long secondsUntilNext = Math.max(0L, Duration.between(now, nextBatchAt).getSeconds());

        String emptyReason = null;
        if (cards.isEmpty()) {
            emptyReason = "Hiện chưa có ứng viên nào thỏa mãn đồng thời bộ lọc giới tính và độ tuổi hai chiều của bạn. Bạn có thể mở rộng khoảng tuổi tìm kiếm ở mục Hồ Sơ Của Tôi.";
        }

        return new TodayRecommendationsResponse(
                today,
                properties.getDaily().getPicksCount(),
                cards.size(),
                actedOrViewed,
                pendingCount,
                nextBatchAt,
                secondsUntilNext,
                scoringService.getAlgoVersion(),
                emptyReason,
                cards
        );
    }

    /**
     * Sinh và đóng băng tối đa K=5 gợi ý trong ngày cho một người dùng thông qua DailyPickAllocator:
     * 1. Lọc cứng 2 chiều (HardFilterService) + tôn trọng giới hạn xuất hiện cap (mặc định 8 lần/ngày)
     * 2. Chấm điểm S(A,B) + Điểm thưởng nhẹ cho người mới trong 3 ngày đầu
     * 3. Đa dạng hóa bằng MMR (λ = 0.70)
     * 4. Khe khám phá bằng lấy mẫu Softmax từ hạng 6..20 (nhiệt độ τ = 0.15)
     * 5. Lưu đóng băng vào bảng impressions và daily_picks.
     */
    @Transactional
    public List<DailyPick> generateAndFreezePicksForUser(
            Long userId,
            LocalDate pickDate,
            LoadedPopulationBundle bundle
    ) {
        UserMatchingSnapshot userA = bundle.snapshotsByUserId().get(userId);
        if (userA == null) return Collections.emptyList();

        Map<Long, Integer> currentExposures = loadCandidateExposureCountsForDate(pickDate);
        List<CandidateAllocation> allocations = dailyPickAllocator.allocateForSingleUser(
                userA,
                bundle.snapshotsByUserId().values(),
                bundle.hardFilterContext(),
                bundle.scoringContext(),
                currentExposures,
                pickDate.toEpochDay()
        );

        if (allocations.isEmpty()) {
            return Collections.emptyList();
        }
        return persistFrozenAllocations(userId, pickDate, allocations);
    }

    private Map<Long, Integer> loadCandidateExposureCountsForDate(LocalDate pickDate) {
        Map<Long, Integer> counts = new HashMap<>();
        for (Object[] row : dailyPickRepository.countCandidateAppearancesByDate(pickDate)) {
            if (row != null && row.length >= 2 && row[0] != null && row[1] != null) {
                Long cid = ((Number) row[0]).longValue();
                int cnt = ((Number) row[1]).intValue();
                counts.put(cid, cnt);
            }
        }
        return counts;
    }

    private List<DailyPick> persistFrozenAllocations(
            Long userId,
            LocalDate pickDate,
            List<CandidateAllocation> allocations
    ) {
        LocalDateTime now = LocalDateTime.now();
        List<DailyPick> savedPicks = new ArrayList<>(allocations.size());

        for (CandidateAllocation alloc : allocations) {
            CompatibilityScoreResult sr = alloc.scoreResult();
            String featuresJson = toJsonSafe(sr.featuresAToB(), "{}");
            String reasonsJson = toJsonSafe(sr.reasonsForA(), "[]");

            // 1. Tạo bản ghi Impression giải thích lượt hiển thị
            Impression imp = new Impression();
            imp.setUserId(userId);
            imp.setCandidateId(alloc.candidate().getUserId());
            imp.setSource("DAILY");
            imp.setShownAt(now);
            imp.setDwellMs(0L);
            imp.setAction("SHOWN");
            imp.setScoreAtShow(sr.scoreS());
            imp.setpAToB(sr.pAToB());
            imp.setpBToA(sr.pBToA());
            imp.setFeaturesJson(featuresJson);
            imp.setReasonsJson(reasonsJson);
            imp.setAlgoVersion(sr.algoVersion());
            imp = impressionRepository.save(imp);

            // 2. Tạo bản ghi DailyPick đóng băng trong ngày
            DailyPick dp = new DailyPick();
            dp.setUserId(userId);
            dp.setPickDate(pickDate);
            dp.setRankOrder(alloc.rankOrder());
            dp.setCandidateId(alloc.candidate().getUserId());
            dp.setExplorationSlot(alloc.explorationSlot());
            dp.setScore(sr.scoreS());
            dp.setpAToB(sr.pAToB());
            dp.setpBToA(sr.pBToA());
            dp.setFeaturesJson(featuresJson);
            dp.setReasonsJson(reasonsJson);
            dp.setAlgoVersion(sr.algoVersion());
            dp.setStatus("PENDING");
            dp.setImpressionId(imp.getId());
            dp.setCreatedAt(now);
            dp.setUpdatedAt(now);
            dp = dailyPickRepository.save(dp);
            savedPicks.add(dp);

            // 3. Cập nhật bộ đếm hiển thị (impressions_today, impressions_total) của ứng viên B
            incrementCandidateImpressionCounter(alloc.candidate().getUserId(), pickDate);
        }

        log.info("[DailyRecommendations] Đã đóng băng {} gợi ý ngày {} cho userId={} bằng chiến lược {}",
                savedPicks.size(), pickDate, userId, dailyPickAllocator.getStrategyName());
        return savedPicks;
    }

    /**
     * Ghi nhận hành động của người dùng trên 1 thẻ gợi ý trong ngày: VIEW | LIKE | SKIP.
     * - Kiểm tra chặt quyền sở hữu (chỉ chủ sở hữu của pickId mới được thao tác).
     * - Đảm bảo tính Idempotent (gửi lặp lại cùng idempotencyKey hoặc cùng trạng thái không gây nhân bản).
     * - Khi LIKE: gọi đồng bộ MatchingAppService.swipe() để nếu đối phương cũng đã LIKE thì tạo MatchRecord thật & bắn STOMP WebSocket!
     */
    @Transactional
    public RecommendationActionResponse recordAction(
            Long currentUserId,
            Long pickId,
            RecommendationActionRequest req
    ) {
        if (req.idempotencyKey() != null && !req.idempotencyKey().isBlank()) {
            String key = currentUserId + ":" + pickId + ":" + req.idempotencyKey().trim();
            RecommendationActionResponse cached = processedIdempotencyKeys.get(key);
            if (cached != null) {
                return cached;
            }
        }

        DailyPick pick = dailyPickRepository.findById(pickId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy thẻ gợi ý id=" + pickId));

        if (!Objects.equals(pick.getUserId(), currentUserId)) {
            throw new IllegalArgumentException("Bạn không có quyền thao tác trên gợi ý của người dùng khác");
        }
        if (userBlockRepository.findBlockedPartnerIdsBidirectional(currentUserId).contains(pick.getCandidateId())) {
            throw new IllegalArgumentException("Không thể tương tác với người dùng đã bị chặn hoặc báo cáo");
        }

        String action = req.action().trim().toUpperCase(Locale.ROOT);
        long dwellToAdd = req.dwellMs() != null && req.dwellMs() > 0 ? req.dwellMs() : 0L;
        LocalDateTime now = LocalDateTime.now();

        SwipeDtos.SwipeResponse swipeResult = null;

        switch (action) {
            case "VIEW" -> {
                if ("PENDING".equalsIgnoreCase(pick.getStatus())) {
                    pick.setStatus("VIEWED");
                    pick.setUpdatedAt(now);
                    dailyPickRepository.save(pick);
                }
                updateImpressionOnAction(pick.getImpressionId(), "VIEW", dwellToAdd, null, now, false);
            }
            case "LIKE" -> {
                pick.setStatus("LIKED");
                pick.setUpdatedAt(now);
                dailyPickRepository.save(pick);
                updateImpressionOnAction(pick.getImpressionId(), "LIKE", dwellToAdd, null, now, true);

                swipeResult = matchingAppService.swipe(
                        currentUserId,
                        new SwipeDtos.SwipeRequest(pick.getCandidateId(), true)
                );
            }
            case "SKIP" -> {
                pick.setStatus("SKIPPED");
                if (req.skipReason() != null && !req.skipReason().isBlank()) {
                    pick.setSkipReason(req.skipReason().trim());
                }
                pick.setUpdatedAt(now);
                dailyPickRepository.save(pick);
                updateImpressionOnAction(pick.getImpressionId(), "SKIP", dwellToAdd, pick.getSkipReason(), now, true);

                swipeResult = matchingAppService.swipe(
                        currentUserId,
                        new SwipeDtos.SwipeRequest(pick.getCandidateId(), false)
                );
            }
            default -> throw new IllegalArgumentException("Hành động không hợp lệ: " + action + " (chỉ hỗ trợ VIEW, LIKE, SKIP)");
        }

        List<DailyPick> todayPicks = dailyPickRepository.findByUserIdAndPickDateOrderByRankOrderAsc(
                currentUserId, pick.getPickDate());
        int viewedOrActed = (int) todayPicks.stream()
                .filter(p -> !"PENDING".equalsIgnoreCase(p.getStatus()))
                .count();

        RecommendationActionResponse response = new RecommendationActionResponse(
                pick.getId(),
                pick.getCandidateId(),
                pick.getStatus(),
                swipeResult != null && swipeResult.matched(),
                swipeResult != null ? swipeResult.match() : null,
                viewedOrActed,
                todayPicks.size()
        );

        if (req.idempotencyKey() != null && !req.idempotencyKey().isBlank()) {
            String key = currentUserId + ":" + pickId + ":" + req.idempotencyKey().trim();
            processedIdempotencyKeys.put(key, response);
        }
        return response;
    }

    private void updateImpressionOnAction(
            Long impressionId,
            String action,
            long dwellMsToAdd,
            String skipReason,
            LocalDateTime now,
            boolean overwriteFinalAction
    ) {
        if (impressionId == null) return;
        impressionRepository.findById(impressionId).ifPresent(imp -> {
            imp.setDwellMs((imp.getDwellMs() != null ? imp.getDwellMs() : 0L) + dwellMsToAdd);
            if (overwriteFinalAction || "SHOWN".equalsIgnoreCase(imp.getAction())) {
                imp.setAction(action);
                imp.setActionAt(now);
            }
            if (skipReason != null && !skipReason.isBlank()) {
                imp.setSkipReason(skipReason);
            }
            impressionRepository.save(imp);
        });
    }

    private void incrementCandidateImpressionCounter(Long candidateId, LocalDate today) {
        UserStats stats = userStatsRepository.findById(candidateId)
                .orElseGet(() -> new UserStats(candidateId, properties.getScoring().getDefaultResponseRate(), 0.70));
        if (!Objects.equals(today, stats.getImpressionsDate())) {
            stats.setImpressionsDate(today);
            stats.setImpressionsToday(1);
        } else {
            stats.setImpressionsToday(stats.getImpressionsToday() + 1);
        }
        stats.setImpressionsTotal(stats.getImpressionsTotal() + 1);
        stats.setUpdatedAt(LocalDateTime.now());
        userStatsRepository.save(stats);
    }

    private DailyPickCardDto toCardDto(
            DailyPick pick,
            UserMatchingSnapshot viewer,
            UserMatchingSnapshot candidate
    ) {
        Map<String, Double> features = parseFeaturesJson(pick.getFeaturesJson());
        List<MatchReasonDto> reasons = parseReasonsJson(pick.getReasonsJson());

        List<String> sharedVi = new ArrayList<>();
        for (Map.Entry<String, String> e : candidate.getInterestNamesViByCode().entrySet()) {
            if (viewer.getInterestCodes().contains(e.getKey())) {
                sharedVi.add(e.getValue());
            }
        }
        List<String> allVi = new ArrayList<>(candidate.getInterestNamesViByCode().values());
        PeerNodeDto rawPeer = peerRegistryService.getPeerNode(candidate.getUserId());
        boolean online = rawPeer != null && rawPeer.online();
        // Ẩn IP LAN và cổng TCP/UDP khi ứng viên Daily Pick chưa Match hai chiều
        PeerNodeDto publicPeerNode = rawPeer != null
                ? new PeerNodeDto(rawPeer.userId(), rawPeer.username(), null, 0, 0, 0, 0, online, rawPeer.lastHeartbeatAt())
                : null;

        int pct = (int) Math.round(Math.max(0.0, Math.min(1.0, pick.getScore())) * 100.0);

        return new DailyPickCardDto(
                pick.getId(),
                pick.getRankOrder(),
                pick.isExplorationSlot(),
                pick.getStatus(),
                pick.getSkipReason(),
                pick.getScore(),
                pct,
                pick.getpAToB(),
                pick.getpBToA(),
                pick.getAlgoVersion(),
                features,
                reasons,
                candidate.getUserId(),
                candidate.getUsername(),
                candidate.getDisplayName(),
                candidate.getAge(),
                candidate.getGender(),
                candidate.getRelationshipGoal(),
                candidate.getRelationshipGoal().getLabelVi(),
                candidate.getBio(),
                candidate.getAvatarUrl(),
                sharedVi,
                allVi,
                online,
                publicPeerNode,
                candidate.getPhotoUrls()
        );
    }

    public static LocalDateTime computeNextBatchTimestamp(LocalDateTime now) {
        return computeNextBatchTimestamp(now, "0 5 0 * * *");
    }

    public static LocalDateTime computeNextBatchTimestamp(LocalDateTime now, String cronExpr) {
        if (cronExpr != null && !cronExpr.isBlank()) {
            try {
                LocalDateTime next = CronExpression.parse(cronExpr.trim()).next(now);
                if (next != null) {
                    return next;
                }
            } catch (Exception ignored) {
                // Dự phòng khi chuỗi cron không hợp lệ
            }
        }
        LocalTime batchTime = LocalTime.of(0, 5, 0);
        LocalDateTime todayBatch = LocalDateTime.of(now.toLocalDate(), batchTime);
        return now.isBefore(todayBatch) ? todayBatch : LocalDateTime.of(now.toLocalDate().plusDays(1), batchTime);
    }

    private String toJsonSafe(Object obj, String fallback) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception e) {
            return fallback;
        }
    }

    private Map<String, Double> parseFeaturesJson(String json) {
        if (json == null || json.isBlank()) return Collections.emptyMap();
        try {
            return objectMapper.readValue(json, new TypeReference<Map<String, Double>>() {});
        } catch (Exception e) {
            return Collections.emptyMap();
        }
    }

    private List<MatchReasonDto> parseReasonsJson(String json) {
        if (json == null || json.isBlank()) return Collections.emptyList();
        try {
            return objectMapper.readValue(json, new TypeReference<List<MatchReasonDto>>() {});
        } catch (Exception e) {
            return Collections.emptyList();
        }
    }
}
