package com.experiment.gboardkb;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/**
 * Standalone LSPosed API shim: provides the same small hook facade used by MainHook,
 * implemented directly on XposedBridge / XC_MethodHook (no Zafiro runtime dependency).
 */
public final class DynamicHookApi {
    private final ClassLoader targetClassLoader;

    public DynamicHookApi(ClassLoader classLoader) {
        this.targetClassLoader = classLoader == null ? DynamicHookApi.class.getClassLoader() : classLoader;
    }

    public ClassLoader classLoader() {
        return targetClassLoader;
    }

    public void log(String message) {
        try { XposedBridge.log("[GboardKB] " + message); } catch (Throwable ignored) { }
        try { android.util.Log.i("GboardKB", message); } catch (Throwable ignored) { }
    }

    private Class<?> loadTargetClass(String name) throws ClassNotFoundException {
        Class<?> prim = primitive(name);
        if (prim != null) return prim;
        return Class.forName(name, false, targetClassLoader);
    }

    private static Class<?> primitive(String name) {
        if ("int".equals(name)) return int.class;
        if ("boolean".equals(name)) return boolean.class;
        if ("long".equals(name)) return long.class;
        if ("short".equals(name)) return short.class;
        if ("byte".equals(name)) return byte.class;
        if ("char".equals(name)) return char.class;
        if ("float".equals(name)) return float.class;
        if ("double".equals(name)) return double.class;
        if ("void".equals(name)) return void.class;
        return null;
    }

    private Class<?> resolveType(Object type) throws ClassNotFoundException {
        if (type instanceof Class) return (Class<?>) type;
        String s = String.valueOf(type);
        Class<?> prim = primitive(s);
        if (prim != null) return prim;
        if (s.endsWith("[]")) {
            Class<?> comp = resolveType(s.substring(0, s.length() - 2));
            return Array.newInstance(comp, 0).getClass();
        }
        if (s.startsWith("[")) {
            return Class.forName(s, false, targetClassLoader);
        }
        return loadTargetClass(s);
    }

    private Class<?>[] resolveTypes(Object[] paramTypes) throws ClassNotFoundException {
        if (paramTypes == null) return new Class<?>[0];
        Class<?>[] out = new Class<?>[paramTypes.length];
        for (int i = 0; i < paramTypes.length; i++) out[i] = resolveType(paramTypes[i]);
        return out;
    }

    private XC_MethodHook wrap(final HookCallback callback) {
        return new XC_MethodHook() {
            @Override public void beforeHookedMethod(MethodHookParam param) throws Throwable {
                try {
                    if (callback != null) callback.before(new HookContext(param.thisObject, param.args));
                } catch (Throwable t) {
                    log("before callback err: " + t);
                }
            }

            @Override public void afterHookedMethod(MethodHookParam param) throws Throwable {
                try {
                    if (callback != null) callback.after(new HookContext(param.thisObject, param.args));
                } catch (Throwable t) {
                    log("after callback err: " + t);
                }
            }
        };
    }

    public Runnable hookAllConstructors(String className, final HookCallback callback) {
        try {
            Class<?> clazz = loadTargetClass(className);
            for (Constructor<?> ctor : clazz.getDeclaredConstructors()) {
                hookMember(ctor, callback);
            }
            return null;
        } catch (Throwable t) {
            log("hookAllConstructors err " + className + ": " + t);
            return null;
        }
    }

    public Runnable hookAllMethods(String className, String methodName, final HookCallback callback) {
        try {
            Class<?> clazz = loadTargetClass(className);
            int found = 0;
            for (Class<?> cur = clazz; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
                Method[] methods;
                try { methods = cur.getDeclaredMethods(); } catch (Throwable t) { continue; }
                for (Method m : methods) {
                    if (!m.getName().equals(methodName)) continue;
                    if (Modifier.isAbstract(m.getModifiers())) continue;
                    hookMember(m, callback);
                    found++;
                }
            }
            if (found == 0) log("hookAllMethods: no " + className + "#" + methodName);
            return null;
        } catch (Throwable t) {
            log("hookAllMethods err " + className + "#" + methodName + ": " + t);
            return null;
        }
    }

    public Runnable hookMethod(String className, String methodName, Object[] paramTypes, HookCallback callback) {
        try {
            Class<?> clazz = loadTargetClass(className);
            Method m = clazz.getDeclaredMethod(methodName, resolveTypes(paramTypes));
            hookMember(m, callback);
            return null;
        } catch (Throwable t) {
            log("hookMethod err " + className + "#" + methodName + ": " + t);
            return null;
        }
    }

    public Runnable hookConstructor(String className, Object[] paramTypes, HookCallback callback) {
        try {
            Class<?> clazz = loadTargetClass(className);
            Constructor<?> ctor = clazz.getDeclaredConstructor(resolveTypes(paramTypes));
            hookMember(ctor, callback);
            log("hooked ctor " + ctor);
            return null;
        } catch (Throwable t) {
            log("hookConstructor err " + className + ": " + t);
            return null;
        }
    }

    public Runnable hookBefore(String className, String methodName, Object[] paramTypes, final HookAction action) {
        try {
            Class<?> clazz = loadTargetClass(className);
            Method m = clazz.getDeclaredMethod(methodName, resolveTypes(paramTypes));
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override public void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    try { action.run(new HookContext(param.thisObject, param.args)); }
                    catch (Throwable t) { log("before action err: " + t); }
                }
            });
            log("hooked before " + m);
            return null;
        } catch (Throwable t) {
            log("hookBefore err " + className + "#" + methodName + ": " + t);
            return null;
        }
    }

    public Runnable hookAfter(String className, String methodName, Object[] paramTypes, final HookAction action) {
        try {
            Class<?> clazz = loadTargetClass(className);
            Method m = clazz.getDeclaredMethod(methodName, resolveTypes(paramTypes));
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override public void afterHookedMethod(MethodHookParam param) throws Throwable {
                    try { action.run(new HookContext(param.thisObject, param.args)); }
                    catch (Throwable t) { log("after action err: " + t); }
                }
            });
            return null;
        } catch (Throwable t) {
            log("hookAfter err " + className + "#" + methodName + ": " + t);
            return null;
        }
    }

    private void hookMember(Member member, HookCallback callback) {
        try {
            XposedBridge.hookMethod(member, wrap(callback));
        } catch (Throwable t) {
            log("hookMember err " + member + ": " + t);
        }
    }
}
