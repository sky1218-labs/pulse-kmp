#!/usr/bin/env bash
# Agent backdoor verification (debug-only BroadcastReceiver,
# action dev.pulse.kmp.AGENT, DUMP permission). Drives the whole
# app through ADB broadcast commands and asserts the JSON state
# after each step, screenshots every screen, then installs the
# release APK and asserts the backdoor does not exist there.
# Runs inside the emulator step of .github/workflows/agent-verify.yml.
set -u
mkdir -p screenshots
PACKAGE="dev.pulse.kmp"
ACTION="dev.pulse.kmp.AGENT"
DEBUG_APK="$(ls androidApp/build/outputs/apk/debug/*.apk 2>/dev/null | head -1)"
RELEASE_APK="$(ls androidApp/build/outputs/apk/release/*universal*.apk 2>/dev/null | head -1)"
[ -n "$DEBUG_APK" ] || { echo "FAIL: debug APK not found"; exit 1; }
[ -n "$RELEASE_APK" ] || { echo "FAIL: release APK not found"; exit 1; }

fail() {
  echo "FAIL: $1"
  echo "== logcat PulseAgent =="
  adb logcat -d -s PulseAgent 2>/dev/null | tail -n 50
  echo "== logcat fatal =="
  adb logcat -d 2>/dev/null | grep -E "FATAL EXCEPTION|AndroidRuntime.*$PACKAGE" | tail -n 20
  exit 1
}

# Send one agent command. Extra args are am broadcast extras
# (--es/--ei/--el/--ef/--ez key value). Parses the ordered-broadcast
# result line: result=<code>, data="<escaped JSON>".
# Writes the decoded JSON to agent-last.json and echoes the code.
agent_raw() {
  adb shell am broadcast -a "$ACTION" -p "$PACKAGE" "$@" 2>&1
}
agent() {
  local raw code
  raw="$(agent_raw "$@")"
  code="$(printf '%s' "$raw" | python3 -c '
import json, re, sys
raw = sys.stdin.read()
match = re.search(r"result=(-?\d+)(?:, data=\"(.*)\")?\s*$", raw, re.M)
if not match:
    print("parse-error")
    sys.stderr.write("unparseable broadcast output: " + raw + "\n")
    sys.exit(0)
code, data = match.group(1), match.group(2)
payload = {}
if data:
    try:
        # am prints resultData unescaped inside data="..."; some
        # versions escape it, so accept both shapes.
        try:
            payload = json.loads(data)
        except Exception:
            payload = json.loads(json.loads("\"" + data + "\""))
    except Exception as error:
        sys.stderr.write("bad resultData JSON: %s\nraw: %s\n" % (error, raw))
        print("parse-error")
        sys.exit(0)
with open("agent-last.json", "w") as handle:
    json.dump(payload, handle)
print(code)
')"
  echo "agent $* -> result=$code $(cat agent-last.json 2>/dev/null)"
  [ "$code" = "1" ] || fail "agent command $* returned result=$code"
}
# agent_ok <cmd> [extras...]: command must return result=1 and ok:true.
ALL_COMMANDS="ping help nav back play pause toggle next prev play_track jump_queue play_next queue_add seek_to seek_by set_repeat set_shuffle set_speed set_volume queue favorite_toggle favorites playlists playlist_create playlist_add playlist_rename playlist_remove playlist_delete set_setting sleep_timer scan seed_fixtures clear_fixtures state answer_resume reset_state"
: > agent-covered.txt
agent_ok() {
  local command="$1"; shift
  echo "$command" >> agent-covered.txt
  agent --es cmd "$command" "$@"
  python3 -c '
import json, sys
payload = json.load(open("agent-last.json"))
sys.exit(0 if payload.get("ok") is True else 1)
' || fail "agent $command did not return ok:true"
}
# assert_state <python-expression-on-d> <label>: fetch state, evaluate.
assert_state() {
  agent_ok state
  python3 -c "
import json, sys
d = json.load(open('agent-last.json'))
sys.exit(0 if ($1) else 1)
" || fail "state assertion failed: $2"
}
# poll_state <python-expression-on-d> <label> <tries>
poll_state() {
  local tries="${3:-30}" i
  for i in $(seq 1 "$tries"); do
    agent_ok state
    if python3 -c "
import json, sys
d = json.load(open('agent-last.json'))
sys.exit(0 if ($1) else 1)
"; then
      echo "poll OK: $2"
      return 0
    fi
    sleep 2
  done
  fail "poll timed out: $2"
}

