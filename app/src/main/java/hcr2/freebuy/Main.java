package hcr2.freebuy;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class Main implements IXposedHookLoadPackage {

    static final String TAG = "FreeBuy";
    static final String PKG = "com.fingersoft.hcr2";

    static ClassLoader cl;
    static Class<?> purchaseCls;
    static Object okResult;
    static Object listener;
    static String pending;
    static String lastSku;
    static long lastAt;
    static Runnable fallback;
    static final Set<String> owned = new HashSet<>();
    static final Set<String> hooked = new HashSet<>();
    static final Handler ui = new Handler(Looper.getMainLooper());

    @Override public void handleLoadPackage(XC_LoadPackage.LoadPackageParam l) {
        if (!PKG.equals(l.packageName)) return;
        cl = l.classLoader;
        try {
            purchaseCls = XposedHelpers.findClassIfExists(
                "com.android.billingclient.api.Purchase", cl);
            if (purchaseCls == null) return;
            okResult = buildOk();
            if (okResult == null) return;

            hookBuilder();
            hookLaunch();
            hookQuery();
            hookConsume();
            Log.i(TAG, "hooks installed");
        } catch (Throwable t) { Log.e(TAG, "init", t); }
    }

    // --- capture the game's listener, then hook its concrete class ---

    void hookBuilder() {
        try {
            Class<?> b = XposedHelpers.findClassIfExists(
                "com.android.billingclient.api.BillingClient$Builder", cl);
            if (b == null) return;
            XposedBridge.hookAllMethods(b, "setListener", new XC_MethodHook() {
                protected void afterHookedMethod(MethodHookParam p) {
                    if (p.args.length < 1 || p.args[0] == null) return;
                    listener = p.args[0];
                    hookUpdated(listener.getClass());
                }
            });
        } catch (Throwable t) { Log.w(TAG, "builder", t); }
    }

    void hookLaunch() {
        try {
            Class<?> c = XposedHelpers.findClassIfExists(
                "com.android.billingclient.api.BillingClientImpl", cl);
            if (c == null) return;
            XposedBridge.hookAllMethods(c, "launchBillingFlow", new XC_MethodHook() {
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        String sku = skuOf(p.args);
                        if (sku == null) return;
                        p.setResult(okResult);
                        pending = sku;
                        if (listener != null) hookUpdated(listener.getClass());
                        ui.removeCallbacks(fallback);
                        final String s = sku;
                        fallback = new Runnable() { public void run() { manualFire(s); } };
                        ui.postDelayed(fallback, 600);
                    } catch (Throwable t) { Log.w(TAG, "launch", t); }
                }
            });
        } catch (Throwable t) { Log.w(TAG, "launchHook", t); }
    }

    void hookUpdated(Class<?> cls) {
        if (cls == null) return;
        if (!hooked.add(cls.getName() + "#u")) return;
        try {
            XposedBridge.hookAllMethods(cls, "onPurchasesUpdated", new XC_MethodHook() {
                protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        List<?> list = p.args.length > 1 ? (List<?>) p.args[1] : null;
                        if (list != null && !list.isEmpty()) {
                            pending = null;
                            ui.removeCallbacks(fallback);
                            return;
                        }
                        String sku = pending;
                        if (sku == null) return;
                        long now = SystemClock.elapsedRealtime();
                        if (sku.equals(lastSku) && now - lastAt < 3000) { pending = null; return; }
                        pending = null; lastSku = sku; lastAt = now;
                        ui.removeCallbacks(fallback);

                        Object pur = makePurchase(sku);
                        if (pur == null) return;
                        p.args[0] = okResult;
                        List<Object> one = new ArrayList<>();
                        one.add(pur);
                        p.args[1] = one;
                        owned.add(sku);
                        Log.i(TAG, "granted " + sku);
                    } catch (Throwable t) { Log.w(TAG, "updated", t); }
                }
            });
        } catch (Throwable t) { Log.w(TAG, "hookUpdated", t); }
    }

    void hookQuery() {
        try {
            Class<?> c = XposedHelpers.findClassIfExists(
                "com.android.billingclient.api.BillingClientImpl", cl);
            if (c == null) return;
            XposedBridge.hookAllMethods(c, "queryPurchasesAsync", new XC_MethodHook() {
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        Object cb = p.args[p.args.length - 1];
                        if (cb == null) return;
                        Class<?> k = cb.getClass();
                        if (!hooked.add(k.getName() + "#q")) return;
                        XposedBridge.hookAllMethods(k, "onQueryPurchasesResponse", new XC_MethodHook() {
                            protected void beforeHookedMethod(MethodHookParam q) {
                                try {
                                    q.args[0] = okResult;
                                    List<Object> out = new ArrayList<>();
                                    for (String s : owned) {
                                        Object o = makePurchase(s);
                                        if (o != null) out.add(o);
                                    }
                                    q.args[1] = out;
                                } catch (Throwable t) { Log.w(TAG, "queryCb", t); }
                            }
                        });
                    } catch (Throwable t) { Log.w(TAG, "query", t); }
                }
            });
        } catch (Throwable t) { Log.w(TAG, "queryHook", t); }
    }

    void hookConsume() {
        try {
            Class<?> c = XposedHelpers.findClassIfExists(
                "com.android.billingclient.api.BillingClientImpl", cl);
            if (c == null) return;
            XposedBridge.hookAllMethods(c, "consumeAsync", new XC_MethodHook() {
                protected void afterHookedMethod(MethodHookParam p) {
                    try {
                        if (p.args.length < 2 || p.args[1] == null) return;
                        Class<?> k = p.args[1].getClass();
                        if (!hooked.add(k.getName() + "#c")) return;
                        XposedBridge.hookAllMethods(k, "onConsumeResponse", new XC_MethodHook() {
                            protected void beforeHookedMethod(MethodHookParam q) {
                                q.args[0] = okResult;
                            }
                        });
                    } catch (Throwable t) { Log.w(TAG, "consume", t); }
                }
            });
        } catch (Throwable t) { Log.w(TAG, "consumeHook", t); }
    }

    // --- helpers ---

    void manualFire(String sku) {
        if (listener == null || !sku.equals(pending)) return;
        pending = null;
        try {
            Object pur = makePurchase(sku);
            if (pur == null) return;
            List<Object> one = new ArrayList<>();
            one.add(pur);
            XposedHelpers.callMethod(listener, "onPurchasesUpdated", okResult, one);
            owned.add(sku);
            lastSku = sku; lastAt = SystemClock.elapsedRealtime();
        } catch (Throwable t) { Log.w(TAG, "fire", t); }
    }

    Object buildOk() {
        try {
            Class<?> r = XposedHelpers.findClassIfExists(
                "com.android.billingclient.api.BillingResult", cl);
            if (r == null) return null;
            Object b;
            try { b = XposedHelpers.callStaticMethod(r, "newBuilder"); }
            catch (Throwable t) {
                Class<?> bc = XposedHelpers.findClassIfExists(
                    "com.android.billingclient.api.BillingResult$Builder", cl);
                if (bc == null) return null;
                b = bc.newInstance();
            }
            XposedHelpers.callMethod(b, "setResponseCode", 0);
            return XposedHelpers.callMethod(b, "build");
        } catch (Throwable t) { Log.w(TAG, "okResult", t); return null; }
    }

    Object makePurchase(String sku) {
        try {
            String json = "{\"orderId\":\"GPA.3390-0000-0000-" + rnd() + "\","
                + "\"packageName\":\"" + PKG + "\",\"productId\":\"" + sku + "\","
                + "\"purchaseTime\":" + System.currentTimeMillis()
                + ",\"purchaseState\":0,\"purchaseToken\":\"" + rnd()
                + "\",\"quantity\":1,\"acknowledged\":true,\"autoRenewing\":false}";
            String sig = "MIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEA";
            for (Constructor<?> k : purchaseCls.getDeclaredConstructors()) {
                Class<?>[] t = k.getParameterTypes();
                if (t.length == 2 && t[0] == String.class && t[1] == String.class) {
                    k.setAccessible(true);
                    return k.newInstance(json, sig);
                }
            }
        } catch (Throwable t) { Log.w(TAG, "purchase", t); }
        return null;
    }

    String rnd() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }

    String skuOf(Object[] args) {
        for (Object a : args) {
            if (a == null) continue;
            try {
                Object list = XposedHelpers.callMethod(a, "getProductDetailsParamsList");
                Object first = ((List<?>) list).get(0);
                Object pd = XposedHelpers.callMethod(first, "getProductDetails");
                return (String) XposedHelpers.callMethod(pd, "getProductId");
            } catch (Throwable ignored) {}
        }
        return null;
    }
}
