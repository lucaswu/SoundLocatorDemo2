package com.zhiyuan.soundlocatordemo;

import com.zhiyuan.soundlocatordemo.model.AlgorithmResultData;
import java.util.Locale;

public class SoundLocatorData {
    private static final byte[] EMPTY_BYTES = new byte[0];
    private static final char[] HEX_CHARS = "0123456789ABCDEF".toCharArray();

    public final float azimuth;
    public final float elevation;
    public final boolean isValid;
    public final byte[] rawBytes;
    public final String rawHex;
    public final long timestamp;

    public SoundLocatorData(float azimuth, float elevation, byte[] rawBytes) {
        this.azimuth = azimuth;
        this.elevation = elevation;
        this.isValid = AlgorithmResultData.isValueValid(azimuth) && AlgorithmResultData.isValueValid(elevation);
        this.rawBytes = (rawBytes != null && rawBytes.length > 0) ? rawBytes.clone() : EMPTY_BYTES;
        this.rawHex = bytesToHex(this.rawBytes);
        this.timestamp = System.currentTimeMillis();
    }

    public static String bytesToHex(byte[] bytes) {
        if (bytes == null || bytes.length == 0) return "";
        char[] chars = new char[bytes.length * 3 - 1];
        int j = 0;
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            chars[j++] = HEX_CHARS[v >>> 4];
            chars[j++] = HEX_CHARS[v & 0x0F];
            if (i + 1 < bytes.length) {
                chars[j++] = ' ';
            }
        }
        return new String(chars);
    }

    @Override
    public String toString() {
        if (!isValid) {
            return String.format(Locale.getDefault(), "[%s] 无声源 (待机) | 原始帧: %s", 
                    formatTime(timestamp), rawHex);
        }
        return String.format(Locale.getDefault(), "[%s] 方位角: %.1f°, 俯仰/辅助: %.1f | 原始帧: %s",
                formatTime(timestamp), azimuth, elevation, rawHex);
    }

    public static String formatTime(long millis) {
        long sec = (millis / 1000) % 60;
        long min = (millis / (1000 * 60)) % 60;
        long hour = (millis / (1000 * 60 * 60)) % 24;
        long ms = millis % 1000;
        return String.format(Locale.getDefault(), "%02d:%02d:%02d.%03d", hour, min, sec, ms);
    }
}
