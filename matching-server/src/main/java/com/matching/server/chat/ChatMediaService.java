package com.matching.server.chat;

import com.matching.server.chat.ChatAuthorizationService.ConversationRow;
import com.matching.server.chat.ChatDtos.MediaUploadResponse;
import com.matching.server.chat.ChatExceptions.ChatForbiddenException;
import com.matching.server.chat.ChatExceptions.ChatPayloadTooLargeException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.*;

/**
 * Quản lý lưu trữ tệp media trên thư mục đĩa có hạn mức (KHÔNG lưu nhị phân trong DB).
 * Kiểm tra MIME allow-list, chữ ký đầu tệp (magic bytes), kích thước tối đa và tổng hạn mức đĩa.
 */
@Service
public class ChatMediaService {

    private static final Logger log = LoggerFactory.getLogger(ChatMediaService.class);

    public record MediaDownload(
            Resource resource,
            String mimeType,
            String originalFilename,
            long sizeBytes
    ) {}

    private final JdbcTemplate jdbcTemplate;
    private final ChatProperties chatProperties;
    private final ChatAuthorizationService authorizationService;

    public ChatMediaService(
            JdbcTemplate jdbcTemplate,
            ChatProperties chatProperties,
            ChatAuthorizationService authorizationService
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.chatProperties = chatProperties;
        this.authorizationService = authorizationService;
    }

    @Transactional
    public MediaUploadResponse uploadMedia(Long uploaderId, Long partnerUserId, Long conversationId, MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Tệp tải lên không được rỗng");
        }

        ConversationRow conv;
        if (conversationId != null) {
            conv = authorizationService.loadAndAuthorizeConversation(uploaderId, conversationId);
        } else if (partnerUserId != null) {
            conv = authorizationService.ensureAuthorizedConversation(uploaderId, partnerUserId);
        } else {
            throw new IllegalArgumentException("Cần cung cấp conversationId hoặc partnerUserId");
        }

        long maxFileBytes = chatProperties.getMedia().getMaxFileBytes();
        if (file.getSize() > maxFileBytes) {
            throw new ChatPayloadTooLargeException("Tệp vượt quá giới hạn kích thước cho phép (" + maxFileBytes + " bytes)");
        }

        String mime = normalizeMime(file.getContentType());
        if (!isMimeAllowed(mime)) {
            throw new IllegalArgumentException("Định dạng tệp không được hỗ trợ: " + mime);
        }

