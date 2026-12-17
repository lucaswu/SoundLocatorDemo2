package com.zhiyuan.soundlocatordemo;

import com.zhiyuan.soundlocatordemo.model.AlgorithmResultData;
import com.zhiyuan.soundlocatordemo.model.BootStatusData;
import com.zhiyuan.soundlocatordemo.model.EnvironmentData;

import java.util.Arrays;

/**
 * 智能眼镜 USB 数据接口协议解析器 (配套厂家对接版 v2.0)
 * 帧格式: [Header 2B (0xAA 0x55)] [Type 1B] [Payload N Bytes] [Checksum 1B]
 * Checksum = (sum(Header..Payload)) & 0xFF
 */
public class UsbProtocolParser {

    public static final byte HEADER_1 = (byte) 0xAA;
    public static final byte HEADER_2 = (byte) 0x55;

    public static final byte TYPE_BOOT_STATUS = 0x01;       // 开机状态
    public static final byte TYPE_ALGORITHM_RESULT = 0x02;  // 算法结果
    public static final byte TYPE_ENVIRONMENT_INFO = 0x03;  // 环境信息

    public static final int PAYLOAD_LEN_BOOT_STATUS = 11;
    public static final int PAYLOAD_LEN_ALGORITHM_RESULT = 8;
    public static final int PAYLOAD_LEN_ENVIRONMENT_INFO = 12;

    private static final int INITIAL_BUFFER_CAPACITY = 4096;
    private static final int MAX_BUFFER_CAPACITY = 16384;

    public interface ProtocolCallback {
        void onBootStatus(BootStatusData data);
        void onAlgorithmResult(AlgorithmResultData data);
        void onEnvironmentInfo(EnvironmentData data);
        void onChecksumError(int expected, int actual, byte[] raw);
        void onUnknownType(int type, byte[] raw);
    }

    private final ProtocolCallback callback;
    private final boolean copyRawBytes;
    private byte[] buffer = new byte[INITIAL_BUFFER_CAPACITY];
    private int bufferSize = 0;

    public UsbProtocolParser(ProtocolCallback callback) {
        this(callback, true);
    }

    public UsbProtocolParser(ProtocolCallback callback, boolean copyRawBytes) {
        this.callback = callback;
        this.copyRawBytes = copyRawBytes;
    }

    /**
     * 根据 Type 查表获取 Payload 长度
     * @return payload 长度, 若为未知 Type 返回 -1
     */
    public static int getPayloadLength(int type) {
        switch (type) {
            case 0x01:
                return PAYLOAD_LEN_BOOT_STATUS;
            case 0x02:
                return PAYLOAD_LEN_ALGORITHM_RESULT;
            case 0x03:
                return PAYLOAD_LEN_ENVIRONMENT_INFO;
            default:
                return -1;
        }
    }

    /**
     * 计算指定区间的累加和低 8 位
     */
    public static int calculateChecksum(byte[] data, int offset, int length) {
        int sum = 0;
        int end = offset + length;
        for (int i = offset; i < end; i++) {
            sum += (data[i] & 0xFF);
        }
        return sum & 0xFF;
    }

    /**
     * 向解析器写入新接收到的数据流
     */
    public synchronized void feedData(byte[] data, int offset, int length) {
        if (data == null || length <= 0 || offset < 0 || offset + length > data.length) return;

        // 防止异常噪声流导致缓冲区无限膨胀，超过上限时丢弃最旧字节仅保留最新数据
        if (length >= MAX_BUFFER_CAPACITY) {
            if (buffer.length < MAX_BUFFER_CAPACITY) {
                buffer = new byte[MAX_BUFFER_CAPACITY];
            }
            int keepOffset = offset + length - MAX_BUFFER_CAPACITY;
            System.arraycopy(data, keepOffset, buffer, 0, MAX_BUFFER_CAPACITY);
            bufferSize = MAX_BUFFER_CAPACITY;
        } else {
            int required = bufferSize + length;
            if (required > MAX_BUFFER_CAPACITY) {
                int drop = required - MAX_BUFFER_CAPACITY;
                int keep = bufferSize - drop;
                if (keep > 0) {
                    System.arraycopy(buffer, drop, buffer, 0, keep);
                    bufferSize = keep;
                } else {
                    bufferSize = 0;
                }
                required = bufferSize + length;
            }
            if (required > buffer.length) {
                int newCap = Math.min(MAX_BUFFER_CAPACITY, Math.max(buffer.length * 2, required));
                buffer = Arrays.copyOf(buffer, newCap);
            }
            System.arraycopy(data, offset, buffer, bufferSize, length);
            bufferSize += length;
        }

        processBuffer();
    }

