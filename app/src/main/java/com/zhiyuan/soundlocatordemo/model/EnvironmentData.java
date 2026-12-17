package com.zhiyuan.soundlocatordemo.model;

import java.util.Locale;

/**
 * 协议 Type 0x03: 环境信息 (Payload 12 字节)
 * 字段:
 *  - TEMP: 4B, float32 (小端), 温度 ℃
 *  - HUM: 4B, float32 (小端), 湿度 %RH
 *  - PRESS: 4B, float32 (小端), 气压 Pa
 *  传感器读取失败时，TEMP/HUM/PRESS 以 -999.0 填充
 */
public class EnvironmentData {
    private static final byte[] EMPTY_BYTES = new byte[0];

    public final float temperature;
    public final float humidity;
    public final float pressure;
    public final byte[] rawBytes;
    public final long timestamp;

    public EnvironmentData(float temperature, float humidity, float pressure, byte[] rawBytes) {
        this.temperature = temperature;
        this.humidity = humidity;
        this.pressure = pressure;
        this.rawBytes = (rawBytes != null && rawBytes.length > 0) ? rawBytes.clone() : EMPTY_BYTES;
        this.timestamp = System.currentTimeMillis();
    }

    public boolean isTempValid() {
        return !Float.isNaN(temperature) && !Float.isInfinite(temperature) && Math.abs(temperature - (-999.0f)) > 0.1f;
    }

    public boolean isHumValid() {
        return !Float.isNaN(humidity) && !Float.isInfinite(humidity) && Math.abs(humidity - (-999.0f)) > 0.1f;
    }

    public boolean isPressureValid() {
        return !Float.isNaN(pressure) && !Float.isInfinite(pressure) && Math.abs(pressure - (-999.0f)) > 0.1f;
    }

    @Override
    public String toString() {
        return String.format(Locale.getDefault(),
                "环境信息 | 温度:%s, 湿度:%s, 气压:%s",
                isTempValid() ? String.format(Locale.getDefault(), "%.1f℃", temperature) : "无效",
                isHumValid() ? String.format(Locale.getDefault(), "%.1f%%", humidity) : "无效",
                isPressureValid() ? String.format(Locale.getDefault(), "%.1f hPa", pressure / 100.0f) : "无效");
    }
}

