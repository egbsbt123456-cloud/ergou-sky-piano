# 曲库接口

曲库提供多谱存储、选曲、管理和查询接口，前端可以按自己需要布局。接口在 storage/ImportedScoreStore.kt。调用方传应用 Context 或现有 Activity Context。磁盘操作已经切到 IO 线程，调用方可以在自己的协程里直接调用。

| 方法 | 行为 |
| --- | --- |
| snapshot(context, query = ScoreLibraryQuery()) | 返回 ScoreLibrarySnapshot，包含匹配列表及曲库实际的 selectedId。省略 query 时按导入先后从新到旧返回整库。列表每项包含稳定 ID、显示曲名、原文件名、音符数、时长（毫秒）以及 isFavorite、categoryId、lastPlayedAtMs。快照还含分类列表 categories。旧索引里的歌曲默认为未收藏。 |
| import(context, uri) | 读取系统选择器给的 Uri，校验后保存独立副本并选中新条目。返回解析结果。失败时原曲库及选择保持。 |
| importBatch(context, uris) | 逐份导入，按传入顺序返回 ScoreBatchItem。每项有输入位置，成功时带曲谱元数据，失败时带原因。最后一份成功导入的谱被选中。 |
| export(context, id, destination) | 将指定曲目写到系统 CreateDocument 返回的 URI。输出 UTF-8 JSON。 |
| select(context, id) | 持久化选择，未知 ID 会报错。传 null 会切到内置试奏曲，已有琴谱继续保留。 |
| rename(context, id, title) | 保存显示曲名。会去掉首尾空白，允许 1～120 个字符，拒绝控制字符。ID 和原始文件保持，播放器读取新曲名。 |
| setFavorite(context, id, isFavorite) | 保存收藏或取消收藏。重复设置同一个值可安全重试。 |
| delete(context, id) | 从曲库移除。返回 ScoreDeletion，说明是否清除了当前选择、应用私有副本是否已清理。 |
| createCategory(context, title) / renameCategory(context, id, title) | 创建和改名，分类名忽略大小写后不能重复。创建返回带稳定 ID 的 ScoreCategory。 |
| setCategory(context, scoreId, categoryId) / deleteCategory(context, id) | 设定歌曲的分类。传 null 取消归类。删除分类时保留歌曲及当前选择。 |
| recent(context, limit = 20) | 最近实际开始弹奏的曲库条目，按最后播放时间从新到旧，每首只出现一次。 |
| selectedWithId(context) | 同一次读取返回选中的稳定 ID 与解析结果，供播放器关联会话。内置试奏模式返回 null。 |
| selected(context) | 返回当前选中的解析结果，供演奏器启动时使用。内置试奏曲模式返回 null。 |
| revision | StateFlow 更新信号。导入、选曲及改名、收藏、删除、分类和最近播放的有效变更会通知。界面可收集它并重读 snapshot，开始前的悬浮窗会同步当前曲名。 |

前端建议持有列表、selectedId、操作中和错误四类状态。以 ID 高亮选中项，同名谱可分别保存。调用 select 成功后，现有游戏悬浮窗的「开始」直接使用这份选择。已开始的演奏继续使用该轮缓存曲谱。提交失败或 ID 不存在时抛异常，取消协程时应继续抛出 CancellationException。删除提交成功后如果私有副本清理失败，接口仍返回成功结果，其中 privateCopiesRemoved 为 false，界面可提示清理未完成。

存储是应用私有目录内的轻量本地索引加独立琴谱文件。界面不访问磁盘格式。索引只在副本写好后原子替换，选曲也使用一次原子索引写入。0.0.10 / 0.0.11 的 selected-score.bin 首次读取时迁移，原文件保留，已提交的索引防止重复迁移。整体设计列有 Room，本轮先交付稳定接口及当前最小存储，无新增依赖。

删除和回退在同一份索引里提交。clearedSelection 为 true 时，下次点击「开始」使用内置试奏曲，当前已开始的一轮继续使用启动时取得的曲谱。删除其他谱时保留当前选择。删除只涉及应用私有副本，下载文件等外部原件由用户管理。

## 查询

调用 snapshot 时可以传 ScoreLibraryQuery。titleContains 对当前显示曲名做不区分大小写的子串匹配，自动去掉搜索词首尾空白。空字符串代表全部曲名。favoritesOnly 默认为 false，可以与搜索同时使用。

