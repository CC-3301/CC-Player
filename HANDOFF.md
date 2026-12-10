# 交接文档

## 当前任务
三张工单已实现并合并进 `mvp`（合并提交 `5036c7f`，批次 PR #121 已合）：
- #118 鼠标未停稳时点击控制条按钮失效：控制条不吞按钮接走的按下；手势层在控制条热区内不起步拖动、不消费移动（ADR-0014）。
- #119 切换或打开视频时闪过旧画面：换片与打开统一铺黑，撤黑只认归属本次加载的帧（ADR-0058、0024、0033、0053、0055）。
- #120 网络视频封面取片头候选帧：解码内核仍是 Media3 的 `FrameExtractor`，候选改 3 秒、5 秒、10 秒，不再为挑选候选读时长；抽帧策略版本 5 → 6（ADR-0061）。
- 三张票已切到 `ready-for-human`，未关闭。
- 待人工真机验证：#118 鼠标按下后移动再抬起是否执行、是否还触发跳转或音量提示；#119 换片是否出现上一条视频的帧与黑底帧数；#120 网络 mkv 是否出封面、是否落在解码总上限内、有 Cues 的 mkv 落点。
- 未决：是否清理 `ScreenFrame.Origin` 等只剩测试在用的死代码；GLOSSARY「就绪（切集）」的 2 秒弱收尾与 ADR-0024 不一致；GLOSSARY「等新帧窗口」60 秒与 SPEC 的 10 秒失败判定不一致。

## 临时诊断（验证期后删除）
- 内容：界面每次创建与配置变化时记一条，写明冷启动或重建，以及相比上次变化的配置项（字号、显示大小、深色模式、语言、方向与尺寸、键盘、导航、颜色模式），用于定位触发重建的配置项。
- 日志样例：`界面重建: fontScale 1.00->1.15`、`系统配置变化: uiMode 0x21->0x20, screenWidthDp 411->891`；没有对比基线时只有 `界面重建`；全新启动为 `界面冷启动`。
- 删除清单：删 `diagnostics/ConfigurationChanges.kt` 整份、`diagnostics/ConfigurationChangesTest.kt` 整份；再删 `MainActivity.kt` 的 4 条 import、私有方法 `recordConfigurationChange` 与它在 `onCreate`、`onConfigurationChanged` 的两个调用点。其余文件无引用。
- 结束条件：复现并确认触发配置项即删；一直不复现则装包起两周后删。

## 状态
- `mvp` 最新 `5036c7f`（PR #121 合并），工作区干净。
- 门禁：`cleanTestDebugUnitTest :app:testDebugUnitTest :app:lintDebug` → 145 类 / 1880 用例 / 0 失败 / 0 错误 / 0 跳过；lint 0 error / 6 warning / 5 hints。
- 本轮产物：`app/build/outputs/apk/release/CC-Player-v0.1.13.apk`，49,581,475 字节，SHA-256 `826ad1b95776a462472e06adcad0299eba3238fcaecdd9190ed3978acd6757ce`；版本号未升，未上传 GitHub release。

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
