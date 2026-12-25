# MAINTENANCE — Pulse KMP 維護手冊

給後續維護者（人或 AI）的操作手冊。規則的「為什麼」在
`docs/DECISIONS.md`；本文件只寫「怎麼做」與「踩過的坑」。

## 0. 文件地圖

| 文件 | 用途 | 何時更新 |
|---|---|---|
| `README.md` | 專案介紹、功能、下載、建置入口 | 功能增減時 |
| `CHANGELOG.md` | 每版變更（App 內更新對話框抓的就是這裡的章節） | 每次發布必寫 |
| `AGENTS.md` | 專案工作規則（性能、相容、版號、發布） | 規則變更時 |
| `docs/DECISIONS.md` | 每個重要決策的理由、來源、根因紀錄（字母編號） | 每個非平凡改動必加一條 |
| `docs/VERSIONS.md` | 鎖定的工具鏈/依賴版本與升級政策 | 升版時同 commit 更新 |
| `docs/COLOR_PALETTE.md` | 正式色票與對比數字（色彩的唯一權威） | 色票變更時 |
| `docs/KMP_BEST_PRACTICES.md` | KMP/建置最佳實踐查證紀錄 | 新查證時追加 |
| `docs/UI.md` | 舊版設計合約（歷史文件，多處已被取代，見其開頭說明） | 不再更新 |
| `docs/UI_AUDIT.md` | 設計規格 vs 實作對照表 | UI 大改時 |
| `docs/MAINTENANCE.md` | 本手冊 | 流程或坑有新增時 |

## 1. 專案結構與模組職責

```
shared/       KMP 共用邏輯（commonMain）：模型、排序（含方向）、
              搜尋、掃描合併、續播判斷、版本比較、Markdown 解析、
              觸覺政策、睡眠剩餘計算、氛圍色數學、i18n 字串。
              jvmTest 單元測試（commonTest）。iOS target 只為結構
              宣告，不出貨 iOS App。
androidApp/   Jetpack Compose UI + Media3 播放（ExoPlayer +
              MediaSessionService 前台服務）、MediaStore 掃描、
              library.json 持久化、框架 SQLite 播放位置。
              設計 token 在 ui/PulseTokens.kt。
ci/           CI 模擬器驗證腳本（launch-common.sh 共用 setup
              + launch-core.sh / launch-ui.sh 兩組 gate）。
.github/      ci.yml（測試+Lint+模擬器真播放驗證）、
              release.yml（tag 觸發簽名發布）。
```

關鍵檔案速查：

- `androidApp/.../playback/PulsePlaybackService.kt` — 媒體服務、
  通知、自訂命令（愛心/快進/快退）。
- `androidApp/.../playback/PlaybackStore.kt` — 播放狀態快照與
  位置存檔節流（前景 500ms、背景 10s）。
- `androidApp/.../data/PositionStore.kt` — SQLite 播放位置。
- `androidApp/.../data/LibraryRepository.kt` — library.json 讀寫。
- `androidApp/.../MainActivity.kt` + `PermissionPolicy.kt` —
  權限依序請求邏輯。
- `androidApp/.../ui/PulseTokens.kt` — 所有視覺值（唯一來源）。
- `gradle/libs.versions.toml` — 版本目錄，含
  `versionName`/`versionCode`（發布時改這裡）。

## 2. 建置與測試

環境：JDK 17（Temurin）、Android SDK platform 37.1、
build-tools 36.0.0。不要用 JDK 25 跑 AGP 9。

```bash
# 單元測試（shared JVM + Android）
./gradlew :shared:jvmTest :androidApp:testDebugUnitTest

# Lint（NewApi 必須乾淨：minSdk 24，API 26+ 呼叫要加守衛）
./gradlew :androidApp:lintDebug

# Debug APK
./gradlew :androidApp:assembleDebug

# Release（需簽名屬性，見 §3；無屬性時產出未簽名包）
./gradlew :androidApp:assembleRelease :androidApp:bundleRelease
```

CI（`.github/workflows/ci.yml`）job（DECISIONS (ah) 拆分後）：

1. `test`（測試 + Lint，快取唯讀）與 `release-apk`（簽名
   release APK，臨時 CI 金鑰，Gradle 快取唯一寫入者）平行；
   CI 不建 assembleDebug（無消費者）。docs-only commit
   （`**.md`）跳過 CI，tag 發布仍跑完整測試。
2. `launch-core` / `launch-ui` — 只等 `release-apk` 的並行
   模擬器 gate（共用 `ci/launch-common.sh`）：core 跑真播放、
   睡眠倒數、續播、長檔；ui 跑轉場截圖、通知欄按鈕、收藏、
   排序方向、觸覺設定、權限情境、長檔名 marquee。**這是
   發布前最重要的驗證**：歷史上出過「debug 全綠、release
   一開就閃退」的事故。兩 job 不跑 Gradle、不寫 Gradle 快取，
   SDK 快取只含 emulator + system image。
