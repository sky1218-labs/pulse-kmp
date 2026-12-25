# DECISIONS — 選型記錄

每個功能的實作方式都先查證官方文件與業界做法再定案（2026-12-02
查證）。原則：官方文件優先；沒有實測就不寫數字；舊做法若不是最佳
就改，並在這裡記「原做法 → 新做法 → 理由」。

## (a) 播放核心：Media3 ExoPlayer + MediaSessionService

查證來源（2026-12-02）：

- Background playback with a MediaSessionService —
  https://developer.android.com/media/media3/session/background-playback
- Serve content with a MediaLibraryService —
  https://developer.android.com/media/media3/session/serve-content
- Android 14 前景服務類型強制宣告 —
  https://developer.android.com/about/versions/14/changes/fgs-types-required
- Android 15 前景服務類型變更 —
  https://developer.android.com/about/versions/15/changes/foreground-service-types
- Android 17 背景音訊強化 —
  https://developer.android.com/about/versions/17/changes/bg-audio
- ExoPlayer.Builder API 參考 —
  https://androidx.de/androidx/media3/exoplayer/ExoPlayer.Builder.html
- Media3 1.11 發布說明 —
  https://android-developers.googleblog.com/2026/08/media3-1-11-whats-new.html
- Auxio（Media3 ExoPlayer、patched Media3）— https://github.com/OxygenCobalt/Auxio/
- Gramophone（Media3、嚴格跟隨 Android 標準）—
  https://github.com/FoedusProgramme/Gramophone

候選比較：

| 候選 | 結論 |
|---|---|
| MediaSessionService + ExoPlayer | 官方標準做法；自動 MediaStyle 通知；滿足 Android 17 背景音訊強化（官方最佳實務第一條即用 MediaSessionService）。**採用。** |
| MediaLibraryService | 為 Android Auto 等「對外瀏覽媒體庫」而設；Pulse 目前不需要，未來要支援 Android Auto 時再升級（MediaController 用法不變）。 |
| 自寫 Service + MediaPlayer | 須自理 focus/noisy/通知/resumption，易踩 Android 14–17 限制。不採用。 |

查證結論與現行程式碼對照：

- ExoPlayer.Builder 已正確設定 `setAudioAttributes(USAGE_MEDIA,
  AUDIO_CONTENT_TYPE_MUSIC, handleAudioFocus=true)`、
  `setHandleAudioBecomingNoisy(true)`、`WAKE_MODE_LOCAL`（兩者預設
  皆關閉，是最容易漏的點）。維持不變。
- Manifest 已宣告 `foregroundServiceType="mediaPlayback"` 與
  `FOREGROUND_SERVICE_MEDIA_PLAYBACK`。維持不變。
- **原做法 → 新做法**：原本沒有 playback resumption。新增
  `MediaButtonReceiver` 宣告與 `onPlaybackResumption()` 實作
  （服務被回收或重開機後，系統 UI／藍牙可重啟最後的佇列與位置；
  佇列來源優先用 PlaybackStore 的即時佇列，否則由
  `library.json` + `playback-state.json` 重建）。理由：官方
  resumption 契約成本低、對本地播放器體驗價值高。
- `@OptIn(UnstableApi::class)`：Media3 的 session API 由 Google
  標記為 UnstableApi（`MediaSessionService` 本身即在此標記下），
  官方指南範例同樣使用此 opt-in；沒有 stable 替代 API 可做
  MediaSessionService。這是本專案唯一 UnstableApi 用途，集中在
  `PulsePlaybackService` 與 `PlaybackStore`。

效能依據：官方文件為定性規範，無量化 benchmark；OEM 殺背景與
恢復成功率未實測，待實機驗證（鎖屏、拔耳機、來電、藍牙斷線、
重開機 resumption）。

## (b) 本地音樂掃描：MediaStore 主路徑 + 資料夾遞迴

查證來源（2026-12-02）：

- Access media files from shared storage —
  https://developer.android.com/training/data-storage/shared/media
- Android 13 granular media permissions —
  https://developer.android.com/about/versions/13/behavior-changes-13
- Manage all files (MANAGE_EXTERNAL_STORAGE) —
  https://developer.android.com/training/data-storage/manage-all-files
- Access documents (SAF) —
  https://developer.android.com/training/data-storage/shared/documents-files
- MediaStore API reference（getVersion / GENERATION_MODIFIED）—
  https://developer.android.com/reference/android/provider/MediaStore
- Auxio（SAF + taglib，v4.0.7 加回 MediaStore backend）—
  https://github.com/OxygenCobalt/Auxio/issues/322
- Gramophone（純 MediaStore）— https://github.com/FoedusProgramme/Gramophone
- SAF 效能分析（CommonsWare）—
  https://commonsware.com/blog/2019/11/23/scoped-storage-stories-documentscontract.html

候選比較：

| 面向 | MediaStore.Audio | SAF OpenDocumentTree | 直接路徑（全檔案存取） |
|---|---|---|---|
| 權限 | READ_MEDIA_AUDIO 一般對話框 | 無系統權限、選目錄授權 | 特殊存取設定頁手動開啟 |
| 元資料 | 查詢即得，零逐檔解析 | 須自行逐檔解析 | 須自行逐檔解析 |
| 效能 | 索引化查詢最快 | DocumentsProvider 雙層 IPC 最慢（須 DocumentsContract 批次查詢） | 原生 File IO 快 |
| 增量 | getVersion + GENERATION_MODIFIED 官方機制 | 自行比對 | 自行比對 |
| Play 政策 | 無風險 | 無風險 | 音樂播放器不在 permitted uses，高風險 |

效能依據：官方無 benchmark。第三方指南量級（單一來源、裝置未
註明）：MediaStore 1,000 首 ~300ms、10,000 首 ~3s。Pulse 實機
未實測，僅作量級參考。

定案：**維持 MediaStore 查詢（主路徑）+ 監控資料夾遞迴**，權限
宣告為 `READ_MEDIA_AUDIO` + `READ_EXTERNAL_STORAGE`
（maxSdkVersion=32）。理由：

- Pulse 經 GitHub 直接分發 APK，Play 審核不適用；全檔案存取的
  政策風險在現行分發模式下不存在。
- 監控資料夾以路徑儲存；改 SAF 會使既有
  設定失效，且播放 URI 需全面改寫，屬破壞性變更，與「相容性
  優先」衝突。
- MediaStore 欄位由系統 scanner 預先抽好，走查詢可完全避開逐檔
  MediaMetadataRetriever 成本；資料夾遞迴補 MediaStore 漏網
  （未索引副檔名、.nomedia）。

已知代價與未來觸發條件：若未來要上 Google Play，必須移除全檔案
存取、補漏改 SAF + DocumentsContract 批次查詢，並加入
`getVersion()` + `GENERATION_MODIFIED` 增量掃描（API 30+，API
24–29 退回 DATE_MODIFIED）。此為記錄在案的後續工作，非本次範圍。

## (c) 資料層：JSON 文件（不換 Room/SQLDelight）

查證來源（2026-12-02）：

- Room 3.0 release notes（stable 3.0.3，2026-09-09）—
  https://developer.android.com/jetpack/androidx/releases/room3
- Room for KMP 指南 — https://developer.android.com/kotlin/multiplatform/room
- Room migration 指南 —
  https://developer.android.com/training/data-storage/room/migrating-db-versions
- SQLDelight changelog（官方最新 2.4.0，2026-09-17）—
  https://sqldelight.github.io/sqldelight/latest/changelog/
- Google DataStore vs Room 分界 —
  https://android-developers.googleblog.com/2020/09/prefer-storing-data-with-jetpack.html

結論：**現在不換 DB。** Pulse 是單使用者、數百至數千首、無同步、
無多程序存取；官方分界原則是「需要 partial updates / 關聯查詢 /
大型複雜資料集才用 Room」。未量測到痛點前換 DB 是預付成本
（KSP 多 target、schema、JSON importer、migration 測試、備份
格式改變）。

配套（已實作）：

- 原子寫入：temp 檔 + rename（原本已有，維持）。
- 高頻小資料拆檔：播放狀態改存 `playback-state.json`（見 (f)）。
- `schemaVersion` 欄位（預設 1；無此鍵的檔案
  解碼為 1；以 ignoreUnknownKeys 解碼，新舊格式互讀）。

未來觸發換 DB 的條件（任一成立即排程評估，首選 Room 3.0.3
stable，勿跟 3.1 alpha）：量測到 JSON 載入/寫入造成可感知延遲；
需要 FTS 全文搜尋或多維統計；歌庫規模使全量載入不可接受；出現
多程序/同步需求；schema 演進頻繁造成相容問題。

效能依據：官方文件無「數千筆 JSON vs SQLite」可比 benchmark；
未實測，不編造數字。

## (d) Compose 列表與圖片效能

查證來源（2026-12-02）：

- Compose 效能最佳實務（含 1.13 computedStateOf 指引）—
  https://developer.android.com/develop/ui/compose/performance/bestpractices
- Lazy layouts performance —
  https://developer.android.com/agents/skills/jetpack-compose/jetpack-compose-performance/references/lazy-layouts
- Coil 3（3.6.3）— https://coil-kt.github.io/coil/getting_started/
- Coil Compose（SubcomposeAsyncImage 不適合 LazyList）—
  https://coil-kt.github.io/coil/compose/
- Palette API（取色應在背景執行緒）—
  https://developer.android.com/reference/androidx/palette/graphics/Palette

對照結果：

- LazyColumn 已用 stable key（track id）。列表為同質列，
  contentType 收益小；維持現行。
- 封面平均色在 IO 執行緒計算並快取：符合 Palette 官方建議。
  維持。
- **原做法 → 新做法（封面快取）**：原為無上限 ConcurrentHashMap
  存全尺寸 Bitmap。改為：解碼時以 inSampleSize 將長邊壓至
  ≤512px；LRU 以總 bytes（32MB）淘汰。理由：官方 Coil 原則的
  三要素（尺寸控制、有上限淘汰、取消/去重）中前兩者原本缺失，
  大歌庫有 OOM 風險。Coil 3 本身不採用：它沒有內嵌封面
  Fetcher，抽取邏輯仍須自備，遷移收益不足以 justify 新依賴；
  若未來封面來源改為檔案/URL 再評估。
- **原做法 → 新做法（進度隔離）**：PlayerScreen 原本在畫面層
  collect 整個 snapshot，500ms 位置 tick 會重組整頁。改為父層
  只觀察 (playing, currentId, ended)（map + distinctUntilChanged），
  進度條與時間標籤拆成 `PlayerProgress` 子 composable 自行
  collect snapshot。符合官方 defer-reads 原則與本 repo
  AGENTS.md 的 progress isolation 規則。

