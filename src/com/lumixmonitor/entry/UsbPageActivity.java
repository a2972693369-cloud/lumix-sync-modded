package com.lumixmonitor.entry;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

/**
 * USB-C 直连相机页（塞进官方 LUMIX Sync）。
 *
 * 全程用反射调用我们自己的协议栈（com.lumixmonitor.*），
 * 这样即使某个类缺失/加载失败，也只会显示错误文字，不会让整个 App 闪退。
 */
public class UsbPageActivity extends Activity {

    private ImageView preview;
    private TextView status;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private static final String ACTION_PERM = "com.lumixmonitor.entry.USB_PERM";

    private final android.content.BroadcastReceiver permReceiver =
            new android.content.BroadcastReceiver() {
        @Override
        public void onReceive(android.content.Context c, android.content.Intent i) {
            boolean granted = i.getBooleanExtra(android.hardware.usb.UsbManager.EXTRA_PERMISSION_GRANTED, false);
            if (granted) {
                say("已授权，打开相机…");
                try {
                    android.hardware.usb.UsbManager um = (android.hardware.usb.UsbManager) getSystemService(USB_SERVICE);
                    android.hardware.usb.UsbDevice dev = findCamDevice(um);
                    if (dev != null) openDevice(um, dev);
                } catch (Throwable t) {
                    say("授权后打开失败：" + t.getClass().getSimpleName());
                }
            } else {
                say("USB 权限被拒绝");
            }
        }
    };

    private android.hardware.usb.UsbDevice findCamDevice(android.hardware.usb.UsbManager um) {
        if (um == null) return null;
        for (android.hardware.usb.UsbDevice d : um.getDeviceList().values()) {
            if (d.getVendorId() == 0x04DA) return d;
        }
        return null;
    }

    private void registerPermReceiver() {
        try {
            android.content.IntentFilter f = new android.content.IntentFilter(ACTION_PERM);
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                registerReceiver(permReceiver, f, android.content.Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(permReceiver, f);
            }
        } catch (Throwable ignored) {
        }
    }

    private Object connector;   // LumixUsbConnector
    private Object camera;      // LumixCamera
    private Object loop;        // LiveviewLoop
    private int frames = 0;
    private boolean zoom2x = false;
    private boolean scopeWave = false;
    private Object lutObj = null;
    private String lutName = "";
    private final String[] lutFiles = {
            "Backlight-N.cube", "Clear-S.cube", "Filmlike-V2.cube", "film_blue_s.cube",
            "Smoky Color-S.cube", "Teal Flat-S.cube",
    };
    private int lutIdx = -1;
    private int lastFrames = -1;
    private final Runnable watchdog = new Runnable() {
        public void run() {
            try {
                if (camera != null && frames == lastFrames) {
                    restartLiveview();
                }
                lastFrames = frames;
                ui.postDelayed(this, 5000);
            } catch (Throwable ignored) {
            }
        }
    };

    /** 没帧时重新启动取景（很多情况下 0x9412 需要重发）。 */
    private void restartLiveview() {
        new Thread(new Runnable() {
            public void run() {
                try {
                    say("5 秒无画面，重启取景…");
                    camera.getClass().getMethod("stopLiveview").invoke(camera);
                    camera.getClass().getMethod("startLiveview").invoke(camera);
                } catch (Throwable t) {
                    say("重启取景失败：" + t.getClass().getSimpleName());
                }
            }
        }).start();
    }

    private boolean peakOn = false;
    private boolean zebraOn = false;
    private boolean falseColorOn = false;
    private boolean recording = false;
    private int isoIndex = 0;
    private final int[] isoTable = {0x7FFFFFFF, 100, 200, 400, 800, 1600, 3200, 6400, 12800, 25600};

