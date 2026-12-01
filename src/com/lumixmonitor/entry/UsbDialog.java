package com.lumixmonitor.entry;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

/**
 * USB-C 直连预览（以 Dialog 形式挂在官方 Activity 上）。
 *
 * 为什么用 Dialog 而不是新 Activity：
 *   新增 Activity 需要在 manifest 注册 + 类加载 + 主题适配，
 *   任何一环出问题都是"直接闪退"且拿不到信息。
 *   Dialog 只依赖宿主 Activity 的窗口，没有组件注册问题，失败也能在画面里显示原因。
 */
public class UsbDialog {

    private final Activity host;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private Dialog dialog;

    private ImageView preview;
    private TextView status;

    private Object connector;
    private Object camera;
    private Object loop;

    private boolean peak = false, zebra = false, falseColor = false, zoom = false;
    private int frames = 0;
    private boolean autoReconnect = false;
    private int lastFrames = -1;
    /** 监听相机属性变更（对齐老 App 的 onDevicePropChanged）。 */
    private void attachPropListener() {
        try {
            final Class<?> f1 = Class.forName("kotlin.jvm.functions.Function1");
            Object cb = java.lang.reflect.Proxy.newProxyInstance(
                    f1.getClassLoader(), new Class<?>[]{f1},
                    new java.lang.reflect.InvocationHandler() {
                        public Object invoke(Object p, Method m, Object[] a) {
                            if (a != null && a.length > 0 && a[0] instanceof Integer) {
                                android.util.Log.d("LumixExtUsbDialog",
                                        "属性变更 0x" + Integer.toHexString((Integer) a[0]));
                            }
                            return unit();
                        }
                    });
            java.lang.reflect.Field f = camera.getClass().getField("onDevicePropChanged");
            f.set(camera, cb);
        } catch (Throwable t) {
            android.util.Log.w("LumixExtUsbDialog", "监听属性变更失败", t);
        }
    }

    /** 相机被拔掉时提示（对齐老 App 的 detach 广播接收）。 */
    private final android.content.BroadcastReceiver detachReceiver =
            new android.content.BroadcastReceiver() {
        @Override
        public void onReceive(android.content.Context c, android.content.Intent i) {
            String action = i.getAction();
            if (android.hardware.usb.UsbManager.ACTION_USB_DEVICE_DETACHED.equals(action)) {
                say("相机已断开，等待重新插入…");
                teardown();
                autoReconnect = true;
            } else if (android.hardware.usb.UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(action)) {
                if (autoReconnect) {
                    autoReconnect = false;
                    say("检测到相机重新插入，重连中…");
                    ui.postDelayed(new Runnable() {
                        public void run() {
                            try {
                                connect();
                            } catch (Throwable t) {
                                say("重连失败：" + t.getClass().getSimpleName());
                            }
                        }
                    }, 800);
                }
            }
        }
    };