效能依據：官方無 Coil vs 手刻本地封面的 benchmark；捲動幀率與
recomposition 計數未實測（無裝置），待實機以 Layout Inspector
驗證。

## (e) 睡眠定時：服務內計時為主、AlarmManager 為備援

查證來源（2026-12-02）：

- Schedule exact alarms are denied by default（Android 14）—
  https://developer.android.com/about/versions/14/changes/schedule-exact-alarms
- AlarmManager API（官方明言一般計時用 Handler 更有效率）—
  https://developer.android.com/reference/kotlin/android/app/AlarmManager.html
- AOSP Doze 電源管理 —
  https://source.android.com/docs/core/power/platform_mgmt
- Android 17 背景音訊強化（音量 API 限制）—
  https://developer.android.com/about/versions/17/changes/bg-audio

候選比較（前提：播放中前景服務已在運行）：

| 候選 | 結論 |
|---|---|
| 服務內 Handler/coroutine | 官方建議 app 生命週期內計時用 Handler；與播放同生命週期。**主機制。** |
| AlarmManager exact | Android 14+ 預設拒絕；setAlarmClock 亦需權限（官方文件確認）。只作備援。 |
| WorkManager | 保證最終執行非準時；periodic ≥15 分鐘。不採用。 |
| USE_EXACT_ALARM | 僅限行事曆/鬧鐘 app，Pulse 資格不符。不宣告。 |

查證結論與現行程式碼對照：現行已是「服務內 HandlerThread
（pulse-sleep）5 秒步進重查 + player.volume 淡出」為主，
AlarmManager 為程序被殺後的重啟備援（deadline 持久化於
SharedPreferences）。與官方建議一致，維持。修正一處錯誤註解：
原註解稱 setAlarmClock 不需 SCHEDULE_EXACT_ALARM，官方文件
確認它需要（無權限丟 SecurityException），現行 try/catch
降級鏈（setAlarmClock → setExactAndAllowWhileIdle（有權限時）
→ setAndAllowWhileIdle）正確，僅註解更正。

淡出用 `player.volume`（播放器自身增益）而非
`AudioManager.setStreamVolume`：後者在 Android 17 背景音訊強化
下受限且影響全系統。現行已如此，維持。

未實測：各 OEM 下服務存活與計時誤差、淡出聽感，待實機驗證。

## (f) 播放進度存檔：拆小檔 + 事件驅動 + 低頻快照

查證來源（2026-12-02）：

- Media3 Player events —
  https://developer.android.com/media/media3/exoplayer/listening-to-player-events
- Background playback（resumption 契約、暫停 10 分鐘降級）—
  https://developer.android.com/media/media3/session/background-playback
- Activity lifecycle（程序被殺、onStop 存檔）—
  https://developer.android.com/guide/components/activities/activity-lifecycle
- DataStore 指南與官方部落格（交易式寫入、partial updates 用
  Room）— https://developer.android.com/topic/libraries/architecture/datastore

官方沒有規定存檔頻率；resumption 契約要求 app 自行持久化佇列
與位置。

**原做法 → 新做法**：原本進度每 ≥5 秒經 updateData 觸發整份
`library.json` 全檔重寫（debounce 800ms、原子寫入）。改為：

- 播放狀態（positions + lastQueueIds/lastCurrentId/lastPositionMs）
  拆至獨立小檔 `playback-state.json`（原子寫入）；高頻更新只寫
  小檔，成本與歌庫大小脫鉤。
- 存檔時機：500ms snapshot 迴圈 + 玩家事件（onStateChanged：
  play/pause、換歌、seek）皆觸發，5 秒節流封頂；最壞遺失窗口
  約 5 秒。
- `library.json` 保留 positions/last* 欄位（下次歌庫存檔時同步
  最新值）作為備援；載入時以
  `playback-state.json` 覆蓋。

效能依據：官方無 benchmark；全檔重寫成本為 O(檔案大小) 是結構
事實，實際檔案大小與序列化耗時未實測。

## 工具鏈與 UI 庫（摘要，詳見 docs/VERSIONS.md）

- 版本全部 exact pin 最新 stable（Kotlin/KMP 2.4.21、AGP 9.3.3、
  Gradle 9.7.1、Compose BOM 2026.11.01、Media3 1.11.1），
  version catalog + lockfile 鎖版。AGP 全域最新 9.5.3 超出
  JetBrains KMP 相容表（AGP ≤9.3.1），未驗證不採用。
- 玻璃模糊用 Haze 2.1.0（Apache-2.0、維護中、支援 API 23+）：
  Compose 官方 backdrop blur 需 API 31+ 的 RenderEffect 且無
  跨版本一致方案；Haze 是社群標準解法。僅用於 MiniPlayer 一處。
- 不引入 Coil、Room、SQLDelight、Navigation（單 Activity 手寫
  導覽已足夠）：理由見 (c)(d)。

## (g) 自動掃描 + 自動授權（1.0.1，取代 (b) 的資料夾流程）

查證來源（2026-12-02）：

- Access media files from shared storage —
  https://developer.android.com/training/data-storage/shared/media
- Request app permissions（runtime permission 最佳做法：情境中請求、
  拒絕時說明並提供重新授權入口）—
  https://developer.android.com/training/permissions/requesting
- MediaStore 查詢與 ContentObserver —
  https://developer.android.com/reference/android/provider/MediaStore
- Flutter 原版行為對照（pulse-orig）：授權後自動掃 Music/Download/
  Audiobooks 進歌庫，使用者不用選資料夾。

原做法 → 新做法：

- 原：使用者在 ScannerScreen 手動加資料夾、按「立即掃描」，且需要
  MANAGE_EXTERNAL_STORAGE 才能走資料夾遞迴。
- 新：首次打開自動彈系統權限對話框（READ_MEDIA_AUDIO）；授權後
  自動以單一 MediaStore 索引查詢掃全機音樂（IS_MUSIC 過濾），
  啟動/回前景/ContentObserver 觸發自動更新（20 秒節流，MediaStore
  查詢本身是索引查詢、零逐檔解析，效能依據同 (b) 的量級參考，
  實機未實測）。手動「重新掃描」保留在音樂庫狀態頁。
- MANAGE_EXTERNAL_STORAGE 權限與全檔案存取請求流程移除（權限
  最小化；MediaStore 路徑不需要它，也消除 Play 政策風險）。
  代價：MediaStore 未索引的檔案（如 .nomedia 目錄）掃不到，
  記錄在案；需要時再以 SAF 補漏。
- 空結果保護：查詢回空且歌庫非空時不合併，避免權限被撤或
  provider 異常時清空歌庫（有單元測試記錄此不變量）。

## (h) 播放頁空白修復 + minify 回歸（1.0.1）

實機回報（2026-12-02）：點開歌曲後播放頁幾乎全黑空白，只有
收合箭頭、月亮圖示與中央一條橫線。根因（程式碼證據）：

- `PlaybackStore.snapshot()` 在播放器尚未建立（服務綁定中）時
  回傳空 snapshot（currentId=""），`AppViewModel.currentTrack`
  因此為 null，PlayerScreen 的 null 分支只畫一個「—」——正是
  截圖中央那條線。封面佔位本身沒問題（ArtworkImage 有 MusicNote
  佔位），是整頁內容被 null 分支吃掉。

修復：

- ViewModel 新增 `selectedTrack` StateFlow：點歌當下同步設定，
  Player/MiniPlayer 優先渲染它，服務確認前畫面完整。
- `PlaybackStore.snapshot()` 在 player==null 時回報 pendingQueue
  的目標曲目，不再回空。
- `playTrack` 會重試 MediaController 連線（首次綁定失敗可自癒）。
- PlayerScreen 的無曲目狀態改為完整佔位畫面（封面佔位+標題+
  停用控制列），任何狀態都不再空白。

minify 回歸：1.0.1 重新開啟 isMinifyEnabled + isShrinkResources，
套用 proguard-rules.pro 的官方規則（kotlinx.serialization /
Media3 / Compose / Haze，逐條註明來源）。發布門檻：CI 模擬器
啟動驗證必須在壓縮後的簽名 release APK 上通過（安裝、啟動、
程序存活、logcat 無 FATAL，含點歌進播放頁），無此證據不發布
壓縮版。

## (i) 播放鏈修復：MediaStore content URI + 錯誤可見（1.0.1）

實機回報（2026-12-02）：v1.0.0 點歌播不出來。端到端檢查播放鏈
（掃描 → Track → playTrack → PlaybackStore.setQueue →
PulsePlaybackService/ExoPlayer → snapshot 回 UI）找到斷點：

- **斷點 1（主因）：播放 URI 是原始檔案路徑轉成的 `file://`**。
  掃描只存 MediaStore 的 DATA 路徑，`MediaPaths.mediaUri` 組
  `file://` 給 ExoPlayer。在 scoped storage 下（targetSdk 37），
  直接用檔案路徑讀其他 App 的媒體可能被拒（EACCES），ExoPlayer
  拋 PlaybackException。Android 官方文件（Access media files from
  shared storage, developer.android.com/training/data-storage/
  shared/media）的做法是用 `_ID` 組 content URI
  （`content://media/external/audio/media/<id>`）經
  ContentResolver 存取——READ_MEDIA_AUDIO 保證可讀。Auxio、
  Gramophone、UAMP 等成熟播放器都以 MediaStore content URI 為
  MediaItem 來源。
- **斷點 2：錯誤被吞掉**。`onPlayerError` 只呼叫 notifyChanged，
  使用者看到「點了沒反應」。改為記錄並經
  `PlaybackSnapshot.error` 顯示在播放頁。

修復：

- `Track` 新增 `contentUri`（additive schema，預設 ""）：掃描時
  以 `_ID` + ContentUris 組裝；`Track.playableUri` 優先用它，
  無值時退回路徑（舊資料下次自動掃描補齊；ScanMerge 用 fresh
  列覆寫，id/favorite/addedAt 保留，有單元測試）。
- 播放佇列（AppViewModel.toQueueItem、服務 resumption）與封面
  擷取（artworkBitmap 改用 `setDataSource(context, uri)`）都改
  用 playableUri。
- `PlaybackStore.reportError/clearError`：onPlayerError 記錄
  errorCodeName+message 並 Log.e；開始播放時清除；PlayerScreen
  顯示錯誤橫幅。
- 架構取捨：維持同程序 PlaybackStore 直接控制（服務與 UI 同
  程序，MediaSession 仍託管同一個 ExoPlayer 供通知/鎖屏/藍牙；
  Media3 官方文件 Background playback with a MediaSessionService
  要求 Player+MediaSession 放在 MediaSessionService 內，本專案
  已符合）。不改成純 MediaController 控制：同程序直接存取是
  Auxio 等同程序架構的常見做法，且改動面大、無證據顯示雙路徑
  是斷點；斷點證據指向 URI 與錯誤吞沒。
