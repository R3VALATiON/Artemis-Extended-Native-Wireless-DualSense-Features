package com.limelight.remoteplay;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.input.InputManager;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.os.CombinedVibration;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.limelight.LimeLog;
import com.limelight.R;
import com.limelight.dualsense.DirectDualSenseBt;
import com.limelight.dualsense.DualSenseBridge;
import com.limelight.dualsense.usb.DualSenseWiredOutput;
import com.limelight.psn.PsnTokenProvider;
import com.limelight.preferences.PreferenceConfiguration;

/**
 * Fullscreen PlayStation Remote Play streaming activity powered by libchiaki.
 * Supports:
 * <ul>
 *   <li>Direct PSN Internet connections with automatic PIN-less PSN registration (holepunch + RUDP).</li>
 *   <li>Local IP connections using saved credentials, OR automatic PIN-less PSN auto-registration
 *       first followed by switching straight to Local IP.</li>
 *   <li>Hardware AMediaCodec video decoding + low-latency AAudio PCM playback.</li>
 *   <li>Full Android gamepad/DualSense input forwarding (buttons, triggers, sticks, PS Home).</li>
 * </ul>
 */
public class RemotePlayStreamActivity extends AppCompatActivity
        implements SurfaceHolder.Callback, ChiakiNative.SessionCallback,
        InputManager.InputDeviceListener, RemotePlayVirtualControllerView.Listener {

    private static final String TAG = "RemotePlayStream";
    private static final String STREAM_PREFS = "artemis_remoteplay_stream_prefs";
    private static final String KEY_ASPECT_MODE = "aspect_mode";
    private static final int ASPECT_FIT = 0;     // Original 16:9 aspect ratio (pillarbox/letterbox)
    private static final int ASPECT_ZOOM = 1;    // Center-crop fill preserving aspect ratio
    private static final int ASPECT_STRETCH = 2; // Stretch to fill entire screen

    public static final String EXTRA_MODE = "rp_mode";
    public static final String MODE_PSN = "psn";
    public static final String MODE_LOCAL = "local";

    public static final String EXTRA_CONSOLE_NAME = "rp_console_name";
    public static final String EXTRA_IS_PS5 = "rp_is_ps5";
    public static final String EXTRA_HOST_IP = "rp_host_ip";
    public static final String EXTRA_CONSOLE_DUID = "rp_console_duid";
    public static final String EXTRA_REGIST_KEY_HEX = "rp_regist_key_hex";
    public static final String EXTRA_RP_KEY_B64 = "rp_rp_key_b64";
    public static final String EXTRA_WIDTH = "rp_width";
    public static final String EXTRA_HEIGHT = "rp_height";
    public static final String EXTRA_FPS = "rp_fps";
    public static final String EXTRA_BITRATE_KBPS = "rp_bitrate_kbps";
    public static final String EXTRA_CODEC = "rp_codec";

    private final Handler main = new Handler(Looper.getMainLooper());
    private PsnTokenProvider tokenProvider;
    private RegisteredConsoleStore consoleStore;

    private String mode = MODE_PSN;
    private String consoleName = "PlayStation";
    private boolean isPs5 = true;
    @Nullable private String hostIp;
    @Nullable private String consoleDuid;
    @Nullable private String registKeyHex;
    @Nullable private String rpKeyBase64;
    private int streamWidth = 1920;
    private int streamHeight = 1080;
    private int streamFps = 60;
    private int streamBitrateKbps = 15000;
    private int streamCodec = ChiakiNative.CODEC_H265;

    private volatile long sessionHandle = 0L;
    private final Object nativeHandleLock = new Object();
    private volatile boolean surfaceReady = false;
    private volatile boolean stopping = false;
    private volatile String lastNativeStatus = null;
    private volatile boolean statusOverlayVisible = true;
    private boolean localAutoRegistStage = false;
    private boolean hudVisible = false;
    private int aspectMode = ASPECT_FIT;
    private boolean streamConnected = false;
    @Nullable private Surface lastBoundSurface = null;
    @Nullable private Boolean virtualControlsManualOverride = null; // null = auto (on when no hardware controller)
    @Nullable private InputManager inputManager;
    private int activeGamepadDeviceId = -1;
    private static volatile Boolean sHasHardwareHevc = null;

    // Live hardware controller state
    private int controllerButtons = 0;
    private int controllerL2 = 0;
    private int controllerR2 = 0;
    private int controllerLeftX = 0;
    private int controllerLeftY = 0;
    private int controllerRightX = 0;
    private int controllerRightY = 0;

    // Live virtual on-screen controller state (merged with hardware state)
    private int virtualButtons = 0;
    private int virtualL2 = 0;
    private int virtualR2 = 0;
    private int virtualLeftX = 0;
    private int virtualLeftY = 0;
    private int virtualRightX = 0;
    private int virtualRightY = 0;

    // Last state pushed over JNI to avoid duplicate transitions & mutex contention
    private int lastSentButtons = -1;
    private int lastSentL2 = -1;
    private int lastSentR2 = -1;
    private int lastSentLX = 0;
    private int lastSentLY = 0;
    private int lastSentRX = 0;
    private int lastSentRY = 0;

    // Views
    private FrameLayout rootLayout;
    private SurfaceView surfaceView;
    private RemotePlayVirtualControllerView virtualControllerView;
    private LinearLayout statusOverlay;
    private ProgressBar statusSpinner;
    private TextView statusHeadline;
    private TextView statusDetail;
    private LinearLayout hudBar;
    private TextView hudTitle;
    private MaterialButton aspectButton;
    private MaterialButton touchControlsButton;
    private Vibrator vibrator;

    public static Intent buildPsnIntent(@NonNull Context context,
                                        @NonNull String consoleName,
                                        boolean isPs5,
                                        @NonNull String consoleDuid,
                                        @Nullable String registKeyHex,
                                        @Nullable String rpKeyBase64) {
        Intent intent = new Intent(context, RemotePlayStreamActivity.class);
        intent.putExtra(EXTRA_MODE, MODE_PSN);
        intent.putExtra(EXTRA_CONSOLE_NAME, consoleName);
        intent.putExtra(EXTRA_IS_PS5, isPs5);
        intent.putExtra(EXTRA_CONSOLE_DUID, consoleDuid);
        intent.putExtra(EXTRA_REGIST_KEY_HEX, registKeyHex);
        intent.putExtra(EXTRA_RP_KEY_B64, rpKeyBase64);
        return intent;
    }

    public static Intent buildLocalIntent(@NonNull Context context,
                                          @NonNull String consoleName,
                                          boolean isPs5,
                                          @NonNull String hostIp,
                                          @Nullable String consoleDuid,
                                          @Nullable String registKeyHex,
                                          @Nullable String rpKeyBase64) {
        Intent intent = new Intent(context, RemotePlayStreamActivity.class);
        intent.putExtra(EXTRA_MODE, MODE_LOCAL);
        intent.putExtra(EXTRA_CONSOLE_NAME, consoleName);
        intent.putExtra(EXTRA_IS_PS5, isPs5);
        intent.putExtra(EXTRA_HOST_IP, hostIp);
        intent.putExtra(EXTRA_CONSOLE_DUID, consoleDuid);
        intent.putExtra(EXTRA_REGIST_KEY_HEX, registKeyHex);
        intent.putExtra(EXTRA_RP_KEY_B64, rpKeyBase64);
        return intent;
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm != null && pm.isSustainedPerformanceModeSupported()) {
                getWindow().setSustainedPerformanceMode(true);
            }
        }
        try {
            DualSenseWiredOutput.initialize(getApplicationContext());
        } catch (Throwable ignored) {
        }

        tokenProvider = new PsnTokenProvider(this);
        consoleStore = new RegisteredConsoleStore(this);
        vibrator = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
        inputManager = (InputManager) getSystemService(Context.INPUT_SERVICE);
        SharedPreferences streamPrefs = getSharedPreferences(STREAM_PREFS, MODE_PRIVATE);
        aspectMode = streamPrefs.getInt(KEY_ASPECT_MODE, ASPECT_FIT);

        Intent intent = getIntent();
        mode = intent.getStringExtra(EXTRA_MODE);
        if (TextUtils.isEmpty(mode)) mode = MODE_PSN;
        consoleName = intent.getStringExtra(EXTRA_CONSOLE_NAME);
        if (TextUtils.isEmpty(consoleName)) consoleName = "PlayStation";
        isPs5 = intent.getBooleanExtra(EXTRA_IS_PS5, true);
        hostIp = intent.getStringExtra(EXTRA_HOST_IP);
        consoleDuid = intent.getStringExtra(EXTRA_CONSOLE_DUID);
        registKeyHex = intent.getStringExtra(EXTRA_REGIST_KEY_HEX);
        rpKeyBase64 = intent.getStringExtra(EXTRA_RP_KEY_B64);
        streamWidth = intent.getIntExtra(EXTRA_WIDTH, 1920);
        streamHeight = intent.getIntExtra(EXTRA_HEIGHT, 1080);
        streamFps = intent.getIntExtra(EXTRA_FPS, 60);
        streamBitrateKbps = intent.getIntExtra(EXTRA_BITRATE_KBPS, 15000);
        // The codec setting only applies to PS5 Remote Play; PS4 sessions always use H.264.
        int defaultCodec = isPs5
                ? Ps5VideoCodec.resolve(PreferenceConfiguration.getPs5VideoCodecValue(this),
                        hasHardwareHevcDecoder())
                : ChiakiNative.CODEC_H264;
        streamCodec = intent.getIntExtra(EXTRA_CODEC, defaultCodec);

        // Try loading any cached credentials by DUID or IP if caller didn't pass them
        if (TextUtils.isEmpty(registKeyHex) || TextUtils.isEmpty(rpKeyBase64)) {
            RegisteredConsoleStore.RegisteredConsole saved = null;
            if (!TextUtils.isEmpty(consoleDuid)) {
                saved = consoleStore.findByDuid(consoleDuid);
            }
            if (saved == null && !TextUtils.isEmpty(hostIp)) {
                saved = consoleStore.findByAddress(hostIp);
            }
            if (saved == null && !TextUtils.isEmpty(consoleName)) {
                saved = consoleStore.findByNickname(consoleName);
            }
            if (saved != null && !TextUtils.isEmpty(saved.registKeyHex) && !TextUtils.isEmpty(saved.rpKeyBase64)) {
                registKeyHex = saved.registKeyHex;
                rpKeyBase64 = saved.rpKeyBase64;
                if (TextUtils.isEmpty(hostIp) && !TextUtils.isEmpty(saved.hostAddress)) {
                    hostIp = saved.hostAddress;
                }
            }
        }

        setContentView(buildLayout());
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                confirmDisconnect();
            }
        });
        enterImmersiveMode();
        if (inputManager != null) {
            inputManager.registerInputDeviceListener(this, main);
        }
        updateVirtualControllerVisibility();

        if (!ChiakiNative.isLoaded()) {
            showFatalError("Native Remote Play engine (libchiaki-jni.so) could not be loaded.");
            return;
        }

        beginConnectionFlow();
    }

    private View buildLayout() {
        FrameLayout root = new FrameLayout(this);
        rootLayout = root;
        root.setBackgroundColor(0xFF000000);

        surfaceView = new SurfaceView(this);
        surfaceView.getHolder().addCallback(this);
        surfaceView.setOnClickListener(v -> toggleHud());
        FrameLayout.LayoutParams surfaceLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT);
        surfaceLp.gravity = Gravity.CENTER;
        root.addView(surfaceView, surfaceLp);
        root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if ((r - l) != (or - ol) || (b - t) != (ob - ot)) {
                applyVideoAspectLayout();
            }
        });

        // Virtual on-screen PlayStation controller overlay (auto-enabled when no controller is connected)
        virtualControllerView = new RemotePlayVirtualControllerView(this);
        virtualControllerView.setListener(this);
        virtualControllerView.setVisibility(View.GONE);
        root.addView(virtualControllerView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        // Request unbuffered input dispatch on Android 11+ (API 30+) to eliminate up to 1 frame (16 ms)
        // of Choreographer VSync batching on touch and gamepad joystick/button events.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            int unbufferedMask = InputDevice.SOURCE_CLASS_BUTTON
                    | InputDevice.SOURCE_CLASS_JOYSTICK
                    | InputDevice.SOURCE_CLASS_POINTER
                    | InputDevice.SOURCE_CLASS_POSITION
                    | InputDevice.SOURCE_CLASS_TRACKBALL;
            root.requestUnbufferedDispatch(unbufferedMask);
            virtualControllerView.requestUnbufferedDispatch(unbufferedMask);
        }

        // Top floating HUD bar (toggled on tap)
        hudBar = new LinearLayout(this);
        hudBar.setOrientation(LinearLayout.HORIZONTAL);
        hudBar.setGravity(Gravity.CENTER_VERTICAL);
        hudBar.setBackgroundColor(0xCC121318);
        hudBar.setPadding(dp(16), dp(12), dp(16), dp(12));
        hudBar.setVisibility(View.GONE);

        hudTitle = new TextView(this);
        hudTitle.setText(consoleName + " Â· " + (MODE_LOCAL.equals(mode) ? "Local IP" : "PSN"));
        hudTitle.setTextColor(0xFFFFFFFF);
        hudTitle.setTextSize(15);
        hudTitle.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        hudBar.addView(hudTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        aspectButton = makeHudButton(aspectModeLabel(), v -> cycleAspectMode());
        LinearLayout.LayoutParams aspectLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        aspectLp.setMarginEnd(dp(8));
        hudBar.addView(aspectButton, aspectLp);

        touchControlsButton = makeHudButton("Touch: Auto", v -> toggleVirtualControlsOverride());
        LinearLayout.LayoutParams touchLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        touchLp.setMarginEnd(dp(8));
        hudBar.addView(touchControlsButton, touchLp);

        MaterialButton psBtn = makeHudButton("PS Home", v -> {
            synchronized (nativeHandleLock) {
                if (sessionHandle != 0L) ChiakiNative.nativeGoHome(sessionHandle);
            }
        });
        LinearLayout.LayoutParams psLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        psLp.setMarginEnd(dp(8));
        hudBar.addView(psBtn, psLp);

        MaterialButton disconnectBtn = makeHudButton("Disconnect", v -> confirmDisconnect());
        disconnectBtn.setBackgroundTintList(ColorStateList.valueOf(0xFFB3261E));
        hudBar.addView(disconnectBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout.LayoutParams hudLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hudLp.gravity = Gravity.TOP;
        root.addView(hudBar, hudLp);

        // Center connection status overlay
        statusOverlay = new LinearLayout(this);
        statusOverlay.setOrientation(LinearLayout.VERTICAL);
        statusOverlay.setGravity(Gravity.CENTER_HORIZONTAL);
        statusOverlay.setPadding(dp(24), dp(24), dp(24), dp(24));
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(0xE6181A20);
        cardBg.setCornerRadius(dp(20));
        statusOverlay.setBackground(cardBg);

        statusSpinner = new ProgressBar(this);
        statusOverlay.addView(statusSpinner, new LinearLayout.LayoutParams(dp(42), dp(42)));

        statusHeadline = new TextView(this);
        statusHeadline.setText("Connecting to " + consoleName + "â€¦");
        statusHeadline.setTextColor(0xFFFFFFFF);
        statusHeadline.setTextSize(17);
        statusHeadline.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        statusHeadline.setPadding(0, dp(14), 0, dp(6));
        statusHeadline.setGravity(Gravity.CENTER);
        statusOverlay.addView(statusHeadline);

        statusDetail = new TextView(this);
        statusDetail.setText("Preparing Remote Play sessionâ€¦");
        statusDetail.setTextColor(0xFFB8C0CC);
        statusDetail.setTextSize(13);
        statusDetail.setGravity(Gravity.CENTER);
        statusOverlay.addView(statusDetail);

        MaterialButton cancelBtn = makeHudButton("Cancel", v -> confirmDisconnect());
        LinearLayout.LayoutParams cancelLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cancelLp.topMargin = dp(16);
        statusOverlay.addView(cancelBtn, cancelLp);

        FrameLayout.LayoutParams statusLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        statusLp.gravity = Gravity.CENTER;
        statusLp.setMargins(dp(24), dp(24), dp(24), dp(24));
        root.addView(statusOverlay, statusLp);

        return root;
    }

    private String aspectModeLabel() {
        switch (aspectMode) {
            case ASPECT_ZOOM: return "View: Zoom";
            case ASPECT_STRETCH: return "View: Stretch";
            default: return "View: Fit 16:9";
        }
    }

    private void cycleAspectMode() {
        aspectMode = (aspectMode + 1) % 3;
        getSharedPreferences(STREAM_PREFS, MODE_PRIVATE)
                .edit().putInt(KEY_ASPECT_MODE, aspectMode).apply();
        if (aspectButton != null) {
            aspectButton.setText(aspectModeLabel());
        }
        applyVideoAspectLayout();
        Toast.makeText(this, aspectModeLabel(), Toast.LENGTH_SHORT).show();
    }

    private void applyVideoAspectLayout() {
        if (rootLayout == null || surfaceView == null) return;
        int containerW = rootLayout.getWidth();
        int containerH = rootLayout.getHeight();
        if (containerW <= 0 || containerH <= 0) return;

        int targetW;
        int targetH;
        float videoAspect = (streamWidth > 0 && streamHeight > 0)
                ? ((float) streamWidth / (float) streamHeight)
                : (16f / 9f);
        float screenAspect = (float) containerW / (float) containerH;

        if (aspectMode == ASPECT_STRETCH) {
            targetW = containerW;
            targetH = containerH;
        } else if (aspectMode == ASPECT_ZOOM) {
            if (screenAspect > videoAspect) {
                targetW = containerW;
                targetH = Math.round(containerW / videoAspect);
            } else {
                targetH = containerH;
                targetW = Math.round(containerH * videoAspect);
            }
        } else {
            // ASPECT_FIT: preserve original stream aspect ratio with clean black pillarboxes/letterboxes
            if (screenAspect > videoAspect) {
                targetH = containerH;
                targetW = Math.round(containerH * videoAspect);
            } else {
                targetW = containerW;
                targetH = Math.round(containerW / videoAspect);
            }
        }

        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) surfaceView.getLayoutParams();
        if (lp != null && (lp.width != targetW || lp.height != targetH || lp.gravity != Gravity.CENTER)) {
            lp.width = targetW;
            lp.height = targetH;
            lp.gravity = Gravity.CENTER;
            surfaceView.setLayoutParams(lp);
        }
    }

    private boolean hasPhysicalGameController() {
        int[] ids = InputDevice.getDeviceIds();
        if (ids == null) return false;
        for (int id : ids) {
            InputDevice dev = InputDevice.getDevice(id);
            if (dev == null || dev.isVirtual()) continue;
            int sources = dev.getSources();
            boolean isGamepad = (sources & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD;
            boolean isJoystick = (sources & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK;
            if (!isGamepad && !isJoystick) continue;
            // Filter out accelerometers/fingerprint sensors that sometimes advertise joystick axes
            boolean hasGamepadKeys = dev.hasKeys(
                    KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B,
                    KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y)[0];
            if (isGamepad || hasGamepadKeys) {
                return true;
            }
        }
        return false;
    }

    private void toggleVirtualControlsOverride() {
        if (virtualControlsManualOverride == null) {
            // Switch from Auto to explicit opposite of current state
            boolean currentlyVisible = virtualControllerView != null
                    && virtualControllerView.getVisibility() == View.VISIBLE;
            virtualControlsManualOverride = !currentlyVisible;
        } else if (virtualControlsManualOverride) {
            virtualControlsManualOverride = Boolean.FALSE;
        } else {
            virtualControlsManualOverride = null; // back to Auto
        }
        updateVirtualControllerVisibility();
    }

    private void updateVirtualControllerVisibility() {
        boolean hwConnected = hasPhysicalGameController();
        boolean shouldShow = streamConnected && (virtualControlsManualOverride != null
                ? virtualControlsManualOverride
                : !hwConnected);
        if (virtualControllerView != null) {
            if (!shouldShow && virtualControllerView.getVisibility() == View.VISIBLE) {
                virtualControllerView.resetAllInputs();
            }
            virtualControllerView.setVisibility(shouldShow ? View.VISIBLE : View.GONE);
        }
        if (touchControlsButton != null) {
            if (virtualControlsManualOverride == null) {
                touchControlsButton.setText(hwConnected ? "Touch: Auto (Off)" : "Touch: Auto (On)");
            } else {
                touchControlsButton.setText(virtualControlsManualOverride ? "Touch: On" : "Touch: Off");
            }
        }
    }

    @Override
    public void onInputDeviceAdded(int deviceId) {
        updateVirtualControllerVisibility();
    }

    @Override
    public void onInputDeviceRemoved(int deviceId) {
        updateVirtualControllerVisibility();
    }

    @Override
    public void onInputDeviceChanged(int deviceId) {
        updateVirtualControllerVisibility();
    }

    @Override
    public void onVirtualControllerStateChanged(int buttons, int l2, int r2,
                                                int leftX, int leftY, int rightX, int rightY) {
        virtualButtons = buttons;
        virtualL2 = l2;
        virtualR2 = r2;
        virtualLeftX = leftX;
        virtualLeftY = leftY;
        virtualRightX = rightX;
        virtualRightY = rightY;
        pushControllerState();
    }

    @Override
    public void onCenterTapOutsideControls() {
        toggleHud();
    }

    private MaterialButton makeHudButton(String label, View.OnClickListener listener) {
        MaterialButton btn = new MaterialButton(this);
        btn.setText(label);
        btn.setAllCaps(false);
        btn.setTextSize(13);
        btn.setTextColor(0xFFFFFFFF);
        btn.setBackgroundTintList(ColorStateList.valueOf(0xFF2B3140));
        btn.setCornerRadius(dp(999));
        btn.setInsetTop(0);
        btn.setInsetBottom(0);
        btn.setMinHeight(dp(40));
        btn.setOnClickListener(listener);
        return btn;
    }

    private void toggleHud() {
        if (statusOverlay.getVisibility() == View.VISIBLE) return;
        hudVisible = !hudVisible;
        hudBar.setVisibility(hudVisible ? View.VISIBLE : View.GONE);
    }

    private void enterImmersiveMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(lp);
        }
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        WindowInsetsControllerCompat controller = WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        if (controller != null) {
            controller.setSystemBarsBehavior(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            controller.hide(WindowInsetsCompat.Type.systemBars());
        }
    }

    private void beginConnectionFlow() {
        boolean needPsnAuth = MODE_PSN.equals(mode)
                || TextUtils.isEmpty(registKeyHex)
                || TextUtils.isEmpty(rpKeyBase64);

        if (!needPsnAuth) {
            // Local IP with already-saved credentials
            wakeAndStartLocalSession();
            return;
        }

        if (!tokenProvider.isTokenHolepunchReady()) {
            showFatalError("Your current PSN sign-in token was created without a client Device ID (DUID). "
                    + "Please return to PlayStation Network settings, tap Re-sign in to PSN (Passkey Ready), and connect again.");
            return;
        }

        // Refresh or retrieve valid PSN access token first
        updateStatus("Refreshing PlayStation Network sessionâ€¦", "Authorizing with your PSN token (no 8-digit PIN needed)");
        tokenProvider.getValidTokensAsync(new PsnTokenProvider.PsnAuthListener() {
            @Override
            public void onPsnAuthenticated(PsnTokenProvider.PsnTokens tokens) {
                main.post(() -> {
                    if (stopping || isFinishing()) return;
                    if (tokens == null || TextUtils.isEmpty(tokens.accessToken)) {
                        showFatalError("PSN access token is unavailable. Please sign in to PSN again.");
                        return;
                    }
                    String accountIdB64 = tokens.accountIdBase64;
                    if (TextUtils.isEmpty(accountIdB64)) {
                        accountIdB64 = tokenProvider.getCachedAccountIdBase64();
                    }
                    if (TextUtils.isEmpty(consoleDuid)) {
                        showFatalError("Missing console DUID for PSN registration. Select the console from the PSN console list.");
                        return;
                    }
                    String clientDuid = tokenProvider.getOrCreateClientDuid();
                    if (MODE_LOCAL.equals(mode)) {
                        // First auto-register over PSN (no 8-digit PIN), then connect directly over Local IP
                        localAutoRegistStage = true;
                        updateStatus("Registering " + consoleName + " via PSNâ€¦",
                                "Obtaining console Remote Play key over PSN before connecting to " + hostIp);
                        startNativeSession(true, true, tokens.accessToken, clientDuid, accountIdB64);
                    } else {
                        // Direct PSN holepunch stream (auto-registers automatically on first connect)
                        localAutoRegistStage = false;
                        updateStatus("Connecting to " + consoleName + " over PSNâ€¦",
                                "Waking console and establishing encrypted Remote Play session");
                        startNativeSession(true, false, tokens.accessToken, clientDuid, accountIdB64);
                    }
                });
            }

            @Override
            public void onPsnError(String error) {
                main.post(() -> showFatalError("PSN sign-in required: " + error));
            }
        });
    }

    private void startNativeSession(boolean usePsnHolepunch,
                                    boolean autoRegistOnly,
                                    @Nullable String psnAccessToken,
                                    @Nullable String clientDuidHex,
                                    @Nullable String accountIdB64) {
        lastNativeStatus = null;
        new Thread(() -> {
            ChiakiNative.ensureCaBundle(RemotePlayStreamActivity.this);
            long handle = ChiakiNative.nativeCreateAndStartSession(
                    usePsnHolepunch ? null : hostIp,
                    isPs5,
                    registKeyHex,
                    rpKeyBase64,
                    streamWidth,
                    streamHeight,
                    streamFps,
                    streamBitrateKbps,
                    streamCodec,
                    usePsnHolepunch,
                    autoRegistOnly,
                    psnAccessToken,
                    clientDuidHex,
                    consoleDuid,
                    accountIdB64,
                    RemotePlayStreamActivity.this);

            if (handle == 0L) {
                final String reason = !TextUtils.isEmpty(lastNativeStatus)
                        ? lastNativeStatus
                        : "Could not start Remote Play session. Check network connection and console status.";
                main.post(() -> showFatalError(reason));
                return;
            }

            sessionHandle = handle;
            resetLastSentControllerState();
            main.post(() -> {
                if (stopping || isFinishing()) {
                    destroySessionAsync();
                    return;
                }
                if (surfaceReady && surfaceView != null && !autoRegistOnly) {
                    bindSurfaceIfChanged(surfaceView.getHolder().getSurface());
                }
            });
        }, "chiaki-start").start();
    }

    private void wakeAndStartLocalSession() {
        updateStatus("Waking " + consoleName + " on LANâ€¦",
                "Sending Wake-on-LAN packet to " + hostIp + " and opening Local IP stream");
        new Thread(() -> {
            if (!TextUtils.isEmpty(hostIp) && !TextUtils.isEmpty(registKeyHex)) {
                try {
                    boolean woke = ChiakiNative.nativeWakeupLocal(hostIp, registKeyHex, isPs5);
                    LimeLog.i(TAG, "Local wakeup to " + hostIp + " returned " + woke);
                    if (woke) {
                        Thread.sleep(600);
                    }
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                } catch (Throwable t) {
                    LimeLog.w(TAG, "Local wakeup failed (continuing to connect): " + t.getMessage());
                }
            }
            if (!stopping && !isFinishing()) {
                startNativeSession(false, false, null, null, null);
            }
        }, "chiaki-local-wake").start();
    }

    private void destroySessionAsync() {
        final long handle;
        synchronized (nativeHandleLock) {
            handle = sessionHandle;
            sessionHandle = 0L;
            lastBoundSurface = null;
        }
        if (handle != 0L) {
            new Thread(() -> ChiakiNative.nativeStopAndDestroySession(handle), "chiaki-stop").start();
        }
    }

    private void updateStatus(String headline, String detail) {
        statusOverlayVisible = true;
        main.post(() -> {
            if (statusOverlay != null) statusOverlay.setVisibility(View.VISIBLE);
            if (statusSpinner != null) statusSpinner.setVisibility(View.VISIBLE);
            if (statusHeadline != null) statusHeadline.setText(headline);
            if (statusDetail != null) statusDetail.setText(detail);
        });
    }

    private void showFatalError(String message) {
        statusOverlayVisible = true;
        main.post(() -> {
            if (isFinishing()) return;
            if (statusSpinner != null) statusSpinner.setVisibility(View.GONE);
            if (statusHeadline != null) statusHeadline.setText("Connection ended");
            if (statusDetail != null) statusDetail.setText(message);
            if (statusOverlay != null) statusOverlay.setVisibility(View.VISIBLE);
        });
    }

    private void applySurfaceFrameRate(@Nullable Surface surface) {
        if (surface == null || !surface.isValid()) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                surface.setFrameRate((float) streamFps,
                        Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
                        Surface.CHANGE_FRAME_RATE_ALWAYS);
            } catch (Throwable ignored) {
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                surface.setFrameRate((float) streamFps,
                        Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE);
            } catch (Throwable ignored) {
            }
        }
    }

    private void bindSurfaceIfChanged(@Nullable Surface surface) {
        synchronized (nativeHandleLock) {
            if (sessionHandle == 0L || localAutoRegistStage) return;
            if (surface == lastBoundSurface) return;
            lastBoundSurface = surface;
            if (surface != null) {
                applySurfaceFrameRate(surface);
            }
            ChiakiNative.nativeSetSurface(sessionHandle, surface);
        }
    }

    /* ------------------------------------------------------------------ */
    /* SurfaceHolder.Callback                                             */
    /* ------------------------------------------------------------------ */

    @Override
    public void surfaceCreated(@NonNull SurfaceHolder holder) {
        surfaceReady = true;
        bindSurfaceIfChanged(holder.getSurface());
        // Coming back from background recreates the surface (and the decoder in
        // native code); ask the console for a fresh keyframe so the resumed
        // stream starts decoding immediately.
        if (streamConnected) {
            synchronized (nativeHandleLock) {
                if (sessionHandle != 0L) {
                    ChiakiNative.nativeRequestIdr(sessionHandle);
                }
            }
        }
    }

    @Override
    public void surfaceChanged(@NonNull SurfaceHolder holder, int format, int width, int height) {
        // Avoid tearing down/re-attaching AMediaCodec if only SurfaceView layout bounds changed
        bindSurfaceIfChanged(holder.getSurface());
    }

    @Override
    public void surfaceDestroyed(@NonNull SurfaceHolder holder) {
        surfaceReady = false;
        synchronized (nativeHandleLock) {
            lastBoundSurface = null;
            if (sessionHandle != 0L) {
                ChiakiNative.nativeSetSurface(sessionHandle, null);
            }
        }
    }

    /* ------------------------------------------------------------------ */
    /* ChiakiNative.SessionCallback                                       */
    /* ------------------------------------------------------------------ */

    @Override
    public void onSessionEvent(int eventType, int reason, @Nullable String message) {
        main.post(() -> {
            if (stopping || isFinishing()) return;
            switch (eventType) {
                case ChiakiNative.EVENT_CONNECTED:
                    streamConnected = true;
                    statusOverlayVisible = false;
                    statusOverlay.setVisibility(View.GONE);
                    hudBar.setVisibility(View.GONE);
                    hudVisible = false;
                    applyVideoAspectLayout();
                    updateVirtualControllerVisibility();
                    if (surfaceReady && surfaceView != null) {
                        bindSurfaceIfChanged(surfaceView.getHolder().getSurface());
                        synchronized (nativeHandleLock) {
                            if (sessionHandle != 0L) {
                                ChiakiNative.nativeRequestIdr(sessionHandle);
                            }
                        }
                    }
                    Toast.makeText(this, "Connected to " + consoleName, Toast.LENGTH_SHORT).show();
                    break;

                case ChiakiNative.EVENT_LOGIN_PIN_REQUEST:
                    promptLoginPin(reason != 0);
                    break;

                case ChiakiNative.EVENT_QUIT:
                    streamConnected = false;
                    if (localAutoRegistStage && !TextUtils.isEmpty(registKeyHex) && !TextUtils.isEmpty(rpKeyBase64)) {
                        // PSN auto-registration succeeded; now switch to Local IP!
                        localAutoRegistStage = false;
                        destroySessionAsync();
                        updateStatus("Connecting over Local IP (" + hostIp + ")â€¦",
                                "PSN registration saved! Opening direct LAN stream");
                        wakeAndStartLocalSession();
                    } else {
                        String detail = !TextUtils.isEmpty(message)
                                ? message
                                : "Remote Play session disconnected (code " + reason + ").";
                        showFatalError(detail);
                    }
                    break;

                default:
                    break;
            }
        });
    }

    @Override
    public void onPsnRegistered(@Nullable String serverNickname,
                                @Nullable String serverMac,
                                @NonNull String newRegistKeyHex,
                                @NonNull String newRpKeyBase64,
                                int rpKeyType,
                                int target) {
        registKeyHex = newRegistKeyHex;
        rpKeyBase64 = newRpKeyBase64;
        String resolvedName = !TextUtils.isEmpty(serverNickname) ? serverNickname : consoleName;
        String accountIdB64 = tokenProvider != null ? tokenProvider.getCachedAccountIdBase64() : "";
        String persistedHostIp = hostIp;
        if (TextUtils.isEmpty(persistedHostIp)) {
            RegisteredConsoleStore.RegisteredConsole prev = !TextUtils.isEmpty(consoleDuid)
                    ? consoleStore.findByDuid(consoleDuid)
                    : consoleStore.findByNickname(resolvedName);
            if (prev != null && !TextUtils.isEmpty(prev.hostAddress)) {
                persistedHostIp = prev.hostAddress;
            }
        }
        RegisteredConsoleStore.RegisteredConsole entry = new RegisteredConsoleStore.RegisteredConsole(
                !TextUtils.isEmpty(consoleDuid) ? consoleDuid : serverMac,
                resolvedName,
                persistedHostIp,
                serverMac,
                target > 0 ? target : (isPs5 ? LocalRegistClient.TARGET_PS5 : LocalRegistClient.TARGET_PS4_GE_8),
                newRegistKeyHex,
                newRpKeyBase64,
                rpKeyType,
                accountIdB64,
                System.currentTimeMillis(),
                consoleDuid);
        consoleStore.save(entry);
        LimeLog.i(TAG, "Saved PSN auto-registered credentials for " + resolvedName);
        main.post(() -> updateStatus("Console registered via PSN!",
                localAutoRegistStage
                        ? "Switching to Local IP (" + hostIp + ")â€¦"
                        : "Starting PlayStation Remote Play streamâ€¦"));
    }

    @Override
    public void onRumble(int left, int right) {
        int clampedLeft = Math.max(0, Math.min(255, left));
        int clampedRight = Math.max(0, Math.min(255, right));
        short low16 = (short) ((clampedLeft << 8) | clampedLeft);
        short high16 = (short) ((clampedRight << 8) | clampedRight);

        // 1. Prefer physical DualSense rumble routes (USB HCI Bridge -> Direct BT -> Wired USB)
        boolean routed = false;
        try {
            if (DualSenseBridge.getControllerConnected()) {
                routed = DualSenseBridge.sendRumble(low16, high16);
            }
            if (!routed && DirectDualSenseBt.isConnected(this)) {
                routed = DirectDualSenseBt.sendRumble(this, low16, high16);
            }
            if (!routed && DualSenseWiredOutput.hasConnectedDevice()) {
                routed = DualSenseWiredOutput.sendRumble(low16, high16);
            }
        } catch (Throwable ignored) {
        }
        if (routed) return;

        // 2. Android 12+ physical gamepad VibratorManager (dual-motor)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && activeGamepadDeviceId >= 0) {
            InputDevice dev = InputDevice.getDevice(activeGamepadDeviceId);
            if (dev != null) {
                VibratorManager vm = dev.getVibratorManager();
                int[] ids = vm.getVibratorIds();
                if (ids.length > 0) {
                    if (clampedLeft == 0 && clampedRight == 0) {
                        vm.cancel();
                    } else {
                        CombinedVibration.ParallelCombination combo = CombinedVibration.startParallel();
                        for (int i = 0; i < ids.length; i++) {
                            int amp = (i == 0) ? clampedLeft : clampedRight;
                            if (amp > 0) {
                                combo.addVibrator(ids[i], VibrationEffect.createOneShot(120, amp));
                            }
                        }
                        if (clampedLeft > 0 || clampedRight > 0) {
                            vm.vibrate(combo.combine());
                        }
                    }
                    return;
                }
            }
        }

        // 3. Fallback: phone/tablet vibrator
        if (vibrator == null || !vibrator.hasVibrator()) return;
        int strength = Math.max(clampedLeft, clampedRight);
        if (strength == 0) {
            vibrator.cancel();
            return;
        }
        if (strength < 8) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator.vibrate(VibrationEffect.createOneShot(45, Math.min(255, Math.max(1, strength))));
        } else {
            //noinspection deprecation
            vibrator.vibrate(45);
        }
    }

    @Override
    public void onNativeLog(int level, @NonNull String message) {
        if (level >= 8 || message.contains("failed") || message.contains("Failed") || message.contains("HTTP code")) {
            lastNativeStatus = message;
        }
        if (statusOverlayVisible) {
            if (message.contains("holepunch") || message.contains("RUDP") || message.contains("regist")
                    || message.contains("Senkusha") || message.contains("Wakeup") || message.contains("session")
                    || message.contains("HTTP code") || message.contains("failed") || message.contains("Failed")) {
                main.post(() -> {
                    if (statusDetail != null && statusOverlay != null && statusOverlay.getVisibility() == View.VISIBLE) {
                        statusDetail.setText(message.length() > 140 ? message.substring(0, 140) + "â€¦" : message);
                    }
                });
            }
        }
    }

    private void promptLoginPin(boolean incorrect) {
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        input.setHint("4-digit PS5/PS4 login passcode");
        new MaterialAlertDialogBuilder(this)
                .setTitle(incorrect ? "Incorrect console passcode" : "Enter console login passcode")
                .setMessage("Your PlayStation profile requires its 4-digit login passcode.")
                .setView(input)
                .setCancelable(false)
                .setPositiveButton("Submit", (d, w) -> {
                    String pin = input.getText() != null ? input.getText().toString().trim() : "";
                    synchronized (nativeHandleLock) {
                        if (sessionHandle != 0L && !pin.isEmpty()) {
                            ChiakiNative.nativeSetLoginPin(sessionHandle, pin);
                        }
                    }
                })
                .setNegativeButton("Disconnect", (d, w) -> finish())
                .show();
    }

    /**
     * Asks before leaving a live Remote Play session (system Back, gesture Back or the
     * HUD Disconnect / Cancel buttons). The optional checkbox sends Chiaki's GOTO_BED
     * control message right before teardown, the same request the chiaki-ng desktop
     * client uses to put a console into Rest Mode on disconnect.
     */
    private void confirmDisconnect() {
        if (stopping || isFinishing()) return;
        if (!streamConnected) {
            finish();
            return;
        }
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(24);
        body.setPadding(pad, dp(4), pad, 0);
        CheckBox sleepCheck = new CheckBox(this);
        sleepCheck.setText("Put console to sleep");
        sleepCheck.setChecked(false);
        body.addView(sleepCheck, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        new MaterialAlertDialogBuilder(this)
                .setTitle("Disconnect from " + consoleName + "?")
                .setMessage("Ends Remote Play on this device.")
                .setView(body)
                .setPositiveButton("Disconnect", (d, w) -> {
                    if (sleepCheck.isChecked()) {
                        synchronized (nativeHandleLock) {
                            if (sessionHandle != 0L) ChiakiNative.nativeGotoBed(sessionHandle);
                        }
                        Toast.makeText(this, "Putting " + consoleName + " to sleep\u2026", Toast.LENGTH_SHORT).show();
                    }
                    finish();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    /* ------------------------------------------------------------------ */
    /* Gamepad / DualSense input forwarding                               */
    /* ------------------------------------------------------------------ */

    private static boolean isGamepadEvent(int source) {
        return (source & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
                || (source & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK;
    }

    private static int mapKeyCodeToChiakiButton(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_BUTTON_A: return ChiakiNative.BUTTON_CROSS;
            case KeyEvent.KEYCODE_BUTTON_B: return ChiakiNative.BUTTON_MOON;
            case KeyEvent.KEYCODE_BUTTON_X: return ChiakiNative.BUTTON_BOX;
            case KeyEvent.KEYCODE_BUTTON_Y: return ChiakiNative.BUTTON_PYRAMID;
            case KeyEvent.KEYCODE_BUTTON_L1: return ChiakiNative.BUTTON_L1;
            case KeyEvent.KEYCODE_BUTTON_R1: return ChiakiNative.BUTTON_R1;
            case KeyEvent.KEYCODE_BUTTON_THUMBL: return ChiakiNative.BUTTON_L3;
            case KeyEvent.KEYCODE_BUTTON_THUMBR: return ChiakiNative.BUTTON_R3;
            case KeyEvent.KEYCODE_BUTTON_START: return ChiakiNative.BUTTON_OPTIONS;
            case KeyEvent.KEYCODE_BUTTON_SELECT: return ChiakiNative.BUTTON_SHARE;
            case KeyEvent.KEYCODE_BUTTON_MODE: return ChiakiNative.BUTTON_PS;
            case KeyEvent.KEYCODE_BUTTON_1: return ChiakiNative.BUTTON_TOUCHPAD;
            case KeyEvent.KEYCODE_DPAD_UP: return ChiakiNative.BUTTON_DPAD_UP;
            case KeyEvent.KEYCODE_DPAD_DOWN: return ChiakiNative.BUTTON_DPAD_DOWN;
            case KeyEvent.KEYCODE_DPAD_LEFT: return ChiakiNative.BUTTON_DPAD_LEFT;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return ChiakiNative.BUTTON_DPAD_RIGHT;
            default: return 0;
        }
    }

    private void resetLastSentControllerState() {
        lastSentButtons = -1;
        lastSentL2 = -1;
        lastSentR2 = -1;
        lastSentLX = 0;
        lastSentLY = 0;
        lastSentRX = 0;
        lastSentRY = 0;
    }

    private void pushControllerState() {
        int mergedButtons = controllerButtons | virtualButtons;
        int mergedL2 = Math.max(controllerL2, virtualL2);
        int mergedR2 = Math.max(controllerR2, virtualR2);
        int mergedLX = Math.abs(controllerLeftX) >= Math.abs(virtualLeftX) ? controllerLeftX : virtualLeftX;
        int mergedLY = Math.abs(controllerLeftY) >= Math.abs(virtualLeftY) ? controllerLeftY : virtualLeftY;
        int mergedRX = Math.abs(controllerRightX) >= Math.abs(virtualRightX) ? controllerRightX : virtualRightX;
        int mergedRY = Math.abs(controllerRightY) >= Math.abs(virtualRightY) ? controllerRightY : virtualRightY;

        if (mergedButtons == lastSentButtons
                && mergedL2 == lastSentL2 && mergedR2 == lastSentR2
                && mergedLX == lastSentLX && mergedLY == lastSentLY
                && mergedRX == lastSentRX && mergedRY == lastSentRY) {
            return;
        }
        synchronized (nativeHandleLock) {
            if (sessionHandle == 0L) return;
            lastSentButtons = mergedButtons;
            lastSentL2 = mergedL2;
            lastSentR2 = mergedR2;
            lastSentLX = mergedLX;
            lastSentLY = mergedLY;
            lastSentRX = mergedRX;
            lastSentRY = mergedRY;
            ChiakiNative.nativeSetControllerState(
                    sessionHandle,
                    mergedButtons,
                    mergedL2,
                    mergedR2,
                    mergedLX,
                    mergedLY,
                    mergedRX,
                    mergedRY);
        }
    }

    private static boolean deviceHasAnalogTrigger(@Nullable InputDevice dev, int primaryAxis, int secondaryAxis) {
        if (dev == null) return false;
        return dev.getMotionRange(primaryAxis, InputDevice.SOURCE_JOYSTICK) != null
                || dev.getMotionRange(secondaryAxis, InputDevice.SOURCE_JOYSTICK) != null
                || dev.getMotionRange(primaryAxis) != null
                || dev.getMotionRange(secondaryAxis) != null;
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (isGamepadEvent(event.getSource())) {
            activeGamepadDeviceId = event.getDeviceId();
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() > 0) {
                // Ignore key auto-repeats so holding a button never floods JNI / mutexes
                return true;
            }
            int bit = mapKeyCodeToChiakiButton(event.getKeyCode());
            if (bit != 0) {
                if (event.getAction() == KeyEvent.ACTION_DOWN) {
                    controllerButtons |= bit;
                    pushControllerState();
                    return true;
                } else if (event.getAction() == KeyEvent.ACTION_UP) {
                    controllerButtons &= ~bit;
                    pushControllerState();
                    return true;
                }
            }
            if (event.getKeyCode() == KeyEvent.KEYCODE_BUTTON_L2) {
                // Only use digital L2 key fallback if the controller lacks analog trigger axes
                if (!deviceHasAnalogTrigger(event.getDevice(), MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_BRAKE)) {
                    controllerL2 = event.getAction() == KeyEvent.ACTION_DOWN ? 255 : 0;
                    pushControllerState();
                }
                return true;
            }
            if (event.getKeyCode() == KeyEvent.KEYCODE_BUTTON_R2) {
                if (!deviceHasAnalogTrigger(event.getDevice(), MotionEvent.AXIS_RTRIGGER, MotionEvent.AXIS_GAS)) {
                    controllerR2 = event.getAction() == KeyEvent.ACTION_DOWN ? 255 : 0;
                    pushControllerState();
                }
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent ev) {
        if (isGamepadEvent(ev.getSource()) && ev.getAction() == MotionEvent.ACTION_MOVE) {
            activeGamepadDeviceId = ev.getDeviceId();
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R && rootLayout != null) {
                rootLayout.requestUnbufferedDispatch(ev);
            }
            float lx = ev.getAxisValue(MotionEvent.AXIS_X);
            float ly = ev.getAxisValue(MotionEvent.AXIS_Y);
            float rx = ev.getAxisValue(MotionEvent.AXIS_Z);
            float ry = ev.getAxisValue(MotionEvent.AXIS_RZ);
            if (Math.abs(rx) < 0.01f && Math.abs(ev.getAxisValue(MotionEvent.AXIS_RX)) > 0.01f) {
                rx = ev.getAxisValue(MotionEvent.AXIS_RX);
            }
            if (Math.abs(ry) < 0.01f && Math.abs(ev.getAxisValue(MotionEvent.AXIS_RY)) > 0.01f) {
                ry = ev.getAxisValue(MotionEvent.AXIS_RY);
            }
            // Radial deadzone with smooth linear rescaling for precise micro-aim
            applyRadialStick(lx, ly, true);
            applyRadialStick(rx, ry, false);

            float l2 = Math.max(ev.getAxisValue(MotionEvent.AXIS_LTRIGGER), ev.getAxisValue(MotionEvent.AXIS_BRAKE));
            float r2 = Math.max(ev.getAxisValue(MotionEvent.AXIS_RTRIGGER), ev.getAxisValue(MotionEvent.AXIS_GAS));
            controllerL2 = Math.max(0, Math.min(255, Math.round(l2 * 255f)));
            controllerR2 = Math.max(0, Math.min(255, Math.round(r2 * 255f)));

            float hatX = ev.getAxisValue(MotionEvent.AXIS_HAT_X);
            float hatY = ev.getAxisValue(MotionEvent.AXIS_HAT_Y);
            controllerButtons &= ~(ChiakiNative.BUTTON_DPAD_LEFT | ChiakiNative.BUTTON_DPAD_RIGHT
                    | ChiakiNative.BUTTON_DPAD_UP | ChiakiNative.BUTTON_DPAD_DOWN);
            if (hatX < -0.5f) controllerButtons |= ChiakiNative.BUTTON_DPAD_LEFT;
            else if (hatX > 0.5f) controllerButtons |= ChiakiNative.BUTTON_DPAD_RIGHT;
            if (hatY < -0.5f) controllerButtons |= ChiakiNative.BUTTON_DPAD_UP;
            else if (hatY > 0.5f) controllerButtons |= ChiakiNative.BUTTON_DPAD_DOWN;

            pushControllerState();
            return true;
        }
        return super.dispatchGenericMotionEvent(ev);
    }

    private void applyRadialStick(float x, float y, boolean left) {
        final float deadzone = 0.05f;
        float mag = (float) Math.hypot(x, y);
        int ix;
        int iy;
        if (mag < deadzone) {
            ix = 0;
            iy = 0;
        } else {
            float scaledMag = Math.min(1f, (mag - deadzone) / (1f - deadzone));
            float scale = scaledMag / mag;
            float nx = Math.max(-1f, Math.min(1f, x * scale));
            float ny = Math.max(-1f, Math.min(1f, y * scale));
            ix = Math.round(nx * 32767f);
            iy = Math.round(ny * 32767f);
        }
        if (left) {
            controllerLeftX = ix;
            controllerLeftY = iy;
        } else {
            controllerRightX = ix;
            controllerRightY = iy;
        }
    }

    @Override
    protected void onDestroy() {
        stopping = true;
        main.removeCallbacksAndMessages(null);
        if (inputManager != null) {
            inputManager.unregisterInputDeviceListener(this);
        }
        try {
            if (vibrator != null) vibrator.cancel();
            if (DualSenseBridge.getControllerConnected()) DualSenseBridge.sendRumble((short) 0, (short) 0);
            if (DirectDualSenseBt.isConnected(this)) DirectDualSenseBt.sendRumble(this, (short) 0, (short) 0);
            if (DualSenseWiredOutput.hasConnectedDevice()) DualSenseWiredOutput.sendRumble((short) 0, (short) 0);
        } catch (Throwable ignored) {
        }
        destroySessionAsync();
        super.onDestroy();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    /**
     * Checks whether the device advertises a non-software HEVC (H.265) video decoder.
     * On older Android devices (API 21-28) without hardware H.265 decoding, gracefully falls
     * back to H.264 so Remote Play remains smooth and compatible.
     */
    private static boolean hasHardwareHevcDecoder() {
        Boolean cached = sHasHardwareHevc;
        if (cached != null) return cached;
        try {
            MediaCodecList list = new MediaCodecList(MediaCodecList.REGULAR_CODECS);
            for (MediaCodecInfo info : list.getCodecInfos()) {
                if (info.isEncoder()) continue;
                String nameLower = info.getName().toLowerCase(java.util.Locale.US);
                boolean isSoftware = nameLower.startsWith("omx.google.")
                        || nameLower.startsWith("c2.android.")
                        || nameLower.contains(".sw.");
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    isSoftware = info.isSoftwareOnly();
                }
                if (isSoftware) continue;
                for (String type : info.getSupportedTypes()) {
                    if ("video/hevc".equalsIgnoreCase(type)) {
                        sHasHardwareHevc = Boolean.TRUE;
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        sHasHardwareHevc = Boolean.FALSE;
        return false;
    }
}
