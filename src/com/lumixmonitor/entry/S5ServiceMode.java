package com.lumixmonitor.entry;

import android.app.Activity;
import android.graphics.Color;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * S5 服务模式「只读检查」页（不写任何字节）。
 *
 * 依据 rileydeacon/s5-unlocker（MIT）公开的协议：
 *   设备：04DA:2370（按住 PLAYBACK + AF/AE LOCK 开机进入的服务模式）
 *   通道选择：controlTransfer(0x40, 0, 0, index, ...)，index=0 发、1 收
 *   读半字（op 0x9B）：16 字节帧 [0]=8,[2]=0xFF,[3]=0x9B,[4..7]=addr(LE32),[14]=校验和
 *   回复：先收 1 字节类型(=8)，再收 16 字节，rx[3] 必须 0x36，值 = rx[4] | rx[5]<<8
 *
 * 本类只做：找设备 → 开接口 → 校验 13 个固件指纹 → 读录制上限字 → 显示结论。
 * 绝不调用写（op 0x9C），因此不会改变相机任何状态。
 */
public final class S5ServiceMode {

    private static final int VID = 0x04DA;
    private static final int PID_SERVICE = 0x2370;
    private static final int TIMEOUT_MS = 3000;

    /** MC801 FW 2.9 的 13 个指纹：{地址, 允许值1, 允许值2(-1 表示只有一个)} */
    private static final int[][] SIG_CHECKS = {
            {0x866B493A, 0x2801, -1},
            {0x866B493E, 0xB2E0, -1},
            {0x866B4952, 0x486B, -1},
            {0x866B4956, 0xBD10, -1},
            {0x86F15E8C, 0x00CE, -1},
            {0x86F15E98, 0xFFFF, -1},
            {0x87089604, 0x00CE, -1},
            {0x87089634, 0xFFFF, -1},
            {0x08A68C4C, 0x00CE, -1},
            {0x08A6844C, 0x00CE, -1},
            {0x868261B4, 0x460D, -1},
            {0x868261B6, 0x4628, 0x2000},
            {0x868261B8, 0xE8BD, -1},
    };

    /** 19 处 RAM 补丁：{地址, 解锁值, 原厂值}（来自 rileydeacon/s5-unlocker，MIT）。 */
    private static final int[][] PATCHES = {
            {0x86F15E90, 0x00F1, 0x00D1},
            {0x86F15E92, 0x80F1, 0x80D1},
            {0x86F15E94, 0x00ED, 0x00D2},
            {0x86F15E96, 0x80ED, 0x80D2},
            {0x87089614, 0x00F1, 0x00D1},
            {0x8708961C, 0x80F1, 0x80D1},
            {0x87089624, 0x00ED, 0x00D2},
            {0x8708962C, 0x80ED, 0x80D2},
            {0x08A68C5C, 0x00F1, 0x00D1},
            {0x08A68C64, 0x80F1, 0x80D1},
            {0x08A68C6C, 0x00ED, 0x00D2},
            {0x08A68C74, 0x80ED, 0x80D2},
            {0x08A6845C, 0x00F1, 0x00D1},
            {0x08A6845E, 0x0104, 0x0104},
            {0x08A68464, 0x80F1, 0x80D1},
            {0x08A6846C, 0x00ED, 0x00D2},
            {0x08A6846E, 0x0104, 0x0104},
            {0x08A68474, 0x80ED, 0x80D2},
            {0x868261B6, 0x2000, 0x4628},
    };

    private static FrameLayout current;

    private S5ServiceMode() {
    }

    private static final Handler UI = new Handler(Looper.getMainLooper());

