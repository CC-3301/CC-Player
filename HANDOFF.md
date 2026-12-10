# 交接文档

## 当前任务
三张工单已实现并合入批次分支 `batch/issues-118+119+120`，PR #121 待定向复核与全量门禁：
- #118 鼠标未停稳时点击控制条按钮失效：控制条不吞按钮接走的按下；手势层在控制条热区内不起步拖动、不消费移动（ADR-0014）。
- #119 切换或打开视频时闪过旧画面：换片与打开统一铺黑，撤黑只认归属本次加载的帧（ADR-0058、0024、0033、0053、0055）。
- #120 网络视频封面取片头候选帧：解码内核仍是 Media3 的 `FrameExtractor`，候选改 3 秒、5 秒、10 秒，不再为挑选候选读时长（ADR-0061）。
- 待人工验证：#118 鼠标按下后移动再抬起是否执行、是否还触发跳转或音量提示；#119 换片黑底帧数与暂停态切集时序；#120 真机网络 mkv 是否出封面、是否落在 15 秒解码总上限内。
- 未决：是否清理 `ScreenFrame.Origin` 等只剩测试在用的死代码；GLOSSARY「就绪（切集）」的 2 秒弱收尾与 ADR-0024 不一致；GLOSSARY「等新帧窗口」60 秒与 SPEC 的 10 秒失败判定不一致。

## 临时诊断（验证期后删除）
- 内容：界面每次创建与配置变化时记一条，写明冷启动或重建，以及相比上次变化的配置项（字号、显示大小、深色模式、语言、方向与尺寸、键盘、导航、颜色模式），用于定位触发重建的配置项。
- 日志样例：`界面重建: fontScale 1.00->1.15`、`系统配置变化: uiMode 0x21->0x20, screenWidthDp 411->891`；没有对比基线时只有 `界面重建`；全新启动为 `界面冷启动`。
- 删除清单：删 `diagnostics/ConfigurationChanges.kt` 整份、`diagnostics/ConfigurationChangesTest.kt` 整份；再删 `MainActivity.kt` 的 4 条 import、私有方法 `recordConfigurationChange` 与它在 `onCreate`、`onConfigurationChanged` 的两个调用点。其余文件无引用。
- 结束条件：复现并确认触发配置项即删；一直不复现则装包起两周后删。

## 状态
- 批次分支 `batch/issues-118+119+120` 已推 `origin`，PR #121；`mvp` 领先 `origin/mvp` 6 个文档提交，未推。
- 门禁：`cleanTestDebugUnitTest :app:testDebugUnitTest :app:lintDebug`（本轮尚未跑）。
- 上一发布版 `v0.1.13`（GitHub release）；本轮产物未发布。

## 清理状态
- 主仓工作区干净。
- 三个工单工作树：`~/.worktrees/CC-Player-ticket-118-control-bar-press`、`~/.worktrees/CC-Player-ticket-119-switch-black`、`~/.worktrees/CC-Player-ticket-120-network-cover-libmpv`；收尾时先列路径再移除。
- `tmp/` 留有本轮票面草稿与诊断文件：`ticket-a.md`、`ticket-b.md`、`ticket-c.md`、`pr-body.md`、`logcat.txt`、`screen.png`、`screen2.png`、`cc.ab`、`ui.xml`；收尾时按具体路径删除。
- 设备上留有 `/sdcard/ui.xml`（界面结构快照），待清理。

## 约束
- 决策经确认后先更新文档并提交再实施；不擅自开工写代码；不擅自开新票；测试类名与体量数字不进规格。
- 票面、评论、提交信息、代码注释、规格一律脱敏。
- `main` 与 `mvp` 无共同祖先。

## 相关路径
- 领域词表：`GLOSSARY.md`
- 决策记录：`docs/adr/`
- 工单规范：`docs/agents/issue-tracker.md`、`docs/agents/triage-labels.md`
