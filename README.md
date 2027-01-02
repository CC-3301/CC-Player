# CC Player

一款以 libmpv 为播放核心的安卓视频/音频播放器，支持播放本地、SMB 与 WebDAV 上的媒体。

## 浏览

- 首页三个协议入口：本地（SAF）、SMB、WebDAV；连接源统一管理，源列表右下角加号新增
- SMB 支持列出共享与共享子目录，禁用 SMB1；WebDAV 支持 http / https 与起始目录
- 库页面：列表 / 网格 2 列 / 3 列 / 4 列
- 排序：名称升序、名称降序、修改时间 新→旧 / 旧→新；名称规则与 Windows 资源管理器一致；子目录恒排在文件之前
- 目录即播放列表；进入目录自动回到上次停留的位置，启动时恢复上次浏览的目录
- 视频封面按容器抽取，音频显示内嵌封面；网络视频抽帧失败时回退系统取帧

## 播放

- 视频：mp4、mkv、webm、avi、mov、flv、ts、wmv
- 音频：mp3、opus、wav、flac、m4a、aac、ogg
- 字幕：内嵌（ASS / SRT）与外挂（同目录同前缀 srt / ass）；内嵌优先，同一时刻只显示一路
- 解码：默认硬件解码，失败自动回退软件解码；可在设置全局选择，也可在播放页“更多”对当前会话切换
- 连续播放：上一集 / 下一集按名称自然排序；自动播放下一个；顺序 / 单集循环 / 列表循环

## 播放页

- 沉浸式画面；控制层 5 秒无操作自动隐藏；仅播放或加载中保持屏幕常亮
- 手势：中间区域左右拖动跳转，松手生效；左右竖条上下拖动调系统媒体音量；双击中间暂停 / 继续，双击两侧后退 / 前进 10 秒
- 鼠标：滚轮上滚后退 5 秒、下滚前进 5 秒；侧键返回与系统返回等价
- 播放列表抽屉、字幕菜单、锁定、转屏、定时暂停、小窗播放（画中画）
- 后台播放：APP 内后台播放、APP 外后台播放；通知栏 / 锁屏 / 快捷设置媒体控制；关闭小窗按 APP 外后台播放规则继续或暂停

## 设置

- 播放：自动播放下一个、APP 外后台播放、APP 内后台播放、起播位置（播放上次位置 / 始终从头播放）、解码方式（硬件 / 软件）、屏幕方向（屏幕方向 / 横屏 / 竖屏 / 跟随视频）
- 列表：进入目录时自动回到上次停留的位置、启动时回到上次浏览的目录
- 诊断：诊断日志、导出诊断日志

## 构建

要求：JDK 17+、Android SDK（compileSdk 36）

```bash
./gradlew assembleRelease
```

release 签名材料由仓库根目录 `keystore.properties` 提供（不进版本库）；该文件不存在时输出未签名包。

## 技术栈

Kotlin + Jetpack Compose（Material 3）、libmpv（FFmpeg + libass，mpv-android 官方构建产物）、Room + KSP、Coroutines、Media3、sambj（SMB2/3）、OkHttp（WebDAV）、Coil
minSdk 26（Android 8.0）/ targetSdk 35
Gradle 8.14.5 wrapper，侧载分发

## 许可证

[MIT + No Capture License (MITNC-1.1)](LICENSE)
