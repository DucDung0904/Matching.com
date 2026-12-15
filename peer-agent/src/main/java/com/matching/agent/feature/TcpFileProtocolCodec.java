package com.matching.agent.feature;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.zip.CRC32;

/**
 * GĐ5 - GIAO THỨC KHUNG NHỊ PHÂN CHO KÊNH TRUYỀN FILE P2P TRÊN NỀN TCP (PORT 9301 / 9302)
 *
 * Cấu trúc mỗi khung (Frame Header cố định 7 Bytes):
 * +---------------------+--------------------+-----------------------------+--------------------------+
 * | MAGIC (2 Bytes)     | OPCODE (1 Byte)    | PAYLOAD LENGTH (4 Bytes)    | PAYLOAD (N Bytes)        |
 * |  0x46 0x54 ('FT')   | 0x10 FILE_INIT     | Big-Endian Int32 (N)        | JSON Metadata / Binary   |
 * |                     | 0x11 RESUME_ACK    |                             |                          |
 * |                     | 0x12 FILE_CHUNK    |                             |                          |
 * |                     | 0x13 CHUNK_ACK     |                             |                          |
 * |                     | 0x14 FILE_VERIFY   |                             |                          |
 * |                     | 0x15 FILE_CANCEL   |                             |                          |
 * +---------------------+--------------------+-----------------------------+--------------------------+
 */
public class TcpFileProtocolCodec {

    public static final byte MAGIC_1 = 0x46; // 'F'
    public static final byte MAGIC_2 = 0x54; // 'T'

    public static final byte OP_FILE_INIT   = 0x10;
    public static final byte OP_RESUME_ACK  = 0x11;
    public static final byte OP_FILE_CHUNK  = 0x12;
    public static final byte OP_CHUNK_ACK   = 0x13;
    public static final byte OP_FILE_VERIFY = 0x14;
    public static final byte OP_FILE_CANCEL = 0x15;

    private static final int MAX_FRAME_BYTES = 4 * 1024 * 1024; // 4 MB max per frame

    public record FileFrame(byte opcode, byte[] payload) {
        public String payloadAsUtf8() {
            return new String(payload, StandardCharsets.UTF_8);
        }
    }

    public record ChunkPayload(String transferId, int chunkIndex, long crc32, byte[] data) {}

    public static void writeJsonFrame(DataOutputStream out, byte opcode, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        writeRawFrame(out, opcode, bytes);
    }

    public static void writeChunkFrame(DataOutputStream out, String transferId, int chunkIndex, byte[] chunkData, int len) throws IOException {
        long crc = computeCrc32(chunkData, 0, len);
        ByteArrayOutputStream baos = new ByteArrayOutputStream(len + 64);
        DataOutputStream dos = new DataOutputStream(baos);
        dos.writeUTF(transferId);
        dos.writeInt(chunkIndex);
        dos.writeLong(crc);
        dos.writeInt(len);
        dos.write(chunkData, 0, len);
        dos.flush();
        writeRawFrame(out, OP_FILE_CHUNK, baos.toByteArray());
    }

    public static ChunkPayload decodeChunkPayload(byte[] payload) throws IOException {
        DataInputStream dis = new DataInputStream(new ByteArrayInputStream(payload));
        String transferId = dis.readUTF();
        int chunkIndex = dis.readInt();
        long crc32 = dis.readLong();
        int len = dis.readInt();
        byte[] data = new byte[len];
        dis.readFully(data);
        return new ChunkPayload(transferId, chunkIndex, crc32, data);
    }

    public static void writeRawFrame(DataOutputStream out, byte opcode, byte[] payload) throws IOException {
        synchronized (out) {
            out.writeByte(MAGIC_1);
            out.writeByte(MAGIC_2);
            out.writeByte(opcode);
            out.writeInt(payload.length);
            if (payload.length > 0) {
                out.write(payload);
            }
            out.flush();
        }
    }

    public static FileFrame readFrame(DataInputStream in) throws IOException {
        byte m1 = in.readByte();
        byte m2 = in.readByte();
        if (m1 != MAGIC_1 || m2 != MAGIC_2) {
            throw new IOException(String.format("Sai Magic Header khung File TCP: (0x%02X, 0x%02X)", m1, m2));
        }
        byte opcode = in.readByte();
        int length = in.readInt();
        if (length < 0 || length > MAX_FRAME_BYTES) {
            throw new IOException("Độ dài khung File TCP không hợp lệ: " + length);
        }
        byte[] payload = new byte[length];
        if (length > 0) {
            in.readFully(payload);
        }
        return new FileFrame(opcode, payload);
    }

    public static long computeCrc32(byte[] data, int offset, int length) {
        CRC32 crc32 = new CRC32();
        crc32.update(data, offset, length);
        return crc32.getValue();
    }

    public static String computeSha256Hex(byte[] data) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        return HexFormat.of().formatHex(md.digest(data));
    }

    public static String computeFileSha256Hex(File file) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream fis = new BufferedInputStream(new FileInputStream(file))) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = fis.read(buf)) != -1) {
                md.update(buf, 0, n);
            }
        }
        return HexFormat.of().formatHex(md.digest());
    }
}
