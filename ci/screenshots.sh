#!/usr/bin/env bash
# README screenshot capture (manual workflow_dispatch only, see
# .github/workflows/screenshots.yml). Installs the released universal
# APK from ci-apk/, seeds demo tracks with real tags + artwork, switches
# the app to English + system dark mode, and captures the eight README
# screens into screenshots/. This is not a gate: it asserts only that
# each screen was reached, so a bad capture fails loudly instead of
# silently shipping a wrong screenshot.
set -euo pipefail
source "$(dirname "$0")/launch-common.sh"
mkdir -p screenshots

# --- demo library: silent MP3s with ID3 title/artist/album + cover art,
# so the library and player show realistic metadata. 64 kbps MPEG1
# Layer III frames are synthesised directly (no encoder dependency);
# durations are exact from the frame count.
python3 - <<'PYEOF'
import os, struct, zlib

def png_gradient(c1, c2, w=600, h=600):
    raw = b""
    for y in range(h):
        t = y / (h - 1)
        r = int(c1[0] + (c2[0] - c1[0]) * t)
        g = int(c1[1] + (c2[1] - c1[1]) * t)
        b = int(c1[2] + (c2[2] - c1[2]) * t)
        # Diagonal light band so covers do not look like flat colour.
        row = bytearray()
        for x in range(w):
            band = max(0.0, 1.0 - abs(x + y - w) / (w * 0.55)) * 46
            row += bytes((min(255, r + int(band)), min(255, g + int(band)), min(255, b + int(band))))
        raw += b"\x00" + bytes(row)
    def chunk(tag, data):
        return (struct.pack(">I", len(data)) + tag + data
                + struct.pack(">I", zlib.crc32(tag + data) & 0xffffffff))
    return (b"\x89PNG\r\n\x1a\n"
            + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(raw, 6)) + chunk(b"IEND", b""))

def id3(title, artist, album, art):
    def frame(fid, payload):
        return fid + struct.pack(">I", len(payload)) + b"\x00\x00" + payload
    def text(s):
        return b"\x03" + s.encode("utf-8")
    frames = (frame(b"TIT2", text(title)) + frame(b"TPE1", text(artist))
              + frame(b"TALB", text(album))
              + frame(b"APIC", b"\x03image/png\x00\x03\x00" + art))
    n = len(frames)
    sync = bytes(((n >> 21) & 0x7f, (n >> 14) & 0x7f, (n >> 7) & 0x7f, n & 0x7f))
    return b"ID3\x03\x00\x00" + sync + frames

def mp3(title, artist, album, seconds, art):
    out = bytearray(id3(title, artist, album, art))
    acc = 0.0
    for _ in range(int(seconds * 44100 / 1152)):
        acc += 208.979  # 64 kbps / 44.1 kHz frame size, padding alternates
        flen = 209 if acc >= 209 else 208
        if flen == 209:
            acc -= 209
            out += b"\xff\xfb\x52\x00" + b"\x00" * 205
        else:
            acc -= 208
            out += b"\xff\xfb\x50\x00" + b"\x00" * 204
    return bytes(out)

tracks = [
    ("Midnight Drive", "Nova Waves", "Night Signals", 214, (24, 78, 190), (116, 44, 168)),
    ("Ocean Breeze", "Luna Park", "Coastline", 187, (10, 130, 160), (30, 70, 170)),
    ("Morning Coffee", "Paper Planes", "Sunday Morning", 243, (196, 116, 44), (150, 58, 40)),
    ("City Lights", "Neon District", "Afterglow", 198, (90, 40, 160), (200, 60, 120)),
    ("Golden Hour", "Solstice", "Westbound", 221, (220, 150, 40), (180, 70, 50)),
    ("Rainy Window", "June Harbor", "Slow Days", 176, (50, 90, 130), (30, 50, 90)),
    ("The Long Way Home - Chapter 1", "Elena Marsh", "The Long Way Home", 3725, (40, 110, 80), (20, 60, 70)),
    ("Focus Session - Deep Work", "Atlas Mind", "Deep Work", 2700, (60, 60, 110), (30, 30, 60)),
]
os.makedirs("demo-music", exist_ok=True)
for title, artist, album, secs, c1, c2 in tracks:
    data = mp3(title, artist, album, secs, png_gradient(c1, c2))
    with open(f"demo-music/{title}.mp3", "wb") as fh:
        fh.write(data)
    print("demo track:", title, len(data))
