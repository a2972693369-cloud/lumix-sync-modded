package com.lumixmonitor.entry;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.lang.reflect.Method;
import java.util.List;

/**
 * 采集卡（UVC）监看——用「往 DecorView 加 View」的已验证方式实现。
 *
 * 与 UsbView 同一套路：不新增 Activity、不用 Dialog，失败只弹 Toast。
 * 库：com.herohan.uvcapp.CameraHelper（反射调用），全部失败信息写到状态栏。
 */
public final class UvcView {

    private static final String ACTION_PERM = "com.lumixmonitor.entry.UVC_PERM";
    private static final Handler UI = new Handler(Looper.getMainLooper());

    private static FrameLayout current;
    private static SurfaceView surface;
    private static TextView status;
    private static Object helper;
    private static Object device;
    private static Object curSize;
    private static boolean sizeChosen = false;
    private static boolean previewing = false;
    private static boolean frameMode = false;
    private static android.widget.ImageView frameView;
    private static int frameW = 0, frameH = 0, frameCount = 0;
    private static int retryCount = 0;
    private static long fpsMark = 0;
    private static int fpsBase = 0;
    private static float fpsNow = 0f;
    private static Object stateCb;
    private static Object uvcCamera;
    private static LinearLayout barBox;
    private static boolean hideUi2 = false;
    private static Object usbMonitor;
    private static boolean autoStarted = false;
    private static final StringBuilder LOG = new StringBuilder();
    private static final boolean[] fxFlags = new boolean[5]; // 峰值/斑马/伪色/网格/安全框
    private static Activity hostRef;
    private static BroadcastReceiver permRev;

    private UvcView() {
    }