sort 可以选择 NEWEST_FIRST / OLDEST_FIRST、TITLE_ASCENDING / TITLE_DESCENDING、SHORTEST_FIRST / LONGEST_FIRST。导入先后来自已有曲库记录。曲名使用简体中文语言规则排序。曲名或时长相同时，晚导入的在前，反向排序也一样。

设置 recentOnly 会在现有搜索、收藏和分类筛选之后去掉未播放的曲目，按最后播放时间倒序。同一播放时间沿用查询指定的原排序。

查询只影响返回的列表，不会改变选曲或写入曲库。当前曲目被过滤时，selectedId 仍返回它的 ID。列表为空也是正常结果。界面可保存当前查询参数并在 revision 变化后用同一组参数重新读取。

## 批量导入、导出、分类及最近播放

多个文件使用 OpenMultipleDocuments，原样把 List<Uri> 交给 importBatch。失败项不会回滚已经成功提交的条目。取消协程后剩余文件不再继续处理，已提交的仍在。成功条目按原先的规则进入列表并自动选中。

导出前让用户通过 CreateDocument 确定目标，建议类型 application/json 和 .json 后缀。导出使用当前曲名、作者、绝对时间、琴键编号和前缀、时长及力度，重复音按已解析的曲谱合并。文件可回读到当前解析器。若目标提供方写失败则抛异常。系统选过的目标可能已有部分内容，界面应显示导出失败。

ScoreLibraryQuery.category 可用 All、Uncategorized、Category(id)。每首曲谱最多一个分类，筛选和全文、收藏条件一起工作。分类选择不会修改 selectedId。删除分类会在同一次索引提交取消歌曲归属，后续 UI 可将该筛选重置为 All。

曲库最近播放只处理第一组手势得到系统完成回执的实际演奏会话，未得到回执的首段尝试和内置试奏不计入，重开后会保留最后播放毫秒时间戳。该回执用于记录播放历史，不能作为游戏音频或整曲结束的证明。曲谱先被删除时，迟到的回执不会恢复它。
首页与游戏悬浮窗共享同一个曲库选择。自定义前端可用 snapshot 读取列表并按 selectedId 标记，点击调用 select，成功后用 revision 刷新列表和当前谱。选择曲目只是保存当前选择，下次手动开始才演奏。正在演奏或暂停时，悬浮窗要求先停止这一轮再换谱。
0.0.15 的曲库页使用现有查询和管理接口。最近播放模式会先应用搜索、收藏和分类条件，再按最后播放时间倒序。曲库页使用系统多文件选择和保存文档，首页原有单份导入仍可用。歌曲管理、分类管理和删除确认均在曲库页。现有悬浮选曲继续使用同一 selectedId。

## 曲库页面接入

页面入口是 `ui/library/ScoreLibraryController.kt`。在页面生命周期内创建一个控制器，使用该页面的协程作用域，并在主线程发起操作。界面可换布局，继续从同一个控制器读取状态和提交动作。

| 接口 | 页面怎么用 |
| --- | --- |
| `state` | 观察 `library`、`busy`、`loadError`、`message` 和 `importFailures`。`library == null` 且没有读取错误时显示初次加载，快照中的空列表用来显示空结果。 |
| `revision`、`load(query)` | 查询条件或曲库版本变化时重新读取。选择的分类被删时，`load` 返回 false，页面切到「全部分类」后重查。读取失败通过 `loadError` 提供，仍可用当前查询重试。 |
| `select(id)`、`setFavorite(id, favorite)` | 按歌曲 ID 选中或设置收藏。传 null 选择内置曲。根据快照中的 `selectedId` 显示选中行。 |
| `renameScore`、`deleteScore`、`assignCategory` | 管理歌曲。界面负责弹出确认或编辑框，拿到输入后再调用。 |
| `saveCategory`、`deleteCategory` | 保存和删除分类。保存时 ID 为空表示新建，否则表示改名。 |
| `importScores`、`export`、`dismissImportReport` | 文件选择和确认由界面发起，拿到系统 URI 后调用。失败列表带源文件序号和原因，关闭报告后清除。 |

**加查询项。** 在 `ScoreLibraryQuery` 定义条件，在 `ScoreLibrary.snapshot` 结合现有条件筛选或排序，最后在界面挂上筛选控件。查询结果始终携带真实的 `selectedId`，包括当前曲目被隐藏时。

**加管理动作。** 根据现有存储入口实现事务，在 `ScoreLibraryController` 添加一个语义明确的方法，复用操作期间的忙碌状态与反馈，然后在 UI 绑定。改布局、按钮位置和颜色时通常只需要改页面代码。
