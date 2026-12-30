package com.limelight;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.net.UnknownHostException;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton;
import com.limelight.binding.PlatformBinding;
import com.limelight.binding.crypto.AndroidCryptoProvider;
import com.limelight.computers.ComputerManagerListener;
import com.limelight.computers.ComputerManagerService;
import com.limelight.grid.PcGridAdapter;
import com.limelight.grid.assets.DiskAssetLoader;
import com.limelight.nvstream.http.ComputerDetails;
import com.limelight.nvstream.http.NvApp;
import com.limelight.nvstream.http.NvHTTP;
import com.limelight.nvstream.http.PairingManager;
import com.limelight.nvstream.http.PairingManager.PairState;
import com.limelight.nvstream.wol.WakeOnLanSender;
import com.limelight.preferences.AddComputerManually;
import com.limelight.preferences.GlPreferences;
import com.limelight.preferences.PreferenceConfiguration;
import com.limelight.preferences.StreamSettings;
import com.limelight.profiles.ProfilesManager;
import com.limelight.dualsense.DualSenseBridge;
import com.limelight.ui.AdapterFragment;
import com.limelight.ui.AdapterFragmentCallbacks;
import com.limelight.utils.Dialog;
import com.limelight.utils.HelpLauncher;
import com.limelight.utils.ServerHelper;
import com.limelight.utils.ShortcutHelper;
import com.limelight.utils.UiHelper;

import android.app.ActivityManager;
import android.app.Service;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.res.Configuration;
import android.net.Uri;
import android.opengl.GLSurfaceView;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.provider.Settings;
import android.text.InputFilter;
import android.text.InputType;
import android.view.View;
import android.view.View.OnClickListener;
import android.widget.AbsListView;
import android.widget.AdapterView;
import android.widget.AdapterView.OnItemClickListener;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.preference.PreferenceManager;

import org.xmlpull.v1.XmlPullParserException;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