- 驗證門檻升級：CI launch-test 改用 30 秒測試音檔，點播後以
  `dumpsys media_session` 驗證 state=3（PLAYING）且 position
  前進、logcat 無 PlaybackException、媒體通知存在，三者任一
  失敗即紅燈。

## (j) 切頁卡頓修復（1.0.1）

實機回報：切換頁面卡卡的，下一頁出現時上一頁動畫還沒完成。
對照官方做法（Navigation Compose 導航元件與 Compose 動畫指南
AnimatedContent 正確用法）檢視自製 backStack + AnimatedContent：

- 卡頓來源 1：MiniPlayer 的 Haze backdrop blur 以
  AnimatedContent 容器為 hazeSource，轉場每一幀都對滑動中的
  全屏內容重跑 RenderEffect 模糊。修復：轉場期間（280ms）
  停用 blur，只留 glass 填充。
- 卡頓來源 2：AnimatedContent 預設 SizeTransform 會動畫化
  全屏內容的 bounds（layout thrash）。修復：比照 NavHost 停用
  size 動畫（SizeTransform tween(0)），只做 slide/fade。
- 卡頓來源 3：Player 頁氛圍色（封面解碼+平均色）在轉場中
  完成並觸發重組。修復：延後到轉場結束後才計算。
- 取捨：不遷移 Navigation Compose——目前只有 6 個目的地、
  無 deep link，SaveableStateHolder 已保存各頁捲動狀態；
  遷移風險大於收益。改採官方 AnimatedContent 模式修自製轉場，
  動畫參數維持設計 token（280ms ease-out）。

## (k) UI 對照 Flutter 原版 + 精準跳轉（1.0.1）

逐頁對照 pulse-orig（版式/互動以原版為準，視覺 token 維持
核准的新設計）：

- 睡眠定時：原版是 Dialog（bedtime 標頭、3 欄預設格
  15/30/45 分、1/2 時、播完這首、自訂時間 + 時:分:秒滾輪、
  停止/取消/開始-更新）。KMP 先前是 AlertDialog 清單，已照
  原版版式重寫（滾輪以 LazyColumn+snap 實作）。
- 播放頁：原版進度列右側有「跳轉到時間」按鈕（timer 圖示）
  開 h:m:s 滾輪對話框（TimeInputDialog + TimeParser）。
  KMP 補上：`TimeSeek`（shared，解析/夾值/格式化，單元測試
  覆蓋）+ TimeJumpDialog（總長度、預覽、超長錯誤提示、
  取消/跳轉）+ 進度列右側按鈕。
- 設定頁：原版分區 外觀/播放/快進快退/功能/其他，含
  darkMode、autoResume、resumePlaybackOnTrackTap、
  navigateToPlayerOnResume 開關。KMP 補齊這些設定與行為
  （預設值比照原版：autoResume=true、resumeOnTap=true、
  navigateOnResume=false；darkMode 為三態 null=跟隨系統，
  與原版 bool 預設 true 的差異：避免升級後強制深色，屬
  衝突取捨），分區順序對齊原版。
- 首頁/列表/播放清單：結構與原版一致（標頭、掃描/播放清單
  按鈕、搜尋、排序、曲目列），未發現版式級差異。

## (l) 超長音檔（40–50 小時）流暢播放（1.0.1）

查證（官方優先）：

- 串流解碼：ExoPlayer 的 ProgressiveMediaSource + DefaultDataSource
  是漸進讀取，不整檔載入；本專案無任何整檔讀取路徑（封面只讀
  embedded picture）。來源：Media3 架構文件與 DefaultLoadControl
  API 參考（developer.android.com）。
- 緩衝：DefaultLoadControl 對「local on-device playback」有專用
  預設（minBuffer 1s、maxBuffer 50s、bufferForPlayback 1s、
  DEFAULT_MIN_BUFFER_FOR_LOCAL_PLAYBACK_MS 等），本地大檔用預設
  即合適，不自訂 LoadControl。
- Seek：Media3 1.10+ Mp3Extractor 預設在無 Xing/VBRI 時以 CBR
  假設立即 seekable，有 Xing/VBRI 時用其 seek 表精準 seek；
  FLAG_ENABLE_INDEX_SEEKING 會掃描檔案建索引，官方文件警告
  可能掃過檔案大部分——對 40–50 小時檔案不可用，故維持預設
  extractor 行為。FLAC 用 seektable，空 seektable 時 binary
  search fallback（1.10）。來源：Mp3Extractor API 參考與
  Media3 release notes（androidx/media）。
- 播放器設定：WAKE_MODE_LOCAL（本地播放防 CPU 睡眠）、
  AudioAttributes USAGE_MEDIA + handleAudioFocus、playback
  resumption 已有；本次加 SeekParameters.EXACT，讓精準跳轉與
  位置還原在長檔也落在指定毫秒。

溢位/精度稽核（全鏈路）：

- 位置/長度全程 Long 毫秒（Track.durationMs、snapshot、
  positions map、sleep deadline、TimeSeek）；50 小時 =
  180,000,000 ms，遠低於 Long 上限。
- formatDuration 以 Long 運算輸出 `h:mm:ss`，不以 24 小時 wrap。
- UI Slider 用 Float：180M ms 處 Float 解析度約 16ms，拖曳
  seek 落點誤差 ≤16ms，可接受；精準跳轉走 Long 路徑不受影響。
- 位置保存：snapshot 迴圈 + onStateChanged，5 秒 throttle；
  還原經 PlaybackStore.setQueue 的 startPositionMs（Long）。

驗證（等效方法，非 40 小時實測）：CI 以 2 小時 WAV
（8kHz/8-bit，約 58MB）走完整鏈路（自動掃描→點播→
media_session PLAYING 且 position 前進→截圖顯示 2:00:00）；
50 小時的位置解析/夾值/格式化以單元測試覆蓋。限制：未在
模擬器實播 40–50 小時檔案，格式層 seek 精度（無 Xing 的
VBR MP3）依 Media3 預設 CBR 假設，可能有秒級偏差。

### (i-2) 播放斷點的真正根因（2026-12-02 CI 證據修正）

上節推測的 content URI 並非主因。CI 加上真播放 gate 後 logcat 直接顯示：

```
IllegalArgumentException: Failed to resolve SessionToken for
ComponentInfo{dev.pulse.kmp/dev.pulse.kmp.playback.PulsePlaybackService}.
Manifest doesn't declare one of either MediaSessionService, ...
```

查 Media3 1.11.1 原始碼（`SessionToken.isInterfaceDeclared` 以
`queryIntentServices` 比對 service 的 intent action）：`MediaSessionService.SERVICE_INTERFACE`
= **`androidx.media3.session.MediaSessionService`**，而本專案 Manifest 誤寫為
`androidx.media.session.MediaSessionService`（少了 "3"）。SessionToken 因此永遠解析失敗 →
MediaController 連不上 → service 從不啟動 → 佇列永遠停在 pending → 無聲、位置 0、
無錯誤提示（同時也是 1.0.0 實機「點歌沒聲音」與播放頁異常的共同源頭）。

修復：Manifest action 改為 `androidx.media3.session.MediaSessionService`
（官方範例寫法）。修復後 CI 證據：`service created`、`MediaController connected`、
`state=PLAYING(3), position=6029`、位置 3282→6287 前進、媒體通知出現。
content URI 改動保留（MediaStore 正規做法），但定位為強化而非根因修復。


## (m) 播放位置改存 SQLite（1.0.2，取代 playback-state.json 的位置權威）

**選型（原生優先原則，見 (p)）**：需求只有一張表、四個操作
（upsert/讀一列/讀全部/刪一列）。Android 框架內建
`SQLiteOpenHelper` 零依賴、零 APK 增量即可完成；SQLDelight
（2.4.1，KMP 標準、型別安全、遷移支援）與 Room 都會帶入
runtime/driver 與程式碼產生體積，對單表屬過重。故選
**框架 SQLite**（`PositionStore`，androidApp），不加任何依賴。
若未來表數/查詢複雜度成長，再評估 SQLDelight（commonMain 可用）。

**Schema v1**：`playback_position(track_id TEXT PK, position_ms
INTEGER, updated_at INTEGER)`；`track_id` 沿用 Scanner 的
SHA-256 路徑雜湊（= `Track.id`）。升級一律 additive-only
（`onUpgrade` 只加不刪），覆蓋升級（同套件名 `dev.pulse.kmp`
+ 同簽名）資料不遺失。

**權威劃分**：位置以 SQLite 為準（單列 upsert；near-end/播完
DELETE 該列）；`playback-state.json` 只存 session
（lastQueue/lastCurrent/lastPosition），其 positions 欄位寫空，
避免雙寫不一致。`library.json` 的 positions 副本僅作遷移備援。

**遷移**：首次啟動若 SQLite 為空，把 playback-state.json（主）
與 library.json（備援）的 positions 以「每首取較大值」合併
（`ResumeLogic.mergePositions`，有單元測試）一次匯入；JSON
原檔不動、留作備份。舊檔不存在/損壞時 repo 既有備份隔離邏輯
照舊，遷移自動跳過。

**與續播修復整合**：resume guard、強制存檔點（暫停/切歌/seek/
退背景/onCleared）、Flutter 門檻（有存就續播、剩 ≤1s 清除）
不變，只是落點從整檔重寫改為單列 upsert/DELETE。根因回顧：
1.0.1 的 `snapshot()` 在 service 未綁定時回 pending 佔位
（position=0）且 ViewModel 無條件存檔洗掉續播位置；1.0.2 以
`playerBound` 標記 + guard 擋下（Flutter `_resumePositionGuard`
等效，純邏輯在 `ResumeLogic` 並有測試）。

## (n) 切頁不重疊 + Apple 感轉場與玻璃性能（1.0.2）

**根因（實機錄影抽幀證據）**：`AnimatedContent` 轉場期間同時
渲染新舊兩頁；舊規格前進時舊頁只滑出 1/4 寬、播放頁用
fade 交叉，且各頁本身無不透明底色 → 兩頁文字疊在一起。

**修法**：每頁加不透明 `palette.bg` 底；轉場改全寬滑動
（新頁滑入覆蓋、舊頁完整退場），移除 fade 交叉。只動
transform（draw-phase），不觸發 layout/composition 逐幀重跑；
SizeTransform 關閉、轉場期間暫停 MiniPlayer 模糊（1.0.1
既有）保留。