    /** 崩溃追踪：每步写文件，下次打开页面时展示最后一步，便于无 adb 定位。 */
    private void stepMarker(String step) {
        try {
            java.io.File f = new java.io.File(getFilesDir(), "ext_steps.txt");
            java.io.FileWriter w = new java.io.FileWriter(f, false);
            w.write(new java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.US)
                    .format(new java.util.Date()) + "  " + step);
            w.close();
        } catch (Throwable ignored) {
        }
    }

    /** 上次运行到哪一步（没有则返回空）。 */
    private String lastStep() {
        try {
            java.io.File f = new java.io.File(getFilesDir(), "ext_steps.txt");
            if (!f.exists()) return "";
            java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(f));
            String s = r.readLine();
            r.close();
            return s == null ? "" : s;
        } catch (Throwable t) {
            return "";
        }
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private void say(final String text) {
        android.util.Log.i("LumixExtUsb", text);
        ui.post(new Runnable() {
            public void run() {
                if (status != null) status.setText(text);
            }
        });
    }

    private void fatal(String title, Throwable t) {
        try {
            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setBackgroundColor(0xFF0B0C0E);
            box.setPadding(dp(16), dp(24), dp(16), dp(16));
            TextView tv = new TextView(this);
            tv.setTextColor(0xFFFF6B6B);
            tv.setTextSize(14f);
            tv.setText(title + "\n" + t.getClass().getSimpleName() + ": " + t.getMessage()
                    + "\n\n（点击返回退出）");
            tv.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    finish();
                }
            });
            box.addView(tv);
            setContentView(box);
        } catch (Throwable ignored) {
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        stepMarker("onCreate 进入");
        super.onCreate(savedInstanceState);
        try {
            stepMarker("buildUi 前");
            buildUi();
            stepMarker("buildUi 完成");
        } catch (Throwable t) {
            fatal("界面初始化失败", t);
            return;
        }
        registerPermReceiver();
        try {
            stepMarker("connect 前");
            connect();
            stepMarker("connect 返回");
        } catch (Throwable t) {
            fatal("连接流程失败", t);
        }
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        preview = new ImageView(this);
        preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
        root.addView(preview, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        overlay = new GridOverlay(this);
        root.addView(overlay, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        scope = new ScopeOverlay(this);
        root.addView(scope, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        status = new TextView(this);
        status.setTextColor(Color.WHITE);
        status.setTextSize(14f);
        status.setText("正在查找相机…" + (lastStep().isEmpty() ? "" : "\n上次停在：" + lastStep()));
        FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        slp.gravity = Gravity.TOP | Gravity.START;
        slp.setMargins(dp(12), dp(12), 0, 0);
        root.addView(status, slp);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        blp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        blp.setMargins(0, 0, 0, dp(20));
        root.addView(bar, blp);

        bar.addView(mk("AF", new View.OnClickListener() {
            public void onClick(View v) {
                callCamera("autoFocus");
            }
        }));
        bar.addView(mk("拍照", new View.OnClickListener() {
            public void onClick(View v) {
                callCamera("capture");
            }
        }));
        bar.addView(mk("录像", new View.OnClickListener() {
            public void onClick(View v) {
                toggleMovie();
            }
        }));
        bar.addView(mk("ISO-", new View.OnClickListener() {
            public void onClick(View v) {
                changeIso(-1);
            }
        }));
        bar.addView(mk("ISO+", new View.OnClickListener() {
            public void onClick(View v) {
                changeIso(1);
            }
        }));
        final Button closeBtn = mk("关闭", new View.OnClickListener() {
            public void onClick(View v) {
                finish();
            }
        });
        bar.addView(closeBtn);

        preview.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                zoom2x = !zoom2x;
                preview.setScaleX(zoom2x ? 2f : 1f);
                preview.setScaleY(zoom2x ? 2f : 1f);
                say(zoom2x ? "放大 2x" : "1x");
            }
        });

        LinearLayout bar2 = new LinearLayout(this);
        bar2.setOrientation(LinearLayout.HORIZONTAL);
        FrameLayout.LayoutParams b2lp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        b2lp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        b2lp.setMargins(0, 0, 0, dp(76));
        root.addView(bar2, b2lp);
        bar2.addView(mk("快门-", new View.OnClickListener() {
            public void onClick(View v) {
                changeShutter(-1);
            }
        }));
        bar2.addView(mk("快门+", new View.OnClickListener() {
            public void onClick(View v) {
                changeShutter(1);
            }
        }));
        bar2.addView(mk("EV-", new View.OnClickListener() {
            public void onClick(View v) {
                changeEv(-1);
            }
        }));
        bar2.addView(mk("EV+", new View.OnClickListener() {
            public void onClick(View v) {
                changeEv(1);
            }
        }));
        bar2.addView(mk("关于", new View.OnClickListener() {
            public void onClick(View v) {
                showAboutDialog();
            }
        }));
        bar2.addView(mk("自检", new View.OnClickListener() {
            public void onClick(View v) {
                runSelfTest();
            }
        }));
        bar2.addView(mk("网格", new View.OnClickListener() {
            public void onClick(View v) {
                if (overlay != null) {
                    overlay.showGrid = !overlay.showGrid;
                    overlay.invalidate();
                    say("网格 " + (overlay.showGrid ? "开" : "关"));
                }
            }
        }));
        bar2.addView(mk("安全框", new View.OnClickListener() {
            public void onClick(View v) {
                if (overlay != null) {
                    overlay.showSafe = !overlay.showSafe;
                    overlay.invalidate();
                    say("安全框 " + (overlay.showSafe ? "开" : "关"));
                }
            }
        }));
        bar2.addView(mk("波形", new View.OnClickListener() {
            public void onClick(View v) {
                if (scope != null) {
                    scope.mode = ScopeOverlay.MODE_WAVE;
                    scope.invalidate();
                    scopeWave = true;
                    say("波形图 开");
                }
            }
        }));
        bar2.addView(mk("矢量", new View.OnClickListener() {
            public void onClick(View v) {
                if (scope != null) {
                    scope.mode = ScopeOverlay.MODE_VECTOR;
                    scope.invalidate();
                    scopeWave = true;
                    say("矢量图 开");
                }
            }
        }));
        bar2.addView(mk("LUT", new View.OnClickListener() {
            public void onClick(View v) {
                cycleLut();
            }
        }));
        bar2.addView(mk("峰值", new View.OnClickListener() {
            public void onClick(View v) {
                peakOn = !peakOn;
                say("峰值 " + (peakOn ? "开" : "关"));
            }
        }));
        bar2.addView(mk("斑马", new View.OnClickListener() {
            public void onClick(View v) {
                zebraOn = !zebraOn;
                say("斑马 " + (zebraOn ? "开" : "关"));
            }
        }));
        bar2.addView(mk("伪色", new View.OnClickListener() {
            public void onClick(View v) {
                falseColorOn = !falseColorOn;
                say("伪色 " + (falseColorOn ? "开" : "关"));
            }
        }));
        bar2.addView(mk("日志", new View.OnClickListener() {
            public void onClick(View v) {
                showLogMenu();
            }
        }));

        setContentView(root);
    }

    /** 示波器 / 矢量图覆盖层（右下角小窗）。 */
    private static class ScopeOverlay extends View {
        static final int MODE_OFF = 0, MODE_WAVE = 1, MODE_VECTOR = 2;
        int mode = MODE_OFF;
        // 波形：128 列的亮度均值
        int[] wave = new int[128];
        // 矢量：64x64 的 UV 密度
        int[] vec = new int[64 * 64];

        ScopeOverlay(android.content.Context c) {
            super(c);
        }

        void setData(int[] w, int[] v) {
            if (w != null) wave = w;
            if (v != null) vec = v;
            invalidate();
        }

        @Override
        protected void onDraw(android.graphics.Canvas canvas) {
            super.onDraw(canvas);
            if (mode == MODE_OFF) return;
            float w = getWidth(), h = getHeight();
            float boxW = w * 0.34f, boxH = h * 0.26f;
            float left = w - boxW - 12, top = h - boxH - 90;
            android.graphics.Paint bg = new android.graphics.Paint();
            bg.setColor(0xCC000000);
            canvas.drawRect(left, top, left + boxW, top + boxH, bg);
            android.graphics.Paint frame = new android.graphics.Paint();
            frame.setColor(0x66FFFFFF);
            frame.setStyle(android.graphics.Paint.Style.STROKE);
            frame.setStrokeWidth(1f);
            canvas.drawRect(left, top, left + boxW, top + boxH, frame);

            if (mode == MODE_WAVE) {
                android.graphics.Paint p = new android.graphics.Paint();
                p.setColor(0xFF66E08A);
                p.setStrokeWidth(1.6f);
                for (int i = 0; i < 128; i++) {
                    float x = left + boxW * i / 128f;
                    float y = top + boxH * (1f - wave[i] / 255f);
                    canvas.drawLine(x, top + boxH / 2f, x, y, p);
                }
                // IRE 参考线
                android.graphics.Paint ire = new android.graphics.Paint();
                ire.setColor(0x33FFFFFF);
                ire.setStrokeWidth(1f);
                for (int k = 0; k <= 4; k++) {
                    float y = top + boxH * k / 4f;
                    canvas.drawLine(left, y, left + boxW, y, ire);
                }
            } else {
                android.graphics.Paint p = new android.graphics.Paint();
                for (int y = 0; y < 64; y++) {
                    for (int x = 0; x < 64; x++) {
                        int d = vec[y * 64 + x];
                        if (d <= 0) continue;
                        int alpha = Math.min(255, 30 + d * 40);
                        p.setColor((alpha << 24) | 0x00E8B04B);
                        float px = left + boxW * x / 64f;
                        float py = top + boxH * y / 64f;
                        canvas.drawRect(px, py, px + boxW / 64f, py + boxH / 64f, p);
                    }
                }
            }
        }
    }

    /** 网格 / 安全框覆盖层。 */
    private static class GridOverlay extends View {
        boolean showGrid = false;
        boolean showSafe = false;

        GridOverlay(android.content.Context c) {
            super(c);
        }

        @Override
        protected void onDraw(android.graphics.Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth(), h = getHeight();
            android.graphics.Paint p = new android.graphics.Paint();
            p.setColor(0x66FFFFFF);
            p.setStrokeWidth(1.5f);
            p.setStyle(android.graphics.Paint.Style.STROKE);
            if (showGrid) {
                for (int i = 1; i < 3; i++) {
                    canvas.drawLine(w * i / 3f, 0, w * i / 3f, h, p);
                    canvas.drawLine(0, h * i / 3f, w, h * i / 3f, p);
                }
                android.graphics.Paint center = new android.graphics.Paint();
                center.setColor(0xCCFFD24A);
                center.setStrokeWidth(2f);
                canvas.drawLine(w / 2f - 20, h / 2f, w / 2f + 20, h / 2f, center);
                canvas.drawLine(w / 2f, h / 2f - 20, w / 2f, h / 2f + 20, center);
            }
            if (showSafe) {
                android.graphics.Paint safe = new android.graphics.Paint();
                safe.setColor(0x99FF6B6B);
                safe.setStrokeWidth(2f);
                safe.setStyle(android.graphics.Paint.Style.STROKE);
                canvas.drawRect(w * 0.05f, h * 0.05f, w * 0.95f, h * 0.95f, safe);
                safe.setColor(0x99FFC857);
                canvas.drawRect(w * 0.10f, h * 0.10f, w * 0.90f, h * 0.90f, safe);
            }
        }
    }

    private GridOverlay overlay;
    private ScopeOverlay scope;

    /** 关于：构建信息 + 明确标注「已验证 / 未验证」。 */
    private void showAboutDialog() {
        StringBuilder sb = new StringBuilder();
        try {
            android.content.pm.PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            sb.append("官方 App：").append(pi.versionName)
                    .append("（").append(pi.versionCode).append("）\n\n");
        } catch (Throwable ignored) {
        }
        sb.append("扩展页：USB-C 直连相机\n\n");
        sb.append("【已内置并验证结构】\n");
        sb.append("· 协议栈：PtpUsbTransport + LumixCamera + LiveviewLoop\n");
        sb.append("· 控制：AF / 拍照 / 录像 / ISO / 快门 / EV\n");
        sb.append("· 监看：LUT(6) / 峰值 / 斑马 / 伪色 / 波形 / 矢量\n");
        sb.append("· 构图：网格 / 安全框 / 2x 放大\n");
        sb.append("· 日志：导出 Download（UTF-8 BOM）/ 清空\n\n");
        sb.append("【未真机确认】\n");
        sb.append("· 取景是否出画面（需 PC(Tether) + USB 权限）\n");
        sb.append("· 上述按钮在真机上的实际效果\n\n");
        sb.append("【排障】点「自检」看 9 步结果\n");
        sb.append("日志类：");
        try {
            Class.forName("com.lumixmonitor.ptp.PtpLog");
            sb.append("可加载");
        } catch (Throwable t) {
            sb.append("缺失");
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("关于扩展页")
                .setMessage(sb.toString())
                .setPositiveButton("好", null)
                .show();
    }

    /** 一键自检：把每一步结果写在大字屏幕上，一张截图就能定位问题。 */
    private void runSelfTest() {
        final TextView report = new TextView(this);
        report.setTextColor(0xFFE8EEF5);
        report.setTextSize(13f);
        report.setPadding(dp(14), dp(20), dp(14), dp(14));
        report.setText("自检进行中…\n");
        report.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                recreate();
            }
        });
        setContentView(report);

        new Thread(new Runnable() {
            public void run() {
                final StringBuilder sb = new StringBuilder();
                Runnable flush = new Runnable() {
                    public void run() {
                        report.setText(sb.toString() + "\n（点屏幕返回）");
                    }
                };
                java.lang.reflect.Method m;
                try {
                    sb.append("[1] USB 服务: ");
                    android.hardware.usb.UsbManager um =
                            (android.hardware.usb.UsbManager) getSystemService(USB_SERVICE);
                    sb.append(um == null ? "不可用" : "OK").append("\n");
                    ui.post(flush);

                    sb.append("[2] 设备列表: ");
                    if (um == null) {
                        sb.append("无法枚举\n");
                    } else {
                        int n = um.getDeviceList().size();
                        sb.append(n).append(" 个\n");
                        for (android.hardware.usb.UsbDevice d : um.getDeviceList().values()) {
                            sb.append("    ").append(d.getDeviceName())
                                    .append("  VID=0x").append(Integer.toHexString(d.getVendorId()))
                                    .append(" PID=0x").append(Integer.toHexString(d.getProductId()))
                                    .append(d.getVendorId() == 0x04DA ? "  <== 松下" : "")
                                    .append("\n");
                        }
                    }
                    ui.post(flush);

                    android.hardware.usb.UsbDevice target = findCamDevice(um);
                    sb.append("[3] 松下相机: ").append(target == null ? "未找到" : target.getDeviceName()).append("\n");
                    ui.post(flush);
                    if (target == null) {
                        sb.append("\n结论：相机没有被手机识别，检查线材/USB 模式\n");
                        ui.post(flush);
                        return;
                    }

                    sb.append("[4] USB 权限: ").append(um != null && um.hasPermission(target) ? "已授予" : "未授予").append("\n");
                    ui.post(flush);
                    if (um != null && !um.hasPermission(target)) {
                        sb.append("\n结论：需要授予 USB 权限（回到页面点允许）\n");
                        ui.post(flush);
                        return;
                    }

                    sb.append("[5] 加载协议类: ");
                    Class<?> cc = Class.forName("com.lumixmonitor.usb.LumixUsbConnector");
                    sb.append("OK\n");
                    ui.post(flush);

                    sb.append("[6] 打开传输层: ");
                    java.lang.reflect.Method open = cc.getMethod("open", android.hardware.usb.UsbDevice.class);
                    Object connector2 = cc.getConstructor(android.content.Context.class)
                            .newInstance(getApplicationContext());
                    Object transport = open.invoke(connector2, target);
                    sb.append(transport == null ? "失败" : "OK").append("\n");
                    ui.post(flush);

                    sb.append("[7] 建会话 + 相机对象: ");
                    Class<?> camCls = Class.forName("com.lumixmonitor.lumix.LumixCamera");
                    Object cam = camCls.getConstructor(transport.getClass()).newInstance(transport);
                    camCls.getMethod("open").invoke(cam);
                    sb.append("OK\n");
                    ui.post(flush);

                    sb.append("[8] 启动取景: ");
                    camCls.getMethod("startLiveview").invoke(cam);
                    sb.append("OK\n");
                    ui.post(flush);

                    sb.append("[9] 读一帧: ");
                    Object frame = null;
                    try {
                        java.lang.reflect.Method gl = camCls.getMethod("getLiveviewImage", int.class);
                        gl.setAccessible(true);
                        frame = gl.invoke(cam, 6000);
                    } catch (NoSuchMethodException e) {
                        java.lang.reflect.Method gl = camCls.getMethod("getLiveviewImage");
                        frame = gl.invoke(cam);
                    }
                    sb.append(frame == null ? "超时/无帧" : "✓ 拿到帧").append("\n");
                    ui.post(flush);

                    sb.append("\n全部完成。若 [9] 是 ✓，说明协议通、只是显示层问题。\n");
                    PtpLogAdd(sb.toString());
                } catch (Throwable e) {
                    Throwable c = e.getCause() != null ? e.getCause() : e;
                    sb.append("\n异常：").append(c.getClass().getSimpleName())
                            .append(": ").append(c.getMessage()).append("\n");
                }
                ui.post(flush);
            }
        }).start();
    }

    private void PtpLogAdd(String text) {
        try {
            Class<?> logCls = Class.forName("com.lumixmonitor.ptp.PtpLog");
            Object inst = logCls.getField("INSTANCE").get(null);
            logCls.getMethod("add", String.class).invoke(inst, "[自检] " + text);
        } catch (Throwable ignored) {
        }
    }

    private Button mk(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(13f);
        b.setOnClickListener(l);
        return b;
    }

    // ---------------------------------------------------------------- 反射连接

    private void connect() {
        final android.hardware.usb.UsbManager um =
                (android.hardware.usb.UsbManager) getSystemService(USB_SERVICE);
        if (um == null) {
            say("找不到 USB 服务");
            return;
        }
        android.hardware.usb.UsbDevice device = null;
        for (android.hardware.usb.UsbDevice d : um.getDeviceList().values()) {
            if (d.getVendorId() == 0x04DA) {
                device = d;
                break;
            }
        }
        if (device == null) {
            say("没找到松下相机（04DA）。请插好 USB-C 线并把相机设为 PC(Tether)");
            return;
        }
        final android.hardware.usb.UsbDevice target = device;
        new Thread(new Runnable() {
            public void run() {
                try {
                    Class<?> cc = Class.forName("com.lumixmonitor.usb.LumixUsbConnector");
                    Constructor<?> ctor = cc.getConstructor(android.content.Context.class);
                    connector = ctor.newInstance(getApplicationContext());
                    if (!um.hasPermission(target)) {
                        say("等待 USB 授权…");
                        requestSystemPermission(um, target);
                        return;
                    }
                    openDevice(um, target);
                } catch (Throwable t) {
                    say("连接失败：" + t.getClass().getSimpleName() + " " + (t.getMessage() == null ? "" : t.getMessage()));
                }
            }
        }).start();
    }

    private void requestSystemPermission(android.hardware.usb.UsbManager um,
                                         android.hardware.usb.UsbDevice device) {
        try {
            android.content.Intent intent = new android.content.Intent("com.lumixmonitor.entry.USB_PERM");
            intent.setPackage(getPackageName());
            int flags = (android.os.Build.VERSION.SDK_INT >= 31)
                    ? android.app.PendingIntent.FLAG_MUTABLE : 0;
            android.app.PendingIntent pi = android.app.PendingIntent.getBroadcast(this, 0, intent, flags);
            um.requestPermission(device, pi);
        } catch (Throwable t) {
            say("权限请求失败：" + t.getClass().getSimpleName());
        }
    }

    private void openDevice(final android.hardware.usb.UsbManager um,
                            final android.hardware.usb.UsbDevice device) {
        new Thread(new Runnable() {
            public void run() {
                try {
                    if (connector == null) {
                        Class<?> cc = Class.forName("com.lumixmonitor.usb.LumixUsbConnector");
                        connector = cc.getConstructor(android.content.Context.class)
                                .newInstance(getApplicationContext());
                    }
                    Method open = connector.getClass().getMethod("open",
                            android.hardware.usb.UsbDevice.class);
                    Object transport = open.invoke(connector, device);
                    Class<?> camCls = Class.forName("com.lumixmonitor.lumix.LumixCamera");
                    camera = camCls.getConstructor(transport.getClass().getInterfaces().length > 0
                            ? transport.getClass().getInterfaces()[0]
                            : transport.getClass()).newInstance(transport);
                    camCls.getMethod("open").invoke(camera);
                    say("相机已连接 " + device.getDeviceName() + "，启动取景…");
                    startLiveview(camCls);
                } catch (Throwable t) {
                    Throwable cause = t.getCause() != null ? t.getCause() : t;
                    say("打开失败：" + cause.getClass().getSimpleName() + " "
                            + (cause.getMessage() == null ? "" : cause.getMessage()));
                }
            }
        }).start();
    }

    /** 用动态代理实现 Kotlin 的 Function1/Function2 回调，避免编译期引用 kotlin 类型。 */
    private Object proxy(final java.lang.reflect.Method handler, final Object target) {
        Class<?>[] ifaces = (Class<?>[]) null;
        return null;
    }

    private void startLiveview(Class<?> camCls) {
        try {
            Class<?> loopCls = Class.forName("com.lumixmonitor.lumix.LiveviewLoop");
            Class<?> f1 = Class.forName("kotlin.jvm.functions.Function1");
            Class<?> f2 = Class.forName("kotlin.jvm.functions.Function2");
            Class<?> f0 = Class.forName("kotlin.jvm.functions.Function0");
            Class<?> unitCls = Class.forName("kotlin.Unit");
            Object unit = unitCls.getField("INSTANCE").get(null);

            Object onFrame = java.lang.reflect.Proxy.newProxyInstance(
                    f2.getClassLoader(), new Class<?>[]{f2},
                    new java.lang.reflect.InvocationHandler() {
                        public Object invoke(Object proxy, java.lang.reflect.Method m, Object[] args) {
                            if (args != null && args.length >= 1 && args[0] instanceof Bitmap) {
                                showFrame((Bitmap) args[0]);
                            }
                            return unitOf();
                        }
                    });
            Object onError = java.lang.reflect.Proxy.newProxyInstance(
                    f1.getClassLoader(), new Class<?>[]{f1},
                    new java.lang.reflect.InvocationHandler() {
                        public Object invoke(Object proxy, java.lang.reflect.Method m, Object[] args) {
                            if (args != null && args.length >= 1 && args[0] instanceof Throwable) {
                                Throwable e = (Throwable) args[0];
                                say("取景错误：" + e.getClass().getSimpleName());
                            }
                            return unitOf();
                        }
                    });
            Object onStopped = java.lang.reflect.Proxy.newProxyInstance(
                    f1.getClassLoader(), new Class<?>[]{f1},
                    new java.lang.reflect.InvocationHandler() {
                        public Object invoke(Object proxy, java.lang.reflect.Method m, Object[] args) {
                            return unitOf();
                        }
                    });
            Object onDead = java.lang.reflect.Proxy.newProxyInstance(
                    f0.getClassLoader(), new Class<?>[]{f0},
                    new java.lang.reflect.InvocationHandler() {
                        public Object invoke(Object proxy, java.lang.reflect.Method m, Object[] args) {
                            say("取景中断，需要重新连接");
                            return unitOf();
                        }
                    });

            java.lang.reflect.Constructor<?> ctor = loopCls.getConstructor(
                    camCls, f2, f1, f1, f0);
            loop = ctor.newInstance(camera, onFrame, onError, onStopped, onDead);
            loopCls.getMethod("start").invoke(loop);
            say("取景已启动，等待画面…");
            ui.removeCallbacks(watchdog);
            ui.postDelayed(watchdog, 5000);
        } catch (Throwable t) {
            Throwable cause = t.getCause() != null ? t.getCause() : t;
            say("取景启动失败：" + cause.getClass().getSimpleName() + " "
                    + (cause.getMessage() == null ? "" : cause.getMessage()));
        }
    }

    /** kotlin.Unit.INSTANCE（反射取，避免静态引用）。 */
    private Object unitOf() {
        try {
            return Class.forName("kotlin.Unit").getField("INSTANCE").get(null);
        } catch (Throwable t) {
            return null;
        }
    }

    /** Tools overlay: peaking / zebra / false color on the received bitmap. */
    private Bitmap applyToolOverlays(Bitmap src) {
        if (!peakOn && !zebraOn && !falseColorOn) return src;
        int w = src.getWidth(), h = src.getHeight();
        int[] px = new int[w * h];
        src.getPixels(px, 0, w, 0, 0, w, h);
        int[] out = new int[w * h];
        System.arraycopy(px, 0, out, 0, px.length);
        for (int y = 1; y < h - 1; y++) {
            for (int x = 1; x < w - 1; x++) {
                int i = y * w + x;
                int c = px[i];
                int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, b = c & 0xFF;
                int luma = (r * 299 + g * 587 + b * 114) / 1000;
                if (falseColorOn) {
                    int col;
                    if (luma < 20) col = 0xFF3000FF;
                    else if (luma < 40) col = 0xFF0060FF;
                    else if (luma < 60) col = 0xFF00C0FF;
                    else if (luma < 75) col = 0xFF00FF80;
                    else if (luma < 90) col = 0xFFB0FF00;
                    else if (luma < 100) col = 0xFFFFFF00;
                    else col = 0xFFFF0000;
                    out[i] = col;
                    continue;
                }
                if (zebraOn && luma >= 95) {
                    if (((x + y) / 6) % 2 == 0) out[i] = 0xFFFF00FF;
                    continue;
                }
                if (peakOn) {
                    int l = px[i - 1] & 0xFF, rr = px[i + 1] & 0xFF;
                    int u = px[i - w] & 0xFF, d = px[i + w] & 0xFF;
                    if (Math.abs(rr - l) + Math.abs(d - u) > 60) out[i] = 0xFFFF3030;
                }
            }
        }
        return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888);
    }

    /** Log menu: export to Download or clear. */
    /** 循环切换 LUT：关 → Backlight → Clear → Filmlike → … */
    private void cycleLut() {
        lutIdx++;
        if (lutIdx >= lutFiles.length) {
            lutIdx = -1;
            lutObj = null;
            lutName = "";
            say("LUT 关闭");
            return;
        }
        final String file = lutFiles[lutIdx];
        new Thread(new Runnable() {
            public void run() {
                try {
                    java.io.InputStream in = getAssets().open("luts/" + file);
                    java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
                    in.close();
                    String text = new String(bo.toByteArray(), "UTF-8");
                    Class<?> lutCls = Class.forName("com.lumixmonitor.lut.CubeLut");
                    Object companion = lutCls.getField("Companion").get(null);
                    java.lang.reflect.Method parse = companion.getClass().getMethod(
                            "parse", String.class, String.class);
                    lutObj = parse.invoke(companion, text, file.replace(".cube", ""));
                    lutName = file.replace(".cube", "");
                    say("LUT: " + lutName);
                } catch (Throwable e) {
                    Throwable c = e.getCause() != null ? e.getCause() : e;
                    say("LUT 加载失败：" + c.getClass().getSimpleName());
                }
            }
        }).start();
    }

    /** 把 LUT 应用到帧上（反射调用 CubeLut.apply）。 */
    private Bitmap applyLut(Bitmap src) {
        if (lutObj == null) return src;
        try {
            java.lang.reflect.Method ap = lutObj.getClass().getMethod(
                    "apply", Bitmap.class, float.class);
            Object out = ap.invoke(lutObj, src, 1.0f);
            return out instanceof Bitmap ? (Bitmap) out : src;
        } catch (Throwable t) {
            return src;
        }
    }

    private void showLogMenu() {
        final String[] items = {"导出日志到 Download", "清空日志"};
        new android.app.AlertDialog.Builder(this)
                .setTitle("日志")
                .setItems(items, new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int which) {
                        if (which == 0) exportLog(); else clearLog();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void exportLog() {
        try {
            Class<?> logCls = Class.forName("com.lumixmonitor.ptp.PtpLog");
            Object inst = logCls.getField("INSTANCE").get(null);
            String dump = String.valueOf(logCls.getMethod("dump").invoke(inst));
            String name = "lumix-ext-" + System.currentTimeMillis() + ".txt";
            android.content.ContentValues cv = new android.content.ContentValues();
            cv.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, name);
            cv.put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "text/plain");
            cv.put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH,
                    android.os.Environment.DIRECTORY_DOWNLOADS);
            android.net.Uri uri = getContentResolver()
                    .insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) {
                say("导出失败：无法创建文件");
                return;
            }
            java.io.OutputStream os = getContentResolver().openOutputStream(uri);
            os.write(new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF});
            os.write(dump.getBytes("UTF-8"));
            os.close();
            say("日志已导出：Download/" + name);
        } catch (Throwable t) {
            say("导出失败：" + t.getClass().getSimpleName());
        }
    }

    private void clearLog() {
        try {
            Class<?> logCls = Class.forName("com.lumixmonitor.ptp.PtpLog");
            Object inst = logCls.getField("INSTANCE").get(null);
            logCls.getMethod("clear").invoke(inst);
            say("日志已清空");
        } catch (Throwable t) {
            say("清空失败：" + t.getClass().getSimpleName());
        }
    }

    /** 计算波形/矢量数据（抽样，保证每帧计算量小）。 */
    private void computeScope(Bitmap bmp) {
        if (scope == null || scope.mode == ScopeOverlay.MODE_OFF) return;
        try {
            int w = bmp.getWidth(), h = bmp.getHeight();
            int step = Math.max(1, w / 128);
            int[] wave = new int[128];
            int[] vec = new int[64 * 64];
            for (int x = 0, bi = 0; x < w && bi < 128; x += step, bi++) {
                int sum = 0, n = 0;
                for (int y = 0; y < h; y += Math.max(1, h / 32)) {
                    int c = bmp.getPixel(x, y);
                    int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, b = c & 0xFF;
                    sum += (r * 299 + g * 587 + b * 114) / 1000;
                    n++;
                    int u = (int) (-0.169f * r - 0.331f * g + 0.5f * b + 128);
                    int v = (int) (0.5f * r - 0.419f * g - 0.081f * b + 128);
                    int ux = Math.max(0, Math.min(63, u * 64 / 256));
                    int vy = Math.max(0, Math.min(63, 63 - v * 64 / 256));
                    vec[vy * 64 + ux]++;
                }
                wave[bi] = n == 0 ? 0 : sum / n;
            }
            scope.setData(wave, vec);
        } catch (Throwable ignored) {
        }
    }

    private void showFrame(final Bitmap bmp) {
        frames++;
        computeScope(bmp);
        ui.post(new Runnable() {
            public void run() {
                if (preview != null) preview.setImageBitmap(applyToolOverlays(applyLut(bmp)));
                if (status != null && frames % 10 == 1) {
                    status.setText("USB-C 直连 · " + bmp.getWidth() + "x" + bmp.getHeight()
                            + "   帧 " + frames);
                }
            }
        });
    }

    private void callCamera(final String method) {
        new Thread(new Runnable() {
            public void run() {
                if (camera == null) {
                    say("相机未连接");
                    return;
                }
                long t0 = System.currentTimeMillis();
                try {
                    Object r = camera.getClass().getMethod(method).invoke(camera);
                    boolean ok = Boolean.TRUE.equals(r);
                    say(method + (ok ? " OK" : " 失败") + " (" + (System.currentTimeMillis() - t0) + "ms)");
                } catch (Throwable t) {
                    say(method + " 异常：" + t.getClass().getSimpleName());
                }
            }
        }).start();
    }

    private void toggleMovie() {
        final boolean start = !recording;
        new Thread(new Runnable() {
            public void run() {
                if (camera == null) {
                    say("相机未连接");
                    return;
                }
                try {
                    Object r = camera.getClass().getMethod("movieRecord", boolean.class)
                            .invoke(camera, start);
                    boolean ok = Boolean.TRUE.equals(r);
                    if (ok) recording = start;
                    say((start ? "开始录像" : "停止录像") + (ok ? " OK" : " 失败"));
                } catch (Throwable t) {
                    say("录像异常：" + t.getClass().getSimpleName());
                }
            }
        }).start();
    }

    private int shutterIdx = 4;
    private final String[] shutterTable = {"1/2000", "1/1000", "1/500", "1/250", "1/125",
            "1/60", "1/30", "1/15", "1/8", "1/4", "1/2", "1"};

    private void changeShutter(final int delta) {
        new Thread(new Runnable() {
            public void run() {
                if (camera == null) {
                    say("相机未连接");
                    return;
                }
                shutterIdx = Math.max(0, Math.min(shutterTable.length - 1, shutterIdx + delta));
                String label = shutterTable[shutterIdx];
                try {
                    Object r = camera.getClass().getMethod("setShutterSpeed", String.class)
                            .invoke(camera, label);
                    say("快门 " + label + (Boolean.TRUE.equals(r) ? " OK" : " 失败"));
                } catch (Throwable e) {
                    say("快门异常：" + e.getClass().getSimpleName());
                }
            }
        }).start();
    }

    private int evIdx = 3;
    private final String[] evTable = {"-3", "-2", "-1", "0", "1", "2", "3"};

    private void changeEv(final int delta) {
        new Thread(new Runnable() {
            public void run() {
                if (camera == null) {
                    say("相机未连接");
                    return;
                }
                evIdx = Math.max(0, Math.min(evTable.length - 1, evIdx + delta));
                String v = evTable[evIdx];
                try {
                    Object r = camera.getClass().getMethod("setExposureCompensation", String.class)
                            .invoke(camera, v);
                    say("曝光补偿 " + v + (Boolean.TRUE.equals(r) ? " OK" : " 失败"));
                } catch (Throwable e) {
                    say("曝光补偿异常：" + e.getClass().getSimpleName());
                }
            }
        }).start();
    }

    private void changeIso(final int delta) {
        new Thread(new Runnable() {
            public void run() {
                if (camera == null) {
                    say("相机未连接");
                    return;
                }
                isoIndex = Math.max(0, Math.min(isoTable.length - 1, isoIndex + delta));
                int v = isoTable[isoIndex];
                try {
                    Object r;
                    if (v == 0x7FFFFFFF) {
                        r = camera.getClass().getMethod("setIsoAuto").invoke(camera);
                    } else {
                        r = camera.getClass().getMethod("setIso", int.class).invoke(camera, v);
                    }
                    boolean ok = Boolean.TRUE.equals(r);
                    say("ISO " + (v == 0x7FFFFFFF ? "auto" : String.valueOf(v))
                            + (ok ? " OK" : " 失败"));
                } catch (Throwable t) {
                    say("ISO 异常：" + t.getClass().getSimpleName());
                }
            }
        }).start();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (camera == null) {
            ui.postDelayed(new Runnable() {
                public void run() {
                    try {
                        connect();
                    } catch (Throwable ignored) {
                    }
                }
            }, 400);
        }
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacks(watchdog);
        try {
            unregisterReceiver(permReceiver);
        } catch (Throwable ignored) {
        }
        try {
            if (loop != null) loop.getClass().getMethod("stop").invoke(loop);
        } catch (Throwable ignored) {
        }
        try {
            if (camera != null) camera.getClass().getMethod("close").invoke(camera);
        } catch (Throwable ignored) {
        }
        super.onDestroy();
    }
}
