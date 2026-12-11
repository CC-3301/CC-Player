# 交接文档

## 当前任务
三张工单已实现并合并进 `mvp`（合并提交 `5036c7f`，批次 PR #121 已合；随后合入 `ScreenFrame.Origin` 死代码清理 `f5d6dbc`）：
- #118 鼠标未停稳时点击控制条按钮失效：控制条不吞按钮接走的按下；手势层在控制条热区内不起步拖动、不消费移动（ADR-0014）。
- #119 切换或打开视频时闪过旧画面：换片与打开统一铺黑，撤黑只认归属本次加载的帧（ADR-0058、0024、0033、0053、0055）。
- #120 网络视频封面取片头候选帧：解码内核仍是 Media3 的 `FrameExtractor`，其它容器候选取 3 秒、5 秒、10 秒，Matroska 只取 3 秒一个，不再为挑选候选读时长；抽帧策略版本 9（ADR-0061）。网络预读块保持 256 KiB（`PreviewByteWindow`）。
- #120 同目录实测（14 个 mkv，256 KiB，Matroska 3 秒候选）：共读 55.38 MB，活跃约 43 秒；修复后 11 条可见画面、3 条为片头黑帧，不再出现占位。
- 三张票已切到 `ready-for-human`，未关闭。
- 待人工真机验证：#118 鼠标按下后移动再抬起是否执行、是否还触发跳转或音量提示；#119 换片是否出现上一条视频的帧与黑底帧数；#120 网络 mkv 是否出封面、是否落在解码总上限内、有 Cues 的 mkv 落点。
- 已修：本地打断的读只关闭本次读的句柄，会话与共享传输都不作废；已作废或已交出关闭的会话上的后续读失败仍只作废会话（ADR-0027、0035）。同目录复测 14 条 0 占位。
- 未决：占位的直接原因是共享会话在被本地中断的读之后作废关闭，`DiskShare` 一起关，同一会话上其它在途预览读随即报 `STATUS_FILE_CLOSED` / `DiskShare has already been closed`；是否改为「本地中断只关句柄、不作废会话」待定。

## 临时诊断（验证期后删除）
- 内容：界面每次创建与配置变化时记一条，写明冷启动或重建，以及相比上次变化的配置项（字号、显示大小、深色模式、语言、方向与尺寸、键盘、导航、颜色模式），用于定位触发重建的配置项。
- 日志样例：`界面重建: fontScale 1.00->1.15`、`系统配置变化: uiMode 0x21->0x20, screenWidthDp 411->891`；没有对比基线时只有 `界面重建`；全新启动为 `界面冷启动`。
- 删除清单：删 `diagnostics/ConfigurationChanges.kt` 整份、`diagnostics/ConfigurationChangesTest.kt` 整份；再删 `MainActivity.kt` 的 4 条 import、私有方法 `recordConfigurationChange` 与它在 `onCreate`、`onConfigurationChanged` 的两个调用点。其余文件无引用。
- 结束条件：复现并确认触发配置项即删；一直不复现则装包起两周后删。

## SMB 封面取证（已结束并移除代码）
- 临时在 SMB 读句柄、会话作废、预览窗口与抽帧器加 `SMBDBG` 日志，同步记录在读线程数。
- 真机结论（14 个 mkv，256 KiB 读块，mkv 3 秒候选）：并发读 0 次、慢读 0 次、抽帧超时 0 次、预览取消 0 次。
- 8 次读失败全部在 Media3 加载线程；其中 6 条异常链链尾是 `InterruptedException`，发生在我们自己「关闭抽帧器 / 窗口 close」之后约 0.2 秒。
- 失败分类把 5 次判成传输级并作废共享传输（`作废会话并作废共享传输`），2 次判成会话级（`STATUS_FILE_CLOSED`）。
- 诊断代码已全部删除，`diagnostics/SmbReadTrace.kt` 已移除，抽帧策略版本回到 9。
- 修复后复测：临时在作废共享传输处加计数，同一目录 14 个 mkv 全流程 0 次；关闭抽帧器后 Media3 补读产生的异常仍在，但处理范围已改为只作废会话。临时计数已删除。
- 占位复现（只加临时日志、抽帧版本临时上调）：失败都在开始后约 1.2～1.7 秒，不是 10 秒抽帧超时。首次读失败的异常链为 `SMBRuntimeException <- TransportException <- ExecutionException <- InterruptedException`；随后同一会话上的读报 `STATUS_FILE_CLOSED` 或 `DiskShare has already been closed`。失败按会话级作废，会话关闭后同会话的其它在途预览读一起失败，重试 4 次用尽即落占位。临时日志与版本改动已移除。
- 修复后同目录复测（14 个 mkv）：0 个占位，3 条片头黑帧保持黑图。

## 状态
- `mvp` 最新 `38f4e4e`（`1240808` Matroska 候选 3 秒、`7d7f6a7` 预读块 256 KiB、`0cf1a60` 读中断只作废会话、`49f7bdd` 文档、`38f4e4e` 本地打断只关句柄），未推送。
- 门禁：本轮全量门禁未跑（`testDebugUnitTest`/`lintDebug` 卡死，待修）；定向 `SmbSessionsTest`、`SmbFailuresTest` 全通过。
- 本轮产物：`app/build/outputs/apk/release/CC-Player-v0.1.13.apk`，49,581,475 字节，SHA-256 `1e2401b76b5cdffe525375ef01180c76a2ffd5ee7ffbd7c8070f5022b1c58cba`；版本号未升，未上传 GitHub release。

## 清理状态
- 主仓工作区干净。
- 三个工单工作树：`~/.worktrees/CC-Player-ticket-118-control-bar-press`、`~/.worktrees/CC-Player-ticket-119-switch-black`、`~/.worktrees/CC-Player-ticket-120-network-cover-libmpv`；收尾时先列路径再移除。
- `tmp/` 留有本轮票面草稿与诊断文件：`ticket-a.md`、`ticket-b.md`、`ticket-c.md`、`pr-body.md`、`logcat.txt`、`screen.png`、`screen2.png`、`cc.ab`、`ui.xml`、`measure-rx.ps1`、`compress.ps1`、`shot3.png`、`shot3.jpg`、`ui2.xml`、`ui3.xml`；收尾时按具体路径删除。
- 设备上留有 `/sdcard/ui.xml`、`/sdcard/ui2.xml`、`/sdcard/ui3.xml`、`/sdcard/shot3.png`（界面结构快照与截图），待清理。

## 约束
- 决策经确认后先更新文档并提交再实施；不擅自开工写代码；不擅自开新票；测试类名与体量数字不进规格。
- 票面、评论、提交信息、代码注释、规格一律脱敏。
- `main` 与 `mvp` 无共同祖先。

## 相关路径
- 领域词表：`GLOSSARY.md`
- 决策记录：`docs/adr/`
- 工单规范：`docs/agents/issue-tracker.md`、`docs/agents/triage-labels.md`
