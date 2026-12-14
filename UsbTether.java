package com.carhotspot.autojoin;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.hardware.usb.UsbConfiguration;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.os.Build;
import android.os.SystemClock;

import java.io.File;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Collections;

/**
 * iPhone USB tethering ("Personal Hotspot over cable").
 *
 * What has to happen for it to work:
 *  1. The head unit's Android system must include Apple's USB network driver (ipheth).
 *     An app cannot add a driver, so this is checked, not fixed.
 *  2. The iPhone must be switched to its USB configuration that carries the tethering
 *     interface. Android doesn't do that by itself; this class does (needs USB permission).
 *  3. The iPhone asks "Trust This Computer?" and the person taps Trust.
 *  4. Android's Ethernet service brings the new ethX interface up and gets an address
 *     from the iPhone by DHCP (iPhone hotspot addresses are 172.20.10.x).
 */
final class UsbTether {

    static final String ACTION_PERMISSION = "com.carhotspot.autojoin.USB_PERMISSION";
    private static final int APPLE_VENDOR_ID = 0x05AC;
    // The iPhone's tethering interface: vendor-specific class/subclass/protocol.
    private static final int TETHER_CLASS = 0xFF, TETHER_SUBCLASS = 0xFD, TETHER_PROTOCOL = 1;
    private static final long RETRY_SWITCH_MS = 60_000;

    private static String lastSwitchedDevice = null;
    private static long lastSwitchAt = 0;
    private static boolean lastSwitchOk = false;
    private static long lastPermissionAskAt = 0;
    static volatile String lastResult = "";

    private UsbTether() { }

    enum Driver { PRESENT, MISSING, UNKNOWN }

    /** The first iPhone/iPad plugged in by USB, or null. */
    static UsbDevice findIphone(Context c) {
        UsbManager um = (UsbManager) c.getSystemService(Context.USB_SERVICE);
        if (um == null) return null;
        for (UsbDevice d : um.getDeviceList().values()) {
            if (d.getVendorId() == APPLE_VENDOR_ID) return d;
        }
        return null;
    }

    /** Is Apple's USB network driver part of this head unit's system? */
    static Driver driver() {
        if (new File("/sys/bus/usb/drivers/ipheth").exists()) return Driver.PRESENT;
        if (new File("/sys/module/ipheth").exists()) return Driver.PRESENT;
        String[] drivers = new File("/sys/bus/usb/drivers").list();
        if (drivers != null && drivers.length > 0) return Driver.MISSING;
        return Driver.UNKNOWN;   // the system doesn't let apps look
    }

