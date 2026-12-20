package com.matching.server.simulation;

import com.matching.server.entity.Gender;
import com.matching.server.entity.RelationshipGoal;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Danh mục 24 hồ sơ người dùng mô phỏng (12 Nữ + 12 Nam) chia thành 5 cụm tính cách đa dạng,
 * phủ kín 20 mã sở thích chuẩn, 4 mục tiêu mối quan hệ và bảng hỏi 5 chiều để đảm bảo
 * Khám phá và 5 Gợi ý hôm nay phân hóa rõ rệt giữa từng tài khoản người dùng.
 */
public final class DemoPersonaCatalog {

    public static final String ARCH_TECH_COFFEE = "TECH_COFFEE";
    public static final String ARCH_ARTS_INDIE = "ARTS_INDIE";
    public static final String ARCH_SPORTS_OUTDOOR = "SPORTS_OUTDOOR";
    public static final String ARCH_COZY_INTROVERT = "COZY_INTROVERT";
    public static final String ARCH_SOCIAL_CULTURE = "SOCIAL_CULTURE";

    public record DemoPersonaSpec(
            String username,
            String displayName,
            int age,
            Gender gender,
            Gender preferredGender,
            int minAge,
            int maxAge,
            RelationshipGoal relationshipGoal,
            String archetype,
            String bio,
            List<String> interestCodes,
            int[] questionnaireAnswers,
            int[] questionnaireWeights,
            double initialResponseRate,
            String avatarUrl
    ) {}

