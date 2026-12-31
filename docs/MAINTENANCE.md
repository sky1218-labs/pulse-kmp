# MAINTENANCE — Pulse 維護手冊

怎麼做、踩過什麼坑。「為什麼」在 `docs/DECISIONS.md`。

## 文件地圖

| 文件 | 用途 |
|---|---|
| `README.md` | 專案介紹、下載、建置 |
| `CHANGELOG.md` | 每版變更；App 內更新對話框抓的就是這裡，發布必寫 |
| `AGENTS.md` | 工作規則（性能、相容、發布） |
| `docs/DECISIONS.md` | 重要決策的結論與理由（字母編號，程式註解會引用，不要改號） |
| `docs/VERSIONS.md` | 鎖定的工具鏈/依賴版本與升級政策 |
| `docs/COLOR_PALETTE.md` | 色票與對比數字，色彩的唯一權威 |

## 結構

```
shared/       KMP 共用邏輯：模型、排序、搜尋、掃描合併、續播判斷、
              版本比較、Markdown 解析、觸覺政策、i18n。jvmTest 測試。
androidApp/   Compose UI + Media3 播放、MediaStore 掃描、
              library.json、SQLite 播放位置。Token 在 ui/PulseTokens.kt。
.github/      ci.yml、release.yml、cache-cleanup.yml。
```

關鍵檔案：`playback/PulsePlaybackService.kt`（媒體服務/通知）、
`playback/PlaybackStore.kt`（狀態與位置存檔節流）、
`data/PositionStore.kt`（SQLite 位置）、`data/LibraryRepository.kt`、
`ui/PulseControls.kt`（震動預設的按鈕元件）、
`gradle/libs.versions.toml`（含 versionName/versionCode）。

## 建置與測試

JDK 17、Android SDK platform 37.1、build-tools 36.0.0。不要用
JDK 25 跑 AGP 9。

```bash
./gradlew :shared:jvmTest :androidApp:testDebugUnitTest
./gradlew :androidApp:lintDebug        # NewApi 必須乾淨（minSdk 24）
./gradlew :androidApp:assembleRelease
./gradlew -Ppulse.noSplits=true :androidApp:bundleRelease
```

## CI（必要驗證）

sky 2026-12-30 常設規則（DECISIONS (at)）：CI/CD 不放模擬器/
手機觸控 test，只跑必要的簡單驗證。每次 push 跑 `test`
（單元測試+Lint）與 `release-apk`（簽名 release APK 建置）
平行；`lockfiles` 只在手動 dispatch 時重生 Gradle lockfile。
docs-only commit 跳過 CI。舊 Actions 紀錄/Release/tag 保留不刪。

性能量測保留且重要，但不用 UI 自動化：APK size gate 與
benchmark/ADB 實機量測見 `docs/PERFORMANCE.md`。

驗證流程（sky 2026-12-30，DECISIONS (av)）：改程式在該專案
自己的 Codespace（2-core、stewlucite 額度）快速驗證，沒問題
才 push 跑 CI 確認，Codespace 用完立刻刪除。發布前手動跑
一次 `final-verify.yml`（Pixel 6 模擬器，安裝/啟動/播放），
綠了才打 tag；模擬器不掛 push/PR/排程。

**打 tag 發布前，main 必須 test/lint/release-apk 綠。** 重試只准
用在已證明的基礎設施 flake，並在 DECISIONS 記錄。失敗只重跑
失敗 job：`gh run rerun <id> --failed`。

快取：Gradle 只用 setup-gradle 內建快取，每 workflow 只留一個
寫入者；SDK 用固定 key。每週 `cache-cleanup.yml` 清本 repo
過期/重複 cache，SDK 基礎快取不因年齡刪。Release 約
3.5–4.5 分鐘。

## 發布檢查清單

1. `gradle/libs.versions.toml` 改 versionName，versionCode +1。
2. `CHANGELOG.md` 最上方加該版章節，寫完整（App 裡看的就是它）。
3. 非平凡改動在 `docs/DECISIONS.md` 加一條。
4. commit 往後疊，**不 squash、不刪舊 Release/tag/Actions**。
5. 等 CI 綠（test/lint + release-apk）。
6. Release 說明要簡潔：CHANGELOG 該版段落就是 Release 說明
   本體，幾行白話講完更新了什麼；安裝段落由 workflow 模板
   自動帶（下載 arm64、直接覆蓋安裝、不用卸載、資料保留），
   不要再寫卸載指示或一堆技術細節。
