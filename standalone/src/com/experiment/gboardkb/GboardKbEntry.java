package com.experiment.gboardkb;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class GboardKbEntry implements IXposedHookLoadPackage {
    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        android.util.Log.i("GboardKB", "entry handleLoadPackage " + (lpparam == null ? "null" : lpparam.packageName + "/" + lpparam.processName));
        if (lpparam == null) return;
        if (!"com.google.android.inputmethod.latin".equals(lpparam.packageName)) return;
        try {
            XposedBridge.log("[GboardKB] module loaded pkg=" + lpparam.packageName
                + " proc=" + lpparam.processName);
            new MainHook().onLoad(new DynamicHookApi(lpparam.classLoader));
        } catch (Throwable t) {
            android.util.Log.e("GboardKB", "init failed", t);
            XposedBridge.log("[GboardKB] init failed: " + t);
            XposedBridge.log(t);
        }
    }
}