PYEOF
for f in demo-music/*.mp3; do
  adb push "$f" "/sdcard/Music/$(basename "$f")" > /dev/null
done
adb shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Music/ > /dev/null 2>&1 || true

# --- install + first launch (permissions granted via the real dialogs) ---
adb shell uimode night yes > /dev/null 2>&1 || true
# Clean status bar for product shots (demo mode, best-effort).
adb shell settings put global sysui_demo_allowed 1 > /dev/null 2>&1 || true
adb shell am broadcast -a com.android.systemui.demo -e command enter > /dev/null 2>&1 || true
adb shell am broadcast -a com.android.systemui.demo -e command clock -e hhmm 0930 > /dev/null 2>&1 || true
adb shell am broadcast -a com.android.systemui.demo -e command battery -e level 100 -e plugged false > /dev/null 2>&1 || true
adb shell am broadcast -a com.android.systemui.demo -e command network -e wifi show -e level 4 > /dev/null 2>&1 || true
adb shell am broadcast -a com.android.systemui.demo -e command notifications -e visible false > /dev/null 2>&1 || true

APK="$(ls ci-apk/*universal*.apk | head -1)"
echo "Installing $APK"
adb install -r "$APK"
adb shell am start -W -n dev.pulse.kmp/.MainActivity
tap_permission_button 'Allow' 'permission-audio.png' > /dev/null || true
tap_permission_button 'Allow' 'permission-notification.png' > /dev/null || true
adb shell pm grant dev.pulse.kmp android.permission.READ_MEDIA_AUDIO || true
adb shell pm grant dev.pulse.kmp android.permission.POST_NOTIFICATIONS || true
dismiss_anr
# Dark mode: re-assert after launch (the pre-install call alone did not
# stick on the snapshot-restored emulator) and log the resulting mode.
adb shell cmd uimode night yes > /dev/null 2>&1 || adb shell uimode night yes > /dev/null 2>&1 || true
sleep 2
echo "uimode night: $(adb shell cmd uimode night 2>/dev/null || adb shell uimode night 2>/dev/null || echo unknown)"

# --- helpers ---
tap_xy() { # tap_xy <python-regex-on-dump> ; echoes nothing, returns 1 if absent
  dump_ui
  local xy
  xy="$(PATTERN="$1" python3 - <<'PYEOF' || true
import os, re
try:
    xml = open("window_dump.xml", encoding="utf-8", errors="ignore").read()
    m = re.search(os.environ["PATTERN"], xml)
    if m:
        x1, y1, x2, y2 = map(int, m.groups()[-4:])
        print(f"{(x1+x2)//2} {(y1+y2)//2}")
except Exception:
    pass
PYEOF
)"
  if [ -n "${xy:-}" ]; then adb shell input tap $xy; return 0; fi
  return 1
}
tap_text() { tap_xy "text=\"$1\"[^>]*bounds=\"\\[(\\d+),(\\d+)\\]\\[(\\d+),(\\d+)\\]\""; }
tap_desc() { tap_xy "content-desc=\"[^\"]*(?:$1)[^\"]*\"[^>]*bounds=\"\\[(\\d+),(\\d+)\\]\\[(\\d+),(\\d+)\\]\""; }
shot() { sleep 1; adb exec-out screencap -p > "screenshots/$1"; echo "captured $1"; }
must() { if ! "$@"; then echo "SCREENSHOT FAIL: $*"; dump_ui; grep -o 'text="[^"]*"' window_dump.xml | head -30 || true; exit 1; fi; }

# Wait for the demo library, then switch the app language to English.
# One relaunch retry: a slow first scan / missed permission dialog on a
# loaded emulator must not sink the whole capture.
if ! wait_for_text 'Midnight Drive' 20; then
  echo "demo tracks not visible yet; relaunching once"
  dismiss_anr
  adb shell am force-stop dev.pulse.kmp || true
  sleep 1
  adb shell am start -W -n dev.pulse.kmp/.MainActivity || true
  tap_permission_button 'Allow' 'permission-audio.png' > /dev/null || true
  tap_permission_button 'Allow' 'permission-notification.png' > /dev/null || true
  adb shell cmd uimode night yes > /dev/null 2>&1 || true
  wait_for_text 'Midnight Drive' 30 || { echo "demo tracks never appeared"; adb exec-out screencap -p > screenshots/debug-home.png || true; exit 1; }
fi
must tap_desc '設定|Settings'
wait_for_text 'English' 8 || true
must tap_text 'English'
wait_for_text 'Settings' 8 || true
adb shell input keyevent KEYCODE_BACK
wait_for_text 'Music Library' 8 || { echo "English library not reached"; exit 1; }
sleep 1
shot home.png

# --- seed favorites + a playlist through the real UI ---
track_menu() { # track_menu <title>: tap the row's overflow button
  dump_ui
  local xy
  xy="$(TITLE="$1" python3 - <<'PYEOF' || true
import os, re
xml = open("window_dump.xml", encoding="utf-8", errors="ignore").read()
# The Recently-added carousel repeats titles; the list row is the
# occurrence indented past the artwork column.
t = None
for cand in re.finditer(r'text="' + re.escape(os.environ["TITLE"]) + r'"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml):
    if 150 <= int(cand.group(1)) <= 300:
        t = cand
        break
if t:
    ty = (int(t.group(2)) + int(t.group(4))) // 2
    best = None
    for m in re.finditer(r'content-desc="Menu"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml):
        x1, y1, x2, y2 = map(int, m.groups())
        if best is None or abs((y1 + y2) // 2 - ty) < best[0]:
            best = (abs((y1 + y2) // 2 - ty), (x1 + x2) // 2, (y1 + y2) // 2)
    if best and best[0] < 120:
        print(f"{best[1]} {best[2]}")
PYEOF
)"
  if [ -n "${xy:-}" ]; then adb shell input tap $xy; return 0; fi
  return 1
}
for title in "Midnight Drive" "Golden Hour" "Ocean Breeze"; do
  must track_menu "$title"
  wait_for_text 'Add to favorites' 6 || true
  must tap_text 'Add to favorites'
  sleep 1
done
must tap_text 'Playlists'
wait_for_text 'Favorites' 8 || true
must tap_desc 'Create playlist'
wait_for_text 'Playlist name' 6 || true
adb shell input text 'Evening%sMix'
sleep 1
must tap_text 'Create'
sleep 1
adb shell input keyevent KEYCODE_BACK
wait_for_text 'Music Library' 8 || true
for title in "Midnight Drive" "City Lights" "Golden Hour"; do
  must track_menu "$title"
  wait_for_text 'Add to playlist' 6 || true
  must tap_text 'Add to playlist'
  wait_for_text 'Evening Mix' 6 || true
  must tap_text 'Evening Mix'
  sleep 2  # let the "1 added" toast clear
done

# --- playlists + favorites ---
must tap_text 'Playlists'
wait_for_text 'Evening Mix' 8 || true
shot playlists.png
must tap_text 'Favorites'
wait_for_text '3 songs' 8 || true
shot favorites.png
adb shell input keyevent KEYCODE_BACK
sleep 1
adb shell input keyevent KEYCODE_BACK
wait_for_text 'Music Library' 8 || true

# --- player, seek dialog, sleep dialog ---
must tap_text 'Midnight Drive'
wait_for_text 'Playback progress' 8 || { echo "player not reached"; exit 1; }
sleep 2
# Seek to roughly a third so the progress bar reads mid-track.
dump_ui
SEEK_XY="$(python3 - <<'PYEOF' || true
import re
xml = open("window_dump.xml", encoding="utf-8", errors="ignore").read()
m = re.search(r'content-desc="Playback progress"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
if m:
    x1, y1, x2, y2 = map(int, m.groups())
    print(f"{x1 + (x2 - x1) * 35 // 100} {(y1 + y2) // 2}")
PYEOF
)"
if [ -n "${SEEK_XY:-}" ]; then adb shell input tap $SEEK_XY; sleep 1; fi
shot player.png
must tap_desc 'Jump to time'
wait_for_text 'Jump' 6 || true
shot seek.png
adb shell input keyevent KEYCODE_BACK
sleep 1
must tap_desc 'Sleep timer'
wait_for_text 'Sleep timer' 6 || true
shot sleep.png
adb shell input keyevent KEYCODE_BACK
sleep 1
adb shell input keyevent KEYCODE_BACK
wait_for_text 'Music Library' 8 || true

# --- settings ---
must tap_desc 'Settings'
wait_for_text 'Appearance' 8 || true
shot settings.png
adb shell input keyevent KEYCODE_BACK
sleep 1

# --- notification shade (media controls while playing) ---
adb shell input keyevent KEYCODE_MEDIA_PLAY || true
sleep 2
adb shell cmd statusbar expand-notifications || true
sleep 2
# Swipe away emulator system notifications (serial console / keyboard)
# so the shade shot shows only the media controls. Best-effort: the
# card sits under the media controls; two swipes clear the group.
adb shell input swipe 800 1350 80 1350 250 || true
sleep 1
adb shell input swipe 800 1350 80 1350 250 || true
sleep 1
shot notification-shade.png
adb shell cmd statusbar collapse || true

ls -l screenshots/
echo "SCREENSHOTS DONE"
