package com.experiment.gboardkb;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.CompoundButton;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import com.niki914.xposed.api.dynamic.DynamicHook;
import com.niki914.xposed.api.dynamic.DynamicHookApi;
import com.niki914.xposed.api.dynamic.HookAction;
import com.niki914.xposed.api.dynamic.HookCallback;
import com.niki914.xposed.api.dynamic.HookContext;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Gboard 自定义中文键盘布局注入 (14/18 键) + 布局选项接入。
 *
 * 模式文件: /data/user/0/com.google.android.inputmethod.latin/files/kb_mode
 *   18 = 18 键布局, 14 = 14 键布局, 26 = 标准 26 键拼音(关闭注入)
 * 布局选项: Gboard 设置 → 语言 → 简体中文 的布局卡片中注入「18 键」「14 键」；
 *   点击卡片即切换模式并实时重排当前键盘；「拼音」卡片恢复标准 26 键。
 */
public class MainHook implements DynamicHook {
    private static final String MODE_FILE =
        "/data/user/0/com.google.android.inputmethod.latin/files/kb_mode";
    private static final String PERF_FILE =
        "/data/user/0/com.google.android.inputmethod.latin/files/kb_perf";
    private static final String CONFIG_FILE =
        "/data/user/0/com.google.android.inputmethod.latin/files/kb_config";

    static volatile boolean cfgShowSymbols = true;
    static volatile boolean cfgAmbiguous = true;

    static void loadConfig() {
        try {
            java.io.File f = new java.io.File(CONFIG_FILE);
            if (!f.canRead()) return;
            java.io.BufferedReader br = new java.io.BufferedReader(new java.io.FileReader(f));
            String line;
            while ((line = br.readLine()) != null) {
                line = line.trim();
                if (line.startsWith("show_symbols=")) cfgShowSymbols = !line.endsWith("0");
                else if (line.startsWith("ambiguous=")) cfgAmbiguous = !line.endsWith("0");
            }
            br.close();
        } catch (Throwable t) { }
    }

    static void saveConfig() {
        try {
            java.io.FileOutputStream out = new java.io.FileOutputStream(CONFIG_FILE);
            String s = "show_symbols=" + (cfgShowSymbols ? "1" : "0")
                + "\nambiguous=" + (cfgAmbiguous ? "1" : "0") + "\n";
            out.write(s.getBytes());
            out.close();
        } catch (Throwable t) { }
    }

    static volatile boolean perfOn = false;
    static long perfOnMeasureCalls, perfOnMeasureNanos, perfSchedulePosts;
    static long perfCheckCalls, perfCheckNanos, perfCheckNodes;
    static long perfKsfCalls, perfKsfNanos, perfKsfAllocs;
    static long perfReadModeFileReads, perfReadModeCalls;
    static long perfLastLogMs = 0;

    static volatile boolean perfMonitorStarted = false;

    static void setPerfEnabled(boolean on, final DynamicHookApi api) {
        perfOn = on;
        try {
            java.io.File f = new java.io.File(PERF_FILE);
            if (on) {
                if (!f.exists()) f.createNewFile();
            } else if (f.exists()) {
                f.delete();
            }
        } catch (Throwable t) { }
        if (on && !perfMonitorStarted && api != null) startPerfTimer(api);
    }

    static void startPerfMonitor(final DynamicHookApi api) {
        try {
            if (new java.io.File(PERF_FILE).exists()) setPerfEnabled(true, api);
        } catch (Throwable t) { }
    }

