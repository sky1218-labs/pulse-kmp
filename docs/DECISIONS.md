# DECISIONS — 選型記錄

這裡只記現行做法和理由。查證以官方文件優先；沒實測就不寫數字。條目編號被程式註解引用，不要改號、不要重排
。

紅線先講：套件名 `dev.pulse.kmp` 和 release 簽名不可換，換了就不能覆蓋升級。`library.json` 等 schema 只
加欄位、給預設值，不刪不改義。minSdk 是 24，API 26+ 的呼叫都要 SDK 守衛，lint `NewApi` 要乾淨。

## (a) 播放核心：Media3 ExoPlayer + MediaSessionService

用官方標準：ExoPlayer 放進 MediaSessionService，通知、鎖屏、藍牙都交給 Media3。不用 MediaLibraryService
（那是給 Android Auto 瀏覽媒體庫的，之後真要支援再升級）；不自寫 Service + MediaPlayer，focus、noisy、通
知、resumption 全要自己扛，還容易踩新版限制。

- ExoPlayer 要開 `handleAudioFocus=true`、`setHandleAudioBecomingNoisy(true)`、`WAKE_MODE_LOCAL`。這三個
  預設都關，最容易漏。
- Manifest 宣告 `foregroundServiceType="mediaPlayback"` 和對應權限。
- 有 playback resumption：服務被回收或重開機後，系統 UI／藍牙能重啟最後佇列和位置。佇列先用
  PlaybackStore 的即時佇列，沒有就從 `library.json` + `playback-state.json` 重建。
- `@OptIn(UnstableApi::class)` 只用在 `PulsePlaybackService` 和 `PlaybackStore`。Media3 session API 本身
  就標 UnstableApi，沒有 stable 替代品，官方範例也是這樣寫。

OEM 殺背景、resumption 成功率沒實測，要靠實機驗（鎖屏、拔耳機、來電、藍牙斷線、重開機）。

來源：https://developer.android.com/media/media3/session/background-playback

## (b) 本地音樂掃描：MediaStore 主路徑 + 資料夾遞迴

主路徑是 MediaStore 查詢。元資料系統已經抽好，不用逐檔解析；資料夾遞迴補漏（未索引的副檔名、`.nomedia`）
。權限宣告 `READ_MEDIA_AUDIO` + `READ_EXTERNAL_STORAGE`（maxSdkVersion=32）。後來 (g) 把流程改成自動掃描
，這條的選型理由仍成立。

不改 SAF：監控資料夾以路徑儲存，改 SAF 會讓既有設定失效，播放 URI 也要全改，代價太大。Pulse 從 GitHub 發
APK，不上 Play，全檔案存取的政策風險不適用；哪天要上 Play，就得拿掉全檔案存取、補漏改 SAF 批次查詢，再加
`getVersion()` + `GENERATION_MODIFIED` 增量掃描（API 30+，24–29 退回 DATE_MODIFIED）。

效能只有第三方量級參考（千首約 300ms、萬首約 3s，裝置未註明），實機未測，別當保證。

來源：https://developer.android.com/training/data-storage/shared/media

## (c) 資料層：JSON 文件（不換 Room/SQLDelight）

現在不換 DB。單使用者、幾百到幾千首、無同步、無多程序存取，用不到 Room 的 partial update 和關聯查詢。先
換只是預付成本：KSP、schema、importer、migration 測試、備份格式全要跟著改。

- 寫入用 temp 檔 + rename，原子寫入。
- 高頻小資料拆檔，播放狀態存 `playback-state.json`（見 (f)），位置後來再拆去 SQLite（見 (m)）。
- 有 `schemaVersion`（預設 1，舊檔沒這鍵也解成 1），解碼用 ignoreUnknownKeys，新舊格式互讀。schema 只加不
  刪。

什麼時候重談：量測到 JSON 讀寫有感延遲、需要 FTS 或多維統計、歌庫大到全量載入不行、出現多程序／同步需求
。真要換，首選 Room stable，不跟 alpha。

## (d) Compose 列表與圖片效能

- LazyColumn 用 track id 當 stable key。列表是同質列，contentType 收益小，不加。
- 封面平均色在 IO 執行緒算並快取，不在主執行緒取色。
- 封面快取有上限：解碼長邊壓到 ≤512px，LRU 以總 bytes（32MB）淘汰。以前是無上限 map 存全尺寸圖，大歌庫有
  OOM 風險。
- 不引入 Coil：它沒有內嵌封面 Fetcher，抽取邏輯還是要自備，遷移收益不值得一個新依賴。封面來源改成檔案／
  URL 再評估。
- 進度隔離：父層只觀察 (playing, currentId, ended)，進度條和時間標籤拆成 `PlayerProgress` 自己 collect
  snapshot。500ms 的位置 tick 只重組那一小段，不重組整頁。這是紅線，後面的功能都不能破壞（見 (v)、(ag)）
  。

捲動幀率、recomposition 次數未實測，待實機用 Layout Inspector 看。

## (e) 睡眠定時：服務內計時為主、AlarmManager 為備援

主機制是服務內的 HandlerThread（pulse-sleep），5 秒步進重查，到期用 `player.volume` 淡出。播放中前景服務
本來就在跑，計時跟播放同生命週期最單純，官方也建議 app 生命週期內計時用 Handler。

AlarmManager 只作程序被殺後的重啟備援，deadline 持久化在 SharedPreferences。注意：`setAlarmClock` 也需要
SCHEDULE_EXACT_ALARM，沒權限會丟 SecurityException。現行降級鏈是 setAlarmClock →
setExactAndAllowWhileIdle（有權限時）→ setAndAllowWhileIdle，靠 try/catch 降級，不要拆掉。不宣告
USE_EXACT_ALARM，Pulse 不是鬧鐘 app，資格不符。WorkManager 不準時，不用。

淡出用 `player.volume`，不用 `AudioManager.setStreamVolume`：後者影響全系統，Android 17 背景音訊強化下也
受限。各 OEM 的存活與計時誤差、淡出聽感未實測。

## (f) 播放進度存檔：拆小檔 + 事件驅動 + 低頻快照

播放狀態（positions、lastQueueIds、lastCurrentId、lastPositionMs）拆到獨立小檔 `playback-state.json`，原
子寫入。高頻更新只寫小檔，成本跟歌庫大小脫鉤；不要再讓進度 tick 觸發整份 `library.json` 重寫。

存檔時機：500ms snapshot 迴圈和玩家事件（play/pause、換歌、seek）都會觸發，5 秒節流封頂，最壞遺失約 5 秒
。`library.json` 保留 positions/last* 當備援，下次歌庫存檔時同步最新值；載入時以 `playback-state.json` 覆
蓋。位置的權威後來移到 SQLite，見 (m)；外部切歌的強制存檔見 (af)。

## 工具鏈與 UI 庫（摘要，詳見 docs/VERSIONS.md）

- 版本全部 exact pin 最新 stable，version catalog + lockfile 鎖版，release 路徑不用 alpha/beta/rc。AGP
  全域最新版若超出 JetBrains KMP 相容表，未驗證就不採用。
- 玻璃模糊用 Haze：Compose 官方 backdrop blur 要 API 31+ 的 RenderEffect，沒有跨版本一致方案。Haze 只用在
  MiniPlayer 一處，且有守門（見 (n)、(p)）。
- 不引入 Coil、Room、SQLDelight、Navigation，理由見 (c)(d)(j)。
- minSdk 24。API 26+ 呼叫一律加 SDK 守衛。

## (g) 自動掃描 + 自動授權（1.0.1，取代 (b) 的資料夾流程）

不用使用者選資料夾。首次打開自動跳 `READ_MEDIA_AUDIO` 權限框，授權後單一 MediaStore 索引查詢掃全機音樂（
IS_MUSIC 過濾）。啟動、回前景、ContentObserver 都會觸發自動更新，20 秒節流。手動「重新掃描」留著，在音樂
庫狀態頁。

MANAGE_EXTERNAL_STORAGE 和全檔案存取流程已移除：MediaStore 路徑不需要它，權限越少越好，也沒了 Play 政策風
險。代價是 MediaStore 沒索引的檔案（例如 `.nomedia` 目錄）掃不到，記在這裡；真有需要再用 SAF 補漏。

空結果保護：查詢回空、但歌庫非空時不合併。權限被撤或 provider 異常時，不能把歌庫清空。這條有單元測試守著
。

## (h) 播放頁空白修復 + minify 回歸（1.0.1）

點歌後播放頁全黑，只剩中央一條「—」。根因：服務還在綁定、播放器還沒建好時，`PlaybackStore.snapshot()` 回
空 snapshot，`currentTrack` 是 null，PlayerScreen 的 null 分支只畫一個「—」。

修法：ViewModel 加 `selectedTrack`，點歌當下同步設定，畫面先渲染它；snapshot 在 player 為 null 時回報
pendingQueue 的目標曲目；`playTrack` 會重試 MediaController 連線；無曲目狀態改成完整佔位畫面。任何狀態都
不該空白。

minify 和 shrinkResources 開著，proguard-rules 用官方規則。紅線：發布前 CI 模擬器驗證必須跑在壓縮後的簽
名 release APK 上（安裝、啟動、程序存活、logcat 無 FATAL、點歌進播放頁），沒這個證據不發布壓縮版。

## (i) 播放鏈修復：MediaStore content URI + 錯誤可見（1.0.1）

點歌播不出來，兩個問題。一是播放 URI 是檔案路徑組的 `file://`，scoped storage 下讀別人的媒體可能被拒（
EACCES）。改用 `_ID` 組 content URI（`content://media/external/audio/media/<id>`），`READ_MEDIA_AUDIO` 保
證可讀，這也是成熟播放器的正規做法。二是 `onPlayerError` 把錯誤吞了，使用者只看到沒反應。現在記錄
errorCodeName + message，經 `PlaybackSnapshot.error` 顯示在播放頁，開始播放時清除。

- `Track` 加 `contentUri`（additive，預設 ""），`playableUri` 優先用它，沒值退回路徑。舊資料下次自動掃描
  補齊；ScanMerge 用 fresh 列覆寫，id/favorite/addedAt 保留。
- 播放佇列、resumption、封面擷取都改用 playableUri。
- 維持同程序 PlaybackStore 直接控制，不改純 MediaController：服務和 UI 同程序，MediaSession 託管同一個
  ExoPlayer 給通知/鎖屏/藍牙，已經符合官方架構。改動面大，又沒證據說雙路徑是斷點，不動。