    private void processBuffer() {
        final byte[] buf = buffer;
        final int len = bufferSize;
        int pos = 0;

        while (pos <= len - 4) { // 至少包含 Header(2B) + Type(1B) + Checksum(1B)
            // 1. 查找帧头 0xAA 0x55
            if ((buf[pos] & 0xFF) == 0xAA && (buf[pos + 1] & 0xFF) == 0x55) {
                int type = buf[pos + 2] & 0xFF;
                int payloadLen = getPayloadLength(type);

                if (payloadLen < 0) {
                    // 未知 Type: 按照协议第 8 章规范，忽略未知 Type，向后滑动 1 字节寻找下一个帧头
                    if (callback != null) {
                        byte[] unknownBytes = copyRawBytes
                                ? new byte[] { buf[pos], buf[pos + 1], buf[pos + 2] }
                                : null;
                        callback.onUnknownType(type, unknownBytes);
                    }
                    pos++;
                    continue;
                }

                int totalFrameLen = 4 + payloadLen; // Header(2) + Type(1) + Payload + Checksum(1)
                if (pos + totalFrameLen > len) {
                    // 缓冲区数据不够整帧，保留当前数据，等待下一次更多字节到达
                    break;
                }

                // 2. 校验和验证: Header..Payload 所有字节累加和低 8 位
                int calcChecksum = calculateChecksum(buf, pos, totalFrameLen - 1);
                int recvChecksum = buf[pos + totalFrameLen - 1] & 0xFF;

                if (calcChecksum == recvChecksum) {
                    // 3. 校验通过，直接基于当前缓冲区偏移分发解析
                    dispatchFrame(type, buf, pos, totalFrameLen);
                    pos += totalFrameLen;
                    continue;
                } else {
                    // 校验失败，通知错误并向后滑动 1 字节重新同步
                    if (callback != null) {
                        byte[] errFrame = copyRawBytes
                                ? Arrays.copyOfRange(buf, pos, pos + totalFrameLen)
                                : null;
                        callback.onChecksumError(calcChecksum, recvChecksum, errFrame);
                    }
                }
            }
            pos++;
        }

        // 原地压缩保留剩余未成帧的数据，避免重新分配数组
        int remaining = len - pos;
        if (remaining > 0 && pos > 0) {
            System.arraycopy(buf, pos, buf, 0, remaining);
        }
        bufferSize = remaining;
    }

    private void dispatchFrame(int type, byte[] buf, int offset, int totalFrameLen) {
        if (callback == null) return;

        byte[] raw = copyRawBytes ? Arrays.copyOfRange(buf, offset, offset + totalFrameLen) : null;
        switch (type) {
            case 0x01: {
                BootStatusData data = parseBootStatus(buf, offset, raw);
                callback.onBootStatus(data);
                break;
            }
            case 0x02: {
                AlgorithmResultData data = parseAlgorithmResult(buf, offset, raw);
                callback.onAlgorithmResult(data);
                break;
            }
            case 0x03: {
                EnvironmentData data = parseEnvironmentInfo(buf, offset, raw);
                callback.onEnvironmentInfo(data);
                break;
            }
        }
    }

    private static float readFloatLE(byte[] buf, int offset) {
        int bits = (buf[offset] & 0xFF)
                | ((buf[offset + 1] & 0xFF) << 8)
                | ((buf[offset + 2] & 0xFF) << 16)
                | ((buf[offset + 3] & 0xFF) << 24);
        return Float.intBitsToFloat(bits);
    }

    private static BootStatusData parseBootStatus(byte[] buf, int offset, byte[] raw) {
        boolean ok = (buf[offset + 3] & 0xFF) == 1;
        int mics = buf[offset + 4] & 0xFF;
        boolean diag = (buf[offset + 5] & 0xFF) == 1;
        float temp = readFloatLE(buf, offset + 6);
        float hum = readFloatLE(buf, offset + 10);
        return new BootStatusData(ok, mics, diag, temp, hum, raw);
    }

    private static AlgorithmResultData parseAlgorithmResult(byte[] buf, int offset, byte[] raw) {
        float az = readFloatLE(buf, offset + 3);
        float el = readFloatLE(buf, offset + 7);
        return new AlgorithmResultData(az, el, raw);
    }

    private static EnvironmentData parseEnvironmentInfo(byte[] buf, int offset, byte[] raw) {
        float temp = readFloatLE(buf, offset + 3);
        float hum = readFloatLE(buf, offset + 7);
        float press = readFloatLE(buf, offset + 11);
        return new EnvironmentData(temp, hum, press, raw);
    }

    /**
     * 解析 Type 0x01: 开机状态 (Payload 11 字节, 全帧 15 字节)
     * 排列: [AA 55][01][OK 1B][MICS 1B][DIAG 1B][TEMP 4B][HUM 4B][Checksum 1B]
     */
    public static BootStatusData parseBootStatus(byte[] frame) {
        return parseBootStatus(frame, 0, frame);
    }

    /**
     * 解析 Type 0x02: 算法结果 (Payload 8 字节, 全帧 12 字节)
     * 排列: [AA 55][02][AZ 4B][EL 4B][Checksum 1B]
     */
    public static AlgorithmResultData parseAlgorithmResult(byte[] frame) {
        return parseAlgorithmResult(frame, 0, frame);
    }

    /**
     * 解析 Type 0x03: 环境信息 (Payload 12 字节, 全帧 16 字节)
     * 排列: [AA 55][03][TEMP 4B][HUM 4B][PRESS 4B][Checksum 1B]
     */
    public static EnvironmentData parseEnvironmentInfo(byte[] frame) {
        return parseEnvironmentInfo(frame, 0, frame);
    }

    public synchronized void reset() {
        bufferSize = 0;
    }
}
