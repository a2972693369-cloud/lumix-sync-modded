package com.lumixmonitor.entry;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * USB 直连的「安全入口」。
 *
 * 这个类只做一件事：不做任何重活、不引用任何可能缺失的类，先把一屏诊断信息画出来，
 * 再让用户点按钮进入真正的 UsbPageActivity。
 *
 * 目的：区分「页面类加载失败导致闪退」和「页面内部逻辑问题」。
 */
public class UsbSafeActivity extends Activity {

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setBackgroundColor(Color.parseColor("#0B0C0E"));
            box.setPadding(dp(16), dp(24), dp(16), dp(16));

            TextView title = new TextView(this);
            title.setText("USB-C 直连（安全入口）");
            title.setTextColor(Color.WHITE);
            title.setTextSize(18f);
            box.addView(title);

            TextView info = new TextView(this);
            info.setTextColor(Color.parseColor("#9AA4B2"));
            info.setTextSize(12f);
            info.setPadding(0, dp(10), 0, dp(14));
            info.setText(diagnose());
            box.addView(info);

            Button enter = new Button(this);
            enter.setText("进入 USB 直连页");
            enter.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    try {
                        android.content.Intent i = new android.content.Intent();
                        i.setClassName(UsbSafeActivity.this,
                                "com.lumixmonitor.entry.UsbPageActivity");
                        startActivity(i);
                    } catch (Throwable t) {
                        info.setText("启动失败：" + t.getClass().getSimpleName()
                                + "\n" + t.getMessage());
                    }
                }
            });
            box.addView(enter);

            Button close = new Button(this);
            close.setText("关闭");
            close.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    finish();
                }
            });
            box.addView(close);

            setContentView(box);
        } catch (Throwable t) {
            TextView tv = new TextView(this);
            tv.setText("安全入口也失败了：" + t.getClass().getSimpleName());
            tv.setTextColor(0xFFFF6B6B);
            setContentView(tv);
        }
    }

    /** 只做只读诊断，不申请权限、不开设备。 */
    private String diagnose() {
        StringBuilder sb = new StringBuilder();
        sb.append("类检查：\n");
        String[] classes = {
                "com.lumixmonitor.entry.UsbPageActivity",
                "com.lumixmonitor.usb.LumixUsbConnector",
                "com.lumixmonitor.lumix.LumixCamera",
                "com.lumixmonitor.lumix.LiveviewLoop",
                "com.lumixmonitor.ptp.PtpUsbTransport",
                "com.lumixmonitor.ptp.PtpLog",
                "kotlin.Unit",
        };
        for (String c : classes) {
            sb.append("  ").append(c.substring(c.lastIndexOf('.') + 1)).append(": ");
            try {
                Class.forName(c);
                sb.append("OK\n");
            } catch (Throwable t) {
                sb.append("缺失（").append(t.getClass().getSimpleName()).append("）\n");
            }
        }
        sb.append("\n设备：");
        try {
            android.hardware.usb.UsbManager um =
                    (android.hardware.usb.UsbManager) getSystemService(USB_SERVICE);
            if (um == null) {
                sb.append("USB 服务不可用\n");
            } else {
                int n = um.getDeviceList().size();
                sb.append(n).append(" 个\n");
                for (android.hardware.usb.UsbDevice d : um.getDeviceList().values()) {
                    sb.append("  ").append(d.getDeviceName())
                            .append("  VID=0x").append(Integer.toHexString(d.getVendorId()))
                            .append(d.getVendorId() == 0x04DA ? "  <== 松下" : "")
                            .append("\n");
                }
            }
        } catch (Throwable t) {
            sb.append("枚举失败：").append(t.getClass().getSimpleName()).append("\n");
        }
        return sb.toString();
    }
}
