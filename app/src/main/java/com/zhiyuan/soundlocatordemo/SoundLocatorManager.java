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
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;

import com.zhiyuan.soundlocatordemo.model.AlgorithmResultData;
import com.zhiyuan.soundlocatordemo.model.BootStatusData;
import com.zhiyuan.soundlocatordemo.model.EnvironmentData;

import java.util.HashMap;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

public class SoundLocatorManager {
    private static final String TAG = "SoundLocatorManager";

    private static final String ACTION_USB_PERMISSION = "com.zhiyuan.soundlocatordemo.USB_PERMISSION";

    public static final int TARGET_VID = 0x1D6B; // 7531
    public static final int TARGET_PID = 0x0104; // 260

    // USB Bulk IN 单次读取超时 (50ms): 兼顾低延时、快速安全断连与 200ms 待机超时精度
    private static final int READ_TIMEOUT_MS = 50;
    private static final long FAST_ERROR_ELAPSED_MS = 10L;
    private static final int MAX_CONSECUTIVE_FAST_ERRORS = 10;

    // 超时检测: 超过 200ms 未收到 Type 0x02 视为链路中断/待机
    private static final long TIMEOUT_THRESHOLD_MS = 200L;

    // 主线程刷新与日志节流间隔
    private static final long UI_UPDATE_INTERVAL_MS = 16L;      // 最高 ~60fps
    private static final long STATS_UPDATE_INTERVAL_MS = 250L;  // 统计信息 4Hz
    private static final long ERROR_LOG_INTERVAL_MS = 1000L;    // 异常日志 1Hz 限流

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