    /** Name of a network interface that has an iPhone-hotspot address over a cable, or null. */
    static String linkUp() {
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                String name = ni.getName();
                if (name == null || !ni.isUp() || name.startsWith("wlan") || name.startsWith("p2p")
                        || name.startsWith("ap") || name.startsWith("swlan") || name.startsWith("lo")) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address && a.getHostAddress().startsWith("172.20.10.")) return name;
                }
            }
        } catch (Exception ignored) { }
        return null;
    }

    /** An ethernet-style interface that exists but has no hotspot address yet, or null. */
    static String linkWithoutAddress() {
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                String n = ni.getName();
                if (n != null && (n.startsWith("eth") || n.startsWith("usb"))) return n;
            }
        } catch (Exception ignored) { }
        return null;
    }

    private static UsbConfiguration tetherConfig(UsbDevice d) {
        for (int i = 0; i < d.getConfigurationCount(); i++) {
            UsbConfiguration cfg = d.getConfiguration(i);
            for (int j = 0; j < cfg.getInterfaceCount(); j++) {
                UsbInterface intf = cfg.getInterface(j);
                if (intf.getInterfaceClass() == TETHER_CLASS && intf.getInterfaceSubclass() == TETHER_SUBCLASS
                        && intf.getInterfaceProtocol() == TETHER_PROTOCOL) return cfg;
            }
        }
        return null;
    }

    static boolean hasPermission(Context c, UsbDevice d) {
        UsbManager um = (UsbManager) c.getSystemService(Context.USB_SERVICE);
        return um != null && um.hasPermission(d);
    }

    /** Shows Android's "allow access to iPhone?" prompt (at most once every 30 s). */
    static void askPermission(Context c, UsbDevice d, boolean force) {
        long now = SystemClock.elapsedRealtime();
        if (!force && now - lastPermissionAskAt < 30_000) return;
        lastPermissionAskAt = now;
        UsbManager um = (UsbManager) c.getSystemService(Context.USB_SERVICE);
        Intent i = new Intent(ACTION_PERMISSION).setPackage(c.getPackageName());
        int flags = Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0;
        um.requestPermission(d, PendingIntent.getBroadcast(c, 0, i, flags));
    }

    /**
     * Switches the iPhone into its tethering USB configuration so the system driver can
     * take over. Retries at most once a minute per plug-in. Returns a short result text.
     */
    static String switchToTethering(Context c, UsbDevice d, boolean force) {
        long now = SystemClock.elapsedRealtime();
        boolean same = d.getDeviceName().equals(lastSwitchedDevice);
        // Once switched, leave it alone: switching again resets the iPhone and re-asks Trust.
        if (!force && same && (lastSwitchOk || now - lastSwitchAt < RETRY_SWITCH_MS)) return lastResult;
        lastSwitchedDevice = d.getDeviceName();
        lastSwitchAt = now;
        lastSwitchOk = false;

        UsbConfiguration cfg = tetherConfig(d);
        if (cfg == null) return lastResult = "The iPhone isn't offering USB internet. Turn on Personal Hotspot, then unplug and replug.";

        UsbManager um = (UsbManager) c.getSystemService(Context.USB_SERVICE);
        UsbDeviceConnection conn = um.openDevice(d);
        if (conn == null) return lastResult = "Couldn't open the iPhone over USB.";
        try {
            // Free the current interfaces (e.g. a wired-CarPlay claim) so the switch is allowed.
            for (int i = 0; i < d.getInterfaceCount(); i++) {
                UsbInterface intf = d.getInterface(i);
                if (conn.claimInterface(intf, true)) conn.releaseInterface(intf);
            }
            boolean ok = conn.setConfiguration(cfg);
            lastSwitchOk = ok;
            return lastResult = ok
                    ? "Switched iPhone to USB internet. Tap Trust on the iPhone if asked."
                    : "The head unit refused the USB switch (port may be in use by CarPlay).";
        } catch (Exception e) {
            return lastResult = "USB switch failed: " + e.getClass().getSimpleName();
        } finally {
            conn.close();   // let the system driver take the interface
        }
    }

    /** Called when the iPhone is unplugged, so the next plug-in starts fresh. */
    static void forget() {
        lastSwitchedDevice = null;
        lastSwitchOk = false;
        lastResult = "";
    }

    /** Plain-language report for the "Test USB connection" button. */
    static String report(Context c) {
        StringBuilder sb = new StringBuilder();
        Driver drv = driver();
        UsbDevice d = findIphone(c);
        String link = linkUp();

        sb.append(d != null ? "✓ iPhone detected on USB\n" : "✗ No iPhone detected on USB — plug it in with a data cable\n");
        if (d != null) {
            sb.append(hasPermission(c, d) ? "✓ App allowed to access the iPhone\n"
                                          : "✗ App not yet allowed — tap OK on the USB prompt\n");
            sb.append(tetherConfig(d) != null ? "✓ iPhone offers USB internet\n"
                                              : "✗ iPhone isn't offering USB internet (turn on Personal Hotspot)\n");
        }
        switch (drv) {
            case PRESENT: sb.append("✓ Head unit has Apple's USB network driver\n"); break;
            case MISSING: sb.append("✗ Head unit does NOT have Apple's USB network driver\n"); break;
            default:      sb.append("? Can't tell if the head unit has Apple's USB network driver\n");
        }
        if (link != null) sb.append("✓ Internet over USB is up (").append(link).append(")\n");
        else {
            String bare = linkWithoutAddress();
            if (bare != null) sb.append("… USB network ").append(bare).append(" exists but has no address yet\n");
        }
        if (!lastResult.isEmpty()) sb.append("\nLast attempt: ").append(lastResult).append("\n");

        sb.append("\nVerdict: ");
        if (link != null) sb.append("USB hotspot is working.");
        else if (drv == Driver.MISSING) sb.append("This head unit's system can't do iPhone USB internet. Wi-Fi will be used.");
        else if (d == null) sb.append("Plug the iPhone in, turn on Personal Hotspot, and test again.");
        else sb.append("Not connected yet. Tap Trust on the iPhone if asked, wait 20 seconds, and test again. If it never connects, this unit doesn't support it and Wi-Fi will be used.");
        return sb.toString();
    }
}
