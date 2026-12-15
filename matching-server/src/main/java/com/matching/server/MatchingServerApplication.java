package com.matching.server;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.net.URI;
import java.nio.file.*;
import java.util.stream.Stream;

@SpringBootApplication
@EnableScheduling
public class MatchingServerApplication {

    public static void main(String[] args) {
        // Tự động hạ bytecode version 69 (do JRE 25 nhúng của IDE biên dịch) xuống 61 (Java 17)
        // trước khi bộ quét ASM ClassReader của Spring Boot 3.2.5 đọc file .class trên đĩa
        normalizeIdeClassFileVersions();
        SpringApplication.run(MatchingServerApplication.class, args);
    }

    private static void normalizeIdeClassFileVersions() {
        try {
            URI location = MatchingServerApplication.class
                    .getProtectionDomain()
                    .getCodeSource()
                    .getLocation()
                    .toURI();
            Path root = Paths.get(location);
            if (!Files.isDirectory(root)) return;

            try (Stream<Path> walk = Files.walk(root)) {
                walk.filter(p -> p.toString().endsWith(".class")).forEach(classFile -> {
                    try {
                        byte[] bytes = Files.readAllBytes(classFile);
                        // Magic 0xCAFEBABE, byte[6..7] là major version (61 = Java 17, 65 = Java 21, 69 = Java 25)
                        if (bytes.length > 8 && (bytes[7] & 0xFF) > 65) {
                            bytes[6] = 0;
                            bytes[7] = 61; // Chuẩn hóa về Java 17 (major version 61)
                            Files.write(classFile, bytes);
                        }
                    } catch (Exception ignored) {}
                });
            }
        } catch (Exception ignored) {}
    }
}
