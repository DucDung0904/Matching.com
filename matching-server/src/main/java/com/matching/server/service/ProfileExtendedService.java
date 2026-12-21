package com.matching.server.service;

import com.matching.server.chat.ChatHistoryAndSyncService;
import com.matching.server.config.MatchingProperties;
import com.matching.server.dto.ExtendedProfileDtos.*;
import com.matching.server.entity.*;
import com.matching.server.event.UserLifecycleEvents.UserBlockedEvent;
import com.matching.server.repository.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class ProfileExtendedService {

    private static final Logger log = LoggerFactory.getLogger(ProfileExtendedService.class);

    private static final Map<String, int[]> INITIAL_USER_QUESTIONNAIRE_PRESETS = Map.of(
            "minh_khoa", new int[]{4, 4, 4, 3, 4},
            "lan_anh",   new int[]{4, 4, 3, 3, 4},
            "thao_vy",   new int[]{2, 3, 3, 2, 3},
            "hoang_nam", new int[]{5, 3, 4, 4, 4}
    );

    public static final List<QuestionDefinitionDto> CANONICAL_QUESTIONS = List.of(
            new QuestionDefinitionDto(
                    "q_weekend",
                    "Nhịp sống cuối tuần",
                    "Phong cách tận hưởng ngày nghỉ cuối tuần lý tưởng của bạn là gì?",
                    List.of(
                            new QuestionOptionDto(1, "Ở nhà thư giãn, đọc sách hoặc xem phim"),
                            new QuestionOptionDto(2, "Cà phê yên tĩnh cùng một vài người thân thiết"),
                            new QuestionOptionDto(3, "Cân bằng giữa nghỉ ngơi tại nhà và dạo phố"),
                            new QuestionOptionDto(4, "Tham gia hoạt động thể thao, workshop hoặc tụ họp"),
                            new QuestionOptionDto(5, "Xách ba lô đi du lịch, khám phá trải nghiệm mới")
                    )
            ),
            new QuestionDefinitionDto(
                    "q_communication",
                    "Tần suất trò chuyện",
                    "Khi đang tìm hiểu một người, bạn mong muốn nhịp độ nhắn tin hàng ngày như thế nào?",
                    List.of(
                            new QuestionOptionDto(1, "Chỉ nhắn khi cần hẹn gặp hoặc có việc quan trọng"),
                            new QuestionOptionDto(2, "Trò chuyện ngắn gọn vào buổi tối sau giờ làm/học"),
                            new QuestionOptionDto(3, "Nhắn tin đều đặn vài lần trong ngày"),
                            new QuestionOptionDto(4, "Thường xuyên chia sẻ các câu chuyện trong ngày"),
                            new QuestionOptionDto(5, "Kết nối liên tục, chia sẻ mọi khoảnh khắc nhỏ")
                    )
            ),
            new QuestionDefinitionDto(
                    "q_planning",
                    "Kế hoạch & Ngẫu hứng",
                    "Bạn thường tiếp cận các kế hoạch hẹn hò và mục tiêu cá nhân theo cách nào?",
                    List.of(
                            new QuestionOptionDto(1, "Hoàn toàn ngẫu hứng, tùy theo cảm xúc lúc đó"),
                            new QuestionOptionDto(2, "Linh hoạt, chỉ định hướng khung cơ bản"),
                            new QuestionOptionDto(3, "Có kế hoạch cho việc lớn, thoải mái với việc nhỏ"),
                            new QuestionOptionDto(4, "Thích chuẩn bị trước lịch trình rõ ràng"),
                            new QuestionOptionDto(5, "Lập kế hoạch chi tiết và bám sát mục tiêu dài hạn")
                    )
            ),
            new QuestionDefinitionDto(
                    "q_social_energy",
                    "Năng lượng xã hội",
                    "Trong các buổi hẹn hoặc giao tiếp xã hội, bạn cảm thấy thoải mái nhất ở đâu?",
                    List.of(
                            new QuestionOptionDto(1, "Không gian riêng tư, yên tĩnh chỉ có hai người"),
                            new QuestionOptionDto(2, "Quán nhỏ ấm cúng, ít ồn ào"),
                            new QuestionOptionDto(3, "Tùy dịp, thích cả không gian riêng lẫn bạn bè"),
                            new QuestionOptionDto(4, "Không gian năng động, nhiều hoạt động tương tác"),
                            new QuestionOptionDto(5, "Sự kiện đông vui, giao lưu mở rộng bạn bè")
                    )
            ),
            new QuestionDefinitionDto(
                    "q_conflict",
                    "Giải quyết bất đồng",
                    "Khi hai người có góc nhìn khác nhau, bạn ưu tiên cách ứng xử nào?",
                    List.of(
                            new QuestionOptionDto(1, "Cần khoảng lặng riêng để bình tĩnh suy nghĩ trước"),
                            new QuestionOptionDto(2, "Viết tin nhắn chia sẻ suy nghĩ một cách từ tốn"),
                            new QuestionOptionDto(3, "Lắng nghe đối phương trước rồi cùng tìm điểm chung"),
                            new QuestionOptionDto(4, "Trò chuyện trực tiếp sớm để tháo gỡ ngay trong ngày"),
                            new QuestionOptionDto(5, "Đối thoại thẳng thắn ngay lập tức để làm rõ mọi việc")
                    )
            )
    );

    private final UserRepository userRepository;
    private final ProfileRepository profileRepository;
    private final InterestRepository interestRepository;
    private final ProfileInterestRepository profileInterestRepository;
    private final PreferenceRepository preferenceRepository;
    private final QuestionnaireAnswerRepository questionnaireAnswerRepository;
    private final UserBlockRepository userBlockRepository;
    private final UserStatsRepository userStatsRepository;
    private final DailyPickRepository dailyPickRepository;
    private final MatchRecordRepository matchRecordRepository;
    private final ChatHistoryAndSyncService chatHistoryAndSyncService;
    private final SimpMessagingTemplate messagingTemplate;
    private final ApplicationEventPublisher eventPublisher;
    private final MatchingProperties matchingProperties;

    public ProfileExtendedService(
            UserRepository userRepository,
            ProfileRepository profileRepository,
            InterestRepository interestRepository,
            ProfileInterestRepository profileInterestRepository,
            PreferenceRepository preferenceRepository,
            QuestionnaireAnswerRepository questionnaireAnswerRepository,
            UserBlockRepository userBlockRepository,
            UserStatsRepository userStatsRepository,
            DailyPickRepository dailyPickRepository,
            MatchRecordRepository matchRecordRepository,
            ChatHistoryAndSyncService chatHistoryAndSyncService,
            SimpMessagingTemplate messagingTemplate,
            ApplicationEventPublisher eventPublisher,
            MatchingProperties matchingProperties
    ) {
        this.userRepository = userRepository;
        this.profileRepository = profileRepository;
        this.interestRepository = interestRepository;
        this.profileInterestRepository = profileInterestRepository;
        this.preferenceRepository = preferenceRepository;
        this.questionnaireAnswerRepository = questionnaireAnswerRepository;
        this.userBlockRepository = userBlockRepository;
        this.userStatsRepository = userStatsRepository;
        this.dailyPickRepository = dailyPickRepository;
        this.matchRecordRepository = matchRecordRepository;
        this.chatHistoryAndSyncService = chatHistoryAndSyncService;
        this.messagingTemplate = messagingTemplate;
        this.eventPublisher = eventPublisher;
        this.matchingProperties = matchingProperties;
    }

    @Transactional(readOnly = true)
    public ProfileCatalogResponse getCatalog() {
        List<InterestItemDto> interests = interestRepository.findByCategoryNotIgnoreCase("CUSTOM").stream()
                .sorted(Comparator.comparing(Interest::getCategory).thenComparing(Interest::getNameVi))
                .map(i -> new InterestItemDto(i.getId(), i.getCode(), i.getNameVi(), i.getCategory()))
                .toList();

        List<RelationshipGoalOptionDto> goals = Arrays.stream(RelationshipGoal.values())
                .map(g -> new RelationshipGoalOptionDto(g, g.getLabelVi()))
                .toList();

        return new ProfileCatalogResponse(interests, goals, CANONICAL_QUESTIONS);
    }

    /**
     * Đọc hồ sơ mở rộng theo đường đọc thuần túy không khóa ghi khi dữ liệu đã đồng bộ;
     * chỉ chạy khởi tạo bổ sung khi thiếu bản ghi kế thừa hoặc điểm hoàn thiện bị lệch.
     */
    @Transactional
    public ExtendedProfileDto getMyExtendedProfile(Long userId) {
        Profile profile = profileRepository.findByUserIdWithUser(userId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy hồ sơ cho userId=" + userId));

        List<ProfileInterest> links = profileInterestRepository.findByUserId(userId);
        Optional<Preference> prefOpt = preferenceRepository.findById(userId);
        List<QuestionnaireAnswer> answers = questionnaireAnswerRepository.findByUserId(userId);
        Optional<UserStats> statsOpt = userStatsRepository.findById(userId);

        boolean needsInterestSync = links.isEmpty() && profile.getInterests() != null && !profile.getInterests().isBlank();
        boolean needsPrefSeed = prefOpt.isEmpty();
        boolean needsQuestionnaireSeed = answers.isEmpty()
                && INITIAL_USER_QUESTIONNAIRE_PRESETS.containsKey(profile.getUser().getUsername());
        boolean needsStatsSeed = statsOpt.isEmpty();

        if (needsInterestSync || needsPrefSeed || needsQuestionnaireSeed || needsStatsSeed) {
            ensureUserExtendedRecordsInitialized(profile);
            return buildExtendedProfileDto(profile);
        }

        double liveCompletion = computeProfileCompletionScore(profile, links.size(), true, answers.size());
        UserStats stats = statsOpt.get();
        if (Math.abs(stats.getProfileCompletion() - liveCompletion) > 1e-6) {
            stats.setProfileCompletion(liveCompletion);
            stats.setUpdatedAt(LocalDateTime.now());
            stats = userStatsRepository.save(stats);
        }
        return assembleExtendedProfileDto(profile, links, prefOpt.get(), answers, stats);
    }

    @Transactional
    public ExtendedProfileDto updateMyExtendedProfile(Long userId, UpdateExtendedProfileRequest req) {
        if (req.preferences().minAge() > req.preferences().maxAge()) {
            throw new IllegalArgumentException("Độ tuổi tối thiểu không được lớn hơn độ tuổi tối đa");
        }

        Profile profile = profileRepository.findByUserId(userId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy hồ sơ cho userId=" + userId));

        // 1. Cập nhật bảng profiles (đồng bộ ngược với cột cũ để không phá vỡ API hiện có)
        profile.setDisplayName(req.displayName().trim());
        profile.setAge(req.age());
        profile.setGender(req.gender());
        profile.setInterestedIn(req.preferences().preferredGender());
        profile.setBio(req.bio() != null ? req.bio().trim() : "");
        if (req.avatarUrl() != null) {
            profile.setAvatarUrl(req.avatarUrl().trim());
        }
        if (req.photoUrls() != null) {
            profile.setPhotoUrlList(req.photoUrls());
        }

        // 2. Đồng bộ sở thích vào bảng interests & profile_interests
        List<Interest> resolvedInterests = syncUserInterests(userId, req.interestCodes());
        StringBuilder csvBuilder = new StringBuilder();
        for (Interest item : resolvedInterests) {
            String code = item.getCode();
            if (code == null || code.isBlank()) continue;
            int nextLen = csvBuilder.isEmpty() ? code.length() : csvBuilder.length() + 1 + code.length();
            if (nextLen > 300) break;
            if (!csvBuilder.isEmpty()) csvBuilder.append(',');
            csvBuilder.append(code);
        }
        profile.setInterests(csvBuilder.toString());
        profile.setUpdatedAt(LocalDateTime.now());
        profileRepository.save(profile);

        // 3. Lưu tùy chọn tìm kiếm (preferences)
        Preference pref = preferenceRepository.findById(userId)
                .orElseGet(() -> new Preference(userId, req.preferences().preferredGender(),
                        req.preferences().minAge(), req.preferences().maxAge(), req.preferences().relationshipGoal()));
        pref.setPreferredGender(req.preferences().preferredGender());
        pref.setMinAge(req.preferences().minAge());
        pref.setMaxAge(req.preferences().maxAge());
        pref.setRelationshipGoal(req.preferences().relationshipGoal());
        pref.setUpdatedAt(LocalDateTime.now());
        preferenceRepository.save(pref);

        // 4. Lưu câu trả lời bảng hỏi (questionnaire_answers)
        Set<String> validQuestionCodes = CANONICAL_QUESTIONS.stream()
                .map(QuestionDefinitionDto::code)
                .collect(Collectors.toSet());

        for (QuestionAnswerDto ansDto : req.questionnaireAnswers()) {
            if (!validQuestionCodes.contains(ansDto.questionCode())) continue;
            QuestionnaireAnswer qa = questionnaireAnswerRepository
                    .findByUserIdAndQuestionCode(userId, ansDto.questionCode())
                    .orElseGet(() -> new QuestionnaireAnswer(
                            userId, ansDto.questionCode(), ansDto.answerValue(), ansDto.importanceWeight()));
            qa.setAnswerValue(ansDto.answerValue());
            qa.setImportanceWeight(ansDto.importanceWeight());
            qa.setUpdatedAt(LocalDateTime.now());
            questionnaireAnswerRepository.save(qa);
        }

        // 5. Tính lại điểm hoàn thiện hồ sơ (profile_completion) và lưu vào user_stats
        recalculateAndSaveUserStats(profile);

        // 6. Nếu danh sách Daily Picks hôm nay đều đang PENDING (chưa tương tác), xóa để sinh lại khớp bộ lọc & câu hỏi mới
        List<DailyPick> todayPicks = dailyPickRepository.findByUserIdAndPickDateOrderByRankOrderAsc(userId, LocalDate.now());
        if (!todayPicks.isEmpty() && todayPicks.stream().allMatch(dp -> "PENDING".equalsIgnoreCase(dp.getStatus()))) {
            dailyPickRepository.deleteAll(todayPicks);
            dailyPickRepository.flush();
        }

        return buildExtendedProfileDto(profile);
    }

    /**
     * Đồng bộ danh sách mã sở thích của một user vào bảng profile_interests.
     */
    @Transactional
    public List<Interest> syncUserInterests(Long userId, List<String> rawCodes) {
        List<String> cleanTokens = (rawCodes == null ? Collections.<String>emptyList() : rawCodes).stream()
                .filter(Objects::nonNull)
                .map(s -> s.replace(",", " ").trim())
                .filter(s -> !s.isEmpty())
                .map(s -> s.length() > 40 ? s.substring(0, 40).trim() : s)
                .filter(s -> !s.isEmpty())
                .distinct()
                .limit(15)
                .toList();

        List<Interest> canonicalInterests = interestRepository.findByCategoryNotIgnoreCase("CUSTOM");
        Map<String, Interest> resolvedById = new LinkedHashMap<>();

        for (String rawToken : cleanTokens) {
            String lower = rawToken.toLowerCase(Locale.ROOT);
            Interest interest = interestRepository.findByCodeIgnoreCase(lower)
                    .or(() -> interestRepository.findByNameViIgnoreCase(rawToken))
                    .or(() -> canonicalInterests.stream()
                            .filter(ci -> ci.getNameVi() != null
                                    && (ci.getNameVi().toLowerCase(Locale.ROOT).equals(lower)
                                    || ci.getNameVi().toLowerCase(Locale.ROOT).startsWith(lower + " ")))
                            .findFirst())
                    .orElseGet(() -> {
                        String display = Character.toUpperCase(rawToken.charAt(0)) + rawToken.substring(1);
                        return interestRepository.save(new Interest(lower, display, "CUSTOM"));
                    });
            resolvedById.put(String.valueOf(interest.getId()), interest);
        }

        List<Interest> resolved = new ArrayList<>(resolvedById.values());
        profileInterestRepository.deleteAllByUserId(userId);
        profileInterestRepository.flush();

        for (Interest interest : resolved) {
            profileInterestRepository.save(new ProfileInterest(userId, interest.getId()));
        }
        return resolved;
    }

    /**
     * Khởi tạo và đồng bộ dữ liệu mở rộng cho các hồ sơ đã có sẵn trong CSDL khi khởi động Server.
     */
    @Transactional
    public void syncAllExistingProfilesOnStartup() {
        List<Profile> allProfiles = profileRepository.findAll();
        for (Profile profile : allProfiles) {
            ensureUserExtendedRecordsInitialized(profile);
        }
        log.info("[ProfileExtendedService] Đã đồng bộ dữ liệu sở thích IDF, tùy chọn tìm kiếm & thống kê cho {} hồ sơ.",
                allProfiles.size());
    }

    @Transactional
    public void ensureUserExtendedRecordsInitialized(Profile profile) {
        Long userId = profile.getUser().getId();

        // 1. Đồng bộ profile_interests từ cột CSV profiles.interests nếu bảng profile_interests đang trống
        List<ProfileInterest> currentLinks = profileInterestRepository.findByUserId(userId);
        if (currentLinks.isEmpty() && profile.getInterests() != null && !profile.getInterests().isBlank()) {
            List<String> parsed = Arrays.stream(profile.getInterests().split(","))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .toList();
            syncUserInterests(userId, parsed);
        }

        // 2. Đảm bảo có bản ghi preferences
        if (!preferenceRepository.existsById(userId)) {
            int minAge = Math.max(18, profile.getAge() - 5);
            int maxAge = Math.min(60, profile.getAge() + 7);
            Gender prefGender = profile.getInterestedIn() != null ? profile.getInterestedIn() : Gender.ALL;
            preferenceRepository.save(new Preference(userId, prefGender, minAge, maxAge, RelationshipGoal.SERIOUS_DATING));
        }

        // 3. Nếu là 1 trong 4 tài khoản seed ban đầu và chưa có câu trả lời bảng hỏi thì khởi tạo bộ trả lời thực tế
        List<QuestionnaireAnswer> answers = questionnaireAnswerRepository.findByUserId(userId);
        if (answers.isEmpty()) {
            seedDefaultQuestionnaireForInitialUsers(profile.getUser().getUsername(), userId);
        }

        // 4. Đảm bảo có bản ghi user_stats với độ hoàn thiện hồ sơ chuẩn
        recalculateAndSaveUserStats(profile);
    }

    private void seedDefaultQuestionnaireForInitialUsers(String username, Long userId) {
        int[] values = INITIAL_USER_QUESTIONNAIRE_PRESETS.get(username);
        if (values == null) return;

        for (int i = 0; i < CANONICAL_QUESTIONS.size() && i < values.length; i++) {
            String qCode = CANONICAL_QUESTIONS.get(i).code();
            questionnaireAnswerRepository.save(new QuestionnaireAnswer(userId, qCode, values[i], 2));
        }
    }

    @Transactional
    public UserStats recalculateAndSaveUserStats(Profile profile) {
        Long userId = profile.getUser().getId();
        List<ProfileInterest> links = profileInterestRepository.findByUserId(userId);
        boolean hasPref = preferenceRepository.existsById(userId);
        List<QuestionnaireAnswer> answers = questionnaireAnswerRepository.findByUserId(userId);

        double completion = computeProfileCompletionScore(profile, links.size(), hasPref, answers.size());

        UserStats stats = userStatsRepository.findById(userId)
                .orElseGet(() -> new UserStats(
                        userId,
                        matchingProperties.getScoring().getDefaultResponseRate(),
                        completion
                ));
        stats.setProfileCompletion(completion);
        stats.setUpdatedAt(LocalDateTime.now());
        return userStatsRepository.save(stats);
    }

    public double computeProfileCompletionScore(Profile profile, int interestCount, boolean hasPref, int answeredQuestions) {
        double score = 0.0;
        if (profile.getDisplayName() != null && !profile.getDisplayName().isBlank() && profile.getAge() != null) {
            score += 0.15;
        }
        if (profile.getBio() != null && profile.getBio().trim().length() >= 20) {
            score += 0.15;
        }
        if (profile.getAvatarUrl() != null && !profile.getAvatarUrl().isBlank()) {
            score += 0.10;
        }
        if (interestCount >= 3) {
            score += 0.20;
        } else if (interestCount > 0) {
            score += 0.10;
        }
        if (hasPref) {
            score += 0.15;
        }
        int cappedQuestions = Math.min(CANONICAL_QUESTIONS.size(), answeredQuestions);
        score += (cappedQuestions / (double) CANONICAL_QUESTIONS.size()) * 0.25;

        return Math.min(1.0, Math.round(score * 100.0) / 100.0);
    }

    private ExtendedProfileDto buildExtendedProfileDto(Profile profile) {
        Long userId = profile.getUser().getId();
        List<ProfileInterest> links = profileInterestRepository.findByUserId(userId);
        Preference pref = preferenceRepository.findById(userId)
                .orElseGet(() -> new Preference(userId, profile.getInterestedIn(),
                        Math.max(18, profile.getAge() - 5), Math.min(60, profile.getAge() + 7),
                        RelationshipGoal.SERIOUS_DATING));
        List<QuestionnaireAnswer> answers = questionnaireAnswerRepository.findByUserId(userId);
        UserStats stats = userStatsRepository.findById(userId)
                .orElseGet(() -> recalculateAndSaveUserStats(profile));
        return assembleExtendedProfileDto(profile, links, pref, answers, stats);
    }

    private ExtendedProfileDto assembleExtendedProfileDto(
            Profile profile,
            List<ProfileInterest> links,
            Preference pref,
            List<QuestionnaireAnswer> answers,
            UserStats stats
    ) {
        Long userId = profile.getUser().getId();
        List<InterestItemDto> selectedInterests;
        if (links.isEmpty()) {
            selectedInterests = List.of();
        } else {
            List<Long> interestIds = links.stream()
                    .map(ProfileInterest::getInterestId)
                    .distinct()
                    .toList();
            Map<Long, Interest> interestById = interestRepository.findAllById(interestIds).stream()
                    .collect(Collectors.toMap(Interest::getId, i -> i));
            selectedInterests = links.stream()
                    .map(pi -> interestById.get(pi.getInterestId()))
                    .filter(Objects::nonNull)
                    .map(i -> new InterestItemDto(i.getId(), i.getCode(), i.getNameVi(), i.getCategory()))
                    .toList();
        }

        List<String> interestCodes = selectedInterests.stream()
                .map(InterestItemDto::code)
                .toList();

        PreferenceDto prefDto = new PreferenceDto(
                pref.getPreferredGender(),
                pref.getMinAge(),
                pref.getMaxAge(),
                pref.getRelationshipGoal()
        );

        List<QuestionAnswerDto> answerDtos = answers.stream()
                .map(a -> new QuestionAnswerDto(a.getQuestionCode(), a.getAnswerValue(), a.getImportanceWeight()))
                .toList();

        int completionPercent = (int) Math.round(stats.getProfileCompletion() * 100.0);
        List<String> hints = new ArrayList<>();
        if (profile.getBio() == null || profile.getBio().trim().length() < 20) {
            hints.add("Viết lời giới thiệu tối thiểu 20 ký tự (+15%)");
        }
        if (profile.getAvatarUrl() == null || profile.getAvatarUrl().isBlank()) {
            hints.add("Thêm ảnh đại diện (+10%)");
        }
        if (selectedInterests.size() < 3) {
            hints.add("Chọn ít nhất 3 sở thích (+20%)");
        }
        if (answerDtos.size() < CANONICAL_QUESTIONS.size()) {
            hints.add("Hoàn thành đủ 5 câu hỏi tương thích (+25%)");
        }

        return new ExtendedProfileDto(
                userId,
                profile.getUser().getUsername(),
                profile.getDisplayName(),
                profile.getAge(),
                profile.getGender(),
                profile.getBio(),
                profile.getAvatarUrl(),
                interestCodes,
                selectedInterests,
                prefDto,
                answerDtos,
                completionPercent,
                hints,
                stats.getResponseRate(),
                stats.getLastOnlineAt(),
                profile.getPhotoUrlList()
        );
    }

    /**
     * Cập nhật thời điểm trực tuyến cuối cùng khi nhận UDP Heartbeat / REST Register từ Peer Agent.
     */
    @Transactional
    public void touchUserOnlineHeartbeat(Long userId) {
        if (userId == null || !userRepository.existsById(userId)) return;
        UserStats stats = userStatsRepository.findById(userId)
                .orElseGet(() -> new UserStats(
                        userId,
                        matchingProperties.getScoring().getDefaultResponseRate(),
                        0.70
                ));
        stats.setLastOnlineAt(LocalDateTime.now());
        stats.setUpdatedAt(LocalDateTime.now());
        userStatsRepository.save(stats);
    }

    /**
     * Cập nhật thống kê phản hồi (Response Rate) từ sự kiện tương tác thực tế (không lưu nội dung tin nhắn).
     */
    @Transactional
    public void recordSessionInteractionOutcome(Long userId, boolean repliedOrAccepted) {
        if (userId == null || !userRepository.existsById(userId)) return;
        UserStats stats = userStatsRepository.findById(userId)
                .orElseGet(() -> new UserStats(
                        userId,
                        matchingProperties.getScoring().getDefaultResponseRate(),
                        0.70
                ));
        int inbound = stats.getInboundSessionsCount() + 1;
        int replied = stats.getRepliedSessionsCount() + (repliedOrAccepted ? 1 : 0);
        stats.setInboundSessionsCount(inbound);
        stats.setRepliedSessionsCount(replied);

        // Làm mượt Laplace với prior mặc định để tránh nhảy đột ngột khi mẫu nhỏ
        double prior = matchingProperties.getScoring().getDefaultResponseRate();
        double smoothedRate = (replied + 2.0 * prior) / (inbound + 2.0);
        stats.setResponseRate(Math.round(smoothedRate * 1000.0) / 1000.0);
        stats.setUpdatedAt(LocalDateTime.now());
        userStatsRepository.save(stats);
    }

    /**
     * Chặn hoặc Báo cáo người dùng (Lọc cứng 2 chiều).
     */
    @Transactional
    public void blockOrReportUser(Long actorId, Long targetId, String actionType, String reason) {
        if (Objects.equals(actorId, targetId)) {
            throw new IllegalArgumentException("Không thể tự chặn hoặc báo cáo chính mình");
        }
        if (!userRepository.existsById(targetId)) {
            throw new IllegalArgumentException("Không tìm thấy người dùng mục tiêu");
        }

        UserBlock block = userBlockRepository.findByActorIdAndTargetId(actorId, targetId)
                .orElseGet(() -> new UserBlock(actorId, targetId, actionType, reason));
        block.setActionType(actionType);
        block.setReason(reason);
        block.setCreatedAt(LocalDateTime.now());
        userBlockRepository.save(block);

        // Nếu hai người đang có MatchRecord và lịch sử chat -> xóa sạch ngay và thông báo 2 bên đóng phòng chat
        matchRecordRepository.findBetweenUsers(actorId, targetId).ifPresent(matchRecord -> {
            long u1 = matchRecord.getUser1().getId();
            long u2 = matchRecord.getUser2().getId();
            matchRecordRepository.delete(matchRecord);
            chatHistoryAndSyncService.purgeConversationByPair(u1, u2);
            messagingTemplate.convertAndSend("/topic/chat-events/" + u1,
                    Map.of("eventType", "UNMATCHED", "matchId", matchRecord.getId(), "partnerUserId", u2));
            messagingTemplate.convertAndSend("/topic/chat-events/" + u2,
                    Map.of("eventType", "UNMATCHED", "matchId", matchRecord.getId(), "partnerUserId", u1));
        });

        // Phát sự kiện để LiveConnectEngine ngắt ngay phiên PROPOSED/CONNECTED nếu đang mở
        eventPublisher.publishEvent(new UserBlockedEvent(actorId, targetId, actionType));
        log.info("[Safety] User {} đã thực hiện {} đối với User {}", actorId, actionType, targetId);
    }

    @Transactional
    public void unblockUser(Long actorId, Long targetId) {
        userBlockRepository.findByActorIdAndTargetId(actorId, targetId)
                .ifPresent(userBlockRepository::delete);
    }

    @Transactional(readOnly = true)
    public List<BlockedUserDto> getMyBlockedUsers(Long actorId) {
        List<UserBlock> blocks = userBlockRepository.findByActorId(actorId);
        List<BlockedUserDto> result = new ArrayList<>();
        for (UserBlock b : blocks) {
            User target = userRepository.findById(b.getTargetId()).orElse(null);
            Profile targetProf = profileRepository.findByUserId(b.getTargetId()).orElse(null);
            if (target != null) {
                result.add(new BlockedUserDto(
                        b.getTargetId(),
                        target.getUsername(),
                        targetProf != null ? targetProf.getDisplayName() : target.getUsername(),
                        b.getActionType(),
                        b.getReason(),
                        b.getCreatedAt()
                ));
            }
        }
        return result;
    }
}
