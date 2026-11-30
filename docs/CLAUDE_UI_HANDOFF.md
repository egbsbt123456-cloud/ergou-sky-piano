# SkyPiano UI 开发交接

适用基线为 **0.0.27 工作目录现状**。本地 Git 标签 `v0.0.27` 是重构前的回退点。当前曲库与悬浮接口、README 和悬浮球都在工作目录，请从这里接手并先看 `git status --short`。进度记在 `NEXT.md`，每批验证结果记入 `docs/STEP_LOG.md`。

## 第一批做什么

建议先改**应用内曲库页**，再按相同思路做首页和游戏悬浮面板。曲库已真机确认整行选曲、跨界面同步、收藏和管理正常。游戏悬浮球已验收可拖动、轻点展开和收起，作为后续改样式时的行为基线。样式、色板和版式由 UI 阶段决定。

首批重点改 `ui/library/ScoreLibraryScreen.kt` 的布局和展示组件。整行可点选，有清晰的选中样式；收藏直接放在列表上，管理动作仍可从侧边入口访问。搜索、最近播放、分类、导入导出保留入口。拿到新的视觉方案后，可把展示组件拆成从状态渲染、只转发用户动作的 Compose 组件。

## 曲库接口

实际接口在 [ScoreLibraryController.kt](../app/src/main/java/dev/skypiano/app/ui/library/ScoreLibraryController.kt)，调用示例在 [ScoreLibraryScreen.kt](../app/src/main/java/dev/skypiano/app/ui/library/ScoreLibraryScreen.kt)。在页面生命周期里创建一份控制器，用页面协程且从主线程发起动作。界面可替换列表和菜单，继续观察同一份数据。

| 场景 | 使用接口 |
| --- | --- |
| 读列表 | 观察 `state` 与 `revision`。查询条件或版本变化时调用 `load(query)`。返回 false 表示所选分类已删除，切回全部分类后重查。 |
| 列表状态 | `state.library` 提供 `scores`、`categories`、`selectedId`。初次加载看快照是否为空及 `loadError`；快照存在且列表无条目时显示空状态。 |
| 搜索、收藏筛选、最近播放 | 用 `ScoreLibraryQuery` 的 `titleContains`、`favoritesOnly`、`category`、`sort`、`recentOnly`。筛选隐藏选中曲目时，`selectedId` 仍是真实选择。 |
| 整行选中、收藏 | `select(id)`、`setFavorite(id, favorite)`。向 `select` 传 null 选择内置曲。根据快照更新高亮和星标，`selectedId` 为 null 时高亮内置曲。 |
| 右侧管理 | `renameScore`、`deleteScore`、`assignCategory`、`saveCategory`、`deleteCategory`。界面管理对话框、用户输入和删除确认。 |
| 导入、导出 | UI 保留系统文件选择器，取得 URI 后调用 `importScores(uris)` 或 `export(id, destination)`。批量失败从 `importFailures` 读取，关报告时调用 `dismissImportReport()`。 |
| 反馈 | `busy` 用于禁用重复动作，`message` 用于操作反馈，`loadError` 用于查询失败及重试。 |

选择曲目后，首页和悬浮窗跟随同一份曲库选择，用户点「开始」才会播放。新增筛选条件或管理动作时，先对照 [曲库 API](SCORE_LIBRARY_API.md#曲库页面接入) 的扩展方式。

## 悬浮球和游戏面板接口

实际接口在 [OverlayControlsContract.kt](../app/src/main/java/dev/skypiano/app/overlay/OverlayControlsContract.kt)，参考 [OverlayControlsView.kt](../app/src/main/java/dev/skypiano/app/overlay/OverlayControlsView.kt) 与 [OverlayPracticePanel.kt](../app/src/main/java/dev/skypiano/app/overlay/OverlayPracticePanel.kt)。宿主提供快照，视图通过回调传递操作。

| 场景 | 读状态／调动作 |
| --- | --- |
| 悬浮球 | 游戏默认从 `MINIMIZED` 开始，点球和点「收起」都调用 `onMinimizeOrRestore()`。拖动用现有 `onDragged(dxPx, dyPx)`，移动超过系统阈值时走拖动。 |
| 当前面板 | 读取 `snapshot.panel`，区分 `PLAYBACK`、`PRACTICE`、`SONG_PICKER`、`MINIMIZED`。用 `mode` 区分游戏和测试台。 |
| 演奏控制 | 读取曲名、进度、速度、`playbackState`、`canStart` 及提示。调用 `onStart`、`onPauseOrResume`、`onStop`、`onCycleSpeed`。 |
| 悬浮选曲 | 读取 `songPicker.choices` 和 `isChoosing`。调用 `onOpenSongPicker`、`onDismissSongPicker`、`onSelectSong(id)`。搜索词和只看收藏由界面持有，现有 `filterSongs` 可复用。 |
| 跟练 | 读取 `practice` 的状态、主操作、速度、循环及两个选段值。用 `rangeMax` 作为滑杆上限，通过 `onPracticeRange(START/END, progress)` 提交。其余动作见契约接口。 |
| 校准和退出 | `onCalibration()` 进入校准或在测试模式切换校准框，`onClose()` 关闭悬浮窗。 |

窗口管理层负责实际位置、键盘焦点及窗口收尾。更换悬浮视图时保留 `finishSearchInput()` 入口及当前的拖动回调。保留游戏原生 View 容器，若要改用 Compose，先单独验证窗口生命周期、键盘输入和关闭清理。可参考[悬浮接入说明](REFACTOR_GUIDE.md#悬浮窗-ui-接入)。

## 其他页面入口

- **首页**使用 [MainActivity.kt](../app/src/main/java/dev/skypiano/app/MainActivity.kt) 当前导航和结果回调。可改排版，保留曲库、导入、MIDI 转谱、应用内跟练、校准、悬浮窗权限和导出日志入口。
- **MIDI／应用内跟练**已有 [MidiConversionScreen.kt](../app/src/main/java/dev/skypiano/app/ui/midi/MidiConversionScreen.kt) 和 [PracticeScreen.kt](../app/src/main/java/dev/skypiano/app/ui/practice/PracticeScreen.kt)。改展示时沿用系统文件 URI、转换结果、选轨、预览和跟练状态。

## 验收和交付

- 先跑 `.\gradlew-local.ps1 :app:testDebugUnitTest :app:assembleDebug :app:lintDebug`。工作目录中已通过 233 项单测，1 项外部样例测试因无样例跳过。
- 曲库用两首现有曲谱验收整行选中、同步到首页和悬浮窗、重开记忆、收藏、管理、搜索和空结果。再验证批量导入的失败反馈与导出。
- 悬浮面板改动后，用原校准验收小球拖动、展开和收起、选曲收键盘、手动开始、0.25 倍跟练和切出光遇。手机由用户测试。
- 每批交付修改文件、接口用法、自动检查结果和手机待测项。个人 MIDI、手机校准和诊断日志留本机。GitHub 发布与推送另行安排。