echo "== install debug APK: $DEBUG_APK =="
adb install -r "$DEBUG_APK" || fail "debug install"
adb shell pm grant "$PACKAGE" android.permission.READ_MEDIA_AUDIO || true
adb shell pm grant "$PACKAGE" android.permission.POST_NOTIFICATIONS || true
adb logcat -c
adb shell am start -W -n "$PACKAGE/.MainActivity" || fail "launch"
sleep 5
adb shell pidof "$PACKAGE" > /dev/null || fail "app process not running after launch"

echo "== ping + help =="
agent_ok ping
agent_ok help
python3 -c "
import json, sys
d = json.load(open('agent-last.json'))
commands = d.get('commands') or d.get('commandNames') or []
names = [c.get('name') if isinstance(c, dict) else c for c in commands]
expected = \"$ALL_COMMANDS\".split()
missing = [c for c in expected if c not in names]
print('help commands:', len(names), 'missing:', missing)
sys.exit(0 if not missing else 1)
" || fail "help does not list every command"

echo "== seed fixtures + scan =="
agent_ok seed_fixtures
# MediaStore metadata may lag the seed; rescan while polling.
for attempt in $(seq 1 18); do
  agent_ok scan
  sleep 5
  if agent --es cmd state && python3 -c "import json,sys; d=json.load(open('agent-last.json')); sys.exit(0 if d.get('trackCount',0) >= 5 else 1)"; then
    break
  fi
  [ "$attempt" = 18 ] && fail "trackCount>=5 after seed+scan"
done

echo "== navigate every screen + screenshot =="
for screen in home playlists favorites scanner settings player; do
  agent_ok nav --es screen "$screen"
  assert_state "d.get('screen') == '$screen'" "screen == $screen"
  sleep 1
  adb exec-out screencap -p > "screenshots/screen-$screen.png" || true
  [ -s "screenshots/screen-$screen.png" ] || fail "screenshot screen-$screen.png empty"
done

echo "== playback =="
agent_ok play_track --es title pulse-agent-05
poll_state "d.get('isPlaying') is True" "isPlaying after play_track" 15
assert_state "bool(d.get('currentTitle'))" "currentTitle non-empty"
agent_ok seek_to --el position_ms 3000
sleep 1
assert_state "d.get('positionMs', 0) >= 2500" "positionMs>=2500 after seek_to 3000"
agent_ok seek_by --el delta_ms 2000
agent_ok pause
poll_state "d.get('isPlaying') is False" "isPlaying false after pause" 10
agent_ok play
poll_state "d.get('isPlaying') is True" "isPlaying after play" 10
agent_ok next
agent_ok prev
echo "== toggle / jump_queue / play_next / queue_add =="
agent_ok toggle
poll_state "d.get('isPlaying') is False" "toggle pauses" 10
agent_ok toggle
poll_state "d.get('isPlaying') is True" "toggle resumes" 10
agent_ok jump_queue --ei index 0
assert_state "d.get('queueIndex') == 0" "jump_queue to index 0"
agent_ok play_next --es title pulse-agent-03
agent_ok queue_add --es title pulse-agent-04
agent_ok queue
python3 -c '
import json, sys
d = json.load(open("agent-last.json"))
size = d.get("queueSize", len(d.get("queue") or d.get("trackIds") or []))
sys.exit(0 if size >= 5 else 1)
' || fail "queue broken after play_next/queue_add"

