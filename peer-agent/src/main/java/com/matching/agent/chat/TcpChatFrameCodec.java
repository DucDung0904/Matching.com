package com.matching.agent.chat;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * GĐ4 + MỞ RỘNG LOCAL-FIRST - GIAO THỨC ĐÓNG/MỞ KHUNG TẦNG ỨNG DỤNG TRÊN NỀN TCP
 *
 * Cấu trúc Khung (Header cố định 7 Bytes - giữ tương thích ngược 100%):
 * +-------------------+----------------------+-----------------------------+------------------------+
 * | MAGIC (2 Bytes)   | TYPE (1 Byte)        | PAYLOAD LENGTH (4 Bytes)    | PAYLOAD (N Bytes)      |
 * | 0x4D 0x50 ('MP')  | 0x01 = CHAT_MSG      | Big-Endian Int32 (N)        | UTF-8 JSON String      |
 * |                   | 0x02 = CHAT_ACK      |                             |                        |
 * |                   | 0x03 = KEEPALIVE     |                             |                        |
 * |                   | 0x04 = READ_RECEIPT  |                             | (mốc đã đọc mới)       |
 * +-------------------+----------------------+-----------------------------+------------------------+
 */
public class TcpChatFrameCodec {

    public static final byte MAGIC_1 = 0x4D; // 'M'
    public static final byte MAGIC_2 = 0x50; // 'P'

    public static final byte TYPE_CHAT_MESSAGE = 0x01;
    public static final byte TYPE_CHAT_ACK = 0x02;
    public static final byte TYPE_KEEPALIVE = 0x03;
    public static final byte TYPE_READ_RECEIPT = 0x04;

    private static final int MAX_PAYLOAD_SIZE = 1024 * 1024; // Giới hạn 1 MB mỗi khung chat

    public record TcpFrame(byte type, int payloadLength, String jsonPayload) {
        public int totalFrameBytes() {
            return 7 + payloadLength;
        }
    }

    public static void writeFrame(DataOutputStream out, byte type, String jsonPayload) throws IOException {
        byte[] payloadBytes = jsonPayload != null
                ? jsonPayload.getBytes(StandardCharsets.UTF_8)
                : new byte[0];

        synchronized (out) {
            out.writeByte(MAGIC_1);
            out.writeByte(MAGIC_2);
            out.writeByte(type);
            out.writeInt(payloadBytes.length);
            if (payloadBytes.length > 0) {
                out.write(payloadBytes);
            }
            out.flush();
        }
    }

    public static TcpFrame readFrame(DataInputStream in) throws IOException {
        byte m1 = in.readByte();
        byte m2 = in.readByte();
        if (m1 != MAGIC_1 || m2 != MAGIC_2) {
            throw new IOException(String.format(
                    "Sai Magic Header khung TCP: nhận được (0x%02X, 0x%02X), kỳ vọng (0x4D, 0x50)", m1, m2));
        }

        byte type = in.readByte();
        int length = in.readInt();
        if (length < 0 || length > MAX_PAYLOAD_SIZE) {
            throw new IOException("Độ dài Payload không hợp lệ: " + length + " bytes");
        }

        byte[] payloadBytes = new byte[length];
        if (length > 0) {
            in.readFully(payloadBytes);
        }

        String json = new String(payloadBytes, StandardCharsets.UTF_8);
        return new TcpFrame(type, length, json);
    }
}
