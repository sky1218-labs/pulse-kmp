# CI/CD 加速報表（2026-12-25 實測）

數字全部來自 GitHub Actions API（run/job/step 時間戳）與
`gh cache list`，不是估計；「之後大概多久」一節是依實測推估，
前提有標明。決策背景見 `docs/DECISIONS.md` (ah)，分級規則見
`docs/MAINTENANCE.md`。

## 時間花在哪（優化前，暖快取 run 51744865411）

| Job | 耗時 | 備註 |
|---|---|---|
| build（測試+Lint+debug+release） | 1m09s | Gradle 一步 26s |
| launch-core | 4m17s | 模擬器 gate 本體為主 |
| launch-ui | 7m54s | 前置約 52s（SDK 快取還原 21s、AVD 還原 23s），gate 本體 6m58s |
| **CI 總牆鐘** | **9m17s** | launch-ui 是關鍵路徑 |

冷快取（20 天未用被淘汰，run 51739389431）：總時長 19m03s，
build job 10m12s（Gradle 一步 9m19s：下載依賴 + 全量編譯 +
Lint + 兩個 APK）。快取命中與否是冷暖差距主因：同一 Gradle
一步暖快取 26s、冷快取 559s。

Release（v1.0.10，run 51746223996）：總時長 4m23s，test 38s
與 build 3m47s 平行（bundle→clean→APK 序列）、publish 23s。

## 怎麼做加速的

1. **分級驗證**：每次 push 只跑快速路徑（test + release-apk
   平行）；launch-ui 只在 ui/res/playback/launch-ui 腳本變更
   時跑，launch-core 只在 playback/data/shared/launch-core
   腳本變更時跑，workflow/gradle/manifest 變更兩者都跑；
   每日排程與手動 dispatch 全量。打 tag 前 main 必須全量綠。
2. **build job 拆分**：test（快取唯讀）與 release-apk 平行，
   launch gate 只等 release-apk，不等測試；CI 不再建無消費者
   的 assembleDebug。
3. **Release AAB/APK 拆平行 job**（原本 bundle→clean→APK
   序列）；test job 保留（與 build 平行，拿掉省分鐘不省牆鐘）。
4. **docs/devcontainer/cache-cleanup-only commit 跳過 CI**。
5. **快取治理**：每 workflow 只留一個 Gradle 快取寫入者
   （其餘 cache-read-only）；emu 快取 restore/save 分離
   （失敗也存）；每週 cache-cleanup workflow 清 per-commit
   gradle-home（留最新 2 份）/重複/14 天未用條目，SDK/AVD
   基礎快取保留；artifact 保留期 90 天→7–14 天。
6. **失敗只重跑失敗 job**（`gh run rerun <id> --failed`）；
   runner 用完即丟不能中途續跑，靠快取跳過重活。真正保留
   階段增量驗證走 Codespaces：repo 已加 `.devcontainer`
   （JDK 17 + Android SDK 預裝，約 0.5 GB，不裝模擬器映像），
   存取打通需帳號互動授權 codespace scope，未打通前未驗證。
7. gate 穩定性根因修復：launcher ANR 退回重試、長檔名 gate
   測試曲 5s→60s（播完自動跳下一首曾讓斷言看不到標題）、
   artifact 版面（mapping.txt 改變共同祖先目錄曾讓 launch
   找不到 APK）。

## 快了多少（實測）

| 路徑 | 優化前 | 優化後 | 差異 |
|---|---|---|---|
| 一般 push（非 UI/播放變更） | 9m17s 全量（51744865411） | **2m12s 快速路徑**（51750382573，test 1m53s、release-apk 45s、launch 兩 job skipped） | **-76%** |
| 全量 CI（workflow/UI 變更） | 9m17s | 9m29s（51749138289） | +2%（gate 本體時間主導，屬 run 間變異；launch 啟動點提前約 20s） |
| Release | 4m23s（51746223996，正式發布） | 3m26s（51750715506，dry-run，publish 步驟 gated） | -22% |
| docs-only commit | 9 分鐘級全量 | 跳過 CI（0） | -100% |
| Actions cache 總量 | 約 9.20 GB（29 條） | 6.37 GiB（18 條） | 手動清掉已淘汰的 emu v2 快取 1.69 GiB、舊 gradle 依賴/build-cache 重複約 480 MiB、舊 gradle-home 8 份約 34 MiB；每週自動清理防再累積 |

## 之後做同樣構建/測試大概多久（推估，前提：快取暖）

- 一般 push（邏輯/文件外小改）：**約 2–2.5 分鐘**。
- 只改 UI：快速路徑 + launch-ui，**約 9–10 分鐘**。
- 只改播放/資料/shared：快速路徑 + launch-core，**約 5–6 分鐘**。
- 全量（workflow/gradle 變更、每日排程、發布前）：**約 9.5 分鐘**。
- Release 發布：**約 3.5–4.5 分鐘**。
- 冷快取（久未跑、快取被淘汰）：全量可達 **約 19 分鐘**，
  主因 Gradle 冷編譯；每日排程全量跑可讓快取保持溫暖。
