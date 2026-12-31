# short-video UI 动效与交互基线规范（v3）

## 定位与使用说明

本目录配套的交互原型 [`motion-lab-baseline.html`](./motion-lab-baseline.html) 已 1:1 对齐当前 Android 端真实 Compose 页面结构、按钮与图标（`DualTrackApp` / `CatalogScreen` / `DetailScreen` / `DualTrackPlayerScreen` / `FavoritesAndHistoryScreens` / `SearchScreen` / `SettingsAndSourceScreens`）。

**后续迭代原则：**
- 后续所有关于**按钮微动效、图标动画、页面切换过渡、抽屉/弹层/框体出现方式、悬浮小窗与提示引导**的设计探索与修改，统一以本基线文档和 `motion-lab-baseline.html` 为母版进行**局部修改与替换**，不再从零另造假页面或假按钮。
- 每次调整先在浏览器打开 `motion-lab-baseline.html`（单文件、零外链、离线可用），通过右侧验收台的 `0.5× / 0.25×` 慢放确认无视觉瑕疵后，再统一同步回 `android/app/src/main/java/you/deepfuck/shortvideo/ui/dualtrack/` 下的 Kotlin 动效皮肤代码（不破坏默认无动效模式与底层播放逻辑）。

---

## 一、已定型的页面结构与转场基线

| 路由 / 场景 | 对应源码文件 | 已定型动效逻辑 |
| :--- | :--- | :--- |
| 底部 4-Tab 平级切换（`片库` / `收藏` / `搜索` / `设置`） | `DualTrackApp.kt` | **100% 同步锁步推拉**（旧页与新页并肩同速位移，杜绝旧页残影暂留）；底栏为全宽贴底毛玻璃栏（去“大框套小框”），仅保留顶边 `3dp` 酒红弹性拉伸滑轨 |
| `片库` 右滑 / 点 `e·` → 左侧订阅源抽屉 | `CatalogScreen.kt` / `MotionSkinOverlayPanels.kt` | 手指向右滑呼出（左侧保留 `24dp` 系统返回手势保护区）；首页 3D 景深侧倾退让 + 模糊，抽屉内片源列表阶梯弹入 |
| `片库` 左滑 / 点右上角 `GridView` → 右侧源内栏目 | `CatalogScreen.kt` / `MotionSkinOverlayPanels.kt` | 手指向左滑呼出；首页镜像 3D 景深退让，选中栏目后片库网格阶梯重排 |
| `电影墙 / 收藏 / 搜索海报` ⇄ `详情页 16:9 头图` | `CatalogScreen.kt` / `DetailScreen.kt` | **共享元素过渡 ①**：测量被点海报真实坐标，原地平滑放大落位至详情页顶部 `16:9` 圆角（`12dp`）头图槽位，返回时精准飞回原海报位 |
| `详情页 16:9 头图` ⇄ `播放页 16:9 银幕` | `DetailScreen.kt` / `DualTrackPlayerScreen.kt` | **共享元素过渡 ②**：点击「立即播放」或选集，详情页顶部 `16:9` 头图直接平滑放大变身为播放页全宽 `16:9` 视频银幕，返回时飞回详情头图，形成**三段式连续共享元素链路** |
| `播放页` ⇄ `单手拇指悬浮小窗` | `DualTrackApp.kt` / `DualTrackPlayerScreen.kt` | 保留“小窗播着、继续在 App 里挑片”逻辑；初始锚定右下拇指区（紧贴底栏上方），宽度 `224dp` 清晰 16:9 画面 + 底部 2.5px 实时进度条 + 底部 4 枚大触控键（播放/暂停、下一集、展开全屏、关闭），支持自由拖曳并自动磁吸四角 |
| `收藏 / 片库` → `观看历史` | `FavoritesAndHistoryScreens.kt` | 右侧滑入推进；单条删除采用左滑淡出 + 高度平滑折叠补位 |

---

## 二、已对齐的真实控件与按钮动效基线

后续替换单个按钮或图标动效时，严格沿用以下真实控件映射：

1. **底部导航栏 4 枚真实图标**（`DualTrackApp.kt`）：
   - `片库`：`Icons.Outlined.Movie`（电影胶片微抬轻倾）
   - `收藏`：`Icons.Outlined.Bookmark`（书签纵向弹性落定，非心形）
   - `搜索`：`Icons.Outlined.Search`（轻微聚焦缩放）
   - `设置`：`Icons.Outlined.Settings`（精密顺时针旋转 45° + 右上角呼吸小红点用于 OTA 更新引导）