    private static final List<DemoPersonaSpec> PERSONAS = List.of(
            // ======================= 12 NỮ (FEMALE) =======================
            new DemoPersonaSpec(
                    "sim_bao_tram",
                    "Bảo Trâm",
                    22,
                    Gender.FEMALE,
                    Gender.MALE,
                    20, 30,
                    RelationshipGoal.SERIOUS_DATING,
                    ARCH_TECH_COFFEE,
                    "Product Designer thích tối ưu từng chi tiết nhỏ, cuối tuần hay ngồi quán cà phê yên tĩnh và chơi board games cùng hội bạn.",
                    List.of("coding", "design", "coffee", "boardgames"),
                    new int[]{3, 3, 5, 2, 4},
                    new int[]{2, 2, 3, 2, 2},
                    0.88,
                    "https://api.dicebear.com/7.x/adventurer/svg?seed=BaoTram22"
            ),
            new DemoPersonaSpec(
                    "sim_minh_thu",
                    "Minh Thư",
                    24,
                    Gender.FEMALE,
                    Gender.ALL,
                    21, 32,
                    RelationshipGoal.LONG_TERM,
                    ARCH_TECH_COFFEE,
                    "UI/UX Engineer yêu cà phê cold brew, hay mang máy ảnh đi chụp phố chiều muộn và mê game co-op chiến thuật.",
                    List.of("design", "coffee", "gaming", "photography", "coding"),
                    new int[]{2, 4, 4, 3, 4},
                    new int[]{2, 3, 2, 2, 2},
                    0.85,
                    "https://api.dicebear.com/7.x/adventurer/svg?seed=MinhThu24"
            ),
            new DemoPersonaSpec(
                    "sim_khanh_linh",
                    "Khánh Linh",
                    23,
                    Gender.FEMALE,
                    Gender.MALE,
                    21, 31,
                    RelationshipGoal.CASUAL,
                    ARCH_TECH_COFFEE,
                    "Backend dev hệ thích sự rõ ràng nhưng không khô khan, rảnh là rủ bạn đi cà phê và thử các tựa board game mới.",
                    List.of("coding", "gaming", "boardgames", "coffee"),
                    new int[]{3, 3, 4, 2, 3},
                    new int[]{1, 2, 3, 1, 2},
                    0.79,
                    "https://api.dicebear.com/7.x/adventurer/svg?seed=KhanhLinh23"
            ),
            new DemoPersonaSpec(
                    "sim_ha_my",
                    "Hà My",
                    21,
                    Gender.FEMALE,
                    Gender.MALE,
                    20, 29,
                    RelationshipGoal.CASUAL,
                    ARCH_ARTS_INDIE,
                    "Sinh viên kiến trúc nghiện nhạc Indie Việt, thích săn góc phim nhựa cũ và ghé triển lãm nghệ thuật mỗi cuối tuần.",
                    List.of("music", "photography", "art", "movie", "coffee"),
                    new int[]{4, 4, 1, 3, 2},
                    new int[]{2, 2, 2, 2, 1},
                    0.84,
                    "https://api.dicebear.com/7.x/adventurer/svg?seed=HaMy21"
            ),
            new DemoPersonaSpec(
                    "sim_thuc_anh",
                    "Thục Anh",
                    25,
                    Gender.FEMALE,
                    Gender.ALL,
                    22, 33,
                    RelationshipGoal.SERIOUS_DATING,
                    ARCH_ARTS_INDIE,
                    "Chơi acoustic guitar vào những tối mưa và luôn mang theo máy ảnh film khi đi dạo bảo tàng nghệ thuật.",
                    List.of("guitar", "music", "art", "photography"),
                    new int[]{3, 3, 2, 2, 3},
                    new int[]{2, 2, 1, 2, 3},
                    0.81,
                    "https://api.dicebear.com/7.x/adventurer/svg?seed=ThucAnh25"
            ),
            new DemoPersonaSpec(
                    "sim_gia_han",
                    "Gia Hân",
                    23,
                    Gender.FEMALE,
                    Gender.MALE,
                    21, 31,
                    RelationshipGoal.SERIOUS_DATING,
                    ARCH_SPORTS_OUTDOOR,
                    "Runner sáng sớm ở công viên, thích trekking săn mây và tìm một người đồng hành năng động cho những chuyến đi xa.",
                    List.of("running", "hiking", "travel", "fitness", "badminton"),
                    new int[]{5, 3, 4, 4, 4},
                    new int[]{3, 2, 2, 2, 2},
                    0.91,
                    "https://api.dicebear.com/7.x/adventurer/svg?seed=GiaHan23"
            ),
            new DemoPersonaSpec(
                    "sim_phuong_thao",
                    "Phương Thảo",
                    26,
                    Gender.FEMALE,
                    Gender.ALL,
                    22, 35,
                    RelationshipGoal.FRIENDSHIP,
                    ARCH_SPORTS_OUTDOOR,
                    "Đánh cầu lông tối thứ 3-5-7, cuối tuần xen kẽ chạy bộ và tập yoga để giữ năng lượng tích cực suốt cả tuần.",
                    List.of("badminton", "running", "travel", "yoga"),
                    new int[]{4, 4, 3, 5, 4},
                    new int[]{3, 1, 2, 3, 2},
                    0.86,
                    "https://api.dicebear.com/7.x/adventurer/svg?seed=PhuongThao26"
            ),
            new DemoPersonaSpec(
                    "sim_quynh_nhu",
                    "Quỳnh Như",
                    22,
                    Gender.FEMALE,
                    Gender.MALE,
                    20, 30,
                    RelationshipGoal.LONG_TERM,
                    ARCH_SPORTS_OUTDOOR,
                    "Yêu thể thao ngoài trời, thích những buổi leo núi nhẹ và các cuộc trò chuyện thẳng thắn, chân thành.",
                    List.of("fitness", "hiking", "running", "travel"),
                    new int[]{5, 4, 3, 4, 5},
                    new int[]{2, 2, 2, 3, 2},
                    0.77,
                    "https://api.dicebear.com/7.x/adventurer/svg?seed=QuynhNhu22"
            ),
            new DemoPersonaSpec(
                    "sim_ngoc_diep",
                    "Ngọc Diệp",
                    24,
                    Gender.FEMALE,
                    Gender.MALE,
                    22, 34,
                    RelationshipGoal.LONG_TERM,
                    ARCH_COZY_INTROVERT,
                    "Nuôi hai bé mèo mướp, thích tự nấu bữa tối ấm cúng, đọc tiểu thuyết và tập yoga nhẹ nhàng trước khi ngủ.",
                    List.of("books", "cooking", "cats", "yoga", "coffee"),
                    new int[]{1, 2, 3, 1, 3},
                    new int[]{3, 2, 2, 3, 2},
                    0.89,
                    "https://api.dicebear.com/7.x/adventurer/svg?seed=NgocDiep24"
            ),
            new DemoPersonaSpec(
                    "sim_tuong_vy",
                    "Tường Vy",
                    27,
                    Gender.FEMALE,
                    Gender.ALL,
                    22, 34,
                    RelationshipGoal.SERIOUS_DATING,
                    ARCH_COZY_INTROVERT,
                    "Biên tập viên yêu sự bình yên, cuối tuần thích làm bánh tại nhà, xem phim tâm lý và chơi cùng mèo.",
                    List.of("cats", "books", "cooking", "movie"),
                    new int[]{2, 2, 4, 1, 2},
                    new int[]{3, 2, 2, 3, 2},
                    0.74,
                    "https://api.dicebear.com/7.x/adventurer/svg?seed=TuongVy27"
            ),
            new DemoPersonaSpec(
                    "sim_diem_quynh",
                    "Diễm Quỳnh",
                    20,
                    Gender.FEMALE,
                    Gender.FEMALE,
                    19, 28,
                    RelationshipGoal.FRIENDSHIP,
                    ARCH_SOCIAL_CULTURE,
                    "Thích học ngoại ngữ và giao lưu văn hóa, mê du lịch bụi cùng bạn bè và không bao giờ từ chối một ván board game.",
                    List.of("languages", "travel", "boardgames", "movie", "music"),
                    new int[]{4, 5, 2, 5, 3},
                    new int[]{2, 3, 1, 3, 2},
                    0.92,
                    "https://api.dicebear.com/7.x/adventurer/svg?seed=DiemQuynh20"
            ),
            new DemoPersonaSpec(
                    "sim_yen_nhi",
                    "Yến Nhi",
                    25,
                    Gender.FEMALE,
                    Gender.MALE,
                    22, 33,
                    RelationshipGoal.CASUAL,
                    ARCH_SOCIAL_CULTURE,
                    "Food blogger hay khám phá quán ăn bản địa ở mọi vùng đất mới, thích trò chuyện cởi mở và nghe nhạc sống.",
                    List.of("languages", "cooking", "travel", "music", "boardgames"),
                    new int[]{5, 4, 3, 4, 4},
                    new int[]{2, 2, 2, 3, 2},
                    0.68,
                    "https://api.dicebear.com/7.x/adventurer/svg?seed=YenNhi25"
            ),

            // ======================= 12 NAM (MALE) =======================
            new DemoPersonaSpec(
                    "sim_gia_huy",
                    "Gia Huy",
                    24,
                    Gender.MALE,
                    Gender.FEMALE,
                    19, 29,
                    RelationshipGoal.SERIOUS_DATING,
                    ARCH_TECH_COFFEE,
                    "Kỹ sư phần mềm thích tự pha pour-over buổi sáng, xây dự án cá nhân và tìm người đồng điệu để chia sẻ cuộc sống.",
                    List.of("coding", "design", "coffee", "gaming"),
                    new int[]{2, 3, 5, 2, 4},
                    new int[]{2, 2, 3, 2, 2},
                    0.87,
                    "https://api.dicebear.com/7.x/adventurer/svg?seed=GiaHuy24"
            ),
            new DemoPersonaSpec(
                    "sim_tuan_kiet",
                    "Tuấn Kiệt",
                    26,
                    Gender.MALE,
                    Gender.ALL,
                    20, 32,
                    RelationshipGoal.LONG_TERM,
                    ARCH_TECH_COFFEE,
                    "Làm hạ tầng hệ thống nhưng tính cách khá chill, mê board game trinh thám, điện ảnh và những quán cà phê có nhạc nhẹ.",
                    List.of("coding", "boardgames", "coffee", "movie", "design"),
                    new int[]{3, 3, 4, 2, 4},
                    new int[]{2, 2, 3, 1, 2},
                    0.83,
                    "https://api.dicebear.com/7.x/adventurer/svg?seed=TuanKiet26"
            ),
            new DemoPersonaSpec(
                    "sim_nhat_minh",
                    "Nhật Minh",
                    21,
                    Gender.MALE,
                    Gender.FEMALE,
                    19, 27,
                    RelationshipGoal.CASUAL,
                    ARCH_TECH_COFFEE,
                    "Sinh viên năm cuối mê lập trình game và thiết kế giao diện, thích nghe lo-fi khi code và tìm bạn cùng tần số.",
                    List.of("gaming", "coding", "design", "music"),
                    new int[]{2, 4, 4, 3, 3},
                    new int[]{1, 2, 2, 2, 2},
                    0.72,
                    "https://api.dicebear.com/7.x/adventurer/svg?seed=NhatMinh21"
            ),
            new DemoPersonaSpec(
                    "sim_quoc_bao",
                    "Quốc Bảo",
                    25,
                    Gender.MALE,
                    Gender.FEMALE,
                    20, 30,
                    RelationshipGoal.SERIOUS_DATING,
                    ARCH_ARTS_INDIE,
                    "Nhiếp ảnh gia tự do thích chụp chân dung bằng ống kính 35mm, chơi guitar mộc và thích những buổi cà phê trò chuyện sâu.",
                    List.of("photography", "music", "guitar", "art", "coffee"),
                    new int[]{4, 3, 2, 2, 3},
                    new int[]{2, 2, 1, 2, 2},
                    0.89,
                    "https://api.dicebear.com/7.x/adventurer/svg?seed=QuocBao25"
            ),
            new DemoPersonaSpec(
                    "sim_hai_dang",
                    "Hải Đăng",
                    22,
                    Gender.MALE,
                    Gender.ALL,
                    19, 29,
                    RelationshipGoal.CASUAL,
                    ARCH_ARTS_INDIE,
                    "Đam mê điện ảnh độc lập và nhiếp ảnh đường phố, cuối tuần hay lang thang ngắm triển lãm hoặc xem phim rạp muộn.",
                    List.of("movie", "music", "photography", "art"),
                    new int[]{3, 4, 1, 3, 2},
                    new int[]{2, 3, 2, 2, 1},
                    0.78,
                    "https://api.dicebear.com/7.x/adventurer/svg?seed=HaiDang22"
            ),
            new DemoPersonaSpec(
                    "sim_tien_dat",
                    "Tiến Đạt",
                    27,
                    Gender.MALE,
                    Gender.FEMALE,
                    21, 32,
                    RelationshipGoal.LONG_TERM,
                    ARCH_SPORTS_OUTDOOR,
                    "Hoàn thành hai giải half-marathon năm nay, yêu thích trekking Tây Bắc và mong gặp người bạn đồng hành tích cực.",
                    List.of("running", "fitness", "hiking", "travel", "badminton"),
                    new int[]{5, 3, 4, 4, 5},
                    new int[]{3, 2, 2, 2, 3},
                    0.90,
                    "https://api.dicebear.com/7.x/adventurer/svg?seed=TienDat27"
            ),
            new DemoPersonaSpec(
                    "sim_thanh_phong",
                    "Thanh Phong",
                    24,
                    Gender.MALE,
                    Gender.FEMALE,
                    19, 29,
                    RelationshipGoal.FRIENDSHIP,
                    ARCH_SPORTS_OUTDOOR,
                    "Cứ rảnh là ra sân cầu lông hoặc chạy bộ ven hồ, thích không khí sôi nổi và luôn sẵn sàng cho mọi kèo thể thao.",
                    List.of("badminton", "running", "hiking", "fitness"),
                    new int[]{4, 4, 3, 5, 4},
                    new int[]{3, 2, 2, 3, 2},
                    0.82,
                    "https://api.dicebear.com/7.x/adventurer/svg?seed=ThanhPhong24"
            ),
            new DemoPersonaSpec(
                    "sim_duc_anh",
                    "Đức Anh",
                    28,
                    Gender.MALE,
                    Gender.FEMALE,
                    21, 33,
                    RelationshipGoal.LONG_TERM,
                    ARCH_COZY_INTROVERT,
                    "Thích nấu các món Âu đơn giản tại nhà, đọc sách lịch sử vào sáng Chủ nhật và cực kỳ cưng một chú mèo anh lông ngắn.",
                    List.of("books", "cooking", "cats", "coffee", "guitar"),
                    new int[]{1, 2, 4, 1, 3},
                    new int[]{3, 2, 2, 3, 2},
                    0.86,
                    "https://api.dicebear.com/7.x/adventurer/svg?seed=DucAnh28"
            ),
            new DemoPersonaSpec(
                    "sim_tri_dung",
                    "Trí Dũng",
                    23,
                    Gender.MALE,
                    Gender.ALL,
                    19, 30,
                    RelationshipGoal.SERIOUS_DATING,
                    ARCH_COZY_INTROVERT,
                    "Chàng trai trầm tính thích thiền buổi sáng, uống cà phê phin chậm rãi và trò chuyện chất lượng trong không gian yên tĩnh.",
                    List.of("books", "yoga", "cats", "coffee"),
                    new int[]{2, 2, 3, 2, 2},
                    new int[]{3, 2, 2, 3, 2},
                    0.80,
                    "https://api.dicebear.com/7.x/adventurer/svg?seed=TriDung23"
            ),
            new DemoPersonaSpec(
                    "sim_minh_quan",
                    "Minh Quân",
                    30,
                    Gender.MALE,
                    Gender.FEMALE,
                    22, 35,
                    RelationshipGoal.SERIOUS_DATING,
                    ARCH_COZY_INTROVERT,
                    "Thích sự ổn định và ấm áp, cuối tuần thường tự nấu ăn ngon, đọc sách kinh tế và xem một bộ phim hay tại nhà.",
                    List.of("cooking", "books", "movie", "yoga"),
                    new int[]{1, 3, 4, 1, 3},
                    new int[]{2, 2, 3, 2, 3},
                    0.65,
                    "https://api.dicebear.com/7.x/adventurer/svg?seed=MinhQuan30"
            ),
            new DemoPersonaSpec(
                    "sim_hoang_phuc",
                    "Hoàng Phúc",
                    23,
                    Gender.MALE,
                    Gender.MALE,
                    20, 30,
                    RelationshipGoal.FRIENDSHIP,
                    ARCH_SOCIAL_CULTURE,
                    "Nói được tiếng Anh và tiếng Nhật cơ bản, mê giao lưu câu lạc bộ ngôn ngữ và thích tổ chức đêm chơi board game.",
                    List.of("languages", "travel", "boardgames", "movie"),
                    new int[]{4, 5, 2, 5, 3},
                    new int[]{2, 3, 1, 3, 2},
                    0.93,
                    "https://api.dicebear.com/7.x/adventurer/svg?seed=HoangPhuc23"
            ),
            new DemoPersonaSpec(
                    "sim_trung_kien",
                    "Trung Kiên",
                    26,
                    Gender.MALE,
                    Gender.ALL,
                    20, 34,
                    RelationshipGoal.CASUAL,
                    ARCH_SOCIAL_CULTURE,
                    "Thích xê dịch qua nhiều nền văn hóa, học nấu đặc sản địa phương và kết bạn với những người cởi mở, hài hước.",
                    List.of("languages", "travel", "music", "boardgames", "cooking"),
                    new int[]{5, 4, 2, 4, 4},
                    new int[]{2, 2, 1, 3, 2},
                    0.76,
                    "https://api.dicebear.com/7.x/adventurer/svg?seed=TrungKien26"
            )
    );

    private static final Map<String, DemoPersonaSpec> BY_USERNAME = PERSONAS.stream()
            .collect(Collectors.toUnmodifiableMap(DemoPersonaSpec::username, Function.identity()));

    private DemoPersonaCatalog() {}

    public static List<DemoPersonaSpec> all() {
        return PERSONAS;
    }

    public static Optional<DemoPersonaSpec> findByUsername(String username) {
        if (username == null) return Optional.empty();
        return Optional.ofNullable(BY_USERNAME.get(username));
    }
}
