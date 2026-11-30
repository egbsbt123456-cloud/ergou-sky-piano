# P1-01 曲谱解析约定

## 入口与输出
SkyStudioParser(ParseOptions()).parse(bytes或text, fileName) → ScoreParseResult。
模型与解析都不依赖Android类、界面、URI或播放器。结果含MusicScore、输入音符数、合并重复数与原始琴键数字前缀。
MusicNote.key为0～14，timeMs为歌曲绝对时间，durationMs为正数，velocity为0～127（游戏不因此具有力度控制）。事件按时间严格递增；同时间按键排序，重复键保留最长时长和最大力度。
MusicScore.durationMs为最后一个音符结束时间，不是最后一个起始时间。

## 支持格式
- 直接音符数组。
- 带songNotes数组的单歌曲对象，或只含这一个对象的数组。
- key支持Key0、0Key0、1Key0等；只在整首具有同一数字前缀时自动导入，KeyN视作0KeyN。混合数字前缀明确报MIXED_KEY_PREFIXES；不猜测前缀语义，不静默合并。
- time为必需整数毫秒；durationMs或duration可选且必须正整数，同时提供必须一致，缺省时采用可配置60ms。
- velocity可选，默认100。name/author可选文本；空曲名用文件名；未知元数据不参与播放。isEncrypted=true明确拒绝。
- UTF8（有/无BOM）、UTF16LE/BE（有BOM，或以ASCII JSON起始字符/空白识别无BOM编码）。严格解码，不以替换字符掩盖损坏。

## 限制与错误
默认8MiB、10万输入音符、24小时结束时间、JSON深度32；ParseOptions可调。
先检查大小和嵌套深度，再构建JSON树；JSON严格语法，不接受注释、尾逗号或字符串型时间数值。
空曲谱、损坏编码/JSON、非法键号/整数/元数据、冲突时长、超限、混合/多歌曲结构抛ScoreParseException，包含稳定错误枚举、中文信息及适用时的0起始音符索引。
错误消息不嵌入完整原文。不捕获虚拟机内存错误或其他编程错误冒充导入格式问题。

## 兼容边界
不声明兼容所有SkyStudio版本。hold等其他时长字段、加密、多歌曲选择、混合前缀选择均未实现；未知字段不推测转换。15键之外拒绝。
实际参考样本只读，未复制曲谱或纳入APK；采样范围与结果见测试记录。未验证手机文件导入、实际点击或游戏音高。
模型List为Kotlin只读接口，调用方不得通过持有可变列表修改已构造模型；解析器自行创建列表。未来涉及跨线程缓存时应保持此约定。

## 自动检查
本机Windows默认Gradle用户缓存路径含非ASCII字符，测试worker在该路径启动失败。使用项目纯英文缓存：
.\gradlew-local.ps1 --no-daemon :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
该脚本只向Gradle传入项目内.gradle-user-home，不改系统/用户全局环境；缓存已加入gitignore。普通gradlew保留官方生成脚本。
真实样本测试可选：追加 -PscoreSamplesDir=<本机曲谱目录>。不提供目录时仅跳过该本机测试，所有合成核心测试仍运行。
