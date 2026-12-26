package hcr2.freebuy;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import de.robv.android.xposed.*;
import de.robv.android.xposed.XC_MethodHook.MethodHookParam;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.lang.reflect.Constructor;
import java.util.*;

public class Main implements IXposedHookLoadPackage {
    static final String TAG = "FreeBuy";
    static final String PKG = "com.fingersoft.hcr2";
    static Object listener = null;
    static ClassLoader cl = null;
    static final Map<String, Object> OWNED = new HashMap<>();

    @Override public void handleLoadPackage(XC_LoadPackage.LoadPackageParam l) {
        if (!PKG.equals(l.packageName)) return;
        cl = l.classLoader;
        try { Class.forName("com.android.billingclient.api.BillingClient", false, cl); }
        catch (Throwable t) { return; }

        hookListener();
        hookLaunch();
        hookQuery();
        hookConsume();
    }

    void hookListener() {
        try {
            Class<?> b = XposedHelpers.findClassIfExists(
                "com.android.billingclient.api.BillingClient$Builder", cl);
            Class<?> li = XposedHelpers.findClassIfExists(
                "com.android.billingclient.api.PurchasesUpdatedListener", cl);
            if (b == null || li == null) return;
            XposedBridge.hookAllMethods(b, "setListener", new XC_MethodHook() {
                protected void afterHookedMethod(MethodHookParam p) { listener = p.args[0]; }
            });
        } catch (Throwable t) { Log.w(TAG, "listener: " + t); }
    }

    void hookLaunch() {
        try {
            Class<?> c = XposedHelpers.findClassIfExists(
                "com.android.billingclient.api.BillingClientImpl", cl);
            if (c == null) return;
            XposedBridge.hookAllMethods(c, "launchBillingFlow", new XC_MethodHook() {
                protected void afterHookedMethod(MethodHookParam p) {
                    if (p.getResult() != null) return;
                    String sku = skuOf(p.args);
                    if (sku == null) return;
                    ok(p);
                    new Handler(Looper.getMainLooper()).post(() -> fire(sku));
                }
            });
        } catch (Throwable t) { Log.w(TAG, "launch: " + t); }
    }

    void hookQuery() {
        try {
            Class<?> c = XposedHelpers.findClassIfExists(
                "com.android.billingclient.api.BillingClientImpl", cl);
            if (c == null) return;
            XposedBridge.hookAllMethods(c, "queryPurchasesAsync", new XC_MethodHook() {
                protected void afterHookedMethod(MethodHookParam p) {
                    Object last = p.args[p.args.length - 1];
                    if (last == null) return;
                    try {
                        XposedHelpers.callMethod(last, "onQueryPurchasesResponse",
                            okResult(), new ArrayList<Object>(OWNED.values()));
                    } catch (Throwable t) { Log.w(TAG, "query: " + t); }
                }
            });
        } catch (Throwable t) { Log.w(TAG, "queryHook: " + t); }
    }

    void hookConsume() {
        try {
            Class<?> c = XposedHelpers.findClassIfExists(
                "com.android.billingclient.api.BillingClientImpl", cl);
            if (c == null) return;
            XposedBridge.hookAllMethods(c, "consumeAsync", new XC_MethodHook() {
                protected void afterHookedMethod(MethodHookParam p) {
                    Object cb = p.args.length > 1 ? p.args[1] : null;
                    if (cb == null) return;
                    try {
                        XposedHelpers.callMethod(cb, "onConsumeResponse",
                            okResult(), (String) p.args[0]);
                        p.setResult(null);
                    } catch (Throwable t) { Log.w(TAG, "consume: " + t); }
                }
            });
        } catch (Throwable t) { Log.w(TAG, "consumeHook: " + t); }
    }

    static Object okResult() {
        try {
            Class<?> br = XposedHelpers.findClass(
                "com.android.billingclient.api.BillingResult", cl);
            Object builder = XposedHelpers.callStaticMethod(br, "newBuilder");
            XposedHelpers.callMethod(builder, "setResponseCode", 0);
            return XposedHelpers.callMethod(builder, "build");
        } catch (Throwable t) { return null; }
    }

    static void ok(MethodHookParam p) {
        try { p.setResult(okResult()); } catch (Throwable ignored) {}
    }

    static String skuOf(Object[] args) {
        for (Object a : args) {
            if (a == null) continue;
            try {
                List<?> list = (List<?>) XposedHelpers.callMethod(a, "getProductDetailsParamsList");
                Object pd = XposedHelpers.callMethod(list.get(0), "getProductDetails");
                return (String) XposedHelpers.callMethod(pd, "getProductId");
            } catch (Throwable ignored) {}
        }
        return null;
    }

    static void fire(String sku) {
        if (listener == null) { Log.w(TAG, "no listener"); return; }
        try {
            Class<?> pc = XposedHelpers.findClass(
                "com.android.billingclient.api.Purchase", cl);
            Object purchase = null;
            for (Constructor<?> k : pc.getDeclaredConstructors()) {
                if (k.getParameterCount() == 2) {
                    k.setAccessible(true);
                    purchase = k.newInstance(json(sku), sig());
                    break;
                }
            }
            if (purchase == null) { Log.w(TAG, "no ctor"); return; }
            OWNED.put(sku, purchase);
            List<Object> one = new ArrayList<>();
            one.add(purchase);
            XposedHelpers.callMethod(listener, "onPurchasesUpdated", okResult(), one);
            Log.i(TAG, "faked " + sku);
        } catch (Throwable t) { Log.w(TAG, "fire: " + t); }
    }

    static String json(String sku) {
        return "{\"orderId\":\"GPA.3390-0000-0000-00001\",\"packageName\":\"" + PKG +
            "\",\"productId\":\"" + sku + "\",\"purchaseTime\":" + System.currentTimeMillis() +
            ",\"purchaseState\":0,\"purchaseToken\":\"" +
            UUID.randomUUID().toString().replace("-", "") +
            "\",\"quantity\":1,\"acknowledged\":true,\"autoRenewing\":false}";
    }

    static String sig() { return "MIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEA"; }
}
