package com.zhiyuan.soundlocatordemo.model;

import java.util.Locale;

/**
 * 协议 Type 0x02: 算法结果 (Payload 8 字节)
 * 字段:
 *  - AZ: 4B, float32 (小端), 方位角 0~360° (度), -999.0=无效/待机
 *  - EL: 4B, float32 (小端), 俯仰角 -90~90° (度), -999.0=无效/待机
 */
public class AlgorithmResultData {
    private static final byte[] EMPTY_BYTES = new byte[0];

    public final float azimuth;
    public final float elevation;
    public final boolean isValid;
    public final byte[] rawBytes;
    public final long timestamp;

    public AlgorithmResultData(float azimuth, float elevation, byte[] rawBytes) {
        this.azimuth = azimuth;
        this.elevation = elevation;
        this.isValid = isValueValid(azimuth) && isValueValid(elevation);
        this.rawBytes = (rawBytes != null && rawBytes.length > 0) ? rawBytes.clone() : EMPTY_BYTES;
        this.timestamp = System.currentTimeMillis();
    }

    public static boolean isValueValid(float val) {
        return !Float.isNaN(val) && !Float.isInfinite(val) && Math.abs(val - (-999.0f)) > 0.1f;
    }

    @Override
    public String toString() {
        if (!isValid) {
            return "无声源 (待机)";
        }
        return String.format(Locale.getDefault(), "方位角: %.1f°, 俯仰角: %.1f°", azimuth, elevation);
    }
}

