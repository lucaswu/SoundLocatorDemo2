package com.zhiyuan.soundlocatordemo;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.zhiyuan.soundlocatordemo.model.AlgorithmResultData;
import com.zhiyuan.soundlocatordemo.model.BootStatusData;
import com.zhiyuan.soundlocatordemo.model.EnvironmentData;

import java.util.HashMap;

public class SoundLocatorManager {
    private static final String TAG = "SoundLocatorManager";

    private static final String ACTION_USB_PERMISSION = "com.zhiyuan.soundlocatordemo.USB_PERMISSION";

    public static final int TARGET_VID = 0x1D6B; // 7531
    public static final int TARGET_PID = 0x0104; // 260

    public interface OnConnectionListener {
        void onDeviceAttached(UsbDevice device);
        void onDeviceDetached();
        void onConnecting(String message);
        void onConnected(UsbDevice device);
        void onDisconnected();
        void onError(String errorMsg);
    }

    public interface OnSoundLocatorEventListener {
        void onBootStatus(BootStatusData data);
        void onAlgorithmResult(AlgorithmResultData data);
        void onEnvironmentInfo(EnvironmentData data);
        void onStatsUpdate(long totalFrames, long validFrames, long errorFrames, int fps);
        void onRawLog(String message);
    }

    public interface OnDataReceivedListener {
        void onData(SoundLocatorData data);
        void onStatsUpdate(long totalFrames, long validFrames, long errorFrames, int fps);
    }

    private final Context context;
    private final UsbManager usbManager;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private OnConnectionListener connectionListener;
    private OnSoundLocatorEventListener eventListener;
    private OnDataReceivedListener legacyDataListener;

    private UsbDevice targetDevice;
    private UsbDeviceConnection usbConnection;
    private UsbInterface dataInterface;
    private UsbInterface controlInterface;
    private UsbEndpoint endpointIn;
    private UsbEndpoint endpointOut;

    private ReadThread readThread;
    private boolean isRegistered = false;

    // 统计计数
    private long totalFrames = 0;
    private long validFrames = 0;
    private long errorFrames = 0;
    private int fps = 0;
    private int framesInSecond = 0;
    private long lastFpsCalcTime = 0;

    // 超时检测: 超过 200ms 未收到 Type 0x02 视为链路中断/待机
    private volatile long lastAlgorithmResultTime = 0;
    private static final long TIMEOUT_THRESHOLD_MS = 200;