3. `lockfiles` — 手動觸發（workflow_dispatch），升版後重產
   Gradle lockfile 再 commit 回來（快取唯讀）。
分級驗證（DECISIONS (ah)）：每次 push 跑快速路徑
（`test` + `release-apk`，暖快取約 1–2 分鐘）；`launch-ui`
只在 ui/res/playback/launch-ui 腳本變更時跑、`launch-core`
只在 playback/data/shared/launch-core 腳本變更時跑，
workflow/gradle/manifest 變更兩者都跑；每日排程（18:00 UTC）
與手動 dispatch（`full_gates=true`）全量跑，dispatch
`full_gates=false` 只跑快速路徑。**打 tag 發布前，main
commit 必須是全量 gate 綠的**（手動 dispatch 全量或等每日
排程），不要只憑快速路徑綠就發布。

4. `cache-cleanup.yml` — 每週清本 repo 過期/重複 Actions
   cache（gradle-home 只留最新 2 份；SDK/AVD 基礎快取不因
   年齡刪）。失敗只重跑失敗 job：`gh run rerun <id> --failed`，
   runner 不能從 job 中間續跑，靠快取跳過重活。

CI 速度與穩定性（DECISIONS (ab)，2026-12-04 修復）：

- **AVD snapshot 快取**：`~/.android/avd/*` + `~/.android/adb*`
  以 `avd-34-google_apis-x86_64-pixel_6-v2` 為 key 快取；
  miss 時先生成乾淨 snapshot，正式跑以
  `force-avd-creation: false` + `-no-snapshot-save` 恢復。
  改 API level/target/arch/profile 或系統映像大更新時，
  把 key 後綴往上加，否則會恢復到不相容的 AVD。
- **SDK 快取**：platforms/build-tools/emulator/system-images
  以 actions/cache 存（固定 key），install step 檢查目錄
  存在就跳過 sdkmanager；miss 時自動退回下載，不會壞。
- **Gradle 快取**：只用 setup-gradle 內建快取（Gradle User
  Home 含 build cache）。不要再加自訂 build-cache
  actions/cache：與內建存同一目錄，且 exact-key 命中時
  永不回存，會凍結（DECISIONS (ac) 實證）。setup-gradle 的
  gradle-home 條目 key 含 commit SHA，每 commit 每個有跑
  Gradle 的 job 會新增一份 ~4.8 MB——屬正常，靠 7 天未讀
  刪除 + 10 GB LRU 收斂；不要讓不跑 Gradle 的 job 也寫
  快取（launch job 已不設 Gradle，lockfiles 唯讀）。
- **flake 規則**：gate 不准拿掉或改假通過；重試只准用在
  已證明的基礎設施 flake（例如模擬器 ANR），且要在
  DECISIONS 記錄。已知 flake：冷開機負載下 launcher ANR
  蓋住畫面 → 已由 snapshot 開機 + 開機穩定等待 +
  `dismiss_anr` 連續 3 次 force-stop launcher 處理。
- 改前基準（2026-12-04 量測）：CI 程式碼變更時 launch-test
  714–777s、build 182–187s；模擬器冷開機 ~39s；
  sdkmanager 下載 39–54s；文件-only 的 run 曾因 ANR flake
  連續失敗 2 次、第 3 次才過。
- 改後（2026-12-04，文件/CI-only 變更，Gradle 任務多為
  cache hit，build 數字不可直接與程式碼變更時相比；
  launch-test 模擬器步驟可比）：暖快取 run 47227986441
  總時長 497s（launch-test 493s、build 52s），attempt 1
  通過、零 ANR；模擬器步驟 336–371s（改前 402–435s）；
  sdkmanager 安裝步驟 6s（改前 39–54s）；snapshot 開機
  ~12s（改前冷開機 ~39s）。冷快取 run（含一次性 snapshot
  生成與 cache stage-out）約 620–633s。
- 第二輪改後（DECISIONS (ac)，2026-12-04）：暖快取 run
  47264571461 總時長 **399s**（build 66s、launch-core
  251s、launch-ui 328s）；build job Gradle step 26s
  （66/135 FROM-CACHE）。Release dry-run（workflow_dispatch，
  不發版）暖快取 96s（build step 41s、test 48s 並行）；
  舊單 job 實測 337s。注意新 job 名的 Gradle 快取首跑
  冷（build step 曾 402s），第二次起才暖。
- 量測方法：Actions API 看 job/step 耗時，失敗看 job log；
  歷史 runs 不要刪（2026-12-04 規則），量測才有依據。

