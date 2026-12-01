package com.example.smartgymtracker;

import static android.bluetooth.BluetoothGatt.GATT_SUCCESS;
import static android.bluetooth.BluetoothGattCharacteristic.PROPERTY_NOTIFY;
import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.os.HandlerCompat;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Scanner;
import java.util.UUID;

public class BluetoothHelper {
    private static BluetoothHelper bleHelp = null;
    public final BluetoothAdapter bluetoothAdapter;
    private final ScanSettings scanSettings;
    private BluetoothLeScanner scanner;
    private final boolean[] scanning = new boolean[2];
    public boolean[] shouldBeConnected = new boolean[2];
    private boolean[] isConnected = new boolean[2];
    private final Context appContext;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private WeakReference<BluetoothActivity> activityRef;
    private String activityClass;

    // Bluetooth objects for devices
    private final BluetoothDevice[] cachedDevices = new BluetoothDevice[2];
    private final ScanCallback[] scanCallbacks = new ScanCallback[2];
    private final BluetoothGatt[] btGatts = new BluetoothGatt[2];
    private final BluetoothGattCallback[] gattCallbacks = new BluetoothGattCallback[2];
    private final BluetoothGattCharacteristic[] characteristics = new BluetoothGattCharacteristic[2];
    private final String[] service_UUIDs = new String[2];
    private final String[] char_UUIDs = new String[2];

    // UUIDs
    private final String CCC_DESCRIPTOR_UUID = "00002902-0000-1000-8000-00805f9b34fb";
    private final String SERVICE_UUID_HR = "6e7a1001-5c3b-4f1e-9a2d-3b8c1f0e7a10";
    private final String SERVICE_UUID_REPS = "6e7a2001-5c3b-4f1e-9a2d-3b8c1f0e7a10";
    private final String DATA_CHARACTERISTIC_UUID_HR = "6e7a1002-5c3b-4f1e-9a2d-3b8c1f0e7a10";
    private final String DATA_CHARACTERISTIC_UUID_REPS = "6e7a2002-5c3b-4f1e-9a2d-3b8c1f0e7a10";

