---
name: gboard-layout-injection
description: Inject custom Gboard keyboard layouts (e.g. 14/18-key Chinese pinyin) via Zafiro app_patch (LSPosed) on this device. Covers enabling Zafiro's LSPosed scope for Gboard, hook points in Gboard 18.6 (SoftKeyView/SoftKeyDef/ActionDef/Keyboard), and the working view-tree merge technique.
---

# Gboard layout injection (Gboard 18.6, LSPosed + app_patch)

## Enabling app_patch → Gboard

Gboard must be in Zafiro's LSPosed scope AND the module enabled for user 0:

```sh
sqlite3 /data/adb/lspd/config/modules_config.db \
 "INSERT OR IGNORE INTO scope(module_pkg_name,app_pkg_name,user_id) VALUES('com.niki914.zafiro','com.google.android.inputmethod.latin',0);
  UPDATE modules_state SET enabled=1 WHERE module_pkg_name='com.niki914.zafiro' AND user_id=0;"
```

These DB edits take effect live (verified via `lspctl status` / module BOOT event); no reboot or reinstall needed.
After `am force-stop com.google.android.inputmethod.latin`, always re-run
`ime set com.google.android.inputmethod.latin/com.android.inputmethod.latin.LatinIME` — MIUI otherwise switches the default IME to com.xiaomi.type.

⚠️ `setprop` HANGS on this device (even as root) — never use it for module config. Read config from a file in the target's own data dir instead
(e.g. `/data/user/0/com.google.android.inputmethod.latin/files/kb_mode`, chown to uid 10591, mode 644; a file without MLS categories is still readable by the app).

## Gboard 18.6 internals (readable class names, obfuscated fields/methods)

- Keyboard impl classes keep names: `com.google.android.libraries.inputmethod.keyboard.impl.Keyboard` ← `PrimeKeyboard` ← etc.; `Keyboard.<init>(Context, srt, KeyboardDef, ImeDef, tjh)` is called for Chinese pinyin via `LatinPrimeKeyboard`.
- `com.google.android.libraries.inputmethod.metadata.{KeyboardDef,KeyboardViewDef,KeyMappingDef,SoftKeyDef,ActionDef}` keep names but fields are short letters.
- Real (non-XML) layouts are built in code; the on-screen keyboard is an XML view tree of `SoftKeyView` (FrameLayout) inside `SoftKeyboardView` → `ScaledKeyboardViewInner`.
- Each `SoftKeyView`:
  - `e` = `SoftKeyDef` (current def)
  - `SoftKeyDef.h` = List<ActionDef> (PRESS / LONG_PRESS / SLIDE_DOWN …)
  - `ActionDef.e` = action enum (`Lthd;`), `.f` = keyDatas List<tib> (tib: intention DECODE/COMMIT, keyCode, data), `.p` = popupLabels List<String>, `.q` = label res ids
  - `SoftKeyDef.c/e` = `SoftKeyDef$Compose` (style/enums); `.f/.g` label res ids; `.i` label String list; `.j/.l` int arrays
  - Key letter = `SoftKeyView.getContentDescription()` ("q"…"m"); labels are TextViews inside (may be nested in a LinearLayout for 'a' — search recursively, pick largest textSize as primary).
- Keyboard rows = the LinearLayout parent of letter keys (q row / a row / z row); all rows live under a parent LinearLayout (id 0x7f0b03ee) in `SoftKeyboardView`.
- Rows: children are SoftKeyView with `LinearLayout.LayoutParams(0, MATCH_PARENT, weight)` (letters weight 100, function keys 150, hidden Space 300).
- Chinese pinyin row3 = [分词(150), z..m(100), 删除(150)] (no Shift).

## Working technique (verified with 18-key layout on Gboard 18.6.10)

