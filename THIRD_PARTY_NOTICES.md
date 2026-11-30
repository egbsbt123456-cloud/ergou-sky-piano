# 第三方说明

本工程 Kotlin 和界面代码独立编写。未移植 muscriptor2sky。
AndroidX/Compose：Apache-2.0，来源 https://android.googlesource.com/platform/frameworks/support/ 。
构建工具和 Kotlin/Compose 插件使用各自许可；依赖由 Gradle 从官方仓库下载。
参考项目许可证尚待针对实际提交核实，本文件不表示完成全部发布许可审计。

P1-01新增kotlinx.serialization-json1.9.0（Apache-2.0，https://github.com/Kotlin/kotlinx.serialization）用于JSON树；JUnit4.13.2（EPL-1.0，https://github.com/junit-team/junit4）仅用于本地测试，不加入APK。保留依赖自身声明，未复制参考曲谱。

P1-02新增kotlinx.coroutines-android及test1.10.2（Apache-2.0，https://github.com/Kotlin/kotlinx.coroutines）；test仅在JVM测试中使用。Android手势适配按官方公开API独立编写。