    public static BluetoothHelper getInstance(Context context, BluetoothActivity activity, String actClass){
        if(bleHelp == null)
            bleHelp = new BluetoothHelper(context);

        bleHelp.changeActivity(activity, actClass);
        return bleHelp;
    }
    private BluetoothHelper(Context context){
        appContext = context;
        BluetoothManager bluetoothManager = (BluetoothManager) context.getSystemService(Context.BLUETOOTH_SERVICE);
        bluetoothAdapter = bluetoothManager.getAdapter();

        service_UUIDs[0] = SERVICE_UUID_HR;
        service_UUIDs[1] = SERVICE_UUID_REPS;
        char_UUIDs[0] = DATA_CHARACTERISTIC_UUID_HR;
        char_UUIDs[1] = DATA_CHARACTERISTIC_UUID_REPS;

        // Null if the phone has no Bluetooth (emulator) or Bluetooth is off
        scanner = (bluetoothAdapter != null) ? bluetoothAdapter.getBluetoothLeScanner() : null;
        scanning[0] = false;
        scanning[1] = false;

        isConnected[0] = false;
        isConnected[1] = false;
        shouldBeConnected[0] = false;
        shouldBeConnected[1] = false;

        scanSettings = new ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                // FIRST_MATCH needs hardware support many phones don't have (scan fails silently)
                .setReportDelay(0L)
                .build();

        scanCallbacks[0] = new ScanCallback() {
            @Override
            public void onScanResult(int callbackType, ScanResult result) {
                if (!hasPermission(Manifest.permission.BLUETOOTH_SCAN)) {
                    return;
                }
                safeStopScan(0);
                scanning[0] = false;
                handler.removeCallbacksAndMessages(service_UUIDs[0]);

                if (btGatts[0] != null) return;   // already connecting/connected
                BluetoothDevice esp32 = result.getDevice();
                Log.i("BluetoothHelper", "Found " + esp32.getAddress() + ", connecting");
                sendStatus("Heart Rate Tracker found, connecting...");
                btGatts[0] = esp32.connectGatt(appContext, false, gattCallbacks[0], BluetoothDevice.TRANSPORT_LE);
            }
            @Override
            public void onScanFailed(int errorCode) {
                Log.e("BluetoothHelper", "Scan failed, error " + errorCode);
                sendStatus("Bluetooth scan failed (error " + errorCode + ")");
                scanning[0] = false;
            }
        };

        scanCallbacks[1] = new ScanCallback() {
            @Override
            public void onScanResult(int callbackType, ScanResult result) {
                if (!hasPermission(Manifest.permission.BLUETOOTH_SCAN)) {
                    return;
                }
                safeStopScan(1);
                scanning[1] = false;
                handler.removeCallbacksAndMessages(service_UUIDs[1]);

                if (btGatts[1] != null) return;   // already connecting/connected
                BluetoothDevice esp32 = result.getDevice();
                Log.i("BluetoothHelper", "Found " + esp32.getAddress() + ", connecting");
                sendStatus("Rep Tracker found, connecting...");
                btGatts[1] = esp32.connectGatt(appContext, false, gattCallbacks[1], BluetoothDevice.TRANSPORT_LE);
            }
            @Override
            public void onScanFailed(int errorCode) {
                Log.e("BluetoothHelper", "Scan failed, error " + errorCode);
                sendStatus("Bluetooth scan failed (error " + errorCode + ")");
                scanning[1] = false;
            }
        };

        gattCallbacks[0] = new BluetoothGattCallback() {
            @Override
            public void onConnectionStateChange(BluetoothGatt gatt, int status, int newState) {
                Log.i("BluetoothHelper", "Connection state " + newState + ", status " + status);
                handler.removeCallbacksAndMessages(service_UUIDs[0]);
                if (status == GATT_SUCCESS) {
                    if (newState == BluetoothProfile.STATE_CONNECTED) {
                        if (!hasPermission(Manifest.permission.BLUETOOTH_CONNECT)) {
                            return;
                        }
                        sendStatus("Connected to Heart Rate Tracker");
                        sendConnection(0,true);
                        shouldBeConnected[0] = true;
                        isConnected[0] = true;
                        gatt.discoverServices();

                    } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                        gatt.close();
                        isConnected[0] = false;
                        btGatts[0] = null;
                        sendConnection(0,false);
                        sendStatus("Heart Rate Tracker disconnected");
                    }
                } else {
                    // status 133 etc. is common on the first try: close and scan again
                    Log.e("BluetoothHelper", "Error connecting to the HR board, status " + status);
                    gatt.close();
                    cachedDevices[0] = null;
                    isConnected[0] = false;
                    btGatts[0] = null;
                    sendConnection(0,false);
                    sendStatus("Heart Rate Tracker has been disconnected. Trying to reconnect...");
                    handler.postDelayed(() -> connectToESP32(0), 1000);
                }
            }

            @Override
            public void onServicesDiscovered(BluetoothGatt gatt, int status) {
                if (status == GATT_SUCCESS) {
                    List<BluetoothGattService> services = gatt.getServices();
                    BluetoothGattCharacteristic characteristic = null;
                    for(int i = 0; i<services.size(); i++){
                        if (services.get(i).getUuid().equals(UUID.fromString(service_UUIDs[0]))){
                            characteristic = services.get(i).getCharacteristic(UUID.fromString(char_UUIDs[0]));
                        }
                    }
                    if (characteristic!=null) {
                        characteristics[0] = characteristic;
                        if (activityClass.equals("SetDetailsActivity")) {
                            turnOnNotifications(0);
                        }
                        cachedDevices[0] = gatt.getDevice();
                    }
                    else
                        sendStatus("Heart Rate Tracker service not found");

                    // Also when a set is running: a tracker that reconnects in the middle of a set keeps sending
                    if("MainActivity".equals(activityClass) || "SetDetailsActivity".equals(activityClass))
                        turnOnNotifications(0);

                } else {
                    Log.e("BluetoothHelper", "Service discovery failed");
                    if (!hasPermission(Manifest.permission.BLUETOOTH_CONNECT)) {
                        return;
                    }
                    gatt.disconnect();
                }
            }
            // Android 12 and lower only call this older version
            @Override
            @SuppressWarnings("deprecation")
            public void onCharacteristicChanged(BluetoothGatt gatt, BluetoothGattCharacteristic characteristic) {
                sendHeartRateToActivity(characteristic.getValue());
            }

            @Override
            public void onCharacteristicChanged(@NonNull BluetoothGatt gatt, @NonNull BluetoothGattCharacteristic characteristic, @NonNull byte[] value) {
                sendHeartRateToActivity(value);
            }
        };


