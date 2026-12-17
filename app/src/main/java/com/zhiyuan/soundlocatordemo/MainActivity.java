package com.zhiyuan.soundlocatordemo;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.hardware.usb.UsbDevice;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import com.zhiyuan.soundlocatordemo.model.AlgorithmResultData;
import com.zhiyuan.soundlocatordemo.model.BootStatusData;
import com.zhiyuan.soundlocatordemo.model.EnvironmentData;

import java.util.Locale;

public class MainActivity extends Activity implements
        SoundLocatorManager.OnConnectionListener,
        SoundLocatorManager.OnSoundLocatorEventListener {

    private static final int COLOR_DETECTED_GREEN = 0xFF1FA81F;
    private static final int COLOR_IDLE_GRAY = 0xFF9AA8AD;
    private static final int COLOR_IDLE_TEXT = 0xFF6B7B80;
    private static final int COLOR_USB_CONNECTED = 0xFF1FA81F;
    private static final int COLOR_USB_CONNECTING = 0xFFE89B2D;
    private static final int COLOR_USB_ERROR = 0xFFD9383A;

    private SoundLocatorManager locatorManager;

    // 顶部 USB 连接控件
    private View viewUsbIndicator;
    private TextView tvUsbStatus;
    private Button btnConnect;

    // 左侧声源状态控件
    private View viewSoundDot;
    private TextView tvSoundState;
    private TextView tvAzimuthValue;
    private TextView tvElevationValue;

    // 右侧方位角与俯仰角视图
    private SoundRadarView radarView;
    private ElevationSideView elevationView;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        initViews();
        initManager();
        updateDisconnectedUI();
    }

    private void initViews() {
        viewUsbIndicator = findViewById(R.id.view_usb_indicator);
        tvUsbStatus = findViewById(R.id.tv_usb_status);
        btnConnect = findViewById(R.id.btn_connect);

        viewSoundDot = findViewById(R.id.view_sound_dot);
        tvSoundState = findViewById(R.id.tv_sound_state);
        tvAzimuthValue = findViewById(R.id.tv_azimuth_value);
        tvElevationValue = findViewById(R.id.tv_elevation_value);

        radarView = findViewById(R.id.radar_view);
        elevationView = findViewById(R.id.elevation_view);

        btnConnect.setOnClickListener(v -> {
            if (locatorManager.isConnected()) {
                locatorManager.disconnect();
                updateDisconnectedUI();
            } else {
                locatorManager.findAndConnect();
            }
        });
    }

    private void initManager() {
        locatorManager = new SoundLocatorManager(this);
        locatorManager.setConnectionListener(this);
        locatorManager.setEventListener(this);
    }

    private void setDotColor(View dotView, int color) {
        if (dotView.getBackground() instanceof GradientDrawable) {
            ((GradientDrawable) dotView.getBackground().mutate()).setColor(color);
        } else {
            dotView.setBackgroundColor(color);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        locatorManager.register();
        locatorManager.findAndConnect();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        locatorManager.unregister();
    }

    // --- OnConnectionListener 回调 ---

    @Override
    public void onDeviceAttached(UsbDevice device) {
        Toast.makeText(this, "检测到声源定位模块插入", Toast.LENGTH_SHORT).show();
    }

    @Override
    public void onDeviceDetached() {
        Toast.makeText(this, "声源定位模块已断开", Toast.LENGTH_SHORT).show();
        updateDisconnectedUI();
    }

    @Override
    public void onConnecting(String message) {
        setDotColor(viewUsbIndicator, COLOR_USB_CONNECTING);
        tvUsbStatus.setText(message);
        tvUsbStatus.setTextColor(Color.parseColor("#8A5A10"));
        btnConnect.setText("连接中...");
    }

    @Override
    public void onConnected(UsbDevice device) {
        setDotColor(viewUsbIndicator, COLOR_USB_CONNECTED);
        String name = device.getProductName() != null ? device.getProductName() : "RK3506-SSL";
        tvUsbStatus.setText("已连接: " + name);
        tvUsbStatus.setTextColor(COLOR_USB_CONNECTED);
        btnConnect.setText("断开连接");
    }

    @Override
    public void onDisconnected() {
        updateDisconnectedUI();
    }

    @Override
    public void onError(String errorMsg) {
        setDotColor(viewUsbIndicator, COLOR_USB_ERROR);
        tvUsbStatus.setText(errorMsg);
        tvUsbStatus.setTextColor(COLOR_USB_ERROR);
        btnConnect.setText("重新连接");
    }

    private void updateDisconnectedUI() {
        setDotColor(viewUsbIndicator, COLOR_USB_ERROR);
        tvUsbStatus.setText("未连接设备");
        tvUsbStatus.setTextColor(Color.parseColor("#55666D"));
        btnConnect.setText("连接设备");

        updateSoundIdleUI();
    }

    private void updateSoundIdleUI() {
        radarView.setSoundLocation(0f, false);
        elevationView.setElevation(0f, false);

        setDotColor(viewSoundDot, COLOR_IDLE_GRAY);
        tvSoundState.setText("未检测");
        tvSoundState.setTextColor(COLOR_IDLE_TEXT);
        tvAzimuthValue.setText("方位: --");
        tvElevationValue.setText("俯仰: --");
    }

    // --- OnSoundLocatorEventListener 回调 ---

    @Override
    public void onBootStatus(BootStatusData data) {
        // 界面精简为与参考设计一致，仅展示声源状态与方位/俯仰图
    }

    @Override
    public void onAlgorithmResult(AlgorithmResultData data) {
        radarView.setSoundLocation(data.azimuth, data.isValid);
        elevationView.setElevation(data.elevation, data.isValid);

        if (data.isValid) {
            setDotColor(viewSoundDot, COLOR_DETECTED_GREEN);
            tvSoundState.setText("已检测");
            tvSoundState.setTextColor(COLOR_DETECTED_GREEN);
            tvAzimuthValue.setText(String.format(Locale.getDefault(), "方位: %.1f°", data.azimuth));
            tvElevationValue.setText(String.format(Locale.getDefault(), "俯仰: %.1f°", data.elevation));
        } else {
            updateSoundIdleUI();
        }
    }

    @Override
    public void onEnvironmentInfo(EnvironmentData data) {
        // 参考图红框内环境参数不展示
    }

    @Override
    public void onRawLog(String message) {
        // 参考设计不含原始日志区
    }

    @Override
    public void onStatsUpdate(long totalFrames, long validFrames, long errorFrames, int fps) {
        // 参考设计不含统计栏
    }
}