驗證標準（發布前全過才算完成）：全測試綠 + Lint 無 error +
CI 綠 + 模擬器 gate 全過 + Release 綠 + 拆包核對（套件名、
versionCode、權限、service 宣告、簽名憑證與上一版一致）。
模擬器通過 ≠ 實機通過：實機手感、耗電、OEM 背景行為一律
列為「待實機確認」，不要用模擬器數字冒充。

## 3. 發布流程檢查清單

1. **改版號**：`gradle/libs.versions.toml` 的 `versionName`
   與 `versionCode`（versionCode 每次 +1，不得重用）。
2. **寫 CHANGELOG**：在 `CHANGELOG.md` 最上方加
   `## X.Y.Z — 標題 (YYYY-MM-DD)` 章節，條列完整變更。
   Release workflow 會擷取該章節當 Release 內文，App 內
   更新對話框也會抓它渲染——寫不完整，App 裡就看不完整。
3. **寫 DECISIONS**：非平凡改動在 `docs/DECISIONS.md` 追加
   一條（字母接續），寫根因、做法、來源。
4. **commit 疊加推送**：正常往後疊 commit。**不要 squash、
   不要刪舊 Release/tag/Actions 紀錄**（2026-12-04 規則，
   除非用戶明說要刪）。
5. **等 CI 綠**（含 launch-core / launch-ui gate）。
6. **打 tag** `vX.Y.Z` 推送 → `release.yml` 自動建簽名
   APK（arm64-v8a / armeabi-v7a / universal）+ AAB、驗簽名、
   發 GitHub Release。
7. **發布後核對**：Release 資產齊全、SHA-256 與 GitHub
   digest 一致、拆包檢查（套件名 `dev.pulse.kmp`、版號、
   `POST_NOTIFICATIONS`、正確的 Media3 service action）、
   簽名憑證與上一版相同（覆蓋升級保留資料的前提）。
8. **回報**：下載連結、APK 體積與上一版的差額、驗證證據、
   待實機確認清單。

簽名注意事項：

- 簽名只經 Gradle 屬性注入（`pulse.keystoreFile`、
  `pulse.keystorePassword`、`pulse.keyAlias`、
  `pulse.keyPassword`，或對應 `PULSE_*` 環境變數；CI 用
  repo secrets `ANDROID_KEYSTORE_BASE64` 等）。
- **密碼與金鑰值絕不寫入文件、程式碼、log 或報告。**
- 同套件名 + 同簽名 = 可覆蓋升級、資料保留；換簽名或換
  套件名會讓用戶被迫重裝且資料重置，屬重大變更需先確認。
- `library.json` schema 只做加法變更（新欄位給預設值），
  保證舊版能讀新檔；SQLite 位置表同理只加不刪。

## 4. 常見問題排除（踩過的坑）

| 症狀 | 原因 | 修法 |
|---|---|---|
| 點歌沒聲音、播放永遠不開始 | Manifest 的 service action 少了 "3"：寫成 `androidx.media.session.MediaSessionService`，正確是 `androidx.media3.session.MediaSessionService`；SessionToken 解析不到，controller 連不上，服務沒啟動 | 改正確字串；CI gate 驗證 service 建立 + controller 連接 + state=PLAYING（DECISIONS (i-2)） |
| 通知欄完全沒媒體控制（權限已給也沒） | 覆寫已棄用的 `onConnect` 並從 `super.onConnect()` 衍生命令集；Media3 1.11 棄用預設回傳 EMPTY 命令集 + NOT_IMPLEMENTED 標記，衍生後標記消失 → 所有控制器（含內部通知控制器）拿到空命令集 → `shouldShowNotification()` 永遠 false | 改覆寫 `onConnectAsync`，以預設結果為基礎增刪命令；CI 檢查比對 `NotificationRecord` + `pkg=dev.pulse.kmp`（舊的 grep 檢查是假陽性）（DECISIONS (s)） |
| 通知控制沒出現（Android 13+） | `POST_NOTIFICATIONS` 只宣告未請求，系統靜默抑制；CI 預授權會遮住此 bug | 執行期請求；CI 不預授權，改驗證對話框真的跳出（DECISIONS (s)/(t)） |
| 覆蓋升級後權限框不自動跳 | 「已請求」旗標在 `launch()` 之前就寫入，框被壓下就永久封鎖；兩個權限在 onCreate 連續 launch，系統只顯示一個 | 旗標改在結果回呼寫入；權限依序請求（音樂→通知串回呼）；換新旗標鍵讓舊用戶補跳一次（DECISIONS (t)） |
| Release 版一開就閃退（debug 正常） | minify+shrink 開啟但 `proguard-rules.pro` 是空的，且 CI 只跑 debug 測試、從沒啟動過 release APK | 完整 keep rules + CI launch-test 啟動簽名 release APK 驗證；改 R8 設定後必跑 launch-test（KMP_BEST_PRACTICES §6） |
| 重開 App 後播放位置被清零 | 播放器未綁定時 snapshot 回傳 pending 佔位（position=0），存檔無條件寫入覆蓋已存位置 | pending 快照不得覆蓋已存位置；強制存檔點（暫停/切歌/seek 完成/背景）繞過節流（DECISIONS (m)） |
| 睡眠定時剩餘時間不跳 | 剩餘文字在外層畫面重組時算一次，而進度隔離讓外層幾乎不重組 | 獨立葉子元件每秒 tick 只更新標籤；定時本身仍在服務/alarm 跑（DECISIONS (v)） |
| 切頁時兩頁文字重疊 | AnimatedContent 同時渲染兩頁 + 滑出距離不足 + 畫面無不透明背景 | 每頁不透明背景 + 全寬滑動、無交叉淡入（DECISIONS (n)） |
| CI 紅：lockfile 過期 | 升版後沒重產 lockfile | 跑 CI 的 `lockfiles` job（workflow_dispatch）或本地 `--write-locks` 後 commit |
| bundleRelease 失敗（shrunk-resources） | ABI splits + 資源壓縮與 bundle 衝突 | release.yml 已處理：先以 `-Ppulse.noSplits=true` 建 AAB 暫存，再 clean 建 split APK，不要改這個順序 |
| 搜尋結果混入不相關歌曲 | 整串 contains 且多關鍵字當一整串、不比對 displayTitle | shared `TrackSearch`：空白分詞、每詞都必須是某欄位子字串（AND）、不模糊（DECISIONS (s)） |

