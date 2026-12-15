package com.matching.server.chat;

import java.nio.ByteBuffer;
import java.util.UUID;

/**
 * Chuyển đổi chuẩn giữa chuỗi UUID (36 ký tự) và BINARY(16) cho cột messages.client_msg_id.
 */
public final class UuidBinaryUtil {

    private UuidBinaryUtil() {}

    public static byte[] toBytes(String uuidText) {
        if (uuidText == null || uuidText.isBlank()) {
            throw new IllegalArgumentException("clientMsgId không được để trống");
        }
        UUID uuid;
        try {
            uuid = UUID.fromString(uuidText.trim());
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("clientMsgId phải là UUID hợp lệ");
        }
        return toBytes(uuid);
    }

    public static byte[] toBytes(UUID uuid) {
        ByteBuffer bb = ByteBuffer.allocate(16);
        bb.putLong(uuid.getMostSignificantBits());
        bb.putLong(uuid.getLeastSignificantBits());
        return bb.array();
    }

    public static String fromBytes(byte[] bytes) {
        if (bytes == null || bytes.length != 16) {
            throw new IllegalArgumentException("BINARY(16) không hợp lệ cho client_msg_id");
        }
        ByteBuffer bb = ByteBuffer.wrap(bytes);
        long mostSig = bb.getLong();
        long leastSig = bb.getLong();
        return new UUID(mostSig, leastSig).toString();
    }
}