**研究依據**：Android Developers 動畫性能指南（phase deferral：
動畫狀態讀取延後到 draw/layout phase、`graphicsLayer` 只做
transform/opacity、避免逐幀 recomposition）；玻璃/模糊成本
研究（Haze/RenderEffect 為逐幀 backdrop 重渲染，低端機需降級：
API<31 或轉場期間用不透明 glass-token 填色、模糊半徑固定
20dp、同時模糊層 ≤1（只有 MiniPlayer））。特效與性能衝突時
性能優先：彈窗用不透明中性面而非模糊玻璃。

## (o) 調色盤與共用 UI 元件（1.0.2）

正式色票見 `docs/COLOR_PALETTE.md`（Geist 中性色階 + M3 角色
映射 + Apple base/elevated + WCAG AA 實測對比）。全 App 共用
元件（`Components.kt`）：`PulseSlider`（所有滑桿/進度）、
`PulseTextField`（所有輸入）、`PulseSwitch`（所有開關）、
`PulseSortDialog`（三處排序彈窗）、`TrackMenuHost`（三處 ⋮
選單，修復歌單/佇列的死按鈕）、`PulseSpeedChips`（速度預設
單行不換行）。拖拉排序用 `sh.calvin.reorderable` 3.1.0（見 (p)）。

## (p) 原生優先與體積原則（1.0.2 起）

新需求先找 Android/Compose/Media3 原生或官方 API；第三方庫
僅在原生做不到或明顯更差時加入，並在此記錄理由與體積代價。

- **reorderable 3.1.0（保留）**：單一小庫（Compose 拖拉排序
  社群標準）；官方 `dragAndDrop` API 手刻有首項手勢取消等
  已知坑。APK 增量以 CI 實測為準（見發布報告對照表）。
- **Haze 2.1.0（保留）**：MiniPlayer 玻璃是用戶要的質感，
  Compose 無原生 backdrop blur；已守門（API≥31、轉場暫停、
  單一模糊層）。
- **material-icons-extended（保留）**：體積大戶，但全 App
  圖示都靠它；R8 會移除未用圖示。改 core-only 需逐一替換
  缺失圖示，風險大於收益，本輪不動。
- **SQLite**：框架內建，零增量（見 (m)）。
- 其餘依賴（Media3、coroutines、serialization、lifecycle、
  activity-compose、core-ktx）皆為官方/必要且全數使用中，
  無未用依賴可移除。

## (q) 播放進度條改版（1.0.3）

實機回報：M3 預設 Slider 的粗軌道＋高拇指（一根長條）太醜。
改版參考成熟播放器的做法：

- **Apple Music（iOS 16+）**：靜止時沒有拇指，只有一條細線，
  已播段以較高不透明度呈現；拖動時整條線變粗，方便看清
  位置（Six Colors, "Scrubbing through iOS 16's Music app",
  2022）。Now Playing 的 scrubber 是細線由左向右填滿，兩端
  下方是小字灰色時間（已播／剩餘）。
- **Spotify**：小圓拇指；拖動時拇指變大並多一層半透明光暈
  （fluffy.es 的 Spotify Now Playing 還原分析）；已播段白色、
  軌道灰色，對比克制（Pulse 不用 Spotify 綠，見
  COLOR_PALETTE 原則 2）。

Pulse 的落地（`PulseSeekBar`，僅播放頁進度條；音量／速度／
設定滑桿維持 `PulseSlider`）：軌道 3dp、拖動時 5dp；拇指
10dp 圓、拖動時 16dp＋30dp 半透明光暈（sliderFill 18%）；
進度條左右各留白 Space4（比控制列短）；時間標籤改
labelMedium＋textMuted（AA 通過，見 COLOR_PALETTE）；觸控
高度維持 48dp（MinTouchTarget），只有視覺變細。顏色全走
既有 token（sliderFill／sliderTrack），幾何值新增於
`PulseTokens`（Seek* 系列）。

實作選型：不用 M3 Slider 自訂 thumb/track——M3 1.5 的
value-based Slider 已被官方標記 deprecated，state-based 的
thumb/track 簽名跨版漂移（1.0.2 已踩過）；改用 Compose
foundation 原生手勢（`awaitEachGesture`）自繪，零新增依賴、
API 穩定、commit-on-release 語意與 AGENTS.md 完全一致，
無障礙以 semantics 補齊（progressBarRangeInfo＋setProgress，
TalkBack 可調整）。手勢取消時只重置視覺、不提交（與 M3
Slider 行為一致）。

## (r) 全 App 滑桿統一細線樣式（1.0.4）

實機回報：1.0.3 只改了播放進度條，其餘滑桿（音量、速度、
設定頁）仍是 M3 預設 Slider 的粗軌道＋高拇指（一根又長又粗
的條），要求全部改成進度條那種細線感覺。

落地：`PulseSeekBar` 的手勢＋繪製核心抽成私有
`PulseThinSlider`（Components.kt），`PulseSeekBar` 與
`PulseSlider` 都改為薄包裝共用同一實作——維護只有一份，
視覺（3dp→5dp 軌道、10dp→16dp 拇指＋30dp 光暈、48dp 觸控、
sliderFill／sliderTrack 顏色）與 Seek* token 全 App 一致。
`PulseSlider` 對外簽名不變，呼叫點零改動：播放頁音量
（即時生效）、速度對話框（0.05 步進草稿、放開提交）、設定頁
`SettingSlider`（預設音量、快進／快退秒數、睡眠淡出秒數，
量化草稿、放開提交）數值語意與步進全照舊。`enabled=false`
時不掛手勢、填充色改 textFaint、semantics 的 setProgress
回傳 false。M3 `Slider`／`SliderDefaults` import 移除，
零新增依賴。

## (s) 收藏入口、通知權限、播放頁精簡、選單改版（1.0.5）

實機回報四項：(1) 點愛心後在播放清單找不到收藏的歌；
(2) 通知欄沒有媒體控制；(3) 播放頁下方四個 icon（隨機/
循環/愛心/佇列）只要愛心、要加速度入口；(4) 音樂庫右上
⋯ 選單是單項大彈窗很醜。

根因與落地：
- 收藏：愛心旗標本來就持久化（library.json＋ScanMerge 保留），
  缺的是入口——只有首頁的愛心篩選 chip。播放清單頁加置頂
  「最愛」卡（愛心封面＋即時數量）→ FavoritesScreen（可播、
  ⋮ 取消收藏）。切換/篩選邏輯抽到 shared `Favorites` 純函數
  並加 commonTest。
- 通知：`POST_NOTIFICATIONS` 只宣告未請求，Android 13+ 靜默
  抑制媒體通知；CI 用 adb 預授權遮住了 bug。MainActivity 首次
  啟動請求一次（SharedPreferences 旗標），設定頁「其他」加
  通知播放控制列（即時狀態＋跳系統通知設定）。CI 改為不預授權，
  改驗證權限對話框真的出現並點允許。
- 播放頁：移除隨機/循環/佇列 icon；隨機與循環搬到設定頁
  播放區（開關＋循環模式列，沿用 toggleShuffle/cycleRepeat），
  佇列清單檢視移除（佇列本身仍驅動上下首與自動下一首）。
  愛心移到標題列右側（48dp 觸控）。速度入口改為主控制下方
  置中的倍速膠囊（顯示目前倍速、點開既有 SpeedDialog：
  單行 chips＋滑桿、即時生效並保存）——原速度列藏在底部
  卡片第二列、高手機上在摺疊線以下看不到。
- 選單：音樂庫 ⋯ 與播放清單卡片 ⋮ 都從 AlertDialog 改為
  錨定按鈕的 DropdownMenu（尺寸貼合內容、中性色、圖示+文字
  對齊）；音樂庫選單內容：重新掃描、排序方式、清空音樂庫
  （紅字，二次確認寫明清清單/歌單/進度、音檔不刪）。TrackMenuHost
  是多項選單、維持對話框形式，不在本次範圍。

零新增依賴；版本 1.0.5 / versionCode 7。

搜尋嚴格化（同版追加）：改前是整串查詢對
title/artist/album/檔名做 contains（單一詞組還算嚴格，但
多關鍵字被當成一整串、且不比對 displayTitle）。改後抽到
shared `TrackSearch`：查詢以空白分詞，每個關鍵字都必須是
title/displayTitle/artist/album/檔名任一欄位的不分大小寫
子字串（AND），不做模糊比對；歌單名稱搜尋同規則。無結果
空狀態顯示「找不到『關鍵字』」。commonTest 覆蓋完全包含、
非子字串不命中、多關鍵字 AND、大小寫、中文檔名。

通知媒體控制加強（同版追加，依用戶要求先查官方做法）：

查證來源：
- Android Developers《Media controls》：Android 13+ 系統媒體
  控制最多五個按鈕——slot1 播放/暫停、slot2 上一首（或自訂
  SLOT_BACK）、slot3 下一首（或 SLOT_FORWARD）、slot4–5 為
  media button preferences 的 overflow 自訂按鈕（依加入順序）。
  自訂按鈕官方做法：`CommandButton`＋`SessionCommand` →
  `MediaSession.Builder.setMediaButtonPreferences` → `onConnect`
  授權命令 → `onCustomCommand` 處理；官方範例正是愛心
  「Save to favorites」（`ICON_HEART_UNFILLED`）。
- Android Developers API 參考 `CommandButton`：`ICON_HEART_
  FILLED/UNFILLED`、`ICON_SKIP_BACK_5/10/15/30`、
  `ICON_SKIP_FORWARD_5/10/15/30` 官方圖示常數齊全，不需自製
  drawable。
- Android Developers API 參考 `DefaultMediaNotificationProvider`：
  自訂動作在所有 API 等級都送到 session 的 `onCustomCommand`
  （Android 13+ SystemUI 直接對 session 下命令）；封面圖由
  MediaItem metadata 經 session 的 `BitmapLoader` 載入。
- Media3 官方 demo（androidx/media demos/session_service 的
  DemoMediaLibrarySessionCallback）：同一套自訂命令模式。
- Auxio 等開源 Media3 播放器：標準 Media3 session＋
  POST_NOTIFICATIONS＋前台服務，不手刻 Notification.Builder。
- Android 13/14 平台規則：POST_NOTIFICATIONS 為執行期權限、
  未授權靜默抑制；前台服務類型須宣告 mediaPlayback。

選定做法（官方框架內、零新增依賴）：
- 沿用 Media3 預設通知 provider（MediaStyle 通知、鎖屏控制、
  進度都由 session 狀態自動渲染），以 metadata＋自訂命令
  豐富內容，不自刻 Notification.Builder（會與 Android 13+
  系統媒體控制打架）。
- 封面：MediaMetadata.artworkUri 設為音檔本身 URI，session 的
  `EmbeddedArtworkBitmapLoader` 用 MediaMetadataRetriever 抽
  內嵌封面（上限 512px 解碼），非音檔 URI 交回 Media3 預設
  DataSourceBitmapLoader。