- CI 驗證門檻：點播後 `dumpsys media_session` 要看到 state=3（PLAYING）且 position 前進、logcat 無
  PlaybackException、媒體通知存在，任一失敗就紅燈。

### (i-2) 播放斷點的真正根因（2026-12-02 CI 證據修正）

(i) 推測的 content URI 不是主因。真正根因：Manifest 的 service action 少了「3」，寫成
`androidx.media.session.MediaSessionService`。正確字串是
**`androidx.media3.session.MediaSessionService`**，一個字都不能差。寫錯時 SessionToken 永遠解析失敗，
MediaController 連不上，service 從不啟動，佇列停在 pending，結果就是無聲、位置 0、還沒錯誤提示。

修好後 CI 證據齊全：service created、MediaController connected、state=PLAYING、position 前進、媒體通知出
現。content URI 改動保留，定位是強化，不是根因修復。

## (j) 切頁卡頓修復（1.0.1）

三個卡頓來源，逐一處理：MiniPlayer 的 Haze 模糊在轉場每一幀重跑 RenderEffect，轉場期間（280ms）停用 blur
，只留 glass 填充；AnimatedContent 預設 SizeTransform 會動畫化全屏 bounds，停用 size 動畫，只做
slide/fade；Player 頁氛圍色延後到轉場結束才算。

不遷移 Navigation Compose：只有 6 個目的地、無 deep link，SaveableStateHolder 已保存各頁捲動狀態，遷移風
險大於收益。動畫參數維持設計 token（280ms ease-out）。轉場不重疊的後續修法見 (n)。

## (k) UI 對照 Flutter 原版 + 精準跳轉（1.0.1）

版式和互動以 Flutter 原版（pulse-orig）為準，視覺 token 用新設計。

- 睡眠定時照原版重寫：Dialog、預設格（15/30/45 分、1/2 時、播完這首）、自訂時間滾輪（LazyColumn + snap）
  。
- 播放頁補「跳轉到時間」：`TimeSeek`（shared，解析/夾值/格式化，有測試）+ TimeJumpDialog，進度列右側
  timer 按鈕開啟。
- 設定頁分區和開關對齊原版（darkMode、autoResume、resumePlaybackOnTrackTap、navigateToPlayerOnResume），
  預設值照原版。唯一差異：darkMode 是三態（null = 跟隨系統），原版是 bool 預設 true；避免升級後被強制深色
  ，刻意這樣取捨。
- 首頁、列表、播放清單結構與原版一致，沒發現版式級差異。

## (l) 超長音檔（40–50 小時）流暢播放（1.0.1）

ExoPlayer 是漸進讀取，不整檔載入；本專案也沒有整檔讀取路徑（封面只讀 embedded picture）。緩衝用
DefaultLoadControl 的本地播放預設，不自訂。Seek 維持預設 extractor 行為：FLAG_ENABLE_INDEX_SEEKING 會掃
過檔案大部分，對 40–50 小時檔案不可用，不要開。加了 SeekParameters.EXACT，讓精準跳轉和位置還原在長檔也落
在指定毫秒。

- 位置和長度全程 Long 毫秒。50 小時 = 180,000,000 ms，離 Long 上限很遠。formatDuration 用 Long 運算輸出
  `h:mm:ss`，不以 24 小時 wrap。
- UI Slider 是 Float，180M ms 處解析度約 16ms，拖曳落點誤差≤16ms 可接受；精準跳轉走 Long 路徑，不受影響
  。
- 驗證用等效方法：CI 跑 2 小時 WAV 全鏈路，50 小時的位置解析/夾值/格式化用單元測試。沒實播過 40–50 小時
  檔案；無 Xing 的 VBR MP3 seek 依 CBR 假設，可能有秒級偏差，這點要知道。

## (m) 播放位置改存 SQLite（1.0.2，取代 playback-state.json 的位置權威）

位置改存框架內建 SQLite（`PositionStore`），零依賴、零 APK 增量。需求只有一張表、四個操作，SQLDelight 和
Room 都太重。表數或查詢複雜度長大再評估 SQLDelight。

- Schema v1：`playback_position(track_id TEXT PK, position_ms INTEGER, updated_at INTEGER)`，track_id 沿
  用 Scanner 的 SHA-256 路徑雜湊（= `Track.id`）。升級只加不刪（additive-only）。覆蓋升級靠同套件名 + 同
  簽名，簽名不可換，資料才不會丟。
- 權威劃分：位置以 SQLite 為準，單列 upsert；near-end/播完就 DELETE 該列。`playback-state.json` 只存
  session（lastQueue/lastCurrent/lastPosition），positions 欄位寫空，避免雙寫不一致。`library.json` 的
  positions 只是遷移備援。
- 遷移：首次啟動 SQLite 為空時，把 playback-state.json（主）和 library.json（備援）的 positions 每首取較
  大值合併匯入一次（`ResumeLogic.mergePositions`，有測試）。JSON 原檔不動，留作備份。舊檔不存在或損壞就
  跳過遷移。
- 續播規則不變：resume guard、強制存檔點（暫停/切歌/seek/退背景/onCleared）、有存就續播、剩 ≤1s 清除。只
  是落點從整檔重寫變單列 upsert/DELETE。guard 的由來：service 未綁定時 snapshot 回 pending 佔位（
  position=0），無條件存檔會洗掉續播位置，所以用 `playerBound` 標記擋下。零永遠不能覆寫已存位置。

## (n) 切頁不重疊 + Apple 感轉場與玻璃性能（1.0.2）

轉場時新舊兩頁同時渲染，舊頁只滑出 1/4 寬又交叉 fade，頁面本身沒不透明底色，文字就疊在一起。修法：每頁加
不透明 `palette.bg` 底，轉場改全寬滑動，移除 fade 交叉。只動 transform（draw-phase），不逐幀重跑
layout/composition。SizeTransform 關閉、轉場暫停 MiniPlayer 模糊，維持 (j) 的做法。

玻璃守門：API<31 或轉場期間用不透明 glass-token 填色，模糊半徑固定 20dp，同時模糊層 ≤1（只有 MiniPlayer
）。特效和性能衝突時性能優先，彈窗用不透明中性面，不用模糊玻璃。

## (o) 調色盤與共用 UI 元件（1.0.2）

色票以 `docs/COLOR_PALETTE.md` 為準（Geist 中性色階 + M3 角色映射 + Apple base/elevated，WCAG AA 實測過
）。全 App 共用元件在 `Components.kt`：`PulseSlider`、`PulseTextField`、`PulseSwitch`、`PulseSortDialog`
、`TrackMenuHost`、`PulseSpeedChips`。同類 UI 只寫一份，不要在各頁面複製。拖拉排序用
`sh.calvin.reorderable` 3.1.0，理由見 (p)。視覺數值全走 `PulseTokens.kt`，不寫死 hex 和間距。

## (p) 原生優先與體積原則（1.0.2 起）

新需求先找 Android/Compose/Media3 原生或官方 API。原生做不到或明顯更差，才加第三方庫，並在這裡寫理由和體
積代價。每版回報 APK 大小變化。

- reorderable 3.1.0（保留）：拖拉排序的社群標準小庫；官方 dragAndDrop 手刻有首項手勢取消等已知坑。
- Haze 2.1.0（保留）：MiniPlayer 玻璃質感，Compose 無原生 backdrop blur。已守門：API≥31、轉場暫停、單一模
  糊層。
- material-icons-extended（保留）：體積大，但全 App 圖示靠它，R8 會移除未用圖示。改 core-only 要逐一換缺
  失圖示，風險大於收益，不動。
- SQLite 用框架內建，零增量（見 (m)）。其餘依賴都是官方/必要且全數使用中，沒有未用依賴可移除。

## (q) 播放進度條改版（1.0.3）

M3 預設 Slider 粗軌道加高拇指，太醜。播放頁進度條改細線（`PulseSeekBar`）：軌道 3dp、拖動時 5dp；拇指
10dp 圓、拖動時 16dp 加 30dp 半透明光暈；左右留白比控制列短；時間標籤小字灰色。觸控高度維持 48dp，只有視
覺變細。顏色走既有 token，幾何值在 `PulseTokens` 的 Seek* 系列。

實作不用 M3 Slider 自訂 thumb/track：value-based 已被官方 deprecated，state-based 簽名跨版漂移，踩過。用
Compose foundation 手勢（`awaitEachGesture`）自繪，零新增依賴，commit-on-release 語意不變（拖動看草稿、
放開才提交），無障礙用 semantics 補齊（progressBarRangeInfo + setProgress）。手勢取消只重置視覺、不提交
。

## (r) 全 App 滑桿統一細線樣式（1.0.4）

所有滑桿都改成進度條的細線樣式，不只播放頁。手勢和繪製核心抽成私有 `PulseThinSlider`，`PulseSeekBar` 和
`PulseSlider` 都是薄包裝，共用一份實作。視覺和 Seek* token 全 App 一致。

`PulseSlider` 對外簽名不變，呼叫點零改動，數值語意和步進照舊（音量即時生效；速度、設定頁滑桿量化草稿、放
開提交）。`enabled=false` 時不掛手勢、填充色改 textFaint、semantics 的 setProgress 回 false。M3 Slider
import 已移除，零新增依賴。

## (s) 收藏入口、通知權限、播放頁精簡、選單改版（1.0.5）

- 收藏：愛心旗標本來就持久化，缺的是入口。播放清單頁加置頂「最愛」卡 → FavoritesScreen。切換/篩選邏輯在
  shared `Favorites`，有測試。
- 通知：`POST_NOTIFICATIONS` 只宣告未請求，Android 13+ 會靜默抑制媒體通知；CI 預授權把 bug 遮住了。現在
  首次啟動請求（順序和旗標規則見 (t)），設定頁有通知播放控制列。CI 不再預授權，改驗證權限框真的出現並點
  允許。gate 不准用預授權遮問題。
- 播放頁：移除隨機/循環/佇列 icon。隨機和循環搬到設定頁播放區；佇列清單檢視移除，但佇列本身仍驅動上下首
  和自動下一首。愛心移到標題列右側。速度入口改主控制下方置中的倍速膠囊，點開 SpeedDialog（單行 chips + 滑
  桿，即時生效並保存）。
- 選單：音樂庫 ⋯ 和播放清單卡片 ⋮ 改錨定按鈕的 DropdownMenu，不再用單項大彈窗。清空音樂庫紅字、二次確認
  ，寫明清清單/歌單/進度、音檔不刪。TrackMenuHost 是多項選單，維持對話框。
