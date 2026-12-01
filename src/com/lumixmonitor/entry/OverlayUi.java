package com.lumixmonitor.entry;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

/**
 * 最轻量的"预览覆盖层"：直接把 View 加到官方 Activity 的 DecorView 上。
 *
 * 为什么不新增 Activity、也不用 Dialog：
 *   · Activity 需要 manifest 注册 + 类加载 + 主题，任何一环失败就闪退
 *   · Dialog 需要窗口令牌与主题，也曾失败
 *   · 往 DecorView 加 View 只需要宿主 Activity 的 ViewGroup，依赖最少
 */
public final class OverlayUi {

    private static FrameLayout current;
    private static final Handler UI = new Handler(Looper.getMainLooper());

    private OverlayUi() {
    }

    /** 入口：在官方 Activity 上叠加一个预览层。 */
    public static void show(final Activity host) {
        try {
            dismiss();
            final FrameLayout root = new FrameLayout(host);
            root.setBackgroundColor(Color.BLACK);

            final TextView status = new TextView(host);
            status.setTextColor(Color.WHITE);
            status.setTextSize(13f);
            status.setText("正在启动…");
            FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT);
            slp.gravity = Gravity.TOP | Gravity.START;
            slp.setMargins(dp(host, 12), dp(host, 12), 0, 0);
            root.addView(status, slp);

            final ImageView preview = new ImageView(host);
            preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
            root.addView(preview, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT));