    private final BroadcastReceiver usbReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (ACTION_USB_PERMISSION.equals(action)) {
                synchronized (this) {
                    UsbDevice device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                    if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) {
                        if (device != null) {
                            Log.d(TAG, "USB 权限授予成功: " + device.getDeviceName());
                            connectDevice(device);
                        }
                    } else {
                        Log.w(TAG, "USB 权限被用户拒绝");
                        notifyError("USB 权限被拒绝，无法打开设备");
                    }
                }
            } else if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(action)) {
                UsbDevice device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                if (isTargetDevice(device)) {
                    Log.d(TAG, "检测到声源定位模块插入: " + device.getDeviceName());
                    if (connectionListener != null) {
                        connectionListener.onDeviceAttached(device);
                    }
                    findAndConnect();
                }
            } else if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(action)) {
                UsbDevice device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                if (device != null && targetDevice != null && device.getDeviceId() == targetDevice.getDeviceId()) {
                    Log.d(TAG, "声源定位模块已拔出");
                    disconnect();
                    if (connectionListener != null) {
                        connectionListener.onDeviceDetached();
                    }
                }
            }
        }
    };

    public SoundLocatorManager(Context context) {
        this.context = context.getApplicationContext();
        this.usbManager = (UsbManager) this.context.getSystemService(Context.USB_SERVICE);
    }

    public void setConnectionListener(OnConnectionListener listener) {
        this.connectionListener = listener;
    }

    public void setEventListener(OnSoundLocatorEventListener listener) {
        this.eventListener = listener;
    }

    public void setDataListener(OnDataReceivedListener listener) {
        this.legacyDataListener = listener;
    }

    public void register() {
        if (isRegistered) return;
        IntentFilter filter = new IntentFilter();
        filter.addAction(ACTION_USB_PERMISSION);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(usbReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            context.registerReceiver(usbReceiver, filter);
        }
        isRegistered = true;
    }

    public void unregister() {
        if (!isRegistered) return;
        try {
            context.unregisterReceiver(usbReceiver);
        } catch (Exception ignored) {}
        isRegistered = false;
        disconnect();
    }

    public boolean isConnected() {
        return readThread != null && readThread.isAlive() && usbConnection != null;
    }

    public UsbDevice getConnectedDevice() {
        return targetDevice;
    }

    public synchronized void findAndConnect() {
        if (isConnected()) {
            Log.d(TAG, "设备已连接，无需重新连接");
            return;
        }

        notifyConnecting("正在扫描 USB 设备...");
        HashMap<String, UsbDevice> deviceList = usbManager.getDeviceList();
        UsbDevice matched = null;

        for (UsbDevice device : deviceList.values()) {
            if (isTargetDevice(device)) {
                matched = device;
                break;
            }
        }

        // 如果没有精准匹配到 VID/PID，退化查找首个符合 CDC-ACM 特征的设备
        if (matched == null) {
            for (UsbDevice device : deviceList.values()) {
                if (isCdcAcmDevice(device)) {
                    matched = device;
                    Log.i(TAG, "匹配到通用 CDC-ACM 设备: " + device.getDeviceName());
                    break;
                }
            }
        }

        if (matched == null) {
            notifyError("未找到声源定位模块 (VID:0x1D6B, PID:0x0104)");
            return;
        }

        targetDevice = matched;
        if (!usbManager.hasPermission(targetDevice)) {
            notifyConnecting("请求 USB 访问权限...");
            int flags = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ? PendingIntent.FLAG_MUTABLE : 0;
            PendingIntent permissionIntent = PendingIntent.getBroadcast(
                    context, 0, new Intent(ACTION_USB_PERMISSION), flags);
            usbManager.requestPermission(targetDevice, permissionIntent);
        } else {
            connectDevice(targetDevice);
        }
    }

    private synchronized void connectDevice(UsbDevice device) {
        notifyConnecting("正在打开 USB 设备并建立通信...");

        stopReadThread();

        usbConnection = usbManager.openDevice(device);
        if (usbConnection == null) {
            notifyError("无法打开 USB 设备 (openDevice 失败，请检查 SELinux/权限)");
            return;
        }

        endpointIn = null;
        endpointOut = null;
        dataInterface = null;
        controlInterface = null;

        int interfaceCount = device.getInterfaceCount();
        for (int i = 0; i < interfaceCount; i++) {
            UsbInterface intf = device.getInterface(i);
            if (intf.getInterfaceClass() == UsbConstants.USB_CLASS_COMM) {
                controlInterface = intf;
            } else if (intf.getInterfaceClass() == UsbConstants.USB_CLASS_CDC_DATA) {
                dataInterface = intf;
            }

            for (int e = 0; e < intf.getEndpointCount(); e++) {
                UsbEndpoint ep = intf.getEndpoint(e);
                if (ep.getType() == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                    if (ep.getDirection() == UsbConstants.USB_DIR_IN) {
                        endpointIn = ep;
                        if (dataInterface == null) dataInterface = intf;
                    } else if (ep.getDirection() == UsbConstants.USB_DIR_OUT) {
                        endpointOut = ep;
                    }
                }
            }
        }

        if (dataInterface == null || endpointIn == null) {
            disconnect();
            notifyError("未找到 CDC Bulk IN 数据接收端点");
            return;
        }

        // 核心步骤：claimInterface(..., true)，force=true 断开内核 cdc_acm 驱动
        boolean claimSuccess = usbConnection.claimInterface(dataInterface, true);
        if (!claimSuccess) {
            disconnect();
            notifyError("抢占 USB 数据接口 (claimInterface) 失败");
            return;
        }

        if (controlInterface != null) {
            usbConnection.claimInterface(controlInterface, true);
            // 发送 CDC ACM 标准控制指令配置波特率并拉高 DTR/RTS
            try {
                // SET_LINE_CODING (115200 8N1)
                byte[] lineCoding = new byte[] {
                        (byte) 0x00, (byte) 0xC2, (byte) 0x01, (byte) 0x00, // 115200
                        0x00, // 1 Stop bit
                        0x00, // None Parity
                        0x08  // 8 Data bits
                };
                usbConnection.controlTransfer(0x21, 0x20, 0, controlInterface.getId(), lineCoding, lineCoding.length, 500);
                // SET_CONTROL_LINE_STATE: DTR=1, RTS=1
                usbConnection.controlTransfer(0x21, 0x22, 0x03, controlInterface.getId(), null, 0, 500);
            } catch (Exception e) {
                Log.w(TAG, "CDC ACM 串口控制参数下发异常 (不影响读取): " + e.getMessage());
            }
        }

        // 启动后台读取线程
        readThread = new ReadThread();
        readThread.start();

        Log.i(TAG, "声源定位模块已成功连接并启动接收线程");
        if (connectionListener != null) {
            mainHandler.post(() -> connectionListener.onConnected(device));
        }
    }

    public synchronized void disconnect() {
        stopReadThread();

        if (usbConnection != null) {
            try {
                if (dataInterface != null) {
                    usbConnection.releaseInterface(dataInterface);
                }
                if (controlInterface != null) {
                    usbConnection.releaseInterface(controlInterface);
                }
                usbConnection.close();
            } catch (Exception e) {
                Log.w(TAG, "关闭 USB 连接出现异常: " + e.getMessage());
            }
            usbConnection = null;
        }

        dataInterface = null;
        controlInterface = null;
        endpointIn = null;
        endpointOut = null;
        targetDevice = null;

        if (connectionListener != null) {
            mainHandler.post(connectionListener::onDisconnected);
        }
    }

    private void stopReadThread() {
        if (readThread != null) {
            readThread.running = false;
            readThread.interrupt();
            readThread = null;
        }
    }

    private boolean isTargetDevice(UsbDevice device) {
        if (device == null) return false;
        return device.getVendorId() == TARGET_VID && device.getProductId() == TARGET_PID;
    }

    private boolean isCdcAcmDevice(UsbDevice device) {
        if (device == null) return false;
        for (int i = 0; i < device.getInterfaceCount(); i++) {
            UsbInterface intf = device.getInterface(i);
            if (intf.getInterfaceClass() == UsbConstants.USB_CLASS_COMM &&
                    intf.getInterfaceSubclass() == 0x02) {
                return true;
            }
        }
        return false;
    }

    private void notifyConnecting(String msg) {
        if (connectionListener != null) {
            mainHandler.post(() -> connectionListener.onConnecting(msg));
        }
    }

    private void notifyError(String error) {
        if (connectionListener != null) {
            mainHandler.post(() -> connectionListener.onError(error));
        }
    }

    /**
     * 后台 USB Bulk IN 数据读取与解包线程
     */
    private class ReadThread extends Thread implements UsbProtocolParser.ProtocolCallback {
        private volatile boolean running = true;
        private final byte[] readBuffer = new byte[1024];
        private final UsbProtocolParser protocolParser;

        public ReadThread() {
            this.protocolParser = new UsbProtocolParser(this);
        }

        @Override
        public void run() {
            Log.d(TAG, "USB 读取线程已启动");
            lastFpsCalcTime = System.currentTimeMillis();
            framesInSecond = 0;

            while (running && usbConnection != null && endpointIn != null) {
                int bytesRead = usbConnection.bulkTransfer(endpointIn, readBuffer, readBuffer.length, 1000);
                if (bytesRead > 0) {
                    protocolParser.feedData(readBuffer, 0, bytesRead);
                } else if (bytesRead < 0) {
                    if (!running) break;
                }

                // 超时判定: 若超过 200ms 未收到 Type 0x02 算法结果
                long now = System.currentTimeMillis();
                if (lastAlgorithmResultTime > 0 && (now - lastAlgorithmResultTime) > TIMEOUT_THRESHOLD_MS) {
                    // 超时通知（可按需在 UI 表现为待机）
                }
            }
            Log.d(TAG, "USB 读取线程退出");
        }

        @Override
        public void onBootStatus(BootStatusData data) {
            countFrame(true);
            String logMsg = String.format("[%s] 开机状态 (0x01) | 自检:%s, 麦克风:%d个, 诊断:%s, 温度:%s, 湿度:%s | 原始帧: %s",
                    SoundLocatorData.formatTime(data.timestamp),
                    data.isOk ? "通过" : "异常",
                    data.micsCount,
                    data.isDiagPass ? "正常" : "告警",
                    data.isTempValid() ? String.format("%.1f℃", data.temperature) : "无效",
                    data.isHumValid() ? String.format("%.1f%%", data.humidity) : "无效",
                    SoundLocatorData.bytesToHex(data.rawBytes));

            mainHandler.post(() -> {
                if (eventListener != null) {
                    eventListener.onBootStatus(data);
                    eventListener.onRawLog(logMsg);
                    eventListener.onStatsUpdate(totalFrames, validFrames, errorFrames, fps);
                }
            });
        }

        @Override
        public void onAlgorithmResult(AlgorithmResultData data) {
            lastAlgorithmResultTime = System.currentTimeMillis();
            countFrame(data.isValid);

            // 构造兼容旧 UI 的 SoundLocatorData
            SoundLocatorData legacyData = new SoundLocatorData(data.azimuth, data.elevation, data.rawBytes);
            String logMsg = legacyData.toString();

            mainHandler.post(() -> {
                if (eventListener != null) {
                    eventListener.onAlgorithmResult(data);
                    eventListener.onRawLog(logMsg);
                    eventListener.onStatsUpdate(totalFrames, validFrames, errorFrames, fps);
                }
                if (legacyDataListener != null) {
                    legacyDataListener.onData(legacyData);
                    legacyDataListener.onStatsUpdate(totalFrames, validFrames, errorFrames, fps);
                }
            });
        }

        @Override
        public void onEnvironmentInfo(EnvironmentData data) {
            countFrame(true);
            String logMsg = String.format("[%s] 环境信息 (0x03) | 温度:%s, 湿度:%s, 气压:%s | 原始帧: %s",
                    SoundLocatorData.formatTime(data.timestamp),
                    data.isTempValid() ? String.format("%.1f℃", data.temperature) : "无效",
                    data.isHumValid() ? String.format("%.1f%%", data.humidity) : "无效",
                    data.isPressureValid() ? String.format("%.1f hPa", data.pressure / 100.0f) : "无效",
                    SoundLocatorData.bytesToHex(data.rawBytes));

            mainHandler.post(() -> {
                if (eventListener != null) {
                    eventListener.onEnvironmentInfo(data);
                    eventListener.onRawLog(logMsg);
                    eventListener.onStatsUpdate(totalFrames, validFrames, errorFrames, fps);
                }
            });
        }

        @Override
        public void onChecksumError(int expected, int actual, byte[] raw) {
            errorFrames++;
            Log.w(TAG, String.format("校验和错误: 计算值=0x%02X, 接收值=0x%02X, 帧: %s",
                    expected, actual, SoundLocatorData.bytesToHex(raw)));
            mainHandler.post(() -> {
                if (eventListener != null) {
                    eventListener.onStatsUpdate(totalFrames, validFrames, errorFrames, fps);
                }
                if (legacyDataListener != null) {
                    legacyDataListener.onStatsUpdate(totalFrames, validFrames, errorFrames, fps);
                }
            });
        }

        @Override
        public void onUnknownType(int type, byte[] raw) {
            Log.d(TAG, String.format("收到未知 Type: 0x%02X (忽略并跳过)", type));
        }

        private void countFrame(boolean isValid) {
            totalFrames++;
            if (isValid) {
                validFrames++;
            }
            framesInSecond++;

            long now = System.currentTimeMillis();
            if (now - lastFpsCalcTime >= 1000) {
                fps = (int) (framesInSecond * 1000.0f / (now - lastFpsCalcTime));
                framesInSecond = 0;
                lastFpsCalcTime = now;
            }
        }
    }
}