    static void startPerfTimer(final DynamicHookApi api) {
        if (perfMonitorStarted) return;
        perfMonitorStarted = true;
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override public void run() {
                try {
                    if (!perfOn) { perfMonitorStarted = false; return; }
                    long now = System.currentTimeMillis();
                    api.log("PERF dt_ms=" + (perfLastLogMs == 0 ? 0 : (now - perfLastLogMs))
                        + " om_calls=" + perfOnMeasureCalls + " om_us=" + (perfOnMeasureNanos / 1000)
                        + " sched=" + perfSchedulePosts
                        + " chk_calls=" + perfCheckCalls + " chk_us=" + (perfCheckNanos / 1000) + " chk_nodes=" + perfCheckNodes
                        + " ksf_calls=" + perfKsfCalls + " ksf_us=" + (perfKsfNanos / 1000) + " ksf_allocs=" + perfKsfAllocs
                        + " mode_calls=" + perfReadModeCalls + " mode_reads=" + perfReadModeFileReads);
                    perfLastLogMs = now;
                    new Handler(Looper.getMainLooper()).postDelayed(this, 3000L);
                } catch (Throwable t) { perfMonitorStarted = false; }
            }
        }, 3000L);
    }

    static volatile String lastLocale = "";
    static volatile String lastKeyboardClass = "";
    static boolean pending = false;

    // ---------- 基础工具 ----------

    static volatile int cachedMode = -1;
    static volatile long modeCheckedNs = 0;

    static int readMode() {
        if (perfOn) perfReadModeCalls++;
        long now = System.nanoTime();
        int cached = cachedMode;
        if (cached != -1 && (now - modeCheckedNs) < 1_000_000_000L) return cached;
        try {
            java.io.File f = new java.io.File(MODE_FILE);
            if (f.canRead()) {
                if (perfOn) perfReadModeFileReads++;
                java.io.FileInputStream in = new java.io.FileInputStream(f);
                byte[] buf = new byte[16];
                int n = in.read(buf);
                in.close();
                if (n > 0) {
                    int m = Integer.parseInt(new String(buf, 0, n).trim());
                    if (m == 14 || m == 18 || m == 26) {
                        cachedMode = m;
                        modeCheckedNs = now;
                        return m;
                    }
                }
            }
        } catch (Throwable t) { }
        cachedMode = 18;
        modeCheckedNs = now;
        return 18;
    }

    static void writeMode(int mode) {
        try {
            java.io.FileOutputStream out = new java.io.FileOutputStream(MODE_FILE);
            out.write(String.valueOf(mode).getBytes());
            out.close();
        } catch (Throwable t) { }
        cachedMode = mode;
        modeCheckedNs = System.nanoTime();
    }

    static final java.util.concurrent.ConcurrentHashMap<String, Field> FIELD_CACHE =
        new java.util.concurrent.ConcurrentHashMap<String, Field>();

    static Field findField(Class<?> c, String name) {
        if (c == null) return null;
        String key = c.getName() + "#" + name;
        Field f = FIELD_CACHE.get(key);
        if (f != null) return f;
        Class<?> cc = c;
        while (cc != null) {
            try {
                f = cc.getDeclaredField(name);
                f.setAccessible(true);
                FIELD_CACHE.put(key, f);
                return f;
            } catch (NoSuchFieldException e) { cc = cc.getSuperclass(); }
            catch (Throwable t) { return null; }
        }
        return null;
    }

    static Object fget(Object o, String name) {
        if (o == null) return null;
        try {
            Field f = findField(o.getClass(), name);
            return f == null ? null : f.get(o);
        } catch (Throwable t) { return null; }
    }

    static boolean fset(Object o, String name, Object value) {
        if (o == null) return false;
        try {
            Field f = findField(o.getClass(), name);
            if (f == null) return false;
            f.set(o, value);
            return true;
        } catch (Throwable t) { return false; }
    }

    static String clip(String s, int n) {
        if (s == null) return "null";
        return s.length() <= n ? s : s.substring(0, n);
    }

    static String cd(View v) {
        CharSequence c = v.getContentDescription();
        return c == null ? "" : c.toString();
    }

    static void collect(View v, List<View> out, int depth) {
        if (v == null || depth > 30) return;
        if (v.getClass().getName().endsWith(".SoftKeyView")) out.add(v);
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) collect(g.getChildAt(i), out, depth + 1);
        }
    }

    static void collectTextViews(View v, List<TextView> out, int depth) {
        if (v == null || depth > 4) return;
        if (v instanceof TextView) out.add((TextView) v);
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) collectTextViews(g.getChildAt(i), out, depth + 1);
        }
    }

    /** 主标签 = 字号最大的非空 TextView，副标签 = 次大 */
    static TextView[] labels(View key) {
        List<TextView> all = new ArrayList<TextView>();
        collectTextViews(key, all, 0);
        TextView main = null, second = null;
        for (TextView t : all) {
            boolean hasText = t.getText() != null && t.getText().length() > 0;
            if (!hasText) continue;
            if (main == null || t.getTextSize() > main.getTextSize()) {
                second = main;
                main = t;
            } else if (second == null || t.getTextSize() > second.getTextSize()) {
                second = t;
            }
        }
        return new TextView[] { main, second };
    }

    /** 除主/副标签外的第三个 TextView（用于 14 键右上角双符号提示） */
    static TextView extraLabel(View key) {
        try {
            TextView[] tt = labels(key);
            List<TextView> all = new ArrayList<TextView>();
            collectTextViews(key, all, 0);
            for (TextView t : all) {
                if (t != tt[0] && t != tt[1]) return t;
            }
        } catch (Throwable t) { }
        return null;
    }

    static Object findActionDef(Object def, String actionName) {
        Object h = fget(def, "h");
        if (!(h instanceof List)) return null;
        List<?> l = (List<?>) h;
        for (int i = 0; i < l.size(); i++) {
            Object ad = l.get(i);
            String s = String.valueOf(fget(ad, "e"));
            if (s != null && s.contains(actionName)) return ad;
        }
        return null;
    }

    // ---------- 键盘布局状态与实时重排 ----------

    static class KbState {
        java.lang.ref.WeakReference<View> root, kbView, rowQ, rowA, rowZ, fenci, back;
        float fenciW = 150f, backW = 150f;
        Map<String, java.lang.ref.WeakReference<View>> letters =
            new HashMap<String, java.lang.ref.WeakReference<View>>();
        Map<String, Object[]> backup = new HashMap<String, Object[]>();
        Map<String, Float> letterWeights = new HashMap<String, Float>();
        boolean applied = false;
    }

    static final List<KbState> STATES = new ArrayList<KbState>();

    static final java.util.WeakHashMap<View, Object[]> SUB_STYLE = new java.util.WeakHashMap<View, Object[]>();

    static void saveBackup(KbState st, String letter, View leader) {
        try {
            Object ldef = fget(leader, "e");
            Object lLong = findActionDef(ldef, "LONG_PRESS");
            Object lSlide = findActionDef(ldef, "SLIDE_DOWN");
            TextView[] tt = labels(leader);
            TextView m = tt[0], s = tt[1];
            if (s != null) {
                SUB_STYLE.put(leader, new Object[] {
                    s.getTypeface(), Float.valueOf(s.getTextSize()), Integer.valueOf(s.getCurrentTextColor()),
                    Float.valueOf(s.getLetterSpacing()), Float.valueOf(s.getTextScaleX()),
                    Boolean.valueOf(s.getIncludeFontPadding()), Integer.valueOf(s.getShadowColor()),
                    Float.valueOf(s.getShadowRadius()), Float.valueOf(s.getShadowDx()), Float.valueOf(s.getShadowDy())
                });
            }
            st.backup.put(letter, new Object[] {
                lLong, fget(lLong, "f"), fget(lLong, "p"), fget(lLong, "q"),
                m == null ? null : String.valueOf(m.getText()),
                s == null ? null : String.valueOf(s.getText()),
                s == null ? 0 : s.getVisibility(),
                leader.getContentDescription(),
                m == null ? null : m.getGravity(),
                m == null ? 0 : m.getPaddingLeft(),
                m == null ? 0 : m.getPaddingTop(),
                m == null ? 0 : m.getPaddingRight(),
                m == null ? 0 : m.getPaddingBottom(),
                s == null ? null : s.getGravity(),
                s == null ? 0 : s.getPaddingLeft(),
                s == null ? 0 : s.getPaddingTop(),
                s == null ? 0 : s.getPaddingRight(),
                s == null ? 0 : s.getPaddingBottom(),
                s == null ? null : Float.valueOf(s.getTextSize()),
                s == null ? null : Integer.valueOf(s.getCurrentTextColor()),
                s == null ? null : s.getLayoutParams(),
                m == null ? null : m.getLayoutParams(),
                s == null ? null : s.getTypeface(),
                s == null ? null : Float.valueOf(s.getTextScaleX()),
                s == null ? null : Float.valueOf(s.getLetterSpacing()),
                s == null ? null : Boolean.valueOf(s.getIncludeFontPadding()),
                s == null ? null : Integer.valueOf(s.getShadowColor()),
                s == null ? null : Float.valueOf(s.getShadowRadius()),
                s == null ? null : Float.valueOf(s.getShadowDx()),
                s == null ? null : Float.valueOf(s.getShadowDy()),
                extraLabel(leader),
                null, 0, null, null, null, null, 0, 0, 0, 0,
                lSlide, fget(lSlide, "f"), fget(lSlide, "p"), fget(lSlide, "q")
            });
            Object[] bk = st.backup.get(letter);
            if (bk != null && bk[30] instanceof TextView) {
                TextView ex = (TextView) bk[30];
                bk[31] = ex.getText() == null ? "" : String.valueOf(ex.getText());
                bk[32] = ex.getVisibility();
                bk[33] = Float.valueOf(ex.getTextSize());
                bk[34] = Integer.valueOf(ex.getCurrentTextColor());
                bk[35] = Integer.valueOf(ex.getGravity());
                bk[36] = ex.getLayoutParams();
                bk[37] = ex.getPaddingLeft();
                bk[38] = ex.getPaddingTop();
                bk[39] = ex.getPaddingRight();
                bk[40] = ex.getPaddingBottom();
            }
        } catch (Throwable t) { }
    }

    static void restoreBackup(KbState st, String letter, View leader) {
        try {
            if (leader == null) return;
            STYLE14.remove(leader);
            LAY14W.remove(leader);
            CONT14.remove(leader);
            Object[] b = st.backup.get(letter);
            if (b == null) return;
            fset(b[0], "f", b[1]);
            fset(b[0], "p", b[2]);
            fset(b[0], "q", b[3]);
            TextView[] tt = labels(leader);
            if (tt[0] != null) {
                if (b[4] != null) tt[0].setText((String) b[4]);
                if (b[8] != null) tt[0].setGravity((Integer) b[8]);
                if (b[9] != null) {
                    tt[0].setPadding((Integer) b[9], (Integer) b[10], (Integer) b[11], (Integer) b[12]);
                }
                if (b[21] != null) tt[0].setLayoutParams((ViewGroup.LayoutParams) b[21]);
            }
            if (tt[1] != null) {
                if (b[5] != null) tt[1].setText((String) b[5]);
                tt[1].setVisibility((Integer) b[6]);
                if (b[13] != null) tt[1].setGravity((Integer) b[13]);
                if (b[14] != null) {
                    tt[1].setPadding((Integer) b[14], (Integer) b[15], (Integer) b[16], (Integer) b[17]);
                }
                if (b[18] != null) {
                    tt[1].setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, (Float) b[18]);
                }
                if (b[19] != null) tt[1].setTextColor((Integer) b[19]);
                if (b[20] != null) tt[1].setLayoutParams((ViewGroup.LayoutParams) b[20]);
                if (b[22] != null) tt[1].setTypeface((android.graphics.Typeface) b[22]);
                if (b[23] != null) tt[1].setTextScaleX((Float) b[23]);
                if (b[24] != null) tt[1].setLetterSpacing((Float) b[24]);
                if (b[25] != null) tt[1].setIncludeFontPadding((Boolean) b[25]);
                if (b[26] != null) {
                    tt[1].setShadowLayer(b[27] == null ? 0f : (Float) b[27],
                        b[28] == null ? 0f : (Float) b[28], b[29] == null ? 0f : (Float) b[29], (Integer) b[26]);
                }
            }
            if (b[7] != null) leader.setContentDescription((CharSequence) b[7]);
            if (b.length > 41 && b[41] != null) {
                fset(b[41], "f", b[42]);
                fset(b[41], "p", b[43]);
                fset(b[41], "q", b[44]);
            }
            if (b.length > 30 && b[30] instanceof TextView) {
                TextView ex = (TextView) b[30];
                if (b[31] != null) ex.setText((String) b[31]);
                if (b[32] != null) ex.setVisibility((Integer) b[32]);
                if (b[33] != null) {
                    ex.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, (Float) b[33]);
                }
                if (b[34] != null) ex.setTextColor((Integer) b[34]);
                if (b[35] != null) ex.setGravity((Integer) b[35]);
                if (b[36] != null) ex.setLayoutParams((ViewGroup.LayoutParams) b[36]);
                if (b[37] != null) {
                    ex.setPadding((Integer) b[37], (Integer) b[38], (Integer) b[39], (Integer) b[40]);
                }
                ex.invalidate();
            }
            leader.invalidate();
        } catch (Throwable t) { }
    }

    static volatile Class<?> ZTY_CLASS = null;
    static volatile java.lang.reflect.Method ZTY_FACTORY = null;
    static volatile boolean ZTY_COLLECTION_ARG = false;

    static Object makeZtyList(Object[] items, ClassLoader cl) {
        try {
            Class<?> c = ZTY_CLASS;
            java.lang.reflect.Method m = ZTY_FACTORY;
            if (c == null || m == null || c.getClassLoader() != cl) {
                c = Class.forName("zty", false, cl);
                m = null;
                boolean coll = false;
                for (String nm : new String[] { "o", "n", "h", "q", "j", "C" }) {
                    for (java.lang.reflect.Method mm : c.getDeclaredMethods()) {
                        if (!mm.getName().equals(nm)) continue;
                        if (!java.lang.reflect.Modifier.isStatic(mm.getModifiers())) continue;
                        Class<?>[] pt = mm.getParameterTypes();
                        if (pt.length != 1) continue;
                        if (pt[0].isAssignableFrom(ArrayList.class)) {
                            mm.setAccessible(true);
                            m = mm; coll = true; break;
                        } else if (pt[0] == Object[].class) {
                            mm.setAccessible(true);
                            m = mm; coll = false; break;
                        }
                    }
                    if (m != null) break;
                }
                if (m == null) return null;
                ZTY_CLASS = c; ZTY_FACTORY = m; ZTY_COLLECTION_ARG = coll;
            }
            Object arg = ZTY_COLLECTION_ARG ? new ArrayList<Object>(java.util.Arrays.asList(items)) : items;
            Object r = m.invoke(null, arg);
            return (r != null && c.isInstance(r)) ? r : null;
        } catch (Throwable t) { if (apiRef != null) apiRef.log("makeZty err " + t); }
        return null;
    }

    static void mergeKey(View leader, View follower, String group, int mode) {
        try {
            if (leader == null || follower == null) return;
            Object ldef = fget(leader, "e");
            Object fdef = fget(follower, "e");
            if (ldef == null || fdef == null) return;
            Object fPress = findActionDef(fdef, "PRESS");
            Object lLong = findActionDef(ldef, "LONG_PRESS");
            if (fPress == null || lLong == null) return;
            String l1 = group.substring(0, 1), l2 = group.substring(1, 2);
            Object s1 = LETTER_SYMBOL_TIB.get(l1), s2 = LETTER_SYMBOL_TIB.get(l2);
            String sym1 = LETTER_SYMBOL.get(l1), sym2 = LETTER_SYMBOL.get(l2);
            if (s1 != null && s2 != null) {
                // 长按候选：[组合键的另一个字母, 两个长按符号]（长按默认输入另一个字母）
                Object followerTib = LETTER_TIB.get(l2);
                Object kds = makeZtyList(followerTib != null
                    ? new Object[] { followerTib, s1, s2 }
                    : new Object[] { s1, s2 }, lLong.getClass().getClassLoader());
                Object pops = makeZtyList(followerTib != null
                    ? new Object[] { l2, sym1, sym2 }
                    : new Object[] { sym1, sym2 }, lLong.getClass().getClassLoader());
                if (kds != null && pops != null) {
                    fset(lLong, "f", kds);
                    fset(lLong, "p", pops);
                }
                // 下滑键（SLIDE_DOWN）输入第二个符号
                Object lSlide = findActionDef(ldef, "SLIDE_DOWN");
                if (lSlide != null) {
                    Object skds = makeZtyList(new Object[] { s2 }, lLong.getClass().getClassLoader());
                    Object spops = makeZtyList(new Object[] { sym2 }, lLong.getClass().getClassLoader());
                    if (skds != null && spops != null) {
                        fset(lSlide, "f", skds);
                        fset(lSlide, "p", spops);
                    }
                }
            } else {
                fset(lLong, "f", fget(fPress, "f"));
                fset(lLong, "p", fget(fPress, "p"));
                fset(lLong, "q", fget(fPress, "q"));
            }
            TextView[] tt = labels(leader);
            if (mode == 18) {
                if (tt[0] != null) {
                    tt[0].setText(group.toUpperCase());
                    tt[0].setPadding(0, 14, 0, 0);
                }
                if (tt[1] != null) {
                    if (cfgShowSymbols) {
                        tt[1].setText(symbolHint(group));
                        tt[1].setVisibility(View.VISIBLE);
                    } else {
                        tt[1].setVisibility(View.GONE);
                    }
                }
            } else {
                if (tt[0] != null) tt[0].setText(group.toUpperCase());
                if (tt[1] != null) {
                    tt[1].setText(group.substring(1, 2));
                    tt[1].setVisibility(View.VISIBLE);
                }
            }
            leader.setContentDescription(group);
            leader.invalidate();
        } catch (Throwable t) { }
    }

    static float lpWeight(View v, float def) {
        ViewGroup.LayoutParams p = v.getLayoutParams();
        if (p instanceof LinearLayout.LayoutParams) return ((LinearLayout.LayoutParams) p).weight;
        return def;
    }

    static LinearLayout.LayoutParams newLp(float weight) {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight);
    }

    static String[] concat(String[] a, String[] b, String[] c) {
        String[] r = new String[a.length + b.length + c.length];
        System.arraycopy(a, 0, r, 0, a.length);
        System.arraycopy(b, 0, r, a.length, b.length);
        System.arraycopy(c, 0, r, a.length + b.length, c.length);
        return r;
    }

    static void rebuildRow(ViewGroup row, View head, View tail, String[] groups, Map<String, View> letters) {
        float headW = 150f, tailW = 150f;
        if (head != null) headW = lpWeight(head, 150f);
        if (tail != null) tailW = lpWeight(tail, 150f);
        row.removeAllViews();
        if (head != null) {
            head.setLayoutParams(newLp(headW));
            row.addView(head);
        }
        for (String g : groups) {
            View v = letters.get(g.substring(0, 1));
            if (v == null) continue;
            v.setLayoutParams(newLp(100f));
            row.addView(v);
        }
        if (tail != null) {
            tail.setLayoutParams(newLp(tailW));
            row.addView(tail);
        }
    }

    static void groupsFor(int mode, String[][] out) {
        if (mode == 14) {
            out[0] = new String[] { "qw", "er", "ty", "ui", "op" };
            out[1] = new String[] { "as", "df", "gh", "jk", "l" };
            out[2] = new String[] { "zx", "cv", "bn", "m" };
        } else if (mode == 18) {
            out[0] = new String[] { "qw", "er", "ty", "u", "i", "o", "p" };
            out[1] = new String[] { "as", "df", "gh", "j", "k", "l" };
            out[2] = new String[] { "z", "x", "cv", "bn", "m" };
        } else {
            out[0] = new String[] { "q", "w", "e", "r", "t", "y", "u", "i", "o", "p" };
            out[1] = new String[] { "a", "s", "d", "f", "g", "h", "j", "k", "l" };
            out[2] = new String[] { "z", "x", "c", "v", "b", "n", "m" };
        }
    }

    static final java.util.WeakHashMap<View, String> STYLE14 = new java.util.WeakHashMap<View, String>();
    static final java.util.WeakHashMap<View, View.OnLayoutChangeListener> LAY14 = new java.util.WeakHashMap<View, View.OnLayoutChangeListener>();
    static final java.util.WeakHashMap<View, Integer> LAY14W = new java.util.WeakHashMap<View, Integer>();
    static final java.util.WeakHashMap<View, View> CONT14 = new java.util.WeakHashMap<View, View>();

    /** 14 键：把合并键的两个字母分别摆在原 26 键左右两个键的中心位置 */
    static void style14Merged(final View leader, String group) {
        try {
            TextView[] tt = labels(leader);
            if (tt[0] == null || tt[1] == null) return;
            TextView main = tt[0], sub = tt[1];
            main.setText(group.substring(0, 1).toUpperCase());
            main.setGravity(Gravity.CENTER);
            sub.setText(group.substring(1, 2).toUpperCase());
            sub.setVisibility(View.VISIBLE);
            sub.setTextColor(main.getCurrentTextColor());
            try {
                if (main.getTypeface() != null) {
                    sub.setTypeface(main.getTypeface(), main.getTypeface().getStyle());
                }
                sub.setTextScaleX(main.getTextScaleX());
                sub.setLetterSpacing(main.getLetterSpacing());
                sub.setIncludeFontPadding(main.getIncludeFontPadding());
                if (main.getShadowColor() != 0 && main.getShadowRadius() > 0f) {
                    sub.setShadowLayer(main.getShadowRadius(), main.getShadowDx(), main.getShadowDy(), main.getShadowColor());
                } else {
                    sub.setShadowLayer(0f, 0f, 0f, 0);
                }
            } catch (Throwable t) { }
            sub.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, main.getTextSize());
            sub.setGravity(Gravity.CENTER);
            // 第三个标签：右上角显示两个原键的长按符号（使用原生副标签的字形/字重/颜色）
            TextView sym = extraLabel(leader);
            if (sym != null && !cfgShowSymbols) {
                sym.setVisibility(View.GONE);
                sym.setText("");
            } else if (sym != null) {
                sym.setText(symbolHint(group));
                sym.setVisibility(View.VISIBLE);
                try {
                    Object[] osub = SUB_STYLE.get(leader);
                    if (osub != null) {
                        if (osub[0] != null) sym.setTypeface((android.graphics.Typeface) osub[0]);
                        sym.setTextColor(osub[2] == null ? main.getCurrentTextColor() : (Integer) osub[2]);
                        if (osub[3] != null) sym.setLetterSpacing((Float) osub[3]);
                        if (osub[4] != null) sym.setTextScaleX((Float) osub[4]);
                        if (osub[5] != null) sym.setIncludeFontPadding((Boolean) osub[5]);
                        if (osub[6] != null) {
                            sym.setShadowLayer(osub[7] == null ? 0f : (Float) osub[7],
                                osub[8] == null ? 0f : (Float) osub[8], osub[9] == null ? 0f : (Float) osub[9],
                                (Integer) osub[6]);
                        }
                    } else {
                        if (main.getTypeface() != null) sym.setTypeface(main.getTypeface());
                        sym.setTextColor(main.getCurrentTextColor());
                    }
                    float sts = 27f;
                    sym.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, sts);
                    sym.setGravity(Gravity.TOP | Gravity.END);
                    sym.setPadding(0, 0, 2, 0);
                    FrameLayout.LayoutParams xlp = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.TOP | Gravity.END);
                    xlp.topMargin = 0;
                    xlp.rightMargin = 0;
                    sym.setLayoutParams(xlp);
                } catch (Throwable t) { }
                sym.invalidate();
            }
            STYLE14.put(leader, group);
            if (!LAY14.containsKey(leader)) {
                View.OnLayoutChangeListener l = new View.OnLayoutChangeListener() {
                    @Override public void onLayoutChange(View v, int l0, int t0, int r0, int b0,
                                                         int l1, int t1, int r1, int b1) {
                        try {
                            if (readMode() != 14 || !STYLE14.containsKey(v)) return;
                            applyHalfPaddings(v);
                        } catch (Throwable t) { }
                    }
                };
                LAY14.put(leader, l);
                leader.addOnLayoutChangeListener(l);
            }
            LAY14W.remove(leader);
            CONT14.remove(leader);
            applyHalfPaddings(leader);
            leader.invalidate();
        } catch (Throwable t) { }
    }

    static volatile DynamicHookApi apiRef = null;
    static final java.util.WeakHashMap<View, Boolean> WRAPFIX = new java.util.WeakHashMap<View, Boolean>();
    static void ensureWrapper(final View leader, final View wrapper) {
        try {
            if (wrapper == leader) return;
            ViewGroup.LayoutParams lp = wrapper.getLayoutParams();
            boolean need = lp == null || lp.width != ViewGroup.LayoutParams.MATCH_PARENT
                || lp.height != ViewGroup.LayoutParams.MATCH_PARENT;
            if (!need && lp instanceof LinearLayout.LayoutParams) {
                need = ((LinearLayout.LayoutParams) lp).weight != 0f;
            }
            if (need) {
                if (wrapper.getParent() instanceof LinearLayout) {
                    wrapper.setLayoutParams(new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                } else {
                    wrapper.setLayoutParams(new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                }
            }
            if (!WRAPFIX.containsKey(wrapper)) {
                WRAPFIX.put(wrapper, Boolean.TRUE);
                wrapper.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                    @Override public void onLayoutChange(View v, int l0, int t0, int r0, int b0,
                                                         int l1, int t1, int r1, int b1) {
                        try {
                            if (readMode() != 14 || !STYLE14.containsKey(leader)) return;
                            applyHalfPaddings(leader);
                        } catch (Throwable t) { }
                    }
                });
            }
        } catch (Throwable t) { }
    }

    static void applyHalfPaddings(final View leader) {
        try {
            TextView[] tt = labels(leader);
            if (tt[0] == null || tt[1] == null) return;
            if (tt[1].getVisibility() != View.VISIBLE) return;
            View cont = (tt[0].getParent() instanceof View) ? (View) tt[0].getParent() : leader;
            if (cont != leader) ensureWrapper(leader, cont);
            int w = cont.getWidth();
            if (w <= 0) return;
            Integer lastW = LAY14W.get(leader);
            if (lastW != null && lastW == w && CONT14.get(leader) == cont) return;
            int padL = cont.getPaddingLeft();
            int half = w / 2;
            tt[0].setPadding(0, 18, 0, 0);
            tt[1].setPadding(0, 18, 0, 0);
            FrameLayout.LayoutParams mlp = new FrameLayout.LayoutParams(half, ViewGroup.LayoutParams.MATCH_PARENT);
            mlp.gravity = Gravity.LEFT | Gravity.TOP;
            mlp.leftMargin = -padL;
            FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(half, ViewGroup.LayoutParams.MATCH_PARENT);
            slp.gravity = Gravity.LEFT | Gravity.TOP;
            slp.leftMargin = half - padL;
            tt[0].setLayoutParams(mlp);
            tt[1].setLayoutParams(slp);
            LAY14W.put(leader, w);
            CONT14.put(leader, cont);
        } catch (Throwable t) { }
    }

    static boolean diag26done = false;

    static void diag26(DynamicHookApi api, Map<String, View> letters) {
        if (diag26done) return;
        diag26done = true;
        try {
            for (String k : new String[] { "q", "w", "e", "r", "t", "y", "u", "i", "o", "p",
                                          "a", "s", "d", "f", "g", "h", "j", "k", "l",
                                          "z", "x", "c", "v", "b", "n", "m" }) {
                View v = letters.get(k);
                if (v == null) continue;
                StringBuilder sb = new StringBuilder("D26 ").append(k);
                Object def = fget(v, "e");
                Object h = fget(def, "h");
                if (h instanceof List) {
                    int n = 0;
                    for (Object ad : (List<?>) h) {
                        if (n++ > 6) break;
                        sb.append(" [e=").append(fget(ad, "e"))
                          .append(" f=").append(fget(ad, "f"))
                          .append(" p=").append(fget(ad, "p"))
                          .append(" q=").append(fget(ad, "q"))
                          .append(" c=").append(fget(ad, "c"))
                          .append(" d=").append(fget(ad, "d"))
                          .append("]");
                    }
                }
                TextView[] tt = labels(v);
                sb.append(" T0='").append(tt[0] == null ? "" : tt[0].getText())
                  .append("' T1='").append(tt[1] == null ? "" : tt[1].getText())
                  .append("' vis1=").append(tt[1] == null ? -1 : tt[1].getVisibility());
                api.log(sb.toString());
            }
        } catch (Throwable t) { api.log("diag26 err " + t); }
    }

    static boolean dumpedKey = false;

    static String lpDesc(ViewGroup.LayoutParams lp) {
        if (lp == null) return "null";
        StringBuilder sb = new StringBuilder(lp.getClass().getSimpleName());
        sb.append("{w=").append(lp.width).append(",h=").append(lp.height);
        try {
            if (lp instanceof LinearLayout.LayoutParams) {
                LinearLayout.LayoutParams l = (LinearLayout.LayoutParams) lp;
                sb.append(",wt=").append(l.weight).append(",gr=").append(l.gravity);
            }
            if (lp instanceof android.view.ViewGroup.MarginLayoutParams) {
                android.view.ViewGroup.MarginLayoutParams m = (android.view.ViewGroup.MarginLayoutParams) lp;
                sb.append(",m=").append(m.leftMargin).append("/").append(m.topMargin)
                  .append("/").append(m.rightMargin).append("/").append(m.bottomMargin);
            }
        } catch (Throwable t) { }
        return sb.append("}").toString();
    }

    static void dumpTree(DynamicHookApi api, View v, int d, String ind) {
        try {
            if (d > 4) return;
            StringBuilder sb = new StringBuilder("DUMP ").append(ind).append(v.getClass().getName())
                .append(" vis=").append(v.getVisibility())
                .append(" xy=").append(v.getLeft()).append(",").append(v.getTop())
                .append(" wh=").append(v.getWidth()).append("x").append(v.getHeight())
                .append(" tr=").append(v.getTranslationX()).append(",").append(v.getTranslationY())
                .append(" pad=").append(v.getPaddingLeft()).append(",").append(v.getPaddingTop())
                .append(",").append(v.getPaddingRight()).append(",").append(v.getPaddingBottom())
                .append(" lp=").append(lpDesc(v.getLayoutParams()));
            if (v instanceof ViewGroup) sb.append(" kids=").append(((ViewGroup) v).getChildCount());
            if (v instanceof TextView) {
                TextView t = (TextView) v;
                sb.append(" TEXT='").append(t.getText()).append("' ts=").append(t.getTextSize())
                  .append(" gr=").append(t.getGravity())
                  .append(" pad=").append(t.getPaddingLeft()).append(",").append(t.getPaddingTop())
                  .append(",").append(t.getPaddingRight()).append(",").append(t.getPaddingBottom())
                  .append(" sc=").append(t.getScaleX()).append("/").append(t.getScaleY());
            }
            api.log(sb.toString());
            if (v instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) v;
                for (int i = 0; i < g.getChildCount() && i < 8; i++) {
                    dumpTree(api, g.getChildAt(i), d + 1, ind + "  ");
                }
            }
        } catch (Throwable t) { }
    }

    static void scheduleDump(final DynamicHookApi api, final View key) {
        if (dumpedKey) return;
        dumpedKey = true;
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override public void run() {
                try { dumpTree(api, key, 0, ""); } catch (Throwable t) { }
            }
        }, 500L);
    }

    static void applyStateTo(KbState st, int mode, DynamicHookApi api) {
        try {
            View root = st.root == null ? null : st.root.get();
            View rowQ = st.rowQ == null ? null : st.rowQ.get();
            View rowA = st.rowA == null ? null : st.rowA.get();
            View rowZ = st.rowZ == null ? null : st.rowZ.get();
            if (root == null || !(rowQ instanceof ViewGroup) || !(rowA instanceof ViewGroup) || !(rowZ instanceof ViewGroup)) return;
            View fenci = st.fenci == null ? null : st.fenci.get();
            View back = st.back == null ? null : st.back.get();
            Map<String, View> letters = new HashMap<String, View>();
            for (Map.Entry<String, java.lang.ref.WeakReference<View>> e : st.letters.entrySet()) {
                View v = e.getValue() == null ? null : e.getValue().get();
                if (v != null) letters.put(e.getKey(), v);
            }
            if (letters.size() < 26) return;
            if (st.applied) {
                for (String k : st.backup.keySet()) restoreBackup(st, k, letters.get(k));
            } else {
                st.applied = true;
            }
            String[][] g = new String[3][];
            groupsFor(mode, g);
            // 不再 removeAllViews：保留全部原始 SoftKeyView（符号页需要复用），只隐藏被合并掉的键
            for (View lv : letters.values()) {
                if (lv != null) lv.setVisibility(View.VISIBLE);
            }
            java.util.HashSet<String> visible = new java.util.HashSet<String>();
            for (String grp : concat(g[0], g[1], g[2])) {
                visible.add(grp.substring(0, 1));
            }
            if (mode == 14 || mode == 18) {
                for (Map.Entry<String, View> e : letters.entrySet()) {
                    View v = e.getValue();
                    if (v == null) continue;
                    if (visible.contains(e.getKey())) {
                        // 合并键统一权重 100（全宽），避免原布局边缘键权重 150 导致宽窄不一
                        ViewGroup.LayoutParams lp = v.getLayoutParams();
                        if (lp instanceof LinearLayout.LayoutParams) {
                            ((LinearLayout.LayoutParams) lp).weight = 100f;
                            v.setLayoutParams(lp);
                        }
                    } else {
                        v.setVisibility(View.GONE);
                    }
                }
            } else {
                // 26 键：还原每个键的原始权重（a/l 为 150）
                for (Map.Entry<String, View> e : letters.entrySet()) {
                    View v = e.getValue();
                    if (v == null) continue;
                    Float ow = st.letterWeights.get(e.getKey());
                    ViewGroup.LayoutParams lp = v.getLayoutParams();
                    if (ow != null && lp instanceof LinearLayout.LayoutParams) {
                        ((LinearLayout.LayoutParams) lp).weight = ow.floatValue();
                        v.setLayoutParams(lp);
                    }
                }
            }
            for (String grp : concat(g[0], g[1], g[2])) {
                if (grp.length() == 2) {
                    View leader = letters.get(grp.substring(0, 1));
                    mergeKey(leader, letters.get(grp.substring(1, 2)), grp, mode);
                    if (mode == 14) style14Merged(leader, grp);
                } else if (mode == 14) {
                    View v = letters.get(grp);
                    if (v != null) {
                        TextView[] tt = labels(v);
                        if (tt[0] != null) {
                            TextView m = tt[0];
                            m.setText(grp.toUpperCase());
                            View cont = (m.getParent() instanceof View) ? (View) m.getParent() : v;
                            if (cont != v) ensureWrapper(v, cont);
                            try {
                                m.setGravity(Gravity.CENTER);
                                m.setPadding(0, 18, 0, 0);
                                m.setLayoutParams(new FrameLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
                            } catch (Throwable t) { }
                            v.invalidate();
                        }
                    }
                }
            }
            root.requestLayout();
            root.invalidate();
        } catch (Throwable t) { api.log("applyStateTo err " + t); }
    }

    static void applyModeLive(int mode, DynamicHookApi api) {
        try {
            if (mode != 14 && mode != 18 && mode != 26) return;
            List<KbState> snap;
            synchronized (STATES) { snap = new ArrayList<KbState>(STATES); }
            int n = 0;
            for (KbState st : snap) {
                if (st.root == null || st.root.get() == null) continue;
                applyStateTo(st, mode, api);
                n++;
            }
            api.log("APPLIED live mode=" + mode + " keyboards=" + n);
        } catch (Throwable t) { api.log("applyModeLive err " + t); }
    }

    static final java.util.HashSet<Integer> seenRoots = new java.util.HashSet<Integer>();
    static int checkLogCount = 0;

    static void transform(View root, List<View> keys, Map<String, View> letters, DynamicHookApi api) {
        int mode = readMode();
        if (mode != 14 && mode != 18) return;
        View rowQ = (View) letters.get("q").getParent();
        View rowA = (View) letters.get("a").getParent();
        View rowZ = (View) letters.get("z").getParent();
        if (!(rowQ instanceof ViewGroup) || !(rowA instanceof ViewGroup) || !(rowZ instanceof ViewGroup)) return;

        // 第三行功能键：分词、删除
        View fenci = null, backspace = null;
        ViewGroup rz = (ViewGroup) rowZ;
        for (int i = 0; i < rz.getChildCount(); i++) {
            View c = rz.getChildAt(i);
            if (!(c.getClass().getName().endsWith(".SoftKeyView"))) continue;
            String d = cd(c);
            if (d.length() != 1) {
                if (fenci == null) fenci = c;
                else if (backspace == null) backspace = c;
            }
        }

        KbState st = new KbState();
        st.root = new java.lang.ref.WeakReference<View>(root);
        // 以 SoftKeyboardView 作为状态唯一键（同一窗口内可能有多个键盘视图）
        View kbv = rowQ;
        int kguard = 0;
        while (kbv != null && kguard++ < 40 && !kbv.getClass().getName().endsWith("SoftKeyboardView")) {
            kbv = (kbv.getParent() instanceof View) ? (View) kbv.getParent() : null;
        }
        st.kbView = kbv == null ? null : new java.lang.ref.WeakReference<View>(kbv);
        st.rowQ = new java.lang.ref.WeakReference<View>(rowQ);
        st.rowA = new java.lang.ref.WeakReference<View>(rowA);
        st.rowZ = new java.lang.ref.WeakReference<View>(rowZ);
        st.fenci = fenci == null ? null : new java.lang.ref.WeakReference<View>(fenci);
        st.back = backspace == null ? null : new java.lang.ref.WeakReference<View>(backspace);
        st.fenciW = fenci == null ? 150f : lpWeight(fenci, 150f);
        st.backW = backspace == null ? 150f : lpWeight(backspace, 150f);
        for (Map.Entry<String, View> e : letters.entrySet()) {
            st.letters.put(e.getKey(), new java.lang.ref.WeakReference<View>(e.getValue()));
            st.letterWeights.put(e.getKey(), Float.valueOf(lpWeight(e.getValue(), 100f)));
        }
        captureLetterTibs(letters);
        for (String ch : new String[] { "q", "e", "t", "u", "o", "a", "d", "g", "j", "z", "c", "b", "l", "m" }) {
            View lv = letters.get(ch);
            if (lv != null) saveBackup(st, ch, lv);
        }
        applyStateTo(st, mode, api);
        synchronized (STATES) {
            // 仅替换同一个键盘视图（SoftKeyboardView）的旧状态，同窗口多个键盘都保留
            Object kbKey = kbv != null ? kbv : root;
            for (int i = STATES.size() - 1; i >= 0; i--) {
                KbState old = STATES.get(i);
                View or = old.root == null ? null : old.root.get();
                if (or == null) { STATES.remove(i); continue; }
                View okb = old.kbView == null ? null : old.kbView.get();
                Object oldKey = okb != null ? okb : or;
                if (oldKey == kbKey) STATES.remove(i);
            }
            STATES.add(st);
        }
        api.log("APPLIED mode=" + mode + " keyboards=" + STATES.size());
    }

    // ---------- 中文键盘识别 ----------

    static boolean isChinese() {
        return lastLocale != null && (lastLocale.contains("\"language\"=\"zh-CN\"") || lastLocale.contains("language=zh-CN"));
    }

    static void schedule(final DynamicHookApi api, final View self) {
        if (pending) return;
        pending = true;
        if (perfOn) perfSchedulePosts++;
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override public void run() {
                pending = false;
                long t0 = perfOn ? System.nanoTime() : 0;
                try { checkAndApply(api, self); }
                finally {
                    if (perfOn) {
                        perfCheckCalls++;
                        perfCheckNanos += System.nanoTime() - t0;
                    }
                }
            }
        }, 350L);
    }

    static final java.util.WeakHashMap<View, Integer> DONE_KB = new java.util.WeakHashMap<View, Integer>();

    static void checkAndApply(DynamicHookApi api, View self) {
        try {
            if (self == null) return;
            // 向上扫描：布局设置页预览键盘跳过（保持默认 26 键预览渲染）
            View pcur = self;
            int pguard = 0;
            while (pcur != null && pguard++ < 40) {
                if (pcur.getClass().getName().contains("CardView")) return;
                pcur = (pcur.getParent() instanceof View) ? (View) pcur.getParent() : null;
            }
            View root = self.getRootView();
            if (root == null) return;
            int mode = readMode();
            int doneKey = mode + (isChinese() ? 100 : 0);
            Integer done = DONE_KB.get(root);
            if (done != null && done.intValue() == doneKey) return;
            // 首次变换需要扫描整个键盘窗口；之后 DONE_KB 直接命中跳过
            List<View> keys = new ArrayList<View>();
            collect(root, keys, 0);
            if (perfOn) perfCheckNodes += keys.size();
            boolean hasGroup = false;
            Map<String, View> letters = new HashMap<String, View>();
            for (View k : keys) {
                String c = cd(k);
                if (c.length() == 2) {
                    char a = c.charAt(0), b = c.charAt(1);
                    if (a >= 'a' && a <= 'z' && b >= 'a' && b <= 'z') hasGroup = true;
                }
                if (c.length() == 1) {
                    char ch = c.charAt(0);
                    if (ch >= 'a' && ch <= 'z') letters.put(c, k);
                }
            }
            if (!isChinese()) { DONE_KB.put(root, Integer.valueOf(doneKey)); return; }
            if (hasGroup) { DONE_KB.put(root, Integer.valueOf(doneKey)); return; }
            if (letters.size() < 26) {
                if (letters.size() >= 20) schedule(api, self);
                return;
            }
            if (mode == 26) { DONE_KB.put(root, Integer.valueOf(doneKey)); return; }
            transform(root, keys, letters, api);
            DONE_KB.put(root, Integer.valueOf(doneKey));
        } catch (Throwable t) { api.log("check err " + t); }
    }

    // ---------- 布局选项卡片注入 ----------

    static Object tplSma = null;
    static java.lang.ref.WeakReference<View> card26 = null;
    static java.lang.ref.WeakReference<View> card18 = null;
    static java.lang.ref.WeakReference<View> card14 = null;

    static void setSel(java.lang.ref.WeakReference<View> ref, boolean sel) {
        try {
            if (ref == null) return;
            View v = ref.get();
            if (v != null) v.setSelected(sel);
        } catch (Throwable t) { }
    }

    static void selectCard(int mode) {
        setSel(card26, mode == 26);
        setSel(card18, mode == 18);
        setSel(card14, mode == 14);
    }

    static void bindCardClick(final View card, final int mode, final DynamicHookApi api) {
        card.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v2) {
                try {
                    writeMode(mode);
                    selectCard(mode);
                    applyModeLive(mode, api);
                    android.widget.Toast.makeText(v2.getContext(),
                        mode == 26 ? "已切换为 26 键拼音" : ("已切换为 " + mode + " 键自定义布局"),
                        android.widget.Toast.LENGTH_SHORT).show();
                    api.log("clicked card mode=" + mode);
                } catch (Throwable t) { }
            }
        });
    }

    static Object makeSma(Object tpl, String variant, DynamicHookApi api) {
        try {
            Class<?> c = tpl.getClass();
            Object a = fget(tpl, "a"), b = fget(tpl, "b"), d = fget(tpl, "d"), f = fget(tpl, "f"), g = fget(tpl, "g");
            for (java.lang.reflect.Constructor<?> ctor : c.getDeclaredConstructors()) {
                Class<?>[] pt = ctor.getParameterTypes();
                if (pt.length != 6) continue;
                if (!pt[0].isInstance(a) || !pt[1].isInstance(b) || pt[2] != String.class) continue;
                if (pt[3] != boolean.class && pt[3] != Boolean.class) continue;
                Object p4, p5;
                if (pt[4].isInstance(g) && pt[5].isInstance(f)) { p4 = g; p5 = f; }
                else if (pt[4].isInstance(f) && pt[5].isInstance(g)) { p4 = f; p5 = g; }
                else continue;
                ctor.setAccessible(true);
                return ctor.newInstance(a, b, variant, d, p4, p5);
            }
        } catch (Throwable t) { api.log("makeSma err " + t); }
        return null;
    }

    static String listVariant(Object list, int pos) {
        try {
            if (list instanceof List) {
                List<?> l = (List<?>) list;
                if (pos >= 0 && pos < l.size()) {
                    Object e = l.get(pos);
                    if (e != null && e.getClass().getName().equals("sma")) return String.valueOf(fget(e, "c"));
                }
            }
        } catch (Throwable t) { }
        return null;
    }

    static void injectLayoutOptions(DynamicHookApi api, Object[] args) {
        try {
            if (args == null || args.length < 1 || !(args[0] instanceof List)) return;
            List<Object> l0 = (List<Object>) args[0];
            Object tpl = null;
            for (Object e : l0) {
                String v = e == null ? null : String.valueOf(fget(e, "c"));
                if ("kb18".equals(v)) return; // 已注入
                if ("qwerty".equals(v)) tpl = e;
            }
            if (tpl == null) return;
            tplSma = tpl;
            Object sma18 = makeSma(tpl, "kb18", api);
            Object sma14 = makeSma(tpl, "kb14", api);
            if (sma18 == null || sma14 == null) return;
            l0.add(sma18);
            l0.add(sma14);
            api.log("INJECTED layout options kb18/kb14");
        } catch (Throwable t) { api.log("injectLayoutOptions err " + t); }
    }

    static void installLayoutOptions(final DynamicHookApi api) {
        try {
            api.hookAllMethods("lnm", "A", new HookCallback() {
                @Override public void before(HookContext ctx) {
                    injectLayoutOptions(api, ctx.args());
                }
            });
            api.hookAllMethods("lnm", "y", new HookCallback() {
                @Override public void before(HookContext ctx) {
                    try {
                        Object[] a = ctx.args();
                        if (a.length > 0 && a[0] != null && tplSma != null) {
                            String sv = String.valueOf(fget(a[0], "c"));
                            if ("kb18".equals(sv) || "kb14".equals(sv)) {
                                ctx.args()[0] = tplSma; // 预览/条件计算使用模板 sma
                            }
                        }
                    } catch (Throwable t) { }
                }
            });
            api.hookAllMethods("lnm", "z", new HookCallback() {
                @Override public void before(HookContext ctx) {
                    try {
                        Object[] a = ctx.args();
                        if (a.length > 1 && a[1] != null && tplSma != null) {
                            String sv = String.valueOf(fget(a[1], "c"));
                            if ("kb18".equals(sv) || "kb14".equals(sv)) {
                                ctx.args()[1] = tplSma; // 预览使用模板 sma
                            }
                        }
                    } catch (Throwable t) { }
                }
            });
            api.hookAllMethods("lnm", "p", new HookCallback() {
                @Override public void after(HookContext ctx) {
                    try {
                        Object self = ctx.thisObject();
                        Object[] a = ctx.args();
                        int pos = (Integer) a[1];
                        String v = listVariant(fget(self, "f"), pos);
                        if (v == null) v = listVariant(fget(self, "e"), pos);
                        Object ks = a[0];
                        Object view = ks == null ? null : fget(ks, "a");
                        if (!(view instanceof View)) return;
                        final View card = (View) view;
                        if ("kb18".equals(v) || "kb14".equals(v)) {
                            final int targetMode = "kb18".equals(v) ? 18 : 14;
                            List<TextView> tvs = new ArrayList<TextView>();
                            collectTextViews(card, tvs, 0);
                            for (TextView tv : tvs) {
                                if ("拼音".equals(String.valueOf(tv.getText()))) {
                                    tv.setText(targetMode == 18 ? "18 键" : "14 键");
                                }
                            }
                            if (targetMode == 18) card18 = new java.lang.ref.WeakReference<View>(card);
                            else card14 = new java.lang.ref.WeakReference<View>(card);
                            card.setSelected(readMode() == targetMode);
                            bindCardClick(card, targetMode, api);
                        } else if ("qwerty".equals(v)) {
                            card26 = new java.lang.ref.WeakReference<View>(card);
                            card.setSelected(readMode() == 26);
                            bindCardClick(card, 26, api);
                        }
                    } catch (Throwable t) { }
                }
            });
            api.log("hooked layout options (lnm A/z/p)");
        } catch (Throwable t) { api.log("layout options hook err " + t); }
    }

    // ---------- 入口 ----------

    static final Map<String, Object> LETTER_TIB = new HashMap<String, Object>();
    static final Map<String, String> PAIRS14 = new HashMap<String, String>();
    static final Map<String, String> PAIRS18 = new HashMap<String, String>();
    static {
        String[][] p14 = new String[][] { {"q","w"},{"e","r"},{"t","y"},{"u","i"},{"o","p"},
            {"a","s"},{"d","f"},{"g","h"},{"j","k"},{"z","x"},{"c","v"},{"b","n"} };
        String[][] p18 = new String[][] { {"q","w"},{"e","r"},{"t","y"},
            {"a","s"},{"d","f"},{"g","h"},{"c","v"},{"b","n"} };
        for (String[] p : p14) PAIRS14.put(p[0], p[1]);
        for (String[] p : p18) PAIRS18.put(p[0], p[1]);
    }

    static void captureLetterTibs(Map<String, View> letters) {
        try {
            for (Map.Entry<String, View> e : letters.entrySet()) {
                Object def = fget(e.getValue(), "e");
                Object press = findActionDef(def, "PRESS");
                Object kd = fget(press, "f");
                if (kd instanceof List && ((List<?>) kd).size() > 0) {
                    Object tib = ((List<?>) kd).get(0);
                    if (tib != null) LETTER_TIB.put(e.getKey(), tib);
                }
                Object lLong = findActionDef(def, "LONG_PRESS");
                if (lLong != null) {
                    Object lkd = fget(lLong, "f");
                    if (lkd instanceof List && ((List<?>) lkd).size() > 0) {
                        Object stib = ((List<?>) lkd).get(0);
                        if (stib != null) {
                            LETTER_SYMBOL_TIB.put(e.getKey(), stib);
                            Object sym = fget(stib, "e");
                            if (sym != null) LETTER_SYMBOL.put(e.getKey(), String.valueOf(sym));
                        }
                    }
                }
            }
        } catch (Throwable t) { }
    }

    static final Map<String, Object> LETTER_SYMBOL_TIB = new HashMap<String, Object>();
    static final Map<String, String> LETTER_SYMBOL = new HashMap<String, String>();

    static String symbolHint(String group) {
        try {
            String a = LETTER_SYMBOL.get(group.substring(0, 1));
            if (group.length() < 2) return a == null ? "" : a;
            String b = LETTER_SYMBOL.get(group.substring(1, 2));
            if (a == null) return b == null ? "" : b;
            if (b == null) return a;
            return a + " " + b;
        } catch (Throwable t) { return ""; }
    }

    // ---------- HMM 输入诊断 ----------

    static int pairInjectLog = 0;

    static void installHmmDiag(final DynamicHookApi api) {
        try {
            api.hookAllMethods("ksf", "I", new HookCallback() {
                @Override public void before(HookContext ctx) {
                    long t0 = perfOn ? System.nanoTime() : 0;
                    if (perfOn) perfKsfCalls++;
                    try {
                        int mode = readMode();
                        if (mode != 14 && mode != 18) return;
                        Object[] a = ctx.args();
                        if (!(a[0] instanceof Object[]) || !(a[1] instanceof float[])) return;
                        Object[] tibs = (Object[]) a[0];
                        float[] scores = (float[]) a[1];
                        if (tibs.length == 0 || tibs.length != scores.length) return;
                        // tibs[0] 是实际按下的键（后续是空间模型邻居）；自定义布局几何改变后
                        // Gboard 的空间模型分数不可靠（例如点 m 时 n 分数更高），需要强制主键最高分
                        Object data = fget(tibs[0], "e");
                        if (!(data instanceof String) || ((String) data).length() != 1) return;
                        String letter = (String) data;
                        float maxScore = scores[0];
                        for (int i = 1; i < scores.length; i++) if (scores[i] > maxScore) maxScore = scores[i];
                        float primaryScore = maxScore + 0.05f;
                        String follower = (mode == 14 ? PAIRS14 : PAIRS18).get(letter);
                        Object ftib = follower == null ? null : LETTER_TIB.get(follower);
                        Class<?> comp = tibs.getClass().getComponentType();
                        if (comp == null) return;
                        boolean inject = cfgAmbiguous && ftib != null && comp.isInstance(ftib);
                        // 丢弃空间模型的邻居备选（自定义布局下其坐标/分数全部失准），只保留实际按键 +
                        // 合并键的另一个字母
                        int n = inject ? 2 : 1;
                        if (perfOn) perfKsfAllocs++;
                        Object nt = java.lang.reflect.Array.newInstance(comp, n);
                        java.lang.reflect.Array.set(nt, 0, tibs[0]);
                        float[] ns = new float[n];
                        ns[0] = primaryScore;
                        if (inject) {
                            java.lang.reflect.Array.set(nt, 1, ftib);
                            ns[1] = primaryScore;
                        }
                        ctx.args()[0] = nt;
                        ctx.args()[1] = ns;
                    } catch (Throwable t) { }
                    finally {
                        if (perfOn) perfKsfNanos += System.nanoTime() - t0;
                    }
                }
            });
            api.log("hooked HMM pair input (ksf I)");
        } catch (Throwable t) { api.log("hmm diag err " + t); }
    }

    // ---------- MD3 风格扩展设置菜单 ----------

    static final String SETTINGS_ENTRY_TAG = "gboard_kb_settings_entry";

    static int md3dp(Context c, int v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    static GradientDrawable md3Rounded(int color, int radiusDp, Context c) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(md3dp(c, radiusDp));
        return g;
    }

    static GradientDrawable md3CardBg(boolean selected, Context c) {
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(md3dp(c, 16));
        if (selected) {
            g.setColor(0xFFEADDFF);
            g.setStroke(md3dp(c, 1), 0xFF6750A4);
        } else {
            g.setColor(0xFFFFFFFF);
            g.setStroke(md3dp(c, 1), 0xFFCAC4D0);
        }
        return g;
    }

    static GradientDrawable md3Ring(Context c) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(0x00000000);
        g.setStroke(md3dp(c, 1), 0xFF79747E);
        return g;
    }

    static TextView md3Text(Context c, String s, float sp, int color, boolean medium) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (medium) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    static void addSection(Context c, LinearLayout body, String title) {
        TextView t = md3Text(c, title, 12f, 0xFF6750A4, true);
        try { t.setLetterSpacing(0.06f); } catch (Throwable e) { }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = md3dp(c, 14);
        lp.bottomMargin = md3dp(c, 8);
        body.addView(t, lp);
    }

    static Switch addMd3SwitchRow(Context act, LinearLayout body, String title, String desc,
                                  boolean checked, CompoundButton.OnCheckedChangeListener listener) {
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, md3dp(act, 8), 0, md3dp(act, 8));
        LinearLayout texts = new LinearLayout(act);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        texts.addView(md3Text(act, title, 16f, 0xFF1D1B20, false));
        if (desc != null && desc.length() > 0) {
            TextView d = md3Text(act, desc, 12f, 0xFF49454F, false);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            dlp.topMargin = md3dp(act, 2);
            texts.addView(d, dlp);
        }
        row.addView(texts);
        Switch sw = new Switch(act);
        sw.setShowText(false);
        int[][] states = new int[][] { { 16842912 }, {} }; // android.R.attr.state_checked
        try {
            sw.setThumbTintList(new ColorStateList(states, new int[] { 0xFFFFFFFF, 0xFF79747E }));
            sw.setTrackTintList(new ColorStateList(states, new int[] { 0xFF6750A4, 0xFFE7E0EC }));
        } catch (Throwable t) { }
        sw.setChecked(checked);
        if (listener != null) sw.setOnCheckedChangeListener(listener);
        LinearLayout.LayoutParams swlp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        swlp.leftMargin = md3dp(act, 12);
        row.addView(sw, swlp);
        body.addView(row, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return sw;
    }

    static void postInstallSettingsEntry(final Activity act, final DynamicHookApi api) {
        try {
            View content = act.findViewById(16908290); // android.R.id.content
            if (!(content instanceof FrameLayout)) {
                content = act.getWindow() == null ? null : act.getWindow().getDecorView();
            }
            if (!(content instanceof ViewGroup)) return;
            final ViewGroup cg = (ViewGroup) content;
            cg.post(new Runnable() {
                @Override public void run() {
                    try {
                        if (cg.findViewWithTag(SETTINGS_ENTRY_TAG) != null) return;
                        final Context c = act;
                        TextView fab = new TextView(c);
                        fab.setTag(SETTINGS_ENTRY_TAG);
                        fab.setText("扩展设置");
                        fab.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f);
                        fab.setTextColor(0xFF21005D);
                        fab.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                        fab.setGravity(Gravity.CENTER);
                        fab.setPadding(md3dp(c, 20), md3dp(c, 12), md3dp(c, 20), md3dp(c, 12));
                        fab.setBackground(md3Rounded(0xFFEADDFF, 16, c));
                        fab.setElevation(md3dp(c, 6));
                        fab.setOnClickListener(new View.OnClickListener() {
                            @Override public void onClick(View v) {
                                try { showSettingsMenu(act, api); } catch (Throwable t) { }
                            }
                        });
                        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                            Gravity.BOTTOM | Gravity.END);
                        lp.setMargins(0, 0, md3dp(c, 20), md3dp(c, 32));
                        cg.addView(fab, lp);
                    } catch (Throwable t) { }
                }
            });
        } catch (Throwable t) { }
    }

    static void showSettingsMenu(final Activity act, final DynamicHookApi api) {
        try {
            final Dialog dlg = new Dialog(act);
            dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);
            final LinearLayout sheet = new LinearLayout(act);
            sheet.setOrientation(LinearLayout.VERTICAL);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0xFFF3EDF7);
            float r = md3dp(act, 28);
            bg.setCornerRadii(new float[] { r, r, r, r, 0, 0, 0, 0 });
            sheet.setBackground(bg);

            View handle = new View(act);
            handle.setBackground(md3Rounded(0xFFCAC4D0, 2, act));
            LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(md3dp(act, 32), md3dp(act, 4));
            hlp.gravity = Gravity.CENTER_HORIZONTAL;
            hlp.topMargin = md3dp(act, 10);
            sheet.addView(handle, hlp);

            ScrollView sv = new ScrollView(act);
            sv.setFillViewport(true);
            LinearLayout body = new LinearLayout(act);
            body.setOrientation(LinearLayout.VERTICAL);
            body.setPadding(md3dp(act, 24), md3dp(act, 8), md3dp(act, 24), md3dp(act, 20));

            body.addView(md3Text(act, "Gboard 键盘扩展", 22f, 0xFF1D1B20, true));
            TextView sub = md3Text(act, "自定义布局、符号提示与候选行为", 13f, 0xFF49454F, false);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            slp.topMargin = md3dp(act, 2);
            slp.bottomMargin = md3dp(act, 6);
            body.addView(sub, slp);

            addSection(act, body, "键盘布局");
            final int[] modes = new int[] { 26, 18, 14 };
            final String[] titles = new String[] { "标准 26 键", "18 键合并", "14 键合并" };
            final String[] descs = new String[] {
                "原生拼音布局，关闭自定义变换",
                "保留字母顺序，部分按键双字母合并",
                "更紧凑的双字母键布局" };
            final View[] rowViews = new View[3];
            final TextView[] checkViews = new TextView[3];
            final Runnable[] refreshHolder = new Runnable[1];
            final Runnable refreshMode = new Runnable() {
                @Override public void run() {
                    int cur = readMode();
                    for (int i = 0; i < 3; i++) {
                        boolean sel = cur == modes[i];
                        if (rowViews[i] != null) rowViews[i].setBackground(md3CardBg(sel, act));
                        TextView ck = checkViews[i];
                        if (ck != null) {
                            if (sel) {
                                ck.setText("✓");
                                ck.setTextColor(0xFFFFFFFF);
                                ck.setBackground(md3Rounded(0xFF6750A4, 12, act));
                            } else {
                                ck.setText("");
                                ck.setBackground(md3Ring(act));
                            }
                        }
                    }
                }
            };
            refreshHolder[0] = refreshMode;
            for (int i = 0; i < 3; i++) {
                final int idx = i;
                final int mode = modes[i];
                LinearLayout row = new LinearLayout(act);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setClickable(true);
                row.setPadding(md3dp(act, 16), md3dp(act, 12), md3dp(act, 14), md3dp(act, 12));
                LinearLayout col = new LinearLayout(act);
                col.setOrientation(LinearLayout.VERTICAL);
                col.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                col.addView(md3Text(act, titles[i], 16f, 0xFF1D1B20, false));
                TextView ds = md3Text(act, descs[i], 12f, 0xFF49454F, false);
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                dlp.topMargin = md3dp(act, 2);
                col.addView(ds, dlp);
                row.addView(col);
                TextView ck = new TextView(act);
                ck.setGravity(Gravity.CENTER);
                ck.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f);
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(md3dp(act, 24), md3dp(act, 24));
                clp.leftMargin = md3dp(act, 12);
                row.addView(ck, clp);
                rowViews[i] = row;
                checkViews[i] = ck;
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rlp.bottomMargin = md3dp(act, 8);
                body.addView(row, rlp);
                row.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        try {
                            writeMode(mode);
                            selectCard(mode);
                            if (apiRef != null) applyModeLive(mode, apiRef);
                            refreshHolder[0].run();
                        } catch (Throwable t) { }
                    }
                });
            }
            refreshMode.run();

            addSection(act, body, "输入与显示");
            addMd3SwitchRow(act, body, "显示双符号提示",
                "合并键右上角显示两个原键符号（下滑输入第二个）", cfgShowSymbols,
                new CompoundButton.OnCheckedChangeListener() {
                    @Override public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                        cfgShowSymbols = isChecked;
                        saveConfig();
                        try { if (apiRef != null) applyModeLive(readMode(), apiRef); } catch (Throwable t) { }
                    }
                });
            addMd3SwitchRow(act, body, "合并键歧义候选",
                "点击合并键时两个字母同时参与候选解码", cfgAmbiguous,
                new CompoundButton.OnCheckedChangeListener() {
                    @Override public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                        cfgAmbiguous = isChecked;
                        saveConfig();
                    }
                });
            addMd3SwitchRow(act, body, "性能监控日志",
                "每 3 秒记录注入 hook 耗时统计（排障用）", perfOn,
                new CompoundButton.OnCheckedChangeListener() {
                    @Override public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                        setPerfEnabled(isChecked, apiRef);
                    }
                });

            TextView done = md3Text(act, "完成", 15f, 0xFFFFFFFF, true);
            done.setGravity(Gravity.CENTER);
            done.setPadding(md3dp(act, 24), md3dp(act, 12), md3dp(act, 24), md3dp(act, 12));
            done.setBackground(md3Rounded(0xFF6750A4, 24, act));
            done.setClickable(true);
            done.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    try { dlg.dismiss(); } catch (Throwable t) { }
                }
            });
            LinearLayout.LayoutParams donelp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            donelp.topMargin = md3dp(act, 16);
            body.addView(done, donelp);

            TextView about = md3Text(act, "动态注入模块 gboard_kb · 不影响 Gboard 默认布局数据", 11f, 0xFF79747E, false);
            about.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            alp.topMargin = md3dp(act, 10);
            body.addView(about, alp);

            sv.addView(body, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            int svHeight = Math.min(md3dp(act, 640),
                (int) (act.getResources().getDisplayMetrics().heightPixels * 0.78f));
            sheet.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, svHeight));

            dlg.setContentView(sheet);
            dlg.setCanceledOnTouchOutside(true);
            dlg.show();
            Window w = dlg.getWindow();
            if (w != null) {
                w.setBackgroundDrawable(new ColorDrawable(0x00000000));
                w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
                WindowManager.LayoutParams lp = w.getAttributes();
                lp.width = WindowManager.LayoutParams.MATCH_PARENT;
                lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
                lp.gravity = Gravity.BOTTOM;
                lp.dimAmount = 0.45f;
                w.setAttributes(lp);
            }
        } catch (Throwable t) { api.log("settings menu err " + t); }
    }

    @Override
    public void onLoad(final DynamicHookApi api) {
        apiRef = api;
        loadConfig();
        startPerfMonitor(api);
        api.log("onLoad layout v3 mode=" + readMode());
        installHmmDiag(api);
        // 1) 捕获当前中文键盘的 KeyboardDef 语言
        try {
            api.hookConstructor("com.google.android.libraries.inputmethod.keyboard.impl.Keyboard",
                new Object[] { "android.content.Context", "srt",
                    "com.google.android.libraries.inputmethod.metadata.KeyboardDef",
                    "com.google.android.libraries.inputmethod.metadata.ImeDef", "tjh" },
                new HookCallback() {
                    @Override public void after(HookContext ctx) {
                        try {
                            Object kd = ctx.args()[2];
                            String e = String.valueOf(fget(kd, "e"));
                            if (e != null && e.contains("PrimeKeyboard")) {
                                lastKeyboardClass = e;
                                lastLocale = String.valueOf(fget(kd, "t"));
                            }
                        } catch (Throwable t) { }
                    }
                });
        } catch (Throwable t) { api.log("kb ctor hook err " + t); }
        // 2) 键盘布局变换（每个新键盘视图自动应用，模式实时可切）
        try {
            api.hookBefore("com.google.android.libraries.inputmethod.widgets.SoftKeyView", "onMeasure",
                new Object[] { "int", "int" },
                new HookAction() { @Override public void run(final HookContext ctx) {
                    if (perfOn) {
                        long t0 = System.nanoTime();
                        perfOnMeasureCalls++;
                        try { schedule(api, (View) ctx.thisObject()); }
                        finally { perfOnMeasureNanos += System.nanoTime() - t0; }
                    } else {
                        schedule(api, (View) ctx.thisObject());
                    }
                }});
        } catch (Throwable t) { api.log("onMeasure hook err " + t); }
        // 3) Gboard 设置 → 语言 → 简体中文的布局选项卡片注入
        installLayoutOptions(api);
        // 4) Gboard 设置主界面注入 MD3「扩展设置」入口
        try {
            api.hookAllMethods("com.google.android.apps.inputmethod.latin.preference.SettingsActivity",
                "onAttachedToWindow", new HookCallback() {
                    @Override public void after(HookContext ctx) {
                        try {
                            Object o = ctx.thisObject();
                            if (o instanceof Activity) postInstallSettingsEntry((Activity) o, api);
                        } catch (Throwable t) { }
                    }
                });
        } catch (Throwable t) { api.log("settings entry hook err " + t); }
    }
}