Hook `com.google.android.libraries.inputmethod.widgets.SoftKeyView.onMeasure(int,int)` before (HookAction), schedule main-thread Runnable ~700 ms after first measure:
1. `view.getRootView()` → recursive collect SoftKeyViews; map single-letter contentDescription → view (needs all 26).
2. Merge pairs: for leader key, take follower's PRESS ActionDef and copy its `.f/.p/.q` into leader's LONG_PRESS ActionDef via reflection `Field.setAccessible(true); Field.set(...)` (works on these Kotlin objects). Then set leader TextViews: primary text = group e.g. "QW", secondary = second letter, visible; leader.setContentDescription(group).
3. Rebuild rows: `row.removeAllViews()`, re-add leader views (reusing original views) with `new LinearLayout.LayoutParams(0, MATCH_PARENT, 100f)`; row3 re-add special keys with their original weight.
4. `root.requestLayout(); root.invalidate();`

Result: tap = first letter (DECODE intention, pinyin works, candidates appear), long-press = popup label = second letter and inserts it. Works with `enable_number_row=true` (digit row untouched).

Mode file trick: read `/data/user/0/com.google.android.inputmethod.latin/files/kb_mode` in `DynamicHook.onLoad` (18 = 18-key, 14 = 14-key).
Mode 18 groups: r1 qw er ty u i o p / r2 as df gh j k l / r3 z x cv bn m
Mode 14 groups: r1 qw er ty ui op / r2 as df gh jk l / r3 zx cv bn m

## Gotchas

- SoftKeyDef objects may be reused/rebound on state changes; for a simple static layout, mutate the mapping objects in place (as above) — labels survive normal typing; shift/state changes not yet tested.
- `Keyboard.<init>` hook fires (good for dumping KeyboardDef), but the on-screen tree is the practical injection point.
- Gboard process is single-process `com.google.android.inputmethod.latin`.
- Screen tests: main screen needed (virtual display vd-19 does NOT show IME — virtual displays have no IME policy). If the device locks, unlock needs the user's credential; MIUI 防误触模式 overlay (AntiMistakeTouchView, pkg com.miui.home) blocks touch injection when proximity is "near" — volume+ keyevent dismisses it, but screen lock still requires the user.


## 布局选项接入（Gboard 设置 → 语言 → 简体中文 的布局卡片）

设置页核心类：`lnm`（extends `ju`，布局卡片列表控制器，持有 `KeyboardLayoutListPreference`）、`lnm.A(List all, List selected)` 构建卡片数据、`lnm.z(lkz, sma, ImeDef, int)` 绑定预览、`lnm.p(ks holder, int pos)` 绑定卡片视图/标签；`sma` 是布局描述符（fields: a=ImeDef, b=vma, c=variant 字符串如 qwerty/9key/handwriting/..., d=Z, f=slz, g=wvz），构造 `sma(ImeDef, vma, String variant, boolean, wvz, slz)`；`lnm` field `f` = 卡片列表（按 position 取 sma），field `e` = 选中集合。

注入方案（已实测）：
1. hookAllMethods `lnm#A` before：若列表里已有 variant "qwerty" 的 sma，用反射构造克隆 sma（variant 用新字符串 "kb18"/"kb14"，其它字段复制模板）追加到 arg0（布局卡片总表）。**不要**把这两个加进 arg1（选中集），否则会同时显示为已勾选。
2. hookAllMethods `lnm#y` / `lnm#z` before：把 args 里属于 kb18/kb14 的 sma 临时替换成模板 qwerty sma，让预览/条件走标准拼音逻辑（注：预览仍可能一直转圈，属已知 cosmetic 限制）。
3. hookAllMethods `lnm#p` after：`self.f` 的第 `pos` 个元素即当前卡片 sma（用 field `c` 取 variant）；若是 kb14/kb18：
   - 把卡片内文字 "拼音" 的 TextView 改成 "14 键"/"18 键"（sma 未知 variant 的 label 会 fallback 成 "拼音"）；
   - `holder` 的 field `a` 是卡片根 View；用 `setOnClickListener` 覆盖（Gboard 给未知 variant 没设监听，oldL=null）；
   - `setSelected(bool)` 就是卡片勾选✓的视觉状态（state_selected），可自行维护互斥高亮；
   - 点击逻辑：写 kb_mode 文件 → `applyModeLive(mode)` 重排已跟踪的键盘视图 → Toast 提示。
   - 对 variant "qwerty" 的卡片也覆盖点击为 mode 26（标准 26 键，关闭注入）。