- 搜尋嚴格化：查詢以空白分詞，每個關鍵字都要是 title/displayTitle/artist/album/檔名任一欄位的不分大小寫子
  字串（AND），不做模糊比對。邏輯在 shared `TrackSearch`，有測試。無結果顯示「找不到『關鍵字』」。
- 通知媒體控制：用 Media3 預設通知 provider，不手刻 Notification.Builder（會和 Android 13+ 系統媒體控制打
  架）。封面靠 metadata.artworkUri 設音檔 URI，session 的 EmbeddedArtworkBitmapLoader 抽內嵌封面（≤512px
  ）。自訂命令三個：愛心切換收藏、快進、快退（秒數讀設定），經 `CommandButton` + `SessionCommand` +
  setMediaButtonPreferences，圖示用官方 `ICON_HEART_FILLED/UNFILLED` 等常數。五按鈕上限下可見的是播放/暫
  停、上一首、下一首、愛心、快進；快退在顯示更多按鈕的介面出現。ExoPlayer 的 seek increment 同步設定秒數
  ，耳機等控制器行為一致。
- 通知沒出現的真根因：覆寫已棄用的 `onConnect` 再衍生命令集，把 Media3 的 NOT_IMPLEMENTED 標記弄丟，所有
  控制器（包括通知控制器）都拿到空命令集，通知永遠不發。修法是覆寫 `onConnectAsync`，以 super 的預設結果
  為基礎，移除 `COMMAND_SET_SPEED_AND_PITCH`，加入三個自訂命令。不要再覆寫 `onConnect`。另外服務 onCreate
  明確安裝 DefaultMediaNotificationProvider，連接時同時 startService，不只 bind。CI 檢查通知要比對
  NotificationRecord + pkg，不能只 grep 套件名（會假陽性）。

來源：https://developer.android.com/media/media3/session

## (t) 權限自動請求：依序跳框、旗標改在結果寫入（1.0.6）

舊寫法三個脆弱點：旗標在 launch 前就寫入，框沒真的出現就永遠不再問；音訊和通知兩個權限框同一個 onCreate
背靠背 launch，系統同時只能顯示一個，第二次可能被丟棄；拒絕後 App 內沒有再請求路徑。CI 預授權音訊權限，
看不到這個衝突。

現行規則，順序不可亂：

- 先請求音訊權限，通知請求串在音訊結果回呼之後。音訊已授權時直接請求通知。啟動請求延到 decorView post 後
  （首幀已上）才觸發。
- 「已請求」旗標在結果回呼才寫入，不在 launch 前。用新鍵 `notificationPermissionAskedV2`，舊鍵刻意忽略，
  讓升級用戶恰好被自動問一次。
- 決策邏輯在 `PermissionPolicy` 純函數，有測試（全新安裝、升級、拒絕一次、永久拒絕、API<33 不問）。
- 設定頁「通知播放控制」列：還能跳框就直接再請求，永久拒絕才跳系統設定。音樂庫重新授權入口同理。拒絕後不
  要每次啟動重跳。
- 授權後立即生效：結果回呼和 onResume 偵測到授權轉變時，經 `PlaybackStore.requestNotificationRefresh()`
  重發媒體通知，不用重開 App。

## (u) 性能盤點與優化（1.0.6）

原則：流暢優先但不浪費，背景播放不做無謂工作。主要熱點是 AppViewModel 快照迴圈永遠在跑，App 在背景、螢幕
關閉聽有聲書時還每秒喚醒兩次，更新沒人看的 UI 狀態。

修法：快照迴圈分前景/背景（MainActivity onStart/onStop 設定 `uiForeground`）。前景 500ms（播放中）/2s（暫
停）；背景 10 秒一 tick，快照刷新和位置存檔照跑，只是變慢。事件驅動的強制存檔（暫停/seek/切歌/onStop）不
變，硬殺程序最壞遺失約 10 秒。

其餘盤點結論維持：進度隔離、封面背景解碼 + LRU + 降採樣、氛圍色延後到轉場後、Haze 只用 MiniPlayer 且轉場
暫停、自動掃描 20 秒節流 + observer debounce。量測在 CI 模擬器做，數字只供同環境前後對照，不代表實機流暢
度和耗電。

## (v) 睡眠定時倒數顯示（1.0.7）

倒數文字以前算一次就不動了：進度隔離讓外層畫面幾乎不重組，`deadline - now` 只在重組時算，顯示的是靜態值
。

修法：shared `SleepRemaining`（remainingMs/isActive/format，有測試）+ 葉子元件 `SleepRemainingText`，內
部每秒 tick 只更新那一行字。顯示三處：播放頁頁首 Bedtime icon 旁、音量卡下方、睡眠對話框副標。播完這首模
式顯示狀態文字，不顯示假倒數。

紅線：tick 只是顯示，不驅動定時。實際倒數、淡出、停止仍在播放服務/alarm，UI timer 不能接管背景計時。到期
format 回 null，標籤自動消失。

## (w) 全 App 觸覺回饋（1.0.8）

所有可互動元素都要有輕微震動，輕、短、克制。用 Compose 官方 `LocalHapticFeedback` + `HapticFeedbackType`
，經 View 路徑送出，自動尊重系統觸覺設定，不需 VIBRATE 權限。不要再用原始 `Vibrator.vibrate()` 手刻，繞過
系統設定又只有一種強度。零新增依賴。

- 語意分級在 shared `HapticPolicy`（有測試）：TAP、TOGGLE_ON/OFF、LONG_PRESS、SLIDER_TICK、
  SLIDER_RELEASE、CONFIRM、REJECT、DRAG_START/END，對映官方常數。
- 集中在 `rememberPulseHaptics()` 一個 helper。共用元件內建觸覺，畫面層按鈕補語意呼叫，不散寫。後來 (ai)
  把這件事收斂成元件預設行為，呼叫點不再手寫。
- 克制：滑桿只在抓起和放開震，不連續；清單捲動不震；滾輪跨格才 detent；同一次互動只震一次。
- 設定頁「觸覺回饋」開關（`hapticsEnabled`，預設開，additive schema），關閉後全 App 不震。打開開關那一下
  用 force 給確認震動（點按當下仍是關閉狀態）。
- 模擬器驗不了手感，CI 以程式碼路徑和開關 UI 為證，手感待實機。

## (x) 排序方向（升序/降序）三處對話框一致（1.0.8）

三處排序對話框（音樂庫、播放清單列表、歌單內曲目）共用 `PulseSortDialog`，全部顯示方向切換，選中態中性色
。方向都持久化：`librarySortDir`、`playlistSortDir`、`playlistTrackSortDir`（additive，預設 asc）。排序
邏輯本身不變（desc = 反轉），有測試覆蓋雙向和反轉不變量。

歌單內曲目排序是「一次性重排」：點選當下把手動順序改寫成排序結果，之後不自動再排。方向設定只決定對話框開
啟時的預設方向，不參與持續排序，所以手動拖曳順序永遠不會被方向設定覆蓋。

## (y) 更新對話框 Markdown 渲染 + Release 內容完整化（1.0.8）

更新內容要完整呈現，不截斷摘要。以前對話框把 Release body `take(600)` 純文字顯示，workflow 的 body 還是
靜態模板，App 抓到的根本不是該版變更。

不引入 Markdown 函式庫：只渲染自家 Release notes，帶解析器依賴太重。自寫輕量解析器（shared `Markdown`，
有測試）支援標題、段落、清單、引言、圍欄程式碼、分隔線，inline 粗體/斜體/刪除線/行內程式碼/連結；認不出
的標記保持原文，內容不遺失。Android 側 `MarkdownView` 用 AnnotatedString 渲染，連結可點。

對話框改可捲動（上限 420dp）顯示全文。Release workflow 從 CHANGELOG.md 抽該 tag 的完整段落當 body（
`body_path`），所以 CHANGELOG 每版都要寫好。舊 Release 的 body 不回溯修改。

## (z) 註解清理（1.0.8）

程式碼只留必要註解：非顯而易見的決策理由、已知坑警告、複雜邏輯說明、公開 API 文件。重述程式碼、過時敘事
、版本標記（「v1.0.x 加入」）清掉。Kotlin 註解 1,268 → 304 行。CI 腳本只清版本標記，gate 理由保留。歷史
敘事由本文件承擔，註解只留「為什麼」和「坑」。清理時驗證過：剝除註解後程式碼逐行相同。

## (aa) 文件盤點與維護手冊（2026-12-04，純文件、無版號）

過時文件更新或標明已取代，不刪歷史決策（2026-12-25 再整理：legacy 的 UI/UI_AUDIT/
KMP_BEST_PRACTICES/CI_SPEED 已刪，內容併入 MAINTENANCE/DECISIONS；色彩以
COLOR_PALETTE/PulseTokens 為準）；
`AGENTS.md` 補原生優先、註解政策、文件同步、驗證標準和發布規則（commit 疊加不 squash、不刪舊 Release/tag
，除非用戶明說）。

新增 `docs/MAINTENANCE.md`：文件地圖、專案結構、建置/測試、發布檢查清單（版號、CHANGELOG、CI/Release、簽
名與覆蓋升級）、常見問題排除、依賴升級規則、待實機確認清單。動手前先讀它。

## (ab) CI 速度與穩定性修復（2026-12-04，純 CI/文件、無版號）

CI 慢的主因是 launch-test：SDK 下載、簽名 release 建置、模擬器冷開機加腳本。冷開機索引負載還會讓 Pixel
Launcher 連續 ANR，對話框蓋住畫面，gate 找不到權限框和測試曲目就失敗。這是模擬器基礎設施問題，不是 App
的錯。

修法只動基礎設施和等待方式，gate 一個不少：

- AVD snapshot 快取：cache 存 AVD 和 adb 設定，正式跑從 snapshot 恢復，跳過首次開機索引風暴。snapshot 生
  成前要等 boot 完成加 45 秒讓索引/dexopt 排空，太早存恢復後還是 ANR。
- SDK 快取：目錄已存在就跳過 sdkmanager 下載。還原路徑有權限坑，用 home 目錄 staging + symlink 連入
  ANDROID_HOME。
- build job 合併 gradle 呼叫，省 JVM 啟動開銷，fail-fast 不變。
- launch-test.sh：UI dump 改單次 round trip；等正面訊號改輪詢，不用固定 sleep；開機後等系統穩定；ANR 連
  續 dismiss 3 次後 force-stop launcher（系統 App，不是受測 App）。量測間隔和「無對話框」缺席檢查的 dwell
  不動，gate 語意不變。