        gattCallbacks[1] = new BluetoothGattCallback() {
            @Override
            public void onConnectionStateChange(BluetoothGatt gatt, int status, int newState) {
                Log.i("BluetoothHelper", "Connection state " + newState + ", status " + status);
                handler.removeCallbacksAndMessages(service_UUIDs[1]);
                if (status == GATT_SUCCESS) {
                    if (newState == BluetoothProfile.STATE_CONNECTED) {
                        if (!hasPermission(Manifest.permission.BLUETOOTH_CONNECT)) {
                            return;
                        }
                        sendStatus("Connected to Rep Tracker");
                        sendConnection(1,true);
                        shouldBeConnected[1] = true;
                        isConnected[1] = true;
                        // 22-byte rep packet; the bigger MTU is kept for future packet types. Services are discovered in onMtuChanged
                        if (!gatt.requestMtu(64)) {
                            gatt.discoverServices();
                        }
                    } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                        gatt.close();
                        btGatts[1] = null;
                        sendConnection(1,false);
                        isConnected[1] = false;
                        sendStatus("Rep Tracker disconnected");
                    }
                } else {
                    // status 133 etc. is common on the first try: close and scan again
                    Log.e("BluetoothHelper", "Error connecting to the rep tracker board, status " + status);
                    gatt.close();
                    cachedDevices[1] = null;
                    btGatts[1] = null;
                    isConnected[1] = false;
                    sendConnection(1,false);
                    sendStatus("Rep Tracker has been disconnected. Trying to reconnect...");
                    handler.postDelayed(() -> connectToESP32(1), 1000);
                }
            }

            @Override
            public void onMtuChanged(BluetoothGatt gatt, int mtu, int status) {
                Log.i("BluetoothHelper", "MTU " + mtu + ", status " + status);
                if (!hasPermission(Manifest.permission.BLUETOOTH_CONNECT)) {
                    return;
                }
                gatt.discoverServices();
            }

            @Override
            public void onServicesDiscovered(BluetoothGatt gatt, int status) {
                if (status == GATT_SUCCESS) {
                    List<BluetoothGattService> services = gatt.getServices();
                    BluetoothGattCharacteristic characteristic = null;
                    for(int i = 0; i<services.size(); i++){
                        if (services.get(i).getUuid().equals(UUID.fromString(service_UUIDs[1]))){
                            characteristic = services.get(i).getCharacteristic(UUID.fromString(char_UUIDs[1]));
                        }
                    }
                    if (characteristic!=null) {
                        characteristics[1] = characteristic;
                        if (activityClass.equals("SetDetailsActivity")) {
                            turnOnNotifications(1);
                        }
                        cachedDevices[1] = gatt.getDevice();
                    }
                    else
                        sendStatus("Rep Tracker service not found");

                    if("MainActivity".equals(activityClass) || "SetDetailsActivity".equals(activityClass))
                        turnOnNotifications(1);

                } else {
                    Log.e("BluetoothHelper", "Service discovery failed");
                    if (!hasPermission(Manifest.permission.BLUETOOTH_CONNECT)) {
                        return;
                    }
                    gatt.disconnect();
                }
            }
            // Android 12 and lower only call this older version
            @Override
            @SuppressWarnings("deprecation")
            public void onCharacteristicChanged(BluetoothGatt gatt, BluetoothGattCharacteristic characteristic) {
                sendRepsToActivity(characteristic.getValue());
            }