            LinearLayout bar = new LinearLayout(host);
            bar.setOrientation(LinearLayout.HORIZONTAL);
            FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT);
            blp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            blp.setMargins(0, 0, 0, dp(host, 20));
            root.addView(bar, blp);

            Button close = new Button(host);
            close.setText("关闭");
            close.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    dismiss();
                }
            });
            bar.addView(close);

            boolean attached = false;
            try {
                ViewGroup decor = (ViewGroup) host.getWindow().getDecorView();
                decor.addView(root, new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
                current = root;
                attached = true;
            } catch (Throwable t1) {
                android.util.Log.w("LumixOverlay", "addView 失败，改用 Dialog", t1);
            }
            if (!attached) {
                fallbackDialog(host, root);
            }

            status.setText("覆盖层已加载，开始连接相机…");
            new Thread(new Runnable() {
                public void run() {
                    runPipeline(host, status, preview);
                }
            }, "noir-overlay").start();
        } catch (Throwable t) {
            try {
                android.widget.Toast.makeText(host,
                        "覆盖层失败：" + t.getClass().getSimpleName()
                                + " " + (t.getMessage() == null ? "" : t.getMessage()),
                        android.widget.Toast.LENGTH_LONG).show();
            } catch (Throwable ignored) {
            }
        }
    }

    /** 回退方案：用 Dialog 承载同一个 View。 */
    private static void fallbackDialog(final Activity host, View content) {
        try {
            final android.app.Dialog d = new android.app.Dialog(
                    host, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
            d.setContentView(content);
            d.setOnDismissListener(new android.content.DialogInterface.OnDismissListener() {
                public void onDismiss(android.content.DialogInterface di) {
                    dismiss();
                }
            });
            d.show();
            dialog = d;
        } catch (Throwable t) {
            try {
                android.widget.Toast.makeText(host,
                        "覆盖层与 Dialog 都失败：" + t.getClass().getSimpleName(),
                        android.widget.Toast.LENGTH_LONG).show();
            } catch (Throwable ignored) {
            }
        }
    }

    private static android.app.Dialog dialog;

    private static int dp(Activity host, int v) {
        return (int) (v * host.getResources().getDisplayMetrics().density);
    }

    private static void say(final TextView tv, final String text) {
        android.util.Log.i("LumixOverlay", text);
        UI.post(new Runnable() {
            public void run() {
                if (tv != null) tv.setText(text);
            }
        });
    }

    /** 连接 + 取景（全部反射调用我们自己的协议栈）。 */
    private static void runPipeline(final Activity host, final TextView status, final ImageView preview) {
        Object camera = null;
        Object loop = null;
        try {
            android.hardware.usb.UsbManager um =
                    (android.hardware.usb.UsbManager) host.getSystemService(Activity.USB_SERVICE);
            if (um == null) {
                say(status, "USB 服务不可用");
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
                say(status, "没找到松下相机（04DA）");
                return;
            }
            if (!um.hasPermission(dev)) {
                say(status, "缺少 USB 权限：请重新打开本页并在系统弹窗点允许");
                return;
            }

            say(status, "打开传输层…");
            Class<?> cc = Class.forName("com.lumixmonitor.usb.LumixUsbConnector");
            Object connector = cc.getConstructor(android.content.Context.class)
                    .newInstance(host.getApplicationContext());
            Object transport = cc.getMethod("open", android.hardware.usb.UsbDevice.class)
                    .invoke(connector, dev);

            say(status, "建立 PTP 会话…");
            Class<?> camCls = Class.forName("com.lumixmonitor.lumix.LumixCamera");
            Constructor<?> ctor = camCls.getConstructor(transport.getClass());
            camera = ctor.newInstance(transport);
            camCls.getMethod("open").invoke(camera);

            say(status, "启动取景…");
            camCls.getMethod("startLiveview").invoke(camera);

            Class<?> loopCls = Class.forName("com.lumixmonitor.lumix.LiveviewLoop");
            Class<?> f1 = Class.forName("kotlin.jvm.functions.Function1");
            Class<?> f2 = Class.forName("kotlin.jvm.functions.Function2");
            Class<?> f0 = Class.forName("kotlin.jvm.functions.Function0");

            Object onFrame = java.lang.reflect.Proxy.newProxyInstance(
                    f2.getClassLoader(), new Class<?>[]{f2},
                    new java.lang.reflect.InvocationHandler() {
                        public Object invoke(Object p, Method m, Object[] a) {
                            if (a != null && a.length > 0 && a[0] instanceof Bitmap) {
                                showBitmap(preview, status, (Bitmap) a[0]);
                            }
                            return unit();
                        }
                    });
            Object onError = java.lang.reflect.Proxy.newProxyInstance(
                    f1.getClassLoader(), new Class<?>[]{f1},
                    new java.lang.reflect.InvocationHandler() {
                        public Object invoke(Object p, Method m, Object[] a) {
                            if (a != null && a.length > 0 && a[0] instanceof Throwable) {
                                say(status, "取景错误：" + ((Throwable) a[0]).getClass().getSimpleName());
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
                            say(status, "取景中断");
                            return unit();
                        }
                    });

            loop = loopCls.getConstructor(camCls, f2, f1, f1, f0)
                    .newInstance(camera, onFrame, onError, onStopped, onDead);
            loopCls.getMethod("start").invoke(loop);
            say(status, "取景已启动，等待画面…");
        } catch (Throwable t) {
            Throwable c = t.getCause() != null ? t.getCause() : t;
            say(status, "失败：" + c.getClass().getSimpleName() + " "
                    + (c.getMessage() == null ? "" : c.getMessage()));
        }
    }

    private static int frames = 0;

    private static void showBitmap(final ImageView preview, final TextView status, final Bitmap bmp) {
        frames++;
        UI.post(new Runnable() {
            public void run() {
                if (preview != null) preview.setImageBitmap(bmp);
                if (status != null && frames % 10 == 1) {
                    status.setText("USB-C " + bmp.getWidth() + "x" + bmp.getHeight()
                            + "  帧 " + frames);
                }
            }
        });
    }

    private static Object unit() {
        try {
            return Class.forName("kotlin.Unit").getField("INSTANCE").get(null);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 关闭覆盖层。 */
    public static void dismiss() {
        try {
            if (dialog != null) {
                dialog.dismiss();
                dialog = null;
            }
        } catch (Throwable ignored) {
        }
        try {
            if (current != null && current.getParent() instanceof ViewGroup) {
                ((ViewGroup) current.getParent()).removeView(current);
            }
        } catch (Throwable ignored) {
        }
        current = null;
    }
}