- 不加自動重試。先修根因；重試只准用在已證明的基礎設施 flake，且要記錄。

ANR flake 大幅降低但無法證明歸零。失敗先看 log 是不是基礎設施 flake，再決定重跑，不要直接放寬 gate。

## (ac) CI 第二輪加速 + Actions 快取整理（2026-12-04，純 CI/文件、無版號）

快取曾經 27 份、9.78 GB，逼近 10 GB 上限。原則：key 穩定複用，不要每 run 新建；gate 一個不少，不靠跳過測
試換速度。

- 移除自訂 gradle-build-cache actions/cache，只留 setup-gradle 內建快取。兩者存同一目錄，自訂那份
  exact-key 永遠命中、永不回存，純重複。移除後 FROM-CACHE 不變，實證過。
- launch-test 拆兩個並行 job：`launch-core`（播放/睡眠/續播/長檔）和 `launch-ui`（轉場/通知/收藏/排序/觸
  覺/權限），共用 `ci/launch-common.sh`，gate 逐行搬移、數量核對一致。release APK 由 build job 一次建好用
  artifact 傳，launch job 不跑 Gradle、不寫 Gradle 快取。非主要 job 快取唯讀（`cache-read-only: true`）。
- Release workflow 拆 test/build/publish，test 與 build 並行，publish 等兩者。workflow_dispatch 是
  dry-run，publish 以 tag ref 把關，不會誤發。
- 快取清理刪掉被取代和未被還原的條目。之後靠 7 天未用淘汰 + LRU 自然收斂；SDK/AVD 用固定 key，Gradle 類
  交給 setup-gradle。
- 已知坑：release 的 key alias secret 名是 `ANDROID_KEY_ALIAS`，寫錯會產出未簽名 APK，apksigner 驗證失敗
  。簽名驗證不能拿掉。

## (ad) 觸覺回饋全覆蓋盤點補齊（1.0.9）

逐頁盤點後，缺震動的只有 5 處對話框次要按鈕（各處「關閉」、刪檔確認「取消」、更新對話框「稍後」），全補
`haptics.tap()`。設定開關關閉時全 App 不震的 gating 不變。disabled 按鈕不可點，不震是正確的。這次是補漏
；(ai) 之後改成元件預設 + 架構測試防漏，不再靠盤點。

## (ae) 首頁頂部區塊改為隨列表捲動收起（1.0.9）

首頁頂部以前固定不動，可見歌曲太少。整頁改單一 LazyColumn，頂部區塊（標題、更新提示、動作按鈕、搜尋、最
近新增）變成列表 item 隨捲動收起，往上滑找回。計數/最愛/排序列用 `stickyHeader` 黏在頂部，只佔一列，背景用
palette.bg 不透明，列不會透出。空歌庫/無結果狀態是列表內的固定高度 item。零新增依賴。

來源：https://developer.android.com/develop/ui/compose/lists

## (af) 位置記錄策略檢視 + 外部切歌強制存檔（1.0.9）

通知欄切下一首，上一首位置沒被記錄，切回來進度消失。根因兩個：App 內切歌會先強制存檔，但通知欄/鎖屏/耳機
經 MediaSession 直接呼叫 ExoPlayer，繞過 ViewModel，舊曲目位置只剩週期存檔（背景最壞約 10 秒舊）；更糟的
是切回舊曲目從 0 播，週期存檔把已存位置覆寫成約 0，續播點消失。

現行策略不變的部分：事件驅動為主（暫停、seek 後 350ms、App 內切歌前、onStop、onCleared 同步 flush），週
期為輔（前景 500ms tick、背景 10 秒 tick、存檔 5 秒節流封頂），寫入走 Dispatchers.IO 單列 upsert，恢復走
resumePositionMs + guard。

補上的路徑：

- 服務層 `onPositionDiscontinuity`：任何控制器的切歌或自動播完，都把舊曲目位置經
  `PlaybackStore.persistOutgoingPosition` 橋強制存檔；`onIsPlayingChanged(false)`（外部暫停）同樣強制存
  檔。所有切歌路徑切換前都要存，沒有例外。
- 橋只寫 positions（SQLite + in-memory map），不碰 session state。UI 不在時橋為 null，PlaybackStore 直接
  寫 PositionStore（專用 HandlerThread），規則相同。
- `ResumeLogic.outgoingAction`（有測試）：ended/near-end → CLEAR、position≤0 → SKIP、其餘 → SAVE。零永遠
  不覆寫已存位置，`persistPlaybackProgress` 也不把 ≤0 寫進 map。
- refreshSnapshot 發現 currentId 改變（外部切歌）時，以該曲目已存位置 arm resume guard：切回舊曲目從 0
  播，播過已存位置前週期存檔被擋下，不會再覆寫。

寫入頻率：每次切歌/暫停 1 次單列寫入，週期存檔照舊。

## (ag) 長曲名跑馬燈 + 點標題展開全文（1.0.10）

長檔名在播放頁被截斷，看不到完整名稱。Now Playing 長標題用 marquee（放得下靜止、太寬才捲），列表維持
ellipsis。用 Compose 官方 `Modifier.basicMarquee()`，零新增依賴。

- 共用 `MarqueeText`：先量測單行文字寬 vs 可用寬，明確判斷溢出。直接配 fillMaxWidth + 置中會讓短標題靠左
  ，破壞版面，所以分流：放得下走靜止 Text（短名置中不變），溢出才套 basicMarquee（50 dp/s、初始延遲 1.2s
  、重複延遲 1.5s、間距 48dp）。完整文字以 semantics contentDescription 暴露，輔助技術不聽截斷版。
- 播放頁標題/藝人單行 marquee；點標題區展開完整換行，再點收合，切歌自動重置，點擊帶 haptics。愛心按鈕不
  被蓋住或擠掉。
- Mini player 標題/藝人 marquee，點擊放外層 Box（marquee 不吃 pointer input），開播放頁行為不變。不新增進
  度 tick 重組，進度隔離紅線未動。
- 曲目選單標題 marquee；「曲目資訊」本來就顯示完整標題，不變。
- 列表列刻意維持 ellipsis：整列跑馬燈傷效能和可讀性，多列同時捲動更糟。完整名稱在曲目資訊和播放頁看得到
  。這是取捨，不是遺漏，不要「順手」改掉。
- CI gate：超長檔名開播放頁，斷言 content-desc 含完整標題尾段，點標題斷言展開多行，截圖存證。速度和點擊
  手感待實機。

來源：https://developer.android.com/reference/kotlin/androidx/compose/foundation/basicMarquee.modifier.md

## (ah) CI/CD 速度優化 + cache 清理機制（2026-12-25，v1.0.10 後）

原則不變：gate 本體不刪減、不改假通過。加速靠拆 job、快取、分級驗證，不靠少驗。

- CI build 拆 test（測試+Lint，快取唯讀）和 release-apk 兩平行 job，launch gate 只等 release-apk。CI 不建
  assembleDebug，沒有消費者。
- launch job 的 SDK 快取只留 emulator + system image，命中時不跑 sdkmanager --licenses。注意：emu 快取瘦
  身曾讓模擬器連不上 adb daemon，省下的空間不值得，key 退回已知可用的 `android-sdk-37.1-bt36-emu34`，開機
  前明確 start adb server。不要再為了省快取空間動這個 key。
- Release 的 AAB 和 APK 拆平行 job，publish 合併 artifact。test job 保留：與 build 平行，拿掉省 runner
  分鐘不省牆鐘，tag 不應只靠另一 ref 的 CI 結果發布。簽名驗證、資產、拆包核對不變。
- docs-only commit（**.md）跳過 CI；tag 發布仍跑完整測試。Artifact 保留期：證據/測試報告 14 天、CI APK 7
  天。
- Cache 清理：GitHub 內建 7 天未用淘汰 + 10 GB LRU 之外，每週 cache-cleanup workflow 只清本 repo：
  gradle-home 只留最新 2 份、exact-key 重複只留最新、其餘 14 天未用刪除；android-sdk-*/avd-*基礎快取不因
  年齡刪（重建貴）。setup-gradle 寫入者收斂為每 workflow 一個 job，其餘唯讀。
- 分級驗證：每次 push 只跑快速路徑（test + release-apk）。launch-ui 只在 ui/res/playback（通知欄）
  /launch-ui 腳本變更時跑，launch-core 只在 playback/data/shared/launch-core 腳本變更時跑，
  workflow/gradle/manifest/MainActivity 變更兩者都跑。每日排程和手動 dispatch 全量跑。發布 tag 前必須是
  全量 gate 綠的 main commit。改到哪層驗哪層、每日全量兜底、發布前全量、單元測試+Lint 每次都跑——這是分級
  ，不是降級。
- emu 快取 restore/save 分離，gate 失敗也存快取，避免重建-失敗循環。不重裝 platform-tools，覆寫 runner
  自帶 adb 曾讓模擬器連不上 daemon。
- 已知坑：release-apk artifact 多加 mapping.txt 會改變 upload-artifact 共同祖先目錄，APK 路徑變成子目錄，
  launch 的 glob 找不到檔案。mapping 用獨立 artifact。
- Actions runner 用完即丟，不能從 job 中間續跑；能做的是快取保留、失敗只重跑失敗 job、artifact 傳 APK。
  持久增量驗證走 Codespaces（.devcontainer 已備，JDK 17 + Android SDK，不裝模擬器映像），存取打通需要帳號
  授權，未打通前不宣稱已驗證。
- 不用 tmate 類工具常駐操作 runner：公開伺服器已關閉、public repo log 曝光連線資訊、GitHub 條款禁止把
  Actions 當 remote desktop。短暫除錯和常駐雲端電腦是兩回事，後者走 Codespaces。

## (ai) 全 App 震動回饋收斂為預設行為（1.0.11）

震動從「呼叫點手寫」改成「元件預設行為」。以前每個按鈕手寫 `haptics.tap()`，新按鈕忘了寫就漏，沒任何檢查
會發現；覆蓋其實廣，但一般點按用 TextHandleMove 太弱，又有整類缺漏（點外面/返回關閉、系統返回鍵、
Markdown 連結、滾輪點選），所以感覺只有一半。

- 語意 token 層維持 shared `HapticKind`/`HapticPolicy`；TAP 對映改 `VirtualKey`（標準按鍵感），
  toggle/confirm/reject/slider/ drag 語意不變。用語意常數描述用途、裝置自行對映效果，經 View 路徑不需
  VIBRATE 權限、尊重系統設定。
