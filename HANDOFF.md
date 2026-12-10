# 交接文档

## 当前任务
三张工单待实施，决策已落到文档：
- #118 鼠标未停稳时点击控制条按钮失效：按下落在控制条热区内时，手势层不起步拖动、不消费移动（ADR-0014）。
- #119 切换或打开视频时闪过旧画面：换片与打开统一铺黑，撤黑只认归属本次加载的帧（ADR-0058、0024、0033、0053、0055）。
- #120 网络视频封面取片头候选帧：解码内核仍是 Media3 的 `FrameExtractor`，候选改为 3 秒、5 秒、10 秒，不再为挑选候选读时长（ADR-0061）。
- 批次：整批汇入 `batch/issues-118+119+120`，开一个 PR；#118 与 #119 都改 `ui/PlayerScreen.kt`，串行；#120 可并行。
- 实施第一步：验证 Media3 的 `FrameExtractor` 在无 Cues 的 mkv 上能否按片头位置顺序取到帧；取不到则 ADR-0061 不成立，停下重新决策。

## 临时诊断（验证期后删除）
- 内容：界面每次创建与配置变化时记一条，写明冷启动或重建，以及相比上次变化的配置项（字号、显示大小、深色模式、语言、方向与尺寸、键盘、导航、颜色模式），用于定位触发重建的配置项。
- 日志样例：`界面重建: fontScale 1.00->1.15`、`系统配置变化: uiMode 0x21->0x20, screenWidthDp 411->891`；没有对比基线时只有 `界面重建`；全新启动为 `界面冷启动`。
- 删除清单：删 `diagnostics/ConfigurationChanges.kt` 整份、`diagnostics/ConfigurationChangesTest.kt` 整份；再删 `MainActivity.kt` 的 4 条 import、私有方法 `recordConfigurationChange` 与它在 `onCreate`、`onConfigurationChanged` 的两个调用点。其余文件无引用。
- 结束条件：复现并确认触发配置项即删；一直不复现则装包起两周后删。

## 状态
- `mvp` 最新 `51e1c87`（文档），工作区干净；本轮文档提交尚未推 `origin/mvp`。
- 门禁：`cleanTestDebugUnitTest :app:testDebugUnitTest :app:lintDebug`。
- 上一发布版 `v0.1.13`（GitHub release）；本轮产物未发布。

## 清理状态
- 主仓工作区干净。
- `tmp/` 留有本轮诊断与票面草稿：`ticket-a.md`、`ticket-b.md`、`ticket-c.md`、`logcat.txt`、`screen.png`、`screen2.png`、`cc.ab`、`ui.xml`；收尾时按具体路径删除。
- 设备上留有 `/sdcard/ui.xml`（界面结构快照），待清理。

## 约束
- 决策经确认后先更新文档并提交再实施；不擅自开工写代码；不擅自开新票；测试类名与体量数字不进规格。
- 票面、评论、提交信息、代码注释、规格一律脱敏。
- `main` 与 `mvp` 无共同祖先。

## 相关路径
- 领域词表：`GLOSSARY.md`
- 决策记录：`docs/adr/`
- 工单规范：`docs/agents/issue-tracker.md`、`docs/agents/triage-labels.md`
