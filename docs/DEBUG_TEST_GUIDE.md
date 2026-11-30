# P1-03 测试页与报告使用说明

入口：首页 → 进入15键触控测试。系统权限由用户手动开启。
选择自生成方案，点击开始；也可运行全部基础测试。自动运行期间不要触碰键盘。
控制验证会自动暂停、改速度、恢复、再改速度并主动停止，controlChecks与音乐完整接收判定分开。
控制区可滚动；横屏左右布局，竖屏上下布局。切换方向会立即停止当前轮，不自动续播。

## 安全范围

TestTargetDispatcher用同步许可把派发限制在本测试页。
开始前要求服务可用、页面已resume且有焦点、真实15键几何就绪。
onPause、失焦、销毁、几何改变立即撤销许可，再发actor安全停止；许可不会因旧回调自行恢复。
屏幕坐标来自View实际getLocationOnScreen与当前窗口尺寸，不用vivo设备专属坐标。
Android服务依旧使用进程共享串行闸，不绕过权限或取消规则。

## 记录

每轮在应用私有files/debug-reports生成run-<时间>-<单调时间>.jsonl和.summary.json；latest.json指向最近摘要。
写入走进程级串行后台队列，UI显示报告已保存后可读取。写入失败显示错误，不默默声称保存成功。
JSONL包括meta（计划谱、布局、速度/两种时钟）、trace、touch、control、controlCheck。
报告为本地数据，无网络接口/账号或上传。

plannedKeys为整谱计划，dispatchedKeys为系统接口接受的事件所含键数。
receivedDowns为实际View收到的DOWN/POINTER_DOWN数；UP不重复计数。
匹配按键号和派发时间窗；missingDispatchedKeys表示派发后未匹配，unattemptedKeys表示未派发，unexpectedDowns表示额外或无法归属触点。
跳过事件、系统取消与页面ACTION_CANCEL分别统计。中断/主动停止不能判为整谱成功。
延迟比较elapsed时刻，原始MotionEvent uptime另存，不跨时基相减。
没有收到样本时延迟为null，不捏造0ms。报告不等于游戏评分。

## 检查与交接

正式工程D:\AndroidProjects\SkyPiano，进度只看NEXT.md。
自动检查命令沿用gradlew-local.ps1；真实操作辅助脚本scripts/DeviceTestHelpers.ps1每次先读UI、核对前台再点击。
脚本当前绑定本机SDK和已确认设备序列号；换设备应先重新核对，不盲目复用。
通过adb shell run-as dev.skypiano.app读取自身Debug包私有报告，不能用于读取其他应用。
实际结果见P1-03_REAL_DEVICE_REPORT.md及P1-03-result-table.md。