echo "== queue / favorites / playlists =="
agent_ok queue
python3 -c '
import json, sys
d = json.load(open("agent-last.json"))
queue = d.get("queue") or d.get("queueIds") or []
size = d.get("queueSize", len(queue))
sys.exit(0 if size >= 5 else 1)
' || fail "queue length < 5"
agent_ok favorite_toggle
agent_ok favorites
python3 -c '
import json, sys
d = json.load(open("agent-last.json"))
count = d.get("favoriteCount")
if count is None:
    count = len(d.get("favorites") or d.get("favoriteIds") or [])
sys.exit(0 if count >= 1 else 1)
' || fail "favorites empty after favorite_toggle"
assert_state "d.get('favoriteCount', 0) >= 1" "favoriteCount>=1"
echo "== playlist full flow =="
agent_ok state
TRACK_ID="$(python3 -c "import json; print(json.load(open('agent-last.json')).get('currentId',''))")"
[ -n "$TRACK_ID" ] || fail "no currentId for playlist flow"
agent_ok playlist_create --es name AgentVerify
PLAYLIST_ID="$(python3 -c "import json; print(json.load(open('agent-last.json')).get('playlistId',''))")"
[ -n "$PLAYLIST_ID" ] || fail "playlist_create returned no playlistId"
agent_ok playlist_add --es playlist_id "$PLAYLIST_ID" --es track_id "$TRACK_ID"
agent_ok playlists
python3 -c "
import json, sys
d = json.load(open('agent-last.json'))
mine = [p for p in d.get('playlists', []) if p.get('id') == '$PLAYLIST_ID']
sys.exit(0 if mine and mine[0].get('trackCount', 0) >= 1 else 1)
" || fail "playlist_add not reflected in playlists"
agent_ok playlist_rename --es playlist_id "$PLAYLIST_ID" --es name AgentRenamed
agent_ok playlists
python3 -c "
import json, sys
d = json.load(open('agent-last.json'))
mine = [p for p in d.get('playlists', []) if p.get('id') == '$PLAYLIST_ID']
sys.exit(0 if mine and mine[0].get('name') == 'AgentRenamed' else 1)
" || fail "playlist_rename not reflected"
agent_ok nav --es screen "playlist:$PLAYLIST_ID"
assert_state "d.get('screen') == 'playlist:$PLAYLIST_ID'" "nav playlist detail"
sleep 1
adb exec-out screencap -p > screenshots/screen-playlist-detail.png || true
[ -s screenshots/screen-playlist-detail.png ] || fail "playlist detail screenshot empty"
agent_ok playlist_remove --es playlist_id "$PLAYLIST_ID" --es track_id "$TRACK_ID"
agent_ok playlists
python3 -c "
import json, sys
d = json.load(open('agent-last.json'))
mine = [p for p in d.get('playlists', []) if p.get('id') == '$PLAYLIST_ID']
sys.exit(0 if mine and mine[0].get('trackCount', 1) == 0 else 1)
" || fail "playlist_remove not reflected"
agent_ok playlist_delete --es playlist_id "$PLAYLIST_ID"
agent_ok playlists
python3 -c "
import json, sys
d = json.load(open('agent-last.json'))
sys.exit(0 if all(p.get('id') != '$PLAYLIST_ID' for p in d.get('playlists', [])) else 1)
" || fail "playlist_delete not reflected"

echo "== modes / settings / sleep =="
agent_ok set_speed --ef speed 1.25
assert_state "abs(d.get('speed', 0) - 1.25) < 0.01" "speed == 1.25"
agent_ok set_repeat --es mode all
assert_state "str(d.get('repeatMode', '')).lower() in ('all', 'repeat_all', '2')" "repeatMode all"
agent_ok set_shuffle --ez enabled true
agent_ok set_volume --ef volume 0.5
agent_ok sleep_timer --ei minutes 30
agent_ok sleep_timer --ei minutes 0

