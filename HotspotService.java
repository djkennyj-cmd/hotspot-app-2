package com.carhotspot.autojoin;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.net.wifi.ScanResult;
import android.net.wifi.SupplicantState;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;

import java.util.List;

/**
 * Foreground service that keeps the head unit joined to the iPhone's Personal Hotspot.
 *
 * Loop: make sure Wi-Fi is on -> make sure the hotspot is saved -> when it's visible
 * and we're not on it, connect. Checks every 4 s for ~1 minute after any wake-up event
 * (boot, screen on, Bluetooth connect, app opened), then every 15 s, and every 30 s
 * once connected. Also reacts to the system's own Wi-Fi scan results.
 */
public class HotspotService extends Service {

    static final String CHANNEL = "hotspot";
    static final int NOTIF_ID = 1;
    static volatile String lastStatus = "Not running";

    /** Don't re-issue a connect while a previous attempt may still be in progress. */
    private static final long CONNECT_COOLDOWN_MS = 20_000;
    /** Android throttles app-requested scans; don't waste the quota. */
    private static final long SCAN_INTERVAL_MS = 30_000;

    private Handler handler;
    private WifiManager wifi;
    private PowerManager.WakeLock wakeLock;
    private int fastChecksLeft = 0;
    private String shownStatus = "";
    private int cachedNetId = -1;
    private String cachedFor = null;
    private long lastConnectAt = 0;
    private long lastScanAt = 0;
    private boolean othersReEnabled = true;

    public static void start(Context c, String reason) {
        Intent i = new Intent(c, HotspotService.class).putExtra("reason", reason);
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
        else c.startService(i);
    }

