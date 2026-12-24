# Gboard KB Layout Injection

通过 **独立 LSPosed 模块（Xposed API）** 为 Gboard 中文拼音注入 **14 / 18 键合并布局** 的实验项目。

- **v1.1.0 起完全脱离 Zafiro 依赖**：直接作为独立 LSPosed 模块 APK 安装使用
- 不重打包 Gboard APK，不修改 Gboard 默认 26 键布局数据
- 原生 26 键布局与设置里的预览键盘保持不变
- 布局切换、符号提示、歧义候选、性能监控可在 Gboard 设置内的 **MD3 扩展设置** 菜单中配置

## 功能

- **14 / 18 键布局**
  - 18 键：`qw er ty u i o p` / `as df gh j k l` / `z x cv bn m`
  - 14 键：`qw er ty ui op` / `as df gh jk l` / `zx cv bn m`（`L` / `M` 为全宽大写单键）
  - 合并键字母按原 26 键左右半宽中心显示，保留原字重、字高与符号样式
- **Gboard 设置集成**
  - 设置 → 语言 → 简体中文 → 布局选项：注入「18 键」「14 键」卡片
  - Gboard 设置主界面右下角：MD3 药丸按钮「扩展设置」→ 底部 Sheet 设置菜单（26/18/14 布局单选、双符号提示、合并键歧义候选、性能监控日志）
- **合并键选词**
  - Hook `ksf#I(tib[], float[])`：只保留实际按键 `tibs[0]`（丢弃空间模型邻居，修复自定义布局下点 M 出 N），再追加合并键第二字母的同分候选
  - 支持开关关闭歧义候选
- **符号与长按**
  - 合并键右上角显示两个原键符号（可关闭），长按默认输入另一个字母并保留双符号弹窗，下滑输入第二个符号
- **实时切换与备份**
  - 以 `SoftKeyboardView` 为 key 备份/还原键位状态，支持 26 ↔ 18 ↔ 14 实时重排

## 安装（独立 LSPosed 模块）

1. 下载 Release 中的 `gboard-kb-layout-v1.1.0.apk` 并安装（包名 `com.experiment.gboardkb`）。
2. 在 LSPosed 管理器（或 KernelSU 内 LSPosed 的模块配置）中启用模块，并勾选作用域：
   - `com.google.android.inputmethod.latin`（Gboard）
3. 重启 Gboard（或重启设备），打开 Gboard 设置 → 右下角「扩展设置」即可切换布局。
4. 旧版 Zafiro `app_patch` 动态 Hook 套件若仍在启用，请关闭，避免重复注入。

无需安装/运行 Zafiro 即可使用本模块。

## 配置

运行时配置文件位于 Gboard 私有目录 `/data/user/0/com.google.android.inputmethod.latin/files/`：

| 文件 | 说明 |
| --- | --- |
| `kb_mode` | `14` / `18` / `26`（26 表示关闭自定义注入） |
| `kb_config` | `show_symbols=1/0` 右上角双符号提示；`ambiguous=1/0` 合并键歧义候选 |
| `kb_perf` | 文件存在时启用性能监控，每 3 秒输出 `PERF ...` |

## 仓库结构

```text
.
├── README.md
├── standalone/                         # 独立 LSPosed 模块（v1.1.0）
│   ├── AndroidManifest.xml
│   ├── assets/xposed_init
│   ├── res/values/arrays.xml
│   ├── xposed-stubs/                   # 编译期 Xposed API 桩（不打进 APK）
│   └── src/com/experiment/gboardkb/     # 独立模块源码（XposedBridge / XC_MethodHook）
├── src/com/experiment/gboardkb/MainHook.java  # 旧版 Zafiro 动态 Hook 源码（历史保留）
├── hook.json                           # 旧版 app_patch 元数据
└── docs/gboard-layout-injection.md     # Gboard 18.6 逆向与实现笔记
```

## 从源码构建（Android 设备上）

`standalone/` 使用 Java + d8 + aapt2 + apksigner 构建；Xposed API 桩只用于 javac 编译，不打进 dex：

```bash
# 1) 编译 Xposed 桩（仅编译期使用）
javac -source 8 -target 8 -cp android-stubs.jar -d build/stub-classes $(find standalone/xposed-stubs -name '*.java')
# 2) 编译模块
javac -source 8 -target 8 -cp android-stubs.jar:build/stub-classes -d build/classes $(find standalone/src -name '*.java')
# 3) dex
d8 --release --min-api 26 --lib android-stubs.jar --output build/dex $(find build/classes -name '*.class')
# 4) 资源与清单
aapt2 compile --dir standalone/res -o build/res.zip
aapt2 link -o build/base.apk -I framework-res.apk --manifest standalone/AndroidManifest.xml -A standalone/assets build/res.zip
# 5) 合并 classes.dex 并签名（v2/v3）
apksigner sign --ks key.jks --out gboard-kb-layout-v1.1.0.apk unsigned.apk
```

## 兼容性

- 适配版本：Gboard **18.6.10**（`com.google.android.inputmethod.latin`）
- 仅作用于中文拼音布局（locale 含 `zh-CN`）
- LSPosed API 102 测试通过（使用 legacy Xposed API：`IXposedHookLoadPackage` / `XposedBridge` / `XC_MethodHook`）
- Gboard 内部类名/方法名有混淆，升级 Gboard 后可能需要重新定位 Hook 点

## 开发说明

主要 Hook 点（Gboard 18.6）：

- `Keyboard.<init>(Context, srt, KeyboardDef, ImeDef, tjh)`：捕获中文键盘 locale
- `SoftKeyView.onMeasure(int, int)`：收集 26 个字母键并重建合并行
- `ksf#I(tib[], float[])`：HMM 输入层追加合并键的第二字母 tib
- `lnm#A / lnm#y / lnm#z / lnm#p`：布局选项卡片克隆、预览替换、点击绑定
- `SettingsActivity#onAttachedToWindow`：注入 MD3 扩展设置入口

详细逆向记录见 [docs/gboard-layout-injection.md](docs/gboard-layout-injection.md)。

## 说明

本项目是实验性模块，仅供学习与个人使用。
