package com.lumixmonitor.entry;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * 采集卡监看页（塞进官方 LUMIX Sync，全部内置，不依赖外部 App）。
 *
 * 用反射调用 UVCAndroid 的 CameraHelper，避免类加载期校验导致闪退；
 * 切分辨率后重新 addSurface + startPreview，解决"切完黑屏"。
 */
public class UvcExtActivity extends Activity {

    private static final String ACTION_PERM = "com.lumixmonitor.entry.UVC_PERM";

    private SurfaceView surfaceView;
    private TextView status;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private Object helper;
    private Surface surface;
    private UsbDevice device;
    private boolean previewing = false;
    private boolean zoom = false;
    private Object prevSize = null;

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
        android.util.Log.i("LumixExtUvc", text);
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
            fatal("采集卡页初始化失败", t);
            return;
        }
        try {
            registerReceiverCompat(permReceiver, new IntentFilter(ACTION_PERM));
            start();
        } catch (Throwable t) {
            fatal("采集卡启动失败", t);
        }
    }

    private void registerReceiverCompat(BroadcastReceiver r, IntentFilter f) {
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            registerReceiver(r, f, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(r, f);
        }
    }

    /** 网格 / 安全框覆盖层（采集卡页）。 */
    private static class GuideOverlay extends android.view.View {
        boolean grid = false;
        boolean safe = false;

        GuideOverlay(android.content.Context c) {
            super(c);
        }

        @Override
        protected void onDraw(android.graphics.Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth(), h = getHeight();
            if (grid) {
                android.graphics.Paint p = new android.graphics.Paint();
                p.setColor(0x66FFFFFF);
                p.setStrokeWidth(1.5f);
                for (int i = 1; i < 3; i++) {
                    canvas.drawLine(w * i / 3f, 0, w * i / 3f, h, p);
                    canvas.drawLine(0, h * i / 3f, w, h * i / 3f, p);
                }
            }
            if (safe) {
                android.graphics.Paint s = new android.graphics.Paint();
                s.setStyle(android.graphics.Paint.Style.STROKE);
                s.setStrokeWidth(2f);
                s.setColor(0x99FF6B6B);
                canvas.drawRect(w * 0.05f, h * 0.05f, w * 0.95f, h * 0.95f, s);
                s.setColor(0x99FFC857);
                canvas.drawRect(w * 0.10f, h * 0.10f, w * 0.90f, h * 0.90f, s);
            }
        }
    }

    private GuideOverlay guide;

    /** 采集卡一键自检：判断库是否加载、设备是否可枚举、能否列模式。 */
    private void runSelfTest() {
        final TextView report = new TextView(this);
        report.setTextColor(0xFFE8EEF5);
        report.setTextSize(13f);
        report.setPadding(dp(14), dp(20), dp(14), dp(14));
        report.setText("自检中…\n");
        report.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                recreate();
            }
        });
        setContentView(report);

        new Thread(new Runnable() {
            public void run() {
                StringBuilder sb = new StringBuilder();
                try {
                    sb.append("[1] USB 服务: ");
                    UsbManager um = (UsbManager) getSystemService(USB_SERVICE);
                    sb.append(um == null ? "不可用" : "OK").append("\n");

                    sb.append("[2] 设备枚举: ");
                    if (um == null) {
                        sb.append("无法枚举\n");
                    } else {
                        int n = um.getDeviceList().size();
                        sb.append(n).append(" 个\n");
                        for (UsbDevice d : um.getDeviceList().values()) {
                            boolean isVideo = false;
                            for (int i = 0; i < d.getInterfaceCount(); i++) {
                                if (d.getInterface(i).getInterfaceClass() == UsbConstants.USB_CLASS_VIDEO) {
                                    isVideo = true;
                                    break;
                                }
                            }
                            sb.append("    ").append(d.getDeviceName())
                                    .append("  VID=0x").append(Integer.toHexString(d.getVendorId()))
                                    .append(" PID=0x").append(Integer.toHexString(d.getProductId()))
                                    .append(isVideo ? "  <== UVC" : "")
                                    .append("\n");
                        }
                    }

                    sb.append("[3] 加载 UVC 库: ");
                    Object h;
                    try {
                        Class<?> cls = Class.forName("com.herohan.uvcapp.CameraHelper");
                        h = cls.getConstructor().newInstance();
                        sb.append("OK\n");
                    } catch (Throwable e) {
                        sb.append("失败 -> ").append(e.getClass().getSimpleName())
                                .append(e.getMessage() == null ? "" : (": " + e.getMessage())).append("\n");
                        sb.append("\n结论：UVC 库不可用（原生 .so 未加载或类缺失）\n");
                        ui.post(setText(report, sb));
                        return;
                    }

                    sb.append("[4] 原生库 libuvc: ");
                    try {
                        System.loadLibrary("uvc");
                        sb.append("可加载\n");
                    } catch (Throwable e) {
                        sb.append("未找到（").append(e.getClass().getSimpleName()).append("）\n");
                    }

                    sb.append("[5] selectDevice + openCamera: ");
                    UsbDevice dev = findVideoDevice();
                    if (dev == null) {
                        sb.append("没有 UVC 设备\n");
                        ui.post(setText(report, sb));
                        return;
                    }
                    try {
                        h.getClass().getMethod("selectDevice", UsbDevice.class).invoke(h, dev);
                        h.getClass().getMethod("openCamera").invoke(h);
                        sb.append("OK\n");
                    } catch (Throwable e) {
                        Throwable c = e.getCause() != null ? e.getCause() : e;
                        sb.append("失败 -> ").append(c.getClass().getSimpleName()).append("\n");
                    }

                    sb.append("[6] 读取模式列表: ");
                    Thread.sleep(1200);
                    try {
                        Object list = h.getClass().getMethod("getSupportedSizeList").invoke(h);
                        if (list instanceof List) {
                            sb.append(((List<?>) list).size()).append(" 个模式\n");
                            int shown = 0;
                            for (Object s : (List<?>) list) {
                                int w = s.getClass().getField("width").getInt(s);
                                int hh = s.getClass().getField("height").getInt(s);
                                Object fps = s.getClass().getField("fpsList").get(s);
                                sb.append("    ").append(w).append("x").append(hh)
                                        .append("  fps=").append(fps).append("\n");
                                if (++shown >= 8) break;
                            }
                        } else {
                            sb.append("返回空\n");
                        }
                    } catch (Throwable e) {
                        sb.append("失败 -> ").append(e.getClass().getSimpleName()).append("\n");
                    }

                    sb.append("\n完成。若 [5][6] 都 OK，说明库与设备都正常，黑屏只是渲染问题。\n");
                } catch (Throwable e) {
                    sb.append("\n异常：").append(e.getClass().getSimpleName()).append("\n");
                }
                ui.post(setText(report, sb));
            }
        }).start();
    }

    private Runnable setText(final TextView tv, final StringBuilder sb) {
        return new Runnable() {
            public void run() {
                tv.setText(sb.toString() + "\n（点屏幕返回）");
            }
        };
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        surfaceView = new SurfaceView(this);
        root.addView(surfaceView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        surfaceView.getHolder().addCallback(new SurfaceHolder.Callback() {
            public void surfaceCreated(SurfaceHolder h) {
                surface = h.getSurface();
                if (previewing) attachAndStart();
            }

            public void surfaceChanged(SurfaceHolder h, int f, int w, int hh) {
            }

            public void surfaceDestroyed(SurfaceHolder h) {
                surface = null;
                detach();
            }
        });

        guide = new GuideOverlay(this);
        root.addView(guide, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        status = new TextView(this);
        status.setTextColor(Color.WHITE);
        status.setTextSize(14f);
        status.setText("正在查找采集卡…" + (lastStep().isEmpty() ? "" : "\n上次停在：" + lastStep()));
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

        bar.addView(mk("分辨率", new View.OnClickListener() {
            public void onClick(View v) {
                showModes();
            }
        }));
        bar.addView(mk("快照", new View.OnClickListener() {
            public void onClick(View v) {
                exportSnapshot();
            }
        }));
        bar.addView(mk("关于", new View.OnClickListener() {
            public void onClick(View v) {
                showAbout();
            }
        }));
        bar.addView(mk("自检", new View.OnClickListener() {
            public void onClick(View v) {
                runSelfTest();
            }
        }));
        bar.addView(mk("网格", new View.OnClickListener() {
            public void onClick(View v) {
                if (guide != null) {
                    guide.grid = !guide.grid;
                    guide.invalidate();
                    say("网格 " + (guide.grid ? "开" : "关"));
                }
            }
        }));
        bar.addView(mk("安全框", new View.OnClickListener() {
            public void onClick(View v) {
                if (guide != null) {
                    guide.safe = !guide.safe;
                    guide.invalidate();
                    say("安全框 " + (guide.safe ? "开" : "关"));
                }
            }
        }));
        bar.addView(mk("2x", new View.OnClickListener() {
            public void onClick(View v) {
                zoom = !zoom;
                surfaceView.setScaleX(zoom ? 2f : 1f);
                surfaceView.setScaleY(zoom ? 2f : 1f);
                say(zoom ? "放大 2x" : "1x");
            }
        }));
        bar.addView(mk("日志", new View.OnClickListener() {
            public void onClick(View v) {
                showLogMenu();
            }
        }));
        bar.addView(mk("关闭", new View.OnClickListener() {
            public void onClick(View v) {
                finish();
            }
        }));

        setContentView(root);
    }

    private Button mk(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(13f);
        b.setOnClickListener(l);
        return b;
    }

    // ------------------------------------------------------------- 设备与权限

    private UsbDevice findVideoDevice() {
        UsbManager um = (UsbManager) getSystemService(USB_SERVICE);
        if (um == null) return null;
        for (UsbDevice d : um.getDeviceList().values()) {
            for (int i = 0; i < d.getInterfaceCount(); i++) {
                if (d.getInterface(i).getInterfaceClass() == UsbConstants.USB_CLASS_VIDEO) {
                    return d;
                }
            }
        }
        return null;
    }

    private final BroadcastReceiver permReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            boolean granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false);
            if (granted) {
                openCamera();
            } else {
                say("USB 权限被拒绝");
            }
        }
    };

    private void start() {
        device = findVideoDevice();
        if (device == null) {
            say("没找到采集卡（UVC 设备）。请插好 HDMI 采集卡");
            return;
        }
        say("找到采集卡：" + device.getDeviceName());
        UsbManager um = (UsbManager) getSystemService(USB_SERVICE);
        if (um != null && !um.hasPermission(device)) {
            Intent i = new Intent(ACTION_PERM);
            i.setPackage(getPackageName());
            int flags = (android.os.Build.VERSION.SDK_INT >= 31)
                    ? android.app.PendingIntent.FLAG_MUTABLE : 0;
            um.requestPermission(device,
                    android.app.PendingIntent.getBroadcast(this, 0, i, flags));
            say("等待 USB 授权…");
            return;
        }
        openCamera();
    }

    private void openCamera() {
        new Thread(new Runnable() {
            public void run() {
                try {
                    if (helper == null) {
                        Class<?> cls = Class.forName("com.herohan.uvcapp.CameraHelper");
                        helper = cls.getConstructor().newInstance();
                    }
                    helper.getClass().getMethod("selectDevice", UsbDevice.class)
                            .invoke(helper, device);
                    helper.getClass().getMethod("openCamera").invoke(helper);
                    previewing = true;
                    say("相机已打开，准备预览…");
                    // 打开后稍等再挂 Surface（避免过早 startPreview 黑屏）
                    ui.postDelayed(new Runnable() {
                        public void run() {
                            attachAndStart();
                        }
                    }, 600);
                } catch (Throwable t) {
                    Throwable c = t.getCause() != null ? t.getCause() : t;
                    say("打开失败：" + c.getClass().getSimpleName() + " "
                            + (c.getMessage() == null ? "" : c.getMessage()));
                }
            }
        }).start();
    }

    private boolean sizeChosen = false;

    /** 选一个最合适的初始分辨率（对齐老 App onOpened：优先 1920x1080）。 */
    private void chooseInitialSize() {
        if (helper == null || sizeChosen) return;
        try {
            Object list = helper.getClass().getMethod("getSupportedSizeList").invoke(helper);
            if (!(list instanceof List) || ((List<?>) list).isEmpty()) return;
            Object best = null;
            Object fallback = null;
            for (Object s : (List<?>) list) {
                int w = s.getClass().getField("width").getInt(s);
                int h = s.getClass().getField("height").getInt(s);
                if (fallback == null) fallback = s;
                if (w == 1920 && h == 1080) {
                    best = s;
                    break;
                }
                if (best == null && w >= 1280) best = s;
            }
            Object pick = best != null ? best : fallback;
            if (pick == null) return;
            helper.getClass().getMethod("setPreviewSize", pick.getClass()).invoke(helper, pick);
            prevSize = pick;
            sizeChosen = true;
            int w = pick.getClass().getField("width").getInt(pick);
            int h = pick.getClass().getField("height").getInt(pick);
            say("初始分辨率 " + w + "x" + h);
        } catch (Throwable t) {
            say("选分辨率失败：" + t.getClass().getSimpleName());
        }
    }

    /** 挂上 Surface 并启动预览（切换分辨率后也要重新走一遍）。 */
    private void attachAndStart() {
        if (helper == null || surface == null) return;
        try {
            chooseInitialSize();
            Method remove = helper.getClass().getMethod("removeSurface", Object.class);
            try {
                remove.invoke(helper, surface);
            } catch (Throwable ignored) {
            }
            helper.getClass().getMethod("addSurface", Object.class, boolean.class)
                    .invoke(helper, surface, false);
            helper.getClass().getMethod("startPreview").invoke(helper);
            say("预览已启动");
        } catch (Throwable t) {
            Throwable c = t.getCause() != null ? t.getCause() : t;
            say("预览启动失败：" + c.getClass().getSimpleName());
        }
    }

    private void detach() {
        if (helper == null) return;
        try {
            helper.getClass().getMethod("stopPreview").invoke(helper);
        } catch (Throwable ignored) {
        }
    }

    // ---------------------------------------------------------------- 分辨率

    private void showModes() {
        if (helper == null) {
            say("采集卡未打开");
            return;
        }
        try {
            Object list = helper.getClass().getMethod("getSupportedSizeList").invoke(helper);
            if (!(list instanceof List)) {
                say("采集卡没有上报模式");
                return;
            }
            List<?> sizes = (List<?>) list;
            final ArrayList<String> labels = new ArrayList<String>();
            final ArrayList<Object> refs = new ArrayList<Object>();
            final ArrayList<Integer> fpsSel = new ArrayList<Integer>();
            for (Object s : sizes) {
                int w = s.getClass().getField("width").getInt(s);
                int h = s.getClass().getField("height").getInt(s);
                int fps = s.getClass().getField("fps").getInt(s);
                Object fpsList = s.getClass().getField("fpsList").get(s);
                if (fpsList instanceof List && !((List<?>) fpsList).isEmpty()) {
                    for (Object f : (List<?>) fpsList) {
                        labels.add(w + "x" + h + " @" + f + "fps");
                        refs.add(s);
                        fpsSel.add(((Number) f).intValue());
                    }
                } else {
                    labels.add(w + "x" + h + (fps > 0 ? " @" + fps + "fps" : ""));
                    refs.add(s);
                    fpsSel.add(fps);
                }
            }
            final String[] arr = labels.toArray(new String[0]);
            new AlertDialog.Builder(this)
                    .setTitle("采集卡支持的模式（" + arr.length + "）")
                    .setItems(arr, new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface d, int which) {
                            applyMode(refs.get(which), fpsSel.get(which));
                        }
                    })
                    .setNegativeButton("取消", null)
                    .show();
        } catch (Throwable t) {
            say("读取模式失败：" + t.getClass().getSimpleName());
        }
    }

    private void applyMode(Object base, int fps) {
        Object before = prevSize;
        try {
            Object pick = base.getClass().getMethod("clone").invoke(base);
            pick.getClass().getField("fps").setInt(pick, fps);
            helper.getClass().getMethod("stopPreview").invoke(helper);
            try {
                helper.getClass().getMethod("removeSurface", Object.class).invoke(helper, surface);
            } catch (Throwable ignored) {
            }
            helper.getClass().getMethod("setPreviewSize", pick.getClass()).invoke(helper, pick);
            // 关键：切完等 300ms 让驱动重建管线，再重新挂 Surface 启动
            ui.postDelayed(new Runnable() {
                public void run() {
                    attachAndStart();
                }
            }, 300);
            int w = pick.getClass().getField("width").getInt(pick);
            int h = pick.getClass().getField("height").getInt(pick);
            prevSize = pick;
            say("已切换 " + w + "x" + h + " @" + fps + "fps");
        } catch (Throwable t) {
            say("切换失败：" + t.getClass().getSimpleName() + "，回退上一模式");
            restoreMode(before);
        }
    }

    /** 切换失败时回退到上一次成功的模式。 */
    private void restoreMode(Object size) {
        if (size == null || helper == null) return;
        try {
            helper.getClass().getMethod("stopPreview").invoke(helper);
            helper.getClass().getMethod("setPreviewSize", size.getClass()).invoke(helper, size);
            attachAndStart();
            say("已回退到上一分辨率");
        } catch (Throwable t) {
            say("回退失败：" + t.getClass().getSimpleName());
        }
    }

    // ------------------------------------------------------------------ 日志

    /** 导出采集卡状态快照 + 协议日志。 */
    private void exportSnapshot() {
        try {
            StringBuilder sb = new StringBuilder();
            sb.append("=== 采集卡监看 状态快照 ===\n");
            sb.append("时间: ").append(new java.text.SimpleDateFormat(
                    "yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(new java.util.Date())).append("\n");
            sb.append("helper: ").append(helper == null ? "null" : "ok").append("\n");
            sb.append("surface: ").append(surface == null ? "null" : "ok").append("\n");
            sb.append("previewing: ").append(previewing).append("\n");
            sb.append("sizeChosen: ").append(sizeChosen).append("\n");
            sb.append("device: ").append(device == null ? "null" : device.getDeviceName()).append("\n");
            sb.append("状态栏: ").append(status == null ? "" : status.getText()).append("\n");
            try {
                Object list = helper == null ? null
                        : helper.getClass().getMethod("getSupportedSizeList").invoke(helper);
                sb.append("模式数: ").append(list instanceof List ? ((List<?>) list).size() : -1).append("\n");
            } catch (Throwable t2) {
                sb.append("模式数: 读取失败\n");
            }
            sb.append("\n=== 协议日志 ===\n");
            try {
                Class<?> logCls = Class.forName("com.lumixmonitor.ptp.PtpLog");
                Object inst = logCls.getField("INSTANCE").get(null);
                sb.append(String.valueOf(logCls.getMethod("dump").invoke(inst)));
            } catch (Throwable t2) {
                sb.append("（日志类不可用）\n");
            }

            String name = "lumix-ext-uvc-" + System.currentTimeMillis() + ".txt";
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
            os.write(sb.toString().getBytes("UTF-8"));
            os.close();
            say("已导出：Download/" + name);
        } catch (Throwable t) {
            say("导出异常：" + t.getClass().getSimpleName());
        }
    }

    /** 构建信息：版本 / 库状态。 */
    private void showAbout() {
        StringBuilder sb = new StringBuilder();
        try {
            android.content.pm.PackageInfo pi = getPackageManager()
                    .getPackageInfo(getPackageName(), 0);
            sb.append("官方 App：").append(pi.versionName)
                    .append("（").append(pi.versionCode).append("）\n");
        } catch (Throwable ignored) {
        }
        sb.append("扩展页：采集卡监看\n");
        sb.append("UVC 类：");
        try {
            Class.forName("com.herohan.uvcapp.CameraHelper");
            sb.append("可加载\n");
        } catch (Throwable t) {
            sb.append("缺失\n");
        }
        sb.append("原生库：");
        try {
            System.loadLibrary("uvc");
            sb.append("libuvc 已加载\n");
        } catch (Throwable t) {
            sb.append("libuvc 不可用\n");
        }
        sb.append("日志类：");
        try {
            Class.forName("com.lumixmonitor.ptp.PtpLog");
            sb.append("可加载\n");
        } catch (Throwable t) {
            sb.append("缺失\n");
        }
        new AlertDialog.Builder(this)
                .setTitle("关于扩展页")
                .setMessage(sb.toString())
                .setPositiveButton("好", null)
                .show();
    }

    private void showLogMenu() {
        final String[] items = {"导出日志到 Download", "清空日志"};
        new AlertDialog.Builder(this)
                .setTitle("日志")
                .setItems(items, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int which) {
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

    @Override
    protected void onDestroy() {
        try {
            unregisterReceiver(permReceiver);
        } catch (Throwable ignored) {
        }
        try {
            if (helper != null) {
                helper.getClass().getMethod("stopPreview").invoke(helper);
                helper.getClass().getMethod("closeCamera").invoke(helper);
                helper.getClass().getMethod("release").invoke(helper);
            }
        } catch (Throwable ignored) {
        }
        super.onDestroy();
    }
}
