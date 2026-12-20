package com.matching.server.config;

import com.matching.server.dto.AuthDtos;
import com.matching.server.entity.Gender;
import com.matching.server.repository.UserRepository;
import com.matching.server.service.MatchingAppService;
import com.matching.server.service.ProfileExtendedService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "app.seed.demo-users", havingValue = "true", matchIfMissing = true)
public class DataSeeder implements CommandLineRunner {

        private static final Logger log = LoggerFactory.getLogger(DataSeeder.class);

        private final UserRepository userRepository;
        private final MatchingAppService matchingAppService;
        private final ProfileExtendedService profileExtendedService;


        public DataSeeder(
                        UserRepository userRepository,
                        MatchingAppService matchingAppService,
                        ProfileExtendedService profileExtendedService) {
                this.userRepository = userRepository;
                this.matchingAppService = matchingAppService;
                this.profileExtendedService = profileExtendedService;
        }

        @Override
        public void run(String... args) {
                if (userRepository.count() > 0) {
                        profileExtendedService.syncAllExistingProfilesOnStartup();
                        return;
                }
                log.info("[DataSeeder] Khởi tạo 4 tài khoản mẫu phục vụ Demo LAN (Mật khẩu chung: 123456)...");

                matchingAppService.register(new AuthDtos.RegisterRequest(
                                "minh_khoa",
                                "khoa@matching.lan",
                                "123456",
                                "Minh Khoa (Laptop Node A)",
                                22,
                                Gender.MALE,
                                Gender.ALL,
                                "Sinh viên CNTT thích Lập trình mạng, P2P Socket, Cà phê và Nhiếp ảnh.",
                                "Coding,Coffee,Photography,Music,Travel",
                                DefaultAvatarCatalog.findPinnedDemoAvatar("minh_khoa").orElseThrow()));

                matchingAppService.register(new AuthDtos.RegisterRequest(
                                "lan_anh",
                                "lananh@matching.lan",
                                "123456",
                                "Lan Anh (Phone Node B)",
                                21,
                                Gender.FEMALE,
                                Gender.ALL,
                                "Thích nghe Indie, du lịch Đà Lạt, uống cà phê sáng và tìm hiểu công nghệ.",
                                "Music,Travel,Coffee,Photography,Art",
                                DefaultAvatarCatalog.findPinnedDemoAvatar("lan_anh").orElseThrow()));

                matchingAppService.register(new AuthDtos.RegisterRequest(
                                "thao_vy",
                                "thaovy@matching.lan",
                                "123456",
                                "Thảo Vy",
                                20,
                                Gender.FEMALE,
                                Gender.ALL,
                                "Yêu mèo, thích đọc sách, nấu ăn và dạo phố cuối tuần.",
                                "Books,Cooking,Cats,Music,Movie",
                                DefaultAvatarCatalog.findPinnedDemoAvatar("thao_vy").orElseThrow()));

                matchingAppService.register(new AuthDtos.RegisterRequest(
                                "hoang_nam",
                                "hoangnam@matching.lan",
                                "123456",
                                "Hoàng Nam",
                                23,
                                Gender.MALE,
                                Gender.ALL,
                                "Đam mê cầu lông, chạy bộ, lập trình hệ thống phân tán và acoustic guitar.",
                                "Coding,Badminton,Guitar,Music,Travel",
                                DefaultAvatarCatalog.findPinnedDemoAvatar("hoang_nam").orElseThrow()));

                log.info("[DataSeeder] Đã tạo sẵn tài khoản demo: minh_khoa / 123456 (Laptop) và lan_anh / 123456 (Điện thoại)");
        }
}