- 自訂命令：愛心切換收藏（圖示依狀態 filled/unfilled，曲目
  切換與切換收藏時以 setMediaButtonPreferences 刷新）、快退、
  快進（秒數讀設定）。Overflow 順序：愛心、快進、快退——
  五按鈕上限下可見的是播放/暫停＋上一首＋下一首＋愛心＋
  快進，快退在顯示更多按鈕的介面出現。愛心經
  AppViewModel.toggleFavorite 走同一持久化路徑（UI 不在時
  退回 LibraryRepository 直接切換）。
- ExoPlayer 的 seekBack/Forward increment 同步設定秒數，
  耳機等其他控制器下 COMMAND_SEEK_BACK/FORWARD 行為一致。

通知未出現的真正根因（模擬器深挖後確認，推翻先前「只有權限
未請求」的結論——權限是實機的必要條件之一，但不是全部）：
`PulsePlaybackService` 原本覆寫已棄用的 `onConnect` 並呼叫
`super.onConnect()`，再從回傳結果衍生命令集。Media3 1.11 的
棄用預設回傳的是 **EMPTY 命令集＋NOT_IMPLEMENTED 標記**；
`MediaSessionImpl` 只在偵測到該標記時才改用 `onConnectAsync`
的預設結果（trusted 控制器給全命令）。衍生後標記消失，於是
**所有控制器（包括 Media3 內部的通知控制器）都拿到空命令
集** → 通知控制器的 timeline 被遮罩為空 →
`MediaNotificationManager.shouldShowNotification()` 永遠 false
→ 媒體通知從未發出（`startForegroundCount=0`、無
NotificationRecord；CI 舊檢查 `grep dev.pulse.kmp` 是
AppSettings 行的假陽性，已改為比對 `NotificationRecord`＋
`pkg=dev.pulse.kmp`）。修復：改覆寫 `onConnectAsync`，以
`super.onConnectAsync` 的預設結果為基礎，移除
`COMMAND_SET_SPEED_AND_PITCH` 並加入三個自訂 SessionCommand。
另依官方慣例在服務 onCreate 明確安裝
`DefaultMediaNotificationProvider`，且 AppViewModel 連接時
同時 `startService`（不只 bind）。

## (t) 權限自動請求：依序跳框、旗標改在結果寫入（1.0.6）

實機回報：1.0.5 裝上後通知欄控制要用戶自己去系統設定手動開
通知權限才出現——App 沒有自動跳權限對話框。查 1.0.5 程式碼
（MainActivity）確認三個脆弱點：

1. **旗標寫在 launch 之前**：`notificationPermissionAsked=true`
   在呼叫 `launch()` 前就寫入。只要那次對話框沒真的出現
   （被系統抑制、被用戶略過、或與音訊權限框衝突被丟棄），
   之後永遠不再自動請求，只剩設定頁一條路——與用戶回報的
   症狀完全吻合。
2. **兩個權限框在同一個 onCreate 背靠背 launch**：音訊權限
   先 launch、通知權限緊接著 launch，系統同時只能顯示一個
   權限對話框，第二次請求可能被丟棄或直接回傳拒絕。
   CI 全新安裝時音訊權限是預授權的，只剩通知框要跳，所以
   CI 看不到這個衝突。
3. **設定頁只能跳系統設定**：拒絕過一次後 App 內沒有再請求
   的路徑。

修復（照 Android 權限官方指南：需要時才請求、拒絕後不要
每次啟動重跳、永久拒絕引導去設定）：

- 依序請求：先音訊（授權後自動掃描，既有行為），通知請求
  串在音訊結果回呼之後；音訊已授權時直接請求通知。啟動
  請求延到 decorView post 後（首幀已上）才觸發。
- 「已請求」旗標改在結果回呼才寫入；改用新鍵
  `notificationPermissionAskedV2`（舊鍵刻意忽略），讓 1.0.5
  覆蓋升級且從未被問過的用戶在 1.0.6 恰好被自動問一次。
- 決策邏輯抽成 `PermissionPolicy` 純函數＋單元測試（全新
  安裝、升級、拒絕一次、永久拒絕、API<33 不問）。
- 設定頁「通知播放控制」列：還能跳對話框時（未問過或有
  rationale）直接再請求；永久拒絕才跳系統設定。音樂庫的
  重新授權入口同理。
- 授權後立即生效：結果回呼與 onResume 偵測到授權轉變時，
  經 `PlaybackStore.requestNotificationRefresh()` 讓服務呼叫
  `onUpdateNotification` 立即重發媒體通知，不必重開 App、
  不必等下一次播放狀態變化。

## (u) 性能盤點與優化（1.0.6）

原則：流暢優先但不浪費，背景播放不做無謂工作。量測在 CI
模擬器（launch-test 的 PERF 段）進行：冷啟動 TotalTime、
gfxinfo 幀統計、播放中 PSS 記憶體與 CPU、wake lock 清單、
背景播放 CPU。模擬器數字只供同環境前後對照，不代表實機
流暢度與耗電（實機待用戶確認）。

盤點結論（程式碼檢查）：
- 播放位置已隔離（PlayerScreen 只觀察 playing/current/ended，
  進度條自已收集完整快照），500ms tick 只重組進度小段。
- 封面解碼在背景執行緒＋LRU 快取＋降採樣；氛圍色延後到
  轉場後；Haze 模糊只用在 MiniPlayer 且轉場期間暫停。
- 自動掃描有 20 秒節流＋MediaStore observer debounce。
- **主要熱點：AppViewModel 的快照迴圈每 500ms（播放中）/
  2s（暫停）永遠在跑，包括 App 在背景、螢幕關閉聽有聲書
  時**——每秒兩次喚醒只為了更新一個沒人看的 UI 狀態。

修復：快照迴圈依前景/背景切換節奏（MainActivity onStart/
onStop 設定 `uiForeground`）：前景維持 500ms/2s；背景改
10 秒一 tick（快照刷新＋位置存檔照跑，只是變慢；事件驅動
的強制存檔——暫停/seek/切歌/onStop——不變，硬殺程序的
最壞遺失窗口約 10 秒）。

量測數字（模擬器，CI run 見 1.0.6 交付報告）：改前/改後
對照表在報告中，原始 PERF 輸出在 CI log。

## (v) 睡眠定時倒數顯示（1.0.7）

用戶回報：設定睡眠定時後看不到還剩多久。查證現況：播放頁
底部其實有「剩餘 X」文字，但它是在外層畫面重組時用
`deadline - System.currentTimeMillis()` 算一次——而進度隔離
設計（(d)）讓外層畫面幾乎不重組（500ms tick 只重組進度
小段），所以那行字是靜態的、不會跳；對話框啟用時只顯示
「定時器運行中」，也沒有剩餘時間。

修復：shared 新增 `SleepRemaining`（remainingMs / isActive /
format，7 個單元測試）；UI 新增葉子元件 `SleepRemainingText`，
內部每秒 tick 一次只重讀時鐘更新標籤。顯示位置三處：播放頁
頁首 Bedtime icon 旁（裸時間）、音量卡下方（「剩餘 X」）、
睡眠對話框副標（「剩餘 X」，取消/延長沿用既有「停止定時」
與「更新」）。播完這首模式顯示狀態文字，不顯示假倒數。

邊界：tick 只是顯示，不驅動定時——實際倒數、淡出、停止仍
在播放服務/alarm（AGENTS.md「背景計時在原生服務」不變）；
標籤是葉子元件，每秒重組範圍只有那一行字，不違反進度
隔離。到期後 format 回 null，標籤自動消失；ViewModel 既有
到期清旗標邏輯不變。

## (w) 全 App 觸覺回饋（1.0.8）

用戶要求：所有可互動元素（點按、滑動操作）都要有輕微震動，
營造互動感；要輕、短、克制。

查證與選型（官方優先）：Compose 官方 `LocalHapticFeedback` +
`HapticFeedbackType`（androidx.compose.ui.hapticfeedback）是
官方觸覺路徑：經 `View.performHapticFeedback` 送出，自動尊重
系統「觸覺回饋」設定，各平台/OEM 用自己的輕短效果。舊實作
（`PulseHaptics` 以原始 `Vibrator.vibrate(10ms)` 手刻、只用在
播放控制）繞過系統設定且強度全 App 只有一種，改為官方路徑。
零新增依賴（Compose UI 內建）。

設計：
- 語意分級（shared `HapticPolicy`，純邏輯＋單元測試）：TAP
  （點按/導航/清單列，最輕）、TOGGLE_ON/OFF、LONG_PRESS、
  SLIDER_TICK（刻度 detent）、SLIDER_RELEASE、CONFIRM（主要
  確認）、REJECT（刪除類確認）、DRAG_START/END。Android 側
  對映官方常數：TextHandleMove / ToggleOn / ToggleOff /
  LongPress / SegmentTick / GestureEnd / Confirm / Reject。
- 集中在 `rememberPulseHaptics()` 一個 helper；共用元件
  （PulseSwitch、PulseThinSlider、TrackRow、MenuItem、
  PulseSortDialog、PulseSpeedChips、WheelPicker、PulseTextField
  清除鈕）內建觸覺，呼叫點只在畫面層按鈕補語意呼叫，不散寫。
- 克制原則：滑桿只在抓起與放開震（不連續）、清單捲動不震、
  滾輪只在跨格時 detent；同一次互動只震一次（開關列的列點按
  與開關本體各走一條路徑，不重複）。
- 設定頁「功能」區加「觸覺回饋」開關（`hapticsEnabled`，
  預設開，additive schema）；關閉後全 App 不震。打開開關的
  那一下以 force 方式給確認震動（點按當下仍是關閉狀態）。
- 驗證邊界：模擬器無法驗震動手感，CI 以程式碼路徑＋設定開關
  UI 截圖為證，手感待實機確認。

## (x) 排序方向（升序/降序）三處對話框一致（1.0.8）

現況盤點：音樂庫排序對話框本來就有方向按鈕且持久化
（`librarySortDir`）；播放清單列表對話框沒有方向按鈕（只有
「重點已選項目翻轉方向」的隱藏行為）；歌單內曲目排序對話框
固定升序、且是一次性套用。

修復：三處共用 `PulseSortDialog` 全部顯示方向切換（選中態
改中性色邊框＋中性底，與對話框既有風格一致）；歌單列表方向
持久化於 `playlistSortDir`；歌單內曲目方向新增
`playlistTrackSortDir` 記住選擇（additive schema，預設 asc）。
排序邏輯本身（`SortTracks`/`PlaylistSort` 的 desc=反轉）
不變，補單元測試覆蓋每個 key 的雙向與反轉不變量。