## 多键盘视图与实时切换

同一窗口/root 下 Gboard 可能存在多个键盘视图（设置页/预览/IME 各一份），状态必须按 `SoftKeyboardView`（rowQ 向上找到的类名以 SoftKeyboardView 结尾的 View）做 key，不能用 root DecorView 做唯一键，否则后一次 transform 会覆盖前一次的跟踪，导致点击卡片后可见键盘不变。
`KbState` 需保存：kbView/root、三行 row、分词/删除功能键引用、26 个字母 key 的 WeakReference、以及每个合并 leader 的 LONG_PRESS ActionDef 原字段（f/p/q）+ 原键帽文本/副标签可见性/contentDescription（用于还原到 26 键或切换 14↔18）。`applyModeLive(mode)` 遍历所有 KbState，先恢复备份再按模式 merge + rebuildRow。

模式值：14 / 18 / 26（26=关闭注入，标准拼音）。文件 `/data/user/0/com.google.android.inputmethod.latin/files/kb_mode`。

验证过的完整流程：布局页点击「18 键/14 键/拼音」卡片 → kb_mode 改变 + APPLIED live 日志 + 同一 Gboard 进程内键盘立即重排（无需重启）。


## 合并键歧义解码（选词匹配合并键）

Gboard 拼音 HMM 解码入口：`ksf#I(tib[] keyDatas, float[] scores) -> boolean`（default 包类 `ksf`）。QWERTY 拼音每次按键都会用多个备选 tib（空间/模糊纠错）+ 分数调用它。因此把合并键变成"歧义输入"只需 hook `ksf#I` before：
- 找 scores 最大值对应的 tib，取字段 `e`（data，如 "q"）；
- 按当前 kb_mode 的合并表查 follower（14: q→w,e→r,t→y,u→i,o→p,a→s,d→f,g→h,j→k,z→x,c→v,b→n；18: 省略 ui/op/jk/zx）；
- 取 follower 的真实 tib（在 layout 变换前从 follower 键盘的 PRESS ActionDef `f`（keyDatas）列表第 0 项缓存到静态 map `LETTER_TIB`）；
- **必须用 `java.lang.reflect.Array.newInstance(tib数组组件类型, n+1)` 构造新的 `tib[]`**（直接给 Object[] 会因类型不符触发异常导致解码失败、无候选）；分数用主字母同分；同时替换 args[0]/args[1]。
- 仅在 kb_mode=14/18 生效（26 不注入），long-press 直发 follower 字母（follower 不在合并表 key 里）天然不歧义。

已验证：18键点 QW+u → 候选「去 无 無 区 物 五」混合 qu/wu；14键点 DF+UI → 「第 地 读 低 度 副」混合 di/du/fu；点候选正常上屏。默认 26 模式与布局预览不受影响（`checkAndApply` 会跳过祖先含 CardView 的预览键盘；mode 26 不变换、不注入）。


## 14/18 键显示与符号经验（重要）