            @Override
            public void onCharacteristicChanged(@NonNull BluetoothGatt gatt, @NonNull BluetoothGattCharacteristic characteristic, @NonNull byte[] value) {
                sendRepsToActivity(value);
            }
        };
    }
    public boolean isBluetoothSupported() {
        return bluetoothAdapter != null;
    }
    public boolean isBluetoothEnabled() {
        return bluetoothAdapter != null && bluetoothAdapter.isEnabled();
    }

    public void connectToESP32(int deviceNum) {    // deviceNum: 0 for HR, 1 for Rep counter
        String trackerType;
        if(deviceNum == 0)
            trackerType = "Heart Rate";
        else
            trackerType = "Rep";

        if (cachedDevices[deviceNum] != null) {
            Log.i("BluetoothHelper", "Reconnecting directly to cached device...");
            sendStatus("Connecting to " + trackerType + " tracker...");
            btGatts[deviceNum] = cachedDevices[deviceNum].connectGatt(
                    appContext, false, gattCallbacks[deviceNum], BluetoothDevice.TRANSPORT_LE);

            // Cancel direct connect after 5 seconds if the device is off or out of range
            HandlerCompat.postDelayed(handler, () -> {
                if (!isConnected[deviceNum] && btGatts[deviceNum] != null) {
                    Log.w("BluetoothHelper", trackerType + " direct connect timed out");
                    if (hasPermission(Manifest.permission.BLUETOOTH_CONNECT)) {
                        try {
                            btGatts[deviceNum].disconnect();
                            handler.postDelayed(btGatts[deviceNum]::close, 300);
                        } catch (Exception ignored) {}
                    }
                    btGatts[deviceNum] = null;
                    cachedDevices[deviceNum] = null; // Clear cache so next tap runs a fresh scan
                    sendStatus(trackerType + " Tracker not responding. Is it turned on?");
                    new Handler(Looper.getMainLooper()).postDelayed(() -> {
                        DeviceState.connecting = false;
                    }, 250);
                }
            }, service_UUIDs[deviceNum], 5000);
            return;
        }

        List<ScanFilter> filters = new ArrayList<>();
        String service_UUID = service_UUIDs[deviceNum];

        filters.add(new ScanFilter.Builder().setServiceUuid(new ParcelUuid(UUID.fromString(service_UUID))).build());
        if (!hasPermission(Manifest.permission.BLUETOOTH_SCAN)) {
            Log.e("BluetoothHelper", "BLUETOOTH_SCAN permission missing");
            sendStatus("Bluetooth permission missing");
            return;
        }
        if (btGatts[deviceNum] != null) return;   // already connected
        if (scanner == null && bluetoothAdapter != null) {
            scanner = bluetoothAdapter.getBluetoothLeScanner();
        }
        if (scanner == null || !isBluetoothEnabled()) {
            Log.e("BluetoothHelper", "Bluetooth is off, cannot scan");
            sendStatus("Bluetooth is off");
            return;
        }

        if (!scanning[deviceNum]) {

            // Stops scanning after 10 seconds
            HandlerCompat.postDelayed(handler, new Runnable() {
                @Override
                public void run() {
                    scanning[deviceNum] = false;
                    if (!hasPermission(Manifest.permission.BLUETOOTH_SCAN)) {
                        Log.e("BluetoothHelper", "BLUETOOTH_SCAN permission missing");
                        return;
                    }
                    safeStopScan(deviceNum);
                    sendStatus(trackerType + " Tracker not found. Is the device turned on?");
                    new Handler(Looper.getMainLooper()).postDelayed(() -> {
                        DeviceState.connecting = false;
                    }, 500);
                }
            }, service_UUID,10000);

            scanning[deviceNum] = true;
            sendStatus("Searching for " + trackerType + " Tracker...");
            try {
                scanner.startScan(filters, scanSettings, scanCallbacks[deviceNum]);
            } catch (Exception e) {
                // Bluetooth was turned off at the same moment
                Log.e("BluetoothHelper", "Could not start the scan", e);
                scanning[deviceNum] = false;
                handler.removeCallbacksAndMessages(service_UUID);
            }
        } else {
            scanning[deviceNum] = false;
            safeStopScan(deviceNum);
        }
    }

    private void setCharacteristicNotification(int deviceNum, BluetoothGattCharacteristic characteristic, boolean enable) {
        if (btGatts[deviceNum] == null) {
            Log.w("BluetoothHelper", "BluetoothGatt not initialized");
            return;
        }
        if(characteristic == null) {
            Log.e("BluetoothHelper", "Characteristic is null");
            return;
        }
        if ((characteristic.getProperties() & PROPERTY_NOTIFY) == 0) {
            Log.e("BluetoothHelper", "Characteristic doesn't support notifications");
            return;
        }

        if (!hasPermission(Manifest.permission.BLUETOOTH_CONNECT)) {
            return;
        }

        byte[] desc_value;

        if(enable)
            desc_value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE;
        else {
            desc_value = BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE;
        }

        try {
            btGatts[deviceNum].setCharacteristicNotification(characteristic, enable);

            BluetoothGattDescriptor descriptor = characteristic.getDescriptor(UUID.fromString(CCC_DESCRIPTOR_UUID));
            if (descriptor == null) {
                Log.e("BluetoothHelper", "Notification descriptor missing");
                return;
            }
            descriptor.setValue(desc_value);
            btGatts[deviceNum].writeDescriptor(descriptor);
        } catch (Exception e) {
            // The tracker disconnected at the same moment
            Log.e("BluetoothHelper", "Could not change notifications", e);
        }
    }

    // Stop scanning and drop the connection (call from MainActivity.onDestroy)
    public void disconnect(int deviceNum) { // deviceNum 0 for hr, 1 for repcount
        handler.removeCallbacksAndMessages(service_UUIDs[deviceNum]);
        shouldBeConnected[deviceNum] = false;
        if (!hasPermission(Manifest.permission.BLUETOOTH_CONNECT)
                || !hasPermission(Manifest.permission.BLUETOOTH_SCAN)) {
            return;
        }
        if (scanning[deviceNum]) {
            safeStopScan(deviceNum);
            scanning[deviceNum] = false;
        }
        if (btGatts[deviceNum] != null) {
            try {
                btGatts[deviceNum].disconnect();
                handler.postDelayed(btGatts[deviceNum]::close, 300);
            } catch (Exception e) {
                Log.e("BluetoothHelper", "Error while disconnecting", e);
            }
            btGatts[deviceNum] = null;
        }

        sendConnection(deviceNum,false);
    }

    // Stopping a scan throws if Bluetooth was just turned off
    private void safeStopScan(int deviceNum) {
        if (scanner == null || !hasPermission(Manifest.permission.BLUETOOTH_SCAN)) {
            return;
        }
        try {
            scanner.stopScan(scanCallbacks[deviceNum]);
        } catch (Exception e) {
            Log.e("BluetoothHelper", "Could not stop the scan", e);
        }
    }

    // BLUETOOTH_SCAN / BLUETOOTH_CONNECT only exist on Android 12+; older phones use location instead
    private boolean hasPermission(String permission) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S
                && (permission.equals(Manifest.permission.BLUETOOTH_SCAN) || permission.equals(Manifest.permission.BLUETOOTH_CONNECT))) {
            return ActivityCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        }
        return ActivityCompat.checkSelfPermission(appContext, permission) == PackageManager.PERMISSION_GRANTED;
    }

    // Shows a short status message on the screen
    private void sendStatus(String text) {
        final BluetoothActivity activity = activityRef == null ? null : activityRef.get();
        if (activity != null && !activity.isFinishing() && !activity.isDestroyed()) {
            activity.runOnUiThread(() -> activity.showStatus(text));
        }
    }

    private void sendConnection(int deviceNum, boolean connected){
        // Keep the connection state right even when no Bluetooth page is open
        if (deviceNum == 0) {
            DeviceState.heartConnected = connected;
        } else if (deviceNum == 1) {
            DeviceState.motionConnected = connected;
        }
        final BluetoothActivity activity = activityRef == null ? null : activityRef.get();
        if (activity != null && !activity.isFinishing() && !activity.isDestroyed()) {
            activity.runOnUiThread(() -> activity.showConnection(deviceNum, connected));
        }
    }

    private void sendRepsToActivity(byte[] value) {
        final BluetoothActivity activity = activityRef.get();

        if (activity != null && !activity.isFinishing() && !activity.isDestroyed()) {

            // Critical: Move from the background BLE thread to the UI Main Thread
            activity.runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    // CALL YOUR MAIN ACTIVITY FUNCTION HERE
                    activity.onNotifiedReps(value);
                }
            });
        }
    }

    private void sendHeartRateToActivity(byte[] value) {
        final BluetoothActivity activity = activityRef.get();

        if (activity != null && !activity.isFinishing() && !activity.isDestroyed()) {

            // Critical: Move from the background BLE thread to the UI Main Thread
            activity.runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    // CALL YOUR MAIN ACTIVITY FUNCTION HERE
                    activity.onNotifiedHeartRate(value);
                }
            });
        }
    }

    public boolean isConnected(int deviceNum){
        return btGatts[deviceNum] != null && isConnected[deviceNum];
    }

    public void turnOnNotifications(int deviceNum){
        setCharacteristicNotification(deviceNum, characteristics[deviceNum], true);
    }
    public void turnOffNotifications(int deviceNum){
        setCharacteristicNotification(deviceNum, characteristics[deviceNum], false);
    }

    public void changeActivity(BluetoothActivity activity, String actClass){
        activityRef = new WeakReference<>(activity);
        activityClass = actClass;
    }
}