- `PulseControls.kt` 提供 `PulseButton`/`PulseOutlinedButton`/
  `PulseTextButton`/`PulseIconButton`/`PulseFab`/ `PulseDropdownMenuItem` 和 `Modifier.pulseClickable`，
  `kind` 預設 TAP。全 App 按鈕和 clickable 已遷移，手寫 `haptics.tap()` 全移除。新增可點元素一律用這套，不
  要用原始 Material3 按鈕。
- 缺漏補齊：onDismissRequest（點外面/返回關閉，dismissal 也要震）、系統返回鍵（受設定開關管）、Markdown
  連結、滾輪點選跳轉。
- 防漏靠 `HapticCoverageTest` 架構測試：禁止 PulseControls 外用原始 Material3 按鈕/Modifier.clickable、
  禁止無震動的 onDismissRequest、禁止繞過 PulseHaptics 直接 performHapticFeedback/Vibrator。漏寫震動就是
  CI 紅，不要為了過關弱化這個測試。
- 不做的：自訂 Lint detector 模組（架構測試同效，維護成本低）、MSDS MultisensoryManager 和自訂
  VibrationEffect 波形（需 VIBRATE 權限、繞過系統設定、各 OEM 手感不一致）、繼承式基底元件（Compose 用組
  合與 modifier）。
- 不震的例外：disabled 元素、清單捲動、文字欄位聚焦與鍵盤按鍵（系統鍵盤自有回饋）、通知欄/鎖屏控制（系統
  UI）、不可關閉的下載中對話框、自動切歌等非使用者主動觸發。同一次互動只震一次；滑桿抓起和放開各一次，是
  手勢起訖語意。
- 模擬器驗不了手感。CI 以架構測試和觸覺設定 gate 為證，VirtualKey 強度和各互動手感待實機。

來源：https://developer.android.com/develop/ui/views/haptics/haptic-feedback

## (aj) 自動更新提示：可忽略此版本（1.0.12）

現況盤點：自動檢查（啟動時、24 小時節流）、更新彈窗（含完整
release notes）、App 內下載、設定開關與手動檢查都已存在；缺的是
「忽略此版本」——首頁 hint 可關，但自動彈窗不看 dismissed 記錄，
忽略了還是會跳。

參考大廠做法：Google Play in-app updates 分 flexible（背景下載、
不打擾，預設）與 immediate（全屏阻擋，只留給安全/相容性事故）；
Pulse 走 GitHub Releases、不是 Play 分發，用不到 Play Core，
採 flexible 精神：提示但不鎖死、使用者可延後或忽略、失敗靜默。
不做強制更新。

做法：彈窗加「忽略此版本」；判斷收斂到 shared
`UpdatePromptPolicy.shouldPrompt`（純邏輯+單元測試）：自動檢查
對已忽略版本靜默、下一版再提示、手動檢查永遠顯示。忽略記錄沿用
既有 `pulse_update_check` 的 dismissed 欄位。隱私不變：只讀公開
GitHub Releases API、不上傳任何資料、離線/失敗不跳錯誤。
來源：https://blog.michaelsam94.com/android-in-app-updates-api/

## (ak) 全面審查修復批（1.0.13）

2026-12-28 三路唯讀審查（播放/資料、UI/流暢度、結構/文檔/CI）
後的修復批。關鍵決策：自動掃描只新增/更新、永不刪除，刪除只走
使用者明確觸發的 cleanupMissing——MediaStore 部分結果（SD 卡未
掛載、重建中）不該造成最愛與清單永久遺失。播放頁音量/速度放手
即持久化到 settings，與設定頁同一來源，不再有「預設」與「目前」
兩套值。更新對話框改單一 Dialog host 內切換內容，避免換窗閃爍。
睡眠 hold 改 30 分鐘到期，不再無限期鎖死外部播放。寫入路徑
（library/position/session）序列化，避免舊寫入蓋新值。

## (al) 關閉 Android 雲端備份（1.0.13）

`android:allowBackup="false"`：Pulse 是 local-first、no-cloud，
歌庫/設定/播放位置不進 Android 雲端備份或裝置轉移。代價是換機
或重裝不自動還原，這是預期取捨。

## (am) 搜尋簡繁互通（1.0.14）

搜尋（歌曲與清單名稱）把繁體字折成簡體後再比對，查詢與欄位
兩邊都折，所以打簡體找得到繁體、打繁體也找得到簡體。對照表
取 OpenCC STCharacters（Apache-2.0）反轉、只留 BMP，約 2900 字，
內嵌為字串常數，不加依賴。只做字元級折疊、不做詞彙轉換：
詞彙轉換選錯詞會藏掉真匹配，字元折疊最多多出結果，符合搜尋
寧可多不可少的原則。代價是 APK 多一張壓縮後約數 KB 的表。

## (an) 模擬器 gate 加速：ATD 映像（1.0.14 後）

原想改用 google_atd 系統映像，實測不行：ATD 上權限對話框不
出現、MediaStore 不索引推送的測試檔，三個 gate 全紅，已退回
google_apis。保留的加速：emulator 加 -camera-back/front none，
launch-ui 寫死等待 2–3 秒降為 0.5 秒（斷言本來就用
wait_for_text 輪詢），且 launch-ui 拆成兩個平行 job（UI_PART
1/2，各自 setup）。量測以暖快取對暖快取為準。

## (ao) 更新下載多來源 + 斷點續傳（1.0.15）

GitHub release 下載在部分地區很慢或卡住。下載改為多來源依序
嘗試：GitHub 直連 → gh-proxy.com → ghfast.top（公開 gh-proxy
鏡像，URL 前綴形式）；來源 8 秒內下載不到 256 KB 或逾時就切下
一個，以 Range 從 .part 續傳，不重頭來。鏡像不可信：安裝前
必須通過 GitHub API metadata 的 SHA-256（既有驗證），metadata
本身永遠直連不走鏡像。最後一個來源不設速度門檻，慢也跑完。

## (ap) 改名跟隨檔名、刪除不中斷播放（1.0.16）

實機回報三件事：外部改名後 UI 仍顯示舊名（手動重掃也沒用）、刪檔時
正在播的音樂會暫停、刪除時畫面閃一下。根源各一：(1) 顯示名來自
MediaStore TITLE——內嵌 tag 或舊掃描衍生值，外部改名不會更新它，重掃
只是把舊值再讀回來；(2) `syncQueue` 用 setMediaItems+seek+prepare
重建整個佇列，刪任何一首（哪怕不是正在播的）都重啟播放器管線；
(3) 刪除後 ContentObserver 觸發的自動掃描無條件 updateData 整份歌庫
重組列表，加上自家刪除對話框先關、系統同意框後到，中間閃一幀裸列表。

取捨與做法：顯示名改為目前檔名優先（Scanner 讀 DISPLAY_NAME 存入
additive 的 `Track.fileName`，`displayTitle` 用檔名 stem，舊歌庫用
path stem），TITLE 保留在 `title` 供搜尋。代價是內嵌標題與檔名不同
的歌會顯示檔名——Pulse 的使用情境是下載長音檔以檔名管理，sky 明確
期待改名即改顯示名，這個取捨成立。改名若換了 MediaStore row（新
path/contentUri/id），ScanMerge 以大小+時長+副檔名+metadata 一致且
兩邊都唯一時合併身份（保最愛/清單/位置），條件不夠寧可留重複列走
手動清理，自動掃描永不刪除的決策 (ak) 不變。佇列同步改增量差異
（shared `QueueDiff` 純邏輯+測試）：只 remove/insert/move/replace
單項，不 seek 不 prepare；目前項 metadata-only replace（同 URI 換
標題）Media3 保證無縫，URI 變了的目前項延後到下次 seek 到它才換，
改名不中斷正在播的。刪目前曲目改跳下一首（末尾跳上一首）到其保存
位置、保留播放/暫停狀態，不再整隊停止。掃描結果與現況相同就跳過
updateData 與佇列同步；掃描中到來的強制重掃用 pending 旗標補跑
（上限 3 次防 observer 回聲迴圈）。列表刪除加 animateItem，刪除
對話框等系統同意框出現（或曲目已消失）才關。

## (aq) launch-ui-2 加速：拆 part 3 + 去固定等待（1.0.16）

量測（暖快取，2026-12-29 三輪）：launch-ui-2 job 273–313s、boot+gate
179–196s，launch-ui-1 job 271–297s、boot+gate 129–142s。ui-2 慢在
gate 本體不平衡：permission scenarios 一段約 52s 全壓在 part 2；
每 job 固定成本另有 SDK cache restore 約 80–85s（2.36GB）+ AVD cache
約 46–52s（2.79GB），這是三個 launch job 共同的地板，(ah) 已定不動
SDK cache key。另有一輪 ui-2 在 permission 段 pm clear 後重啟處靜默
卡住 15 分鐘以上（adb 呼叫無 timeout），手動取消。

做法（gate 與斷言不刪不改）：permission scenarios 拆成 UI_PART=3
平行 job（matrix [1,2,3]），part 3 不推 pulse-long；setup_app 權限
對話框前的固定 sleep 2×4 拿掉，tap_permission_button 本來就輪詢
hierarchy，預算不變；UI 用的 pulse-long 由 7200s/57.6MB 縮為
600s/4.8MB（sort 第二首 + shade skip 只需約 30s 播放，2 小時長檔
驗證在 launch-core (l) 不變）；測試 wav 改 chunk 重複生成、scroll
八檔一次 push + 一次 shell 廣播；dump_ui / screencap / permission
段的 am/pm 呼叫加 timeout，卡住時同一個斷言失敗而不是吃滿 job
40 分鐘 timeout。代價是多一個 job 的 cache restore runner 分鐘，
換牆鐘與 ui-2 本身變快。

## (ar) launch-ui 視情況跑，不用每次都跑（1.0.16）