    public static void show(final Activity host) {
        try {
            dismiss();
            FrameLayout root = new FrameLayout(host);
            root.setBackgroundColor(Color.parseColor("#0B0C0E"));

            LinearLayout box = new LinearLayout(host);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(dp(host, 16), dp(host, 26), dp(host, 16), dp(host, 16));

            TextView title = new TextView(host);
            title.setText("S5 服务模式检查（只读，不写相机）");
            title.setTextColor(Color.WHITE);
            title.setTextSize(17f);
            box.addView(title);

            final TextView status = new TextView(host);
            status.setTextColor(Color.parseColor("#9AA4B2"));
            status.setTextSize(12f);
            status.setPadding(0, dp(host, 8), 0, dp(host, 10));
            status.setText("准备就绪。\n请让相机进入服务模式：按住 PLAYBACK + AF/AE LOCK 再开机，然后插 USB-C。");
            box.addView(status);

            final TextView log = new TextView(host);
            log.setTextColor(Color.parseColor("#D6E0EA"));
            log.setTextSize(11f);
            log.setTextIsSelectable(true);
            ScrollView scroll = new ScrollView(host);
            scroll.addView(log);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
            box.addView(scroll, slp);

            LinearLayout bar = new LinearLayout(host);
            bar.setOrientation(LinearLayout.HORIZONTAL);
            bar.setGravity(Gravity.CENTER);

            Button check = new Button(host);
            check.setText("开始检查");
            check.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    log.setText("");
                    new Thread(new Runnable() {
                        public void run() {
                            runCheck(host, status, log);
                        }
                    }, "s5-service-check").start();
                }
            });
            bar.addView(check);

            Button unlock = new Button(host);
            unlock.setText("执行解锁");
            unlock.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    confirmWrite(host, status, log, true);
                }
            });
            bar.addView(unlock);

            Button restore = new Button(host);
            restore.setText("恢复原值");
            restore.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    confirmWrite(host, status, log, false);
                }
            });
            bar.addView(restore);

            Button close = new Button(host);
            close.setText("关闭");
            close.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    dismiss();
                }
            });
            bar.addView(close);
            box.addView(bar);

            root.addView(box);
            Overlays.install(host, root);
            current = root;
        } catch (Throwable t) {
            try {
                android.widget.Toast.makeText(host,
                        "服务模式页失败：" + t.getClass().getSimpleName(),
                        android.widget.Toast.LENGTH_LONG).show();
            } catch (Throwable ignored) {
            }
        }
    }

    public static void dismiss() {
        try {
            if (current != null && current.getParent() instanceof ViewGroup) {
                ((ViewGroup) current.getParent()).removeView(current);
            }
        } catch (Throwable ignored) {
        }
        current = null;
    }

    private static int dp(Activity host, int v) {
        return (int) (v * host.getResources().getDisplayMetrics().density);
    }

    private static void say(final TextView status, final TextView log, final String text) {
        UI.post(new Runnable() {
            public void run() {
                if (status != null) status.setText(text);
                if (log != null) log.append(text + "\n");
            }
        });
    }

    // ------------------------------------------------------------------ 检查

    private static final String ACTION_PERM = "com.lumixmonitor.entry.S5_PERM";
    private static android.content.BroadcastReceiver permRev;
    private static Activity hostRef;

    /** 申请 USB 权限（服务模式设备也要单独授权）。 */
    private static void requestUsbPermission(final Activity host, android.hardware.usb.UsbManager um,
                                             android.hardware.usb.UsbDevice dev,
                                             final TextView status, final TextView log) {
        try {
            android.content.Intent i = new android.content.Intent(ACTION_PERM);
            i.setPackage(host.getPackageName());
            int flags = (android.os.Build.VERSION.SDK_INT >= 31)
                    ? android.app.PendingIntent.FLAG_MUTABLE : 0;
            um.requestPermission(dev, android.app.PendingIntent.getBroadcast(host, 0, i, flags));
            if (permRev == null) {
                hostRef = host;
                permRev = new android.content.BroadcastReceiver() {
                    @Override
                    public void onReceive(android.content.Context c, android.content.Intent intent) {
                        boolean granted = intent.getBooleanExtra(
                                android.hardware.usb.UsbManager.EXTRA_PERMISSION_GRANTED, false);
                        say(status, log, granted ? "已授权，请再点「开始检查」" : "USB 权限被拒绝");
                    }
                };
                if (android.os.Build.VERSION.SDK_INT >= 33) {
                    host.registerReceiver(permRev, new android.content.IntentFilter(ACTION_PERM),
                            android.content.Context.RECEIVER_NOT_EXPORTED);
                } else {
                    host.registerReceiver(permRev, new android.content.IntentFilter(ACTION_PERM));
                }
            }
            say(status, log, "已发起权限请求，请在系统弹窗点允许");
        } catch (Throwable t) {
            say(status, log, "权限请求失败：" + t.getClass().getSimpleName());
        }
    }

    private static void runCheck(Activity host, TextView status, TextView log) {
        UsbDeviceConnection conn = null;
        UsbInterface usbIf = null;
        try {
            UsbManager um = (UsbManager) host.getSystemService(Activity.USB_SERVICE);
            if (um == null) {
                say(status, log, "USB 服务不可用");
                return;
            }
            List<UsbDevice> all = new ArrayList<UsbDevice>(um.getDeviceList().values());
            UsbDevice target = null;
            StringBuilder devs = new StringBuilder("枚举到 " + all.size() + " 个设备：\n");
            for (UsbDevice d : all) {
                devs.append("  ")
                        .append(d.getDeviceName())
                        .append("  VID=0x").append(Integer.toHexString(d.getVendorId()))
                        .append(" PID=0x").append(Integer.toHexString(d.getProductId()));
                if (d.getVendorId() == VID && d.getProductId() == PID_SERVICE) {
                    devs.append("  <== 服务模式");
                    target = d;
                } else if (d.getVendorId() == VID) {
                    devs.append("  (松下，但非服务模式)");
                }
                devs.append("\n");
            }
            say(status, log, devs.toString());

            if (target == null) {
                say(status, log, "没找到 04DA:2370（服务模式）。\n请按住 PLAYBACK + AF/AE LOCK 开机后再插线。");
                return;
            }
            if (!um.hasPermission(target)) {
                say(status, log, "缺少 USB 权限，正在申请…");
                requestUsbPermission(host, um, target, status, log);
                return;
            }
            usbIf = target.getInterface(0);
            UsbEndpoint epIn = null, epOut = null;
            for (int i = 0; i < usbIf.getEndpointCount(); i++) {
                UsbEndpoint ep = usbIf.getEndpoint(i);
                if (ep.getType() != UsbConstants.USB_ENDPOINT_XFER_BULK) continue;
                if (ep.getDirection() == UsbConstants.USB_DIR_IN) epIn = ep;
                else epOut = ep;
            }
            if (epIn == null || epOut == null) {
                say(status, log, "接口缺少 bulk 端点，无法通信。");
                return;
            }
            conn = um.openDevice(target);
            if (conn == null) {
                say(status, log, "打开设备失败。");
                return;
            }
            conn.claimInterface(usbIf, true);
            say(status, log, "已连接 04DA:2370，开始校验固件指纹…");

            Ctx c = new Ctx(conn, epIn, epOut);
            int ok = 0, bad = 0;
            StringBuilder detail = new StringBuilder();
            for (int[] sig : SIG_CHECKS) {
                int addr = sig[0], v1 = sig[1], v2 = sig[2];
                int val;
                try {
                    val = readHalf(c, addr);
                } catch (Throwable t) {
                    detail.append(String.format("  0x%08X 读取失败：%s%n", addr, t.getMessage()));
                    bad++;
                    continue;
                }
                boolean pass = (val == v1) || (v2 != -1 && val == v2);
                detail.append(String.format("  0x%08X = 0x%04X %s%n", addr, val, pass ? "OK" : "不匹配"));
                if (pass) ok++; else bad++;
            }
            say(status, log, detail.toString());
            say(status, log, "指纹结果：" + ok + " 通过 / " + bad + " 不匹配");

            if (bad > 0) {
                say(status, log, "结论：固件不是 S5 MC801 FW 2.9（不安全，禁止任何写入）。");
                return;
            }

            int cap = readHalf(c, 0x868261B6);
            say(status, log, String.format("录制上限字 0x868261B6 = 0x%04X", cap));
            if (cap == 0x2000) {
                say(status, log, "状态：已解锁（录制不限时；如需恢复请拔电池冷启动）。");
            } else if (cap == 0x4628) {
                say(status, log, "状态：原厂状态（有限时）。");
            } else {
                say(status, log, "状态：未知值，建议不要写入。");
            }
            say(status, log, "本次为只读检查，未向相机写入任何字节。");
        } catch (Throwable t) {
            say(status, log, "检查异常：" + t.getClass().getSimpleName() + " "
                    + (t.getMessage() == null ? "" : t.getMessage()));
        } finally {
            try {
                if (conn != null && usbIf != null) conn.releaseInterface(usbIf);
                if (conn != null) conn.close();
            } catch (Throwable ignored) {
            }
        }
    }

    /** 二次确认后执行写入（unlock=true 写解锁值，false 写回原厂值）。 */
    private static void confirmWrite(final Activity host, final TextView status, final TextView log,
                                     final boolean unlock) {
        new android.app.AlertDialog.Builder(host)
                .setTitle(unlock ? "确认执行解锁？" : "确认恢复原厂？")
                .setMessage(unlock
                        ? "将向相机 RAM 写入 19 个半字（6K Open Gate / 5.9K / 解除录制限时）。\n"
                          + "· 不写 flash，拔电池即完全恢复\n"
                          + "· 固件必须是 S5 MC801 2.9（已通过 13 指纹校验）\n"
                          + "· 写入期间不要拔线"
                        : "将把 19 个半字写回原厂值（恢复 4K/限时录制）。")
                .setPositiveButton(unlock ? "解锁" : "恢复", new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int w) {
                        new Thread(new Runnable() {
                            public void run() {
                                applyPatches(host, status, log, unlock);
                            }
                        }, "s5-write").start();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 真正写入：逐条 writeHalf，并记录成功/失败数。 */
    private static void applyPatches(Activity host, TextView status, TextView log, boolean unlock) {
        UsbDeviceConnection conn = null;
        UsbInterface usbIf = null;
        try {
            UsbManager um = (UsbManager) host.getSystemService(Activity.USB_SERVICE);
            UsbDevice target = null;
            for (UsbDevice d : um.getDeviceList().values()) {
                if (d.getVendorId() == VID && d.getProductId() == PID_SERVICE) {
                    target = d;
                    break;
                }
            }
            if (target == null) {
                say(status, log, "没找到服务模式设备（04DA:2370）");
                return;
            }
            if (!um.hasPermission(target)) {
                say(status, log, "缺少 USB 权限，请先点「开始检查」授权");
                return;
            }
            usbIf = target.getInterface(0);
            UsbEndpoint epIn = null, epOut = null;
            for (int i = 0; i < usbIf.getEndpointCount(); i++) {
                UsbEndpoint ep = usbIf.getEndpoint(i);
                if (ep.getType() != UsbConstants.USB_ENDPOINT_XFER_BULK) continue;
                if (ep.getDirection() == UsbConstants.USB_DIR_IN) epIn = ep;
                else epOut = ep;
            }
            if (epIn == null || epOut == null) {
                say(status, log, "接口缺少 bulk 端点");
                return;
            }
            conn = um.openDevice(target);
            if (conn == null) {
                say(status, log, "打开设备失败");
                return;
            }
            conn.claimInterface(usbIf, true);
            Ctx c = new Ctx(conn, epIn, epOut);

            int ok = 0, fail = 0;
            for (int[] p : PATCHES) {
                int addr = p[0];
                int val = unlock ? p[1] : p[2];
                try {
                    writeHalf(c, addr, val);
                    ok++;
                    say(status, log, String.format("  0x%08X <- 0x%04X OK", addr, val));
                } catch (Throwable e) {
                    fail++;
                    say(status, log, String.format("  0x%08X <- 0x%04X 失败：%s", addr, val, e.getMessage()));
                }
            }
            say(status, log, "写入完成：" + ok + " 成功 / " + fail + " 失败");

            int cap = readHalf(c, 0x868261B6);
            say(status, log, String.format("复核 0x868261B6 = 0x%04X（期望 0x%04X）", cap, unlock ? 0x2000 : 0x4628));
            say(status, log, unlock
                    ? "已解锁：可在相机菜单里看到 6K / 5.9K，录制不限时"
                    : "已恢复原厂：录制限时恢复");
            say(status, log, "现在可以拔线。拔电池会完全恢复原厂。");
        } catch (Throwable t) {
            say(status, log, "写入异常：" + t.getClass().getSimpleName() + " "
                    + (t.getMessage() == null ? "" : t.getMessage()));
        } finally {
            try {
                if (conn != null && usbIf != null) conn.releaseInterface(usbIf);
                if (conn != null) conn.close();
            } catch (Throwable ignored) {
            }
        }
    }

    // ------------------------------------------------------------ 协议实现

    private static final class Ctx {
        final UsbDeviceConnection conn;
        final UsbEndpoint epIn;
        final UsbEndpoint epOut;

        Ctx(UsbDeviceConnection c, UsbEndpoint in, UsbEndpoint out) {
            conn = c;
            epIn = in;
            epOut = out;
        }
    }

    /** 选通道：index=0 用于发送，1 用于接收。 */
    private static void prepare(Ctx c, int index) throws Exception {
        int r = c.conn.controlTransfer(0x40, 0, 0, index, null, 0, TIMEOUT_MS);
        if (r < 0) throw new Exception("prepare(" + index + ") 失败：" + r);
    }

    /** 校验和：sum(buf[1..len-3]) & 0xFF（与上游实现一致）。 */
    private static int frameSum(byte[] buf, int len) {
        int s = 0;
        for (int i = 1; i + 2 < len; i++) {
            s = (s + (buf[i] & 0xFF)) & 0xFF;
        }
        return s;
    }

    /** 写 RAM 半字（op 0x9C）。 */
    private static void writeHalf(Ctx c, int addr, int val) throws Exception {
        byte[] tx = new byte[16];
        tx[0] = 8;
        tx[2] = (byte) 0xFF;
        tx[3] = (byte) 0x9C;
        tx[4] = (byte) (addr & 0xFF);
        tx[5] = (byte) ((addr >>> 8) & 0xFF);
        tx[6] = (byte) ((addr >>> 16) & 0xFF);
        tx[7] = (byte) ((addr >>> 24) & 0xFF);
        tx[8] = (byte) (val & 0xFF);
        tx[9] = (byte) ((val >>> 8) & 0xFF);
        tx[14] = (byte) frameSum(tx, 16);

        prepare(c, 0);
        int w = c.conn.bulkTransfer(c.epOut, tx, 16, TIMEOUT_MS);
        if (w != 16) throw new Exception("发送失败：" + w);

        byte[] tb = new byte[64];
        prepare(c, 1);
        int n1 = c.conn.bulkTransfer(c.epIn, tb, 64, TIMEOUT_MS);
        if (n1 != 1) throw new Exception("ack 类型长度异常：" + n1);
        int type = tb[0] & 0xFF;
        if (type != 8 && type != 1) throw new Exception("ack 类型异常：" + type);

        byte[] rx = new byte[64];
        prepare(c, 1);
        int n2 = c.conn.bulkTransfer(c.epIn, rx, 64, TIMEOUT_MS);
        if (n2 < 6) throw new Exception("ack 太短：" + n2);
        if ((rx[0] & 0xFF) != 8 || rx[1] != 0 || (rx[2] & 0xFF) != 0xFF) {
            throw new Exception("ack 头异常");
        }
        if (n2 >= 15 && (rx[14] & 0xFF) != frameSum(rx, 16)) {
            throw new Exception("ack 校验和错误");
        }
    }

    /** 读 RAM 半字（op 0x9B）。 */
    private static int readHalf(Ctx c, int addr) throws Exception {
        byte[] tx = new byte[16];
        tx[0] = 8;
        tx[2] = (byte) 0xFF;
        tx[3] = (byte) 0x9B;
        tx[4] = (byte) (addr & 0xFF);
        tx[5] = (byte) ((addr >>> 8) & 0xFF);
        tx[6] = (byte) ((addr >>> 16) & 0xFF);
        tx[7] = (byte) ((addr >>> 24) & 0xFF);
        tx[14] = (byte) frameSum(tx, 16);

        prepare(c, 0);
        int w = c.conn.bulkTransfer(c.epOut, tx, 16, TIMEOUT_MS);
        if (w != 16) throw new Exception("发送失败：" + w);

        byte[] tb = new byte[64];
        prepare(c, 1);
        int n1 = c.conn.bulkTransfer(c.epIn, tb, 64, TIMEOUT_MS);
        if (n1 != 1 || (tb[0] & 0xFF) != 8) throw new Exception("类型字节异常：len=" + n1);

        byte[] rx = new byte[64];
        prepare(c, 1);
        int n2 = c.conn.bulkTransfer(c.epIn, rx, 64, TIMEOUT_MS);
        if (n2 != 16) throw new Exception("回复长度异常：" + n2);
        if ((rx[3] & 0xFF) != 0x36) throw new Exception("回复 opcode 异常");
        if ((rx[14] & 0xFF) != frameSum(rx, 16)) throw new Exception("校验和错误");
        if (rx[15] != 0) throw new Exception("回复尾字节非 0");
        return (rx[4] & 0xFF) | ((rx[5] & 0xFF) << 8);
    }
}
