package com.lumixmonitor.entry;

import android.app.Activity;
import android.widget.Toast;

/**
 * 最小探针：只做一件事——弹一个 Toast。
 *
 * 用途：验证「磁贴点击 → 调用我们 dex 里的静态方法」这条链路是否成立。
 *   · 能看到 Toast  → 说明 smali 注入 + 类加载都正常，闪退发生在我们更深的代码里
 *   · 直接闪退      → 说明连静态调用都过不去（类加载/签名/descriptor 问题）
 *
 * 内部再做一次自检并把结果放进 Toast 文本，这样一次点击就能看到关键信息。
 */
public final class Probe {

    private Probe() {
    }

    /** 磁贴入口：只弹 Toast，绝不启动界面。 */
    public static void ping(final Activity host) {
        String msg;
        try {
            StringBuilder sb = new StringBuilder();
            sb.append("扩展探针 OK\n");
            sb.append("Probe: ").append(check("com.lumixmonitor.entry.Probe"));
            sb.append("UsbDialog: ").append(check("com.lumixmonitor.entry.UsbDialog"));
            sb.append("UvcExt: ").append(check("com.lumixmonitor.entry.UvcExtActivity"));
            sb.append("LumixCamera: ").append(check("com.lumixmonitor.lumix.LumixCamera"));
            sb.append("kotlin.Unit: ").append(check("kotlin.Unit"));
            msg = sb.toString();
        } catch (Throwable t) {
            msg = "探针异常：" + t.getClass().getSimpleName();
        }
        final String text = msg;
        try {
            host.runOnUiThread(new Runnable() {
                public void run() {
                    Toast.makeText(host, text, Toast.LENGTH_LONG).show();
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private static String check(String cls) {
        try {
            Class.forName(cls);
            return "OK\n";
        } catch (Throwable t) {
            return "缺失(" + t.getClass().getSimpleName() + ")\n";
        }
    }
}