sky 2026-12-29 常設規定：「不用每事都跑全部 UI 測試，視情況而定」。
舊規則太寬：playback/ 變更順帶觸發 launch-ui、workflow/gradle/
manifest/MainActivity 一律 core+ui 全跑、版號 bump 也跑兩個 gate。
新規則（ci.yml `changes` job，AGENTS.md 與 MAINTENANCE.md 同步明文，
之後 agent 不得自行擴大）：launch-ui 只在真的影響畫面/互動時跑——
`ui/`、`res/`、shared `ui/`、`MainActivity`、`PermissionPolicy`、
通知 service/artwork（通知列是 UI 表面）、launch-ui 腳本本身；
playback/data/shared 邏輯走 launch-core + 單元測試，不順帶 UI；
ci.yml 本身、build script、proguard、manifest、AVD 建立、依賴/
plugin 變更改到 APK 或 gate 本身，兩個都跑；docs/CHANGELOG、版號
bump（versionName/versionCode-only，diff 內容判斷）、release.yml、
Gradle wrapper、gradle.properties 不跑 gate。AppViewModel 雖偏邏輯
仍觸發 UI：它持有掃描、刪除同意、佇列等 UI 狀態，UI gate 驗的
sort/haptics/permission/player 流程都經它，漏跑會漏掉真影響畫面的
路徑。安全網不變：每日排程全量、手動 `full_gates=true`、打 tag 前
main 全量 gate 綠（2026-12-25 定案）；1.0.16 本身改播放/刪除/名稱
顯示，發布前照跑全量，不因新規則跳過。

## (as) 播放位置三段選擇：不記錄／記錄並詢問／記錄並自動跳轉（1.0.17）

sky 2026-12-30 回報「跳到下一首時上一首是不是不會被記住」，並
定案把「是否記錄」與「是否詢問跳轉」兩個重疊開關合成三段選擇。
詢問模式下：每次播放有記錄的曲目前先跳對話框問是否跳轉到上次
位置，預設從頭開始，全部都問（點歌、App 內上一首/下一首、
自動播完進下一首），5 秒沒回答自動消失並從頭播，取消/關閉也
是從頭，只有主動選跳轉才跳；沒記錄的歌不問、直接從頭。

根源：離開時存位置本來就有（(af) service discontinuity 全路徑
force-save、0 不覆寫、近結尾清除），缺的是回來時不續播——
stepQueue 上一首/下一首一律 seekTo(0)，通知欄/耳機 Media3 預設
skip 也從 0；只有點列表會自動續播。不是 1.0.16 QueueDiff 回歸。

設計：三段選擇（sky 定案，不用兩個重疊開關）：設定頁「播放
位置」單選——不記錄（不記錄、不詢問、每次從頭；已存位置保留）／
記錄並詢問／記錄並自動跳轉。**預設自動跳轉**，與改版前行為一致，
升級不會突然開始跳框。模式存新欄位 playbackPositionMode（空 =
未設定，schema 只加欄位）；舊 resumePlaybackOnTrackTap 映射：
開/沒碰過（舊預設）→ 自動跳轉，明確關閉 → 記錄並詢問（預設
答案從頭，正是他們選的行為，跳轉一按可達）；舊欄位保留相容
但 UI 移除、不再直接讀取。autoResume（開 App 自動繼續上次
播放）維持不變。

詢問模式：詢問放 PlaybackStore（程序層）不在 UI，transition
hook（SEEK/AUTO_TRANSITION/PLAYLIST_CHANGED，REPEAT 除外）落地
時暫停、跳框、5 秒 Handler 逾時從頭播，所以點歌、App 內上一首/
下一首、自動播完進下一首、背景、螢幕關閉、通知欄/耳機切歌
行為一致：先暫停等答，逾時從頭，不無限卡住、不遺失佇列；
回到 App 看到倒數對話框。按播放或 seek 視為預設從頭。沒有
記錄的歌不問、直接從頭；已存位置 <5 秒或近結尾（既有
NEAR_END 1 秒規則）也不問。自動跳轉模式同一 hook 直接 seek
到已存位置（<5 秒也跳，同舊點歌續播），不暫停不跳框。
Session restore 與刪目前曲目的接續曲不問（suppress，3 秒
時效），維持原續播行為；不記錄模式下兩者也從頭。

## (at) CI 刪除模擬器 gate，只保留必要驗證；性能量測保留（2026-12-30）

sky 明示：手機模擬器相關全部刪掉、不需要跑那個；只需要跑必要
的幾個、簡單驗證就好；手機觸控全部不用；CI/CD 裡那些都刪掉，
只保留必要的。此指示覆蓋 (ah)/(ar) 的分級 gate 與「tag 前全量
gate 綠」。刪除：ci.yml 的 changes/launch-core/launch-ui job、
每日排程、full_gates 輸入、AVD 建立/快取步驟；ci/launch-core.sh、
launch-ui.sh、launch-common.sh、avd-settle.sh、screenshots.sh 與
screenshots workflow（既有截圖圖片保留）；cache-cleanup 不再
保留 avd- 快取。保留：test（單元測試+lint）、release-apk、
lockfiles（手動 dispatch）。舊 Actions 紀錄/Release/tag 不刪。
背景：launch-core 的 jump-or-restart prompt 段落連續多輪無法在
模擬器可靠驗證 5 秒窗（prompt 有觸發、逾時從頭有 log 證據，
選跳轉未在模擬器證成，列待實機確認），反覆跑全量 emulator
成本高於收益。

sky 同日補充：benchmark/性能測試保留而且重要，要定義並量測
到底多好；用 ADB 跑、不要 UI 觸控那套，可用 Android 官方
test/benchmark（androidx.benchmark）。性能指標、CI 可跑的
JVM 量測與 ADB 實機量測方式另記於 docs/PERFORMANCE.md；
benchmark 模組不得進 release APK，門檻維持 APK size gate，
benchmark 先 warn-only 記錄趨勢、不擋發布。
## (au) 性能最佳化：少寫、少算、少包（1.0.18）

目標是輕量手機也快又流暢，取適中值，不調大 ExoPlayer buffer
（大檔本來就串流播放）。八項唯讀審查問題分三批處理：

- 通知封面刪掉 DataSourceBitmapLoader fallback：封面 URI 就是音檔
  本身，無內嵌封面時 fallback 會把整檔讀進記憶體當圖片解。
- 掃描合併索引化（contentUri、檔案形狀、資料夾、祖先目錄），
  原本大曲庫是 O(n²)；語意不變，3000 首合併測試把關。
- 封面解碼長邊對齊顯示 bucket（原本近 2 倍、快取像素 4 倍）、
  抽取並發 Semaphore(3)、快取依 memoryClass 分級 8/16/32MB。
- 位置存檔未變更跳過（暫停/背景 tick 不再每 10 秒寫檔+fsync+
  重寫全佇列 id；queueIds 依佇列清單快取；週期寫免 fsync，
  force/teardown 仍 fsync）。(af) 語意不變：有變更的 force-save
  照寫，0 不覆寫、近結尾清除不變。
- library.json 程序內解析快取（mtime+length 為鍵、自家 save 更新），
  啟動不再在 ViewModel、service 設定路徑（兩次）、resumption
  重複全量解析。settings 分檔與首幀空狀態背景載入評估後不做：
  快取已消除重複解析，分檔的遷移風險大於收益。
- 畫面改收集 tracks/playlists/settings 窄 flow（reference 隔離），
  位置寫入不再整頁重組；MiniPlayer 進度條獨立葉子，500ms tick
  不再重組整個 pill（含 blur）。
- proguard blanket keep 逐組刪除（Compose、material-icons、
  Reorderable、Haze、Media3/playback、entry points），一組一
  commit、CI test/release-apk 把關、量 APK delta；序列化規則不動。
  ui-tooling-preview 改 debugImplementation（無 @Preview）；
  resourceConfigurations 只留 en/zh-rTW/zh-rCN（App 字串在
  shared Kotlin 三語，不受影響）。
- 搜尋/排序預算索引 TrackIndex：haystack 一次 fold、排序快取；
  與 filter-then-sort 等價性 oracle 測試把關。
- CI 性能門檻：arm64 APK 超 baseline +max(2%, 200KB) fail
  （ci/apk-size-baseline.txt，發布時更新）；PERF 彙整進 job
  summary 與 artifact。冷啟動/benchmark 依 (at) 改 ADB 實機量測
  （docs/PERFORMANCE.md），warn-only 記錄趨勢、不擋發布；
  gfxinfo 不設 gate。

## (av) 驗證工作流：Codespace 快速驗證、CI 確認、最終模擬器一次（2026-12-30）

sky 常設流程：改程式直接在該專案自己的 Codespace（pulse-kmp
devcontainer、stewlucite 個人額度、2-core）裡改與快速驗證
（test/lint/build），沒問題才 push 跑 CI/CD 確認，Codespace
用完立刻刪除（不是只 stop），不借其他專案容器、不留著計費。
日常 CI 只跑 test/lint/release-apk（約 111 秒，改前全量模擬器
約 384 秒）。模擬器只作發布前最終驗證：`final-verify.yml`
workflow_dispatch 手動觸發（Pixel 6、API 34），安裝 release
APK、啟動、播放測試音檔、查 media session/通知/logcat，
打 tag 前跑一次，綠了才發布。

實測（2026-12-30）：pulse-kmp Codespace 建立到 Available 約
2.5 分鐘，總存活約 5.2 分鐘後刪除、列表確認消失；本次 agent
無 Codespace shell 存取（gh 未授權、connector 憑證只限
api.github.com），容器內驗證未跑成，數字不宣稱。prebuilds
評估：公開 repo Actions 分鐘免費，但 prebuild 儲存扣
GB-month 且每次 devcontainer 變更重建；目前 provisioning
約 2.5 分鐘、CI 全程約 111 秒，prebuild 省下的時間不足以
抵儲存額度與維護，先不啟用，改以 CI 為主、Codespace 為輔。

## (aw) 工具鏈升級組合：官方測試範圍內最新（2026-12-30）

sky 指示全部升最新穩定版並搭配最佳組合。查證（2026-12-30）：
Kotlin 2.5.0 stable；JetBrains 相容表 KGP 2.5.0 測試範圍
Gradle 8.14–9.8.1、AGP 8.8.2–9.4.1；AGP 最新 9.5.3（需
Gradle ≥9.6、max API 37）、Gradle 最新 9.9.4，兩者都在 KGP
2.5.0 測試範圍外，不湊未測試組合。採用 Kotlin 2.5.0 +
AGP 9.4.1 + Gradle 9.8.1 + Compose BOM 2026.12.00 +
activity-compose 1.13.1 + core-ktx 1.20.0；Media3 1.11.1、
coroutines 1.11.0、serialization 1.13.0、lifecycle 2.11.1
已是最新 stable 不動。建置 JDK 維持 17（AGP 9.4 官方預設/
測試線，21 LTS 無官方收益證據）、bytecode target 17 顧老
機器、compile/target SDK 37（AGP 最高支援）、minSdk 24。
每版發布前查一次官方 stable 與相容表。