與手動拖曳排序的關係（明文）：歌單內曲目排序對話框是
「一次性重排」——點選 key 當下把手動順序改寫成排序結果，
之後不會自動再排；方向設定只決定對話框開啟時的預設方向，
不參與任何持續排序。因此手動拖曳的順序永遠不會被方向
設定覆蓋，兩者不衝突。

## (y) 更新對話框 Markdown 渲染 + Release 內容完整化（1.0.8）

用戶要求：App 內更新對話框的更新內容要以 Markdown 渲染
呈現（標題/清單/粗體格式正確）且內容完整，不要截斷摘要。

現況：對話框把 Release body `take(600)` 純文字顯示；且
Release workflow 的 body 是靜態模板（「See CHANGELOG.md」），
App 抓到的根本不是該版變更內容。

選型（原生優先、體積原則 (p)）：成熟方案
`com.mikepenz:multiplatform-markdown-renderer` 需帶入
Markdown 解析器＋渲染器依賴，對「只渲染自家 Release notes」
過重；改為自寫輕量解析器（shared `Markdown`，純 commonMain
邏輯＋單元測試）支援常用子集：標題、段落、清單（有序/無序）、
引言、圍欄程式碼、分隔線，inline 粗體/斜體/刪除線/行內
程式碼/連結；無法辨識的標記保持原文，內容不遺失。Android
側 `MarkdownView` 以 AnnotatedString 渲染、連結可點。
零新增依賴。

落地：更新對話框改為可捲動（上限 420dp）的 Markdown 全文，
移除 600 字截斷；Release workflow 改為從 CHANGELOG.md 抽取
該 tag 版本的完整段落組成 Release body（`body_path`），讓
App 抓到的就是完整變更條列。舊 Release 的 body 不回溯修改。

## (z) 註解清理（1.0.8）

用戶要求：程式碼只保留必要註解——非顯而易見的決策理由、
已知坑警告、複雜邏輯說明、公開 API 文件；重述程式碼、過時
敘事、版本標記（「v1.0.x 加入」之類）一律清掉。Kotlin 註解
行數 1,268 → 304（-76%）；CI 腳本只清版本標記、保留 gate
理由。歷史敘事改由本文件承擔，程式碼註解只留「為什麼」與
「坑」。驗證：與清理前 commit 做剝除註解後的程式碼比對，
46 個變更的 Kotlin 檔程式碼逐行相同；全測試重跑。

## (aa) 文件盤點與維護手冊（2026-12-04，純文件、無版號）

用戶核准盤點全部文件並補齊維護手冊，讓後續維護有依據。

盤點發現與處置（過時內容更新或標明已取代，不刪歷史決策）：
- `VERSIONS.md` 的 Release build 段仍寫 1.0.0 的 minify OFF，
  與 1.0.1 起的實際設定矛盾 → 改寫為現況 + 歷史緣由。
- `KMP_BEST_PRACTICES.md` §6 的 1.0.0 結論 → 加註已被 1.0.1 取代。
- `UI.md` 整份是舊 web 設計合約（CSS 路徑、資料夾匯入、↑↓
  排序、雙層轉場、vibrate 震動），與現行實作多處矛盾 →
  開頭標明 legacy 地位與權威順序（COLOR_PALETTE/PulseTokens
  為準），保留歷史不刪。
- `UI_AUDIT.md` 截圖段寫「全部待補」（實際 1.0.1 起已有）、
  震動列與深色錯誤色列、主題切換列過時 → 逐項更新。
- `README.md` 功能列有已移除的 queue view、缺新功能 →
  更新功能列與文件清單。
- `AGENTS.md` 缺新規則 → 補：原生優先/最小體積、註解政策、
  文件同步義務、驗證標準、2026-12-04 發布規則（commit 疊加
  不 squash、不刪舊 Release/tag，除非用戶明說）。

新增 `docs/MAINTENANCE.md`：文件地圖、專案結構、建置/測試、
發布檢查清單（版號、CHANGELOG、CI/Release、簽名與覆蓋升級
注意事項）、常見問題排除（歷次踩坑的症狀→原因→修法）、
依賴升級規則、新功能決策流程、發布與歷史規則、待實機
確認清單。純文件變更，不改程式碼、不發新版。

## (ab) CI 速度與穩定性修復（2026-12-04，純 CI/文件、無版號）

用戶要求：GitHub 工作流太慢且常長時間報錯後才跑對，查明
原因修復，之後更快更流暢，且不得靠跳過測試換速度。

量測（改前；舊清理規則刪掉多數歷史，只剩 5 個 runs 可查，
數字來自 Actions API 的 job/step 耗時與失敗 log）：
- CI 總時長由 launch-test job 決定：程式碼變更時 714–777s
  （build job 182–187s 與之並行）。launch-test 內：
  sdkmanager 下載 SDK+系統映像 39–54s、簽名 release 建置
  196–254s、模擬器步驟 402–435s（冷開機 ~39s + 腳本 ~390s）。
- `ci/launch-test.sh`：113 個固定 sleep 共 237s、33 次
  uiautomator dump+pull（每次兩個 adb round trip）。
- flake 實證（CI #101 attempt 1 log）：冷開機索引負載下
  Pixel Launcher 連續 ANR，`dismiss_anr` 連按 9 次「Wait」
  仍反覆出現；ANR 對話框蓋住畫面 → 權限框與測試曲目在 UI
  dump 裡看不到 → `PLAYBACK FAIL: cannot verify playback
  without the test track`。attempt 1、2 皆因此失敗，第 3 次
  才過。根因是模擬器基礎設施（冷開機 + 系統負載），非 App。

修法（gate 一個不少，只改基礎設施與等待方式）：
- **AVD snapshot 快取**（android-emulator-runner README 的
  官方做法）：actions/cache 存 `~/.android/avd/*` +
  `~/.android/adb*`；cache miss 時先跑一次生成乾淨 snapshot，
  正式跑用 `force-avd-creation: false` + `-no-snapshot-save`
  從 snapshot 恢復（開機 ~15s 且跳過首次開機索引風暴，
  從源頭減少 ANR）。另加 `-cores 4 -memory 4096`。
- **SDK 快取**：actions/cache 存 platforms/build-tools/
  emulator/system-images/licenses；install step 先檢查目錄，
  已存在就跳過 sdkmanager 下載（cache miss 或 runner image
  變更時自動退回舊路徑）。Release workflow 補上與 CI 相同
  key 的 Gradle build cache。
- **build job 合併 gradle 呼叫**：四次 `./gradlew` 合一，
  省 JVM/設定啟動開銷；fail-fast 語意不變。
- **launch-test.sh**：`dump_ui` 改 `adb exec-out uiautomator
  dump /dev/tty` 單次 round trip（失敗自動退回舊法）；「等
  正面訊號」的固定 sleep 改輪詢（`wait_for_text` /
  `wait_for_session`，上限不變）；開機後先等系統穩定
  （launcher 程序存在且無 ANR 框，最多 ~30s）；`dismiss_anr`
  連續 3 次後 force-stop launcher 本身（系統 App，非受測
  App）。量測間隔（播放位置取樣、睡眠倒數取樣）與「無對話
  框」缺席檢查的 dwell 時間不動，gate 語意不變。
- 不加自動重試：先修根因；重試只准用在已證明的基礎設施
  flake 且須記錄（本次未使用）。

來源：android-emulator-runner README「AVD caching」
（github.com/ReactiveCircus/android-emulator-runner）、
Gradle 官方 GitHub Actions 文件（docs.gradle.org，
setup-gradle 快取 Gradle User Home 含 build cache）、
GitHub Actions cache 文件。改後數據見 MAINTENANCE.md §2。

第二輪（改後驗證 run 47224944749 暴露，隨即修復）：
- SDK 快取直接還原到 `/usr/local/lib/android/sdk` 會因 tar
  utime/mode 權限失敗（檔案有解出但 action 判定失敗）→
  改為 `~/sdk-cache` home 目錄 staging + symlink 連入
  ANDROID_HOME + miss 時 stage-out。
- snapshot 在首次開機後數秒就存下，恢復後系統仍在跑
  first-boot 工作 → launcher 反覆 ANR（force-stop 也壓
  不住）→ snapshot 生成腳本（`ci/avd-settle.sh`）先等
  boot 完成 + 45s 讓索引/dexopt 排空才存；AVD cache key
  升 v2。另在模擬器啟動前 `./gradlew --stop` 釋放 CPU/RAM；
  `dismiss_anr` 上移至 helpers，開機穩定等待改為主動
  dismiss 並延長預算。

改後驗證（4 次 run）：47223247473 冷快取 620s 過、
47224944749 暖快取因上述 snapshot 未穩定 ANR 失敗（第二
輪修復的依據）、47226258937 第二輪冷快取 633s 過、
47227986441 暖快取 497s 過（零 ANR、attempt 1）。模擬器
步驟 402–435s → 336–371s；sdkmanager 安裝 39–54s → 6s
（暖快取）；snapshot 開機 ~12s。注意：改後 runs 皆為
文件/CI-only 變更，Gradle 任務多為 cache hit，build job
數字與改前程式碼變更時不可直接相比；launch-test 模擬器
步驟每 run 全跑，可比。仍存在的限制：模擬器步驟本身仍
約 5.5 分鐘（1267 行腳本的循序 gate + 截圖證據），再壓
需要拆 job 並行，屬另一個決策；ANR flake 已大幅降低但
無法證明歸零，失敗時先看 log 是否為基礎設施 flake 再
重跑。

## (ac) CI 第二輪加速 + Actions 快取整理（2026-12-04，純 CI/文件、無版號）

用戶要求：打包再加速、參考成熟專案做法、整理 GitHub Actions
快取（覺得每次 run 都建一堆垃圾 cache）、做到最好且 gate 一個
不少。

量測（Actions API + job log 實測，改前基準為 (ab) 改後狀態）：
- Gradle build cache 命中：build job 40/81 actionable tasks
  FROM-CACHE（49%）、launch-test 34/78（44%），連續 5 個 run
  完全相同（程式碼未變）；其餘 executed 多為不可快取任務
  （test/lint/package）與輸入有變的任務。
- Actions caches 共 27 份、9.78 GB（上限 10 GB/repo，LRU
  淘汰 + 7 天未讀刪除，GitHub 官方文件）：AVD v1 2.95 GB
  （已被 v2 取代）、AVD v2 2.68 GB、SDK emu34 1.94 GB、
  dependencies 四份（365+366+122+122 MB，不同 job 解析圖）、
  transforms 三份、自訂 gradle-build-cache 229 MB、wrapper
  151 MB、gradle-home-v2 九份（每 commit 每 job 一份 ~4.8 MB，
  setup-gradle 內建 key 含 commit SHA）。