    public static void stop(Context c) {
        c.stopService(new Intent(c, HotspotService.class));
        lastStatus = "Stopped";
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            boolean connected = check();
            long delay;
            if (connected) { delay = 30_000; fastChecksLeft = 0; }
            else if (fastChecksLeft > 0) { fastChecksLeft--; delay = 4_000; }
            else delay = 15_000;
            handler.postDelayed(this, delay);
        }
    };

    private final BroadcastReceiver events = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent intent) {
            String a = intent.getAction();
            if (WifiManager.SCAN_RESULTS_AVAILABLE_ACTION.equals(a)) {
                check();          // fresh results: maybe the hotspot just appeared
            } else if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(a)) {
                UsbTether.forget();
                burst();
            } else if (UsbTether.ACTION_PERMISSION.equals(a)) {
                UsbDevice d = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                if (d != null && intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) {
                    UsbTether.switchToTethering(HotspotService.this, d, true);
                }
                burst();
            } else {
                burst();          // screen on, Bluetooth connect, etc.
            }
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        handler = new Handler(Looper.getMainLooper());
        wifi = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);

        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Hotspot connection",
                    NotificationManager.IMPORTANCE_LOW);
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).createNotificationChannel(ch);
        }
        startForeground(NOTIF_ID, buildNotification("Starting…"));

        // Held only briefly during wake-up bursts, never permanently: a permanent wake
        // lock can stop the head unit from sleeping and drain the car battery.
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "hotspot:burst");
        wakeLock.setReferenceCounted(false);

        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_SCREEN_ON);
        f.addAction(Intent.ACTION_USER_PRESENT);
        f.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
        f.addAction(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION);
        f.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        f.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        f.addAction(UsbTether.ACTION_PERMISSION);
        registerReceiver(events, f);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        startForeground(NOTIF_ID, buildNotification(lastStatus));
        if (!Prefs.enabled(this)) { stopSelf(); return START_NOT_STICKY; }
        burst();
        return START_STICKY;
    }

    private void burst() {
        fastChecksLeft = 15;              // ~1 minute of checks every 4 s
        lastScanAt = 0;                   // allow an immediate scan
        lastConnectAt = 0;                // and an immediate connect attempt
        wakeLock.acquire(70_000);         // auto-releases after the burst
        handler.removeCallbacks(tick);
        handler.post(tick);
    }

    /** @return true if currently connected to the hotspot. */
    private boolean check() {
        // USB cable first (if turned on): it's faster and charges the phone. Wi-Fi is the fallback.
        if (Prefs.useUsb(this)) {
            String link = UsbTether.linkUp();
            if (link != null) { setStatus("Connected over USB cable"); return true; }
            UsbDevice d = UsbTether.findIphone(this);
            if (d != null && UsbTether.driver() != UsbTether.Driver.MISSING) {
                if (!UsbTether.hasPermission(this, d)) UsbTether.askPermission(this, d, false);
                else UsbTether.switchToTethering(this, d, false);
            }
        }

        String target = Prefs.ssid(this);
        if (target.isEmpty()) {
            setStatus(Prefs.useUsb(this) ? "Waiting for iPhone on USB (no Wi-Fi hotspot set)"
                                         : "Open the app and choose your iPhone hotspot");
            return false;
        }

        if (!wifi.isWifiEnabled()) {
            if (wifi.getWifiState() != WifiManager.WIFI_STATE_ENABLING) wifi.setWifiEnabled(true);
            setStatus("Turning Wi-Fi on…");
            return false;
        }

        int netId = ensureNetworkSaved(target, Prefs.password(this));
        if (netId == -1) {
            setStatus("Couldn't save \"" + target + "\" — check the name and password in the app");
            return false;
        }

        WifiInfo info = wifi.getConnectionInfo();
        SupplicantState state = info == null ? SupplicantState.DISCONNECTED : info.getSupplicantState();
        int currentId = info == null ? -1 : info.getNetworkId();
        // SSID reads as "<unknown ssid>" when Location is off, so compare network IDs too.
        String currentSsid = info == null ? "" : unquote(info.getSSID());
        boolean onTarget = currentId != -1 && (currentId == netId || target.equals(currentSsid));

        if (onTarget && state == SupplicantState.COMPLETED) {
            reEnableOtherNetworks(netId);
            setStatus("Connected to " + target);
            return true;
        }
        if (onTarget && isConnecting(state)) {
            setStatus("Connecting to " + target + "…");
            return false;
        }
        if (currentId != -1 && !onTarget && state == SupplicantState.COMPLETED
                && !Prefs.preferOverOtherWifi(this)) {
            String name = currentSsid.isEmpty() ? "another network" : currentSsid;
            setStatus("On " + name + " — not switching (see setting in app)");
            return false;
        }

        long now = SystemClock.elapsedRealtime();
        if (now - lastScanAt > SCAN_INTERVAL_MS) {
            lastScanAt = now;
            try { wifi.startScan(); } catch (Exception ignored) { }
        }

        if (!isVisible(target)) {
            setStatus("Waiting for \"" + target + "\" — turn on Personal Hotspot on the iPhone");
            return false;
        }

        if (now - lastConnectAt < CONNECT_COOLDOWN_MS) return false;  // give the last try time
        lastConnectAt = now;
        othersReEnabled = false;
        wifi.enableNetwork(netId, true);
        wifi.reconnect();
        setStatus("Connecting to " + target + "…");
        return false;
    }

    private static boolean isConnecting(SupplicantState s) {
        return s == SupplicantState.AUTHENTICATING || s == SupplicantState.ASSOCIATING
                || s == SupplicantState.ASSOCIATED || s == SupplicantState.FOUR_WAY_HANDSHAKE
                || s == SupplicantState.GROUP_HANDSHAKE;
    }

    /**
     * enableNetwork(id, true) disables every other saved network on older Android, which
     * would stop the unit auto-joining home Wi-Fi forever. Undo that once connected.
     */
    private void reEnableOtherNetworks(int ourId) {
        if (othersReEnabled) return;
        othersReEnabled = true;
        try {
            List<WifiConfiguration> saved = wifi.getConfiguredNetworks();
            if (saved == null) return;
            for (WifiConfiguration c : saved) {
                if (c.networkId != ourId) wifi.enableNetwork(c.networkId, false);
            }
        } catch (SecurityException ignored) { }
    }

    private boolean isVisible(String ssid) {
        try {
            List<ScanResult> results = wifi.getScanResults();
            if (results == null) return false;
            for (ScanResult r : results) if (ssid.equals(r.SSID)) return true;
        } catch (SecurityException e) {
            setStatus("Location permission needed — open the app");
        }
        return false;
    }

    /**
     * Returns the saved network ID for the hotspot, adding it if needed. When the user
     * has just changed the name/password in the app, the old entry is replaced so a
     * corrected password actually takes effect.
     */
    private int ensureNetworkSaved(String ssid, String password) {
        boolean dirty = Prefs.consumeConfigChanged(this);
        if (!dirty && cachedNetId != -1 && ssid.equals(cachedFor)) return cachedNetId;

        String quoted = "\"" + ssid + "\"";
        int existing = -1;
        try {
            List<WifiConfiguration> saved = wifi.getConfiguredNetworks();
            if (saved != null) {
                for (WifiConfiguration c : saved) {
                    if (!quoted.equals(c.SSID)) continue;
                    // Settings changed: drop the old entry (only works for ones this app made).
                    if (dirty && wifi.removeNetwork(c.networkId)) continue;
                    existing = c.networkId;
                }
            }
        } catch (SecurityException ignored) { }

        int id;
        if (existing != -1) {
            id = existing;
            if (dirty) {           // saved by the system, can't remove — try updating it
                WifiConfiguration upd = buildConfig(ssid, password);
                upd.networkId = existing;
                wifi.updateNetwork(upd);
            }
        } else {
            id = wifi.addNetwork(buildConfig(ssid, password));
        }
        if (id != -1) wifi.saveConfiguration();
        cachedNetId = id;
        cachedFor = ssid;
        return id;
    }

    private static WifiConfiguration buildConfig(String ssid, String password) {
        WifiConfiguration c = new WifiConfiguration();
        c.SSID = "\"" + ssid + "\"";
        if (password == null || password.isEmpty()) {
            c.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE);
        } else {
            c.preSharedKey = "\"" + password + "\"";
            c.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.WPA_PSK);
        }
        return c;
    }

    static String unquote(String s) {
        if (s == null || "<unknown ssid>".equals(s)) return "";
        if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) return s.substring(1, s.length() - 1);
        return s;
    }

    private void setStatus(String s) {
        lastStatus = s;
        if (!s.equals(shownStatus)) {
            shownStatus = s;
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE))
                    .notify(NOTIF_ID, buildNotification(s));
        }
    }

    private Notification buildNotification(String text) {
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        return b.setContentTitle("iPhone Hotspot")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.stat_notify_sync_noanim)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }

    @Override public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        try { unregisterReceiver(events); } catch (Exception ignored) { }
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