## (ax) 詢問模式 prompt 被 autoplay 回聲誤殺；OFF 切換確認（2026-12-30）

sky 實機回報：記錄並詢問從不跳框、紀錄消失。根源：切歌先
set playWhenReady=true，transition hook 升起 prompt 並 pause，
但 playWhenReady=true 事件隨後才送達 listener，被當成「使用者
按播放＝預設從頭」dismissPromptAsRestart，dialog 來不及顯示，
resume guard 又被清掉，近 0 進度覆寫已存位置。修法：
ResumeLogic.playDismissesPrompt grace 1 秒，prompt 升起後
1 秒內的 play 事件視為 landing 回聲不 dismiss；之後使用者
按播放仍是預設從頭。切到 OFF 且有紀錄時跳確認：刪除清
SQLite+記憶體紀錄，保留則紀錄留著不用；無紀錄不問。

## (ay) 詢問彈窗卡頓修復；倒數 5 秒改 10 秒（2026-12-30）

sky 實機感覺跳轉詢問彈窗幀率低。程式碼證據：(1) 倒數
remainingMs state 在 ResumePromptDialog 根部被讀（secondsLeft），
每 100ms tick 整個 AlertDialog 重組 10 次/秒；(2) MiniPlayer
Haze blur（20dp）只在切頁轉場暫停（(j)），彈窗期間沒暫停，
彈窗升起正值切歌（新封面解碼、marquee 重啟、MiniPlayer 重組），
blur 在 dialog dim 與進場動畫背後持續重算。修法：倒數 state
只給葉子 composable 讀（進度條 progress lambda 只在 draw phase
讀、秒數標籤 derivedStateOf 每秒才重組），彈窗根部不再讀；
resume prompt 顯示期間暫停 MiniPlayer blur（glass fill 保可讀，
同轉場做法）。倒數依 sky 指示 5 秒改 10 秒：
PROMPT_TIMEOUT_MS=10_000，三語設定說明與 unit test 同步。
邏輯不變：預設/dismiss/timeout 仍從頭，跳轉鈕才 seek。

## (az) 跳轉為詢問彈窗主按鈕；設定選項框內文字密度（2026-12-30）

sky 實機回報：跳轉才是重點，應是藍框強調的主按鈕，從頭
開始是次要；設定三選項不是間隔問題，是框內說明文字太多、
標題與說明擠在一起。修法：彈窗 confirmButton 改 PulseButton
跳轉（filled primary），dismissButton 改 PulseOutlinedButton
從頭開始並保留倒數秒數標籤，timeout/dismiss 預設從頭邏輯
不變；三選項說明三語精簡為一行、框內上下 padding 10dp 改
Space4、標題與說明間加 Space1、選項間距 Space2。視覺值全
PulseTokens，無新文案 key。

## (ba) 長音檔跳轉落點偏差調查（2026-12-30）

sky 實機回報：17 小時音檔跳轉到記錄位置後，內容好像不是
之前播到的地方。查證結論：Pulse 側算術正確——位置存 SQLite
Long 毫秒（track id 為路徑雜湊）、顯示 formatDuration 用 Long
運算輸出 h:mm:ss、跳轉 seekTo(savedMs) 原值、SeekParameters
.EXACT 已開（(l)）、週期存檔 5 秒節流＋暫停/切歌強制存檔，
最壞遺失約 5 秒。17 小時存/讀/landing/format 已加 unit test
覆蓋（61,200,000ms 精確往返）。

偏差來源是 MP3 extractor 的 seek map（Media3 1.11.1 原始碼
核對）：有 Xing 時用 100 點 TOC 內插，17 小時每段 10.2 分鐘，
段內 VBR 變化可造成分鐘級落點偏差；無 Xing/VBRI 的 VBR 用
首幀 bitrate 猜 CBR，總時長與落點可差更多。FLAG_ENABLE_
INDEX_SEEKING 只在 seeker 不可 seek 時 fallback（computeSeeker
核對），對這兩種情況無效，不開。已知時長比例校正（以
MediaStore 時長拉伸 seek map）只涵蓋無 Xing 情況且 MediaStore
時長本身也可能是估計，風險大於收益，先不做；改在 landing
時 log player 時長 vs MediaStore 時長（差 >2% 警告），實機
重現時可分辨是哪一種。待 sky 回報檔案格式、播放頁總時長與
列表總時長是否一致、偏差約多大，再決定校正或自建索引。

補充（同日，sky 提供音檔來源後實查）：該分片為 CBR
160kbps/24kHz mono MP3，Info header 幀數 1,931,534、時長
46,356.8 秒與 README 章節索引一致，seek map 精確到幀
（480 bytes/24ms），extractor 不是偏差來源。真正嫌疑是存檔
新鮮度：週期存檔只在 UI ViewModel 迴圈跑，背景長聽時 UI
程序被殺後位置不再更新，服務端只有切歌/暫停事件存檔；程序
死亡後跳轉就落回 UI 最後看到的舊位置。修法：服務端每 10 秒
週期存檔（同 outgoing 規則，prompt 期間跳過），session 恢復
改以 SQLite per-track 位置為準（session lastPositionMs 只作
備援），回歸測試覆蓋恢復選擇與 17 小時算術。

拉動進度條路徑同查：slider 以 Float 毫秒攜帶目標，17 小時
處 Float 步進 4ms，拖曳顯示時間、放開 seek 目標、播放顯示
三者一致；粗的是像素（手機寬度約 1 分鐘/px），拖曳時即時
顯示目標時間供對準，精準跳轉用跳轉到時間對話框（Long 路徑）。

## (bb) 重新掃描改權威全量對帳；刪檔清資料庫（1.0.23，推翻 (ak) 的永不刪除）

實機回報：音檔在外部被刪掉，UI 仍留著該曲目、點播失敗，手動
「清理失效檔案」也清不掉。根源兩層：(1) autoScan 依 (ak) 寫死
add-only（successfulFolders 傳空），自動/ContentObserver/手動重掃
三條路永遠不刪；(2) cleanupMissing 的 isTrackReachable 以
「檔案存在或 MediaStore row 還在」判活，外部刪檔後 stale row 常
留著，死曲目永遠清不掉。sky 明確指示：重新掃描應全量重新掃描，
掃不到的資料庫條目就清掉。此指示推翻 (ak)「自動掃描永不刪除」，
但 (ak) 擔心的誤刪（SD 未掛載、索引重建、權限被撤）以驗證守住：

- Scanner.queryAllMediaStore 回 ScanResult：查詢例外/null cursor
  是 Failure（與真空區分，全部刪光的真空可清）；每列做存在性
  驗證（路徑檔案或 contentUri 可開，FileNotFound 為確定已刪），
  stale row 不再加回；無法驗證的列讓該次掃描 degraded、只
  新增/更新不刪除。selection 補 IS_PODCAST 與 m4b（有聲書
  IS_MUSIC 未標也收）、API 30+ 過濾 is_pending/is_trashed；
  副檔名加 m4b/mp4/amr。EXTERNAL_CONTENT_URI 涵蓋全部 external
  volume，SD 卡列本來就在結果內。
- 刪除權只給掛載中的 volume（mountedRoots：主儲存 +
  getExternalFilesDirs 推導的次要 volume，Environment 狀態
  mounted/read-only）：ScanMerge successfulFolders 傳掛載根，
  未掛載 SD 的曲目保留。掃不到但檔案驗證還在（索引重建、
  .nomedia、flag 翻轉）或無法證明已刪的列受保護不刪；受保護列
  若 contentUri 已死但檔案在，合併後清 URI 改用路徑播放。
- 刪除連帶清引用：playlist（ScanMerge 修剪）、收藏隨列消失、
  位置（記憶體 pruneOrphans + SQLite PositionStore.deleteOrphans
  批量清孤兒，含舊版累積孤兒）、lastQueueIds/lastCurrentId；
  重複列位置依 idRemap 跟到 canonical 列。佇列同步沿用 (ap)
  QueueDiff 增量與刪目前曲目跳下一首，不中斷非目前曲目播放。
- cleanupMissing 改同一 reachability 判定（row 在不算活，
  UNKNOWN 保留）。播放錯誤：IO_FILE_NOT_FOUND 移除死列並前進
  （無 UI 時服務自行跳下一首，下次重掃刪列）、NO_PERMISSION/
  READ_OUT_OF_RANGE 只跳過不刪列（權限被撤不毀歌庫）、其餘錯誤
  維持顯示不燒佇列；連續錯誤跳過上限 10，STATE_READY 重置。
- 代價：每次掃描對每列做一次存在性檢查（路徑 stat，必要時開
  FD 不讀內容），大歌庫掃描略慢，換死列不再殘留；.nomedia 內
  檔案仍掃不到（(g) 既有取捨），但已在庫的列因檔案還在受保護
  不會被刪。迴歸測試：外部刪除→重掃→列與引用消失、全部刪光
  清空、未掛載 volume 保留、失敗掃描不刪、孤兒修剪與 remap、
  selection/副檔名/volume 根推導、錯誤碼與 Media3 常數對齊。

## (bc) 1.0.24 全面審查修復：刪除守衛補齊、位置權威一致、UI 對比（2026-12-30）

4 路唯讀審查 112 個假設逐項複核後修復。原則不變：sky 定案
（位置三段選擇、刪曲不中斷、重掃全量對帳不誤刪守衛、震動全
覆蓋、中性色票）不動，只補守衛缺口與正確性。

- 刪除守衛補齊三處繞道：cleanupMissing 原只看 GONE（SD 未掛載
  按清理全清），改與重掃同守衛（權限＋只清掛載根內 GONE，
  ScannerScreen 無權限禁用）；播放 FILE_NOT_FOUND 原直接刪列，
  改刪前驗證 reachability＋掛載（檔案在但 URI 死→清 URI 改
  路徑播放＋觸發重掃；未掛載/未知→只跳過；驗證走背景執行緒，
  連續錯誤上限 10 不變）；零位元組檔由 GONE 改 UNKNOWN 保留
  （下載中/佔位檔不刪列）。
- 位置權威一致：resumption 改讀 PositionStore per-track 位置經
  restorePositionMs＋resolveResume（near-end 歸零），不再只用
  session lastPositionMs；seekBy 比照 seekTo 先 dismiss prompt
  （通知 seek 不再毀掉已存位置）；舊 prompt 在落地不同曲目/
  stop/服務銷毀時清除；idRemap 位置在 deleteOrphans 前先
  upsert 到 canonical id；外部同曲 seek 把 resume guard re-arm
  到新 target；sleepHold 縮至 120 秒且到期時非播放中不設。