- 自訂 `gradle-build-cache-*` actions/cache 與 setup-gradle
  內建快取（Gradle User Home 含 build cache，官方文件
  docs.gradle.org「Gradle on GitHub Actions」）存同一目錄；
  且 exact-key 每 run 命中 → 永不回存新內容，自 2026-12-03
  21:21 凍結。移除後 FROM-CACHE 不變（40/34，run
  47262009119 實證），證實純重複。
- Release 歷史耗時（舊紀錄多已被清理，只剩可查者）：run
  47212332939 總 337s（單 job：tests 58s + bundle/assemble
  233s）；47207961324 被取消不計。

修法（來源：Gradle 官方 GitHub Actions 指南、setup-gradle
文件、android-emulator-runner README、GitHub cache 文件）：
- 移除三處自訂 build-cache actions/cache（ci.yml ×2、
  release.yml ×1），只留 setup-gradle 內建快取。
- launch-test 拆兩個並行 job：`launch-core`（播放/睡眠
  倒數/續播/長檔）與 `launch-ui`（轉場截圖/通知欄/收藏/
  排序/觸覺/權限情境），共用 `ci/launch-common.sh`；gate
  內容逐行搬移、OK 行與 exit 1 數量核對一致。release APK
  改由 build job 一次建好（單一 Gradle 呼叫含 tests+lint+
  debug+release）以 artifact 傳給兩個 launch job；launch
  job 不再跑 Gradle（不設 JDK/Gradle、不寫 Gradle 快取，
  是快取不再每 run 新增的主因之一）。lockfiles job 改
  `cache-read-only: true`（官方文件：非主要 job 只讀不寫）。
- Release workflow 拆 `test`/`build`/`publish`：test 與
  build 並行，publish needs 兩者；workflow_dispatch 即
  dry-run（publish 步驟以 tag ref 把關，不會誤發）。
- 快取清理（API 刪除 10 份）：AVD v1、重複的舊 SDK 條目、
  未被還原過的 dependencies、舊 commit 的 gradle-home-v2
  六份、自訂 build-cache。9.78 GB → 6.33 GB（清理當下）；
  之後新 job 會再建自己的條目，總量由 7 天未讀 + LRU
  自然收斂，重點是 key 穩定複用而非每次新建：SDK/AVD 用
  固定 key，Gradle 類由 setup-gradle 管理。
- 已知坑（本次 dry-run 實證）：release build job 的 key
  alias secret 名是 `ANDROID_KEY_ALIAS`，寫錯會產出未簽名
  APK 且 apksigner 驗證失敗（run 47265637528）。

改後驗證：
- CI run 47262009119（僅移除自訂快取）：478s、FROM-CACHE
  不變。run 47263027170（拆 job 首跑，build job 冷跑
  release 變體 313s）：694s 全綠、兩 job gate OK 行齊全。
  run 47264571461（暖）：**399s**（build 66s，其中 Gradle
  step 26s、66/135 FROM-CACHE；launch-core 251s；
  launch-ui 328s）。對照 (ab) 改後 497s → 399s。
- Release dry-run：47265637528 失敗（secret 名寫錯，見上）；
  47266698931 成功 354s（build step 304s，新 job 名快取
  未暖）；47267461599 成功 **96s**（build step 41s，幾乎
  全 FROM-CACHE；test 48s 並行）。真 tag 發布另加 release
  notes + publish 約 10s（推估，未實測）。
- 仍存在的限制：launch-ui 的模擬器步驟仍約 4 分鐘（腳本
  內截圖/等待為主，量測間隔與缺席檢查 dwell 不動）；再壓
  需把 launch job 改為自建 APK 取消對 build 的等待，但會
  變回多個 Gradle 快取寫入者，未做。ANR flake 無法證明
  歸零（同 (ab)）。

## (ad) 觸覺回饋全覆蓋盤點補齊（1.0.9）

用戶實機回報：不是每個按鈕都有震動，要求每個可點元素都要震。
逐頁逐元件盤點（IconButton／Button／TextButton／clickable／
DropdownMenuItem／Switch／滑桿／拖曳 handle／對話框按鈕／
MiniPlayer）：絕大多數已由共用元件（TrackRow、MenuItem、
PulseSwitch、PulseThinSlider、PulseSortDialog、PulseSpeedChips、
WheelPicker、PulseTextField 清除鈕）或畫面層 `haptics.*` 覆蓋。

原本缺的共 5 處，皆為對話框次要按鈕：TrackMenuHost 主對話框
「關閉」、選歌單對話框「關閉」、歌曲資訊對話框「關閉」、刪檔
確認對話框「取消」，以及 UpdateFlowDialog 已下載狀態的「稍後」
按鈕。全部補上 `haptics.tap()`，走既有 `rememberPulseHaptics()`
helper；設定頁開關關閉時全 App 不震的行為不變（(w) 的 gating
未動）。播放頁無曲目狀態的停用按鈕（enabled=false）不可點，
不震是正確行為。

## (ae) 首頁頂部區塊改為隨列表捲動收起（1.0.9）

用戶實機回報：首頁最上面固定不動，往下滑還卡在那邊，可見
歌曲太少。原結構是 Column：標題列＋更新提示＋掃描/歌單按鈕＋
搜尋欄＋最近新增＋計數/排序列全部固定，只有歌曲 LazyColumn
在下方捲動。

做法（Compose 官方模式，零新增依賴）：整頁改為單一 LazyColumn，
頂部區塊（標題、更新提示、動作按鈕、搜尋、最近新增）成為列表
item 隨捲動收起，往上滑即回到頂部找回搜尋等功能；計數/最愛/
排序列改為 `stickyHeader`（foundation 官方 API）黏在頂部，
排序入口隨時可達且只佔一列高度，背景用 palette.bg 不透明
避免列透出。空歌庫/無結果狀態改為列表內的固定高度 item。
來源：Compose LazyColumn 官方文件（stickyHeader、item key）—
https://developer.android.com/develop/ui/compose/lists

## (af) 位置記錄策略檢視 + 外部切歌強制存檔（1.0.9）

用戶實機回報：用通知欄切下一首，上一首的播放位置沒被記錄，
切回來進度消失；要求所有切歌路徑切換前強制存檔，且整體記錄
策略要不耗資源、流暢、回饋即時。

根因（查程式實證，兩個疊加）：
1. App 內 next/previous 走 ViewModel，先 `persistOutgoingPosition`
   強制存檔再切；但通知欄/鎖屏/耳機經 MediaSession 直接呼叫
   ExoPlayer.seekToNext/seekToPrevious，繞過 ViewModel。切換後
   唯一的存檔是 onStateChanged 的節流存檔（5 秒封頂），且
   snapshot 已指向新曲目——舊曲目位置只能靠上一次週期存檔
   （背景 10 秒 tick，最壞約 10 秒舊）。
2. 更致命：切回舊曲目時播放器從 0 開始，週期存檔把
   positions[舊曲目] 覆寫成約 0（in-memory map 無條件寫入；
   PositionStore.upsert 雖忽略 ≤0，但 >0 的小值會寫入），
   長檔的續播點就此消失。

現行策略檢視（符合要求，不為改而改的部分）：事件驅動為主
（暫停、seek 後 350ms、App 內切歌前、onStop、onCleared 同步
flush）、週期為輔（前景 500ms tick、背景 10 秒 tick (u)、存檔
5 秒節流封頂）、寫入全走 Dispatchers.IO（SQLite 單列 upsert，
(m)）、恢復走 resumePositionMs + guard 即時無感。背景喚醒
6 次/分鐘（(u) 實測）。

修法（補上缺的事件路徑，沿用既有規則）：
- 服務層 `Player.Listener.onPositionDiscontinuity`：任何控制器
  的切歌（index 改變）或自動播完（AUTO_TRANSITION，ended=true）
  都把舊曲目位置經 `PlaybackStore.persistOutgoingPosition` 橋
  強制存檔；`onIsPlayingChanged(false)` 同樣強制存檔（外部暫停）。
- 橋的 ViewModel 實作沿用 ResumeLogic：guard 阻擋、near-end/
  ended 清除、只寫 positions（SQLite + in-memory map），不碰
  session state（lastCurrentId 仍由週期存檔負責，已指向新曲目）。
- UI 已不在時橋為 null，PlaybackStore 直接寫 PositionStore
  （專用 HandlerThread，不卡主執行緒），規則相同。
- `ResumeLogic.outgoingAction`（shared，單元測試）：ended/
  near-end→CLEAR、position≤0→SKIP（零永不覆寫已存位置）、
  其餘→SAVE。
- `persistPlaybackProgress` 不再把 ≤0 寫進 positions map。
- refreshSnapshot 偵測到 currentId 改變（外部切歌）時，以該曲目
  已存位置 arm resume guard：切回舊曲目從 0 播時，週期存檔
  在播過已存位置前被 guard 擋下，不會再覆寫。

寫入頻率（改後）：事件存檔每次切歌/暫停 1 次單列寫入；週期
存檔維持 5 秒封頂、背景 10 秒 tick 不變。恢復路徑不變。

## (ag) 長曲名跑馬燈 + 點標題展開全文（1.0.10）

用戶實機回報：有聲書長檔名在播放頁被截斷（標題 2 行 ellipsis、
藝人 1 行 ellipsis），看不到完整名稱。主流音樂播放器的 Now
Playing 長標題用 marquee 跑馬燈（放得下靜止、太寬才捲），列表
維持 ellipsis；Compose 官方 `Modifier.basicMarquee()`（foundation）
正是此行為：內容太寬才動、放得下無效果、內容以無界寬量測，且
不支援 pointer input（點擊必須放外層）。來源：
https://developer.android.com/reference/kotlin/androidx/compose/foundation/basicMarquee.modifier.md

做法（零新增依賴、原生 API）：
- 共用 `MarqueeText`（Components.kt）：先用 `TextMeasurer` 量測
  單行文字寬 vs `BoxWithConstraints` 可用寬，明確判斷溢出。
  原因是 basicMarquee 以無界寬量測內容，直接配 `fillMaxWidth`
  + `textAlign=Center` 會讓短標題靠左、破壞播放頁置中版面；
  量測後分流：放得下走置中/靠左靜止 Text（與舊外觀一致），
  溢出才套 basicMarquee（50 dp/s、初始延遲 1.2s、重複延遲
  1.5s、間距 48dp）從頭捲動。完整文字以 semantics
  `contentDescription` 暴露（clearAndSetSemantics），輔助技術
  不會聽到截斷版。
- 播放頁標題/藝人改單行 marquee（短名置中靜止不變）；點標題區
  展開完整換行顯示、再點收合，展開狀態以 `remember(track.id)`
  切歌自動重置，點擊帶 haptics（(w)/(ad) 全按鈕震動規則）。
  可點範圍在水平 padding 內側，愛心按鈕不被蓋住或擠掉。