echo "== set_setting every whitelist key =="
agent_ok set_setting --es key skip_forward_seconds --ei value 15
agent_ok set_setting --es key skip_backward_seconds --ei value 5
agent_ok set_setting --es key auto_resume --ez value true
agent_ok set_setting --es key haptics --ez value true
agent_ok set_setting --es key stop_at_track_end --ez value false
agent_ok set_setting --es key dark_mode --ez value true
agent_ok set_setting --es key dark_mode --ez value false
agent_ok set_setting --es key locale --es value en
agent_ok set_setting --es key locale --es value zh-TW
agent_ok set_setting --es key default_speed --ef value 1.0
agent_ok set_setting --es key default_volume --ef value 0.8
agent_ok set_setting --es key sleep_fade_out --ez value true
agent_ok set_setting --es key sleep_fade_seconds --ei value 10
assert_state "d.get('ok') is True" "state ok after set_setting batch"

echo "== answer_resume (no prompt: ok or explicit error, never crash) =="
RESUME_RAW="$(agent_raw --es cmd answer_resume --ez jump true)"
echo "answer_resume output: $RESUME_RAW"
printf '%s' "$RESUME_RAW" | grep -qE 'result=(1|2)' \
  || fail "answer_resume returned neither ok nor explicit error"
echo "answer_resume" >> agent-covered.txt
adb shell pidof "$PACKAGE" > /dev/null || fail "app died on answer_resume"

echo "== negative tests: unknown command / bad params must return result=2 =="
for bad in "--es cmd no_such_command" "--es cmd nav --es screen nowhere" "--es cmd set_setting --es key evil_key --ez value true" "--es cmd seek_to --es position_ms notanumber"; do
  BAD_RAW="$(agent_raw $bad)"
  echo "negative [$bad] -> $BAD_RAW"
  printf '%s' "$BAD_RAW" | grep -q 'result=2' \
    || fail "negative test [$bad] did not return result=2"
done
adb shell pidof "$PACKAGE" > /dev/null || fail "app died on negative tests"

echo "== back + cleanup =="
agent_ok nav --es screen home
agent_ok back
agent_ok reset_state --es scope favorites
assert_state "d.get('favoriteCount', -1) == 0" "favoriteCount zero after reset favorites"
agent_ok clear_fixtures
agent_ok reset_state --es scope positions

echo "== command coverage =="
python3 -c "
covered = sorted(set(open('agent-covered.txt').read().split()))
expected = \"$ALL_COMMANDS\".split()
missing = [c for c in expected if c not in covered]
print('COVERAGE: %d/%d commands exercised' % (len(expected) - len(missing), len(expected)))
print('covered:', ' '.join(covered))
print('missing:', ' '.join(missing) if missing else '(none)')
raise SystemExit(1 if missing else 0)
" || fail "not every agent command was exercised"

echo "== release isolation: backdoor must not exist =="
adb uninstall "$PACKAGE" || fail "uninstall debug"
adb install -r "$RELEASE_APK" || fail "release install"
adb shell pm grant "$PACKAGE" android.permission.READ_MEDIA_AUDIO || true
adb shell pm grant "$PACKAGE" android.permission.POST_NOTIFICATIONS || true
adb logcat -c
adb shell am start -W -n "$PACKAGE/.MainActivity" || fail "release launch"
sleep 5
adb shell pidof "$PACKAGE" > /dev/null || fail "release process not running"
RELEASE_PING="$(agent_raw --es cmd ping)"
echo "release ping output: $RELEASE_PING"
if printf '%s' "$RELEASE_PING" | grep -q 'result=1'; then
  fail "release APK answered agent ping (backdoor leaked into release)"
fi
if printf '%s' "$RELEASE_PING" | grep -q 'data='; then
  fail "release APK returned resultData for agent ping"
fi
printf '%s' "$RELEASE_PING" | grep -q 'result=0' \
  || fail "release ping did not return result=0"
if adb logcat -d -s PulseAgent 2>/dev/null | grep -q PulseAgent; then
  fail "release APK emitted PulseAgent log lines"
fi
adb exec-out screencap -p > screenshots/screen-release-home.png || true

echo "== fatal check =="
if adb logcat -d | grep -E "FATAL EXCEPTION|AndroidRuntime.*$PACKAGE"; then
  fail "crash detected"
fi
echo "AGENT VERIFY OK: debug backdoor drives every screen; release has no backdoor"
