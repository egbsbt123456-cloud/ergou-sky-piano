# 二狗光遇弹琴助手 · 0.0.31

二狗光遇弹琴助手（SkyPiano）是一款离线 Android 应用。支持导入与管理琴谱、应用内播放、弹奏录谱、离线音频转 MIDI、MIDI 转谱，以及光遇内的悬浮窗校准、选曲、演奏和跟练。

应用包名为 `dev.skypiano.app`，手机需要 Android 8.0（API 26）或以上。

## 从源码构建

1. 安装 JDK 21，设置 `JAVA_HOME` 指向该 JDK。用 Android Studio 的 SDK Manager 安装 **Android SDK Platform 36**。如果要用电脑装包，也安装 **Android SDK Platform-Tools**。
2. 将源码放在纯英文路径下，例如 `D:/AndroidProjects/SkyPiano`。用 Android Studio 打开工程，或在工程根目录创建 `local.properties`，将 `sdk.dir=D:/Android/Sdk` 改成你的 SDK 实际路径。也可以设置 `ANDROID_HOME` 指向该目录。
3. 在工程根目录打开 PowerShell，运行下面的命令。Gradle Wrapper 会使用项目锁定的 Gradle 9.4.1。首次下载工具和依赖需要联网。

```powershell
.\gradlew-local.ps1 :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
```

- Debug APK 在 `app/build/outputs/apk/debug/app-debug.apk`，这是直接装到手机上测试的包。
- 如需检查 Release 构建，运行 `.\gradlew-local.ps1 :app:assembleRelease`。输出是 `app/build/outputs/apk/release/app-release-unsigned.apk`，须签名后才能安装。
- 常规构建使用内置的原创试奏曲。单测里的可选外部曲谱兼容检查在没有提供样例目录时会跳过。

## 安装到手机

- **在手机上安装**：把 Debug APK 传到手机，在文件管理器里打开并确认安装。如果系统提示禁止安装，请在提示页允许该文件管理器安装应用，再返回继续。
- **用电脑安装**：打开开发者选项和 USB 调试，用数据线连接手机并确认调试授权。将 SDK 下的 `platform-tools` 加入 `PATH`，然后在工程根目录运行下面两条命令。[Android ADB 文档](https://developer.android.com/tools/adb)

```powershell
adb devices
adb install -r .\app\build\outputs\apk\debug\app-debug.apk
```

`adb devices` 显示 `device` 后再安装。升级时直接覆盖安装，同签名的更新会保留曲库和校准。遇到签名不一致时，先找与旧包同签名的安装包，避免卸载导致本地数据丢失。

## 开启权限并显示悬浮窗

1. 打开应用，到「弹琴」页点「打开光遇演奏悬浮窗」。如果跳到无障碍设置，找到并开启「二狗光遇弹琴助手 · 演奏触控」。这项权限用于识别游戏窗口和执行琴键触控。
2. 返回应用，再点「打开光遇演奏悬浮窗」。如果跳到悬浮窗设置，允许本应用「显示在其他应用上层」。不同手机的菜单名称可能略有差别。
3. 两项都开好后，返回应用 再点一次「打开光遇演奏悬浮窗」。看到悬浮球后，再切到光遇。双击 Logo 展开或收起控制面板，单击 Logo 开始或暂停演奏。拖动 Logo 可以移动悬浮窗。展开后点「小窗」「中窗」或「大窗」切换大小，应用会记住你的选择。

如果 Android 13 或以上版本提示「受限设置」，确认 APK 来源可信后，在手机上的本应用信息页打开右上角菜单，选择「允许受限设置」，然后回无障碍设置开启服务。[Android 受限设置说明](https://support.google.com/android/answer/12623953?hl=zh-Hans)

## 离线音频转谱

打开「MIDI 转谱」页，点「选择音频 · 离线转 MIDI」，选择保存在手机本地的音频。建议使用纯钢琴录音，最长 10 分钟。
识别完成后可导出 MIDI，或移调、试听再加入曲库。设置里的「音频转谱开源许可」可查看模型和运行库的署名及许可。

## 在光遇里校准

1. 打开光遇并拿出乐器，等屏幕上出现 15 个琴键。保持实际演奏时的屏幕方向。
2. 双击 Logo 展开，再点「校准」。新配置从通用网格起步。把黄色圆点对准对应琴键中心。拖动框内空白处可移动整框，拖动圆点可单独微调，也可用横向、纵向或整体缩放按钮调整。
3. 如果顶部工具挡住第一排，点校准顶部那行文字收起工具。调完再点一次展开，选择「保存退出」。只想查看就选「取消退出」。
4. 同一手机上不同光遇渠道和屏幕方向分别保存校准。换渠道或方向后，先检查 15 个点是否对齐，再按需要保存。
5. 回展开的面板点「选曲」，选好后单击 Logo 开始。如果悬浮栏挡住琴键，按住曲名或进度文字，把控制条拖到空白处再开始。

## 曲库和 App 内播放

启动后默认进入「曲库」。整行点按曲目即可选中，再点顶部播放器的播放图标开始听，拖进度条可定位。App 内播放和光遇内演奏各自记进度。如需为光遇演奏指定起点，请到「弹琴」页设置。录谱或 MIDI 转谱保存后，可以从曲库选曲。

## 弹奏录谱

1. 在「弹琴」页点「弹奏录音」，点「开始录制」后在应用自己的 15 键上弹奏。
2. 点「结束录制」，可先点「试听」。输入曲名后点「保存到曲库」。新谱会成为当前曲目，可用现有曲库、跟练或光遇悬浮窗选奏。
3. 切到后台会结束当次录制并留下已录内容。请在退出或关闭应用前保存，未保存的录谱稿保存在本次应用会话内。

## 导出诊断日志

1. 在光遇乐器界面复现问题，点一次「校准」和「选曲」。如果两项都没有反应，再点一下「收起」，看面板是否变回悬浮球。
2. 返回应用，在「设置」页点「导出诊断日志」。在系统保存窗口选择一个容易找到的位置，例如「下载」，保存 `二狗光遇弹琴助手-诊断日志.txt`。
3. 把 TXT 和当时的悬浮栏提示发给协助排查的人。日志包含 SkyPiano 版本、手机型号和 Android 版本、权限状态、已识别光遇版本及最近的悬浮窗事件。导出动作由你手动触发。

`touchServiceConnected=false` 表示导出时无障碍服务没有连上。`none of the supported packages visible` 表示应用当时没查询到支持名单里的光遇包，可以一并提供游戏下载渠道。

开发参考：[解析约定](docs/PARSER_CONTRACT.md) · [播放约定](docs/PLAYBACK_CONTRACT.md) · [MIDI 转谱](docs/MIDI_CONVERSION.md) · [15 键测试](docs/DEBUG_TEST_GUIDE.md)
