package com.matching.server.service;

import com.matching.server.chat.ChatExceptions.ChatForbiddenException;
import com.matching.server.chat.ChatHistoryAndSyncService;
import com.matching.server.config.DefaultAvatarCatalog;
import com.matching.server.dto.*;
import com.matching.server.entity.*;
import com.matching.server.event.SimulationInteractionEvents.UserSwipedEvent;
import com.matching.server.event.UserLifecycleEvents.UserAccountDeletedEvent;
import com.matching.server.matching.filter.HardFilterService;
import com.matching.server.matching.model.CompatibilityScoreResult;
import com.matching.server.matching.model.ScoringContext;
import com.matching.server.matching.model.UserMatchingSnapshot;
import com.matching.server.matching.scoring.ScoringService;
import com.matching.server.matching.service.MatchingSnapshotLoader;
import com.matching.server.matching.service.MatchingSnapshotLoader.LoadedPopulationBundle;
import com.matching.server.repository.*;
import com.matching.server.security.JwtService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class MatchingAppService {

    private static final Logger log = LoggerFactory.getLogger(MatchingAppService.class);

    private final UserRepository userRepository;
    private final ProfileRepository profileRepository;
    private final SwipeRepository swipeRepository;
    private final MatchRecordRepository matchRecordRepository;
    private final PreferenceRepository preferenceRepository;
    private final UserBlockRepository userBlockRepository;
    private final PeerRegistryService peerRegistryService;
    private final ProfileExtendedService profileExtendedService;
    private final MatchingSnapshotLoader matchingSnapshotLoader;
    private final HardFilterService hardFilterService;
    private final ScoringService scoringService;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final SimpMessagingTemplate messagingTemplate;
    private final ChatHistoryAndSyncService chatHistoryAndSyncService;
    private final ApplicationEventPublisher eventPublisher;

    public MatchingAppService(
            UserRepository userRepository,
            ProfileRepository profileRepository,
            SwipeRepository swipeRepository,
            MatchRecordRepository matchRecordRepository,
            PreferenceRepository preferenceRepository,
            UserBlockRepository userBlockRepository,
            PeerRegistryService peerRegistryService,
            ProfileExtendedService profileExtendedService,
            MatchingSnapshotLoader matchingSnapshotLoader,
            HardFilterService hardFilterService,
            ScoringService scoringService,
            PasswordEncoder passwordEncoder,
            JwtService jwtService,
            SimpMessagingTemplate messagingTemplate,
            ChatHistoryAndSyncService chatHistoryAndSyncService,
            ApplicationEventPublisher eventPublisher
    ) {
        this.userRepository = userRepository;
        this.profileRepository = profileRepository;
        this.swipeRepository = swipeRepository;
        this.matchRecordRepository = matchRecordRepository;
        this.preferenceRepository = preferenceRepository;
        this.userBlockRepository = userBlockRepository;
        this.peerRegistryService = peerRegistryService;
        this.profileExtendedService = profileExtendedService;
        this.matchingSnapshotLoader = matchingSnapshotLoader;
        this.hardFilterService = hardFilterService;
        this.scoringService = scoringService;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.messagingTemplate = messagingTemplate;
        this.chatHistoryAndSyncService = chatHistoryAndSyncService;
        this.eventPublisher = eventPublisher;
    }

    @Transactional
    public AuthDtos.AuthResponse register(AuthDtos.RegisterRequest req) {
        if (userRepository.existsByUsername(req.username().trim())) {
            throw new IllegalArgumentException("Username '" + req.username() + "' đã tồn tại");
        }
        if (userRepository.existsByEmail(req.email().trim())) {
            throw new IllegalArgumentException("Email '" + req.email() + "' đã được sử dụng");
        }

        User user = new User(
                req.username().trim(),
                req.email().trim(),
                passwordEncoder.encode(req.password())
        );
        user = userRepository.save(user);

        Profile profile = new Profile();
        profile.setUser(user);
        profile.setDisplayName(req.displayName().trim());
        profile.setAge(req.age());
        profile.setGender(req.gender() != null ? req.gender() : Gender.OTHER);
        profile.setInterestedIn(req.interestedIn() != null ? req.interestedIn() : Gender.ALL);
        profile.setBio(req.bio() != null && !req.bio().isBlank() ? req.bio().trim() : "");
        profile.setInterests(req.interests() != null && !req.interests().isBlank() ? req.interests().trim() : "");
        String resolvedAvatar = req.avatarUrl() != null && !req.avatarUrl().isBlank()
                ? req.avatarUrl().trim()
                : DefaultAvatarCatalog.pickAvatarForUser(user.getId(), user.getUsername(), profile.getGender());
        profile.setAvatarUrl(resolvedAvatar);
        profile.setPhotoUrlList(DefaultAvatarCatalog.pickGalleryForUser(
                user.getId(), user.getUsername(), profile.getGender(), resolvedAvatar));
        profile = profileRepository.save(profile);
        profileExtendedService.ensureUserExtendedRecordsInitialized(profile);

        // Đồng bộ lại chuỗi mã code chuẩn (sau khi syncUserInterests map tiếng Việt -> code)
        List<String> normalizedCodes = profileExtendedService.getMyExtendedProfile(user.getId()).interestCodes();
        String joinedCodes = String.join(",", normalizedCodes);
        if (!Objects.equals(profile.getInterests(), joinedCodes)) {
            profile.setInterests(joinedCodes.length() > 300 ? joinedCodes.substring(0, 300) : joinedCodes);
            profile = profileRepository.save(profile);
        }

        String token = jwtService.generateToken(user.getId(), user.getUsername());
        return new AuthDtos.AuthResponse(
                token,
                user.getId(),
                user.getUsername(),
                user.getEmail(),
                toProfileDto(profile, true)
        );
    }

    @Transactional(readOnly = true)
    public AuthDtos.AuthResponse login(AuthDtos.LoginRequest req) {
        User user = userRepository.findByUsername(req.username().trim())
                .orElseThrow(() -> new IllegalArgumentException("Sai tên đăng nhập hoặc mật khẩu"));

        if (!passwordEncoder.matches(req.password(), user.getPasswordHash())) {
            throw new IllegalArgumentException("Sai tên đăng nhập hoặc mật khẩu");
        }

        Profile profile = profileRepository.findByUserIdWithUser(user.getId())
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy hồ sơ người dùng"));

        String token = jwtService.generateToken(user.getId(), user.getUsername());
        return new AuthDtos.AuthResponse(
                token,
                user.getId(),
                user.getUsername(),
                user.getEmail(),
                toProfileDto(profile, true)
        );
    }

    @Transactional(readOnly = true)
    public ProfileDto getMyProfile(Long userId) {
        Profile profile = profileRepository.findByUserIdWithUser(userId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy hồ sơ cho userId=" + userId));
        return toProfileDto(profile, true);
    }

    @Transactional
    public ProfileDto updateMyProfile(Long userId, ProfileDto.UpdateProfileRequest req) {
        Profile profile = profileRepository.findByUserIdWithUser(userId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy hồ sơ cho userId=" + userId));

        profile.setDisplayName(req.displayName().trim());
        profile.setAge(req.age());
        profile.setGender(req.gender());
        profile.setInterestedIn(req.interestedIn());
        profile.setBio(req.bio() != null ? req.bio().trim() : "");
        profile.setInterests(req.interests() != null ? req.interests().trim() : "");
        if (req.avatarUrl() != null && !req.avatarUrl().isBlank()) {
            profile.setAvatarUrl(req.avatarUrl().trim());
        }
        profile.setUpdatedAt(LocalDateTime.now());
        List<Interest> resolved = profileExtendedService.syncUserInterests(userId, parseInterests(profile.getInterests()));
        String csvCodes = resolved.stream().map(Interest::getCode).collect(Collectors.joining(","));
        profile.setInterests(csvCodes.length() > 300 ? csvCodes.substring(0, 300) : csvCodes);
        profile = profileRepository.save(profile);

        preferenceRepository.findById(userId).ifPresent(pref -> {
            pref.setPreferredGender(req.interestedIn());
            pref.setUpdatedAt(LocalDateTime.now());
            preferenceRepository.save(pref);
        });

        profileExtendedService.recalculateAndSaveUserStats(profile);
        return toProfileDto(profile, true);
    }

    /**
     * Thuật toán gợi ý hồ sơ hợp nhất (Unified Discovery Engine V2):
     * - Lọc cứng hai chiều qua HardFilter (loại chặn 2 chiều, đã Match, đã Swipe, kiểm tra đối phương có chấp nhận mình không).
     * - Khớp từ khóa sở thích trên cả mã chuẩn (coding) lẫn tên tiếng Việt (Lập trình).
     * - Chấm điểm bằng ScoringService V2 (7 đặc trưng + trung bình điều hòa S(A,B)) và ẩn IP LAN trước khi Match.
     */
    @Transactional(readOnly = true)
    public List<ProfileDto> getSuggestions(
            Long currentUserId,
            Integer minAge,
            Integer maxAge,
            Gender genderFilter,
            String interestFilter
    ) {
        LoadedPopulationBundle bundle = matchingSnapshotLoader.loadPopulationBundle(Set.of(), Map.of());
        UserMatchingSnapshot viewerSnap = bundle.snapshotsByUserId().get(currentUserId);
        if (viewerSnap == null) {
            throw new IllegalArgumentException("Không tìm thấy hồ sơ của bạn");
        }

        Set<Long> swipedIds = new HashSet<>(swipeRepository.findSwipedTargetIdsBySwiperId(currentUserId));
        Set<Long> blockedIds = userBlockRepository.findBlockedPartnerIdsBidirectional(currentUserId);

        int effectiveMinAge = minAge != null ? minAge : viewerSnap.getMinAge();
        int effectiveMaxAge = maxAge != null ? maxAge : viewerSnap.getMaxAge();
        Gender effectiveGender = genderFilter != null ? genderFilter : viewerSnap.getPreferredGender();
        String normInterest = interestFilter != null ? interestFilter.trim().toLowerCase(Locale.ROOT) : "";

        record ScoredCandidate(ProfileDto dto, double scoreS) {}
        List<ScoredCandidate> scored = new ArrayList<>();

        for (UserMatchingSnapshot candSnap : bundle.snapshotsByUserId().values()) {
            Long cid = candSnap.getUserId();
            if (Objects.equals(cid, currentUserId)) continue;
            if (blockedIds.contains(cid)) continue;
            if (swipedIds.contains(cid)) continue;
            if (bundle.hardFilterContext().isAlreadyMatched(currentUserId, cid)) continue;

            // Lọc chiều người xem theo bộ lọc hiện hành
            if (candSnap.getAge() < effectiveMinAge || candSnap.getAge() > effectiveMaxAge) continue;
            if (effectiveGender != null && effectiveGender != Gender.ALL && candSnap.getGender() != effectiveGender) continue;

            // Lọc cứng chiều đối phương: ứng viên phải chấp nhận giới tính và độ tuổi của người xem
            if (!hardFilterService.acceptsDemographicsOneWay(candSnap, viewerSnap)) continue;

            // Tìm kiếm sở thích trên cả mã code và tên tiếng Việt
            if (!normInterest.isEmpty() && !matchesInterestQuery(candSnap, normInterest)) continue;

            CompatibilityScoreResult scoreRes = scoringService.scorePair(viewerSnap, candSnap, bundle.scoringContext());
            scored.add(new ScoredCandidate(
                    toProfileDtoFromSnapshot(candSnap, scoreRes, false),
                    scoreRes.scoreS()
            ));
        }

        scored.sort(Comparator.comparingDouble(ScoredCandidate::scoreS).reversed()
                .thenComparing(sc -> sc.dto().userId()));
        return scored.stream().map(ScoredCandidate::dto).collect(Collectors.toList());
    }

    /**
     * Xử lý Swipe (Like / Skip) với khóa hàng cặp user chuẩn hóa (minId < maxId) FOR UPDATE
     * để loại bỏ triệt để race condition MVCC Write Skew khi hai người cùng quẹt Like nhau.
     */
    @Transactional
    public SwipeDtos.SwipeResponse swipe(Long swiperId, SwipeDtos.SwipeRequest req) {
        if (Objects.equals(swiperId, req.targetUserId())) {
            throw new IllegalArgumentException("Không thể tự Swipe chính mình");
        }

        // Khóa cặp user theo thứ tự chuẩn hóa (minId < maxId) TRƯỚC mọi truy vấn SELECT khác
        // để thiết lập serialization & tránh MVCC snapshot cũ trong InnoDB REPEATABLE READ.
        long minId = Math.min(swiperId, req.targetUserId());
        long maxId = Math.max(swiperId, req.targetUserId());
        List<User> lockedPair = userRepository.findAndLockPairOrdered(minId, maxId);

        if (userBlockRepository.findBlockedPartnerIdsBidirectional(swiperId).contains(req.targetUserId())) {
            throw new IllegalArgumentException("Không thể tương tác với người dùng đã bị chặn hoặc báo cáo");
        }

        User swiper = lockedPair.stream()
                .filter(u -> Objects.equals(u.getId(), swiperId))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy userId=" + swiperId));
        User target = lockedPair.stream()
                .filter(u -> Objects.equals(u.getId(), req.targetUserId()))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy targetUserId=" + req.targetUserId()));

        Swipe swipe = swipeRepository.findBySwiperIdAndTargetId(swiperId, req.targetUserId())
                .orElseGet(() -> new Swipe(swiper, target, req.liked()));
        swipe.setLiked(req.liked());
        swipe.setCreatedAt(LocalDateTime.now());
        swipeRepository.save(swipe);
        swipeRepository.flush();

        if (!req.liked()) {
            eventPublisher.publishEvent(new UserSwipedEvent(swiperId, req.targetUserId(), false, false));
            return new SwipeDtos.SwipeResponse(req.targetUserId(), false, false, null);
        }

        Optional<Swipe> reverseSwipe = swipeRepository.findBySwiperIdAndTargetId(req.targetUserId(), swiperId);
        if (reverseSwipe.isPresent() && reverseSwipe.get().isLiked()) {
            MatchRecord matchRecord = matchRecordRepository.findBetweenUsers(swiperId, req.targetUserId())
                    .orElseGet(() -> matchRecordRepository.saveAndFlush(new MatchRecord(swiper, target)));

            Map<Long, UserMatchingSnapshot> snaps = matchingSnapshotLoader.loadSnapshotsForUsers(List.of(swiperId, target.getId()));
            ScoringContext scoringCtx = new ScoringContext(
                    ScoringContext.computeIdfMap(snaps.values()), Collections.emptyMap(), LocalDateTime.now());
            UserMatchingSnapshot swiperSnap = snaps.get(swiperId);
            UserMatchingSnapshot targetSnap = snaps.get(target.getId());

            CompatibilityScoreResult scoreForSwiper = (swiperSnap != null && targetSnap != null)
                    ? scoringService.scorePair(swiperSnap, targetSnap, scoringCtx)
                    : null;
            CompatibilityScoreResult scoreForTarget = (swiperSnap != null && targetSnap != null)
                    ? scoringService.scorePair(targetSnap, swiperSnap, scoringCtx)
                    : null;

            ProfileDto targetProfileDto = targetSnap != null
                    ? toProfileDtoFromSnapshot(targetSnap, scoreForSwiper, true)
                    : toProfileDto(profileRepository.findByUserIdWithUser(target.getId()).orElseThrow(), true);
            ProfileDto swiperProfileDto = swiperSnap != null
                    ? toProfileDtoFromSnapshot(swiperSnap, scoreForTarget, true)
                    : toProfileDto(profileRepository.findByUserIdWithUser(swiperId).orElseThrow(), true);

            MatchDto matchForSwiper = new MatchDto(
                    matchRecord.getId(),
                    matchRecord.getMatchedAt(),
                    targetProfileDto,
                    peerRegistryService.getPeerNode(target.getId())
            );

            MatchDto matchForTarget = new MatchDto(
                    matchRecord.getId(),
                    matchRecord.getMatchedAt(),
                    swiperProfileDto,
                    peerRegistryService.getPeerNode(swiperId)
            );

            log.info("[MATCH-EVENT] Match hai chiều thành công giữa User {} ({}) và User {} ({})!",
                    swiper.getId(), swiper.getUsername(), target.getId(), target.getUsername());
            messagingTemplate.convertAndSend("/topic/matches/" + swiper.getId(), matchForSwiper);
            messagingTemplate.convertAndSend("/topic/matches/" + target.getId(), matchForTarget);
            eventPublisher.publishEvent(new UserSwipedEvent(swiperId, req.targetUserId(), true, true));

            return new SwipeDtos.SwipeResponse(req.targetUserId(), true, true, matchForSwiper);
        }

        eventPublisher.publishEvent(new UserSwipedEvent(swiperId, req.targetUserId(), true, false));
        return new SwipeDtos.SwipeResponse(req.targetUserId(), true, false, null);
    }

    @Transactional(readOnly = true)
    public List<MatchDto> getMyMatches(Long currentUserId) {
        Set<Long> blockedIds = userBlockRepository.findBlockedPartnerIdsBidirectional(currentUserId);
        List<MatchRecord> records = matchRecordRepository.findAllByUserId(currentUserId);
        if (records.isEmpty()) {
            return Collections.emptyList();
        }

        Set<Long> profileUserIds = new LinkedHashSet<>();
        profileUserIds.add(currentUserId);
        for (MatchRecord r : records) {
            User partner = Objects.equals(r.getUser1().getId(), currentUserId) ? r.getUser2() : r.getUser1();
            if (!blockedIds.contains(partner.getId())) {
                profileUserIds.add(partner.getId());
            }
        }

        Map<Long, UserMatchingSnapshot> snaps = matchingSnapshotLoader.loadSnapshotsForUsers(profileUserIds);
        ScoringContext scoringCtx = new ScoringContext(
                ScoringContext.computeIdfMap(snaps.values()), Collections.emptyMap(), LocalDateTime.now());
        UserMatchingSnapshot mySnap = snaps.get(currentUserId);

        List<MatchDto> result = new ArrayList<>();
        for (MatchRecord r : records) {
            User partner = Objects.equals(r.getUser1().getId(), currentUserId) ? r.getUser2() : r.getUser1();
            if (blockedIds.contains(partner.getId())) continue;

            UserMatchingSnapshot partnerSnap = snaps.get(partner.getId());
            if (partnerSnap != null) {
                CompatibilityScoreResult scoreRes = mySnap != null
                        ? scoringService.scorePair(mySnap, partnerSnap, scoringCtx)
                        : null;
                result.add(new MatchDto(
                        r.getId(),
                        r.getMatchedAt(),
                        toProfileDtoFromSnapshot(partnerSnap, scoreRes, true),
                        peerRegistryService.getPeerNode(partner.getId())
                ));
            }
        }
        return result;
    }

    /**
     * Hủy ghép đôi (Unmatch): xóa Match, xóa Swipe 2 chiều cũ và XÓA NGAY toàn bộ hội thoại, tin nhắn, media.
     */
    @Transactional
    public void unmatch(Long currentUserId, Long matchId) {
        MatchRecord record = matchRecordRepository.findById(matchId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy bản ghi ghép đôi"));
        long u1 = record.getUser1().getId();
        long u2 = record.getUser2().getId();
        if (!Objects.equals(currentUserId, u1) && !Objects.equals(currentUserId, u2)) {
            throw new ChatForbiddenException("Bạn không có quyền hủy ghép đôi này");
        }

        matchRecordRepository.delete(record);
        swipeRepository.deleteSwipesBetweenUsers(u1, u2);
        chatHistoryAndSyncService.purgeConversationByPair(u1, u2);
        log.info("[UNMATCH] User {} đã hủy ghép đôi matchId={} với partner={}", currentUserId, matchId,
                Objects.equals(currentUserId, u1) ? u2 : u1);

        messagingTemplate.convertAndSend("/topic/chat-events/" + u1,
                Map.of("eventType", "UNMATCHED", "matchId", matchId, "partnerUserId", u2));
        messagingTemplate.convertAndSend("/topic/chat-events/" + u2,
                Map.of("eventType", "UNMATCHED", "matchId", matchId, "partnerUserId", u1));
    }

    /**
     * Xóa tài khoản: ngắt phiên LiveConnect, đánh dấu offline, dọn lịch sử chat & media trước khi xóa User.
     */
    @Transactional
    public void deleteAccount(Long currentUserId) {
        User user = userRepository.findById(currentUserId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy tài khoản"));
        peerRegistryService.markPeerOffline(currentUserId);
        eventPublisher.publishEvent(new UserAccountDeletedEvent(currentUserId));
        chatHistoryAndSyncService.purgeAllChatsForUser(currentUserId);
        userRepository.delete(user);
        log.info("[ACCOUNT-DELETE] Đã xóa tài khoản userId={} cùng toàn bộ dữ liệu chat/media", currentUserId);
    }

    /**
     * Chỉ xóa các lượt Bỏ qua (SKIP) của chính user hiện tại để xem lại,
     * TUYỆT ĐỐI giữ nguyên MatchRecord, hội thoại, tin nhắn, tệp media và daily_picks.
     */
    @Transactional
    public void resetSwipesAndMatchesForDemo(Long currentUserId) {
        swipeRepository.deleteSkippedSwipesBySwiperId(currentUserId);
    }

    public ProfileDto toProfileDto(Profile profile, boolean includePrivatePeerEndpoint) {
        List<String> interestList = parseInterests(profile.getInterests());
        PeerNodeDto peerNode = exposePeerNode(peerRegistryService.getPeerNode(profile.getUser().getId()), includePrivatePeerEndpoint);

        return new ProfileDto(
                profile.getUser().getId(),
                profile.getUser().getUsername(),
                profile.getDisplayName(),
                profile.getAge(),
                profile.getGender(),
                profile.getInterestedIn(),
                profile.getBio(),
                interestList,
                profile.getAvatarUrl(),
                100,
                peerNode,
                null,
                profile.getPhotoUrlList()
        );
    }

    private ProfileDto toProfileDtoFromSnapshot(
            UserMatchingSnapshot snap,
            CompatibilityScoreResult scoreRes,
            boolean includePrivatePeerEndpoint
    ) {
        PeerNodeDto peerNode = exposePeerNode(peerRegistryService.getPeerNode(snap.getUserId()), includePrivatePeerEndpoint);
        Integer score = scoreRes != null
                ? Math.max(1, Math.min(99, (int) Math.round(scoreRes.scoreS() * 100.0)))
                : 50;
        Map<String, Double> breakdown = scoreRes != null ? scoreRes.featuresAToB() : null;

        return new ProfileDto(
                snap.getUserId(),
                snap.getUsername(),
                snap.getDisplayName(),
                snap.getAge(),
                snap.getGender(),
                snap.getPreferredGender(),
                snap.getBio(),
                new ArrayList<>(snap.getInterestCodes()),
                snap.getAvatarUrl(),
                score,
                peerNode,
                breakdown,
                snap.getPhotoUrls()
        );
    }

    private PeerNodeDto exposePeerNode(PeerNodeDto raw, boolean includePrivateEndpoint) {
        if (raw == null || includePrivateEndpoint) {
            return raw;
        }
        return new PeerNodeDto(
                raw.userId(),
                raw.username(),
                null,
                0,
                0,
                0,
                0,
                raw.online(),
                raw.lastHeartbeatAt()
        );
    }

    private boolean matchesInterestQuery(UserMatchingSnapshot snap, String normQuery) {
        for (String code : snap.getInterestCodes()) {
            if (code != null && code.toLowerCase(Locale.ROOT).contains(normQuery)) {
                return true;
            }
        }
        for (String vi : snap.getInterestNamesViByCode().values()) {
            if (vi != null && vi.toLowerCase(Locale.ROOT).contains(normQuery)) {
                return true;
            }
        }
        return false;
    }

    private List<String> parseInterests(String raw) {
        if (raw == null || raw.isBlank()) return Collections.emptyList();
        return Arrays.stream(raw.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toList());
    }
}