- Mini player 標題/藝人改 marquee；點擊在外層 Box，marquee
  不吃 pointer input，開播放頁行為不變。Mini player 本就隨
  snapshot 重組，marquee 只在溢出時動畫，不新增進度 tick
  重組（(d) 進度隔離紅線未動；播放頁標題不在進度葉子內）。
- 曲目選單（⋮）標題改 marquee；「曲目資訊」原本就顯示完整
  標題，不變。
- 列表列（TrackRow、歌單、最近新增）刻意維持 ellipsis：整列
  跑馬燈傷效能與可讀性（多列同時捲動），完整名稱在曲目資訊
  與播放頁都看得到。這是取捨，不是遺漏。
- CI gate（launch-ui）：推超長檔名 wav，開播放頁斷言 hierarchy
  的 content-desc 含完整標題尾段（marquee 語意契約）、截圖存證，
  再點標題斷言展開後完整文字以多行高度呈現並截圖。模擬器
  證明語意與版面；跑馬燈速度手感、展開點擊手感待實機確認。

## (ah) CI/CD 速度優化 + cache 清理機制（2026-12-25，v1.0.10 後）

量測基準（Actions API 實測）：快取被 20 天未用淘汰後的冷跑
51739389431 總時長 19m03s（build job 10m12s、Gradle 一步
9m19s）；快取暖的 51744865411 總時長 9m17s（build 1m09s、
launch-core 4m17s、launch-ui 7m54s，其中前置約 52s、gate
本體 6m58s）。Release 51746223996 總時長 4m23s（test 38s 與
build 3m47s 平行、publish 23s）。

做法（gate 本體不刪減、不改假通過）：
- CI build job 拆成 test（測試+Lint，快取唯讀）與 release-apk
  兩平行 job；launch gate 只等 release-apk，不等測試。CI 不再
  建 assembleDebug：debug artifact 無消費者（launch 裝 release
  APK、單元測試+Lint 已編譯 debug variant）。
- launch 兩 job 的 SDK 快取只留 emulator + system image
  （gate 只用 adb/模擬器，不跑 Gradle/aapt），key 改
  android-sdk-emu34-v2；快取命中時不再跑 sdkmanager --licenses。
- Release 的 AAB 與 APK 拆平行 job（原本 bundle→clean→APK
  序列），publish 合併兩 artifact。Release test job 保留：
  與 build 平行、實測 38s 對 3m47s，拿掉省 runner 分鐘不省
  牆鐘時間，且 tag 不應只靠另一 ref 的 CI 結果發布。簽名驗證、
  資產、拆包核對不變。
- docs-only commit（**.md）跳過 CI；tag 發布仍跑完整測試。
- Artifact 保留期：證據/測試報告 14 天、CI APK 7 天（原本
  預設 90 天）。
- Cache 清理：GitHub 內建 7 天未用淘汰 + 10 GB LRU 之外，
  新增每週 cache-cleanup workflow（只清本 repo）：gradle-home
  每 commit 一份只留最新 2 份、exact-key 重複只留最新、其餘
  14 天未用刪除；android-sdk-*/avd-* 基礎快取不因年齡刪
  （內容 keyed、重建貴）。setup-gradle 寫入者收斂為每 workflow
  一個 job（其餘 cache-read-only），減少每 commit 新增條目。
- Actions runner 用完即丟、不能從 job 中間續跑：能做的是
  快取保留（Gradle/SDK/AVD）、job 拆細後失敗只重跑失敗 job
  （gh run rerun --failed）、artifact 傳 APK（既有）。真正
  「保留階段直接增量驗證」是 Codespaces 持久磁碟：repo 新增
  .devcontainer（JDK 17 + Android SDK 預裝腳本，實測 SDK 約
  0.5 GB、不裝模擬器映像省磁碟），啟用 prebuilds 後開機即
  可編譯。存取打通需要帳號互動授權（codespace scope），
  未打通前不宣稱已驗證。
- 進 Actions runner 互動操作（tmate 類）評估後不實作常駐
  用法：公開 tmate 伺服器 2025-07 已關閉、public repo log
  曝光連線資訊、GitHub 條款禁止把 Actions 當 remote desktop
  或做與 repo 生產/測試/部署無關的活動。短暫除錯 session
  與常駐雲端電腦是兩回事；後者走 Codespaces。
- launch-ui gate 連續失敗根因（51739389431/51742113975/
  51743388340）：先是 launcher ANR 蓋住畫面（已知 flake，
  external-skip gate 加退回列表重試），後是長檔名 gate 的
  5 秒測試曲在斷言 dump 前播完自動跳下一首（改 60 秒），
  並加點按後驗證重試。斷言本身未放寬。
- 分級驗證（同日追加）：時間分析顯示 gate 本體最貴
  （launch-ui 暖跑 7m54s、launch-core 4m17s，build 拆分後
  test/release-apk 各約 1 分鐘平行）。每次 push 只跑快速路徑
  （test + release-apk）；launch-ui 只在 ui/res/playback
  （通知欄）/launch-ui 腳本變更時跑，launch-core 只在
  playback/data/shared/launch-core 腳本變更時跑，
  workflow/gradle/manifest/MainActivity 變更兩者都跑；
  每日排程與手動 dispatch 全量跑。發布 tag 前必須是
  全量 gate 綠的 main commit。不降低品質的理由：改到哪一層
  就驗哪一層、每日全量兜底、發布前全量、單元測試+Lint
  每次都跑。emu 快取改 restore/save 分離（gate 失敗也存
  快取，避免重建-失敗循環），且不再重裝 platform-tools
  （runner 自帶 adb，覆寫它曾讓模擬器連不上 adb daemon）。
- 修正：emu 快取瘦身 key（v2）讓模擬器新裝後連不上 adb
  daemon 連續兩輪失敗，省下的約 0.11 GiB 不值得，key 退回
  已知可用的 android-sdk-37.1-bt36-emu34（link/install 仍
  精簡），並在開機前明確 start adb server。
- 真正根因（51747305291 起三輪 launch 失敗）：release-apk
  artifact 多加了 mapping.txt，upload-artifact 的共同祖先
  目錄改變，APK 在 artifact 內變成 apk/release/ 子路徑，
  launch 的 ci-apk/*universal*.apk glob 找不到檔案
  （adb daemon 錯誤只是伴隨噪音）。mapping 改獨立 artifact。

## (ai) 全 App 震動回饋收斂為預設行為（1.0.11）

用戶回報：每個按鈕與互動環節都要震（設定開啟時），感覺目前
只有做一半，要求統一管理、後續好維護，並先查大廠做法。

查證（官方優先）：
- Google Android 官方 haptics 文件：用語意常數
  （`HapticFeedbackConstants` / Compose `HapticFeedbackType`）
  描述「用途」而非波形，裝置自行對映效果；經 View 路徑不需
  VIBRATE 權限且尊重系統觸覺設定。Google 的 Multisensory
  Design System (MSDS) 進一步把回饋 token 化：手勢回饋與
  語意回饋分開、單一入口 `playToken()`、與視覺/聲音同步。
- Apple HIG「Playing haptics」：用系統 pattern 的既定語意、
  全 App 一致建立因果、短而克制、避免過用、可關閉。
- 大型 Compose 團隊的防漏做法：設計系統共用元件內建行為 +
  自訂 lint / 架構測試在 build 邊界擋下繞過設計系統的寫法，
  不靠 code review 記憶。

盤點（改前）：按鈕/clickable 92 處中啟用者 90 處全有震動
（2 處 disabled 佔位不震，屬正確）；滑桿、開關、滾輪 detent、
拖曳排序、曲目列、選單列等共用元件已內建。但對話框/選單
「點外面或返回關閉」21 處全無震動、系統返回鍵無震動、
Markdown 連結無震動、滾輪不能點選；且一般點按用
TextHandleMove（文字把手移動，最輕一級），手感偏弱——這是
「感覺只有一半」的主因：覆蓋其實廣，但弱且有整類缺漏。
舊寫法另一個問題是每個呼叫點手寫 `haptics.tap();`，新按鈕
忘了寫就漏，沒有任何檢查會發現。

採用（依 Pulse 規模，不過度工程）：
- 語意 token 層維持既有 shared `HapticKind`/`HapticPolicy`
  （MSDS token 化的輕量版）；TAP 對映改 `VirtualKey`（標準
  按鍵感），toggle/confirm/reject/slider/drag 語意不變。
- 新增 `PulseControls.kt`：`PulseButton`/`PulseOutlinedButton`/
  `PulseTextButton`/`PulseIconButton`/`PulseFab`/
  `PulseDropdownMenuItem` 與 `Modifier.pulseClickable`，
  `kind` 參數預設 TAP，震動變成元件預設行為而非呼叫點責任。
  全 App 76 處按鈕 + 17 處 clickable 遷移完成，手寫
  `haptics.tap()` 全部移除；confirm/reject/toggle 改傳 kind。
- 補齊缺漏：21 處 onDismissRequest（點外面/返回關閉）、
  系統返回鍵（移到 CompositionLocalProvider 內，受設定開關
  管）、Markdown 連結、滾輪點選跳轉（跨格 detent 震動）。
- 防漏：`HapticCoverageTest` 架構測試（零依賴、跑在一般
  unit test job）禁止 PulseControls 外使用原始 Material3
  按鈕/Modifier.clickable、禁止無震動的 onDismissRequest、
  禁止繞過 PulseHaptics 直接 performHapticFeedback/Vibrator。
  漏寫震動從「review 時發現」變成「CI 紅」。
- 捨棄：自訂 Android Lint detector 模組（需新模組+lint API
  維護，Pulse 規模用架構測試同效）；MSDS `MultisensoryManager`
  與自訂 VibrationEffect 波形（需 VIBRATE 權限/繞過系統設定、
  各 OEM 手感不一致，違反原生優先與最小體積）；繼承式基底
  元件（Compose 慣例是組合與 modifier，不是繼承）。

不震的例外（明文）：disabled 元素、清單捲動（過用，Apple/
Google 皆勸退）、文字欄位聚焦與鍵盤按鍵（系統鍵盤自有回饋）、
通知欄/鎖屏控制（系統 UI）、不可關閉的下載中對話框、自動
切歌等非使用者主動觸發。同一互動只震一次：開關列與開關本體
各走一條路徑、滑桿抓起+放開各一次（手勢起訖語意）。

驗證邊界：模擬器驗不了震動手感；CI 以架構測試+既有
launch-ui 觸覺設定 gate（開關存在且可切換）為證，VirtualKey
強度與各互動手感待實機確認。來源：
https://developer.android.com/develop/ui/views/haptics/haptic-feedback
https://developer.android.com/develop/ui/views/haptics/msds
https://developer.apple.com/design/human-interface-guidelines/playing-haptics#Selection