- **不要 removeAllViews 重建行**：Gboard 符号页会复用同一批 SoftKeyView；删掉被合并的键会导致切到符号页显示异常。正确做法：保留全部子 View，用 `setVisibility(GONE)` 隐藏被合并的 follower；原始顺序/权重自然给出正确布局。
- **行权重**：Gboard 原布局 row2 的 a / l 权重是 150（其余 100），直接隐藏 follower 会让行2宽窄不一。进入 14/18 时把所有可见 leader 的 `LinearLayout.LayoutParams.weight` 强制 100；KbState 里保存每个字母的原始权重，切回 26 时还原。
- **嵌套包装容器**：部分键（如 a、l）的标签 TextView 不直接在 SoftKeyView 下，而是 `SoftKeyView > LinearLayout > FrameLayout(标签容器, 宽度 158/x=79) > TextViews`；不处理会把字母挤到一侧/裁掉。需要找到 main 的直接父容器，若 != SoftKeyView 则把该容器的 LinearLayout.LayoutParams 改成 MATCH_PARENT 并监听容器尺寸变化重排。
- **14 键原位字母**：合并键里两个字母分别放在原 26 键左右两半中心：以标签父容器宽度 w/2 为单个标签宽度，main `leftMargin = -padL`、sub `leftMargin = w/2 - padL`，gravity `LEFT|TOP`，TextView gravity CENTER；paddingTop=18 把大写字母下移，给右上角符号腾出空间（否则符号与字母顶部重叠）。单键 l / m 在 14 键里：main 文本改大写 `L`/`M`，lp MATCH_PARENT + gravity CENTER 全宽居中（并同样修包装容器）。
- **字重一致**：leader(main, AutoCenterScaleTextView) 与 follower(sub, MaterialTextView) 字体对象不同，需把 main 的 typeface/style/scaleX/letterSpacing/includeFontPadding/shadow 全套复制给 sub。右上角符号提示要用原始副标签的 typeface/color（变换前在 saveBackup 里存 SUB_STYLE），不要用主标签字体，否则符号显得过粗。
- **符号提示位置**：14 键用隐藏的第三个 TextView（extraLabel）显示 `leader符号 + " " + follower符号`，字号约 27px，gravity TOP|END，lp WRAP_CONTENT+TOP|END margin 0；18 键 main 是组合 `QW`，直接用 sub 显示两符号，并把 main paddingTop=14。

## 合并键长按/下滑输入两个符号

- 每个原键原本的 LONG_PRESS keyDatas 第一项就是符号 tib（如 q→%、w→\、x→"），在 captureLetterTibs 时同时缓存 `LETTER_SYMBOL_TIB` 与字符串 `LETTER_SYMBOL`。
- ActionDef 字段 `f`（keyDatas）和 `p`（popupLabels）的声明类型是 **`Lzty;`（默认包类 zty，Guava ImmutableList 包装）**，不是 java.util.List！用 `fset(ad,"f",new ArrayList(...))` 会抛 IllegalArgumentException 被吞掉（表面像改了其实没生效）。必须通过目标 App 的 ClassLoader 反射 `Class.forName("zty", false, lLong.getClass().getClassLoader())`，调用其静态工厂（如 `o(Collection)`/`n(Iterable)`/`h(Object[])`）构造。
- 方案：LONG_PRESS keyDatas = [follower 的 DECODE tib（另一个字母）, leader符号, follower符号]，popupLabels 对应 [follower字母, sym1, sym2]（长按默认输入组合键的另一个字母，弹窗里同时保留两个符号）；SLIDE_DOWN keyDatas = [follower符号]（下滑输入第二个符号，如 QW 下滑→\\）。两个 ActionDef 的原 f/p/q 都要存进 KbState backup，切回 18/26 时恢复。
- L/M 单键在 14 键里除了大写、全宽居中，还要把 main 标签 paddingTop=18，否则比合并键字母高 8~9px（字形高度相同 57px，只是垂直位置偏高）。
- 验证：14 键长按 QW 输入 `%`，下滑 QW 输入 `\`；右上角显示 `% \`。符号页显示正常（返回键、1234、符号布局均完整）。


## HMM 空间模型分数坑（点 m 输出 n）

- `ksf#I(tib[] tibs, float[] scores)` 的 **tibs[0] 才是实际按下的键**，后面是 Gboard 空间模型的邻近键备选（如点 m 时 tibs=[m:-3.09, n:-3.03, j:-13...]）。
- 自定义 14/18 键布局的屏幕几何与 Gboard 内部 26 键坐标不一致，空间模型给邻键的分数会反超实际按键（点 M 时 n 的分数更高 → 解码成 n，候选全是 n/ni/nei…）。
- 修复：在 ksf.I hook 里只取 `tibs[0]` 作为主键，**丢弃全部空间邻居**，重新构造 `tib[]`/`float[]`（只含实际按键；若主键是合并键 leader 再追加 follower tib，两者同分 maxScore+0.05）。这样单击 M 稳定得到 m 候选，同时合并键歧义（QW+UI → 去/无/無/其/区）仍正常。