7. 打 tag `vX.Y.Z` 推送，release workflow 自動建簽名 APK
   （arm64-v8a / armeabi-v7a / universal）+ AAB 並發 Release。
8. 發布後核對：資產齊全、SHA-256 與 GitHub digest 一致、套件名
   `dev.pulse.kmp`、版號、`POST_NOTIFICATIONS`、Media3 service
   action、簽名憑證與上一版相同。
9. 回報：下載連結、APK 體積差額、驗證證據、待實機確認清單。
10. 收尾清理：Actions 過期/重複 cache 只留現行暖快取、
    Codespace 刪除確認、VM/repo 暫存與舊 artifact 清掉，
    回報釋放數字（sky 2026-12-30 常設）。

簽名只經 Gradle 屬性/CI secrets 注入，**密碼與金鑰值絕不寫入
文件、程式碼、log 或報告**。同套件名 + 同簽名才能覆蓋升級保留
資料。`library.json` schema 只加不刪（新欄位給預設值），SQLite
位置表同理。

## 踩過的坑

| 症狀 | 原因 | 修法 |
|---|---|---|
| 點歌沒聲音 | Manifest service action 少了 "3"（`androidx.media.session...`） | 正確字串 `androidx.media3.session.MediaSessionService`；CI gate 驗證真播放 |
| 通知欄沒媒體控制 | 覆寫已棄用的 `onConnect` 衍生命令集，拿到空命令集 | 改覆寫 `onConnectAsync`；CI 比對 NotificationRecord |
| 通知控制沒出現（Android 13+） | `POST_NOTIFICATIONS` 只宣告未請求 | 執行期請求；CI 不預授權，驗證對話框真的跳出 |
| 升級後權限框不跳 | 「已請求」旗標在 launch 前寫入；兩框連續 launch 被系統吃掉 | 旗標在結果回呼寫入；權限依序請求（音樂→通知） |
| Release 版閃退（debug 正常） | minify 開但 keep rules 不全，CI 沒啟動過 release APK | 完整 keep rules + CI 啟動簽名 release APK 驗證 |
| 重開後位置清零 | 未綁定時的 pending 快照（position=0）覆蓋已存位置 | pending 不得覆寫；強制存檔點繞過節流 |
| 睡眠剩餘不跳 | 剩餘文字在外層算一次，進度隔離讓外層不重組 | 獨立葉子元件每秒 tick；計時本身在服務/alarm |
| 切頁文字重疊 | AnimatedContent 同時渲染兩頁 + 無不透明背景 | 每頁不透明背景 + 全寬滑動 |
| CI 紅：lockfile 過期 | 升版後沒重產 lockfile | 跑 `lockfiles` job 或本地 `--write-locks` 後 commit |
| bundleRelease 失敗 | ABI splits + 資源壓縮與 bundle 衝突 | release.yml 先 `-Ppulse.noSplits=true` 建 AAB，再 clean 建 split APK，順序不要改 |
| 搜尋混入不相關歌曲 | 整串 contains、不比對 displayTitle | shared `TrackSearch`：空白分詞、每詞都要命中（AND） |
| 刪檔後 UI 還留死曲目、點播失敗 | 重掃 add-only 永不刪 + cleanup 以 MediaStore row 存在判活，stale row 清不掉 | 重掃權威對帳（掛載 volume 內掃不到且檔案驗證已刪才刪，連帶清 playlist/位置/佇列引用）；存在性以檔案/contentUri 可開為準，row 在不算活（DECISIONS (bb)） |
| 清理失效檔案把 SD 卡曲目全清 | cleanupMissing 只看 GONE，無權限/掛載檢查；SD 未掛載全判 GONE | 與重掃同守衛：無權限不跑、只清掛載根內 GONE，ScannerScreen 無權限禁用按鈕（DECISIONS (bc)） |
| 播放 FILE_NOT_FOUND 誤刪活曲目 | contentUri 死但檔案在、或 SD 未掛載，都回同錯誤碼直接刪列 | 刪前驗證 reachability+掛載：檔案在→清 URI 改路徑播放+重掃；未掛載/未知→只跳過（DECISIONS (bc)） |
| launch gate 找不到 APK | artifact 多加檔案改變共同祖先目錄，APK 變子路徑 | mapping 用獨立 artifact，不要混進 APK artifact |

