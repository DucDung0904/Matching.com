package com.matching.server.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.flyway.FlywayMigrationStrategy;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Tự động chạy flyway.repair() trước migrate() khi bật cờ app.flyway.repair-before-migrate
 * nhằm dọn bản ghi migration thất bại (success=0) hoặc đồng bộ checksum an toàn trên TiDB Cloud / MySQL.
 */
@Configuration
public class FlywayRepairStrategyConfig {

    private static final Logger log = LoggerFactory.getLogger(FlywayRepairStrategyConfig.class);

    @Bean
    public FlywayMigrationStrategy flywayMigrationStrategy(
            @Value("${app.flyway.repair-before-migrate:true}") boolean repairBeforeMigrate
    ) {
        return flyway -> {
            if (repairBeforeMigrate) {
                log.info("[Flyway] Chạy flyway.repair() trước migrate()...");
                flyway.repair();
            }
            flyway.migrate();
        };
    }
}