- stopAtTrackEnd 在 collapsed 曲目 ended 時自清 flag 並恢復
  完整佇列（暫停在結束位置），mirror 隨 snapshot 更新；timed
  sleep 語意不變。snapshot 新增 playWhenReady，toggle 與播放
  圖示以 intent 判斷（buffering/來電 ducking 可暫停），isPlaying
  只留動畫（等化器/封面縮放）。
- 資料正規化：load 時 track/playlist id 去重折疊（收藏 OR、
  較早 addedAt、引用 remap、playlist trackIds distinct），防
  keyed list 撞鍵閃退；同 id 不同路徑比照 ScanMerge 改名保留。
  `<unknown>` 藝人/專輯正規化為空字串（掃描與 load 皆然，顯示
  走既有 unknown 文案，搜尋 haystack 不再含假藝人名）。
  library.json 損壞備份改 byte 長度去重、只留最新 2 份；save
  成功寫 last-known-good，損壞優先還原它。
- 排序全序化：comparator 末端 path/id tie-breaker、desc 反轉
  comparator 不整表 reversed（SortTracks/PlaylistSort/TrackIndex
  三處一致，desc 仍為 asc 精確反序）；Scanner 投影 DATE_ADDED
  作 addedAt（秒→毫秒，無值 fallback now；既有列 addedAt 不變，
  新檔與「最近加入」才有意義）。
- Updater 完整性：下載迴圈 ensureActive 支援取消、寫入超過
  metadata total 立即中止並刪 partial、既有 target 回傳前驗
  size/SHA、redirect 禁 https→http 降級；mirror 流程不變。
  API 24/25 通知設定列改開 app details。applyQueue log 不再
  印原始 URI。
- UI 小步（風格不變、值來自 PulseTokens）：accent 當文字改
  accentLight（深色 4.11:1→5.91:1）、danger 改 colorScheme
  .error、淺色 textHint #767676→#6A6A6A（interactive 底
  3.91:1→4.66:1，COLOR_PALETTE 同步）；Sleep/TimeJump 對話框
  改可捲 surface、ScannerScreen 可捲＋MiniPlayer clearance；
  空狀態補齊（歌單詳情/歌單搜尋/Home 最愛/掃描中載入）、
  playlistsCount 三語字串取代 regex hack、副標不重複標題；
  Home/Playlists imePadding、歌單格 FAB clearance token、封面
  ⋮ 半透明圓底；PulseControls 按鈕 heightIn MinTouchTarget、
  WheelPicker itemHeight 48；Toast liveRegion＋border＋
  widthIn(max)；音量滑桿取消回滾、% 固定寬。
- 未修（列待議）：大效能重構、media session controller 限制、
  資料夾歌單語意、墓碑移除/清空、IS_MUSIC 放寬、深色三段
  選擇、平板雙欄。

## (bd) 1.0.25 全專案整理：註解/命名/去重統一，行為零變更（2026-12-31）

- sky 指示多 agent 並行整理：7 分區＋整合，69 個 .kt 檔、
  15,747→15,424 行、註解 1,312→784 行（刪複述/版本標記/過時
  說明，坑警告與決策理由縮至 1–3 行）、跨分區改名約 1,230 處
  （全詞、boolean is/has/can、單位後綴、callback onX、
  vm→viewModel、t()→translate()）、dead code 與重複邏輯移除、
  magic number 命名常數/PulseTokens、測試檔與測試名統一。
- 紅線守住：序列化欄位名、三語字串 key/譯文、Manifest 類名
  不改；測試數與 assertion 不減、守衛不放寬。CI 抓修改名遺漏、
  stopAtTrackEnd setter JVM 衝突、測試字串批次誤傷、震動守衛
  誤報（callback 改名 onOutsideDismiss）。整理後 CI 全綠且 arm64
  APK 與 1.0.24 同大小（2,536,183 bytes）。
- 文件/build/CI 分區未產出可用結果，本條目於 1.0.25 發布時補；
  未用 PulseTokens 因 COLOR_PALETTE 有記載保留，近重複測試保留。
  sky 要求 build 1.0.25 實機確認功能與 1.0.24 一致。

## (be) 1.0.26 全面審計修復：播放/更新器/UI（2026-12-31）

- sky 指示多 agent 平行審計（播放、UI/更新器、資料、CI/文件）
  後修復並發版。本版修：更新器無 digest 不走鏡像、安裝前
  package/versionCode/簽章憑證預檢、下載大小未知或過大拒絕、
  http 回應上限、asset 選擇大小寫與 ABI fallback 收緊；
  播放 error skip 單一計數＋達上限暫停＋持續播放才歸零、
  collapsed queue URI 修復與 error 前進、skip 秒數 clamp＋
  runtime 更新 seek increment、snapshot timeout 回 cache、
  applyPersistedSettings 不覆寫 live UI 偏好、封面 loader
  例外完成 future 並 shutdown、ASK prompt 外部 seek 不被
  timeout 拉回、sleep fire 防雙觸發、withPlayer 身分檢查、
  onDestroy 只清自己 instance；UI 播放清單 stale id 保留與
  首數一致、Home debounce 一致、settings toggle 用 lambda 值、
  更新檢查防時鐘倒退、切歌封面重置、switch 單一 toggle。
  新增 PlaybackGuardLogic 純邏輯與測試，更新器/清單測試擴充。
- 審計收錄但本版未修（下一版優先）：資料層 playback-state.json
  無 last-good 且損壞後 session 永久 block、改名救援可能偷走
  未掛載 SD 曲目身分、contentUri row id 重用誤併、
  metadataAgrees 只看標題、legacy folder playlist 認領過寬、
  短曲目 resume 自相矛盾、deleteOrphans 空集合刪光、
  PositionStore onDowngrade；CI/文件 release preflight 斷言
  （CHANGELOG/資產數/package/versionCode/憑證指紋）、簽名
  密碼改 env 注入、文件與程式不一致數處。資料/CI 實作線
  本次被系統安全檢查中止，未重跑，列待議不假裝完成。
- 待實機確認：通知/藍牙 seek 秒數、壞檔佇列會停、
  stop-at-end＋壞檔、ASK prompt＋外部 seek、更新安裝預檢、
  快速切歌封面、睡眠淡出到期。

## (bf) 2027-01-01 第二批審計修復（1.0.27）

- 播放：無 UI 收藏 toggle 執行前再查 handler 改派、不存在 trackId
  不整庫 save、favoriteIdsFromDisk 失敗不 cache 空集合；
  refreshMediaButtons 只讀 cache＋背景預熱；seekTo/seekBy 以
  PlaybackGuardLogic.clampedSeekTargetMs clamp（+2 測試）；
  MainActivity 音訊權限 in-flight guard 跨旋轉、deleteConsent
  同一 pending 不重複 launch；封面 loader latest-wins（被取代
  以 null 完成）；睡眠 fade 帶 generation，alarm 還原音量後
  舊 tick 不覆寫。
- UI：PlayerScreen 改 hasPlayIntent 語意＋initialValue 現值；
  installIntent 移除逐 handler grantUriPermission（只留 intent
  flag＋ClipData，OEM 待實機驗）；PulseThinSlider 綁 down
  pointer id、valueRange 變更不重啟手勢；TrackRow/slider/
  WheelPicker 無障礙語意；同版本取消安裝後重下再跳安裝器。
- 資料層＋CI/文件待議清單（be）本次仍未實作：該實作線被系統
  安全檢查中止且不得重跑，清單保留待議，不假裝完成。
- 待實機確認：通知愛心冷啟動、權限/刪檔對話框旋轉、快速切歌
  通知封面、TalkBack 播報、slider 多指、更新安裝授權收窄。

## (bg) 2027-01-01 Debug agent 後門＋agent 驗證工作流

- sky 明示：App 不只給人操作，debug 版要給 agent 用 ADB 指令
  操控每個介面與功能，方便深度測試與 GitHub Actions 模擬器
  驗證；測試/截圖工作流改成 agent 適用。此為 DECISIONS (at)
  「CI 無模擬器」常設規則的明示例外（agent-verify 掛 push
  paths 觸發），final-verify 仍為手動 release 驗證。
- 架構（查外部推薦後定案）：`src/debug/` BroadcastReceiver
  指令介面（action `dev.pulse.kmp.AGENT`，27 指令：導航/播放/
  seek/佇列/收藏/歌單/設定白名單/睡眠/掃描/fixture/state
  dump/reset）＋ fixture 假媒體庫（真 WAV 走真管線，含損壞檔）
  ＋ testTag（`testTagsAsResourceId` 只在 DEBUG 開）。指令一律
  走 AppViewModel 既有 API，不直捅 ExoPlayer；state dump 同讀
  PlaybackStore snapshot 抓雙真相分歧。main 只留
  DebugControlSeam（viewModel/導航 callback/screen 名），無人
  呼叫時零行為影響。
- 安全四層：debug source set 物理隔離（release 無 receiver/
  action/指令字串）；receiver `android.permission.DUMP` 門檻
  （adb shell 可送、一般 App 被系統拒；自訂 signature 權限會
  擋住 shell 故不用）；receiver 內再驗 BuildConfig.DEBUG；
  指令/參數白名單＋clamp，無任意反射/intent/路徑，不提供
  更新下載指令，reset 只碰 positions/favorites；clear 只刪
  `Music/PulseAgentFixtures/` 目錄內容（該目錄視為 agent 專屬，
  使用者勿放真實音樂）。
- 驗證：parser/fixture 單元測試（testDebug）；ci.yml release
  隔離機械檢查（manifest＋dex 字串哨兵）；agent-verify.yml
  模擬器逐介面 nav＋截圖 artifact、播放/seek/收藏/佇列/設定
  斷言、release 裝上送 ping 必須無反應（正反對照）。
- 本變更不升版號（debug-only＋行為中性 testTag），下個
  release 自然帶入；release 只多 seam/testTag 極小 delta，發版時核對。
- 2027-01-01 全面覆蓋擴充（sky 明示）：指令 28→36（help/
  play_next/queue_add/jump_queue/playlist_rename/delete/remove/
  answer_resume，nav 支援 playlist:<id>，set_setting 白名單
  擴至 11 key，state 加 settings 摘要/resumePrompt/佇列 ids）；
  agent-verify 改為每指令至少實送一次＋斷言＋負向測試，
  結尾 COVERAGE 計數缺任一即紅燈；testTag 補歌單/設定/
  scanner/player 收藏。
