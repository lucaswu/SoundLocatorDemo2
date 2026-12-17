package com.zhiyuan.soundlocatordemo.model;

import java.util.Locale;

/**
 * 协议 Type 0x01: 开机状态 (Payload 11 字节)
 * 字段:
 *  - OK: 1B, u8, 1 = 启动自检通过
 *  - MICS: 1B, u8, 麦克风数量
 *  - DIAG: 1B, u8, 1 = 自检通过; 0 = 存在告警
 *  - TEMP: 4B, float32 (小端), 温度 ℃
 *  - HUM: 4B, float32 (小端), 湿度 %RH
 */
public class BootStatusData {
    private static final byte[] EMPTY_BYTES = new byte[0];

    public final boolean isOk;
    public final int micsCount;
    public final boolean isDiagPass;
    public final float temperature;
    public final float humidity;
    public final byte[] rawBytes;
    public final long timestamp;

    public BootStatusData(boolean isOk, int micsCount, boolean isDiagPass, float temperature, float humidity, byte[] rawBytes) {
        this.isOk = isOk;
        this.micsCount = micsCount;
        this.isDiagPass = isDiagPass;
        this.temperature = temperature;
        this.humidity = humidity;
        this.rawBytes = (rawBytes != null && rawBytes.length > 0) ? rawBytes.clone() : EMPTY_BYTES;
        this.timestamp = System.currentTimeMillis();
    }

    public boolean isTempValid() {
        return !Float.isNaN(temperature) && !Float.isInfinite(temperature) && Math.abs(temperature - (-999.0f)) > 0.1f;
    }

    public boolean isHumValid() {
        return !Float.isNaN(humidity) && !Float.isInfinite(humidity) && Math.abs(humidity - (-999.0f)) > 0.1f;
    }

    @Override
    public String toString() {
        return String.format(Locale.getDefault(),
                "开机状态 | 自检:%s, 麦克风:%d个, 诊断:%s, 温度:%s, 湿度:%s",
                isOk ? "通过" : "异常",
                micsCount,
                isDiagPass ? "正常" : "告警",
                isTempValid() ? String.format(Locale.getDefault(), "%.1f℃", temperature) : "无效",
                isHumValid() ? String.format(Locale.getDefault(), "%.1f%%", humidity) : "无效");
    }
}