## 依賴升級

- 精確鎖版，不浮動；release 路徑不用 alpha/beta/rc。
- 先查官方來源確認最新 stable，並受 Kotlin/AGP/Gradle 相容表
  約束。一次升一軸：Kotlin → AGP/Gradle → Compose → Media3，
  每軸跑完整驗證，同 commit 更新 `docs/VERSIONS.md`。
- 原生優先、零新增優先；加第三方庫要在 DECISIONS 寫理由與
  體積代價。CI actions 用 SHA pin。

## 新功能流程

1. 先查官方文件，不要憑印象手刻平台行為。
2. 純邏輯放 `shared` 並寫單元測試；平台行為放 androidApp。
3. 視覺值只用 `PulseTokens`；可點元素只用 `PulseControls`
   的震動預設元件（`HapticCoverageTest` 會擋原始按鈕）。
4. 註解只留決策理由、坑警告、公開 API 文件；不寫版本標記。
5. 全測試 + Lint + CI 全綠才發布；CHANGELOG + DECISIONS 同步。

性能紅線：進度更新不得觸發整頁重組；位置存檔走節流/事件路徑；
滑桿拖動顯示草稿、放開才提交；封面解碼在背景執行緒；背景計時
在服務不在 UI。

## Debug agent 後門（ADB 指令操控）

給 agent 用的驗證介面，不是給人用的功能：debug 版內建
BroadcastReceiver，ADB 一行指令就能切介面、控制播放、查
完整狀態（JSON 回傳），不用座標點螢幕猜。深度測試、截圖
工作流、GitHub Actions 模擬器驗證都走這條。

安全四層（缺一不可）：

1. **物理隔離**：receiver 與指令實作只在 `androidApp/src/debug/`，
   release APK 無此 class、無 manifest 條目、無 action 字串；
   main 只留 `DebugControlSeam` 空殼入口（release 無人呼叫）。
2. **權限門檻**：receiver `exported=true` +
   `android:permission="android.permission.DUMP"`，只有 adb
   shell/root/system 能送，一般 App 被系統拒絕；receiver 內
   再驗 `BuildConfig.DEBUG`。
3. **指令白名單**：只接受下表指令與列舉參數（screen/setting
   key 列舉、數值 clamp），無任意反射/intent 轉發/檔案路徑。
4. **破壞性閘控**：`reset_state`/`clear_fixtures` 只清 App
   sandbox 與 fixture 目錄，永不刪使用者真實音樂；不提供
   觸發更新下載/安裝的指令。debug APK 不公開散布。

用法（先裝 debug 版並啟動 App）：

```bash
adb shell am broadcast -a dev.pulse.kmp.AGENT -p dev.pulse.kmp \
  --es cmd ping
# Broadcast completed: result=1, data="{\"ok\":true,...}"
adb shell am broadcast -a dev.pulse.kmp.AGENT -p dev.pulse.kmp \
  --es cmd nav --es screen settings
adb shell am broadcast -a dev.pulse.kmp.AGENT -p dev.pulse.kmp \
  --es cmd seek_to --el position_ms 3000
```

result code：`1`=ok、`2`=error，`data` 是跳脫過的 JSON
（`ok` 欄位 + 指令結果；`state` 含 screen/trackCount/
currentTitle/isPlaying/positionMs/durationMs/favoriteCount
等）。extras 型別：`--es` 字串、`--ei` int、`--el` long、
`--ef` float、`--ez` boolean。