    private void registerDetach() {
        try {
            android.content.IntentFilter f = new android.content.IntentFilter();
            f.addAction(android.hardware.usb.UsbManager.ACTION_USB_DEVICE_DETACHED);
            f.addAction(android.hardware.usb.UsbManager.ACTION_USB_DEVICE_ATTACHED);
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                host.registerReceiver(detachReceiver, f, android.content.Context.RECEIVER_NOT_EXPORTED);
            } else {
                host.registerReceiver(detachReceiver, f);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 每 2 秒读一次 ISO / 快门，显示在状态栏（对齐老 App 的 refreshSettings）。 */
    private final Runnable pollProps = new Runnable() {
        public void run() {
            try {
                if (camera != null) {
                    int iso = readProp(0x02000020, 4);
                    int sh = readProp(0x02000030, 4);
                    String isoText = (iso == 0x7FFFFFFF) ? "auto" : String.valueOf(iso);
                    if (frames > 0) {
                        say("USB-C " + lastW + "x" + lastH + "  帧 " + frames
                                + "  ISO " + isoText + "  快门 " + sh);
                    }
                }
            } catch (Throwable ignored) {
            }
            ui.postDelayed(this, 2000);
        }
    };

    /** 读属性当前值（反射调用 LumixCamera.getDevicePropDesc + PropDesc.current）。 */
    private int readProp(int propCode, int size) {
        try {
            Object desc = camera.getClass()
                    .getMethod("getDevicePropDesc", int.class, int.class)
                    .invoke(camera, propCode, size);
            if (desc == null) return -1;
            Object cur = desc.getClass().getField("current").get(desc);
            return cur instanceof Integer ? (Integer) cur : -1;
        } catch (Throwable t) {
            return -1;
        }
    }

    private int lastW = 0, lastH = 0;

    private final Runnable watchdog = new Runnable() {
        public void run() {
            try {
                if (camera != null && frames == lastFrames) {
                    say("5 秒无画面，重发 startLiveview…");
                    new Thread(new Runnable() {
                        public void run() {
                            try {
                                camera.getClass().getMethod("stopLiveview").invoke(camera);
                                camera.getClass().getMethod("startLiveview").invoke(camera);
                            } catch (Throwable t) {
                                say("重启取景失败：" + t.getClass().getSimpleName());
                            }
                        }
                    }).start();
                }
                lastFrames = frames;
                ui.postDelayed(this, 5000);
            } catch (Throwable ignored) {
            }
        }
    };

    private UsbDialog(Activity host) {
        this.host = host;
    }

    /** 入口：官方首页按钮调用这里。 */
    public static void show(Activity host) {
        try {
            new UsbDialog(host).open();
        } catch (Throwable t) {
            try {
                new AlertDialog.Builder(host)
                        .setTitle("USB 预览启动失败")
                        .setMessage(t.getClass().getSimpleName() + ": " + t.getMessage())
                        .setPositiveButton("好", null)
                        .show();
            } catch (Throwable ignored) {
            }
        }
    }

    private int dp(int v) {
        return (int) (v * host.getResources().getDisplayMetrics().density);
    }

    private void say(final String text) {
        android.util.Log.i("LumixExtUsbDialog", text);
        ui.post(new Runnable() {
            public void run() {
                if (status != null) status.setText(text);
            }
        });
    }

    private void open() {
        FrameLayout root = new FrameLayout(host);
        root.setBackgroundColor(Color.BLACK);

        preview = new ImageView(host);
        preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
        root.addView(preview, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        status = new TextView(host);
        status.setTextColor(Color.WHITE);
        status.setTextSize(14f);
        status.setText("正在查找相机…");
        FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        slp.gravity = Gravity.TOP | Gravity.START;
        slp.setMargins(dp(12), dp(12), 0, 0);
        root.addView(status, slp);

        LinearLayout bottom = new LinearLayout(host);
        bottom.setOrientation(LinearLayout.VERTICAL);
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        blp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        blp.setMargins(0, 0, 0, dp(16));
        root.addView(bottom, blp);

        LinearLayout row1 = new LinearLayout(host);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        bottom.addView(row1);
        row1.addView(btn("AF", new View.OnClickListener() {
            public void onClick(View v) {
                call("autoFocus");
            }
        }));
        row1.addView(btn("拍照", new View.OnClickListener() {
            public void onClick(View v) {
                call("capture");
            }
        }));
        row1.addView(btn("录像", new View.OnClickListener() {
            public void onClick(View v) {
                call("movieRecord");
            }
        }));
        row1.addView(btn("关闭", new View.OnClickListener() {
            public void onClick(View v) {
                close();
            }
        }));

        LinearLayout row2 = new LinearLayout(host);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        bottom.addView(row2);
        row2.addView(btn("峰值", new View.OnClickListener() {
            public void onClick(View v) {
                peak = !peak;
                say("峰值 " + (peak ? "开" : "关"));
            }
        }));
        row2.addView(btn("斑马", new View.OnClickListener() {
            public void onClick(View v) {
                zebra = !zebra;
                say("斑马 " + (zebra ? "开" : "关"));
            }
        }));
        row2.addView(btn("伪色", new View.OnClickListener() {
            public void onClick(View v) {
                falseColor = !falseColor;
                say("伪色 " + (falseColor ? "开" : "关"));
            }
        }));
        row2.addView(btn("关于", new View.OnClickListener() {
            public void onClick(View v) {
                showAbout();
            }
        }));
        row2.addView(btn("日志", new View.OnClickListener() {
            public void onClick(View v) {
                exportSnapshot();
            }
        }));
        row2.addView(btn("2x", new View.OnClickListener() {
            public void onClick(View v) {
                zoom = !zoom;
                preview.setScaleX(zoom ? 2f : 1f);
                preview.setScaleY(zoom ? 2f : 1f);
                say(zoom ? "放大 2x" : "1x");
            }
        }));

        dialog = new Dialog(host, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        dialog.setContentView(root);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setLayout(WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT);
        }
        dialog.setOnDismissListener(new android.content.DialogInterface.OnDismissListener() {
            public void onDismiss(android.content.DialogInterface d) {
                teardown();
            }
        });
        dialog.show();
        registerDetach();
        connect();
    }

    private Button btn(String text, View.OnClickListener l) {
        Button b = new Button(host);
        b.setText(text);
        b.setTextSize(12f);
        b.setOnClickListener(l);
        return b;
    }

    // ------------------------------------------------------------ 连接流程

    private void connect() {
        final android.hardware.usb.UsbManager um =
                (android.hardware.usb.UsbManager) host.getSystemService(Activity.USB_SERVICE);
        if (um == null) {
            say("USB 服务不可用");
            return;
        }
        android.hardware.usb.UsbDevice dev = null;
        for (android.hardware.usb.UsbDevice d : um.getDeviceList().values()) {
            if (d.getVendorId() == 0x04DA) {
                dev = d;
                break;
            }
        }
        if (dev == null) {
            say("没找到松下相机（04DA）。插好线并把相机设为 PC(Tether)");
            return;
        }
        final android.hardware.usb.UsbDevice target = dev;
        if (!um.hasPermission(target)) {
            say("请在系统弹窗里允许 USB 访问，然后重新打开本页");
            IntentRequester.request(host, usbPermissionIntent(um, target));
            return;
        }
        openDevice(target);
    }

    private android.content.Intent usbPermissionIntent(android.hardware.usb.UsbManager um,
                                                       android.hardware.usb.UsbDevice device) {
        // 用一个显式广播 PendingIntent 触发系统授权对话框
        try {
            android.content.Intent i = new android.content.Intent("com.lumixmonitor.entry.USB_PERM");
            i.setPackage(host.getPackageName());
            int flags = (android.os.Build.VERSION.SDK_INT >= 31)
                    ? android.app.PendingIntent.FLAG_MUTABLE : 0;
            um.requestPermission(device,
                    android.app.PendingIntent.getBroadcast(host, 0, i, flags));
        } catch (Throwable t) {
            say("权限请求失败：" + t.getClass().getSimpleName());
        }
        return null;
    }

    private void openDevice(final android.hardware.usb.UsbDevice device) {
        new Thread(new Runnable() {
            public void run() {
                try {
                    Class<?> cc = Class.forName("com.lumixmonitor.usb.LumixUsbConnector");
                    connector = cc.getConstructor(android.content.Context.class)
                            .newInstance(host.getApplicationContext());
                    Method open = cc.getMethod("open", android.hardware.usb.UsbDevice.class);
                    Object transport = open.invoke(connector, device);
                    Class<?> camCls = Class.forName("com.lumixmonitor.lumix.LumixCamera");
                    Constructor<?> ctor = camCls.getConstructor(transport.getClass());
                    camera = ctor.newInstance(transport);
                    camCls.getMethod("open").invoke(camera);
                    attachPropListener();
                    say("会话已建立，启动取景…");
                    try {
                        camCls.getMethod("startLiveview").invoke(camera);
                        say("startLiveview 已调用");
                    } catch (Throwable e) {
                        say("startLiveview 失败：" + e.getClass().getSimpleName());
                    }
                    startLoop(camCls);
                    ui.postDelayed(watchdog, 5000);
                    ui.postDelayed(pollProps, 3000);
                } catch (Throwable t) {
                    Throwable c = t.getCause() != null ? t.getCause() : t;
                    say("打开失败：" + c.getClass().getSimpleName() + " "
                            + (c.getMessage() == null ? "" : c.getMessage()));
                }
            }
        }).start();
    }

    private void startLoop(Class<?> camCls) {
        try {
            Class<?> loopCls = Class.forName("com.lumixmonitor.lumix.LiveviewLoop");
            Class<?> f1 = Class.forName("kotlin.jvm.functions.Function1");
            Class<?> f2 = Class.forName("kotlin.jvm.functions.Function2");
            Class<?> f0 = Class.forName("kotlin.jvm.functions.Function0");

            Object onFrame = java.lang.reflect.Proxy.newProxyInstance(
                    f2.getClassLoader(), new Class<?>[]{f2},
                    new java.lang.reflect.InvocationHandler() {
                        public Object invoke(Object p, Method m, Object[] a) {
                            if (a != null && a.length > 0 && a[0] instanceof Bitmap) {
                                onBitmap((Bitmap) a[0]);
                            }
                            return unit();
                        }
                    });
            Object onError = java.lang.reflect.Proxy.newProxyInstance(
                    f1.getClassLoader(), new Class<?>[]{f1},
                    new java.lang.reflect.InvocationHandler() {
                        public Object invoke(Object p, Method m, Object[] a) {
                            if (a != null && a.length > 0 && a[0] instanceof Throwable) {
                                say("取景错误：" + ((Throwable) a[0]).getClass().getSimpleName());
                            }
                            return unit();
                        }
                    });
            Object onStopped = java.lang.reflect.Proxy.newProxyInstance(
                    f1.getClassLoader(), new Class<?>[]{f1},
                    new java.lang.reflect.InvocationHandler() {
                        public Object invoke(Object p, Method m, Object[] a) {
                            return unit();
                        }
                    });
            Object onDead = java.lang.reflect.Proxy.newProxyInstance(
                    f0.getClassLoader(), new Class<?>[]{f0},
                    new java.lang.reflect.InvocationHandler() {
                        public Object invoke(Object p, Method m, Object[] a) {
                            say("取景中断");
                            return unit();
                        }
                    });

            Constructor<?> ctor = loopCls.getConstructor(camCls, f2, f1, f1, f0);
            loop = ctor.newInstance(camera, onFrame, onError, onStopped, onDead);
            loopCls.getMethod("start").invoke(loop);
            say("取景已启动，等待画面…");
        } catch (Throwable t) {
            Throwable c = t.getCause() != null ? t.getCause() : t;
            say("取景启动失败：" + c.getClass().getSimpleName() + " "
                    + (c.getMessage() == null ? "" : c.getMessage()));
        }
    }

    private Object unit() {
        try {
            return Class.forName("kotlin.Unit").getField("INSTANCE").get(null);
        } catch (Throwable t) {
            return null;
        }
    }

    private void onBitmap(final Bitmap bmp) {
        frames++;
        lastW = bmp.getWidth();
        lastH = bmp.getHeight();
        ui.post(new Runnable() {
            public void run() {
                if (preview != null) preview.setImageBitmap(process(bmp));
                if (status != null && frames % 10 == 1) {
                    status.setText("USB-C 直连 · " + bmp.getWidth() + "x" + bmp.getHeight()
                            + "   帧 " + frames);
                }
            }
        });
    }

    private Bitmap process(Bitmap src) {
        if (!peak && !zebra && !falseColor) return src;
        int w = src.getWidth(), h = src.getHeight();
        int[] px = new int[w * h];
        src.getPixels(px, 0, w, 0, 0, w, h);
        int[] out = px.clone();
        for (int y = 1; y < h - 1; y++) {
            for (int x = 1; x < w - 1; x++) {
                int i = y * w + x;
                int c = px[i];
                int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, b = c & 0xFF;
                int luma = (r * 299 + g * 587 + b * 114) / 1000;
                if (falseColor) {
                    out[i] = luma < 40 ? 0xFF0060FF : luma < 75 ? 0xFF00FF80
                            : luma < 100 ? 0xFFFFFF00 : 0xFFFF0000;
                } else if (zebra && luma >= 95) {
                    if (((x + y) / 6) % 2 == 0) out[i] = 0xFFFF00FF;
                } else if (peak) {
                    int gx = Math.abs((px[i + 1] & 0xFF) - (px[i - 1] & 0xFF));
                    int gy = Math.abs((px[i + w] & 0xFF) - (px[i - w] & 0xFF));
                    if (gx + gy > 60) out[i] = 0xFFFF3030;
                }
            }
        }
        return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888);
    }

    private void call(final String method) {
        new Thread(new Runnable() {
            public void run() {
                if (camera == null) {
                    say("相机未连接");
                    return;
                }
                try {
                    Object r;
                    if ("movieRecord".equals(method)) {
                        r = camera.getClass().getMethod("movieRecord", boolean.class)
                                .invoke(camera, true);
                    } else {
                        r = camera.getClass().getMethod(method).invoke(camera);
                    }
                    say(method + (Boolean.TRUE.equals(r) ? " OK" : " 失败"));
                } catch (Throwable t) {
                    say(method + " 异常：" + t.getClass().getSimpleName());
                }
            }
        }).start();
    }

    /** 关于：功能清单 + 明确标注验证状态。 */
    private void showAbout() {
        StringBuilder sb = new StringBuilder();
        sb.append("扩展页：USB-C 直连（内置在官方 App 内）\n\n");
        sb.append("【已内置】\n");
        sb.append("· 取景：open → startLiveview → LiveviewLoop\n");
        sb.append("· 控制：AF / 拍照 / 录像\n");
        sb.append("· 监看：峰值 / 斑马 / 伪色 / 2x\n");
        sb.append("· 状态：ISO / 快门回显（每 2 秒读属性）\n");
        sb.append("· 容错：5 秒无帧重发取景、拔线等待重插自动重连\n");
        sb.append("· 诊断：日志导出（快照 + 协议日志）\n\n");
        sb.append("【未真机验证】\n");
        sb.append("· 取景是否出画面\n");
        sb.append("· 各按钮在真机上的实际效果\n\n");
        sb.append("【当前状态】\n");
        sb.append("帧数 ").append(frames).append("  尺寸 ").append(lastW).append("x").append(lastH).append("\n");
        sb.append("状态栏：").append(status == null ? "" : status.getText());
        new AlertDialog.Builder(host)
                .setTitle("关于 USB-C 直连")
                .setMessage(sb.toString())
                .setPositiveButton("好", null)
                .show();
    }

    /** 导出「状态快照 + 协议日志」到 Download（UTF-8 BOM）。 */
    private void exportSnapshot() {
        try {
            StringBuilder sb = new StringBuilder();
            sb.append("=== USB-C 直连 状态快照 ===\n");
            sb.append("时间: ").append(new java.text.SimpleDateFormat(
                    "yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(new java.util.Date())).append("\n");
            sb.append("帧数: ").append(frames).append("\n");
            sb.append("最近尺寸: ").append(lastW).append("x").append(lastH).append("\n");
            sb.append("connector: ").append(connector == null ? "null" : "ok").append("\n");
            sb.append("camera: ").append(camera == null ? "null" : "ok").append("\n");
            sb.append("loop: ").append(loop == null ? "null" : "ok").append("\n");
            sb.append("峰值/斑马/伪色/2x: ").append(peak).append("/").append(zebra)
                    .append("/").append(falseColor).append("/").append(zoom).append("\n");
            sb.append("状态栏: ").append(status == null ? "" : status.getText()).append("\n\n");
            sb.append("=== 协议日志 ===\n");
            try {
                Class<?> logCls = Class.forName("com.lumixmonitor.ptp.PtpLog");
                Object inst = logCls.getField("INSTANCE").get(null);
                sb.append(String.valueOf(logCls.getMethod("dump").invoke(inst)));
            } catch (Throwable t) {
                sb.append("（日志类不可用：").append(t.getClass().getSimpleName()).append("）\n");
            }

            String name = "lumix-ext-usb-" + System.currentTimeMillis() + ".txt";
            android.content.ContentValues cv = new android.content.ContentValues();
            cv.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, name);
            cv.put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "text/plain");
            cv.put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH,
                    android.os.Environment.DIRECTORY_DOWNLOADS);
            android.net.Uri uri = host.getContentResolver()
                    .insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) {
                say("导出失败：无法创建文件");
                return;
            }
            java.io.OutputStream os = host.getContentResolver().openOutputStream(uri);
            os.write(new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF});
            os.write(sb.toString().getBytes("UTF-8"));
            os.close();
            say("已导出：Download/" + name);
        } catch (Throwable t) {
            say("导出异常：" + t.getClass().getSimpleName());
        }
    }

    private void close() {
        try {
            if (dialog != null) dialog.dismiss();
        } catch (Throwable ignored) {
        }
    }

    private void teardown() {
        try { host.unregisterReceiver(detachReceiver); } catch (Throwable ignored) { }
        ui.removeCallbacks(watchdog);
        ui.removeCallbacks(pollProps);
        try {
            if (loop != null) loop.getClass().getMethod("stop").invoke(loop);
        } catch (Throwable ignored) {
        }
        try {
            if (camera != null) camera.getClass().getMethod("close").invoke(camera);
        } catch (Throwable ignored) {
        }
    }

    /** 占位类：把"请求权限"这件事隔离出来，避免影响主流程可读性。 */
    private static final class IntentRequester {
        static void request(Activity a, android.content.Intent ignored) {
            // 权限请求已在 usbPermissionIntent 内发出，这里无需额外动作
        }
    }
}
