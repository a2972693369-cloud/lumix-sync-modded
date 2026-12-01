package com.lumixmonitor.entry;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

/**
 * USB-C 直连相机：单文件、结构固定的覆盖层。
 *
 * 布局（横竖屏一致）：
 *   预览铺满整屏（FIT_CENTER，等比不变形）
 *   状态行浮在左上
 *   底部一横排按钮，可左右滑动
 *   全屏按钮：隐藏控件 / 再点恢复
 */
public final class UsbView {

    private static final String ACTION_PERM = "com.lumixmonitor.entry.USB_PERM2";
    private static final Handler UI = new Handler(Looper.getMainLooper());

    private static FrameLayout rootView;
    private static ImageView preview;
    private static TextView status;
    private static TextView valueBar;
    private static LinearLayout barRow;
    private static View barHolder;
    private static Activity hostRef;

    private static Object cameraObj;
    private static Object loopObj;
    private static BroadcastReceiver permReceiver;

    private static int frameCount = 0;
    private static int lastW = 0, lastH = 0;
    private static Bitmap lastFrame;
    private static boolean uiHidden = false;
    private static boolean recording = false;
    private static boolean sharpen = false;
    private static boolean fullscreen = false;

    private static final boolean[] fx = new boolean[8]; // 峰值/斑马/伪色/网格/安全框/(LUT)/波形/矢量
    private static float[] lutTable;
    private static int lutSize = 0;
    private static java.util.List<String> lutNames;
    private static int lutIndex = -1;
    private static int wbIndex = 0;
    private static int lastIsoVal = 0;
    private static int lastShVal = 0;
    private static int lastEvVal = 0;

    private static final int ISO_PROP = 0x02000020, ISO_PARAM = 0x02000021;
    private static final int SHUTTER_PROP = 0x02000030, SHUTTER_PARAM = 0x02000031;
    private static final int EV_PROP = 0x02000060, EV_PARAM = 0x02000061;
    private static final int MODE_PROP = 0x02000082;   // 曝光档位（P/A/S/M…）

    private UsbView() {
    }

    // ================================================================== 入口

