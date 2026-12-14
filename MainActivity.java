package com.carhotspot.autojoin;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.location.LocationManager;
import android.net.Uri;
import android.net.wifi.ScanResult;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

/** One-screen setup: pick the iPhone hotspot, enter its password, start auto-join. */
public class MainActivity extends Activity {

    private EditText ssidField, passField;
    private CheckBox preferBox, usbBox;
    private TextView statusView, hintView;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            statusView.setText(HotspotService.lastStatus);
            hintView.setText(buildHints());
            ui.postDelayed(this, 1500);
        }
    };

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        int pad = dp(20);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(pad, pad, pad, pad);

        col.addView(label("iPhone Hotspot Auto-Join", 26, true));

        statusView = label("", 20, true);
        statusView.setPadding(0, dp(12), 0, dp(4));
        col.addView(statusView);
        hintView = label("", 15, false);
        col.addView(hintView);

        col.addView(label("\nHotspot name (as shown in Wi-Fi list)", 16, false));
        LinearLayout row = new LinearLayout(this);
        ssidField = new EditText(this);
        ssidField.setSingleLine(true);
        ssidField.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        ssidField.setText(Prefs.ssid(this));
        row.addView(ssidField, new LinearLayout.LayoutParams(0, -2, 1));
        Button pick = button("Pick nearby");
        pick.setOnClickListener(v -> pickNearby());
        row.addView(pick);
        col.addView(row);

        col.addView(label("Hotspot password", 16, false));
        passField = new EditText(this);
        passField.setSingleLine(true);
        passField.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        passField.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        passField.setText(Prefs.password(this));
        col.addView(passField);

        preferBox = new CheckBox(this);
        preferBox.setText("Switch to iPhone even when on another Wi-Fi (e.g. home)");
        preferBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        preferBox.setChecked(Prefs.preferOverOtherWifi(this));
        col.addView(preferBox);

        usbBox = new CheckBox(this);
        usbBox.setText("Also use USB cable when the iPhone is plugged in (experimental)");
        usbBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        usbBox.setChecked(Prefs.useUsb(this));
        usbBox.setOnCheckedChangeListener((v, on) -> {
            Prefs.setUseUsb(this, on);
            if (Prefs.enabled(this)) HotspotService.start(this, "usb_toggled");
        });
        col.addView(usbBox);

        Button save = button("Save & start auto-join");
        save.setOnClickListener(v -> saveAndStart());
        col.addView(save, fullWidth());

        Button usbTest = button("Test USB connection");
        usbTest.setOnClickListener(v -> testUsb());
        col.addView(usbTest, fullWidth());

        Button battery = button("Keep running in background");
        battery.setOnClickListener(v -> askBatteryExemption());
        col.addView(battery, fullWidth());

        Button stop = button("Stop auto-join");
        stop.setOnClickListener(v -> {
            Prefs.setEnabled(this, false);
            HotspotService.stop(this);
        });
        col.addView(stop, fullWidth());

        ScrollView scroll = new ScrollView(this);
        scroll.addView(col);
        setContentView(scroll);

        askLocationPermission();
        if (Prefs.enabled(this)) HotspotService.start(this, "app_opened");
    }

    @Override protected void onResume() { super.onResume(); ui.post(refresh); }
    @Override protected void onPause() { ui.removeCallbacks(refresh); super.onPause(); }

    private void saveAndStart() {
        String ssid = ssidField.getText().toString().trim();
        String pass = passField.getText().toString();
        boolean usbOnly = ssid.isEmpty() && usbBox.isChecked();
        if (ssid.isEmpty() && !usbOnly) { toast("Enter or pick the hotspot name first"); return; }
        if (!usbOnly && pass.length() < 8) { toast("iPhone hotspot passwords are at least 8 characters"); return; }
        Prefs.save(this, ssid, pass, preferBox.isChecked());
        HotspotService.start(this, "saved");
        toast(usbOnly ? "Auto-join on for USB cable" : "Auto-join on for \"" + ssid + "\"");
    }

    private void pickNearby() {
        if (!hasLocation()) { askLocationPermission(); return; }
        WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        if (!wm.isWifiEnabled()) wm.setWifiEnabled(true);
        try { wm.startScan(); } catch (Exception ignored) { }
        toast("Scanning for networks…");
        // Scan results take a few seconds to arrive; show the list after a short wait.
        ui.postDelayed(() -> showNetworkList(wm), 4000);
    }

    private void showNetworkList(WifiManager wm) {
        if (isFinishing()) return;
        TreeSet<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        List<ScanResult> results = null;
        try { results = wm.getScanResults(); } catch (SecurityException ignored) { }
        if (results != null) for (ScanResult r : results) if (r.SSID != null && !r.SSID.isEmpty()) names.add(r.SSID);
        if (names.isEmpty()) {
            toast("No networks found. Make sure Location is on and the iPhone's Personal Hotspot screen is open, then try again.");
            return;
        }
        final String[] items = new ArrayList<>(names).toArray(new String[0]);
        new AlertDialog.Builder(this)
                .setTitle("Choose your iPhone hotspot")
                .setItems(items, (d, which) -> ssidField.setText(items[which]))
                .show();
    }

    /** Tries the USB connection now and shows a plain yes/no report. */
    private void testUsb() {
        android.hardware.usb.UsbDevice d = UsbTether.findIphone(this);
        if (d != null) {
            if (!UsbTether.hasPermission(this, d)) {
                UsbTether.askPermission(this, d, true);
                toast("Tap OK on the prompt to let the app use the iPhone, then test again");
                return;
            }
            UsbTether.switchToTethering(this, d, false);
        }
        toast("Checking USB…");
        // Give the iPhone and the system a few seconds to bring the connection up.
        ui.postDelayed(() -> {
            if (isFinishing()) return;
            new AlertDialog.Builder(this)
                    .setTitle("USB connection test")
                    .setMessage(UsbTether.report(this))
                    .setPositiveButton("OK", null)
                    .setNeutralButton("Test again", (dlg, w) -> testUsb())
                    .show();
        }, 5000);
    }

    private String buildHints() {
        StringBuilder sb = new StringBuilder();
        if (!hasLocation()) sb.append("• Location permission is needed to see Wi-Fi networks.\n");
        LocationManager lm = (LocationManager) getSystemService(LOCATION_SERVICE);
        boolean locOn = lm != null && (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)
                || lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER));
        if (!locOn) sb.append("• Turn Location/GPS on in system settings (Android needs it for Wi-Fi scans).\n");
        if (Build.VERSION.SDK_INT >= 23) {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (!pm.isIgnoringBatteryOptimizations(getPackageName()))
                sb.append("• Tap \"Keep running in background\" so the unit doesn't kill the app.\n");
        }
        return sb.toString();
    }

    private void askBatteryExemption() {
        if (Build.VERSION.SDK_INT < 23) { toast("Not needed on this Android version"); return; }
        try {
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName())));
        } catch (Exception e) {
            try { startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)); }
            catch (Exception e2) { toast("This head unit has no battery-optimization setting — that's fine"); }
        }
    }

    private boolean hasLocation() {
        return Build.VERSION.SDK_INT < 23
                || checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private void askLocationPermission() {
        if (!hasLocation() && Build.VERSION.SDK_INT >= 23) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION}, 1);
        }
    }

    // --- small UI helpers ---
    private TextView label(String text, int sp, boolean bold) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }
    private Button button(String text) {
        Button bt = new Button(this);
        bt.setText(text);
        bt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        bt.setMinHeight(dp(64));
        bt.setGravity(Gravity.CENTER);
        return bt;
    }
    private LinearLayout.LayoutParams fullWidth() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(10);
        return lp;
    }
    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }
}
