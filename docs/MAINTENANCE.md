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
ci/           模擬器 gate 腳本（launch-common + launch-core / launch-ui）。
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

## CI 分級

每次 push 只跑快速路徑：`test`（測試+Lint）與 `release-apk`
平行，暖快取約 2 分鐘。模擬器 gate 按變更範圍跑：

**常設規定（sky 2026-12-29，DECISIONS (ar)）：launch-ui 不用
每次 push 都跑，視情況而定。** 之後任何 agent 不要自行擴大
觸發範圍；要改規則先經 sky 同意。

- `launch-ui`：只在真的影響畫面/互動時跑——`ui/`（含
  AppViewModel，它持有掃描/刪除同意/佇列等 UI 狀態，UI gate
  正是驗這些流程）、`res/`、shared `ui/`、`MainActivity`、
  `PermissionPolicy`、通知 service/artwork（通知列也是 UI
  表面）、launch-ui 腳本本身
- `launch-core`：playback/data/shared 邏輯或 launch-core
  腳本變更時；這類變更**不順帶跑 launch-ui**，單元測試 +
  launch-core 即可
- 兩個都跑：ci.yml 本身、build script、proguard、manifest、
  AVD 建立腳本、依賴/plugin 版本變更（改到 APK 或 gate 本身）
- 不跑 gate：docs/CHANGELOG、版號 bump
  （versionName/versionCode-only）、release.yml、Gradle
  wrapper、gradle.properties（test + release-apk 已證明能建）
- docs-only commit：跳過 CI
- 安全網不變：每日排程全量、手動 dispatch
  （`full_gates=true`）全量、打 tag 前 main 全量 gate 綠

**打 tag 發布前，main 必須是全量 gate 綠的 commit。** gate 不准
拿掉或改假通過；重試只准用在已證明的基礎設施 flake（例如模擬器
launcher ANR），並在 DECISIONS 記錄。失敗只重跑失敗 job：
`gh run rerun <id> --failed`。

快取：Gradle 只用 setup-gradle 內建快取，每 workflow 只留一個
寫入者；SDK/AVD 用固定 key（改 API level/target 時 key 後綴 +1，
否則會還原到不相容的 AVD）。每週 `cache-cleanup.yml` 清本 repo
過期/重複 cache，SDK/AVD 基礎快取不因年齡刪。冷快取全量可達
約 19 分鐘，暖快取全量約 9.5 分鐘，Release 約 3.5–4.5 分鐘。

## 發布檢查清單

1. `gradle/libs.versions.toml` 改 versionName，versionCode +1。
2. `CHANGELOG.md` 最上方加該版章節，寫完整（App 裡看的就是它）。
3. 非平凡改動在 `docs/DECISIONS.md` 加一條。
4. commit 往後疊，**不 squash、不刪舊 Release/tag/Actions**。
5. 等 CI 全量綠（含 launch-core / launch-ui）。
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

## 待實機確認

模擬器驗不了的，累積在這裡等實機回報：

- 震動手感（VirtualKey 強度、各互動分級，1.0.11）
- 長檔名跑馬燈速度與點標題展開手感（1.0.10）
- 通知欄/鎖屏控制與 OEM 背景殺程序、重開機 resumption
- 覆蓋升級後權限自動跳框、刪除檔案的系統同意框
- 深色模式視覺、轉場與拖曳排序手感、40–50 小時長檔播放
- 實機耗電與流暢度、更新對話框版面