    // 单线程守护执行器，串行化所有 USB 枚举/打开/配置/关闭操作，避免阻塞主线程与并发竞态
    private final ExecutorService usbOpsExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "SoundLocator-UsbOps");
        t.setDaemon(true);
        return t;
    });

    private volatile OnConnectionListener connectionListener;
    private volatile OnSoundLocatorEventListener eventListener;
    private volatile OnDataReceivedListener legacyDataListener;
    private volatile boolean rawLogEnabled = false;

    private volatile UsbDevice targetDevice;
    private volatile UsbDeviceConnection usbConnection;
    private UsbInterface dataInterface;
    private UsbInterface controlInterface;
    private volatile UsbEndpoint endpointIn;
    private UsbEndpoint endpointOut;

    private volatile ReadThread readThread;
    private volatile boolean connecting = false;
    private boolean isRegistered = false;

    // 统计计数
    private volatile long totalFrames = 0;
    private volatile long validFrames = 0;
    private volatile long errorFrames = 0;
    private volatile int fps = 0;
    private int framesInSecond = 0;
    private long lastFpsCalcTime = 0;

    // 超时检测状态 (使用单调时钟 elapsedRealtime)
    private volatile long lastAlgorithmResultTime = 0;
    private volatile boolean timedOutToIdle = false;

    // 最新帧合并与主线程节流状态
    private final AtomicReference<AlgorithmResultData> latestAlgorithmResult = new AtomicReference<>();
    private final AtomicBoolean uiFlushScheduled = new AtomicBoolean(false);
    private volatile long lastUiDispatchTime = 0L;
    private volatile long lastStatsDispatchTime = 0L;

    private final Runnable uiFlushRunnable = new Runnable() {
        @Override
        public void run() {
            // 先清除调度标记再取出最新帧，确保并发写入的新帧绝不会丢失
            uiFlushScheduled.set(false);
            long now = SystemClock.elapsedRealtime();
            lastUiDispatchTime = now;

            AlgorithmResultData latest = latestAlgorithmResult.getAndSet(null);
            if (latest == null) {
                return;
            }

            OnSoundLocatorEventListener evListener = eventListener;
            OnDataReceivedListener legListener = legacyDataListener;

            SoundLocatorData legacyData = null;
            if (legListener != null) {
                legacyData = new SoundLocatorData(latest.azimuth, latest.elevation, latest.rawBytes);
            }

            if (evListener != null) {
                evListener.onAlgorithmResult(latest);
                if (rawLogEnabled) {
                    String logMsg = (legacyData != null)
                            ? legacyData.toString()
                            : new SoundLocatorData(latest.azimuth, latest.elevation, latest.rawBytes).toString();
                    evListener.onRawLog(logMsg);
                }
            }

            if (legListener != null && legacyData != null) {
                legListener.onData(legacyData);
            }

            if (now - lastStatsDispatchTime >= STATS_UPDATE_INTERVAL_MS) {
                lastStatsDispatchTime = now;
                long tf = totalFrames;
                long vf = validFrames;
                long ef = errorFrames;
                int currentFps = fps;
                if (evListener != null) {
                    evListener.onStatsUpdate(tf, vf, ef, currentFps);
                }
                if (legListener != null) {
                    legListener.onStatsUpdate(tf, vf, ef, currentFps);
                }
            }
        }
    };

    private final BroadcastReceiver usbReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (ACTION_USB_PERMISSION.equals(action)) {
                UsbDevice device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) {
                    if (device != null) {
                        Log.d(TAG, "USB 权限授予成功: " + device.getDeviceName());
                        usbOpsExecutor.execute(() -> connectDeviceInternal(device));
                    } else {
                        connecting = false;
                    }
                } else {
                    connecting = false;
                    Log.w(TAG, "USB 权限被用户拒绝");
                    notifyError("USB 权限被拒绝，无法打开设备");
                }
            } else if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(action)) {
                UsbDevice device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                if (isTargetDevice(device)) {
                    Log.d(TAG, "检测到声源定位模块插入: " + device.getDeviceName());
                    OnConnectionListener listener = connectionListener;
                    if (listener != null) {
                        listener.onDeviceAttached(device);
                    }
                    findAndConnect();
                }
            } else if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(action)) {
                UsbDevice device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                UsbDevice current = targetDevice;
                if (device != null && current != null && device.getDeviceId() == current.getDeviceId()) {
                    Log.d(TAG, "声源定位模块已拔出");
                    disconnect();
                    OnConnectionListener listener = connectionListener;
                    if (listener != null) {
                        listener.onDeviceDetached();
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

    public void setRawLogEnabled(boolean enabled) {
        this.rawLogEnabled = enabled;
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
        ReadThread rt = readThread;
        return rt != null && rt.isRunning() && usbConnection != null;
    }

    public UsbDevice getConnectedDevice() {
        return targetDevice;
    }

    public void findAndConnect() {
        if (isConnected() || connecting) {
            Log.d(TAG, "设备已连接或正在连接，无需重复触发");
            return;
        }
        connecting = true;
        notifyConnecting("正在扫描 USB 设备...");
        usbOpsExecutor.execute(this::findAndConnectInternal);
    }

    private void findAndConnectInternal() {
        if (isConnected()) {
            connecting = false;
            return;
        }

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
            connecting = false;
            notifyError("未找到声源定位模块 (VID:0x1D6B, PID:0x0104)");
            return;
        }

        targetDevice = matched;
        if (!usbManager.hasPermission(matched)) {
            notifyConnecting("请求 USB 访问权限...");
            Intent permIntent = new Intent(ACTION_USB_PERMISSION);
            permIntent.setPackage(context.getPackageName());
            int flags = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                    ? PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_UPDATE_CURRENT
                    : PendingIntent.FLAG_UPDATE_CURRENT;
            PendingIntent permissionIntent = PendingIntent.getBroadcast(context, 0, permIntent, flags);
            usbManager.requestPermission(matched, permissionIntent);
        } else {
            connectDeviceInternal(matched);
        }
    }

    private void connectDeviceInternal(UsbDevice device) {
        notifyConnecting("正在打开 USB 设备并建立通信...");

        stopReadThreadAndWait();
        closeUsbResources();

        UsbDeviceConnection conn = usbManager.openDevice(device);
        if (conn == null) {
            connecting = false;
            notifyError("无法打开 USB 设备 (openDevice 失败，请检查 SELinux/权限)");
            return;
        }

        UsbEndpoint epIn = null;
        UsbEndpoint epOut = null;
        UsbInterface dataIntf = null;
        UsbInterface ctrlIntf = null;

        int interfaceCount = device.getInterfaceCount();
        for (int i = 0; i < interfaceCount; i++) {
            UsbInterface intf = device.getInterface(i);
            if (intf.getInterfaceClass() == UsbConstants.USB_CLASS_COMM) {
                ctrlIntf = intf;
            } else if (intf.getInterfaceClass() == UsbConstants.USB_CLASS_CDC_DATA) {
                dataIntf = intf;
            }

            for (int e = 0; e < intf.getEndpointCount(); e++) {
                UsbEndpoint ep = intf.getEndpoint(e);
                if (ep.getType() == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                    if (ep.getDirection() == UsbConstants.USB_DIR_IN) {
                        epIn = ep;
                        if (dataIntf == null) dataIntf = intf;
                    } else if (ep.getDirection() == UsbConstants.USB_DIR_OUT) {
                        epOut = ep;
                    }
                }
            }
        }

        if (dataIntf == null || epIn == null) {
            try {
                conn.close();
            } catch (Exception ignored) {}
            connecting = false;
            notifyError("未找到 CDC Bulk IN 数据接收端点");
            return;
        }

        // 核心步骤：claimInterface(..., true)，force=true 断开内核 cdc_acm 驱动
        boolean claimSuccess = conn.claimInterface(dataIntf, true);
        if (!claimSuccess) {
            try {
                conn.close();
            } catch (Exception ignored) {}
            connecting = false;
            notifyError("抢占 USB 数据接口 (claimInterface) 失败");
            return;
        }

        if (ctrlIntf != null) {
            conn.claimInterface(ctrlIntf, true);
            // 发送 CDC ACM 标准控制指令配置波特率并拉高 DTR/RTS
            try {
                // SET_LINE_CODING (115200 8N1)
                byte[] lineCoding = new byte[] {
                        (byte) 0x00, (byte) 0xC2, (byte) 0x01, (byte) 0x00, // 115200
                        0x00, // 1 Stop bit
                        0x00, // None Parity
                        0x08  // 8 Data bits
                };
                conn.controlTransfer(0x21, 0x20, 0, ctrlIntf.getId(), lineCoding, lineCoding.length, 500);
                // SET_CONTROL_LINE_STATE: DTR=1, RTS=1
                conn.controlTransfer(0x21, 0x22, 0x03, ctrlIntf.getId(), null, 0, 500);
            } catch (Exception e) {
                Log.w(TAG, "CDC ACM 串口控制参数下发异常 (不影响读取): " + e.getMessage());
            }
        }

        targetDevice = device;
        usbConnection = conn;
        dataInterface = dataIntf;
        controlInterface = ctrlIntf;
        endpointIn = epIn;
        endpointOut = epOut;
        lastAlgorithmResultTime = 0L;
        timedOutToIdle = false;
        latestAlgorithmResult.set(null);

        // 启动后台读取线程
        ReadThread thread = new ReadThread(conn, epIn, shouldCopyRawBytes());
        readThread = thread;
        connecting = false;
        thread.start();

        Log.i(TAG, "声源定位模块已成功连接并启动接收线程 (maxPacketSize=" + epIn.getMaxPacketSize() + ")");
        OnConnectionListener listener = connectionListener;
        if (listener != null) {
            mainHandler.post(() -> listener.onConnected(device));
        }
    }

    public void disconnect() {
        connecting = false;
        ReadThread rt = readThread;
        if (rt != null) {
            rt.stopReading();
        }
        usbOpsExecutor.execute(this::disconnectInternal);
    }

    private void disconnectInternal() {
        connecting = false;
        stopReadThreadAndWait();
        closeUsbResources();

        targetDevice = null;
        lastAlgorithmResultTime = 0L;
        timedOutToIdle = false;
        latestAlgorithmResult.set(null);
        mainHandler.removeCallbacks(uiFlushRunnable);
        uiFlushScheduled.set(false);

        OnConnectionListener listener = connectionListener;
        if (listener != null) {
            mainHandler.post(listener::onDisconnected);
        }
    }

    private void stopReadThreadAndWait() {
        ReadThread rt = readThread;
        readThread = null;
        if (rt != null) {
            rt.stopReading();
            if (Thread.currentThread() != rt) {
                try {
                    rt.join(200);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    private void closeUsbResources() {
        UsbDeviceConnection conn = usbConnection;
        usbConnection = null;
        endpointIn = null;
        endpointOut = null;
        UsbInterface dataIntf = dataInterface;
        UsbInterface ctrlIntf = controlInterface;
        dataInterface = null;
        controlInterface = null;

        if (conn != null) {
            try {
                if (dataIntf != null) {
                    conn.releaseInterface(dataIntf);
                }
                if (ctrlIntf != null) {
                    conn.releaseInterface(ctrlIntf);
                }
                conn.close();
            } catch (Exception e) {
                Log.w(TAG, "关闭 USB 连接出现异常: " + e.getMessage());
            }
        }
    }

    private boolean shouldCopyRawBytes() {
        return rawLogEnabled || legacyDataListener != null;
    }

    private void scheduleUiFlush() {
        if (uiFlushScheduled.compareAndSet(false, true)) {
            long now = SystemClock.elapsedRealtime();
            long elapsed = now - lastUiDispatchTime;
            long delay = UI_UPDATE_INTERVAL_MS - elapsed;
            if (delay <= 0L) {
                mainHandler.post(uiFlushRunnable);
            } else {
                mainHandler.postDelayed(uiFlushRunnable, delay);
            }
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
        OnConnectionListener listener = connectionListener;
        if (listener != null) {
            mainHandler.post(() -> listener.onConnecting(msg));
        }
    }

    private void notifyError(String error) {
        OnConnectionListener listener = connectionListener;
        if (listener != null) {
            mainHandler.post(() -> listener.onError(error));
        }
    }

    /**
     * 后台 USB Bulk IN 数据读取与解包线程
     */
    private class ReadThread extends Thread implements UsbProtocolParser.ProtocolCallback {
        private volatile boolean running = true;
        private final UsbDeviceConnection conn;
        private final UsbEndpoint epIn;
        private final byte[] readBuffer;
        private final int readSize;
        private final UsbProtocolParser protocolParser;

        private long lastChecksumLogTime = 0L;
        private int suppressedChecksumLogs = 0;
        private long lastUnknownTypeLogTime = 0L;
        private int suppressedUnknownTypeLogs = 0;

        public ReadThread(UsbDeviceConnection conn, UsbEndpoint epIn, boolean copyRawBytes) {
            super("SoundLocator-UsbRead");
            this.conn = conn;
            this.epIn = epIn;
            int maxPacket = epIn.getMaxPacketSize();
            this.readSize = (maxPacket > 0) ? maxPacket : 64;
            this.readBuffer = new byte[this.readSize];
            this.protocolParser = new UsbProtocolParser(this, copyRawBytes);
        }

        public boolean isRunning() {
            return running && isAlive();
        }

        public void stopReading() {
            running = false;
            interrupt();
        }

        @Override
        public void run() {
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY);
            } catch (Throwable ignored) {}

            Log.d(TAG, "USB 读取线程已启动 (readSize=" + readSize + ")");
            lastFpsCalcTime = SystemClock.elapsedRealtime();
            framesInSecond = 0;
            int consecutiveFastErrors = 0;

            while (running) {
                long t0 = SystemClock.elapsedRealtime();
                int bytesRead = conn.bulkTransfer(epIn, readBuffer, readSize, READ_TIMEOUT_MS);
                if (bytesRead > 0) {
                    consecutiveFastErrors = 0;
                    protocolParser.feedData(readBuffer, 0, bytesRead);
                } else if (bytesRead < 0) {
                    if (!running) break;
                    long elapsed = SystemClock.elapsedRealtime() - t0;
                    if (elapsed < FAST_ERROR_ELAPSED_MS) {
                        consecutiveFastErrors++;
                        if (consecutiveFastErrors >= MAX_CONSECUTIVE_FAST_ERRORS) {
                            Log.w(TAG, "USB 连续快速读取失败，判定链路异常");
                            running = false;
                            notifyError("USB 通信中断，请检查连接");
                            disconnect();
                            break;
                        }
                        SystemClock.sleep(10);
                    } else {
                        consecutiveFastErrors = 0;
                    }
                }

                // 超时判定: 若超过 200ms 未收到 Type 0x02 算法结果，切回待机/未检测状态
                long now = SystemClock.elapsedRealtime();
                long lastTime = lastAlgorithmResultTime;
                if (lastTime > 0L && !timedOutToIdle && (now - lastTime) > TIMEOUT_THRESHOLD_MS) {
                    timedOutToIdle = true;
                    latestAlgorithmResult.set(new AlgorithmResultData(-999.0f, -999.0f, null));
                    scheduleUiFlush();
                }
            }
            Log.d(TAG, "USB 读取线程退出");
        }

        @Override
        public void onBootStatus(BootStatusData data) {
            countFrame(true);
            final String logMsg = rawLogEnabled ? String.format(Locale.getDefault(),
                    "[%s] 开机状态 (0x01) | 自检:%s, 麦克风:%d个, 诊断:%s, 温度:%s, 湿度:%s | 原始帧: %s",
                    SoundLocatorData.formatTime(data.timestamp),
                    data.isOk ? "通过" : "异常",
                    data.micsCount,
                    data.isDiagPass ? "正常" : "告警",
                    data.isTempValid() ? String.format(Locale.getDefault(), "%.1f℃", data.temperature) : "无效",
                    data.isHumValid() ? String.format(Locale.getDefault(), "%.1f%%", data.humidity) : "无效",
                    SoundLocatorData.bytesToHex(data.rawBytes)) : null;

            final long tf = totalFrames;
            final long vf = validFrames;
            final long ef = errorFrames;
            final int currentFps = fps;

            mainHandler.post(() -> {
                OnSoundLocatorEventListener listener = eventListener;
                if (listener != null) {
                    listener.onBootStatus(data);
                    if (logMsg != null) {
                        listener.onRawLog(logMsg);
                    }
                    listener.onStatsUpdate(tf, vf, ef, currentFps);
                }
            });
        }

        @Override
        public void onAlgorithmResult(AlgorithmResultData data) {
            lastAlgorithmResultTime = SystemClock.elapsedRealtime();
            timedOutToIdle = false;
            countFrame(data.isValid);

            latestAlgorithmResult.set(data);
            scheduleUiFlush();
        }

        @Override
        public void onEnvironmentInfo(EnvironmentData data) {
            countFrame(true);
            final String logMsg = rawLogEnabled ? String.format(Locale.getDefault(),
                    "[%s] 环境信息 (0x03) | 温度:%s, 湿度:%s, 气压:%s | 原始帧: %s",
                    SoundLocatorData.formatTime(data.timestamp),
                    data.isTempValid() ? String.format(Locale.getDefault(), "%.1f℃", data.temperature) : "无效",
                    data.isHumValid() ? String.format(Locale.getDefault(), "%.1f%%", data.humidity) : "无效",
                    data.isPressureValid() ? String.format(Locale.getDefault(), "%.1f hPa", data.pressure / 100.0f) : "无效",
                    SoundLocatorData.bytesToHex(data.rawBytes)) : null;

            final long tf = totalFrames;
            final long vf = validFrames;
            final long ef = errorFrames;
            final int currentFps = fps;

            mainHandler.post(() -> {
                OnSoundLocatorEventListener listener = eventListener;
                if (listener != null) {
                    listener.onEnvironmentInfo(data);
                    if (logMsg != null) {
                        listener.onRawLog(logMsg);
                    }
                    listener.onStatsUpdate(tf, vf, ef, currentFps);
                }
            });
        }

        @Override
        public void onChecksumError(int expected, int actual, byte[] raw) {
            errorFrames++;
            long now = SystemClock.elapsedRealtime();
            if (now - lastChecksumLogTime >= ERROR_LOG_INTERVAL_MS) {
                int suppressed = suppressedChecksumLogs;
                suppressedChecksumLogs = 0;
                lastChecksumLogTime = now;
                String hex = raw != null ? SoundLocatorData.bytesToHex(raw) : "(skipped)";
                if (suppressed > 0) {
                    Log.w(TAG, String.format(Locale.US,
                            "校验和错误: 计算值=0x%02X, 接收值=0x%02X, 帧: %s (另省略 %d 条)",
                            expected, actual, hex, suppressed));
                } else {
                    Log.w(TAG, String.format(Locale.US,
                            "校验和错误: 计算值=0x%02X, 接收值=0x%02X, 帧: %s",
                            expected, actual, hex));
                }
            } else {
                suppressedChecksumLogs++;
            }
        }

        @Override
        public void onUnknownType(int type, byte[] raw) {
            long now = SystemClock.elapsedRealtime();
            if (now - lastUnknownTypeLogTime >= ERROR_LOG_INTERVAL_MS) {
                int suppressed = suppressedUnknownTypeLogs;
                suppressedUnknownTypeLogs = 0;
                lastUnknownTypeLogTime = now;
                if (suppressed > 0) {
                    Log.d(TAG, String.format(Locale.US,
                            "收到未知 Type: 0x%02X (忽略并跳过, 另省略 %d 条)", type, suppressed));
                } else {
                    Log.d(TAG, String.format(Locale.US,
                            "收到未知 Type: 0x%02X (忽略并跳过)", type));
                }
            } else {
                suppressedUnknownTypeLogs++;
            }
        }

        private void countFrame(boolean isValid) {
            totalFrames++;
            if (isValid) {
                validFrames++;
            }
            framesInSecond++;

            long now = SystemClock.elapsedRealtime();
            long delta = now - lastFpsCalcTime;
            if (delta >= 1000L) {
                fps = (int) (framesInSecond * 1000.0f / delta);
                framesInSecond = 0;
                lastFpsCalcTime = now;
            }
        }
    }
}