public class PcView extends AppCompatActivity implements AdapterFragmentCallbacks {
    private RelativeLayout noPcFoundLayout;
    private PcGridAdapter pcGridAdapter;
    private ShortcutHelper shortcutHelper;
    private ComputerManagerService.ComputerManagerBinder managerBinder;
    private boolean freezeUpdates, runningPolling, inForeground, completeOnCreateCalled;
    private boolean destroyed;
    // Set from the return value of bindService() so onDestroy() can unbind even
    // when onServiceConnected() never arrived (or arrived after destruction).
    private boolean computerManagerBound;
    private ComputerDetails.AddressTuple pendingPairingAddress;
    private String pendingPairingPin, pendingPairingPassphrase;
    private final ServiceConnection serviceConnection = new ServiceConnection() {
        public void onServiceConnected(ComponentName className, IBinder binder) {
            if (destroyed || !computerManagerBound) {
                return;
            }
            final ComputerManagerService.ComputerManagerBinder localBinder =
                    ((ComputerManagerService.ComputerManagerBinder)binder);

            // Wait in a separate thread to avoid stalling the UI
            new Thread() {
                @Override
                public void run() {
                    // Wait for the binder to be ready
                    localBinder.waitForReady();

                    // The activity may have been destroyed while we waited for the
                    // service. Do not publish the binder, start polling or touch
                    // this Activity after that point.
                    if (destroyed || isDestroyed()) {
                        return;
                    }

                    // Now make the binder visible
                    managerBinder = localBinder;

                    // Start updates
                    startComputerUpdates();

                    // Force a keypair to be generated early to avoid discovery delays
                    new AndroidCryptoProvider(PcView.this).getClientCertificate();
                }
            }.start();
        }

        public void onServiceDisconnected(ComponentName className) {
            managerBinder = null;
        }
    };

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);

        // Only reinitialize views if completeOnCreate() was called
        // before this callback. If it was not, completeOnCreate() will
        // handle initializing views with the config change accounted for.
        // This is not prone to races because both callbacks are invoked
        // in the main thread.
        if (completeOnCreateCalled) {
            // Reinitialize views just in case orientation changed
            initializeViews();
        }

        refreshProfileButton();
        ExtendedFloatingActionButton bridgeButton = findViewById(R.id.dualsenseBridgeButton);
        if (bridgeButton != null) {
            bridgeButton.setText(DualSenseBridge.getControllerConnected() ?
                    "DualSense • Connected" : getString(R.string.dualsense_bridge_button));
        }
    }

    private final static int PAIR_ID = 2;
    private final static int UNPAIR_ID = 3;
    private final static int WOL_ID = 4;
    private final static int DELETE_ID = 5;
    private final static int RESUME_ID = 6;
    private final static int QUIT_ID = 7;
    private final static int VIEW_DETAILS_ID = 8;
    private final static int FULL_APP_LIST_ID = 9;
    private final static int TEST_NETWORK_ID = 10;
    private final static int GAMESTREAM_EOL_ID = 11;
    private final static int OPEN_MANAGEMENT_PAGE_ID = 20;
    private final static int PAIR_ID_OTP = 21;
    // Explicit re-pair after the host's certificate no longer matches our pin.
    private final static int PAIR_ID_CERTIFICATE_CHANGED = 22;

    private void initializeViews() {
        setContentView(R.layout.activity_pc_view);

        UiHelper.notifyNewRootView(this);

        // Allow floating expanded PiP overlays while browsing PCs
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            setShouldDockBigOverlays(false);
        }

        // Set default preferences if we've never been run
        PreferenceManager.setDefaultValues(this, R.xml.preferences, false);

        // Set the correct layout for the PC grid
        pcGridAdapter.updateLayoutWithPreferences(this, PreferenceConfiguration.readPreferences(this));

        // Setup the list view
        ImageButton settingsButton = findViewById(R.id.settingsButton);
        ImageButton addComputerButton = findViewById(R.id.manuallyAddPc);
        ImageButton helpButton = findViewById(R.id.helpButton);
        ExtendedFloatingActionButton profilesButton = findViewById(R.id.profilesButton);
        ExtendedFloatingActionButton dualSenseBridgeButton = findViewById(R.id.dualsenseBridgeButton);

        settingsButton.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(PcView.this, StreamSettings.class));
            }
        });
        addComputerButton.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                Intent i = new Intent(PcView.this, AddComputerManually.class);
                startActivity(i);
            }
        });
        helpButton.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                HelpLauncher.launchSetupGuide(PcView.this);
            }
        });
        profilesButton.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(PcView.this, ProfilesActivity.class));
            }
        });
        if (dualSenseBridgeButton != null) {
            dualSenseBridgeButton.setOnClickListener(v ->
                    startActivity(new Intent(PcView.this, DualSenseBridgeActivity.class)));
        }

        // Amazon review didn't like the help button because the wiki was not entirely
        // navigable via the Fire TV remote (though the relevant parts were). Let's hide
        // it on Fire TV.
        if (getPackageManager().hasSystemFeature("amazon.hardware.fire_tv")) {
            helpButton.setVisibility(View.GONE);
        }

        getFragmentManager().beginTransaction()
            .replace(R.id.pcFragmentContainer, new AdapterFragment())
            .commitAllowingStateLoss();

        noPcFoundLayout = findViewById(R.id.no_pc_found_layout);

        // Always ensure the persistent "Remote Play" entry is present,
        // even when no PCs are discovered.
        ensureRemotePlayEntry();

        if (pcGridAdapter.getCount() == 0) {
            noPcFoundLayout.setVisibility(View.VISIBLE);
        }
        else {
            noPcFoundLayout.setVisibility(View.INVISIBLE);
        }
        pcGridAdapter.notifyDataSetChanged();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // Assume we're in the foreground when created to avoid a race
        // between binding to CMS and onResume()
        inForeground = true;

        // Create a GLSurfaceView to fetch GLRenderer unless we have
        // a cached result already.
        final GlPreferences glPrefs = GlPreferences.readPreferences(this);
        if (!glPrefs.savedFingerprint.equals(Build.FINGERPRINT) || glPrefs.glRenderer.isEmpty()) {
            GLSurfaceView surfaceView = new GLSurfaceView(this);
            surfaceView.setRenderer(new GLSurfaceView.Renderer() {
                @Override
                public void onSurfaceCreated(GL10 gl10, EGLConfig eglConfig) {
                    // Save the GLRenderer string so we don't need to do this next time
                    glPrefs.glRenderer = gl10.glGetString(GL10.GL_RENDERER);
                    glPrefs.savedFingerprint = Build.FINGERPRINT;
                    glPrefs.writePreferences();

                    LimeLog.info("Fetched GL Renderer: " + glPrefs.glRenderer);

                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            completeOnCreate();
                        }
                    });
                }

                @Override
                public void onSurfaceChanged(GL10 gl10, int i, int i1) {
                }

                @Override
                public void onDrawFrame(GL10 gl10) {
                }
            });
            setContentView(surfaceView);
        }
        else {
            LimeLog.info("Cached GL Renderer: " + glPrefs.glRenderer);
            completeOnCreate();
        }

        Intent intent = getIntent();

        String hostname = intent.getStringExtra("hostname");
        int port = intent.getIntExtra("port", NvHTTP.DEFAULT_HTTP_PORT);
        pendingPairingPin = intent.getStringExtra("pin");
        pendingPairingPassphrase = intent.getStringExtra("passphrase");

        if (hostname != null && pendingPairingPin != null && pendingPairingPassphrase != null) {
            pendingPairingAddress = new ComputerDetails.AddressTuple(hostname, port);
        } else {
            pendingPairingPin = null;
            pendingPairingPassphrase = null;
        }
    }

    private void completeOnCreate() {
        // This can be posted from the GL surface callback; the activity may
        // already be gone by the time it runs.
        if (destroyed || isFinishing()) {
            return;
        }
        completeOnCreateCalled = true;

        shortcutHelper = new ShortcutHelper(this);

        UiHelper.setLocale(this);

        // Bind to the computer manager service
        computerManagerBound = bindService(new Intent(PcView.this, ComputerManagerService.class), serviceConnection,
                Service.BIND_AUTO_CREATE);

        pcGridAdapter = new PcGridAdapter(this, PreferenceConfiguration.readPreferences(this));

        initializeViews();
    }

    private void startComputerUpdates() {
        // Only allow polling to start if we're bound to CMS, polling is not already running,
        // and our activity is in the foreground.
        if (!destroyed && managerBinder != null && !runningPolling && inForeground) {
            freezeUpdates = false;
            managerBinder.startPolling(new ComputerManagerListener() {
                @Override
                public void notifyComputerUpdated(final ComputerDetails details) {
                    if (!freezeUpdates) {
                        PcView.this.runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                updateComputer(details);
                            }
                        });

                        // Add a launcher shortcut for this PC (off the main thread to prevent ANRs)
                        if (details.pairState == PairState.PAIRED) {
                            shortcutHelper.createAppViewShortcutForOnlineHost(details);
//                        } else
                        }
                            if (pendingPairingAddress != null) {
                            if (
                                details.state == ComputerDetails.State.ONLINE &&
                                details.activeAddress.equals(pendingPairingAddress)
                            ) {
                                PcView.this.runOnUiThread(() -> {
                                    doPair(details, pendingPairingPin, pendingPairingPassphrase);
                                    pendingPairingAddress = null;
                                    pendingPairingPin = null;
                                    pendingPairingPassphrase = null;
                                });
                            }
                        }
                    }
                }
            });
            runningPolling = true;
        }
    }

    private void stopComputerUpdates(boolean wait) {
        if (managerBinder != null) {
            if (!runningPolling) {
                return;
            }

            freezeUpdates = true;

            managerBinder.stopPolling();

            if (wait) {
                managerBinder.waitForPollingStopped();
            }

            runningPolling = false;
        }
    }

    private void refreshProfileButton() {
        ExtendedFloatingActionButton profilesButton = findViewById(R.id.profilesButton);
        // User report Samsung and Xiaomi devices have this problem
        // Why just these two brands have the most problems?
        if (profilesButton == null) {
            return;
        }
        String activeProfileName = ProfilesManager.getInstance().getActiveName();
        if (activeProfileName.isEmpty()) {
            profilesButton.shrink();
        } else {
            profilesButton.setText(activeProfileName);
            profilesButton.extend();
        }
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        destroyed = true;

        if (computerManagerBound) {
            computerManagerBound = false;
            unbindService(serviceConnection);
        }
        managerBinder = null;
    }

    @Override
    protected void onResume() {
        super.onResume();

        // Display a decoder crash notification if we've returned after a crash
        UiHelper.showDecoderCrashDialog(this);

        refreshProfileButton();

        inForeground = true;
        startComputerUpdates();
    }

    @Override
    protected void onPause() {
        super.onPause();

        inForeground = false;
        stopComputerUpdates(false);
    }

    @Override
    protected void onStop() {
        super.onStop();

        Dialog.closeDialogs();
    }

    /**
     * Shows the actions for a computer as a Material 3 list dialog.
     * Long-pressing a grid entry calls this instead of the legacy framework context menu.
     */
    private void showComputerContextMenu(int position, View targetView) {
        stopComputerUpdates(false);

        ComputerObject computer = (ComputerObject) pcGridAdapter.getItem(position);

        // Remote Play entry has no PC details - skip context menu and resume polling.
        if (computer == null || computer.remotePlay || computer.details == null) {
            startComputerUpdates();
            return;
        }

        // Build a header with PC status details
        String headerTitle = computer.details.name + " - ";
        if (computer.details.pinMismatch) {
            headerTitle += getResources().getString(R.string.pcview_menu_header_certificate_changed);
        }
        else {
            switch (computer.details.state)
            {
                case ONLINE:
                    headerTitle += getResources().getString(R.string.pcview_menu_header_online);
                    break;
                case OFFLINE:
                    headerTitle += getResources().getString(R.string.pcview_menu_header_offline);
                    break;
                case UNKNOWN:
                    headerTitle += getResources().getString(R.string.pcview_menu_header_unknown);
                    break;
            }
        }

        final java.util.ArrayList<String> labels = new java.util.ArrayList<>();
        final java.util.ArrayList<Integer> ids = new java.util.ArrayList<>();

        // The host is reachable but presents a different certificate than the one pinned when
        // it was paired (reinstall or re-pairing from another client). Keep every automatic
        // request fail-closed, and offer an explicit re-pair that pins the new certificate.
        if (computer.details.pinMismatch) {
            labels.add(getResources().getString(R.string.pcview_menu_pair_certificate_changed));
            ids.add(PAIR_ID_CERTIFICATE_CHANGED);
        }

        if (computer.details.state == ComputerDetails.State.OFFLINE ||
            computer.details.state == ComputerDetails.State.UNKNOWN) {
            labels.add(getResources().getString(R.string.pcview_menu_send_wol));
            ids.add(WOL_ID);
            labels.add(getResources().getString(R.string.pcview_menu_eol));
            ids.add(GAMESTREAM_EOL_ID);
        }
        else if (computer.details.pairState != PairState.PAIRED) {
            labels.add(getResources().getString(R.string.pcview_menu_pair_pc_otp));
            ids.add(PAIR_ID_OTP);
            labels.add(getResources().getString(R.string.pcview_menu_pair_pc));
            ids.add(PAIR_ID);
            if (computer.details.nvidiaServer) {
                labels.add(getResources().getString(R.string.pcview_menu_eol));
                ids.add(GAMESTREAM_EOL_ID);
            } else {
                labels.add(getResources().getString(R.string.pcview_menu_open_management_page));
                ids.add(OPEN_MANAGEMENT_PAGE_ID);
            }
        }
        else {
            if (computer.details.runningGameId != 0) {
                labels.add(getResources().getString(R.string.applist_menu_resume));
                ids.add(RESUME_ID);
                labels.add(getResources().getString(R.string.applist_menu_quit));
                ids.add(QUIT_ID);
            }

            if (computer.details.nvidiaServer) {
                labels.add(getResources().getString(R.string.pcview_menu_eol));
                ids.add(GAMESTREAM_EOL_ID);
            } else {
                labels.add(getResources().getString(R.string.pcview_menu_open_management_page));
                ids.add(OPEN_MANAGEMENT_PAGE_ID);
            }

            labels.add(getResources().getString(R.string.pcview_menu_app_list));
            ids.add(FULL_APP_LIST_ID);
        }

        labels.add(getResources().getString(R.string.pcview_menu_test_network));
        ids.add(TEST_NETWORK_ID);
        labels.add(getResources().getString(R.string.pcview_menu_delete_pc));
        ids.add(DELETE_ID);
        labels.add(getResources().getString(R.string.pcview_menu_details));
        ids.add(VIEW_DETAILS_ID);

        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(headerTitle)
                .setItems(labels.toArray(new CharSequence[0]),
                        (d, which) -> handleComputerContextAction(ids.get(which), position))
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        // startComputerUpdates() manages this and won't actually start polling until the
        // activity returns to the foreground, so it is safe to call from the dismiss listener.
        dialog.setOnDismissListener(d -> startComputerUpdates());
        dialog.show();
    }

    private void doPair(final ComputerDetails computer, String otp, String passphrase) {
        if ((computer.state == ComputerDetails.State.OFFLINE && !computer.pinMismatch) ||
                computer.activeAddress == null) {
            Toast.makeText(PcView.this, getResources().getString(R.string.pair_pc_offline), Toast.LENGTH_SHORT).show();
            return;
        }
        if (managerBinder == null) {
            Toast.makeText(PcView.this, getResources().getString(R.string.error_manager_not_running), Toast.LENGTH_LONG).show();
            return;
        }

        Toast.makeText(PcView.this, getResources().getString(R.string.pairing), Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override
            public void run() {
                NvHTTP httpConn;
                String message;
                boolean success = false;
                try {
                    // Stop updates and wait while pairing
                    stopComputerUpdates(true);

                    httpConn = new NvHTTP(ServerHelper.getCurrentAddressFromComputer(computer),
                            computer.httpsPort, managerBinder.getUniqueId(), computer.serverCert,
                            PlatformBinding.getCryptoProvider(PcView.this));
                    String serverInfo;
                    boolean certificateChanged = false;
                    try {
                        serverInfo = httpConn.getServerInfo(true);
                    }
                    catch (NvHTTP.PinnedCertificateMismatchException e) {
                        // Only this explicit, user-initiated Pair may recover from a changed
                        // host certificate. PairingManager fetches and pins the host's current
                        // certificate next; the plain-HTTP serverinfo here is used solely to
                        // learn the host version. Polling and streaming stay fail-closed.
                        certificateChanged = true;
                        serverInfo = httpConn.getServerInfoForPairing(true);
                    }
                    if (!certificateChanged && httpConn.getPairState(serverInfo) == PairState.PAIRED) {
                        // Don't display any toast, but open the app list
                        message = null;
                        success = true;
                    }
                    else {
                        String pinStr = otp;
                        if (pinStr == null) {
                            pinStr = PairingManager.generatePinString();
                        }

                        // Spin the dialog off in a thread because it blocks
                        if (passphrase == null) {
                            Dialog.displayDialog(PcView.this, getResources().getString(R.string.pair_pairing_title),
                                    getResources().getString(R.string.pair_pairing_msg)+" "+pinStr+"\n\n"+
                                            getResources().getString(R.string.pair_pairing_help), false);
                        } else {
                            Dialog.displayDialog(PcView.this, getResources().getString(R.string.pair_pairing_title),
                                    getResources().getString(R.string.pair_otp_pairing_msg)+"\n\n"+
                                            getResources().getString(R.string.pair_otp_pairing_help), false);
                        }

                        PairingManager pm = httpConn.getPairingManager();

                        PairState pairState = pm.pair(serverInfo, pinStr, passphrase);
                        if (pairState == PairState.PIN_WRONG) {
                            message = getResources().getString(R.string.pair_incorrect_pin);
                        }
                        else if (pairState == PairState.FAILED) {
                            if (computer.runningGameId != 0) {
                                message = getResources().getString(R.string.pair_pc_ingame);
                            }
                            else {
                                message = getResources().getString(R.string.pair_fail);
                            }
                        }
                        else if (pairState == PairState.ALREADY_IN_PROGRESS) {
                            message = getResources().getString(R.string.pair_already_in_progress);
                        }
                        else if (pairState == PairState.PAIRED) {
                            // Just navigate to the app view without displaying a toast
                            message = certificateChanged ?
                                    getResources().getString(R.string.pair_certificate_changed_success) : null;
                            success = true;

                            // Pin this certificate for later HTTPS use
                            ComputerDetails pairedComputer = managerBinder.getComputer(computer.uuid);
                            if (pairedComputer != null) {
                                pairedComputer.serverCert = pm.getPairedCert();
                                pairedComputer.pinMismatch = false;
                            }

                            // Invalidate reachability information after pairing to force
                            // a refresh before reading pair state again
                            managerBinder.invalidateStateForComputer(computer.uuid);
                        }
                        else {
                            // Should be no other values
                            message = null;
                        }
                    }
                } catch (UnknownHostException e) {
                    message = getResources().getString(R.string.error_unknown_host);
                } catch (FileNotFoundException e) {
                    message = getResources().getString(R.string.error_404);
                } catch (NvHTTP.PinnedCertificateMismatchException e) {
                    message = getResources().getString(R.string.pair_certificate_changed_failed);
                } catch (XmlPullParserException | IOException e) {
                    e.printStackTrace();
                    message = e.getMessage();
                }

                Dialog.closeDialogs();

                final String toastMessage = message;
                final boolean toastSuccess = success;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (toastMessage != null) {
                            Toast.makeText(PcView.this, toastMessage, Toast.LENGTH_LONG).show();
                        }

                        if (toastSuccess) {
                            // Open the app list after a successful pairing attempt
                            doAppList(computer, true, false);
                        }
                        else {
                            // Start polling again if we're still in the foreground
                            startComputerUpdates();
                        }
                    }
                });
            }
        }).start();
    }

    private void doOTPPair(final ComputerDetails computer) {
        Context context = PcView.this;

        int padH = (int) UiHelper.dpToPx(context, 24);
        int padV = (int) UiHelper.dpToPx(context, 16);
        int fieldGap = (int) UiHelper.dpToPx(context, 12);
        int fieldPadH = (int) UiHelper.dpToPx(context, 14);
        int fieldPadV = (int) UiHelper.dpToPx(context, 12);

        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(padH, padV, padH, padV);

        final EditText otpInput = new EditText(context);
        otpInput.setHint("PIN");
        otpInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        otpInput.setFilters(new InputFilter[] { new InputFilter.LengthFilter(4) });
        otpInput.setBackgroundResource(R.drawable.bg_m3_input_field);
        otpInput.setPadding(fieldPadH, fieldPadV, fieldPadH, fieldPadV);

        final EditText passphraseInput = new EditText(context);
        passphraseInput.setHint(getString(R.string.pair_passphrase_hint));
        passphraseInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        passphraseInput.setBackgroundResource(R.drawable.bg_m3_input_field);
        passphraseInput.setPadding(fieldPadH, fieldPadV, fieldPadH, fieldPadV);
        LinearLayout.LayoutParams passphraseParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        passphraseParams.topMargin = fieldGap;
        passphraseInput.setLayoutParams(passphraseParams);

        layout.addView(otpInput);
        layout.addView(passphraseInput);

        MaterialAlertDialogBuilder dialogBuilder = new MaterialAlertDialogBuilder(context);
        dialogBuilder.setTitle(R.string.pcview_menu_pair_pc_otp);
        dialogBuilder.setView(layout);

        dialogBuilder.setPositiveButton(getString(R.string.proceed), null);

        dialogBuilder.setNegativeButton(getString(R.string.cancel), (dialog, which) -> dialog.dismiss());
        AlertDialog dialog = dialogBuilder.create();
        dialog.show();

        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String pin = otpInput.getText().toString();
            String passphrase = passphraseInput.getText().toString();
            if (pin.length() != 4) {
                Toast.makeText(context, getString(R.string.pair_pin_length_msg), Toast.LENGTH_SHORT).show();
                return;
            }
            if (passphrase.length() < 4 ) {
                Toast.makeText(context, getString(R.string.pair_passphrase_length_msg), Toast.LENGTH_SHORT).show();
                return;
            }
            doPair(computer, pin, passphrase);
            dialog.dismiss(); // Manually dismiss the dialog if the input is valid
        });
    }

    private void doWakeOnLan(final ComputerDetails computer) {
        if (computer.state == ComputerDetails.State.ONLINE) {
            Toast.makeText(PcView.this, getResources().getString(R.string.wol_pc_online), Toast.LENGTH_SHORT).show();
            return;
        }

        if (computer.macAddress == null) {
            Toast.makeText(PcView.this, getResources().getString(R.string.wol_no_mac), Toast.LENGTH_SHORT).show();
            return;
        }

        new Thread(new Runnable() {
            @Override
            public void run() {
                String message;
                try {
                    WakeOnLanSender.sendWolPacket(computer);
                    message = getResources().getString(R.string.wol_waking_msg);
                } catch (IOException e) {
                    message = getResources().getString(R.string.wol_fail);
                }

                final String toastMessage = message;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        Toast.makeText(PcView.this, toastMessage, Toast.LENGTH_LONG).show();
                    }
                });
            }
        }).start();
    }

    private void doUnpair(final ComputerDetails computer) {
        if (computer.state == ComputerDetails.State.OFFLINE || computer.activeAddress == null) {
            Toast.makeText(PcView.this, getResources().getString(R.string.error_pc_offline), Toast.LENGTH_SHORT).show();
            return;
        }
        if (managerBinder == null) {
            Toast.makeText(PcView.this, getResources().getString(R.string.error_manager_not_running), Toast.LENGTH_LONG).show();
            return;
        }

        Toast.makeText(PcView.this, getResources().getString(R.string.unpairing), Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override
            public void run() {
                NvHTTP httpConn;
                String message;
                try {
                    httpConn = new NvHTTP(ServerHelper.getCurrentAddressFromComputer(computer),
                            computer.httpsPort, managerBinder.getUniqueId(), computer.serverCert,
                            PlatformBinding.getCryptoProvider(PcView.this));
                    try {
                        if (httpConn.getPairState() == PairState.PAIRED) {
                            httpConn.unpair();
                            if (httpConn.getPairState() == PairState.NOT_PAIRED) {
                                message = getResources().getString(R.string.unpair_success);
                            }
                            else {
                                message = getResources().getString(R.string.unpair_fail);
                            }
                        }
                        else {
                            message = getResources().getString(R.string.unpair_error);
                        }
                    }
                    catch (NvHTTP.PinnedCertificateMismatchException e) {
                        // The host's certificate changed, so the pinned TLS check can no longer
                        // tell us the pair state. Unpair itself is a plain-HTTP command; send
                        // it rather than letting a stale pin lock the host out of the app.
                        httpConn.unpair();
                        message = getResources().getString(R.string.unpair_certificate_changed);
                    }
                } catch (UnknownHostException e) {
                    message = getResources().getString(R.string.error_unknown_host);
                } catch (FileNotFoundException e) {
                    message = getResources().getString(R.string.error_404);
                } catch (XmlPullParserException | IOException e) {
                    message = e.getMessage();
                    e.printStackTrace();
                }

                final String toastMessage = message;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        Toast.makeText(PcView.this, toastMessage, Toast.LENGTH_LONG).show();
                    }
                });
            }
        }).start();
    }

    private void doAppList(ComputerDetails computer, boolean newlyPaired, boolean showHiddenGames) {
        if (computer.state == ComputerDetails.State.OFFLINE) {
            Toast.makeText(PcView.this, getResources().getString(R.string.error_pc_offline), Toast.LENGTH_SHORT).show();
            return;
        }
        if (managerBinder == null) {
            Toast.makeText(PcView.this, getResources().getString(R.string.error_manager_not_running), Toast.LENGTH_LONG).show();
            return;
        }

        Intent i = new Intent(this, AppView.class);
        i.putExtra(AppView.NAME_EXTRA, computer.name);
        i.putExtra(AppView.UUID_EXTRA, computer.uuid);
        i.putExtra(AppView.NEW_PAIR_EXTRA, newlyPaired);
        i.putExtra(AppView.SHOW_HIDDEN_APPS_EXTRA, showHiddenGames);
        startActivity(i);
    }

    private void handleComputerContextAction(int itemId, int position) {
        final ComputerObject computer = (ComputerObject) pcGridAdapter.getItem(position);
        if (computer == null || computer.remotePlay || computer.details == null) {
            return;
        }
        switch (itemId) {
            case PAIR_ID:
                doPair(computer.details, null, null);
                return;

            case PAIR_ID_OTP:
                doOTPPair(computer.details);
                return;

            case PAIR_ID_CERTIFICATE_CHANGED:
                doPair(computer.details, null, null);
                return;

            case UNPAIR_ID:
                doUnpair(computer.details);
                return;

            case WOL_ID:
                doWakeOnLan(computer.details);
                return;

            case DELETE_ID:
                if (ActivityManager.isUserAMonkey()) {
                    LimeLog.info("Ignoring delete PC request from monkey");
                    return;
                }
                UiHelper.displayDeletePcConfirmationDialog(this, computer.details, new Runnable() {
                    @Override
                    public void run() {
                        if (managerBinder == null) {
                            Toast.makeText(PcView.this, getResources().getString(R.string.error_manager_not_running), Toast.LENGTH_LONG).show();
                            return;
                        }
                        removeComputer(computer.details);
                    }
                }, null);
                return;

            case FULL_APP_LIST_ID:
                doAppList(computer.details, false, true);
                return;

            case RESUME_ID:
                if (managerBinder == null) {
                    Toast.makeText(PcView.this, getResources().getString(R.string.error_manager_not_running), Toast.LENGTH_LONG).show();
                    return;
                }

                ServerHelper.doStart(this, new NvApp("app", null, computer.details.runningGameId, false),
                        computer.details, managerBinder,
                        PreferenceConfiguration.readPreferences(this).useVirtualDisplay,
                        false);
                return;

            case QUIT_ID:
                if (managerBinder == null) {
                    Toast.makeText(PcView.this, getResources().getString(R.string.error_manager_not_running), Toast.LENGTH_LONG).show();
                    return;
                }

                // Display a confirmation dialog first
                UiHelper.displayQuitConfirmationDialog(this, new Runnable() {
                    @Override
                    public void run() {
                        ServerHelper.doQuit(PcView.this, computer.details,
                                new NvApp("app", null, 0, false), managerBinder, null);
                    }
                }, null);
                return;

            case VIEW_DETAILS_ID:
                Dialog.displayDialog(PcView.this, getResources().getString(R.string.title_details), computer.details.toString(), false);
                return;

            case TEST_NETWORK_ID:
                ServerHelper.doNetworkTest(PcView.this);
                return;

            case GAMESTREAM_EOL_ID:
                HelpLauncher.launchGameStreamEolFaq(PcView.this);
                return;

            case OPEN_MANAGEMENT_PAGE_ID:
                String managementUrl = computer.guessManagementUrl();
                if (managementUrl == null) {
                    Toast.makeText(PcView.this, getResources().getString(R.string.pcview_error_no_management_url), Toast.LENGTH_LONG).show();
                } else {
                    HelpLauncher.launchUrl(PcView.this, managementUrl);
                }
                return;

            default:
                return;
        }
    }

    private void removeComputer(ComputerDetails details) {
        managerBinder.removeComputer(details);

        new DiskAssetLoader(this).deleteAssetsForComputer(details.uuid);

        // Delete hidden games preference value
        getSharedPreferences(AppView.HIDDEN_APPS_PREF_FILENAME, MODE_PRIVATE)
                .edit()
                .remove(details.uuid)
                .apply();

        for (int i = 0; i < pcGridAdapter.getCount(); i++) {
            ComputerObject computer = (ComputerObject) pcGridAdapter.getItem(i);

            if (computer == null || computer.remotePlay || computer.details == null) {
                continue;
            }
            if (details.equals(computer.details)) {
                // Disable or delete shortcuts referencing this PC
                shortcutHelper.disableComputerShortcut(details,
                        getResources().getString(R.string.scut_deleted_pc));

                pcGridAdapter.removeComputer(computer);
                pcGridAdapter.notifyDataSetChanged();

                if (pcGridAdapter.getCount() == 0) {
                    // Show the "Discovery in progress" view
                    noPcFoundLayout.setVisibility(View.VISIBLE);
                }

                break;
            }
        }
    }

    private void updateComputer(ComputerDetails details) {
        if (details == null || details.uuid == null) {
            return;
        }
        ComputerObject existingEntry = null;

        for (int i = 0; i < pcGridAdapter.getCount(); i++) {
            ComputerObject computer = (ComputerObject) pcGridAdapter.getItem(i);

            // Skip persistent Remote Play entries which have no ComputerDetails
            if (computer == null || computer.remotePlay || computer.details == null) {
                continue;
            }

            // Check if this is the same computer
            if (details.uuid.equals(computer.details.uuid)) {
                existingEntry = computer;
                break;
            }
        }

        if (existingEntry != null) {
            // Replace the information in the existing entry
            existingEntry.details = details;
        }
        else {
            // Add a new entry
            pcGridAdapter.addComputer(new ComputerObject(details));

            // Remove the "Discovery in progress" view
            noPcFoundLayout.setVisibility(View.INVISIBLE);
        }

        // Ensure the persistent "Remote Play" entry is present (always visible, even with no PCs).
        ensureRemotePlayEntry();

        // Notify the view that the data has changed
        pcGridAdapter.notifyDataSetChanged();
    }

    /**
     * Adds the persistent "Remote Play" grid entry so it is always visible,
     * even when no PCs are discovered.
     */
    private void ensureRemotePlayEntry() {
        // Avoid adding a duplicate entry across polling / resume cycles.
        boolean already = false;
        for (int i = 0; i < pcGridAdapter.getCount(); i++) {
            PcView.ComputerObject obj = (PcView.ComputerObject) pcGridAdapter.getItem(i);
            if (obj != null && obj.remotePlay) {
                already = true;
                break;
            }
        }
        if (!already) {
            pcGridAdapter.addRemotePlayEntry(PcView.ComputerObject.remotePlayEntry());
            pcGridAdapter.notifyDataSetChanged();
        }
    }

    @Override
    public int getAdapterFragmentLayoutId() {
        return R.layout.pc_grid_view;
    }

    @Override
    public void receiveAbsListView(AbsListView listView) {
        listView.setAdapter(pcGridAdapter);
        listView.setOnItemClickListener(new OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> arg0, View arg1, int pos,
                                    long id) {
                ComputerObject computer = (ComputerObject) pcGridAdapter.getItem(pos);
                if (computer.remotePlay) {
                    // Persistent "Remote Play" entry: offer Local (LAN) or Internet (PSN).
                    showRemotePlayChoiceDialog();
                    return;
                }
                if (computer.details.state == ComputerDetails.State.UNKNOWN ||
                    computer.details.state == ComputerDetails.State.OFFLINE) {
                    // Open the actions dialog if a PC is offline or refreshing
                    showComputerContextMenu(pos, arg1);
                } else if (computer.details.pairState != PairState.PAIRED) {
                    // Pair an unpaired machine by default
                    doPair(computer.details, null, null);
                } else {
                    doAppList(computer.details, false, false);
                }
            }
        });
        listView.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override
            public boolean onItemLongClick(AdapterView<?> parent, View view, int position, long id) {
                showComputerContextMenu(position, view);
                return true;
            }
        });
        UiHelper.applyStatusBarPadding(listView);
    }

    /**
     * Shows a small choice dialog when the persistent "Remote Play" entry is tapped:
     * "Local" (LAN discovery) or "Internet" (PSN / internet Remote Play).
     */
    private void showRemotePlayChoiceDialog() {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.remoteplay_title)
                .setItems(new CharSequence[] {
                        getString(R.string.remoteplay_local),
                        getString(R.string.remoteplay_internet)
                }, (dialog, which) -> {
                    if (which == 0) {
                        // Local (LAN) Remote Play
                        startActivity(new Intent(PcView.this,
                                com.limelight.remoteplay.RemotePlayLocalActivity.class));
                    } else {
                        // Internet (PSN) Remote Play
                        startActivity(new Intent(PcView.this,
                                RemotePlayInternetActivity.class));
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    public static class ComputerObject {
        public ComputerDetails details;
        /** When true, this grid entry is the persistent "Remote Play" option rather than a discovered PC. */
        public boolean remotePlay;

        public ComputerObject(ComputerDetails details) {
            if (details == null) {
                throw new IllegalArgumentException("details must not be null");
            }
            this.details = details;
        }

        /** Internal constructor for the persistent Remote Play entry (details may be null). */
        ComputerObject(ComputerDetails details, boolean remotePlay) {
            this.details = details;
            this.remotePlay = remotePlay;
        }

        /** Builds a persistent Remote Play grid entry. */
        public static ComputerObject remotePlayEntry() {
            return new ComputerObject(null, true);
        }

        @Override
        public String toString() {
            if (remotePlay) {
                return "Remote Play";
            }
            return details != null ? details.name : "Remote Play";
        }
        public String guessManagementUrl() {
            if (details == null || details.activeAddress == null) return null;
            return "https://" + details.activeAddress.address + ":" + (details.guessExternalPort() + 1);
        }
    }
}
