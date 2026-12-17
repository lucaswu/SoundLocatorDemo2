package com.zhiyuan.soundlocatordemo;

import com.zhiyuan.soundlocatordemo.model.AlgorithmResultData;
import com.zhiyuan.soundlocatordemo.model.BootStatusData;
import com.zhiyuan.soundlocatordemo.model.EnvironmentData;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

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

    public interface ProtocolCallback {
        void onBootStatus(BootStatusData data);
        void onAlgorithmResult(AlgorithmResultData data);
        void onEnvironmentInfo(EnvironmentData data);
        void onChecksumError(int expected, int actual, byte[] raw);
        void onUnknownType(int type, byte[] raw);
    }

    private final ProtocolCallback callback;
    private final ByteArrayOutputStream streamBuffer = new ByteArrayOutputStream();

    public UsbProtocolParser(ProtocolCallback callback) {
        this.callback = callback;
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
        for (int i = 0; i < length; i++) {
            sum += (data[offset + i] & 0xFF);
        }
        return sum & 0xFF;
    }

    /**
     * 向解析器写入新接收到的数据流
     */
    public synchronized void feedData(byte[] data, int offset, int length) {
        if (data == null || length <= 0) return;
        streamBuffer.write(data, offset, length);
        processStreamBuffer();
    }

    private void processStreamBuffer() {
        byte[] buf = streamBuffer.toByteArray();
        int len = buf.length;
        int offset = 0;

        while (offset <= len - 4) { // 至少包含 Header(2B) + Type(1B) + Checksum(1B)
            // 1. 查找帧头 0xAA 0x55
            if ((buf[offset] & 0xFF) == 0xAA && (buf[offset + 1] & 0xFF) == 0x55) {
                int type = buf[offset + 2] & 0xFF;
                int payloadLen = getPayloadLength(type);

                if (payloadLen < 0) {
                    // 未知 Type: 按照协议第 8 章规范，忽略未知 Type，向后滑动 1 字节寻找下一个帧头
                    if (callback != null) {
                        byte[] unknownByte = new byte[] { buf[offset], buf[offset + 1], buf[offset + 2] };
                        callback.onUnknownType(type, unknownByte);
                    }
                    offset++;
                    continue;
                }

                int totalFrameLen = 2 + 1 + payloadLen + 1; // Header(2) + Type(1) + Payload + Checksum(1)
                if (offset + totalFrameLen > len) {
                    // 缓冲区数据不够整帧，保留当前数据，等待下一次更多字节到达
                    break;
                }

                // 2. 校验和验证: Header..Payload 所有字节累加和低 8 位
                int calcChecksum = calculateChecksum(buf, offset, totalFrameLen - 1);
                int recvChecksum = buf[offset + totalFrameLen - 1] & 0xFF;

                byte[] frame = new byte[totalFrameLen];
                System.arraycopy(buf, offset, frame, 0, totalFrameLen);

                if (calcChecksum == recvChecksum) {
                    // 3. 校验通过，分发解析
                    dispatchFrame(type, frame);
                    offset += totalFrameLen;
                    continue;
                } else {
                    // 校验失败，通知错误并向后滑动 1 字节重新同步
                    if (callback != null) {
                        callback.onChecksumError(calcChecksum, recvChecksum, frame);
                    }
                }
            }
            offset++;
        }

        // 清理已消费的字节，保留剩余未成帧的数据
        streamBuffer.reset();
        if (offset < len) {
            streamBuffer.write(buf, offset, len - offset);
        }
    }

    private void dispatchFrame(int type, byte[] frame) {
        if (callback == null) return;

        switch (type) {
            case 0x01: {
                BootStatusData data = parseBootStatus(frame);
                callback.onBootStatus(data);
                break;
            }
            case 0x02: {
                AlgorithmResultData data = parseAlgorithmResult(frame);
                callback.onAlgorithmResult(data);
                break;
            }
            case 0x03: {
                EnvironmentData data = parseEnvironmentInfo(frame);
                callback.onEnvironmentInfo(data);
                break;
            }
        }
    }

    /**
     * 解析 Type 0x01: 开机状态 (Payload 11 字节, 全帧 15 字节)
     * 排列: [AA 55][01][OK 1B][MICS 1B][DIAG 1B][TEMP 4B][HUM 4B][Checksum 1B]
     */
    public static BootStatusData parseBootStatus(byte[] frame) {
        boolean ok = (frame[3] & 0xFF) == 1;
        int mics = frame[4] & 0xFF;
        boolean diag = (frame[5] & 0xFF) == 1;
        float temp = ByteBuffer.wrap(frame, 6, 4).order(ByteOrder.LITTLE_ENDIAN).getFloat();
        float hum = ByteBuffer.wrap(frame, 10, 4).order(ByteOrder.LITTLE_ENDIAN).getFloat();
        return new BootStatusData(ok, mics, diag, temp, hum, frame);
    }

    /**
     * 解析 Type 0x02: 算法结果 (Payload 8 字节, 全帧 12 字节)
     * 排列: [AA 55][02][AZ 4B][EL 4B][Checksum 1B]
     */
    public static AlgorithmResultData parseAlgorithmResult(byte[] frame) {
        float az = ByteBuffer.wrap(frame, 3, 4).order(ByteOrder.LITTLE_ENDIAN).getFloat();
        float el = ByteBuffer.wrap(frame, 7, 4).order(ByteOrder.LITTLE_ENDIAN).getFloat();
        return new AlgorithmResultData(az, el, frame);
    }

    /**
     * 解析 Type 0x03: 环境信息 (Payload 12 字节, 全帧 16 字节)
     * 排列: [AA 55][03][TEMP 4B][HUM 4B][PRESS 4B][Checksum 1B]
     */
    public static EnvironmentData parseEnvironmentInfo(byte[] frame) {
        float temp = ByteBuffer.wrap(frame, 3, 4).order(ByteOrder.LITTLE_ENDIAN).getFloat();
        float hum = ByteBuffer.wrap(frame, 7, 4).order(ByteOrder.LITTLE_ENDIAN).getFloat();
        float press = ByteBuffer.wrap(frame, 11, 4).order(ByteOrder.LITTLE_ENDIAN).getFloat();
        return new EnvironmentData(temp, hum, press, frame);
    }

    public synchronized void reset() {
        streamBuffer.reset();
    }
}

