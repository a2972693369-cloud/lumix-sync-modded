package com.lumixmonitor.entry;

import android.app.Activity;
import android.view.View;
import android.view.ViewGroup;

/**
 * 覆盖层挂载工具：统一处理"同一时间只允许一个覆盖层"。
 *
 * 之前多次出现 `IllegalStateException: The specified child already has a parent`，
 * 根因是旧覆盖层还挂在 DecorView 上（用户按返回键时我们没收到回调），
 * 新建时又 addView 同一个实例或被复用的 View。
 */
final class Overlays {

    private static final String TAG = "lumixOverlayRoot";

    private Overlays() {
    }

    /** 清掉所有残留的覆盖层（按 tag 扫描 DecorView 直接子节点）。 */
    static void purge(Activity host) {
        try {
            ViewGroup decor = (ViewGroup) host.getWindow().getDecorView();
            for (int i = decor.getChildCount() - 1; i >= 0; i--) {
                View child = decor.getChildAt(i);
                if (child != null && TAG.equals(child.getTag())) {
                    decor.removeViewAt(i);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 关闭当前最上层覆盖层；返回 true 表示已处理（用于拦截返回键）。 */
    static boolean closeTop(android.app.Activity host) {
        boolean handled = false;
        try {
            android.view.ViewGroup decor = (android.view.ViewGroup) host.getWindow().getDecorView();
            for (int i = decor.getChildCount() - 1; i >= 0; i--) {
                android.view.View child = decor.getChildAt(i);
                if (child != null && TAG.equals(child.getTag())) {
                    decor.removeViewAt(i);
                    handled = true;
                }
            }
        } catch (Throwable ignored) {
        }
        return handled;
    }

    /** 挂上覆盖层：先清残留，再摘父，再添加。 */
    static void install(Activity host, View root) {
        try {
            purge(host);
            if (root.getParent() instanceof ViewGroup) {
                ((ViewGroup) root.getParent()).removeView(root);
            }
            root.setTag(TAG);
            registerBack(host);
            ViewGroup decor = (ViewGroup) host.getWindow().getDecorView();
            decor.addView(root, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        } catch (Throwable ignored) {
        }
    }

    /** API 33+ 的返回键回调：predictive back 不走 onBackPressed，必须单独注册。 */
    private static Object backCallback;

    static void registerBack(final android.app.Activity host) {
        if (android.os.Build.VERSION.SDK_INT < 33) return;
        try {
            if (backCallback != null) return;
            backCallback = new android.window.OnBackInvokedCallback() {
                @Override
                public void onBackInvoked() {
                    closeTop(host);
                }
            };
            android.window.OnBackInvokedDispatcher dispatcher = host.getOnBackInvokedDispatcher();
            if (dispatcher == null) return;
            dispatcher.registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_OVERLAY,
                    (android.window.OnBackInvokedCallback) backCallback);
        } catch (Throwable ignored) {
        }
    }

    /** 安全 addView：先把子 View 从旧父摘掉。 */
    static void add(ViewGroup parent, View child, ViewGroup.LayoutParams lp) {
        try {
            if (child.getParent() instanceof ViewGroup) {
                ((ViewGroup) child.getParent()).removeView(child);
            }
        } catch (Throwable ignored) {
        }
        try {
            if (lp == null) parent.addView(child);
            else parent.addView(child, lp);
        } catch (Throwable ignored) {
        }
    }
}
