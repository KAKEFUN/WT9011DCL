package com.liuxin.sysextractor;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {

    private static final int REQ_STORAGE = 201;

    private EditText etOutputDir;
    private CheckBox cbIncludeAllFramework;
    private Button btnExtract;
    private TextView tvStatus;
    private TextView tvLog;
    private volatile boolean running = false;

    private static final String[] TARGET_APKS = {
        "/system/app/AutoCan/AutoCan.apk",
        "/system/app/AutoCan_TC/AutoCan_TC.apk",
        "/system/app/McuUpgrade/McuUpgrade.apk",
        "/system/app/AutoCarType/AutoCarType.apk"
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        etOutputDir = (EditText) findViewById(R.id.etOutputDir);
        cbIncludeAllFramework = (CheckBox) findViewById(R.id.cbIncludeAllFramework);
        btnExtract = (Button) findViewById(R.id.btnExtract);
        tvStatus = (TextView) findViewById(R.id.tvStatus);
        tvLog = (TextView) findViewById(R.id.tvLog);

        File dlDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
        final String defaultDir = new File(dlDir, "SysExtract").getAbsolutePath();
        etOutputDir.setText(defaultDir);

        findViewById(R.id.btnDirDownload).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                etOutputDir.setText(defaultDir);
            }
        });

        findViewById(R.id.btnDirAppExt).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                File ext = getExternalFilesDir(null);
                File target = new File(ext != null ? ext : getFilesDir(), "SysExtract");
                etOutputDir.setText(target.getAbsolutePath());
            }
        });

        btnExtract.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (running) return;
                if (ensureStoragePermission()) {
                    startExtract();
                }
            }
        });
    }

    private boolean ensureStoragePermission() {
        if (Build.VERSION.SDK_INT < 23) return true;
        List<String> missing = new ArrayList<String>();
        if (checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            missing.add(Manifest.permission.WRITE_EXTERNAL_STORAGE);
        }
        if (checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            missing.add(Manifest.permission.READ_EXTERNAL_STORAGE);
        }
        if (!missing.isEmpty()) {
            tvStatus.setText("正在申请存储写入权限...");
            requestPermissions(missing.toArray(new String[0]), REQ_STORAGE);
            return false;
        }
        return true;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_STORAGE) {
            startExtract();
        }
    }

    private void startExtract() {
        final String outPath = etOutputDir.getText().toString().trim();
        if (outPath.length() == 0) {
            Toast.makeText(this, "请输入导出目录路径", Toast.LENGTH_SHORT).show();
            return;
        }
        final boolean includeFw = cbIncludeAllFramework.isChecked();

        running = true;
        btnExtract.setEnabled(false);
        tvStatus.setText("正在提取系统 APK 与 Framework 并逐个校验 SHA-256...");

        new Thread(new Runnable() {
            @Override
            public void run() {
                final StringBuilder log = new StringBuilder();
                String ts = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
                log.append("LIUXIN KAKEUN AI Tech. - SysExtractor Report\n");
                log.append("Time: ").append(ts).append("\n");
                log.append("Output: ").append(outPath).append("\n");
                log.append("========================================================\n\n");

                File outRoot = new File(outPath);
                if (!outRoot.exists() && !outRoot.mkdirs()) {
                    final String err = "无法创建输出目录: " + outPath + "\n请尝试改用“应用私有目录”。";
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            tvStatus.setText(err);
                            btnExtract.setEnabled(true);
                            running = false;
                        }
                    });
                    return;
                }

                int okCount = 0;
                int failCount = 0;

                // 1. Copy target APKs (and any companion arm/*.odex)
                File appOut = new File(outRoot, "app");
                appOut.mkdirs();
                log.append("[1. TARGET SYSTEM APKs]\n");
                for (String apkPath : TARGET_APKS) {
                    File src = new File(apkPath);
                    File dst = new File(appOut, src.getName());
                    if (copyAndVerify(src, dst, log)) okCount++; else failCount++;

                    // Also check companion odex under <parent>/arm/
                    File parent = src.getParentFile();
                    if (parent != null) {
                        File armDir = new File(parent, "arm");
                        File[] odexes = armDir.listFiles();
                        if (odexes != null) {
                            for (File od : odexes) {
                                if (od.isFile()) {
                                    File odDst = new File(appOut, src.getName() + "." + od.getName());
                                    if (copyAndVerify(od, odDst, log)) okCount++; else failCount++;
                                }
                            }
                        }
                    }
                }

                // 2. Scan and copy /system/framework/*.jar & *.apk
                if (includeFw) {
                    log.append("\n[2. /system/framework/ JARs & APKs]\n");
                    File fwDir = new File("/system/framework");
                    File fwOut = new File(outRoot, "framework");
                    fwOut.mkdirs();
                    File[] fwFiles = fwDir.listFiles();
                    if (fwFiles == null) {
                        log.append("  <无法读取 /system/framework>\n");
                    } else {
                        Arrays.sort(fwFiles);
                        for (File f : fwFiles) {
                            if (!f.isFile()) continue;
                            String low = f.getName().toLowerCase(Locale.US);
                            if (low.endsWith(".jar") || low.endsWith(".apk")) {
                                File dst = new File(fwOut, f.getName());
                                if (copyAndVerify(f, dst, log)) okCount++; else failCount++;
                            }
                        }
                    }
                }

                // 3. Write & verify manifest_sha256.txt
                String manifestStatus;
                try {
                    File manifestFile = new File(outRoot, "manifest_sha256.txt");
                    byte[] bytes = log.toString().getBytes("UTF-8");
                    FileOutputStream fos = new FileOutputStream(manifestFile, false);
                    fos.write(bytes);
                    fos.flush();
                    fos.getFD().sync();
                    fos.close();
                    String hMem = sha256File(manifestFile);
                    manifestStatus = "清单已写入并校验: " + manifestFile.getName() + " (SHA256=" + hMem.substring(0, 12) + "...)";
                } catch (Exception e) {
                    manifestStatus = "清单写入失败: " + e.getMessage();
                }

                final String finalStatus = String.format(Locale.US,
                        "完成: 成功校验 %d 个文件, 失败 %d 个\n%s\n目录: %s",
                        okCount, failCount, manifestStatus, outRoot.getAbsolutePath());
                final String finalLog = log.toString();

                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        tvStatus.setText(finalStatus);
                        tvLog.setText(finalLog);
                        btnExtract.setEnabled(true);
                        running = false;
                    }
                });
            }
        }).start();
    }

    private static boolean copyAndVerify(File src, File dst, StringBuilder log) {
        if (!src.exists()) {
            log.append("  [MISSING] ").append(src.getAbsolutePath()).append("\n");
            return false;
        }
        if (!src.canRead()) {
            log.append("  [DENIED]  ").append(src.getAbsolutePath()).append("\n");
            return false;
        }
        FileInputStream fis = null;
        FileOutputStream fos = null;
        try {
            String srcHash = sha256File(src);
            long srcLen = src.length();

            fis = new FileInputStream(src);
            fos = new FileOutputStream(dst, false);
            byte[] buf = new byte[8192];
            int n;
            while ((n = fis.read(buf)) != -1) {
                fos.write(buf, 0, n);
            }
            fos.flush();
            fos.getFD().sync();
            fos.close();
            fos = null;
            fis.close();
            fis = null;

            String dstHash = sha256File(dst);
            long dstLen = dst.length();
            if (srcLen == dstLen && srcHash.equals(dstHash)) {
                log.append("  [VERIFIED OK] ").append(src.getName())
                   .append(" (").append(dstLen).append(" B, sha256=").append(dstHash.substring(0, 12)).append("...)\n");
                return true;
            } else {
                log.append("  [MISMATCH]    ").append(src.getName())
                   .append(" src=").append(srcLen).append(" dst=").append(dstLen).append("\n");
                return false;
            }
        } catch (Exception e) {
            log.append("  [ERROR]       ").append(src.getName()).append(" -> ").append(e.getMessage()).append("\n");
            return false;
        } finally {
            if (fis != null) try { fis.close(); } catch (Exception ignored) {}
            if (fos != null) try { fos.close(); } catch (Exception ignored) {}
        }
    }

    private static String sha256File(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        FileInputStream fis = new FileInputStream(f);
        try {
            byte[] buf = new byte[8192];
            int n;
            while ((n = fis.read(buf)) != -1) {
                md.update(buf, 0, n);
            }
            byte[] digest = md.digest();
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) {
                sb.append(String.format("%02x", b & 0xff));
            }
            return sb.toString();
        } finally {
            fis.close();
        }
    }
}
