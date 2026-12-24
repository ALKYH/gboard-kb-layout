# Gboard KB Layout Injection

通过 **Zafiro app_patch 动态 Hook（LSPosed）** 为 Gboard 中文拼音注入 **14 / 18 键合并布局** 的实验模块。

- 不重打包 Gboard APK，不修改 Gboard 默认 26 键布局数据
- 原生 26 键布局与设置里的预览键盘保持不变
- 布局切换、符号提示、歧义候选、性能监控均可在 Gboard 设置内的 **MD3 扩展设置** 菜单中配置

## 功能

- **14 / 18 键布局**
  - 18 键：`qw er ty u i o p` / `as df gh j k l` / `z x cv bn m`
  - 14 键：`qw er ty ui op` / `as df gh jk l` / `zx cv bn m`（`L` / `M` 为全宽大写单键）
  - 合并键字母按原 26 键左右半宽中心显示，保留原字重、字高与符号样式
- **Gboard 设置集成**
  - 设置 → 语言 → 简体中文 → 布局选项：注入「18 键」「14 键」卡片
  - Gboard 设置主界面右下角：MD3 药丸按钮「扩展设置」→ 底部 Sheet 设置菜单（26/18/14 布局单选、双符号提示、合并键歧义候选、性能监控日志）
- **合并键选词**
  - Hook `ksf#I(tib[], float[])`：只保留实际按键 `tibs[0]`（丢弃空间模型邻居，修复自定义布局下点 M 出 N），再追加合并键第二字母的同分候选（歧义解码）
  - 支持开关关闭歧义候选
- **符号与长按**
  - 合并键右上角显示两个原键符号（可关闭），长按默认输入另一个字母并保留双符号弹窗，下滑输入第二个符号
- **实时切换与备份**
  - 以 `SoftKeyboardView` 为 key 备份/还原 LONG_PRESS / SLIDE_DOWN、键帽文字、副标签、padding、typeface、contentDescription、额外符号 TextView 等状态，支持 26 ↔ 18 ↔ 14 实时重排
- **性能**
  - 仅在需要时开启监控（`kb_perf` 文件）；热路径缓存 mode / Field / zty 工厂 / 完成列表，跳过重复 collect 与无效 restore

## 目录结构

```text
.
├── README.md
├── hook.json                                  # app_patch 套件元数据
├── src/com/experiment/gboardkb/MainHook.java  # 模块主实现
└── docs/gboard-layout-injection.md            # Gboard 18.6 逆向与实现笔记
```

## 安装 / 使用

1. 设备需要已安装 [Zafiro](https://github.com/niki914/zafiro)，并在 LSPosed 中启用其作用域：
   - 模块：`com.niki914.zafiro`
   - 作用域：`com.google.android.inputmethod.latin`（Gboard）
2. 获取 Release 中的 `gboard_kb-v1.0.0.zip`，解压到 Zafiro 私有目录：
   `/data/user/0/com.niki914.zafiro/files/dynamic_hooks/hooks/`
   使目录形如 `hooks/gboard_kb/{hook.json,src,build/classes.dex}`。
   （也可以在 Zafiro 的 app_patch 中直接构建源码生成 `build/classes.dex`。）
3. 在 Zafiro 中启用 `gboard_kb` 套件，重启 Gboard（或重新打开键盘）。
4. 打开 Gboard 设置 → 右下角「扩展设置」选择布局；或到 设置 → 语言 → 简体中文 → 布局选项点击注入的卡片。

## 配置

运行时配置文件位于 Gboard 私有目录 `/data/user/0/com.google.android.inputmethod.latin/files/`：

| 文件 | 说明 |
| --- | --- |
| `kb_mode` | `14` / `18` / `26`（26 表示关闭自定义注入） |
| `kb_config` | `show_symbols=1/0` 右上角双符号提示；`ambiguous=1/0` 合并键歧义候选 |
| `kb_perf` | 文件存在时启用性能监控，每 3 秒向 Zafiro 事件日志输出 `PERF ...` |

## 兼容性

- 适配版本：Gboard **18.6.10**（`com.google.android.inputmethod.latin`）
- 仅作用于中文拼音键盘（locale 含 `zh-CN`）
- Gboard 的内部类名/方法名有混淆，升级 Gboard 后可能需要重新定位 Hook 点
- 注入的布局卡片预览缩略图可能仍是占位/加载状态（Gboard 按未知 variant 查找 KeyboardDef）

## 开发说明

主要 Hook 点（Gboard 18.6）：

- `Keyboard.<init>(Context, srt, KeyboardDef, ImeDef, tjh)`：捕获键盘视图与布局
- `SoftKeyView.onMeasure(int, int)`：收集 26 个字母键并重建合并行
- `ksf#I(tib[], float[])`：HMM 输入层追加合并键的第二字母 tib
- `lnm#A / lnm#y / lnm#z / lnm#p`：布局选项卡片克隆、预览替换、点击绑定
- `SettingsActivity#onAttachedToWindow`：注入 MD3 扩展设置入口

详细逆向记录见 [docs/gboard-layout-injection.md](docs/gboard-layout-injection.md)。

## 说明

本项目是实验性模块，依赖 Zafiro 的动态 Hook API 与具体 Gboard 版本，仅供学习与个人使用。
