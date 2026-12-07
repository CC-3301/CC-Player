# ADR-0059 配置变更不拆播放界面

状态：已接受

## 背景

系统在部分配置变化时会销毁整个界面并重建。重建会清掉界面自己保存的字段：播放页显不显示、播放页视图是否常驻都写在宿主 Activity 里，重建后归零，界面按导航状态的恢复结果从库页面画起。播放会话本身在播放页 ViewModel 里，重建后仍然存在，所以现象是「看着看着回到库页面、视频停止」，而不是崩溃或主动退出。

诊断日志的形态是「应用退到后台」与「应用进入前台」相隔几十毫秒（实测 65ms、17ms），真正的切后台不会这么快；日志没有异常记录，进程没有重新启动。

业界播放窗口的清单声明：Media3 官方 demo 为 `keyboard|keyboardHidden|orientation|screenSize|screenLayout|smallestScreenSize|uiMode`，mpv-android 与 VLC 另含 `navigation`。本项目在 `keyboard` 与 `uiMode` 上有缺口，系统切换深色模式或刷新主题就落在 `uiMode`。

## 决策

- **这几类变化由应用自己处理**：清单声明 `keyboard|keyboardHidden|navigation|orientation|screenLayout|uiMode|screenSize|smallestScreenSize`，这类变化不重建界面。界面是固定深色主题（没有 `values-night`、不读系统深色模式），声明 `uiMode` 不产生未处理的界面刷新。
- **必须重建的几类不声明**：`fontScale|density|locale|layoutDirection` 变化时界面必须重建才能按新配置重新排版，不声明，保持系统重建；这类重建由下一条兜住。
- **播放页显示状态由播放页 ViewModel 持有**：播放页是否显示、播放页视图是否常驻都跟着 ViewModel 走，配置变更重建后仍停在播放页，播放会话不重启。
- **进程回收仍不恢复播放页**：沿用 ADR-0026，进程被系统回收后恢复浏览界面，不恢复播放会话。
- **重建后的画面重建照旧**：画面载体随界面销毁，Surface 随之销毁，视频输出必须重建；重建期间铺黑底等新帧，允许 0.5~1 秒黑屏，恢复逻辑不消除这一代价。

## 后果

- 深色模式切换、外接键盘插拔、导航方式切换不再中断播放页。
- 字体大小、显示大小、语言变化仍会重建界面，重建后停在播放页并重建画面。
- 清单与界面刷新解耦：以后界面若开始跟随系统深色模式，声明 `uiMode` 的那一行必须同时补齐刷新路径。