    public static void show(final Activity host) {
        try {
            dismiss();
            hostRef = host;

            FrameLayout root = new FrameLayout(host);
            root.setBackgroundColor(Color.BLACK);

            surface = new SurfaceView(host);
            surface.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { if (hideUi2) setHide(false); }
            });
            root.addView(surface, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT));

            frameView = new android.widget.ImageView(host);
            frameView.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
            frameView.setVisibility(View.GONE);
            root.addView(frameView, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT));

            status = new TextView(host);
            status.setTextColor(Color.WHITE);
            status.setTextSize(14f);
            status.setText("采集卡：准备中…");
            FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT);
            slp.gravity = Gravity.TOP | Gravity.START;
            slp.setMargins(dp(host, 12), dp(host, 12), 0, 0);
            root.addView(status, slp);

            LinearLayout bar = new LinearLayout(host);
            bar.setOrientation(LinearLayout.HORIZONTAL);
            FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT);
            blp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            blp.setMargins(0, 0, 0, dp(host, 18));
            android.widget.HorizontalScrollView hscroll = new android.widget.HorizontalScrollView(host);
            hscroll.setHorizontalScrollBarEnabled(false);
            hscroll.addView(bar);
            barBox = bar;
            root.addView(hscroll, blp);

            bar.addView(mk(host, "一键", new View.OnClickListener() {
                public void onClick(View v) {
                    new Thread(new Runnable() {
                        public void run() { oneClick(host); }
                    }, "uvc-one").start();
                }
            }));
            bar.addView(mk(host, "日志", new View.OnClickListener() {
                public void onClick(View v) { showLog(host); }
            }));
            bar.addView(mk(host, "启动", new View.OnClickListener() {
                public void onClick(View v) {
                    new Thread(new Runnable() {
                        public void run() {
                            openUvc(host);
                        }
                    }, "uvc-open").start();
                }
            }));
            bar.addView(mk(host, "直连引擎", new View.OnClickListener() {
                public void onClick(View v) {
                    new Thread(new Runnable() {
                        public void run() { directEngine(host); }
                    }, "uvc-direct-engine").start();
                }
            }));
            bar.addView(mk(host, "直接开流", new View.OnClickListener() {
                public void onClick(View v) {
                    new Thread(new Runnable() {
                        public void run() { directOpen(); }
                    }, "uvc-direct").start();
                }
            }));
            bar.addView(mk(host, "取帧模式", new View.OnClickListener() {
                public void onClick(View v) {
                    new Thread(new Runnable() {
                        public void run() { enableFrameMode(); }
                    }, "uvc-frames").start();
                }
            }));
            bar.addView(mk(host, "峰值", new View.OnClickListener() {
                public void onClick(View v) {
                    if (!frameMode) { say("需要先点「取帧模式」才能叠加监看工具"); return; }
                    fxFlags[0] = !fxFlags[0]; say("峰值 " + fxFlags[0]);
                }
            }));
            bar.addView(mk(host, "斑马", new View.OnClickListener() {
                public void onClick(View v) {
                    if (!frameMode) { say("需要先点「取帧模式」才能叠加监看工具"); return; }
                    fxFlags[1] = !fxFlags[1]; say("斑马 " + fxFlags[1]);
                }
            }));
            bar.addView(mk(host, "伪色", new View.OnClickListener() {
                public void onClick(View v) {
                    if (!frameMode) { say("需要先点「取帧模式」才能叠加监看工具"); return; }
                    fxFlags[2] = !fxFlags[2]; say("伪色 " + fxFlags[2]);
                }
            }));
            bar.addView(mk(host, "网格", new View.OnClickListener() {
                public void onClick(View v) {
                    if (!frameMode) { say("需要先点「取帧模式」才能叠加监看工具"); return; }
                    fxFlags[3] = !fxFlags[3]; say("网格 " + fxFlags[3]);
                }
            }));
            bar.addView(mk(host, "安全框", new View.OnClickListener() {
                public void onClick(View v) {
                    if (!frameMode) { say("需要先点「取帧模式」才能叠加监看工具"); return; }
                    fxFlags[4] = !fxFlags[4]; say("安全框 " + fxFlags[4]);
                }
            }));
            bar.addView(mk(host, "隐藏UI", new View.OnClickListener() {
                public void onClick(View v) { setHide(true); }
            }));
            bar.addView(mk(host, "旋转", new View.OnClickListener() {
                public void onClick(View v) {
                    if (surface != null) {
                        float r = surface.getRotation() + 90f;
                        surface.setRotation(r % 360f);
                    }
                    if (frameView != null) frameView.setRotation((frameView.getRotation() + 90f) % 360f);
                }
            }));
            bar.addView(mk(host, "自检", new View.OnClickListener() {
                public void onClick(View v) {
                    StringBuilder sb = new StringBuilder("采集卡自检：\n");
                    sb.append("helper: ").append(helper == null ? "null" : "ok").append("\n");
                    sb.append("surface: ").append(surface == null ? "null"
                            : (surface.getHolder().getSurface() != null
                            && surface.getHolder().getSurface().isValid() ? "valid" : "invalid")).append("\n");
                    sb.append("sizeChosen: ").append(sizeChosen).append("\n");
                    sb.append("frameMode: ").append(frameMode).append("  帧 ").append(frameCount).append("\n");
                    sb.append("device: ").append(device == null ? "null"
                            : ((UsbDevice) device).getDeviceName()).append("\n");
                    try {
                        Object list = helper == null ? null
                                : helper.getClass().getMethod("getSupportedSizeList").invoke(helper);
                        sb.append("模式数: ").append(list instanceof List ? ((List<?>) list).size() : -1);
                    } catch (Throwable t2) {
                        sb.append("模式数: 读取失败");
                    }
                    say(sb.toString());
                }
            }));
            bar.addView(mk(host, "分辨率", new View.OnClickListener() {
                public void onClick(View v) {
                    listSizes(host);
                }
            }));
            bar.addView(mk(host, "关闭", new View.OnClickListener() {
                public void onClick(View v) {
                    dismiss();
                }
            }));

            Overlays.install(host, root);
            current = root;

            UI.postDelayed(new Runnable() {
                public void run() {
                    if (autoStarted) return;
                    autoStarted = true;
                    say("自动启动直连引擎…");
                    new Thread(new Runnable() {
                        public void run() { directEngine(host); }
                    }, "uvc-auto").start();
                }
            }, 400);

            surface.getHolder().addCallback(new SurfaceHolder.Callback() {
                public void surfaceCreated(SurfaceHolder h) {
                    say("Surface 就绪");
                }

                public void surfaceChanged(SurfaceHolder h, int f, int w, int hh) {
                }

                public void surfaceDestroyed(SurfaceHolder h) {
                }
            });
        } catch (Throwable t) {
            toast(host, "采集卡页失败：" + t.getClass().getSimpleName()
                    + " " + (t.getMessage() == null ? "" : t.getMessage()));
        }
    }

    public static void dismiss() {
        try {
            if (permRev != null && hostRef != null) hostRef.unregisterReceiver(permRev);
        } catch (Throwable ignored) {
        }
        permRev = null;
        try {
            if (helper != null) {
                helper.getClass().getMethod("stopPreview").invoke(helper);
                helper.getClass().getMethod("closeCamera").invoke(helper);
                helper.getClass().getMethod("unregisterCallback").invoke(helper);
                helper.getClass().getMethod("release").invoke(helper);
            }
        } catch (Throwable ignored) {
        }
        helper = null;
        previewing = false;
        frameMode = false;
        frameView = null;
        frameCount = 0;
        sizeChosen = false;
        curSize = null;
        try {
            if (current != null && current.getParent() instanceof ViewGroup) {
                ((ViewGroup) current.getParent()).removeView(current);
            }
        } catch (Throwable ignored) {
        }
        current = null;
        surface = null;
        status = null;
    }

    private static Button mk(Activity host, String text, View.OnClickListener l) {
        Button b = new Button(host);
        b.setText(text);
        b.setTextSize(12f);
        b.setOnClickListener(l);
        return b;
    }

    private static int dp(Activity host, int v) {
        return (int) (v * host.getResources().getDisplayMetrics().density);
    }

    private static void toast(Activity host, String msg) {
        try {
            android.widget.Toast.makeText(host, msg, android.widget.Toast.LENGTH_LONG).show();
        } catch (Throwable ignored) {
        }
    }

    private static void setHide(final boolean hide) {
        hideUi2 = hide;
        UI.post(new Runnable() {
            public void run() {
                if (barBox != null) barBox.setVisibility(hide ? View.GONE : View.VISIBLE);
                if (status != null) status.setVisibility(hide ? View.GONE : View.VISIBLE);
            }
        });
    }

    private static void say(final String text) {
        LOG.append(text).append("\n");
        android.util.Log.i("LumixUvc", text);
        UI.post(new Runnable() {
            public void run() {
                if (status != null) status.setText(text);
            }
        });
    }

    // ------------------------------------------------------------- 打开

    private static void openUvc(final Activity host) {
        try {
            Class<?> utilsCls = Class.forName("com.serenegiant.utils.UVCUtils");
            utilsCls.getMethod("init", Context.class).invoke(null, host.getApplicationContext());
            say("UVCUtils.init OK");

            Class<?> helperCls = Class.forName("com.herohan.uvcapp.CameraHelper");
            say("UVC 库已加载");
            if (helper == null) {
                helper = helperCls.getConstructor().newInstance();
                helperCls.getMethod("registerCallback").invoke(helper);
            }
            UsbManager um = (UsbManager) host.getSystemService(Activity.USB_SERVICE);
            UsbDevice cam = null;
            for (UsbDevice d : um.getDeviceList().values()) {
                for (int i = 0; i < d.getInterfaceCount(); i++) {
                    if (d.getInterface(i).getInterfaceClass() == 14) { // USB_CLASS_VIDEO
                        cam = d;
                        break;
                    }
                }
                if (cam != null) break;
            }
            if (cam == null) {
                say("没找到 UVC 设备（视频类接口）");
                return;
            }
            device = cam;
            if (!um.hasPermission(cam)) {
                say("请求 USB 权限…");
                requestPerm(host, um, cam);
                return;
            }
            helperCls.getMethod("selectDevice", UsbDevice.class).invoke(helper, cam);
            say("selectDevice OK");
            installStateCallback(helperCls);
            helperCls.getMethod("openCamera").invoke(helper);
            previewing = true;
            say("openCamera OK，等待尺寸列表…");
            UI.postDelayed(new Runnable() {
                public void run() {
                    attach(host);
                }
            }, 800);
        } catch (Throwable t) {
            Throwable c = t.getCause() != null ? t.getCause() : t;
            say("打开失败：" + c.getClass().getSimpleName() + " "
                    + (c.getMessage() == null ? "" : c.getMessage()));
        }
    }

    private static void requestPerm(final Activity host, UsbManager um, UsbDevice dev) {
        try {
            Intent i = new Intent(ACTION_PERM);
            i.setPackage(host.getPackageName());
            int flags = (android.os.Build.VERSION.SDK_INT >= 31)
                    ? PendingIntent.FLAG_MUTABLE : 0;
            um.requestPermission(dev, PendingIntent.getBroadcast(host, 0, i, flags));
            if (permRev == null) {
                permRev = new BroadcastReceiver() {
                    @Override
                    public void onReceive(Context c, Intent intent) {
                        boolean g = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false);
                        say(g ? "已授权，请再点「启动」" : "USB 权限被拒绝");
                    }
                };
                if (android.os.Build.VERSION.SDK_INT >= 33) {
                    host.registerReceiver(permRev, new IntentFilter(ACTION_PERM),
                            Context.RECEIVER_NOT_EXPORTED);
                } else {
                    host.registerReceiver(permRev, new IntentFilter(ACTION_PERM));
                }
            }
        } catch (Throwable t) {
            say("权限请求失败：" + t.getClass().getSimpleName());
        }
    }

    /** 直连引擎：USBMonitor → UVCCamera（绕开 CameraHelper）。 */
    private static void directEngine(final Activity host) {
        try {
            Class<?> utilsCls = Class.forName("com.serenegiant.utils.UVCUtils");
            utilsCls.getMethod("init", Context.class).invoke(null, host.getApplicationContext());
            Class<?> monitorCls = Class.forName("com.serenegiant.usb.USBMonitor");
            final Class<?> listenerCls = Class.forName("com.serenegiant.usb.USBMonitor$OnDeviceConnectListener");
            final Class<?> ctrlCls = Class.forName("com.serenegiant.usb.USBMonitor$UsbControlBlock");

            Object listener = java.lang.reflect.Proxy.newProxyInstance(
                    listenerCls.getClassLoader(), new Class<?>[]{listenerCls},
                    new java.lang.reflect.InvocationHandler() {
                        public Object invoke(Object proxy, Method m, Object[] a) {
                            if (a != null) {
                                for (Object o : a) {
                                    if (o != null && ctrlCls.isInstance(o)) {
                                        onControlBlock(host, o);
                                        break;
                                    }
                                }
                            }
                            return null;
                        }
                    });
            if (usbMonitor == null) {
                usbMonitor = monitorCls.getConstructor(Context.class, listenerCls)
                        .newInstance(host.getApplicationContext(), listener);
                monitorCls.getMethod("register").invoke(usbMonitor);
                say("USBMonitor 已注册");
            }
            UsbManager um = (UsbManager) host.getSystemService(Activity.USB_SERVICE);
            UsbDevice cam = null;
            for (UsbDevice d : um.getDeviceList().values()) {
                for (int i = 0; i < d.getInterfaceCount(); i++) {
                    if (d.getInterface(i).getInterfaceClass() == 14) { cam = d; break; }
                }
                if (cam != null) break;
            }
            if (cam == null) { say("直连引擎：没找到 UVC 设备"); return; }
            device = cam;
            say("直连引擎：请求权限 " + cam.getDeviceName());
            monitorCls.getMethod("requestPermission", UsbDevice.class).invoke(usbMonitor, cam);
        } catch (Throwable t) {
            Throwable c = t.getCause() != null ? t.getCause() : t;
            say("直连引擎失败：" + c.getClass().getSimpleName() + " " + (c.getMessage() == null ? "" : c.getMessage()));
        }
    }

    /** 拿到 UsbControlBlock 后：UVCCamera.open → setPreviewSize → setPreviewDisplay → startPreview。 */
    private static void onControlBlock(final Activity host, final Object ctrlBlock) {
        new Thread(new Runnable() {
            public void run() {
                try {
                    Class<?> paramCls = Class.forName("com.serenegiant.usb.UVCParam");
                    Class<?> camCls = Class.forName("com.serenegiant.usb.UVCCamera");
                    Object param = paramCls.getConstructor().newInstance();
                    uvcCamera = camCls.getConstructor(paramCls).newInstance(param);
                    camCls.getMethod("open", Class.forName("com.serenegiant.usb.USBMonitor$UsbControlBlock"))
                            .invoke(uvcCamera, ctrlBlock);
                    say("UVCCamera.open OK");
                    Object list = null;
                    try {
                        list = camCls.getMethod("getSupportedSizeList").invoke(uvcCamera);
                    } catch (Throwable ignored) {
                    }
                    int n = (list instanceof List) ? ((List<?>) list).size() : -1;
                    say("UVCCamera 尺寸数 = " + n);
                    Object chosen = null;
                    if (list instanceof List && n > 0) {
                        for (Object s : (List<?>) list) {
                            int w = s.getClass().getField("width").getInt(s);
                            int h = s.getClass().getField("height").getInt(s);
                            say("     支持 " + w + "x" + h);
                            if (chosen == null && w >= 1280) chosen = s;
                            if (chosen == null) chosen = s;
                        }
                    } else {
                        try {
                            chosen = camCls.getMethod("getSupportedSizeOne").invoke(uvcCamera);
                            if (chosen != null) say("getSupportedSizeOne OK");
                        } catch (Throwable ignored) {
                        }
                    }
                    if (chosen != null) {
                        int w = chosen.getClass().getField("width").getInt(chosen);
                        int h = chosen.getClass().getField("height").getInt(chosen);
                        say("选用尺寸 " + w + "x" + h);
                        camCls.getMethod("setPreviewSize", chosen.getClass()).invoke(uvcCamera, chosen);
                    } else {
                        say("没有可用尺寸，跳过 setPreviewSize（用库默认）");
                    }
                    if (surface != null) {
                        camCls.getMethod("setPreviewDisplay", Surface.class)
                                .invoke(uvcCamera, surface.getHolder().getSurface());
                    }
                    camCls.getMethod("startPreview").invoke(uvcCamera);
                    say("UVCCamera 预览已启动");
                    installFramesOnUvcCamera(camCls);
                } catch (Throwable t) {
                    Throwable c = t.getCause() != null ? t.getCause() : t;
                    say("UVCCamera 直连失败：" + c.getClass().getSimpleName() + " " + (c.getMessage() == null ? "" : c.getMessage()));
                }
            }
        }, "uvccam").start();
    }

    /** 给 UVCCamera 装帧回调（RGB），让监看工具能作用在帧上。 */
    private static void installFramesOnUvcCamera(Class<?> camCls) {
        try {
            if (curSize != null) {
                frameW = curSize.getClass().getField("width").getInt(curSize);
                frameH = curSize.getClass().getField("height").getInt(curSize);
            }
            if (frameW <= 0) { frameW = 1280; frameH = 720; }
            int fmt = Class.forName("com.serenegiant.usb.UVCCamera")
                    .getField("PIXEL_FORMAT_RGB").getInt(null);
            Class<?> cbCls = Class.forName("com.serenegiant.usb.IFrameCallback");
            Object cb = java.lang.reflect.Proxy.newProxyInstance(
                    cbCls.getClassLoader(), new Class<?>[]{cbCls},
                    new java.lang.reflect.InvocationHandler() {
                        public Object invoke(Object proxy, Method m, Object[] a) {
                            if (a != null && a.length > 0 && a[0] instanceof java.nio.ByteBuffer) {
                                onYuvFrame((java.nio.ByteBuffer) a[0]);
                            }
                            return null;
                        }
                    });
            camCls.getMethod("setFrameCallback", cbCls, int.class).invoke(uvcCamera, cb, fmt);
            say("帧回调已装入 UVCCamera（" + frameW + "x" + frameH + "）");
        } catch (Throwable t) {
            say("帧回调安装失败：" + t.getClass().getSimpleName());
        }
    }

    /** 一键：初始化 → 选设备 → 开相机 → 直接开流 → 挂面 → 必要时切取帧模式。 */
    private static void oneClick(Activity host) {
        try {
            Class<?> utilsCls = Class.forName("com.serenegiant.utils.UVCUtils");
            utilsCls.getMethod("init", Context.class).invoke(null, host.getApplicationContext());
            say("[1] UVCUtils.init OK");

            Class<?> helperCls = Class.forName("com.herohan.uvcapp.CameraHelper");
            if (helper == null) {
                helper = helperCls.getConstructor().newInstance();
                helperCls.getMethod("registerCallback").invoke(helper);
            }
            say("[2] CameraHelper OK");
            installStateCallback(helperCls);

            UsbManager um = (UsbManager) host.getSystemService(Activity.USB_SERVICE);
            UsbDevice cam = null;
            for (UsbDevice d : um.getDeviceList().values()) {
                for (int i = 0; i < d.getInterfaceCount(); i++) {
                    if (d.getInterface(i).getInterfaceClass() == 14) { cam = d; break; }
                }
                if (cam != null) break;
            }
            if (cam == null) { say("[3] 没找到 UVC 设备"); return; }
            device = cam;
            say("[3] 找到 " + cam.getDeviceName() + " PID=0x" + Integer.toHexString(cam.getProductId()));
            if (!um.hasPermission(cam)) {
                say("[4] 需要 USB 权限，已在系统弹窗请求");
                requestPerm(host, um, cam);
                return;
            }
            helperCls.getMethod("selectDevice", UsbDevice.class).invoke(helper, cam);
            say("[4] selectDevice OK");
            helperCls.getMethod("openCamera").invoke(helper);
            previewing = true;
            say("[5] openCamera OK");
            Thread.sleep(1200);
            try {
                Object opened = helper.getClass().getMethod("isCameraOpened").invoke(helper);
                say("[5a] isCameraOpened = " + opened);
                Object sizes = helper.getClass().getMethod("getSupportedSizeList").invoke(helper);
                say("[5b] 尺寸数 = " + (sizes instanceof List ? ((List<?>) sizes).size() : -1));
                Object fmts = helper.getClass().getMethod("getSupportedFormatList").invoke(helper);
                say("[5c] 格式数 = " + (fmts instanceof List ? ((List<?>) fmts).size() : -1));
                if (fmts instanceof List) {
                    for (Object f : (List<?>) fmts) {
                        try { say("     格式: " + f.toString()); } catch (Throwable ignored) { }
                    }
                }
            } catch (Throwable t2) {
                say("[5a] 状态查询失败：" + t2.getClass().getSimpleName());
            }
            directOpen();
            Thread.sleep(800);
            UI.post(new Runnable() {
                public void run() { attach(host); }
            });
            Thread.sleep(2500);
            if (frameCount == 0) {
                say("[6] Surface 无帧，切取帧模式");
                enableFrameMode();
            } else {
                say("[6] 已有 " + frameCount + " 帧");
            }
        } catch (Throwable t) {
            Throwable c = t.getCause() != null ? t.getCause() : t;
            say("一键失败：" + c.getClass().getSimpleName() + " " + (c.getMessage() == null ? "" : c.getMessage()));
        }
    }

    /** 日志弹窗（导出到 Download）。 */
    private static void showLog(final Activity host) {
        try {
            new android.app.AlertDialog.Builder(host)
                    .setTitle("采集卡日志")
                    .setMessage(LOG.length() == 0 ? "（无）" : LOG.toString())
                    .setPositiveButton("导出", new android.content.DialogInterface.OnClickListener() {
                        public void onClick(android.content.DialogInterface d, int w) { exportLog(host); }
                    })
                    .setNegativeButton("关闭", null)
                    .show();
        } catch (Throwable t) {
            toast2(host, "日志失败：" + t.getClass().getSimpleName());
        }
    }

    private static void exportLog(Activity host) {
        try {
            String name = "lumix-uvc-" + System.currentTimeMillis() + ".txt";
            android.content.ContentValues cv = new android.content.ContentValues();
            cv.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, name);
            cv.put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "text/plain");
            cv.put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH,
                    android.os.Environment.DIRECTORY_DOWNLOADS);
            android.net.Uri uri = host.getContentResolver()
                    .insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) return;
            java.io.OutputStream os = host.getContentResolver().openOutputStream(uri);
            os.write(new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF});
            os.write(LOG.toString().getBytes("UTF-8"));
            os.close();
            toast2(host, "已导出 Download/" + name);
        } catch (Throwable t) {
            toast2(host, "导出失败");
        }
    }

    private static void toast2(Activity host, String msg) {
        try { android.widget.Toast.makeText(host, msg, android.widget.Toast.LENGTH_SHORT).show(); }
        catch (Throwable ignored) { }
    }

    /** 不走 getSupportedSizeList，直接按候选尺寸 openCamera(Size)。 */
    private static void directOpen() {
        try {
            if (helper == null) { say("先点「启动」"); return; }
            Class<?> sizeCls = Class.forName("com.serenegiant.usb.Size");
            Class<?> helperCls = helper.getClass();
            int[][] cand = {{1920,1080,30},{1280,720,30},{1024,576,30},{640,480,30}};
            for (int[] c : cand) {
                try {
                    Object size = sizeCls.getConstructor(int.class, int.class, int.class,
                            int.class, java.util.List.class).newInstance(0, c[0], c[1], c[2], null);
                    helperCls.getMethod("openCamera", sizeCls).invoke(helper, size);
                    curSize = size;
                    sizeChosen = true;
                    retryCount = 0;
                    say("直接开流 " + c[0] + "x" + c[1] + " @" + c[2] + "fps 成功");
                    UI.post(new Runnable() {
                        public void run() { attach(hostRef); }
                    });
                    return;
                } catch (Throwable inner) {
                    Throwable c2 = inner.getCause() != null ? inner.getCause() : inner;
                    say(c[0] + "x" + c[1] + " 失败：" + c2.getClass().getSimpleName());
                }
            }
            say("所有候选尺寸都失败，改试 UVCParam 默认");
            try {
                Class<?> paramCls = Class.forName("com.serenegiant.usb.UVCParam");
                Object param = paramCls.getConstructor().newInstance();
                helper.getClass().getMethod("openCamera", paramCls).invoke(helper, param);
                say("UVCParam 默认开流成功");
                sizeChosen = false;
                UI.post(new Runnable() {
                    public void run() { attach(hostRef); }
                });
                return;
            } catch (Throwable t3) {
                say("UVCParam 也失败：" + (t3.getCause() != null ? t3.getCause() : t3).getClass().getSimpleName());
            }
        } catch (Throwable t) {
            say("直接开流异常：" + t.getClass().getSimpleName());
        }
    }

    /** 注册 CameraHelper 状态回调：相机真正 open 完再取尺寸（老 App 就是等这个）。 */
    private static void installStateCallback(Class<?> helperCls) {
        try {
            final Class<?> cbCls = Class.forName("com.herohan.uvcapp.ICameraHelper$StateCallback");
            stateCb = java.lang.reflect.Proxy.newProxyInstance(
                    cbCls.getClassLoader(), new Class<?>[]{cbCls},
                    new java.lang.reflect.InvocationHandler() {
                        public Object invoke(Object proxy, Method m, Object[] a) {
                            String name = m.getName();
                            if ("onCameraOpen".equals(name)) {
                                say("回调：相机已打开，开始取尺寸");
                                retryCount = 0;
                                UI.post(new Runnable() {
                                    public void run() { attach(hostRef); }
                                });
                            } else if ("onDeviceOpen".equals(name)) {
                                say("回调：设备已打开");
                            } else if ("onError".equals(name)) {
                                say("回调：出错 " + (a != null && a.length > 1 ? String.valueOf(a[1]) : ""));
                            }
                            return null;
                        }
                    });
            helperCls.getMethod("setStateCallback", cbCls).invoke(helper, stateCb);
            say("状态回调已注册");
        } catch (Throwable t) {
            say("状态回调注册失败：" + t.getClass().getSimpleName());
        }
    }

    /** 取帧模式：setFrameCallback(RGB) → Bitmap → ImageView（绕开 Surface 直显）。 */
    private static void enableFrameMode() {
        try {
            if (helper == null) { say("先点「启动」"); return; }
            if (curSize != null) {
                frameW = curSize.getClass().getField("width").getInt(curSize);
                frameH = curSize.getClass().getField("height").getInt(curSize);
            }
            int fmt = Class.forName("com.serenegiant.usb.UVCCamera")
                    .getField("PIXEL_FORMAT_RGB").getInt(null);
            Class<?> cbCls = Class.forName("com.serenegiant.usb.IFrameCallback");
            Object cb = java.lang.reflect.Proxy.newProxyInstance(
                    cbCls.getClassLoader(), new Class<?>[]{cbCls},
                    new java.lang.reflect.InvocationHandler() {
                        public Object invoke(Object proxy, Method m, Object[] a) {
                            if (a != null && a.length > 0 && a[0] instanceof java.nio.ByteBuffer) {
                                onYuvFrame((java.nio.ByteBuffer) a[0]);
                            }
                            return null;
                        }
                    });
            try { helper.getClass().getMethod("stopPreview").invoke(helper); } catch (Throwable ignored) { }
            helper.getClass().getMethod("setFrameCallback", cbCls, int.class).invoke(helper, cb, fmt);
            helper.getClass().getMethod("startPreview").invoke(helper);
            frameMode = true;
            say("取帧模式已启动（RGB）…");
        } catch (Throwable t) {
            Throwable c = t.getCause() != null ? t.getCause() : t;
            say("取帧模式失败：" + c.getClass().getSimpleName() + " "
                    + (c.getMessage() == null ? "" : c.getMessage()));
        }
    }

    /** RGB 帧 → Bitmap → ImageView（每 3 帧刷新一次，避免 UI 卡）。 */
    private static void onYuvFrame(java.nio.ByteBuffer buf) {
        try {
            frameCount++;
            long now = android.os.SystemClock.elapsedRealtime();
            if (fpsMark == 0) { fpsMark = now; fpsBase = frameCount; }
            else if (now - fpsMark >= 1000) {
                fpsNow = (frameCount - fpsBase) * 1000f / (now - fpsMark);
                fpsMark = now;
                fpsBase = frameCount;
            }
            if (frameCount % 3 != 0) return;
            if (frameW <= 0 || frameH <= 0) return;
            java.nio.ByteBuffer b = buf.duplicate();
            b.rewind();
            int need = frameW * frameH * 3;
            if (b.remaining() < need) return;
            int[] px = new int[frameW * frameH];
            for (int i = 0, p = 0; i < px.length; i++, p += 3) {
                int r = b.get(p) & 0xFF, g = b.get(p + 1) & 0xFF, bl = b.get(p + 2) & 0xFF;
                px[i] = 0xFF000000 | (r << 16) | (g << 8) | bl;
            }
            android.graphics.Bitmap bmp = android.graphics.Bitmap.createBitmap(
                    px, frameW, frameH, android.graphics.Bitmap.Config.ARGB_8888);
            final android.graphics.Bitmap done = applyFx(bmp);
            UI.post(new Runnable() {
                public void run() {
                    if (frameView != null) {
                        frameView.setVisibility(View.VISIBLE);
                        frameView.setImageBitmap(done);
                    }
                    if (status != null) {
                        status.setText("取帧中 " + frameW + "x" + frameH + "  帧 " + frameCount
                                + (fpsNow > 0 ? String.format("  %.1f fps", fpsNow) : ""));
                    }
                }
            });
        } catch (Throwable ignored) {
        }
    }

    /** 采集卡帧后处理：峰值 / 斑马 / 伪色 / 网格 / 安全框。 */
    private static android.graphics.Bitmap applyFx(android.graphics.Bitmap src) {
        boolean peak = fxFlags[0], zebra = fxFlags[1], fc = fxFlags[2];
        boolean grid = fxFlags[3], safe = fxFlags[4];
        if (!peak && !zebra && !fc && !grid && !safe) return src;
        try {
            android.graphics.Bitmap out = src.copy(android.graphics.Bitmap.Config.ARGB_8888, true);
            int w = out.getWidth(), h = out.getHeight();
            if (peak || zebra || fc) {
                int[] px = new int[w * h];
                out.getPixels(px, 0, w, 0, 0, w, h);
                int[] dst = px.clone();
                for (int y = 1; y < h - 1; y++) {
                    for (int x = 1; x < w - 1; x++) {
                        int i = y * w + x;
                        int c0 = px[i];
                        int r = (c0 >> 16) & 0xFF, g = (c0 >> 8) & 0xFF, b = c0 & 0xFF;
                        int luma = (r * 299 + g * 587 + b * 114) / 1000;
                        if (fc) {
                            dst[i] = luma < 40 ? 0xFF0060FF : luma < 75 ? 0xFF00FF80
                                    : luma < 100 ? 0xFFFFFF00 : 0xFFFF0000;
                        } else if (zebra && luma >= 95) {
                            if (((x + y) / 6) % 2 == 0) dst[i] = 0xFFFF00FF;
                        } else if (peak) {
                            int gx = Math.abs((px[i + 1] & 0xFF) - (px[i - 1] & 0xFF));
                            int gy = Math.abs((px[i + w] & 0xFF) - (px[i - w] & 0xFF));
                            if (gx + gy > 60) dst[i] = 0xFFFF3030;
                        }
                    }
                }
                out.setPixels(dst, 0, w, 0, 0, w, h);
            }
            if (grid || safe) {
                android.graphics.Canvas cv = new android.graphics.Canvas(out);
                android.graphics.Paint pt = new android.graphics.Paint();
                if (grid) {
                    pt.setColor(0x66FFFFFF);
                    pt.setStrokeWidth(1.5f);
                    for (int i = 1; i < 3; i++) {
                        cv.drawLine(w * i / 3f, 0, w * i / 3f, h, pt);
                        cv.drawLine(0, h * i / 3f, w, h * i / 3f, pt);
                    }
                }
                if (safe) {
                    pt.setStyle(android.graphics.Paint.Style.STROKE);
                    pt.setStrokeWidth(2f);
                    pt.setColor(0x99FF6B6B);
                    cv.drawRect(w * 0.05f, h * 0.05f, w * 0.95f, h * 0.95f, pt);
                    pt.setColor(0x99FFC857);
                    cv.drawRect(w * 0.10f, h * 0.10f, w * 0.90f, h * 0.90f, pt);
                }
            }
            return out;
        } catch (Throwable t) {
            return src;
        }
    }

    /** 选初始分辨率（对齐老 App：先 setPreviewSize，再挂 Surface，最后 startPreview）。 */
    private static void attach(final Activity host) {
        try {
            if (helper == null || surface == null) return;
            if (!sizeChosen) {
                Object list = helper.getClass().getMethod("getSupportedSizeList").invoke(helper);
                if (list instanceof List && !((List<?>) list).isEmpty()) {
                    Object pick = null;
                    for (Object s : (List<?>) list) {
                        int w = s.getClass().getField("width").getInt(s);
                        int h = s.getClass().getField("height").getInt(s);
                        if (w == 1920 && h == 1080) { pick = s; break; }
                        if (pick == null && w >= 1280) pick = s;
                    }
                    if (pick == null) pick = ((List<?>) list).get(0);
                    helper.getClass().getMethod("setPreviewSize", pick.getClass()).invoke(helper, pick);
                    curSize = pick;
                    sizeChosen = true;
                    say("初始分辨率 " + pick.getClass().getField("width").getInt(pick)
                            + "x" + pick.getClass().getField("height").getInt(pick));
                } else {
                    if (retryCount < 12) {
                        retryCount++;
                        say("等相机就绪…（" + retryCount + "/12）");
                        UI.postDelayed(new Runnable() {
                            public void run() { attach(host); }
                        }, 300);
                        return;
                    }
                    say("尺寸列表为空（已重试 3 次），直接用默认尺寸");
                }
            }
            Surface s = surface.getHolder().getSurface();
            if (s == null || !s.isValid()) {
                say("Surface 无效，稍后重试");
                UI.postDelayed(new Runnable() {
                    public void run() {
                        attach(host);
                    }
                }, 500);
                return;
            }
            try {
                helper.getClass().getMethod("removeSurface", Object.class).invoke(helper, s);
            } catch (Throwable ignored) {
            }
            helper.getClass().getMethod("addSurface", Object.class, boolean.class)
                    .invoke(helper, s, false);
            helper.getClass().getMethod("startPreview").invoke(helper);
            say("预览已启动");
        } catch (Throwable t) {
            Throwable c = t.getCause() != null ? t.getCause() : t;
            say("启动预览失败：" + c.getClass().getSimpleName() + " "
                    + (c.getMessage() == null ? "" : c.getMessage()));
        }
    }

    /** 列出所有「分辨率 @帧率」，点一个就切换。 */
    private static void listSizes(final Activity host) {
        try {
            Object list = helper == null ? null
                    : helper.getClass().getMethod("getSupportedSizeList").invoke(helper);
            if (!(list instanceof List) || ((List<?>) list).isEmpty()) {
                say("还没有尺寸列表（先点「启动」）");
                return;
            }
            final List<?> sizes = (List<?>) list;
            String[] items = new String[sizes.size()];
            for (int i = 0; i < sizes.size(); i++) {
                Object s = sizes.get(i);
                int w = s.getClass().getField("width").getInt(s);
                int h = s.getClass().getField("height").getInt(s);
                Object fps = s.getClass().getField("fpsList").get(s);
                items[i] = w + "x" + h + "  " + String.valueOf(fps);
            }
            new android.app.AlertDialog.Builder(host)
                    .setTitle("选择分辨率")
                    .setItems(items, new android.content.DialogInterface.OnClickListener() {
                        public void onClick(android.content.DialogInterface d, int which) {
                            applySize(host, sizes.get(which));
                        }
                    })
                    .show();
        } catch (Throwable t) {
            say("列尺寸失败：" + t.getClass().getSimpleName());
        }
    }

    private static void applySize(final Activity host, final Object size) {
        final Object before = curSize;
        try {
            try {
                helper.getClass().getMethod("stopPreview").invoke(helper);
            } catch (Throwable ignored) {
            }
            Surface s = surface.getHolder().getSurface();
            if (s != null) {
                try {
                    helper.getClass().getMethod("removeSurface", Object.class).invoke(helper, s);
                } catch (Throwable ignored) {
                }
            }
            helper.getClass().getMethod("setPreviewSize", size.getClass()).invoke(helper, size);
            curSize = size;
            say("切到 " + size.getClass().getField("width").getInt(size)
                    + "x" + size.getClass().getField("height").getInt(size) + "，重新挂载…");
            UI.postDelayed(new Runnable() {
                public void run() {
                    attach(host);
                }
            }, 400);
        } catch (Throwable t) {
            say("切换失败：" + t.getClass().getSimpleName() + "，回退");
            try {
                helper.getClass().getMethod("setPreviewSize", before.getClass()).invoke(helper, before);
                attach(host);
            } catch (Throwable ignored) {
            }
        }
    }
}