        Long currentUsed = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(size_bytes), 0) FROM chat_media", Long.class
        );
        long usedBytes = currentUsed != null ? currentUsed : 0L;
        if (usedBytes + file.getSize() > chatProperties.getMedia().getMaxTotalStorageBytes()) {
            throw new ChatPayloadTooLargeException("Thư mục lưu trữ media trên server đã đạt hạn mức dung lượng");
        }

        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw new IllegalStateException("Không đọc được dữ liệu tệp tải lên");
        }

        if (!matchesMagicBytes(mime, bytes)) {
            throw new IllegalArgumentException("Nội dung tệp không khớp với định dạng khai báo");
        }

        String sha256 = sha256Hex(bytes);
        String originalFilename = sanitizeFilename(file.getOriginalFilename());
        String ext = extractSafeExtension(originalFilename, mime);
        String mediaRef = "med_" + UUID.randomUUID().toString().replace("-", "");
        String relativePath = "conv_" + conv.id() + "/" + mediaRef + ext;

        Path baseDir = resolveStorageRoot();
        Path targetPath = baseDir.resolve(relativePath).normalize();
        if (!targetPath.startsWith(baseDir)) {
            throw new IllegalArgumentException("Đường dẫn tệp không hợp lệ");
        }

        try {
            Files.createDirectories(targetPath.getParent());
            Path tmp = targetPath.resolveSibling(targetPath.getFileName() + ".tmp");
            Files.write(tmp, bytes);
            Files.move(tmp, targetPath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            try {
                Files.write(targetPath, bytes);
            } catch (IOException ex) {
                throw new IllegalStateException("Không thể ghi tệp media xuống đĩa");
            }
        }

        jdbcTemplate.update(
                "INSERT INTO chat_media (media_ref, conversation_id, uploader_id, original_filename, relative_path, mime_type, size_bytes, sha256, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, NOW(3))",
                mediaRef, conv.id(), uploaderId, originalFilename, relativePath, mime, bytes.length, sha256
        );

        log.info("[ChatMedia] Upload thành công mediaRef={} convId={} sizeBytes={}", mediaRef, conv.id(), bytes.length);
        return new MediaUploadResponse(mediaRef, conv.id(), originalFilename, mime, bytes.length, sha256);
    }

    public MediaDownload loadMediaForDownload(Long requesterId, String mediaRef) {
        if (mediaRef == null || !mediaRef.matches("^[a-zA-Z0-9_\\-]{8,128}$")) {
            throw new IllegalArgumentException("Mã mediaRef không hợp lệ");
        }

        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT conversation_id, original_filename, relative_path, mime_type, size_bytes FROM chat_media WHERE media_ref = ?",
                mediaRef
        );
        if (rows.isEmpty()) {
            throw new ChatForbiddenException("Không tìm thấy tệp media hoặc bạn không có quyền truy cập");
        }

        Map<String, Object> row = rows.get(0);
        long convId = ((Number) row.get("conversation_id")).longValue();
        authorizationService.loadAndAuthorizeConversation(requesterId, convId);

        String relativePath = String.valueOf(row.get("relative_path"));
        Path baseDir = resolveStorageRoot();
        Path filePath = baseDir.resolve(relativePath).normalize();
        if (!filePath.startsWith(baseDir) || !Files.exists(filePath)) {
            throw new IllegalArgumentException("Tệp media đã bị dọn hoặc không còn tồn tại trên đĩa");
        }

        return new MediaDownload(
                new FileSystemResource(filePath),
                String.valueOf(row.get("mime_type")),
                String.valueOf(row.get("original_filename")),
                ((Number) row.get("size_bytes")).longValue()
        );
    }

    public boolean verifyMediaBelongsToConversation(String mediaRef, long conversationId) {
        if (mediaRef == null || mediaRef.isBlank()) return true;
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM chat_media WHERE media_ref = ? AND conversation_id = ?",
                Integer.class,
                mediaRef, conversationId
        );
        return count != null && count > 0;
    }

    public long deleteMediaByRefs(Collection<String> mediaRefs) {
        if (mediaRefs == null || mediaRefs.isEmpty()) return 0L;
        List<String> cleanRefs = mediaRefs.stream()
                .filter(Objects::nonNull)
                .filter(s -> !s.isBlank())
                .distinct()
                .toList();
        if (cleanRefs.isEmpty()) return 0L;

        String placeholders = String.join(",", Collections.nCopies(cleanRefs.size(), "?"));
        List<String> relPaths = jdbcTemplate.query(
                "SELECT relative_path FROM chat_media WHERE media_ref IN (" + placeholders + ")",
                (rs, i) -> rs.getString("relative_path"),
                cleanRefs.toArray()
        );

        long deletedFiles = deletePhysicalFiles(relPaths);
        jdbcTemplate.update(
                "DELETE FROM chat_media WHERE media_ref IN (" + placeholders + ")",
                cleanRefs.toArray()
        );
        return deletedFiles;
    }

    public long deletePhysicalMediaForConversation(long conversationId) {
        List<String> relPaths = jdbcTemplate.query(
                "SELECT relative_path FROM chat_media WHERE conversation_id = ?",
                (rs, i) -> rs.getString("relative_path"),
                conversationId
        );
        long deleted = deletePhysicalFiles(relPaths);
        Path convDir = resolveStorageRoot().resolve("conv_" + conversationId);
        try {
            if (Files.isDirectory(convDir)) {
                try (var stream = Files.list(convDir)) {
                    if (stream.findAny().isEmpty()) {
                        Files.deleteIfExists(convDir);
                    }
                }
            }
        } catch (IOException ignored) {}
        return deleted;
    }

    public long deletePhysicalMediaForUser(long userId) {
        List<String> relPaths = jdbcTemplate.query(
                "SELECT cm.relative_path FROM chat_media cm "
                        + "JOIN conversations c ON c.id = cm.conversation_id "
                        + "WHERE c.user_a = ? OR c.user_b = ?",
                (rs, i) -> rs.getString("relative_path"),
                userId, userId
        );
        return deletePhysicalFiles(relPaths);
    }

    private long deletePhysicalFiles(List<String> relPaths) {
        Path baseDir = resolveStorageRoot();
        long count = 0;
        for (String rel : relPaths) {
            if (rel == null || rel.isBlank()) continue;
            try {
                Path p = baseDir.resolve(rel).normalize();
                if (p.startsWith(baseDir) && Files.deleteIfExists(p)) {
                    count++;
                }
            } catch (IOException ignored) {}
        }
        return count;
    }

    public Path resolveStorageRoot() {
        return Paths.get(chatProperties.getMedia().getStorageDir()).toAbsolutePath().normalize();
    }

    private String normalizeMime(String raw) {
        if (raw == null || raw.isBlank()) return "application/octet-stream";
        int semi = raw.indexOf(';');
        return (semi > 0 ? raw.substring(0, semi) : raw).trim().toLowerCase(Locale.ROOT);
    }

    private boolean isMimeAllowed(String mime) {
        for (String allowed : chatProperties.getMedia().getAllowedMimeTypes()) {
            if (allowed != null && allowed.trim().equalsIgnoreCase(mime)) {
                return true;
            }
        }
        return false;
    }

    private boolean matchesMagicBytes(String mime, byte[] bytes) {
        if (bytes.length < 4) {
            return "text/plain".equals(mime);
        }
        return switch (mime) {
            case "image/png" -> (bytes[0] & 0xFF) == 0x89 && bytes[1] == 0x50 && bytes[2] == 0x4E && bytes[3] == 0x47;
            case "image/jpeg" -> (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xD8 && (bytes[2] & 0xFF) == 0xFF;
            case "image/gif" -> bytes[0] == 'G' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == '8';
            case "image/webp" -> bytes.length >= 12
                    && bytes[0] == 'R' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == 'F'
                    && bytes[8] == 'W' && bytes[9] == 'E' && bytes[10] == 'B' && bytes[11] == 'P';
            case "application/pdf" -> bytes[0] == '%' && bytes[1] == 'P' && bytes[2] == 'D' && bytes[3] == 'F';
            case "text/plain" -> true;
            default -> true;
        };
    }

    private String sanitizeFilename(String raw) {
        if (raw == null || raw.isBlank()) return "file.bin";
        String base = raw.replace('\\', '/');
        int slash = base.lastIndexOf('/');
        if (slash >= 0) base = base.substring(slash + 1);
        String cleaned = base.replaceAll("[^a-zA-Z0-9._\\- ]", "_").trim();
        if (cleaned.isEmpty()) cleaned = "file.bin";
        return cleaned.length() > 180 ? cleaned.substring(0, 180) : cleaned;
    }

    private String extractSafeExtension(String filename, String mime) {
        int dot = filename.lastIndexOf('.');
        if (dot > 0 && dot < filename.length() - 1) {
            String ext = filename.substring(dot).toLowerCase(Locale.ROOT);
            if (ext.matches("^\\.[a-z0-9]{1,8}$")) {
                return ext;
            }
        }
        return switch (mime) {
            case "image/jpeg" -> ".jpg";
            case "image/png" -> ".png";
            case "image/webp" -> ".webp";
            case "image/gif" -> ".gif";
            case "application/pdf" -> ".pdf";
            case "text/plain" -> ".txt";
            default -> ".bin";
        };
    }

    private String sha256Hex(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(data);
            StringBuilder sb = new StringBuilder(64);
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("Không thể tính SHA-256");
        }
    }
}
