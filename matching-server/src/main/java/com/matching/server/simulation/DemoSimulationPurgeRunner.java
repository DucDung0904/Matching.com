package com.matching.server.simulation;

import com.matching.server.config.DemoSimulationProperties;
import com.matching.server.entity.User;
import com.matching.server.repository.UserRepository;
import com.matching.server.service.MatchingAppService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Tiện ích dọn sạch 24 người dùng mô phỏng khi tắt app.demo.simulation.enabled=false
 * và bật app.demo.simulation.purge-on-startup=true trước khi mở cho người dùng thật.
 */
@Component
@ConditionalOnProperty(name = "app.demo.simulation.purge-on-startup", havingValue = "true")
public class DemoSimulationPurgeRunner {

    private static final Logger log = LoggerFactory.getLogger(DemoSimulationPurgeRunner.class);

    private final DemoSimulationProperties props;
    private final UserRepository userRepository;
    private final MatchingAppService matchingAppService;

    public DemoSimulationPurgeRunner(
            DemoSimulationProperties props,
            UserRepository userRepository,
            MatchingAppService matchingAppService
    ) {
        this.props = props;
        this.userRepository = userRepository;
        this.matchingAppService = matchingAppService;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void purgeSimulatedUsersOnStartup() {
        if (props.isEnabled()) {
            log.warn("[DemoSimulationPurge] Bỏ qua purge-on-startup vì app.demo.simulation.enabled đang bật.");
            return;
        }
        String rawDomain = props.getEmailDomain();
        String domain = (rawDomain == null || rawDomain.isBlank())
                ? "sim.matching.local"
                : (rawDomain.trim().startsWith("@") ? rawDomain.trim().substring(1) : rawDomain.trim());
        String suffix = "@" + domain;

        List<User> simulatedUsers = userRepository.findByEmailEndingWithIgnoreCase(suffix);
        int deleted = 0;
        for (User u : simulatedUsers) {
            try {
                matchingAppService.deleteAccount(u.getId());
                deleted++;
            } catch (Exception ex) {
                log.warn("[DemoSimulationPurge] Không thể xóa userId={}: {}", u.getId(), ex.getMessage());
            }
        }
        log.info("[DemoSimulationPurge] Đã dọn sạch {} tài khoản mô phỏng ({}) khỏi CSDL.", deleted, suffix);
    }
}
