package com.carhotspot.autojoin;

import android.content.Context;
import android.content.SharedPreferences;

final class Prefs {
    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences("settings", Context.MODE_PRIVATE);
    }
    static String ssid(Context c) { return sp(c).getString("ssid", ""); }
    static String password(Context c) { return sp(c).getString("pass", ""); }
    static boolean preferOverOtherWifi(Context c) { return sp(c).getBoolean("prefer", false); }
    static boolean enabled(Context c) { return sp(c).getBoolean("enabled", false); }
    static boolean useUsb(Context c) { return sp(c).getBoolean("usb", false); }
    static void setUseUsb(Context c, boolean on) { sp(c).edit().putBoolean("usb", on).commit(); }

    static void save(Context c, String ssid, String pass, boolean prefer) {
        // commit() (not apply()) so the service sees the new values when it starts right after.
        sp(c).edit().putString("ssid", ssid).putString("pass", pass)
                .putBoolean("prefer", prefer).putBoolean("enabled", true)
                .putBoolean("configChanged", true).commit();
    }
    static void setEnabled(Context c, boolean on) { sp(c).edit().putBoolean("enabled", on).commit(); }

    /** True once after the name/password were changed; the service then re-saves the network. */
    static boolean consumeConfigChanged(Context c) {
        if (!sp(c).getBoolean("configChanged", false)) return false;
        sp(c).edit().putBoolean("configChanged", false).commit();
        return true;
    }
}