    public static void show(final Activity host) {
        try {
            dismiss();
            hostRef = host;
            uiHidden = false;
            fullscreen = false;

            rootView = new FrameLayout(host);
            rootView.setBackgroundColor(Color.BLACK);

            preview = new ImageView(host);
            preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
            preview.setBackgroundColor(Color.BLACK);
            preview.setScaleX(1f);
            preview.setScaleY(1f);
            preview.setRotation(0f);
            preview.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    if (uiHidden) setUiHidden(false);
                }
            });
            Overlays.add(rootView, preview, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

            status = new TextView(host);
            status.setTextColor(Color.WHITE);
            status.setTextSize(13f);
            status.setBackgroundColor(0x88000000);
            status.setPadding(dp(host, 10), dp(host, 6), dp(host, 10), dp(host, 6));
            status.setText("准备就绪：相机 USB 模式设为 PC(Tether)，插线后点「连接相机」");
            FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
            slp.gravity = Gravity.TOP | Gravity.START;
            slp.setMargins(dp(host, 8), dp(host, 34), dp(host, 8), 0);
            Overlays.add(rootView, status, slp);

            valueBar = new TextView(host);
            valueBar.setTextColor(0xFFE8B04B);
            valueBar.setTextSize(15f);
            valueBar.setBackgroundColor(0x88000000);
            valueBar.setPadding(dp(host, 10), dp(host, 6), dp(host, 10), dp(host, 6));
            valueBar.setText("ISO --   快门 --   EV --");
            FrameLayout.LayoutParams vlp = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
            vlp.gravity = Gravity.TOP | Gravity.START;
            vlp.setMargins(dp(host, 8), dp(host, 76), dp(host, 8), 0);
            Overlays.add(rootView, valueBar, vlp);

            // 底部：一横排按钮（可左右滑）
            android.widget.HorizontalScrollView hs = new android.widget.HorizontalScrollView(host);
            hs.setHorizontalScrollBarEnabled(false);
            hs.setBackgroundColor(0x99000000);
            barRow = new LinearLayout(host);
            barRow.setOrientation(LinearLayout.HORIZONTAL);
            barRow.setGravity(Gravity.CENTER_VERTICAL);
            Overlays.add(hs, barRow, null);

            FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT);
            blp.gravity = Gravity.BOTTOM;
            Overlays.add(rootView, hs, blp);
            barHolder = hs;

            buildButtons(host);
            Overlays.install(host, rootView);
            startWatchdog();
            startValuePoll();
            rebuildOnRotate(host);
        } catch (Throwable t) {
            toast(host, "USB 页失败：" + t.getClass().getSimpleName()
                    + " " + (t.getMessage() == null ? "" : t.getMessage()));
        }
    }

    private static void buildButtons(final Activity host) {
        btn(host, "连接相机", new View.OnClickListener() {
            public void onClick(View v) {
                new Thread(new Runnable() {
                    public void run() {
                        connectFlow(host);
                    }
                }, "usb-connect").start();
            }
        });
        btn(host, "AF", new View.OnClickListener() {
            public void onClick(View v) {
                afFlow();
            }
        });
        btn(host, "拍照", new View.OnClickListener() {
            public void onClick(View v) {
                callCamera("capture");
            }
        });
        btn(host, "录像", new View.OnClickListener() {
            public void onClick(View v) {
                recording = !recording;
                new Thread(new Runnable() {
                    public void run() {
                        try {
                            Object r = cameraObj.getClass().getMethod("movieRecord", boolean.class)
                                    .invoke(cameraObj, recording);
                            say("录像 " + (recording ? "开始" : "停止") + " -> " + r);
                        } catch (Throwable t) {
                            say("录像失败：" + t.getClass().getSimpleName());
                        }
                    }
                }, "rec").start();
            }
        });
        btn(host, "ISO-", new View.OnClickListener() {
            public void onClick(View v) {
                stepProp("ISO", ISO_PROP, ISO_PARAM, 4, -1);
            }
        });
        btn(host, "ISO自动", new View.OnClickListener() {
            public void onClick(View v) {
                new Thread(new Runnable() {
                    public void run() {
                        try {
                            ensureConnected(hostRef);
                            Object r = cameraObj.getClass().getMethod("setIsoAuto").invoke(cameraObj);
                            say("ISO 自动 -> " + r);
                        } catch (Throwable t) {
                            say("ISO 自动失败：" + t.getClass().getSimpleName());
                        }
                    }
                }, "isoauto").start();
            }
        });
        btn(host, "ISO+", new View.OnClickListener() {
            public void onClick(View v) {
                stepProp("ISO", ISO_PROP, ISO_PARAM, 4, +1);
            }
        });
        btn(host, "快门-", new View.OnClickListener() {
            public void onClick(View v) {
                shutterStep(-1);
            }
        });
        btn(host, "快门+", new View.OnClickListener() {
            public void onClick(View v) {
                shutterStep(+1);
            }
        });
        btn(host, "EV-", new View.OnClickListener() {
            public void onClick(View v) {
                stepProp("EV", EV_PROP, EV_PARAM, 2, -1);
            }
        });
        btn(host, "EV+", new View.OnClickListener() {
            public void onClick(View v) {
                stepProp("EV", EV_PROP, EV_PARAM, 2, +1);
            }
        });
        btn(host, "白平衡", new View.OnClickListener() {
            public void onClick(View v) {
                cycleWb();
            }
        });
        btn(host, "锐化", new View.OnClickListener() {
            public void onClick(View v) {
                sharpen = !sharpen;
                say("锐化 " + (sharpen ? "开" : "关"));
            }
        });
        btn(host, "峰值", new View.OnClickListener() {
            public void onClick(View v) {
                fx[0] = !fx[0];
                say("峰值 " + fx[0]);
            }
        });
        btn(host, "斑马", new View.OnClickListener() {
            public void onClick(View v) {
                fx[1] = !fx[1];
                say("斑马 " + fx[1]);
            }
        });
        btn(host, "伪色", new View.OnClickListener() {
            public void onClick(View v) {
                fx[2] = !fx[2];
                say("伪色 " + fx[2]);
            }
        });
        btn(host, "网格", new View.OnClickListener() {
            public void onClick(View v) {
                fx[3] = !fx[3];
                say("网格 " + fx[3]);
            }
        });
        btn(host, "安全框", new View.OnClickListener() {
            public void onClick(View v) {
                fx[4] = !fx[4];
                say("安全框 " + fx[4]);
            }
        });
        btn(host, "波形", new View.OnClickListener() {
            public void onClick(View v) {
                fx[6] = !fx[6];
                say("波形 " + fx[6]);
            }
        });
        btn(host, "矢量", new View.OnClickListener() {
            public void onClick(View v) {
                fx[7] = !fx[7];
                say("矢量 " + fx[7]);
            }
        });
        btn(host, "LUT", new View.OnClickListener() {
            public void onClick(View v) {
                showLutMenu(host);
            }
        });
        btn(host, "全屏", new View.OnClickListener() {
            public void onClick(View v) {
                setUiHidden(!uiHidden);
            }
        });
        btn(host, "截图", new View.OnClickListener() {
            public void onClick(View v) {
                saveFrame(host);
            }
        });
        btn(host, "日志", new View.OnClickListener() {
            public void onClick(View v) {
                showLog(host);
            }
        });
        btn(host, "清日志", new View.OnClickListener() {
            public void onClick(View v) {
                LOG.setLength(0);
                say("日志已清空");
            }
        });
        btn(host, "关闭", new View.OnClickListener() {
            public void onClick(View v) {
                dismiss();
            }
        });
    }

    private static void btn(Activity host, String text, View.OnClickListener l) {
        Button b = new Button(host);
        b.setText(text);
        b.setTextSize(12f);
        b.setPadding(dp(host, 8), 0, dp(host, 8), 0);
        b.setOnClickListener(l);
        Overlays.add(barRow, b, null);
    }

    public static void dismiss() {
        try {
            if (cfgCb != null && hostRef != null) hostRef.unregisterComponentCallbacks(cfgCb);
        } catch (Throwable ignored) {
        }
        cfgCb = null;
        try {
            if (loopObj != null) loopObj.getClass().getMethod("stop").invoke(loopObj);
        } catch (Throwable ignored) {
        }
        try {
            if (cameraObj != null) cameraObj.getClass().getMethod("close").invoke(cameraObj);
        } catch (Throwable ignored) {
        }
        loopObj = null;
        cameraObj = null;
        try {
            if (permReceiver != null && hostRef != null) hostRef.unregisterReceiver(permReceiver);
        } catch (Throwable ignored) {
        }
        permReceiver = null;
        try {
            if (rootView != null && rootView.getParent() instanceof ViewGroup) {
                ((ViewGroup) rootView.getParent()).removeView(rootView);
            }
        } catch (Throwable ignored) {
        }
        rootView = null;
        pollRunning = false;
        valueBar = null;
        preview = null;
        status = null;
        barRow = null;
        barHolder = null;
    }

    // ============================================================== 旋转重建

    private static android.content.ComponentCallbacks cfgCb;

    private static boolean pollRunning = false;
    private static long lastFrameAt = 0;
    private static int reconnectCount = 0;

    /** 看门狗：10 秒没有新帧就重启取景（最多连续 3 次）。 */
    private static void startWatchdog() {
        UI.postDelayed(new Runnable() {
            public void run() {
                if (rootView == null) return;
                try {
                    long now = android.os.SystemClock.elapsedRealtime();
                    if (cameraObj != null && lastFrameAt > 0 && now - lastFrameAt > 10000
                            && reconnectCount < 3) {
                        reconnectCount++;
                        say("10 秒无画面，重启取景（第 " + reconnectCount + " 次）");
                        new Thread(new Runnable() {
                            public void run() {
                                try {
                                    cameraObj.getClass().getMethod("stopLiveview").invoke(cameraObj);
                                    Thread.sleep(300);
                                    cameraObj.getClass().getMethod("startLiveview").invoke(cameraObj);
                                    resumeLoop();
                                    lastFrameAt = android.os.SystemClock.elapsedRealtime();
                                } catch (Throwable t) {
                                    say("重启取景失败：" + t.getClass().getSimpleName());
                                    prepareControl();
                                }
                            }
                        }, "watchdog").start();
                    }
                } catch (Throwable ignored) {
                }
                UI.postDelayed(this, 5000);
            }
        }, 8000);
    }


    /** 每 2 秒读 ISO / 快门 / EV 的当前值并显示。 */
    private static void startValuePoll() {
        if (pollRunning) return;
        pollRunning = true;
        UI.postDelayed(new Runnable() {
            public void run() {
                if (rootView == null) {
                    pollRunning = false;
                    return;
                }
                new Thread(new Runnable() {
                    public void run() {
                        try {
                            if (cameraObj != null) {
                                // 让出传输：读之前暂停取景，读完恢复
                                pauseLoop();
                                try { Thread.sleep(120); } catch (Throwable ignored) { }
                                int iso = descCurrent(cameraObj.getClass()
                                        .getMethod("getDevicePropDesc", int.class, int.class)
                                        .invoke(cameraObj, ISO_PROP, 4));
                                int sh = descCurrent(cameraObj.getClass()
                                        .getMethod("getDevicePropDesc", int.class, int.class)
                                        .invoke(cameraObj, SHUTTER_PROP, 4));
                                int mode = descCurrent(cameraObj.getClass()
                                        .getMethod("getDevicePropDesc", int.class, int.class)
                                        .invoke(cameraObj, MODE_PROP, 2));
                                int ev = descCurrent(cameraObj.getClass()
                                        .getMethod("getDevicePropDesc", int.class, int.class)
                                        .invoke(cameraObj, EV_PROP, 2));
                                final String txt = "ISO " + isoText(iso)
                                        + "   快门 " + shutterText(sh)
                                        + "   EV " + evText(ev) + "   档位 " + modeName(mode)
                                        + "   帧 " + frameCount;
                                UI.post(new Runnable() {
                                    public void run() {
                                        if (valueBar != null) valueBar.setText(txt);
                                    }
                                });
                                resumeLoop();
                            }
                        } catch (Throwable t) {
                            pollRunning = false;
                            say("参数读取中断：" + t.getClass().getSimpleName() + "，尝试重连");
                            try {
                                prepareControl();
                            } catch (Throwable ignored) {
                            }
                            resumeLoop();
                        }
                    }
                }, "poll").start();
                UI.postDelayed(this, 3000);
            }
        }, 1200);
    }

    /** 曝光档位值 → 文字。 */
    private static String modeName(int v) {
        switch (v) {
            case 1: return "P";
            case 2: return "A";
            case 3: return "S";
            case 4: return "M";
            case 5: return "iA";
            case 6: return "自定义";
            default: return "0x" + Integer.toHexString(v);
        }
    }

    private static String isoText(int v) {
        if (v > 0 && v < 4000000) lastIsoVal = v;
        return lastIsoVal > 0 ? String.valueOf(lastIsoVal) : "--";
    }

    /** 松下快门值 → 文本（60000 = 1/60）。 */
    private static String shutterText(int v) {
        if (v > 0) lastShVal = v;
        if (lastShVal <= 0) return "--";
        v = lastShVal;
        if (v >= 1000) {
            int denom = v / 1000;
            return "1/" + denom;
        }
        if (v == 1000) return "1\"";
        return v + "s";
    }

    /** EV 值 → ±x.x（32768 起为负）。 */
    private static String evText(int v) {
        if (v >= 0 && v < 65536) lastEvVal = v;
        if (v == -1 && lastEvVal >= 0) v = lastEvVal;
        if (v >= 32768) {
            int d = 65536 - v;
            return String.format("-%.1f", d / 1000f);
        }
        return String.format("+%.1f", v / 1000f);
    }

    private static void rebuildOnRotate(final Activity host) {
        try {
            if (cfgCb != null) return;
            cfgCb = new android.content.ComponentCallbacks() {
                @Override
                public void onConfigurationChanged(android.content.res.Configuration c) {
                    UI.post(new Runnable() {
                        public void run() {
                            try {
                                show(host);
                            } catch (Throwable ignored) {
                            }
                        }
                    });
                }

                @Override
                public void onLowMemory() {
                }
            };
            host.registerComponentCallbacks(cfgCb);
        } catch (Throwable ignored) {
        }
    }

    // ============================================================== 小工具

    private static int dp(Activity host, int v) {
        return (int) (v * host.getResources().getDisplayMetrics().density);
    }

    private static final StringBuilder LOG = new StringBuilder();

    private static void say(final String text) {
        android.util.Log.i("LumixUsbView", text);
        LOG.append(text).append('\n');
        UI.post(new Runnable() {
            public void run() {
                if (status != null) status.setText(text);
            }
        });
    }

    private static void toast(Activity host, String msg) {
        try {
            android.widget.Toast.makeText(host, msg, android.widget.Toast.LENGTH_LONG).show();
        } catch (Throwable ignored) {
        }
    }

    private static void setUiHidden(boolean hidden) {
        uiHidden = hidden;
        UI.post(new Runnable() {
            public void run() {
                if (barHolder != null) barHolder.setVisibility(uiHidden ? View.GONE : View.VISIBLE);
                if (status != null) status.setVisibility(uiHidden ? View.GONE : View.VISIBLE);
            }
        });
    }

    // ============================================================== 连接流程

    private static void connectFlow(final Activity host) {
        try {
            UsbManager um = (UsbManager) host.getSystemService(Activity.USB_SERVICE);
            if (um == null) {
                say("USB 服务不可用");
                return;
            }
            UsbDevice tether = null, other = null;
            StringBuilder sb = new StringBuilder("枚举：");
            for (UsbDevice d : um.getDeviceList().values()) {
                int pid = d.getProductId();
                sb.append("\n  ").append(d.getDeviceName())
                        .append("  PID=0x").append(Integer.toHexString(pid));
                if (d.getVendorId() == 0x04DA) {
                    if (pid == 0x2382) {
                        sb.append("  <== PC(Tether)");
                        tether = d;
                    } else {
                        sb.append("  (非 Tether)");
                        other = d;
                    }
                }
            }
            say(sb.toString());
            if (tether == null) {
                say(other != null
                        ? "相机不是 PC(Tether) 模式（可能是服务模式/存储模式），无法取景"
                        : "没找到相机（04DA:2382）");
                return;
            }
            final UsbDevice dev = tether;
            if (!um.hasPermission(dev)) {
                say("请求 USB 权限…");
                requestPerm(host, um, dev);
                return;
            }
            say("打开传输层…");
            Class<?> cc = Class.forName("com.lumixmonitor.usb.LumixUsbConnector");
            Object connector = cc.getConstructor(Context.class).newInstance(host.getApplicationContext());
            Object transport = cc.getMethod("open", UsbDevice.class).invoke(connector, dev);
            say("传输层 OK");

            Class<?> camCls = Class.forName("com.lumixmonitor.lumix.LumixCamera");
            Constructor<?> ctor = camCls.getConstructor(transport.getClass());
            Object camera = ctor.newInstance(transport);
            cameraObj = camera;
            say("建立 PTP 会话…");
            camCls.getMethod("open").invoke(camera);
            say("PTP 会话 OK");
            camCls.getMethod("startLiveview").invoke(camera);
            say("startLiveview OK");

            Class<?> loopCls = Class.forName("com.lumixmonitor.lumix.LiveviewLoop");
            Class<?> f1 = Class.forName("kotlin.jvm.functions.Function1");
            Class<?> f2 = Class.forName("kotlin.jvm.functions.Function2");
            Class<?> f0 = Class.forName("kotlin.jvm.functions.Function0");

            Object onFrame = java.lang.reflect.Proxy.newProxyInstance(
                    f2.getClassLoader(), new Class<?>[]{f2},
                    new java.lang.reflect.InvocationHandler() {
                        public Object invoke(Object p, Method m, Object[] a) {
                            if (a != null && a.length > 0 && a[0] instanceof Bitmap) onBitmap((Bitmap) a[0]);
                            return unit();
                        }
                    });
            Object onErr = java.lang.reflect.Proxy.newProxyInstance(
                    f1.getClassLoader(), new Class<?>[]{f1},
                    new java.lang.reflect.InvocationHandler() {
                        public Object invoke(Object p, Method m, Object[] a) {
                            if (a != null && a.length > 0 && a[0] instanceof Throwable) {
                                say("取景错误：" + ((Throwable) a[0]).getClass().getSimpleName());
                            }
                            return unit();
                        }
                    });
            Object onStop = java.lang.reflect.Proxy.newProxyInstance(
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

            Object loop = loopCls.getConstructor(camCls, f2, f1, f1, f0)
                    .newInstance(camera, onFrame, onErr, onStop, onDead);
            loopObj = loop;
            loopCls.getMethod("start").invoke(loop);
            say("取景已启动");
        } catch (Throwable t) {
            Throwable c = t.getCause() != null ? t.getCause() : t;
            say("连接失败：" + c.getClass().getSimpleName() + " "
                    + (c.getMessage() == null ? "" : c.getMessage()));
        }
    }

    private static void requestPerm(final Activity host, UsbManager um, UsbDevice dev) {
        try {
            Intent i = new Intent(ACTION_PERM);
            i.setPackage(host.getPackageName());
            int flags = (android.os.Build.VERSION.SDK_INT >= 31) ? PendingIntent.FLAG_MUTABLE : 0;
            um.requestPermission(dev, PendingIntent.getBroadcast(host, 0, i, flags));
            if (permReceiver == null) {
                permReceiver = new BroadcastReceiver() {
                    public void onReceive(Context c, Intent intent) {
                        boolean ok = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false);
                        say(ok ? "已授权，请再点一次「连接相机」" : "USB 权限被拒绝");
                    }
                };
                if (android.os.Build.VERSION.SDK_INT >= 33) {
                    host.registerReceiver(permReceiver, new IntentFilter(ACTION_PERM),
                            Context.RECEIVER_NOT_EXPORTED);
                } else {
                    host.registerReceiver(permReceiver, new IntentFilter(ACTION_PERM));
                }
            }
        } catch (Throwable t) {
            say("权限请求失败：" + t.getClass().getSimpleName());
        }
    }

    // ============================================================== 取景帧

    private static void onBitmap(final Bitmap bmp) {
        frameCount++;
        lastFrameAt = android.os.SystemClock.elapsedRealtime();
        reconnectCount = 0;
        lastW = bmp.getWidth();
        lastH = bmp.getHeight();
        lastFrame = bmp;
        final Bitmap out = processFrame(bmp);
        UI.post(new Runnable() {
            public void run() {
                if (preview != null) preview.setImageBitmap(out);
                if (status != null && frameCount % 20 == 1) {
                    status.setText("预览中 " + lastW + "x" + lastH + "  帧 " + frameCount);
                }
            }
        });
    }

    private static Bitmap processFrame(Bitmap src) {
        boolean peak = fx[0], zebra = fx[1], fc = fx[2], grid = fx[3], safe = fx[4];
        boolean wave = fx[6], vec = fx[7];
        boolean useLut = fx[5] && lutTable != null && lutSize > 1;
        if (!peak && !zebra && !fc && !grid && !safe && !wave && !vec && !useLut && !sharpen) return src;
        try {
            Bitmap out = src.copy(Bitmap.Config.ARGB_8888, true);
            int w = out.getWidth(), h = out.getHeight();
            if (peak || zebra || fc || sharpen) {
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
            if (grid || safe || wave || vec) {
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
                }
                if (wave) {
                    int bw = w / 4, bh = h / 4, bx = w - bw - 8, by = h - bh - 8;
                    pt.setStyle(android.graphics.Paint.Style.FILL);
                    pt.setColor(0xAA000000);
                    cv.drawRect(bx, by, bx + bw, by + bh, pt);
                    for (int c = 0; c < Math.min(bw, 128); c++) {
                        int col = out.getPixel((int) ((long) c * w / Math.min(bw, 128)), h / 2);
                        int l = ((col >> 16 & 0xFF) * 299 + (col >> 8 & 0xFF) * 587 + (col & 0xFF) * 114) / 1000;
                        pt.setColor(0xCC44FF88);
                        cv.drawRect(bx + c, by + bh - (l * bh / 255), bx + c + 1, by + bh, pt);
                    }
                }
                if (vec) drawVector(cv, out, pt);
            }
            if (useLut) out = applyLut(out);

            return out;
        } catch (Throwable t) {
            return src;
        }
    }

    /** 三线性插值应用 3D LUT。 */
    private static Bitmap applyLut(Bitmap src) {
        int w = src.getWidth(), h = src.getHeight();
        int[] px = new int[w * h];
        src.getPixels(px, 0, w, 0, 0, w, h);
        int[] dst = new int[px.length];
        int n = lutSize;
        for (int i = 0; i < px.length; i++) {
            int c = px[i];
            float r = ((c >> 16) & 0xFF) / 255f;
            float g = ((c >> 8) & 0xFF) / 255f;
            float b = (c & 0xFF) / 255f;
            float ri = r * (n - 1), gi = g * (n - 1), bi = b * (n - 1);
            int r0 = (int) ri, g0 = (int) gi, b0 = (int) bi;
            int r1 = Math.min(r0 + 1, n - 1), g1 = Math.min(g0 + 1, n - 1), b1 = Math.min(b0 + 1, n - 1);
            float dr = ri - r0, dg = gi - g0, db = bi - b0;
            float outR = 0, outG = 0, outB = 0;
            for (int k = 0; k < 8; k++) {
                int rr = (k & 1) == 0 ? r0 : r1;
                int gg = (k & 2) == 0 ? g0 : g1;
                int bb = (k & 4) == 0 ? b0 : b1;
                float wgt = ((k & 1) == 0 ? 1 - dr : dr) * ((k & 2) == 0 ? 1 - dg : dg)
                        * ((k & 4) == 0 ? 1 - db : db);
                int idx = ((bb * n + gg) * n + rr) * 3;
                outR += lutTable[idx] * wgt;
                outG += lutTable[idx + 1] * wgt;
                outB += lutTable[idx + 2] * wgt;
            }
            int or = Math.max(0, Math.min(255, (int) (outR * 255 + 0.5f)));
            int og = Math.max(0, Math.min(255, (int) (outG * 255 + 0.5f)));
            int ob = Math.max(0, Math.min(255, (int) (outB * 255 + 0.5f)));
            dst[i] = 0xFF000000 | (or << 16) | (og << 8) | ob;
        }
        return Bitmap.createBitmap(dst, w, h, Bitmap.Config.ARGB_8888);
    }

    /** 解析 .cube 文本（自己解析，不依赖 Kotlin 类）。 */
    private static boolean parseCube(String text) {
        try {
            int size = 0;
            java.util.ArrayList<Float> vals = new java.util.ArrayList<Float>();
            for (String raw : text.split("\n")) {
                String line = raw.trim();
                if (line.isEmpty() || line.startsWith("#")) continue;
                if (line.startsWith("LUT_3D_SIZE")) {
                    size = Integer.parseInt(line.split("\\s+")[1].trim());
                    continue;
                }
                if (line.startsWith("TITLE") || line.startsWith("DOMAIN_MIN")
                        || line.startsWith("DOMAIN_MAX") || line.startsWith("LUT_1D")) continue;
                String[] p = line.split("\\s+");
                if (p.length >= 3) {
                    vals.add(Float.parseFloat(p[0]));
                    vals.add(Float.parseFloat(p[1]));
                    vals.add(Float.parseFloat(p[2]));
                }
            }
            if (size < 2 || vals.size() < size * size * size * 3) return false;
            float[] table = new float[size * size * size * 3];
            for (int i = 0; i < table.length; i++) table[i] = vals.get(i);
            lutTable = table;
            lutSize = size;
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 矢量示波器：画 UV 散点 + 参考圆。 */
    private static void drawVector(android.graphics.Canvas cv, Bitmap src, android.graphics.Paint pt) {
        int w = src.getWidth(), h = src.getHeight();
        int vs = Math.min(w, h) / 2;
        int vx = w - vs - 8, vy = 8;
        pt.setStyle(android.graphics.Paint.Style.FILL);
        pt.setColor(0xAA000000);
        cv.drawRect(vx, vy, vx + vs, vy + vs, pt);
        pt.setStyle(android.graphics.Paint.Style.STROKE);
        pt.setStrokeWidth(1f);
        pt.setColor(0x55FFFFFF);
        cv.drawCircle(vx + vs / 2f, vy + vs / 2f, vs / 2f, pt);
        pt.setColor(0x33FFFFFF);
        cv.drawLine(vx + vs / 2f, vy, vx + vs / 2f, vy + vs, pt);
        cv.drawLine(vx, vy + vs / 2f, vx + vs, vy + vs / 2f, pt);
        pt.setStyle(android.graphics.Paint.Style.FILL);
        int stepX = Math.max(1, w / 120), stepY = Math.max(1, h / 120);
        for (int y = 0; y < h; y += stepY) {
            for (int x = 0; x < w; x += stepX) {
                int c = src.getPixel(x, y);
                int r0 = (c >> 16) & 0xFF, g0 = (c >> 8) & 0xFF, b0 = c & 0xFF;
                float u = -0.169f * r0 - 0.331f * g0 + 0.5f * b0;
                float v = 0.5f * r0 - 0.419f * g0 - 0.081f * b0;
                int px2 = (int) (vx + vs / 2f + u * vs / 255f);
                int py2 = (int) (vy + vs / 2f - v * vs / 255f);
                if (px2 > vx && px2 < vx + vs && py2 > vy && py2 < vy + vs) {
                    pt.setColor(0x66FFD24A);
                    cv.drawRect(px2, py2, px2 + 1, py2 + 1, pt);
                }
            }
        }
    }

    private static Object unit() {
        try {
            return Class.forName("kotlin.Unit").getField("INSTANCE").get(null);
        } catch (Throwable t) {
            return null;
        }
    }

    // ============================================================== 控制

    private static void pauseLoop() {
        try {
            if (loopObj != null) loopObj.getClass().getMethod("stop").invoke(loopObj);
        } catch (Throwable ignored) {
        }
    }

    private static void resumeLoop() {
        try {
            if (loopObj != null) loopObj.getClass().getMethod("start").invoke(loopObj);
        } catch (Throwable ignored) {
        }
    }

    private static void prepareControl() {
        try {
            if (cameraObj == null) return;
            Class<?> c = cameraObj.getClass();
            java.lang.reflect.Field f = null;
            while (c != null && f == null) {
                try {
                    f = c.getDeclaredField("transport");
                } catch (Throwable ignored) {
                    c = c.getSuperclass();
                }
            }
            if (f == null) return;
            f.setAccessible(true);
            Object tr = f.get(cameraObj);
            if (tr == null) return;
            try {
                tr.getClass().getMethod("recoverLink").invoke(tr);
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
    }

    /** 若尚未连接，先自动连一次（避免按钮点了只提示"相机未连接"）。 */
    private static void ensureConnected(final Activity host) {
        if (cameraObj != null) return;
        if (host == null) return;
        say("尚未连接，自动连接中…");
        connectFlow(host);
    }

    private static void afFlow() {
        new Thread(new Runnable() {
            public void run() {
                try {
                    ensureConnected(hostRef);
                    if (cameraObj == null) {
                        say("AF：相机未连接");
                        return;
                    }
                    pauseLoop();
                    try {
                        Thread.sleep(250);
                    } catch (Throwable ignored) {
                    }
                    Object r = cameraObj.getClass().getMethod("autoFocus").invoke(cameraObj);
                    say("AF -> " + r);
                    try {
                        Thread.sleep(500);
                    } catch (Throwable ignored) {
                    }
                } catch (Throwable t) {
                    say("AF 失败：" + t.getClass().getSimpleName());
                } finally {
                    resumeLoop();
                }
            }
        }, "af").start();
    }

    private static void callCamera(final String name) {
        new Thread(new Runnable() {
            public void run() {
                try {
                    ensureConnected(hostRef);
                    if (cameraObj == null) {
                        say(name + "：相机未连接");
                        return;
                    }
                    pauseLoop();
                    try {
                        Thread.sleep(150);
                    } catch (Throwable ignored) {
                    }
                    Object r = cameraObj.getClass().getMethod(name).invoke(cameraObj);
                    say(name + " -> " + r);
                    resumeLoop();
                } catch (Throwable t) {
                    say(name + " 失败：" + t.getClass().getSimpleName());
                    resumeLoop();
                }
            }
        }, "cam-" + name).start();
    }

    /**
     * 参数步进（老 App 同款做法）：
     *   不停取景、不做 recoverLink，直接读值属性的 allowed → 写参数属性 → 回读。
     */
    /** 读 PropDesc.current（Kotlin val → 优先 getCurrent()）。 */
    private static int descCurrent(Object desc) {
        if (desc == null) return -1;
        try {
            Object v = desc.getClass().getMethod("getCurrent").invoke(desc);
            if (v instanceof Integer) return (Integer) v;
        } catch (Throwable ignored) {
        }
        try {
            return desc.getClass().getField("current").getInt(desc);
        } catch (Throwable ignored) {
        }
        return -1;
    }

    /** 读 PropDesc.allowed（Kotlin val → 优先 getAllowed()）。 */
    private static int[] descAllowed(Object desc) {
        if (desc == null) return null;
        try {
            Object v = desc.getClass().getMethod("getAllowed").invoke(desc);
            if (v instanceof int[]) return (int[]) v;
        } catch (Throwable ignored) {
        }
        try {
            Object v = desc.getClass().getField("allowed").get(desc);
            if (v instanceof int[]) return (int[]) v;
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void stepProp(final String label, final int propCode, final int paramCode,
                                 final int size, final int delta) {
        new Thread(new Runnable() {
            public void run() {
                try {
                    ensureConnected(hostRef);
                    if (cameraObj == null) {
                        say(label + "：相机未连接");
                        return;
                    }
                    Object desc = cameraObj.getClass()
                            .getMethod("getDevicePropDesc", int.class, int.class)
                            .invoke(cameraObj, propCode, size);
                    int cur = -1;
                    int[] allowed = null;
                    if (desc != null) {
                        cur = descCurrent(desc);
                        allowed = descAllowed(desc);
                    }
                    if (allowed == null || allowed.length == 0) {
                        allowed = fallbackList(label);
                    }
                    if (allowed == null || allowed.length == 0) {
                        say(label + "：相机未给可选值（当前=" + cur + "）");
                        return;
                    }
                    int idx = 0;
                    for (int i = 0; i < allowed.length; i++) {
                        if (allowed[i] == cur) {
                            idx = i;
                            break;
                        }
                    }
                    idx = Math.max(0, Math.min(allowed.length - 1, idx + delta));
                    int val = allowed[idx];
                    Object r = cameraObj.getClass()
                            .getMethod("setDevicePropValue", int.class, int.class, int.class)
                            .invoke(cameraObj, paramCode, size, val);
                    Object after = cameraObj.getClass()
                            .getMethod("getDevicePropDesc", int.class, int.class)
                            .invoke(cameraObj, propCode, size);
                    int now = descCurrent(after);
                    say(label + " -> " + val + "  结果=" + r + "  现值=" + now
                            + (now == val ? "  ✔" : "  ✘"));
                } catch (Throwable t) {
                    Throwable c = t.getCause() != null ? t.getCause() : t;
                    say(label + " 失败：" + c.getClass().getSimpleName()
                            + (c.getMessage() == null ? "" : (" / " + c.getMessage())));
                }
            }
        }, "prop").start();
    }

    private static int shutterIdx = 5;
    private static final String[] SHUTTER_TEXT = {
            "1/8000", "1/4000", "1/2000", "1/1000", "1/500", "1/250",
            "1/125", "1/60", "1/30", "1/15", "1/8", "1/4", "1/2", "1\"", "2\""};

    /** 快门步进：走 LumixCamera.setShutterSpeed(text)，由库负责编码。 */
    private static void shutterStep(final int delta) {
        shutterIdx = Math.max(0, Math.min(SHUTTER_TEXT.length - 1, shutterIdx + delta));
        final String text = SHUTTER_TEXT[shutterIdx];
        new Thread(new Runnable() {
            public void run() {
                try {
                    ensureConnected(hostRef);
                    if (cameraObj == null) {
                        say("快门：相机未连接");
                        return;
                    }
                    trySwitchToManual();
                    int encoded = encodeShutter(text);
                    Object r1 = null;
                    try {
                        r1 = cameraObj.getClass().getMethod("setShutterSpeed", String.class)
                                .invoke(cameraObj, text);
                    } catch (Throwable e1) {
                        say("方式1异常：" + e1.getCause());
                    }
                    if (Boolean.TRUE.equals(r1)) {
                        reportShutter(text, "方式1(库方法)", r1);
                        return;
                    }
                    Object r2 = null;
                    try {
                        r2 = cameraObj.getClass()
                                .getMethod("setDevicePropValue", int.class, int.class, int.class)
                                .invoke(cameraObj, SHUTTER_PARAM, 4, encoded);
                    } catch (Throwable e2) {
                        say("方式2异常：" + e2.getCause());
                    }
                    if (Boolean.TRUE.equals(r2)) {
                        reportShutter(text, "方式2(直写参数)", r2);
                        return;
                    }
                    Object r3 = null;
                    try {
                        cameraObj.getClass().getMethod("setDevicePropValue", int.class, int.class, int.class)
                                .invoke(cameraObj, EV_PARAM, 2, 0);
                        r3 = cameraObj.getClass()
                                .getMethod("setDevicePropValue", int.class, int.class, int.class)
                                .invoke(cameraObj, SHUTTER_PARAM, 4, encoded);
                    } catch (Throwable e3) {
                        say("方式3异常：" + e3.getCause());
                    }
                    reportShutter(text, "方式3(先EV后快门)", r3);
                } catch (Throwable t) {
                    Throwable c = t.getCause() != null ? t.getCause() : t;
                    say("快门失败：" + c.getClass().getSimpleName());
                }
            }
        }, "shutter").start();
    }

    /** 快门文本 → 编码（1/125 → 125000；2" → 2000|0x80000000）。 */
    /** 档位不是 M/S 时，尝试写档位到 M（部分机型允许，多数只读）。 */
    private static void trySwitchToManual() {
        try {
            Object md = cameraObj.getClass()
                    .getMethod("getDevicePropDesc", int.class, int.class)
                    .invoke(cameraObj, MODE_PROP, 2);
            int mode = descCurrent(md);
            if (mode == 3 || mode == 4) return;
            Object r = cameraObj.getClass()
                    .getMethod("setDevicePropValue", int.class, int.class, int.class)
                    .invoke(cameraObj, MODE_PROP, 2, 4);
            Object after = cameraObj.getClass()
                    .getMethod("getDevicePropDesc", int.class, int.class)
                    .invoke(cameraObj, MODE_PROP, 2);
            int now = descCurrent(after);
            say("档位 " + modeName(mode) + " 尝试切 M（结果=" + r + "，现值=" + modeName(now) + "）");
        } catch (Throwable t) {
            say("档位切换尝试失败：" + t.getClass().getSimpleName());
        }
    }

    private static int encodeShutter(String text) {
        try {
            if (text.startsWith("1/")) {
                double d = Double.parseDouble(text.substring(2));
                return (int) Math.round(d * 1000.0);
            }
            String s = text.replace("\"", "");
            double sec = Double.parseDouble(s);
            return (int) Math.round(sec * 1000.0) | 0x80000000;
        } catch (Throwable t) {
            return 0;
        }
    }

    private static void reportShutter(String text, String how, Object r) {
        int now = -1;
        try {
            Object after = cameraObj.getClass()
                    .getMethod("getDevicePropDesc", int.class, int.class)
                    .invoke(cameraObj, SHUTTER_PROP, 4);
            now = descCurrent(after);
        } catch (Throwable ignored) {
        }
        if (Boolean.TRUE.equals(r)) {
            say("快门 " + text + " 通过" + how + "  现值=" + now + "  ✔");
        } else {
            String mode = "未知";
            try {
                Object md = cameraObj.getClass()
                        .getMethod("getDevicePropDesc", int.class, int.class)
                        .invoke(cameraObj, MODE_PROP, 2);
                mode = modeName(descCurrent(md));
            } catch (Throwable ignored) {
            }
            say("快门 " + text + " 三种方式都被拒（档位 " + mode + "，需 M/S 档）");
        }
    }

    /** 相机不给 allowed 时用的兜底序列。 */
    private static int[] fallbackList(String label) {
        if (label.startsWith("ISO")) {
            return new int[]{100, 200, 400, 800, 1600, 3200, 6400, 12800, 25600, 51200};
        }
        if (label.startsWith("快门")) {
            // Panasonic 快门常用编码值（1/4000 … 1/8），按 4 字节参数写入
            return new int[]{0x1F40, 0x1F41, 0x1F42, 0x1F43, 0x1F44, 0x1F45,
                    0x1F46, 0x1F47, 0x1F48, 0x1F49, 0x1F4A};
        }
        if (label.startsWith("EV")) {
            return new int[]{0x00, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08,
                    0x09, 0x0A, 0x0B, 0x0C, 0x0D, 0x0E, 0x0F, 0x10, 0x11, 0x12};
        }
        return null;
    }

    private static void cycleWb() {
        final int[] codes = {1, 2, 3, 4, 5, 6, 7, 8};
        final String[] names = {"AWB", "AWBc", "日光", "阴天", "阴影", "白炽灯", "闪光灯", "自定义"};
        wbIndex = (wbIndex + 1) % codes.length;
        final int code = codes[wbIndex];
        final String name = names[wbIndex];
        new Thread(new Runnable() {
            public void run() {
                try {
                    ensureConnected(hostRef);
                    if (cameraObj == null) {
                        say("白平衡：相机未连接");
                        return;
                    }
                    pauseLoop();
                    Object r = cameraObj.getClass().getMethod("setWhiteBalance", int.class)
                            .invoke(cameraObj, code);
                    say("白平衡 " + name + " -> " + r);
                    resumeLoop();
                } catch (Throwable t) {
                    say("白平衡失败：" + t.getClass().getSimpleName());
                    resumeLoop();
                }
            }
        }, "wb").start();
    }

    // ============================================================== 工具

    /** LUT 菜单：内置循环 / 导入 .cube / 关闭。 */
    private static void showLutMenu(final Activity host) {
        try {
            String[] items = {"内置 LUT 循环", "导入 .cube 文件", "关闭 LUT"};
            new android.app.AlertDialog.Builder(host)
                    .setTitle("LUT")
                    .setItems(items, new android.content.DialogInterface.OnClickListener() {
                        public void onClick(android.content.DialogInterface d, int which) {
                            if (which == 0) {
                                cycleLut(host);
                            } else if (which == 1) {
                                pickLut(host);
                            } else {
                                lutTable = null;
                                lutSize = 0;
                                fx[5] = false;
                                say("LUT 关闭");
                            }
                        }
                    })
                    .show();
        } catch (Throwable t) {
            toast(host, "LUT 菜单失败");
        }
    }

    private static final int REQ_LUT = 0x4C55;

    /** 拉起系统文件选择器选 .cube。 */
    private static void pickLut(final Activity host) {
        try {
            android.content.Intent i = new android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(android.content.Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            host.startActivityForResult(i, REQ_LUT);
        } catch (Throwable t) {
            toast(host, "无法打开文件选择器：" + t.getClass().getSimpleName());
        }
    }

    /** HomeActivity.onActivityResult 转发到这里。 */
    public static void onActivityResult(final Activity host, int requestCode, int resultCode, android.content.Intent data) {
        if (requestCode != REQ_LUT) return;
        if (resultCode != android.app.Activity.RESULT_OK || data == null || data.getData() == null) {
            say("LUT 导入已取消");
            return;
        }
        final android.net.Uri uri = data.getData();
        new Thread(new Runnable() {
            public void run() {
                try {
                    java.io.InputStream is = host.getContentResolver().openInputStream(uri);
                    java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
                    is.close();
                    String text = new String(bos.toByteArray(), "UTF-8");
                    if (parseCube(text)) {
                        fx[5] = true;
                        say("LUT 已导入（" + lutSize + "³ 表）");
                    } else {
                        say("LUT 解析失败（不是标准 .cube？）");
                    }
                } catch (Throwable t) {
                    say("LUT 读取失败：" + t.getClass().getSimpleName());
                }
            }
        }, "lut-import").start();
    }

    private static void cycleLut(final Activity host) {
        new Thread(new Runnable() {
            public void run() {
                try {
                    if (lutNames == null) {
                        lutNames = new java.util.ArrayList<String>();
                        String[] all = host.getAssets().list("luts");
                        if (all != null) {
                            for (String n : all) {
                                if (n.endsWith(".cube")) lutNames.add(n);
                            }
                        }
                    }
                    if (lutNames.isEmpty()) {
                        say("assets/luts 里没有 .cube");
                        return;
                    }
                    lutIndex++;
                    if (lutIndex >= lutNames.size()) {
                        lutIndex = -1;
                        lutTable = null;
                        lutSize = 0;
                        fx[5] = false;
                        say("LUT 关闭");
                        return;
                    }
                    String name = lutNames.get(lutIndex);
                    java.io.InputStream is = host.getAssets().open("luts/" + name);
                    java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
                    is.close();
                    String text = new String(bos.toByteArray(), "UTF-8");
                    if (parseCube(text)) {
                        fx[5] = true;
                        say("LUT -> " + name + "（" + lutSize + "³ 表）");
                    } else {
                        say("LUT 解析失败：" + name);
                    }
                } catch (Throwable t) {
                    say("LUT 加载失败：" + t.getClass().getSimpleName());
                }
            }
        }, "lut").start();
    }

    private static void saveFrame(final Activity host) {
        try {
            if (lastFrame == null) {
                toast(host, "还没有画面");
                return;
            }
            String name = "lumix-frame-" + System.currentTimeMillis() + ".jpg";
            android.content.ContentValues cv = new android.content.ContentValues();
            cv.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, name);
            cv.put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "image/jpeg");
            cv.put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH,
                    android.os.Environment.DIRECTORY_PICTURES + "/LumixExt");
            android.net.Uri uri = host.getContentResolver()
                    .insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) {
                toast(host, "无法创建图片");
                return;
            }
            java.io.OutputStream os = host.getContentResolver().openOutputStream(uri);
            lastFrame.compress(Bitmap.CompressFormat.JPEG, 95, os);
            os.close();
            toast(host, "已保存 Pictures/LumixExt/" + name);
        } catch (Throwable t) {
            toast(host, "保存失败：" + t.getClass().getSimpleName());
        }
    }

    private static void showLog(final Activity host) {
        try {
            String text = LOG.length() == 0 ? "（无）" : LOG.toString();
            new android.app.AlertDialog.Builder(host)
                    .setTitle("USB 日志")
                    .setMessage(text)
                    .setPositiveButton("导出", new android.content.DialogInterface.OnClickListener() {
                        public void onClick(android.content.DialogInterface d, int w) {
                            exportLog(host);
                        }
                    })
                    .setNegativeButton("关闭", null)
                    .show();
        } catch (Throwable t) {
            toast(host, "日志失败");
        }
    }

    private static void exportLog(Activity host) {
        try {
            String name = "lumix-usb-" + System.currentTimeMillis() + ".txt";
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
            toast(host, "已导出 Download/" + name);
        } catch (Throwable t) {
            toast(host, "导出失败");
        }
    }
}
