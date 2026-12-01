package com.lumixmonitor.entry;

import android.app.Activity;
import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * 功能总览页：把三个扩展页的所有按钮、已知限制、状态说明集中列出来。
 * 纯静态文本，依赖最少（与 UsbView/S5ServiceMode 相同的覆盖层写法）。
 */
public final class HelpView {

    private static FrameLayout current;

    private HelpView() {
    }

    public static void show(final Activity host) {
        try {
            dismiss();
            FrameLayout root = new FrameLayout(host);
            root.setBackgroundColor(Color.parseColor("#0B0C0E"));

            LinearLayout box = new LinearLayout(host);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(dp(host, 16), dp(host, 28), dp(host, 16), dp(host, 16));

            TextView title = new TextView(host);
            title.setText("功能总览");
            title.setTextColor(Color.WHITE);
            title.setTextSize(18f);
            box.addView(title);

            TextView body = new TextView(host);
            body.setTextColor(Color.parseColor("#C9D3DE"));
            body.setTextSize(12f);
            body.setTextIsSelectable(true);
            body.setPadding(0, dp(host, 10), 0, dp(host, 10));
            body.setText(CONTENT);
            ScrollView scroll = new ScrollView(host);
            scroll.addView(body);
            box.addView(scroll, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

            LinearLayout bar = new LinearLayout(host);
            bar.setGravity(Gravity.CENTER);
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
                        "总览页失败：" + t.getClass().getSimpleName(),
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

    private static final String CONTENT =
            "【USB-C 直连相机】\n"
            + "前提：相机 USB 模式 = PC(Tether)，插线后 VID 应为 04DA:2382\n"
            + "· 连接相机 —— 建立 PTP 会话并启动取景\n"
            + "· AF / 拍照 / 录像 —— 自动对焦、拍照、录像开关\n"
            + "· 尺寸 —— 循环切换取景尺寸（640x432 → 1024x576 …）\n"
            + "· ISO- / ISO+ —— 按相机允许列表步进\n"
            + "· 快门- / 快门+ —— 1/4000 … 2 秒，共 14 档\n"
            + "· EV- / EV+ —— ±3EV，1/3 档步进\n"
            + "· FSR —— GL 自适应放大 + 锐化（比直接拉伸清晰）\n"
            + "· 全屏 —— 铺满 + 旋转 90°，再点还原\n"
            + "· 2x —— 数字放大 2 倍\n"
            + "· 峰值 / 斑马 / 伪色 —— 对焦与曝光辅助\n"
            + "· 网格 / 安全框 —— 构图辅助\n"
            + "· 波形 / 矢量 —— 亮度波形与 UV 散点\n"
            + "· LUT —— 6 个官方 .cube 循环切换\n"
            + "· 截图 —— 当前帧存到 Pictures/LumixExt\n"
            + "· 日志 / 清日志 —— 导出到 Download 或清空\n"
            + "· 关闭 —— 断开并释放\n\n"
            + "【采集卡监看】\n"
            + "· 启动 —— Surface 直显（库自己画）\n"
            + "· 取帧模式 —— 取 RGB 帧自己转 Bitmap 显示（Surface 黑屏时的备选）\n"
            + "· 分辨率 —— 列出「宽x高 帧率列表」，点选切换，失败自动回退\n"
            + "· 峰值 / 斑马 / 伪色 / 网格 / 安全框 —— 仅帧模式有效\n\n"
            + "【S5 解锁（只读）】\n"
            + "· 需要相机进入服务模式：按住 PLAYBACK + AF/AE LOCK 再开机\n"
            + "· 服务模式设备为 04DA:2370（该模式不支持取景）\n"
            + "· 校验 13 个固件指纹，全部通过才显示「可解锁」\n"
            + "· 读取 0x868261B6：0x4628 = 原厂限时，0x2000 = 已解锁\n"
            + "· 本页只读，不写任何字节；执行解锁按钮尚未开放\n\n"
            + "【已知限制】\n"
            + "· 峰值/斑马/伪色/波形/矢量 是 CPU 计算，帧率随分辨率下降\n"
            + "· FSR 是「FSR 风格」的双边滤波 + 锐化，非 AMD 官方逐像素实现\n"
            + "· 采集卡切分辨率后若黑屏，会退回上一档\n"
            + "· 服务模式设备不能取景，取景必须用 PC(Tether) 2382\n";
}