## 性能监控与优化（2026-12 实测）

- 监控开关：存在 `/data/user/0/com.google.android.inputmethod.latin/files/kb_perf` 时，模块每 3s 通过 api.log 输出 `PERF dt_ms=.. om_calls=.. om_us=.. sched=.. chk_calls=.. chk_us=.. chk_nodes=.. ksf_calls=.. ksf_us=.. ksf_allocs=.. mode_calls=.. mode_reads=..`（累计值）。测完删除该文件并重启 Gboard 即可关闭（perfOn=false 时计数/计时分支几乎为 0 开销）。
- 20 次连续按键实测（14 键）：
  - `ksf#I` 每次按键耗时：314µs → **67µs**（约 4.7 倍）；主因是去掉热路径 `api.log` 跨进程事件 + readMode 文件缓存 + Field 反射缓存。
  - `readMode()` 文件读取：51 次 → **8 次**（1s 缓存，writeMode 时立即更新缓存）。
  - `checkAndApply`：首次变换后靠 `DONE_KB`（WeakHashMap<root, doneKey>，doneKey = mode + (isChinese?100:0)）直接返回，不再每次全窗口 collect；累计 chk_nodes 911 → **65**，首次后单次检查 ~1.93ms → ~0.1ms。
  - 首次键盘打开的变换耗时（含 14 键标签/符号/备份重建）：约 **14ms**（一次性）；zty 工厂缓存把 ~23ms 降到 ~14ms。
- 已做优化点：
  1) `readMode` 1s 缓存 + `writeMode` 立即回写缓存；
  2) `fget/fset` 使用 `ConcurrentHashMap<Class#name, Field>` 缓存（ART getDeclaredField/setAccessible 很贵）；
  3) `checkAndApply` 增加预览键盘快速跳过 + `DONE_KB` 根视图缓存，命中后不 collect 不遍历；
  4) `applyStateTo` 首次（st.applied=false）跳过无意义 restoreBackup（刚 saveBackup 完）；
  5) `makeZtyList` 缓存 zty Class/静态工厂 Method（原每次 mergeKey 都 Class.forName+getDeclaredMethods，首次变换十几 ms 都耗在这里）；
  6) 删除 ksf.I 热路径里的 `api.log("HMM pair ...")` 事件上报（原每次合并键按键都走跨进程 provider）；
  7) 保留 onMeasure hook 很轻（~0.6-0.8µs/次，仅 schedule 判断）；键盘出现约 700 次 measure 总计 <0.5ms（perf 计时开启时）。


## MD3 扩展设置菜单

- 入口注入：hook `com.google.android.apps.inputmethod.latin.preference.SettingsActivity#onAttachedToWindow` after → 在 `android.R.id.content`（id=16908290）右下加 MD3 药丸按钮「扩展设置」；点击弹出底部 Sheet 风格 `Dialog`（顶部 28dp 圆角 #F3EDF7，底部贴底）。
- 菜单内容（纯 framework View 自绘 MD3 样式，不依赖 androidx/material 编译期类）：
  - 键盘布局：26/18/14 三张卡片单选（选中 #EADDFF + 主色描边 + ✓），点击写 `kb_mode`、`selectCard`、`applyModeLive`。
  - 开关：显示双符号提示（`cfgShowSymbols`）、合并键歧义候选（`cfgAmbiguous`）、性能监控日志（`setPerfEnabled` 动态创建/删除 `kb_perf` + 启停计时器）。
- 配置文件：`/data/user/0/com.google.android.inputmethod.latin/files/kb_config`（`show_symbols=1/0`、`ambiguous=1/0`），onLoad 读取。`cfgShowSymbols=false` 时 14 键第三 TextView / 18 键副标签符号提示隐藏；`cfgAmbiguous=false` 时 ksf.I 仍丢弃空间邻居但不再追加合并键第二字母。
- 编译注意：模块编译环境没有 `android.R`，`android.R.id.content` 用常量 16908290、`android.R.attr.state_checked` 用 16842912。
