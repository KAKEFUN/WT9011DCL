package com.liuxin.canprobe;

import android.app.ActivityManager;
import android.bluetooth.BluetoothAdapter;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.content.pm.ServiceInfo;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.os.Build;
import android.os.Environment;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class ProbeEngine {

    private ProbeEngine() {}

    public static String runFullScan(Context ctx) {
        StringBuilder sb = new StringBuilder(32768);
        String now = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(new Date());

        sb.append("====================================================================\n");
        sb.append("LIUXIN KAKEUN AI Tech. - CanProbe System & CAN Interface Portrait\n");
        sb.append("Timestamp: ").append(now).append("\n");
        sb.append("====================================================================\n\n");

        appendSystemPortrait(sb, ctx);
        appendSystemProperties(sb);
        appendKernelAndDriverChain(sb);
        appendNetworkAndSocketCan(sb);
        appendDevNodes(sb);
        appendStorageMounts(sb);
        appendUsbAndBluetooth(sb, ctx);
        appendBinderServices(sb);
        appendBuiltInAppsAndConfigs(sb, ctx);

        sb.append("\n========================== END OF REPORT ===========================\n");
        return sb.toString();
    }

    private static void appendSystemPortrait(StringBuilder sb, Context ctx) {
        sb.append("[1. SYSTEM & HARDWARE PORTRAIT]\n");
        sb.append("  Android Release   : ").append(Build.VERSION.RELEASE).append("\n");
        sb.append("  SDK_INT (API)     : ").append(Build.VERSION.SDK_INT).append("\n");
        sb.append("  Codename / Incr   : ").append(Build.VERSION.CODENAME)
          .append(" / ").append(Build.VERSION.INCREMENTAL).append("\n");
        if (Build.VERSION.SDK_INT >= 23) {
            sb.append("  Security Patch    : ").append(Build.VERSION.SECURITY_PATCH).append("\n");
        }
        sb.append("  Manufacturer      : ").append(Build.MANUFACTURER).append("\n");
        sb.append("  Brand / Model     : ").append(Build.BRAND).append(" / ").append(Build.MODEL).append("\n");
        sb.append("  Device / Board    : ").append(Build.DEVICE).append(" / ").append(Build.BOARD).append("\n");
        sb.append("  Hardware / Product: ").append(Build.HARDWARE).append(" / ").append(Build.PRODUCT).append("\n");
        sb.append("  Display           : ").append(Build.DISPLAY).append("\n");
        sb.append("  Fingerprint       : ").append(Build.FINGERPRINT).append("\n");

        if (Build.VERSION.SDK_INT >= 21) {
            sb.append("  Supported ABIs    : ").append(Arrays.toString(Build.SUPPORTED_ABIS)).append("\n");
        } else {
            sb.append("  CPU ABI / ABI2    : ").append(Build.CPU_ABI).append(" / ").append(Build.CPU_ABI2).append("\n");
        }

        // Memory info
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                sb.append("  RAM Avail         : ").append(mi.availMem / (1024 * 1024)).append(" MB\n");
                if (Build.VERSION.SDK_INT >= 16) {
                    sb.append("  RAM Total         : ").append(mi.totalMem / (1024 * 1024)).append(" MB\n");
                }
            }
        } catch (Throwable t) {
            sb.append("  RAM Info Error    : ").append(t.getMessage()).append("\n");
        }

        // SELinux status
        String selinux = readSmallFile("/sys/fs/selinux/enforce", 64);
        if (selinux != null) {
            sb.append("  SELinux (/sys/fs) : ").append("1".equals(selinux.trim()) ? "Enforcing (1)" : "Permissive (" + selinux.trim() + ")").append("\n");
        } else {
            sb.append("  SELinux (/sys/fs) : Not present / Unreadable (typical on Android 4.0-4.2)\n");
        }

        String kernelVer = readSmallFile("/proc/version", 512);
        sb.append("  Kernel (/proc/ver): ").append(kernelVer != null ? kernelVer.trim() : "<unreadable>").append("\n");

        String cpuInfo = readFilteredFile("/proc/cpuinfo", new String[]{"Processor", "model name", "Hardware", "Revision", "Features", "BogoMIPS"}, 40);
        sb.append("  CPU Info:\n").append(cpuInfo);
        sb.append("\n");
    }

    private static void appendSystemProperties(StringBuilder sb) {
        sb.append("[2. KEY SYSTEM PROPERTIES]\n");
        String[] keys = {
            "ro.board.platform", "ro.hardware", "ro.product.cpu.abi", "ro.build.characteristics",
            "ro.build.version.release", "ro.build.version.sdk", "ro.boot.hardware",
            "ro.mcu.version", "ro.can.type", "persist.sys.can.baud", "persist.sys.timezone",
            "ro.serialno", "gsm.version.baseband"
        };
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Method get = sp.getMethod("get", String.class, String.class);
            for (String k : keys) {
                String v = (String) get.invoke(null, k, "");
                if (v != null && v.length() > 0) {
                    sb.append("  ").append(k).append(" = ").append(v).append("\n");
                }
            }
        } catch (Throwable t) {
            sb.append("  SystemProperties reflection unavailable: ").append(t.getMessage()).append("\n");
        }
        sb.append("\n");
    }

    private static void appendKernelAndDriverChain(StringBuilder sb) {
        sb.append("[3. KERNEL MODULES & DRIVER CHAIN]\n");

        sb.append("  -- /proc/modules --\n");
        String mods = readFileLines("/proc/modules", 120);
        sb.append(mods != null ? indent(mods, "    ") : "    <unreadable or permission denied>\n");

        sb.append("  -- /proc/tty/drivers --\n");
        String ttyDrv = readFileLines("/proc/tty/drivers", 80);
        sb.append(ttyDrv != null ? indent(ttyDrv, "    ") : "    <unreadable or permission denied>\n");

        sb.append("  -- /sys/bus/*/drivers (platform, spi, i2c, usb, serial) --\n");
        String[] buses = {"platform", "spi", "i2c", "usb", "serial"};
        for (String bus : buses) {
            File dir = new File("/sys/bus/" + bus + "/drivers");
            String[] list = safeList(dir);
            if (list != null) {
                Arrays.sort(list);
                sb.append("    ").append(bus).append(": ").append(joinTruncated(list, 60)).append("\n");
            } else {
                sb.append("    ").append(bus).append(": <unreadable>\n");
            }
        }

        sb.append("  -- /sys/class/tty --\n");
        String[] ttys = safeList(new File("/sys/class/tty"));
        sb.append("    ").append(ttys != null ? joinTruncated(ttys, 60) : "<unreadable>").append("\n\n");
    }

    private static void appendNetworkAndSocketCan(StringBuilder sb) {
        sb.append("[4. NETWORK & SOCKETCAN INTERFACES (/sys/class/net)]\n");
        File netDir = new File("/sys/class/net");
        String[] ifaces = safeList(netDir);
        if (ifaces == null || ifaces.length == 0) {
            sb.append("  <unable to list /sys/class/net>\n\n");
            return;
        }
        Arrays.sort(ifaces);
        for (String name : ifaces) {
            String type = trimOrNull(readSmallFile("/sys/class/net/" + name + "/type", 32));
            String state = trimOrNull(readSmallFile("/sys/class/net/" + name + "/operstate", 32));
            String mtu = trimOrNull(readSmallFile("/sys/class/net/" + name + "/mtu", 32));
            String tag = "280".equals(type) ? " [ARPHRD_CAN!]" : "";
            sb.append("  ").append(name).append(tag)
              .append("  type=").append(type != null ? type : "?")
              .append("  state=").append(state != null ? state : "?")
              .append("  mtu=").append(mtu != null ? mtu : "?").append("\n");
        }
        sb.append("\n");
    }

    private static void appendDevNodes(StringBuilder sb) {
        sb.append("[5. /dev NODES (CAN / MCU / TTY / SPI / I2C / USB)]\n");
        File dev = new File("/dev");
        File[] files = dev.listFiles();
        if (files == null) {
            sb.append("  <cannot list /dev directly; probing common paths>\n");
            String[] common = {
                "/dev/can0", "/dev/can1", "/dev/mcu", "/dev/ttyS0", "/dev/ttyS1", "/dev/ttyS2",
                "/dev/ttyS3", "/dev/ttyS4", "/dev/ttyMT0", "/dev/ttyMT1", "/dev/ttyMT2",
                "/dev/ttyUSB0", "/dev/ttyUSB1", "/dev/ttyACM0", "/dev/spidev0.0", "/dev/i2c-0"
            };
            for (String p : common) {
                File f = new File(p);
                if (f.exists()) {
                    sb.append("  ").append(p).append("  R=").append(f.canRead()).append(" W=").append(f.canWrite()).append("\n");
                }
            }
            sb.append("\n");
            return;
        }
        List<String> matched = new ArrayList<String>();
        for (File f : files) {
            String n = f.getName().toLowerCase(Locale.US);
            if (n.contains("can") || n.contains("mcu") || n.contains("tty") ||
                n.contains("spi") || n.contains("i2c") || n.contains("usb") || n.contains("hidraw")) {
                matched.add(f.getAbsolutePath() + "  [R=" + f.canRead() + ", W=" + f.canWrite() + "]");
            }
        }
        Collections.sort(matched);
        if (matched.isEmpty()) {
            sb.append("  <no matching nodes visible>\n");
        } else {
            for (String line : matched) {
                sb.append("  ").append(line).append("\n");
            }
        }
        sb.append("\n");
    }

    private static void appendStorageMounts(StringBuilder sb) {
        sb.append("[6. STORAGE & USB MOUNT POINTS]\n");
        sb.append("  ExternalStorageDir: ").append(Environment.getExternalStorageDirectory().getAbsolutePath())
          .append(" (state=").append(Environment.getExternalStorageState()).append(")\n");
        String mounts = readFilteredFile("/proc/mounts", new String[]{"/mnt", "/storage", "/usb", "vfat", "exfat", "ntfs", "fuse"}, 50);
        sb.append(mounts != null && mounts.length() > 0 ? indent(mounts, "  ") : "  <no matching mounts>\n");
        sb.append("\n");
    }

    private static void appendUsbAndBluetooth(StringBuilder sb, Context ctx) {
        sb.append("[7. USB HOST & BLUETOOTH HARDWARE]\n");
        PackageManager pm = ctx.getPackageManager();
        sb.append("  FEATURE_USB_HOST      : ").append(pm.hasSystemFeature(PackageManager.FEATURE_USB_HOST)).append("\n");
        sb.append("  FEATURE_BLUETOOTH     : ").append(pm.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH)).append("\n");
        boolean hasBle = Build.VERSION.SDK_INT >= 18 && pm.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE);
        sb.append("  FEATURE_BLUETOOTH_LE  : ").append(hasBle).append("\n");

        try {
            BluetoothAdapter ba = BluetoothAdapter.getDefaultAdapter();
            if (ba != null) {
                sb.append("  BT Adapter            : enabled=").append(ba.isEnabled())
                  .append(" state=").append(ba.getState())
                  .append(" name=").append(ba.getName()).append("\n");
            } else {
                sb.append("  BT Adapter            : <null>\n");
            }
        } catch (Throwable t) {
            sb.append("  BT Adapter Error      : ").append(t.getMessage()).append("\n");
        }

        try {
            UsbManager um = (UsbManager) ctx.getSystemService(Context.USB_SERVICE);
            if (um != null) {
                HashMap<String, UsbDevice> map = um.getDeviceList();
                sb.append("  USB Devices Connected : ").append(map.size()).append("\n");
                for (Map.Entry<String, UsbDevice> e : map.entrySet()) {
                    UsbDevice d = e.getValue();
                    sb.append(String.format(Locale.US, "    %s  VID=0x%04X PID=0x%04X Class=%d/%d/%d Ifaces=%d",
                            d.getDeviceName(), d.getVendorId(), d.getProductId(),
                            d.getDeviceClass(), d.getDeviceSubclass(), d.getDeviceProtocol(), d.getInterfaceCount()));
                    if (Build.VERSION.SDK_INT >= 21) {
                        sb.append(" Product=").append(d.getProductName());
                    }
                    sb.append("\n");
                    for (int i = 0; i < d.getInterfaceCount(); i++) {
                        UsbInterface iface = d.getInterface(i);
                        sb.append(String.format(Locale.US, "      Iface[%d]: Class=%d Sub=%d Proto=%d\n",
                                i, iface.getInterfaceClass(), iface.getInterfaceSubclass(), iface.getInterfaceProtocol()));
                    }
                }
            }
        } catch (Throwable t) {
            sb.append("  USB Enum Error        : ").append(t.getMessage()).append("\n");
        }
        sb.append("\n");
    }

    private static void appendBinderServices(StringBuilder sb) {
        sb.append("[8. BINDER SYSTEM SERVICES (ServiceManager)]\n");
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            Method listServices = sm.getMethod("listServices");
            String[] services = (String[]) listServices.invoke(null);
            if (services != null) {
                Arrays.sort(services);
                sb.append("  Total Services: ").append(services.length).append("\n");
                for (String s : services) {
                    String low = s.toLowerCase(Locale.US);
                    if (low.contains("can") || low.contains("mcu") || low.contains("car") ||
                        low.contains("serial") || low.contains("usb") || low.contains("blue") ||
                        low.contains("auto") || low.contains("vehicle") || low.contains("obd")) {
                        sb.append("  * ").append(s).append("\n");
                    }
                }
            }
        } catch (Throwable t) {
            sb.append("  ServiceManager unreachable: ").append(t.getMessage()).append("\n");
        }
        sb.append("\n");
    }

    private static void appendBuiltInAppsAndConfigs(StringBuilder sb, Context ctx) {
        sb.append("[9. BUILT-IN CAN/MCU/CAR APPS & CONFIG FILES]\n");
        PackageManager pm = ctx.getPackageManager();
        int flags = PackageManager.GET_SERVICES | PackageManager.GET_RECEIVERS |
                    PackageManager.GET_ACTIVITIES | PackageManager.GET_PROVIDERS;
        try {
            List<PackageInfo> pkgs = pm.getInstalledPackages(flags);
            for (PackageInfo p : pkgs) {
                String name = p.packageName.toLowerCase(Locale.US);
                boolean interesting = name.contains("can") || name.contains("mcu") || name.contains("car") ||
                        name.contains("vehicle") || name.contains("obd") || name.contains("serial") ||
                        name.contains("uart") || name.contains("bus") || name.contains("auto") ||
                        name.contains("wit") || name.contains("navi") || name.contains("setting");
                if (!interesting) continue;

                boolean isSys = p.applicationInfo != null &&
                        ((p.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0);
                sb.append("  Pkg: ").append(p.packageName)
                  .append("  ver=").append(p.versionName).append(" (").append(p.versionCode).append(")")
                  .append("  sys=").append(isSys).append("\n");
                if (p.applicationInfo != null) {
                    sb.append("    apk=").append(p.applicationInfo.sourceDir).append("\n");
                }
                if (p.services != null) {
                    for (ServiceInfo si : p.services) {
                        if (si.exported) {
                            sb.append("    [Service exported] ").append(si.name)
                              .append(si.permission != null ? " perm=" + si.permission : "").append("\n");
                        }
                    }
                }
                if (p.receivers != null) {
                    for (ActivityInfo ri : p.receivers) {
                        if (ri.exported) {
                            sb.append("    [Receiver exported] ").append(ri.name).append("\n");
                        }
                    }
                }
                if (p.providers != null) {
                    for (ProviderInfo pi : p.providers) {
                        if (pi.exported) {
                            sb.append("    [Provider exported] ").append(pi.authority).append("\n");
                        }
                    }
                }
            }
        } catch (Throwable t) {
            sb.append("  Package scan error: ").append(t.getMessage()).append("\n");
        }

        sb.append("  -- Config files in /system/etc & /vendor/etc --\n");
        String[] cfgDirs = {"/system/etc", "/vendor/etc", "/etc"};
        for (String d : cfgDirs) {
            String[] list = safeList(new File(d));
            if (list == null) continue;
            for (String f : list) {
                String low = f.toLowerCase(Locale.US);
                if (low.contains("can") || low.contains("mcu") || low.contains("car") ||
                    low.contains("serial") || low.contains("tty") || low.contains("usb")) {
                    File cf = new File(d, f);
                    sb.append("    ").append(cf.getAbsolutePath())
                      .append(" (size=").append(cf.length()).append(", R=").append(cf.canRead()).append(")\n");
                }
            }
        }
    }

    public static List<String> detectUsbMountRoots() {
        List<String> roots = new ArrayList<String>();
        String mounts = readFileLines("/proc/mounts", 200);
        if (mounts != null) {
            for (String line : mounts.split("\n")) {
                String[] parts = line.split("\\s+");
                if (parts.length >= 3) {
                    String mp = parts[1];
                    String fs = parts[2].toLowerCase(Locale.US);
                    if ((mp.contains("usb") || mp.contains("udisk") || mp.startsWith("/mnt/") || mp.startsWith("/storage/"))
                            && (fs.contains("vfat") || fs.contains("exfat") || fs.contains("ntfs") || fs.contains("fuse") || fs.contains("sdcardfs"))) {
                        File f = new File(mp);
                        if (f.exists() && f.isDirectory() && f.canWrite() && !roots.contains(mp)) {
                            roots.add(mp);
                        }
                    }
                }
            }
        }
        return roots;
    }

    private static String[] safeList(File dir) {
        try {
            return dir.exists() && dir.isDirectory() ? dir.list() : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static String readSmallFile(String path, int maxBytes) {
        FileInputStream fis = null;
        try {
            File f = new File(path);
            if (!f.exists() || !f.canRead()) return null;
            fis = new FileInputStream(f);
            byte[] buf = new byte[maxBytes];
            int n = fis.read(buf);
            if (n <= 0) return "";
            return new String(buf, 0, n, "UTF-8");
        } catch (Throwable t) {
            return null;
        } finally {
            if (fis != null) try { fis.close(); } catch (Throwable ignored) {}
        }
    }

    private static String readFileLines(String path, int maxLines) {
        BufferedReader br = null;
        try {
            File f = new File(path);
            if (!f.exists() || !f.canRead()) return null;
            br = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
            StringBuilder out = new StringBuilder();
            String line;
            int count = 0;
            while ((line = br.readLine()) != null && count < maxLines) {
                out.append(line).append("\n");
                count++;
            }
            return out.toString();
        } catch (Throwable t) {
            return null;
        } finally {
            if (br != null) try { br.close(); } catch (Throwable ignored) {}
        }
    }

    private static String readFilteredFile(String path, String[] keywords, int maxLines) {
        BufferedReader br = null;
        try {
            File f = new File(path);
            if (!f.exists() || !f.canRead()) return "  <unreadable>\n";
            br = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
            StringBuilder out = new StringBuilder();
            String line;
            int count = 0;
            while ((line = br.readLine()) != null && count < maxLines) {
                String low = line.toLowerCase(Locale.US);
                for (String kw : keywords) {
                    if (low.contains(kw.toLowerCase(Locale.US))) {
                        out.append("    ").append(line).append("\n");
                        count++;
                        break;
                    }
                }
            }
            return out.toString();
        } catch (Throwable t) {
            return "  <error: " + t.getMessage() + ">\n";
        } finally {
            if (br != null) try { br.close(); } catch (Throwable ignored) {}
        }
    }

    private static String indent(String s, String prefix) {
        StringBuilder out = new StringBuilder();
        for (String line : s.split("\n")) {
            out.append(prefix).append(line).append("\n");
        }
        return out.toString();
    }

    private static String joinTruncated(String[] arr, int maxItems) {
        StringBuilder out = new StringBuilder();
        int lim = Math.min(arr.length, maxItems);
        for (int i = 0; i < lim; i++) {
            if (i > 0) out.append(", ");
            out.append(arr[i]);
        }
        if (arr.length > maxItems) {
            out.append(" ... (+").append(arr.length - maxItems).append(" more)");
        }
        return out.toString();
    }

    private static String trimOrNull(String s) {
        return s == null ? null : s.trim();
    }
}
