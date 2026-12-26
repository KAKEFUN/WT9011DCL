package com.liuxin.canprobe;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity {

    private static final int REQ_PERMISSIONS = 101;

    private EditText etSavePath;
    private Button btnScan;
    private TextView tvStatus;
    private TextView tvReport;
    private volatile boolean scanning = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        etSavePath = (EditText) findViewById(R.id.etSavePath);
        btnScan = (Button) findViewById(R.id.btnScan);
        tvStatus = (TextView) findViewById(R.id.tvStatus);
        tvReport = (TextView) findViewById(R.id.tvReport);

        File dlDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
        final String defaultDownloadPath = new File(dlDir, "can_probe_report.txt").getAbsolutePath();
        etSavePath.setText(defaultDownloadPath);

        findViewById(R.id.btnPathDownload).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                etSavePath.setText(defaultDownloadPath);
            }
        });

        findViewById(R.id.btnPathAppExt).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                File ext = getExternalFilesDir(null);
                File target = new File(ext != null ? ext : getFilesDir(), "can_probe_report.txt");
                etSavePath.setText(target.getAbsolutePath());
            }
        });

        findViewById(R.id.btnPathUsb).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                List<String> usbRoots = ProbeEngine.detectUsbMountRoots();
                if (usbRoots.isEmpty()) {
                    Toast.makeText(MainActivity.this, "未检测到可写U盘挂载目录，可手动输入路径", Toast.LENGTH_SHORT).show();
                } else {
                    String usbPath = new File(usbRoots.get(0), "can_probe_report.txt").getAbsolutePath();
                    etSavePath.setText(usbPath);
                    Toast.makeText(MainActivity.this, "已切换至: " + usbPath, Toast.LENGTH_SHORT).show();
                }
            }
        });

        btnScan.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (scanning) return;
                if (ensurePermissions()) {
                    startRealScanAndVerify();
                }
            }
        });
    }

    private boolean ensurePermissions() {
        if (Build.VERSION.SDK_INT < 23) {
            return true;
        }
        List<String> missing = new ArrayList<String>();
        String[] reqs = {
            Manifest.permission.WRITE_EXTERNAL_STORAGE,
            Manifest.permission.READ_EXTERNAL_STORAGE,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        };
        for (String p : reqs) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) {
                missing.add(p);
            }
        }
        if (!missing.isEmpty()) {
            tvStatus.setText("正在申请存储与硬件扫描权限...");
            requestPermissions(missing.toArray(new String[0]), REQ_PERMISSIONS);
            return false;
        }
        return true;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_PERMISSIONS) {
            boolean writeGranted = true;
            if (Build.VERSION.SDK_INT >= 23) {
                writeGranted = checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                        == PackageManager.PERMISSION_GRANTED;
            }
            if (!writeGranted) {
                tvStatus.setText("警告：存储权限被拒绝，将尝试写入或请改用“应用私有目录”。");
            }
            startRealScanAndVerify();
        }
    }

    private void startRealScanAndVerify() {
        final String targetPath = etSavePath.getText().toString().trim();
        if (targetPath.length() == 0) {
            Toast.makeText(this, "请输入保存文件路径", Toast.LENGTH_SHORT).show();
            return;
        }

        scanning = true;
        btnScan.setEnabled(false);
        tvStatus.setText("正在扫描系统驱动链、内置应用、USB/CAN节点...");

        new Thread(new Runnable() {
            @Override
            public void run() {
                final String report = ProbeEngine.runFullScan(MainActivity.this);
                String statusMsg;
                try {
                    byte[] expectedBytes = report.getBytes("UTF-8");
                    String expectedHash = sha256Hex(expectedBytes);

                    File outFile = new File(targetPath);
                    File parent = outFile.getParentFile();
                    if (parent != null && !parent.exists()) {
                        parent.mkdirs();
                    }

                    FileOutputStream fos = new FileOutputStream(outFile, false);
                    fos.write(expectedBytes);
                    fos.flush();
                    fos.getFD().sync();
                    fos.close();

                    // Read back from disk and verify length + SHA-256
                    byte[] actualBytes = readAllBytes(outFile);
                    String actualHash = sha256Hex(actualBytes);

                    if (actualBytes.length == expectedBytes.length && expectedHash.equals(actualHash)) {
                        statusMsg = "写入并校验成功 [VERIFIED OK]\n"
                                + "路径: " + outFile.getAbsolutePath() + "\n"
                                + "大小: " + actualBytes.length + " Bytes | SHA-256: " + actualHash.substring(0, 16) + "...";
                    } else {
                        statusMsg = "校验失败！写入字节或SHA-256不一致 ("
                                + actualBytes.length + " vs " + expectedBytes.length + ")";
                    }
                } catch (final Exception e) {
                    statusMsg = "文件写入/校验失败: " + e.getMessage()
                            + "\n提示: 可点击“应用私有目录”或检查U盘挂载路径。";
                }

                final String finalStatus = statusMsg;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        tvStatus.setText(finalStatus);
                        tvReport.setText(report);
                        btnScan.setEnabled(true);
                        scanning = false;
                    }
                });
            }
        }).start();
    }

    private static byte[] readAllBytes(File file) throws Exception {
        FileInputStream fis = new FileInputStream(file);
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = fis.read(buf)) != -1) {
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        } finally {
            fis.close();
        }
    }

    private static String sha256Hex(byte[] data) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] digest = md.digest(data);
        StringBuilder sb = new StringBuilder();
        for (byte b : digest) {
            sb.append(String.format("%02x", b & 0xff));
        }
        return sb.toString();
    }
}
