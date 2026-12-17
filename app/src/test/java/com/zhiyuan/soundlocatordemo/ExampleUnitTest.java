package com.zhiyuan.soundlocatordemo;

import com.zhiyuan.soundlocatordemo.model.AlgorithmResultData;
import com.zhiyuan.soundlocatordemo.model.BootStatusData;
import com.zhiyuan.soundlocatordemo.model.EnvironmentData;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

public class ExampleUnitTest {

    private byte[] hexStringToByteArray(String s) {
        String clean = s.replaceAll("\\s+", "");
        int len = clean.length();
        byte[] data = new byte[len / 2];
        for (int i = 0; i < len; i += 2) {
            data[i / 2] = (byte) ((Character.digit(clean.charAt(i), 16) << 4)
                    + Character.digit(clean.charAt(i + 1), 16));
        }
        return data;
    }

    /**
     * 7.1 测试官方 Type 0x01 开机状态样例
     * 字节流: AA 55 01 01 09 01 66 66 DA 41 66 66 80 42 80
     * 预期: OK=1, MICS=9, DIAG=1, TEMP=27.30, HUM=64.20, Checksum=0x80
     */
    @Test
    public void testDocExample_Type01_BootStatus() {
        byte[] data = hexStringToByteArray("AA 55 01 01 09 01 66 66 DA 41 66 66 80 42 80");
        final List<BootStatusData> list = new ArrayList<>();

        UsbProtocolParser parser = new UsbProtocolParser(new UsbProtocolParser.ProtocolCallback() {
            @Override
            public void onBootStatus(BootStatusData d) {
                list.add(d);
            }
            @Override public void onAlgorithmResult(AlgorithmResultData d) {}
            @Override public void onEnvironmentInfo(EnvironmentData d) {}
            @Override public void onChecksumError(int expected, int actual, byte[] raw) {}
            @Override public void onUnknownType(int type, byte[] raw) {}
        });

        parser.feedData(data, 0, data.length);

        assertEquals(1, list.size());
        BootStatusData boot = list.get(0);
        assertTrue(boot.isOk);
        assertEquals(9, boot.micsCount);
        assertTrue(boot.isDiagPass);
        assertEquals(27.30f, boot.temperature, 0.01f);
        assertEquals(64.20f, boot.humidity, 0.01f);
    }

    /**
     * 7.2 测试官方 Type 0x02 算法结果样例
     * 字节流: AA 55 02 CD CC 34 42 CD CC F0 41 DA
     * 预期: AZ=45.20, EL=30.10, Checksum=0xDA
     */
    @Test
    public void testDocExample_Type02_AlgorithmResult() {
        byte[] data = hexStringToByteArray("AA 55 02 CD CC 34 42 CD CC F0 41 DA");
        final List<AlgorithmResultData> list = new ArrayList<>();

        UsbProtocolParser parser = new UsbProtocolParser(new UsbProtocolParser.ProtocolCallback() {
            @Override public void onBootStatus(BootStatusData d) {}
            @Override
            public void onAlgorithmResult(AlgorithmResultData d) {
                list.add(d);
            }
            @Override public void onEnvironmentInfo(EnvironmentData d) {}
            @Override public void onChecksumError(int expected, int actual, byte[] raw) {}
            @Override public void onUnknownType(int type, byte[] raw) {}
        });

        parser.feedData(data, 0, data.length);

        assertEquals(1, list.size());
        AlgorithmResultData res = list.get(0);
        assertTrue(res.isValid);
        assertEquals(45.20f, res.azimuth, 0.01f);
        assertEquals(30.10f, res.elevation, 0.01f);
    }

    /**
     * 测试 Type 0x02 无效/待机值 (-999.0f 与 NaN)
     */
    @Test
    public void testType02_InvalidValues() {
        assertFalse(AlgorithmResultData.isValueValid(-999.0f));
        assertFalse(AlgorithmResultData.isValueValid(Float.NaN));
        assertTrue(AlgorithmResultData.isValueValid(0.0f));
        assertTrue(AlgorithmResultData.isValueValid(180.5f));
    }

    /**
     * 7.3 测试官方 Type 0x03 环境信息样例
     * 字节流: AA 55 03 66 66 DA 41 66 66 80 42 80 E6 C5 47 E9
     * 预期: TEMP=27.30, HUM=64.20, PRESS=101325.0, Checksum=0xE9
     */
    @Test
    public void testDocExample_Type03_EnvironmentInfo() {
        byte[] data = hexStringToByteArray("AA 55 03 66 66 DA 41 66 66 80 42 80 E6 C5 47 E9");
        final List<EnvironmentData> list = new ArrayList<>();

        UsbProtocolParser parser = new UsbProtocolParser(new UsbProtocolParser.ProtocolCallback() {
            @Override public void onBootStatus(BootStatusData d) {}
            @Override public void onAlgorithmResult(AlgorithmResultData d) {}
            @Override
            public void onEnvironmentInfo(EnvironmentData d) {
                list.add(d);
            }
            @Override public void onChecksumError(int expected, int actual, byte[] raw) {}
            @Override public void onUnknownType(int type, byte[] raw) {}
        });

        parser.feedData(data, 0, data.length);

        assertEquals(1, list.size());
        EnvironmentData env = list.get(0);
        assertTrue(env.isTempValid());
        assertTrue(env.isHumValid());
        assertTrue(env.isPressureValid());
        assertEquals(27.30f, env.temperature, 0.01f);
        assertEquals(64.20f, env.humidity, 0.01f);
        assertEquals(101325.0f, env.pressure, 0.1f);
    }

    /**
     * 测试前导噪声、分包粘包与连续多帧
     */
    @Test
    public void testStreamSplittingAndNoise() {
        // 前缀垃圾 0xFF 0xAA 0x00, 接 Type 0x02, 接 Type 0x01
        byte[] stream = hexStringToByteArray(
                "FF AA 00 " +
                "AA 55 02 CD CC 34 42 CD CC F0 41 DA " +
                "AA 55 01 01 09 01 66 66 DA 41 66 66 80 42 80"
        );

        final List<Object> parsed = new ArrayList<>();
        UsbProtocolParser parser = new UsbProtocolParser(new UsbProtocolParser.ProtocolCallback() {
            @Override public void onBootStatus(BootStatusData d) { parsed.add(d); }
            @Override public void onAlgorithmResult(AlgorithmResultData d) { parsed.add(d); }
            @Override public void onEnvironmentInfo(EnvironmentData d) { parsed.add(d); }
            @Override public void onChecksumError(int expected, int actual, byte[] raw) {}
            @Override public void onUnknownType(int type, byte[] raw) {}
        });

        // 模拟逐字节或者拆分多块输入
        parser.feedData(stream, 0, 5);
        assertEquals(0, parsed.size()); // 尚未凑齐完整帧

        parser.feedData(stream, 5, stream.length - 5);
        assertEquals(2, parsed.size());
        assertTrue(parsed.get(0) instanceof AlgorithmResultData);
        assertTrue(parsed.get(1) instanceof BootStatusData);
    }
}