2. **片库顶栏与工具条**（`CatalogScreen.kt`）：
   - 三段极简顶栏：左 `e·`（切源旋转 360°） / 中 `F░░K`（随机快播） / 右 `GridView`（4 宫格栏目，选中态带酒红圆点）。
   - 紧凑条：片源胶囊 + 栏目胶囊 + `Tune` 筛选（底部抽屉含 `V1SortMode` 热度/最新/评分 与 `V1QualityFilter` 全部画质/仅看 4K）。
3. **详情页操作栏**（`DetailScreen.kt`）：
   - 真实三键组合：`[立即播放 / 续播 (weight 1f)]` + `[42×42 SwapHoriz 换源按钮带健康绿点]` + `[42×42 Bookmark/BookmarkBorder 书签收藏]`（收藏附带星芒粒子与邻键微推联动）。
   - 简介卡片平滑展开/收起；选集网格附带音柱动画与邻键波纹微推。
4. **播放页 OSD**（`DualTrackPlayerScreen.kt`）：
   - 顶栏：`ArrowBack` + 标题/线路 + `Bookmark` 书签 + `PictureInPictureAlt` 小窗 + `Settings` 面板。
   - 居中：纯矢量无底圈播放/暂停键；底部进度条与 `ContextDrawerSheet`（线路/倍速）。
5. **设置页与更新提示**（`SettingsAndSourceScreens.kt`）：
   - 双段滑块：`片源管理` | `通用设置`。
   - 更新引导：有新版本时在底部 `设置` Tab 图标右上角显示呼吸小红点，设置页「检查应用更新」行同步显示版本角标，点击弹出 OTA 升级弹窗；下载完成后平滑消除小红点。

---

## 三、主题色基线（DualTrackTheme）

- **极夜深色**：`bgBase #090A0B` / `bgCard #16161A` / `bgPanel #222228` / `borderSubtle #2A2A34` / `textPrimary #F3F4F6` / `textSecondary #9CA3AF`
- **纸墨浅色**：`bgBase #F6F6F4` / `bgCard #FFFFFF` / `bgPanel #EEEEEC` / `borderSubtle #E2E3E8` / `textPrimary #14161A` / `textSecondary #525866`
- **品牌强调色**：酒红 `#E11D48`（悬浮/按下 `#BE123C`），配合状态色（`ok #10B981` / `warn #F59E0B` / `danger #EF4444`），全站统一 `1dp` 细描边、去套框。

---

## 四、迭代记录

### v2.7.6（`versionCode = 258`）— 物理动效精修与悬浮小窗常驻
1. **详情页播放键 → 播放页流体胶囊形变**：动效皮肤下播放键采用 `999.dp` 胶囊形态，打开/关闭播放页使用高阻尼流体曲线 `FluidMorphEasing (0.18, 0.94, 0.24, 1)` 完成尺寸与圆角无缝形变。
2. **电影墙 → 详情页共享元素无缝展开**：点击 `PosterCard` 记录真实屏幕坐标，底层 4-Tab 主壳同步做连续景深缩放（`1.0 → 0.935` + 圆角退让），详情页容器从卡片锚点平滑展开与收合。
3. **所有抽屉类阻尼弹性与速度吸附**：新增 `SkinDampedBottomSheet` 替换筛选、播放设置/线路/选集与直播选台底部抽屉，支持实时跟手拖拽、越界非线性橡皮筋回弹及按手势速度 `vy` 自动计算吸附锚点（满展开 / 半展开 / 收起）；左右侧订阅源与栏目抽屉同步接入越界阻尼与速度吸附。
4. **瀑布流物理弹簧交错入场**：新增 `Modifier.skinWaterfallStagger`，接入片库网格与短视频双列瀑布流（`LazyVerticalStaggeredGrid`），每个子项阶梯延迟并带微弱向上过冲弹性滑入。
5. **全站按钮 `0.96` 弹性微缩与深度内阴影**：`skinBounceClickable` / `bounceClickable` 统一升级为 `0.96` 按压压缩 + 双主题校准的深度内阴影 + 松手 `TactileReboundSpring` 轻微超调回弹。
6. **悬浮小窗跨详情页常驻与原地切播**：`DualTrackUiState` 拆分独立的 `playingDetail`，进入其他影片详情页时不再中断小窗播放；小窗状态下点播其他影片直接留在悬浮小窗内切换播放，仅在手动关闭或展开全屏时退出小窗。
