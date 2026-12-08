# 交接文档

## 当前任务
#97 冷启动画面：**已合并 `mvp`（`c0a0d3b`），真机已验过冷启动不再变形**。
- 决策：视口按比例判定重设——读到的新尺寸与已下发几何比例不同必须重设，同一尺寸不重复上报（ADR-0055）；重设后画面载体先不显示、跳过第一块上屏缓冲再显示，撤黑还要等窗口几何生效（ADR-0058）；纹理以零尺寸挂上时由布局补齐设一次初始缓冲（ADR-0060）。
- 代价：重设视口后多一段黑底（约一到两帧），换来的是一帧变形都不出现。
- 产物：`app/build/outputs/apk/release/CC-Player-v0.1.13.apk`，49,565,091 字节，SHA-256 `8d3831ff29a7f48e65618e3ae7d36423a272e5c0303d201b8702db53874ba757`。
- GitHub release `v0.1.13` 的资产已用这个包覆盖（`gh release upload --clobber`），资产摘要与上面一致；版本号未升。

## 临时诊断（验证期后删除）
- 内容：界面每次创建与配置变化时记一条，写明冷启动或重建，以及相比上次变化的配置项（字号、显示大小、深色模式、语言、方向与尺寸、键盘、导航、颜色模式），用于定位触发重建的配置项。
- 日志样例：`界面重建: fontScale 1.00->1.15`、`系统配置变化: uiMode 0x21->0x20, screenWidthDp 411->891`；没有对比基线时只有 `界面重建`；全新启动为 `界面冷启动`。
- 删除清单：删 `diagnostics/ConfigurationChanges.kt` 整份、`diagnostics/ConfigurationChangesTest.kt` 整份；再删 `MainActivity.kt` 的 4 条 import、私有方法 `recordConfigurationChange` 与它在 `onCreate`、`onConfigurationChanged` 的两个调用点。其余文件无引用。
- 结束条件：复现并确认触发配置项即删；一直不复现则装包起两周后删。

## 状态
- `mvp` 最新 `c0a0d3b`，已推 `origin/mvp`，工作区干净。
- 门禁：`cleanTestDebugUnitTest --no-build-cache :app:testDebugUnitTest :app:lintDebug` → 145 类 / 1874 用例 / 0 失败 / 0 错误 / 0 跳过；lint 0 error / 6 warning / 4 hints。
- 上一发布版 `v0.1.13`（GitHub release）；本轮产物未发布。

## 清理状态
- 主仓工作区干净。
- 两个工单分支与工作树已删除：`ticket/97-initial-buffer`、`diag/97-geometry`，工作树 `~/.worktrees/CC-Player-ticket-97-initial-buffer` 已移除。
- `tmp/` 已清空。

## 约束
- 决策经确认后先更新文档并提交再实施；不擅自开工写代码；不擅自开新票；禁止防御性编程；测试类名与体量数字不进规格。
- 票面、评论、提交信息、代码注释、规格一律脱敏。
- `main` 与 `mvp` 无共同祖先。

## 相关路径
- 领域词表：`GLOSSARY.md`
- 决策记录：`docs/adr/`
- 工单规范：`docs/agents/issue-tracker.md`、`docs/agents/triage-labels.md`
