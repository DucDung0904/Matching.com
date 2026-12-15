package com.matching.server.service;

import com.matching.server.chat.ChatExceptions.ChatForbiddenException;
import com.matching.server.chat.ChatHistoryAndSyncService;
import com.matching.server.dto.*;
import com.matching.server.entity.*;
import com.matching.server.repository.*;
import com.matching.server.security.JwtService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
    private final DailyPickRepository dailyPickRepository;
    private final UserBlockRepository userBlockRepository;
    private final PeerRegistryService peerRegistryService;
    private final ProfileExtendedService profileExtendedService;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final SimpMessagingTemplate messagingTemplate;
    private final ChatHistoryAndSyncService chatHistoryAndSyncService;

    public MatchingAppService(
            UserRepository userRepository,
            ProfileRepository profileRepository,
            SwipeRepository swipeRepository,
            MatchRecordRepository matchRecordRepository,
            DailyPickRepository dailyPickRepository,
            UserBlockRepository userBlockRepository,
            PeerRegistryService peerRegistryService,
            ProfileExtendedService profileExtendedService,
            PasswordEncoder passwordEncoder,
            JwtService jwtService,
            SimpMessagingTemplate messagingTemplate,
            ChatHistoryAndSyncService chatHistoryAndSyncService
    ) {
        this.userRepository = userRepository;
        this.profileRepository = profileRepository;
        this.swipeRepository = swipeRepository;
        this.matchRecordRepository = matchRecordRepository;
        this.dailyPickRepository = dailyPickRepository;
        this.userBlockRepository = userBlockRepository;
        this.peerRegistryService = peerRegistryService;
        this.profileExtendedService = profileExtendedService;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.messagingTemplate = messagingTemplate;
        this.chatHistoryAndSyncService = chatHistoryAndSyncService;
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
        profile.setBio(req.bio() != null ? req.bio() : "Xin chào! Mình đang tham gia mạng hẹn hò P2P Hybrid.");
        profile.setInterests(req.interests() != null && !req.interests().isBlank()
                ? req.interests()
                : "Music,Travel,Coding,Coffee");
        profile.setAvatarUrl(req.avatarUrl() != null && !req.avatarUrl().isBlank()
                ? req.avatarUrl()
                : "https://api.dicebear.com/7.x/adventurer/svg?seed=" + user.getUsername());
        profile = profileRepository.save(profile);
        profileExtendedService.ensureUserExtendedRecordsInitialized(profile);

        String token = jwtService.generateToken(user.getId(), user.getUsername());
        return new AuthDtos.AuthResponse(
                token,
                user.getId(),
                user.getUsername(),
                user.getEmail(),
                toProfileDto(profile, null)
        );
    }

    @Transactional(readOnly = true)
    public AuthDtos.AuthResponse login(AuthDtos.LoginRequest req) {
        User user = userRepository.findByUsername(req.username().trim())
                .orElseThrow(() -> new IllegalArgumentException("Sai tên đăng nhập hoặc mật khẩu"));

        if (!passwordEncoder.matches(req.password(), user.getPasswordHash())) {
            throw new IllegalArgumentException("Sai tên đăng nhập hoặc mật khẩu");
        }

        Profile profile = profileRepository.findByUserId(user.getId())
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy hồ sơ người dùng"));

        String token = jwtService.generateToken(user.getId(), user.getUsername());
        return new AuthDtos.AuthResponse(
                token,
                user.getId(),
                user.getUsername(),
                user.getEmail(),
                toProfileDto(profile, null)
        );
    }

    @Transactional(readOnly = true)
    public ProfileDto getMyProfile(Long userId) {
        Profile profile = profileRepository.findByUserId(userId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy hồ sơ cho userId=" + userId));
        return toProfileDto(profile, null);
    }

    @Transactional
    public ProfileDto updateMyProfile(Long userId, ProfileDto.UpdateProfileRequest req) {
        Profile profile = profileRepository.findByUserId(userId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy hồ sơ cho userId=" + userId));

        profile.setDisplayName(req.displayName().trim());
        profile.setAge(req.age());
        profile.setGender(req.gender());
        profile.setInterestedIn(req.interestedIn());
        profile.setBio(req.bio());
        profile.setInterests(req.interests());
        if (req.avatarUrl() != null && !req.avatarUrl().isBlank()) {
            profile.setAvatarUrl(req.avatarUrl().trim());
        }
        profile.setUpdatedAt(LocalDateTime.now());
        profile = profileRepository.save(profile);
        profileExtendedService.syncUserInterests(userId, parseInterests(profile.getInterests()));
        profileExtendedService.recalculateAndSaveUserStats(profile);
        return toProfileDto(profile, null);
    }

    /**
     * Thuật toán gợi ý hồ sơ (Discovery Suggestions):
     * - Loại bỏ chính mình và những người đã Swipe (Like/Skip)
     * - Lọc theo độ tuổi (minAge, maxAge), giới tính (gender), từ khóa sở thích (interest)
     * - Tính điểm tương hợp (Compatibility Score 0-100%) dựa trên sở thích chung và độ tuổi
     */
    @Transactional(readOnly = true)
    public List<ProfileDto> getSuggestions(
            Long currentUserId,
            Integer minAge,
            Integer maxAge,
            Gender genderFilter,
            String interestFilter
    ) {
        Profile myProfile = profileRepository.findByUserId(currentUserId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy hồ sơ của bạn"));

        Set<Long> swipedIds = new HashSet<>(swipeRepository.findSwipedTargetIdsBySwiperId(currentUserId));
        Set<Long> blockedIds = userBlockRepository.findBlockedPartnerIdsBidirectional(currentUserId);
        List<Profile> candidates = profileRepository.findAllCandidatesExcept(currentUserId);

        int effectiveMinAge = minAge != null ? minAge : 18;
        int effectiveMaxAge = maxAge != null ? maxAge : 99;
        Gender effectiveGender = genderFilter != null ? genderFilter : myProfile.getInterestedIn();
        String normInterest = interestFilter != null ? interestFilter.trim().toLowerCase() : "";

        return candidates.stream()
                .filter(p -> !blockedIds.contains(p.getUser().getId()))
                .filter(p -> !swipedIds.contains(p.getUser().getId()))
                .filter(p -> p.getAge() >= effectiveMinAge && p.getAge() <= effectiveMaxAge)
                .filter(p -> effectiveGender == null || effectiveGender == Gender.ALL || p.getGender() == effectiveGender)
                .filter(p -> normInterest.isEmpty()
                        || (p.getInterests() != null && p.getInterests().toLowerCase().contains(normInterest)))
                .map(p -> toProfileDto(p, myProfile))
                .sorted(Comparator.comparing(
                        (ProfileDto dto) -> dto.compatibilityScore() != null ? dto.compatibilityScore() : 0
                ).reversed())
                .collect(Collectors.toList());
    }

    /**
     * Xử lý Swipe (Like / Skip):
     * - Lưu bản ghi Swipe vào MySQL
     * - Nếu liked == true, kiểm tra đối phương đã Like mình chưa
     * - Nếu Like 2 chiều -> Tạo bản ghi MatchRecord, đẩy sự kiện STOMP WebSocket real-time
     *   tới cả 2 người dùng (/topic/matches/{userId}) kèm thông tin IP:Port P2P của đối phương!
     */
    @Transactional
    public SwipeDtos.SwipeResponse swipe(Long swiperId, SwipeDtos.SwipeRequest req) {
        if (Objects.equals(swiperId, req.targetUserId())) {
            throw new IllegalArgumentException("Không thể tự Swipe chính mình");
        }
        if (userBlockRepository.findBlockedPartnerIdsBidirectional(swiperId).contains(req.targetUserId())) {
            throw new IllegalArgumentException("Không thể tương tác với người dùng đã bị chặn hoặc báo cáo");
        }

        User swiper = userRepository.findById(swiperId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy userId=" + swiperId));
        User target = userRepository.findById(req.targetUserId())
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy targetUserId=" + req.targetUserId()));

        Swipe swipe = swipeRepository.findBySwiperIdAndTargetId(swiperId, req.targetUserId())
                .orElseGet(() -> new Swipe(swiper, target, req.liked()));
        swipe.setLiked(req.liked());
        swipe.setCreatedAt(LocalDateTime.now());
        swipeRepository.save(swipe);

        if (!req.liked()) {
            return new SwipeDtos.SwipeResponse(req.targetUserId(), false, false, null);
        }

        // Kiểm tra đối phương (target) đã Like mình (swiper) trước đó chưa
        Optional<Swipe> reverseSwipe = swipeRepository.findBySwiperIdAndTargetId(req.targetUserId(), swiperId);
        if (reverseSwipe.isPresent() && reverseSwipe.get().isLiked()) {
            MatchRecord matchRecord = matchRecordRepository.findBetweenUsers(swiperId, req.targetUserId())
                    .orElseGet(() -> matchRecordRepository.save(new MatchRecord(swiper, target)));

            Profile swiperProfile = profileRepository.findByUserId(swiperId).orElseThrow();
            Profile targetProfile = profileRepository.findByUserId(req.targetUserId()).orElseThrow();

            MatchDto matchForSwiper = new MatchDto(
                    matchRecord.getId(),
                    matchRecord.getMatchedAt(),
                    toProfileDto(targetProfile, swiperProfile),
                    peerRegistryService.getPeerNode(target.getId())
            );

            MatchDto matchForTarget = new MatchDto(
                    matchRecord.getId(),
                    matchRecord.getMatchedAt(),
                    toProfileDto(swiperProfile, targetProfile),
                    peerRegistryService.getPeerNode(swiper.getId())
            );

            // Bắn sự kiện Match real-time qua STOMP WebSocket (trên TCP 8080) tới cả 2 máy
            log.info("[MATCH-EVENT] Match hai chiều thành công giữa User {} ({}) và User {} ({})!",
                    swiper.getId(), swiper.getUsername(), target.getId(), target.getUsername());
            messagingTemplate.convertAndSend("/topic/matches/" + swiper.getId(), matchForSwiper);
            messagingTemplate.convertAndSend("/topic/matches/" + target.getId(), matchForTarget);

            return new SwipeDtos.SwipeResponse(req.targetUserId(), true, true, matchForSwiper);
        }

        return new SwipeDtos.SwipeResponse(req.targetUserId(), true, false, null);
    }

    @Transactional(readOnly = true)
    public List<MatchDto> getMyMatches(Long currentUserId) {
        Set<Long> blockedIds = userBlockRepository.findBlockedPartnerIdsBidirectional(currentUserId);
        List<MatchRecord> records = matchRecordRepository.findAllByUserId(currentUserId);
        if (records.isEmpty()) {
            return Collections.emptyList();
        }

        Set<Long> profileUserIds = new HashSet<>();
        profileUserIds.add(currentUserId);
        for (MatchRecord r : records) {
            User partner = Objects.equals(r.getUser1().getId(), currentUserId) ? r.getUser2() : r.getUser1();
            if (!blockedIds.contains(partner.getId())) {
                profileUserIds.add(partner.getId());
            }
        }

        Map<Long, Profile> profileByUserId = profileRepository.findAllByUserIdIn(profileUserIds).stream()
                .collect(Collectors.toMap(p -> p.getUser().getId(), p -> p, (a, b) -> a));
        Profile myProfile = profileByUserId.get(currentUserId);

        List<MatchDto> result = new ArrayList<>();
        for (MatchRecord r : records) {
            User partner = Objects.equals(r.getUser1().getId(), currentUserId) ? r.getUser2() : r.getUser1();
            if (blockedIds.contains(partner.getId())) continue;
            Profile partnerProfile = profileByUserId.get(partner.getId());
            if (partnerProfile != null) {
                result.add(new MatchDto(
                        r.getId(),
                        r.getMatchedAt(),
                        toProfileDto(partnerProfile, myProfile),
                        peerRegistryService.getPeerNode(partner.getId())
                ));
            }
        }
        return result;
    }

    /**
     * Hủy ghép đôi (Unmatch): xóa bản ghi match và XÓA NGAY toàn bộ hội thoại, tin nhắn, tệp media liên quan.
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
        chatHistoryAndSyncService.purgeConversationByPair(u1, u2);
        log.info("[UNMATCH] User {} đã hủy ghép đôi matchId={} với partner={}", currentUserId, matchId,
                Objects.equals(currentUserId, u1) ? u2 : u1);

        Map<String, Object> evt = Map.of("eventType", "UNMATCHED", "matchId", matchId);
        messagingTemplate.convertAndSend("/topic/chat-events/" + u1, evt);
        messagingTemplate.convertAndSend("/topic/chat-events/" + u2, evt);
    }

    /**
     * Xóa tài khoản: dọn sạch toàn bộ lịch sử trò chuyện & tệp media vật lý trước khi xóa bản ghi user (CASCADE).
     */
    @Transactional
    public void deleteAccount(Long currentUserId) {
        User user = userRepository.findById(currentUserId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy tài khoản"));
        chatHistoryAndSyncService.purgeAllChatsForUser(currentUserId);
        userRepository.delete(user);
        log.info("[ACCOUNT-DELETE] Đã xóa tài khoản userId={} cùng toàn bộ dữ liệu chat/media", currentUserId);
    }

    /**
     * Cho phép reset lượt Swipe của user hiện tại khi muốn demo quẹt lại từ đầu trước Giảng viên.
     */
    @Transactional
    public void resetSwipesAndMatchesForDemo(Long currentUserId) {
        List<MatchRecord> matches = matchRecordRepository.findAllByUserId(currentUserId);
        for (MatchRecord m : matches) {
            chatHistoryAndSyncService.purgeConversationByPair(m.getUser1().getId(), m.getUser2().getId());
        }
        matchRecordRepository.deleteAll(matches);
        List<Swipe> allSwipes = swipeRepository.findAll().stream()
                .filter(s -> Objects.equals(s.getSwiper().getId(), currentUserId)
                          || Objects.equals(s.getTarget().getId(), currentUserId))
                .toList();
        swipeRepository.deleteAll(allSwipes);
        List<DailyPick> myPicks = dailyPickRepository.findAll().stream()
                .filter(dp -> Objects.equals(dp.getUserId(), currentUserId))
                .toList();
        dailyPickRepository.deleteAll(myPicks);
    }

    public ProfileDto toProfileDto(Profile profile, Profile viewerProfile) {
        List<String> interestList = parseInterests(profile.getInterests());
        PeerNodeDto peerNode = peerRegistryService.getPeerNode(profile.getUser().getId());
        Integer score = viewerProfile != null ? calculateCompatibility(viewerProfile, profile, peerNode) : 100;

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
                score,
                peerNode
        );
    }

    private List<String> parseInterests(String raw) {
        if (raw == null || raw.isBlank()) return Collections.emptyList();
        return Arrays.stream(raw.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toList());
    }

    /**
     * Thuật toán chấm điểm tương hợp đa chiều (Multi-factor Compatibility Scoring):
     * 1. Tương đồng sở thích theo hệ số Sorensen-Dice (2 * |A ∩ B| / (|A| + |B|)) -> tối đa 55 điểm.
     * 2. Tương thích độ tuổi (Age Proximity Decay) -> tối đa 25 điểm.
     * 3. Tương thích xu hướng giới tính 2 chiều (Reciprocal Preference) -> tối đa 10 điểm.
     * 4. Trọng số hiện diện P2P LAN (Live P2P Peer Online Boost) -> +10 điểm nếu Peer Agent đang ONLINE.
     */
    private int calculateCompatibility(Profile viewer, Profile candidate, PeerNodeDto candidatePeer) {
        Set<String> setA = parseInterests(viewer.getInterests()).stream()
                .map(String::toLowerCase).collect(Collectors.toSet());
        Set<String> setB = parseInterests(candidate.getInterests()).stream()
                .map(String::toLowerCase).collect(Collectors.toSet());

        int shared = 0;
        for (String item : setA) {
            if (setB.contains(item)) shared++;
        }

        // 1. Điểm sở thích (Sorensen-Dice similarity, tối đa 55 điểm)
        double dice = (setA.isEmpty() || setB.isEmpty())
                ? 0.5
                : (2.0 * shared) / (setA.size() + setB.size());
        int interestScore = (int) Math.round(Math.min(55.0, dice * 55.0));

        // 2. Điểm khoảng cách tuổi (Tối đa 25 điểm, giảm mượt theo chênh lệch tuổi)
        int ageDiff = Math.abs(viewer.getAge() - candidate.getAge());
        int ageScore = Math.max(5, 25 - ageDiff * 3);

        // 3. Điểm tương thích giới tính 2 chiều (Tối đa 10 điểm)
        boolean viewerMatchesCandidate = candidate.getInterestedIn() == null
                || candidate.getInterestedIn() == Gender.ALL
                || candidate.getInterestedIn() == viewer.getGender();
        int reciprocalGenderScore = viewerMatchesCandidate ? 10 : 2;

        // 4. Điểm thưởng hiện diện P2P LAN (Tối đa 10 điểm nếu Peer Agent đang ONLINE)
        int p2pOnlineBoost = (candidatePeer != null && candidatePeer.online()) ? 10 : 3;

        return Math.min(99, Math.max(15, interestScore + ageScore + reciprocalGenderScore + p2pOnlineBoost));
    }
}