## 5. 依賴升級規則

- **精確鎖版**：version catalog + wrapper + lockfiles 全鎖，
  不浮動；release 路徑不用 alpha/beta/rc。
- **最新 LTS/stable**：新依賴或升版先查官方來源確認為最新
  穩定版，並受 JetBrains KMP 相容表約束（Kotlin/AGP/Gradle
  三者相容優先於單一最新）。
- **一次升一軸**：Kotlin → AGP/Gradle → Compose → Media3，
  每軸跑完整驗證（測試 + release 建置 + 拆包核對），
  同 commit 更新 `docs/VERSIONS.md`。
- **原生優先、零新增優先**：新需求先找 Android/Compose/
  Media3 原生 API；加第三方庫要在 DECISIONS 寫明理由與
  體積代價（APK 差額以 CI 實測為準）。
- CI actions 用 SHA pin，升版時同步更新 VERSIONS.md 的表。

## 6. 新功能決策流程

1. 先查官方文件/成熟做法（Android Developers、Media3、
   JetBrains），不要憑印象手刻平台行為。
2. 原生 API 能做就用原生；要加庫 → DECISIONS 記錄理由+體積。
3. 純邏輯放 `shared` commonMain 並寫單元測試；平台行為放
   androidApp。
4. 視覺值只用 `PulseTokens`，色彩以 `docs/COLOR_PALETTE.md`
   為準；新元件先看有無既有共用元件可重用。
5. 註解只留必要的：決策理由、已知坑警告、複雜邏輯、
   公開 API 文件；不要寫版本標記（「v1.0.x 加入」）、不要
   重述程式碼。歷史敘事寫 DECISIONS，不寫註解。
6. 完成後：全測試 + Lint + CI（含 launch gate）全綠才發布；
   CHANGELOG + DECISIONS 同步；實機未驗的項目如實列出。

性能紅線（詳見 AGENTS.md）：播放進度不得觸發整頁重組；
位置存檔走節流/事件路徑，不逐 tick 寫檔；滑桿拖動顯示
草稿、放開才提交；封面解碼在背景執行緒；背景計時在服務
不在 UI；背景快照節奏 10 秒（DECISIONS (u)）。

## 7. 發布與歷史規則（2026-12-04 起）

- commit 歷史保留、往後疊加，**不 squash 成單一 commit**。
- 舊 Release、tag、Actions 紀錄**不刪除**，除非用戶明說。
- 每次發布回報 APK 體積差額（原生優先、最小安裝包原則）。

## 8. 待實機確認清單（滾動更新）

模擬器驗不了、需用戶實機回報的項目（截至 v1.0.8）：

- 通知欄/鎖屏媒體控制與 OEM 背景殺程序行為
- 覆蓋升級後權限自動跳框（v1.0.6 修復路徑）
- 觸覺回饋強度手感（v1.0.8）
- 更新對話框 Markdown 渲染版面（需有更新可用時）
- 深色模式視覺、轉場流暢度、拖曳排序手感、滑桿手感
- 刪除檔案的系統同意對話框
- App 內更新走到系統安裝對話框
- 40–50 小時真實長檔長時間播放
- 實機耗電與流暢度
- 睡眠倒數三處顯示與跳動（v1.0.7）