| 指令 | 參數 | 說明 |
|---|---|---|
| `ping` / `help` | — | 健康檢查／全部指令清單 |
| `answer_resume` | `jump`（boolean） | 回答 resume 提示（無提示回明確結果） |
| `nav` / `back` | `screen=home\|player\|playlists\|favorites\|scanner\|settings\|playlist:<id>` | 切介面（含歌單詳情）／返回 |
| `play`/`pause`/`toggle`/`next`/`prev` | — | 播放控制 |
| `play_track` | `index`／`id`／`title` 三選一 | 播指定曲目 |
| `jump_queue` | `index`（int） | 跳到佇列第 index 首 |
| `play_next` / `queue_add` | `index`／`id`／`title` 三選一 | 下一首播／加入佇列尾 |
| `seek_to` / `seek_by` | `position_ms` / `delta_ms`（long） | 跳轉／相對跳轉（clamp） |
| `set_repeat` | `mode=off\|all\|one` | 循環模式 |
| `set_shuffle` | `enabled`（boolean） | 隨機播放 |
| `set_speed` / `set_volume` | `speed` / `volume`（float） | 速度／音量 |
| `queue` | — | 佇列 dump |
| `favorite_toggle` / `favorites` | `id`（可選，預設目前曲目）／— | 切收藏／收藏清單 |
| `playlists` / `playlist_create` / `playlist_add` | —／`name`／`playlist_id`+`track_id` | 歌單查詢／建立／加歌 |
| `playlist_rename` / `playlist_remove` / `playlist_delete` | `playlist_id`+`name`／`playlist_id`+`track_id`／`playlist_id` | 歌單改名／移歌／刪除 |
| `set_setting` | `key`+`value`（白名單：skip_forward_seconds/skip_backward_seconds/stop_at_track_end/auto_resume/haptics 等，以 `help` 為準） | 改設定 |
| `sleep_timer` | `minutes`（int，0=取消） | 睡眠定時 |
| `scan` | — | 觸發媒體掃描（非同步，poll `state`） |
| `seed_fixtures` / `clear_fixtures` | — | 生成／清除假媒體庫（真音檔走真管線） |
| `state` | — | 完整狀態 JSON dump |
| `reset_state` | `scope=positions\|favorites` | 清播放位置／收藏（只清 sandbox） |

驗證工作流：

- `.github/workflows/agent-verify.yml`（push 改到
  androidApp/shared/ci 或手動 dispatch）：Pixel 6 API 34
  模擬器裝 debug 版，`ci/agent-verify.sh` 用指令逐介面
  nav + `state` 斷言 + 每頁截圖 `screen-<name>.png`
  （artifact 保留 14 天），**全部 36 個指令逐一實送並斷言**
  （含歌單全流程、set_setting 每個白名單 key、未知指令/
  非法參數負向測試必須回 `result=2`），結尾印
  `COVERAGE: N/36`，缺任一指令即紅燈；最後卸 debug、裝 release，送 `ping` 必須
  `result=0` 無 data，證明 release 無後門。截圖工作流
  同理：`seed_fixtures` → `nav` 到目標頁 → `screencap`，
  畫面狀態確定可重現。
- `ci.yml` 的 `release-apk` job 內含隔離檢查（不用模擬器）：
  aapt2 dump release manifest grep `agent` 必須空；掃
  release APK dex/resources 與 strings，
  `dev.pulse.kmp.AGENT`/`PulseAgent`/`seed_fixtures`/
  `AgentControlReceiver` 必須不存在，紅燈擋合併。

## 待實機確認

模擬器驗不了的，累積在這裡等實機回報：

- 震動手感（VirtualKey 強度、各互動分級，1.0.11）
- 長檔名跑馬燈速度與點標題展開手感（1.0.10）
- 通知欄/鎖屏控制與 OEM 背景殺程序、重開機 resumption
- 覆蓋升級後權限自動跳框、刪除檔案的系統同意框
- 深色模式視覺、轉場與拖曳排序手感、40–50 小時長檔播放
- 實機耗電與流暢度、更新對話框版面
- 1.0.24：SD 未掛載清理不刪、URI 死檔案在改路徑播放、buffering/來電中暫停、深色對比與空狀態版面、睡眠/跳轉對話框小螢幕捲動
- 1.0.25：全專案整理後功能與 1.0.24 一致（播放/曲庫/UI 無變化）

## 工具鏈更新檢查

每版發布前查一次官方 stable（Kotlin、AGP、Gradle、Compose
BOM、Media3）與 JetBrains KGP 相容表，只採用官方測試範圍
內的組合，exact-pin，記錄 DECISIONS 與 docs/VERSIONS.md。
