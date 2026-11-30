# P1-02 播放与触控约定

## 模块职责

- PlaybackTimeline：纯Kotlin连续歌曲位置；单调时钟目标时间；暂停/变速重建锚点。
- PlaybackEngine：一个协程actor串行处理开始、暂停、继续、变速、停止、安全停止和手势回调；运行在Default线程池，状态只由actor修改。
- GesturePlanner：将同时间音符映射成一组触点，不解析JSON；使用15键KeyLayout的实际屏幕坐标。
- TouchDispatcher/SerializedTouchDispatcher：隔离后端、全局串行租约和旧回调；AndroidTouchDispatcher为进程唯一适配。
- PianoAccessibilityService：构建固定点Path，调用Android dispatchGesture，记录调用入口单调时间和接受结果；回调使用主Handler。服务不解析谱、不管理UI、不读取窗口内容。

## API与生命周期

createAndroidPlaybackEngine(scope)使用SystemClock.elapsedRealtimeNanos。测试通过注入时钟和协程调度器控制时间。
start(score, layout, speed)、pause/resume/stop、setSpeed、stopForSafety(reason)、close均为挂起命令，Boolean代表命令是否接受，不代表游戏收到音符。
state是StateFlow<PlaybackSnapshot>；traces是有界SharedFlow，溢出丢旧诊断事件，不阻塞排程。需要全量记录时P1-03必须主动订阅并保存。
状态：IDLE/PREPARING/PLAYING/PAUSING/PAUSED/STOPPING/COMPLETED/ERROR。
同一actor只允许一个有效会话；递增sessionId和单调请求token拒绝旧回调。开始时复制事件、音符列表和布局，防止调用者后续修改影响当前会话。

暂停立即冻结歌曲时间，若已有手势则PAUSING，真实完成后PAUSED；暂停期间的时间不累加到歌曲位置。
停止先停止未来排程，有在途手势则STOPPING，收到真实完成/取消后才IDLE。此处没有“取消Android在途手势”的虚假操作。
变速范围0.1～4，只影响后续时间锚和未派发手势；已交给系统的手势时长不变。
close请求停排程并拒绝新命令，等待在途终态后actor退出；awaitClosed等待实际退出。丢失回调时此等待可能持续，不能用取消协程冒充系统手势结束。
调用者scope取消后actor更新安全停止、拒绝新命令，待处理命令返回false；共享派发闸仍保留未终结手势，scope取消不释放系统租约。

## 时间、时长与迟到策略

目标时间基于歌曲绝对时间和当前锚点。不是每一音符执行完再累加sleep。
默认10ms检查间隔，无忙等待；只能测量实际设备能力，不能承诺10ms实际精度。
默认超过目标30ms的事件丢弃并计数/发SKIPPED，避免迟到时连串补发。等待在途手势时不派发第二组。
触控时长 = 音符时长/速度，至少1ms，最多配置200ms、系统限制及下一事件前的可用时间（尽可能留1ms抬起间隔）。此为普通点击策略，不承诺游戏实现长音或力度。
超过系统stroke上限的和弦整体报错，不拆开伪装同时演奏。
自然完成等到所有事件处理、在途终态及歌曲结束时间，position限制在歌曲总时长。

## 错误与租约

dispatch返回false表示未接受，结束当前会话并明确DISPATCH_REJECTED。返回true和COMPLETED仅证明系统接口流程，不能证明下层应用收到。
平台CANCELLED是已终结回调：清租约，停止后续排程并报错（主动停止排空时回IDLE）。
服务断开/异常可能发生在注入之后，发SERVICE_LOST但不声称已终结，保留共享闸并ERROR。
默认手势最长时长+1000ms仍未回调则CALLBACK_TIMEOUT，停止且保留在途状态。迟到的真实COMPLETED/CANCELLED可清闸，但不自动恢复播放，需明确重新开始。
如果永远没有终态回调，不能在此进程内自动恢复触控；下一阶段应明确显示此阻塞，不静默重试。
Android适配派发前核对当前显示尺寸和布局，尺寸变化拒绝注入。调用者在旋转、离开允许目标、锁屏等宿主事件时仍必须调用stopForSafety；本轮没有完成这些宿主事件的界面接线。

## Android最小能力与未验证边界

服务必须由用户手动授权；Manifest通过BIND_ACCESSIBILITY_SERVICE绑定系统；canPerformGestures=true、canRetrieveWindowContent=false，不申请音量键过滤、不加网络权限。
typeWindowStateChanged事件当前不消费内容，不依赖读取屏幕实现播放。
实际系统回调、无障碍授权撤销、旋转显示尺寸、15键触点接收和游戏听感需要P1-03/后续实机验证，本轮不能宣称通过。
没有导入入口或播放按钮，没有安装新版APK、启用服务、在手机或游戏中点击。

## 验证与官方依据

运行：.\gradlew-local.ps1 --no-daemon :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
加入 -PscoreSamplesDir=<本机参考曲库> 可运行P1-01实际样本兼容回归，否则该项跳过。
协程与测试版本均1.10.2；JUnit虚拟时钟测量证明算法时序，不代表手机的真实延迟。

官方API：
- https://developer.android.com/reference/android/accessibilityservice/AccessibilityService#dispatchGesture(android.accessibilityservice.GestureDescription,android.accessibilityservice.AccessibilityService.GestureResultCallback,android.os.Handler)
- https://developer.android.com/reference/android/accessibilityservice/GestureDescription

源码独立实现。此文档不替代实际工程和证据报告。


## P1-03后续证据更新
P1-03已接入测试页及同步目标许可，在vivo真机完成单音、和弦、控制和生命周期测量；详见P1-03_REAL_DEVICE_REPORT.md。上文P1-02当时未接线的说明保留为历史，当前实际能力以NEXT为准。普通50ms重复14/20，禁止隐去限制。

