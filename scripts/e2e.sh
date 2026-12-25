#!/usr/bin/env bash
# エミュレーターで、時刻の切り替えと 着信 → 不在 / 応答 / 再着信 / 折り返し を通しで確かめる。
# 使い方: scripts/e2e.sh <debug apk> <night|alarm|boot|wireless|dial> [発信係の debug apk]
#   起動済みの google_apis イメージが 1 台つながっていること
set -euo pipefail
APK=$1
PART=$2
DIALER_APK=${3:-}
PKG=org.ippoan.nightring
DPKG=org.ippoan.nightdialer
TILE=$PKG/.NightTileService
NUM=0312345678
OUT=${E2E_OUT:-e2e-out}
mkdir -p "$OUT"
SDK=$(adb shell getprop ro.build.version.sdk | tr -d '\r')

step() { echo; echo "=== $*"; }
fail() {
  echo "::error::[API $SDK $PART] $*"
  adb exec-out screencap -p > "$OUT/fail.png" || true
  {
    adb shell dumpsys activity activities | head -80
    adb shell dumpsys notification | head -1500
    adb shell dumpsys audio | head -1500
  } > "$OUT/fail-dumpsys.txt" || true
  adb logcat -d > "$OUT/fail-logcat.txt" || true
  read_ui > "$OUT/fail-ui.xml" || true
  grep -E 'NightRing|AndroidRuntime' "$OUT/fail-logcat.txt" | tail -60 || true
  exit 1
}
# <秒> <説明> <コマンド...>  時間内に成り立つこと
until_ok() {
  local t=$1 what=$2 end; shift 2
  end=$((SECONDS + t))
  while ((SECONDS <= end)); do
    if "$@"; then echo "ok: $what"; return; fi
    sleep 0.5
  done
  fail "成り立たない (${t} 秒待った): $what"
}
# <秒> <説明> <コマンド...>  その間一度も成り立たないこと
never() {
  local t=$1 what=$2 end; shift 2
  end=$((SECONDS + t))
  while ((SECONDS <= end)); do
    if "$@"; then fail "起きてはいけない: $what"; fi
    sleep 0.5
  done
  echo "ok: 起きない: $what"
}
# grep -q は途中で閉じて pipefail に掛かるので、いったん全部受ける
has() { local out; out=$(adb shell "$1" 2>/dev/null) || true; [[ $out =~ $2 ]]; }
setting() { [ "$(adb shell settings get global "$1" | tr -d '\r')" = "$2" ]; }

vibrated() { adb logcat -d -b all | grep -c 'internal_ringer_mode_changed vibrate' || true; }
ringer()   { setting mode_ringer "$1"; } # 1=バイブ 2=音あり
zen()      { setting zen_mode "$1"; }    # 0=なし 1=優先のみ
volume()   { [ "$(adb shell settings get system "volume_$1_speaker" | tr -d '\r')" = "$2" ]; } # ring / alarm
setvol()   { adb shell cmd media_session volume --stream "$1" --set "$2" >/dev/null; }
siren()    { has "dumpsys audio | grep USAGE_ALARM" "state:started"; }
silent()   { ! siren; }
loud()     { volume ring 7; }
screen()   { has "dumpsys activity activities | grep -E 'ResumedActivity'" "nightring/.AlarmActivity"; }
noscreen() { ! screen; }
alarming() { siren && screen; }
state()    { has "dumpsys telephony.registry | grep -m1 mCallState" "mCallState=$1"; } # 0=なし 1=着信中 2=通話中
ring_starts() { adb logcat -d -s Telecom | grep -c 'Message received: NEW_RINGING_CALL' || true; }
# Android 16 は、着信音の処理に入る前に着信が切れると「鳴っている最中」のまま固まり、次の着信で鳴らない。
# 起動直後の重い端末では何秒も遅れるので、処理に入るのを待つ。ログの形が違う版では、待つだけで進む
call() {
  local before; before=$(ring_starts)
  adb emu gsm call $NUM >/dev/null
  until_ok 15 "着信中" state 1
  for _ in $(seq 20); do [ "$(ring_starts)" -gt "$before" ] && break; sleep 0.5; done
  sleep 3
}
hangup()   { adb emu gsm cancel $NUM >/dev/null; }
shot()     { adb exec-out screencap -p > "$OUT/$1.png"; }
off_if_on() { if ringer 2; then tile; fi; }
tile()     { adb shell cmd statusbar click-tile $TILE; }
# わざと落とす。落ちたアプリの残りの音を OS が消した記録は、違反に数えない
crash() {
  hardened || fail "フォアグラウンドサービスの外で音声を操作した"
  adb shell "kill -9 \$(pidof $PKG)" || true
  sleep 1
  EXPECTED_SILENCED=$(silenced)
}
# 読み取りに失敗したとき、前の画面の結果を使って違う場所を押さないよう、先に消す
dump_ui() { adb shell "rm -f /data/local/tmp/ui.xml; uiautomator dump /data/local/tmp/ui.xml" >/dev/null 2>&1 || true; }
read_ui() { adb exec-out "cat /data/local/tmp/ui.xml 2>/dev/null" || true; }
tap() {
  local xy
  for _ in 1 2 3 4 5 6 7 8; do
    dump_ui
    # hide_error_dialogs を入れる前に出たダイアログ (「Wait」) は閉じる
    xy=$(read_ui | python3 -c '
import re, sys
x = sys.stdin.read()
for t in ("Wait", sys.argv[1]):
    m = re.search(r"text=\"%s\"[^>]*bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"" % t, x)
    if m:
        a, b, c, d = map(int, m.groups())
        print(t == "Wait" and "dialog" or "target", (a + c) // 2, (b + d) // 2)
        break' "$1")
    # shellcheck disable=SC2086
    if [ -n "$xy" ]; then adb shell input tap ${xy#* }; fi
    if [[ $xy == target* ]]; then echo "tap: $1 (${xy#* })"; return; fi
    sleep 1
  done
  fail "ボタンが見つからない: $1"
}
# 端末の時計を今日の UTC の時:分:秒 にする (TIME_SET は OS が送る)
clock() {
  # 起動直後は、エミュレーターが実際の時刻へ戻すことがある
  for _ in 1 2 3 4 5; do
    adb shell "cmd alarm set-time \$(date -u -d \"\$(date -u +%Y-%m-%d) $1\" +%s)000" >/dev/null
    sleep 1
    if [[ $(adb shell date -u +%H:%M) == "${1%:*}"* ]]; then return; fi
  done
  fail "時計を $1 に合わせられない"
}

# 起動直後やインストール直後は放送が詰まり、着信の知らせも遅れる。流れるのを待つ
settle() {
  if [ "$SDK" -ge 31 ]; then timeout 150 adb shell am wait-for-broadcast-idle >/dev/null || true; else sleep 40; fi
  echo "ok: 端末が落ち着いた"
}
# Android 17 で黙って無視される音声の操作 (サービスの外から) をしていないこと。
# level: full は targetSdk 37 以上だけの条件なので対象外
silenced() { adb logcat -d -s AS.HardeningEnforcer AS.AudioService | grep nightring | grep -c 'level: partial' || true; }
EXPECTED_SILENCED=0
hardened() { [ "$(silenced)" -eq "$EXPECTED_SILENCED" ]; }
crashed()  { [[ $(adb logcat -d -s AndroidRuntime) == *"Process: org.ippoan.night"* ]]; }
night_on() {
  adb shell am start -W -n $PKG/.MainActivity >/dev/null
  tap "今すぐ ON にする"
  until_ok 20 "夜間モード ON" ringer 2
  adb shell input keyevent HOME
}

wtile() { adb shell cmd statusbar click-tile $PKG/.WirelessTileService; }
# 混んだエミュレーターでは操作が届かないことがある (押した直後にパネルが閉じると捨てる Android の不具合もある)。効いたかを見て、だめなら押し直す
retry() { # <説明> <確かめるコマンド (1 語)> <引数> -- <操作...>
  local what=$1 check=$2 arg=$3 end; shift 4
  for _ in 1 2 3; do
    "$@"
    end=$((SECONDS + 10))
    while ((SECONDS <= end)); do
      if "$check" "$arg"; then echo "ok: $what"; return; fi
      sleep 0.5
    done
    echo "押し直す: $what"
  done
  fail "$what"
}

setup() {
  step "準備"
  for _ in 1 2 3; do adb root >/dev/null 2>&1 && break; sleep 3; done
  sleep 2; adb wait-for-device
  adb shell settings put global hide_error_dialogs 1 # ホーム画面などが固まったときのダイアログを出さない
  adb shell settings put global auto_time 0
  adb shell settings put global auto_time_zone 0
  adb shell cmd alarm set-timezone UTC >/dev/null
  clock 12:00:00
  adb install -r -g "$APK" >/dev/null
  INSTALLED=$SECONDS
  adb shell cmd notification allow_dnd $PKG
  adb shell dumpsys deviceidle whitelist +$PKG >/dev/null
  adb shell cmd appops set $PKG AUTO_REVOKE_PERMISSIONS_IF_UNUSED ignore
  setvol 2 3
  setvol 4 2
  setvol 2 0 # 着信音量 0 = バイブ
  until_ok 15 "最初はバイブ" ringer 1
  clock 12:00:00
  adb shell am start -W -n $PKG/.MainActivity >/dev/null
  sleep 2; shot main
  adb shell input keyevent HOME
  settle
}

part_night() {
  until_ok 15 "昼なのでバイブのまま" ringer 1

  step "昼の不在着信では鳴らさない"
  call; hangup
  until_ok 15 "着信が終わる" state 0
  never 5 "警報音" siren

  step "22:00 に自動で始まる"
  clock 21:59:50
  until_ok 30 "着信音あり" ringer 2
  until_ok 15 "おやすみモード (優先のみ)" zen 1
  local max=7
  until_ok 15 "着信音量が最大 ($max)" volume ring "$max"
  until_ok 15 "問題なしで開始" has "logcat -d -s NightRing" "problems=\[\]"

  step "夜間中にバイブへ変えられたら戻す"
  local before after
  before=$(vibrated)
  adb shell cmd audio set-ringer-mode VIBRATE || true
  sleep 1
  after=$(vibrated)
  if ((after > before)); then
    until_ok 20 "着信音ありへ戻る" ringer 2
    until_ok 15 "音量も戻る" volume ring "$max"
  else
    # 古い版にはこの命令がなく、シェルからはおやすみモード中の着信モードを変えられない
    [ "$SDK" -lt 36 ] || fail "バイブに変えられなかった"
    echo "::warning::[API $SDK] バイブへの変更は確かめていない"
  fi

  step "06:00 に自動で終わる"
  clock 05:59:50
  until_ok 30 "バイブへ戻る" ringer 1
  until_ok 15 "おやすみモードが元に戻る" zen 0

  step "終わると、始まる前の音ありに戻る (初期値)"
  setvol 2 4 # 普段の着信音量を 4 にしておく
  until_ok 15 "普段の音量は 4" volume ring 4
  until_ok 15 "音あり" ringer 2
  adb shell am start -W -n $PKG/.MainActivity >/dev/null
  find_tap "今すぐ ON にする"
  until_ok 20 "ON で着信音量が最大" volume ring 7
  find_tap "今すぐ OFF にする"
  until_ok 20 "着信音量が 4 に戻る" volume ring 4
  sleep 3
  until_ok 5 "音ありのまま" ringer 2
  # この先は「必ずバイブ」で確かめる
  find_tap "夜間が終わったら: 元の状態"
  sleep 1; tap "バイブ"
  until_ok 10 "必ずバイブにする" ui_has "夜間が終わったら: バイブ"
  adb shell input keyevent HOME

  step "クイック設定タイル"
  adb shell cmd statusbar add-tile $TILE; sleep 3
  retry "タイルで ON" loud "" -- tile
  until_ok 20 "ON で着信音量が最大" volume ring 7
  retry "タイルで OFF" ringer 1 -- tile
  until_ok 20 "OFF でバイブ" ringer 1
  until_ok 15 "おやすみモードが元に戻る" zen 0

  until_ok 15 "着信音量が 4 に戻る" volume ring 4

  step "利用者が入れたおやすみモードを残す"
  adb shell cmd notification set_dnd priority
  until_ok 15 "おやすみモード ON" zen 1
  # 続けて切り替えても残ること
  tile; sleep 1; tile; sleep 1
  retry "タイルで OFF" ringer 1 -- off_if_on
  retry "タイルで ON" loud "" -- tile
  until_ok 20 "着信音量が最大" volume ring 7
  until_ok 15 "着信音あり" ringer 2
  sleep 3
  until_ok 5 "おやすみモードは ON のまま" zen 1
  call
  until_ok 10 "着信音が鳴る" has "dumpsys audio | grep USAGE_NOTIFICATION_RINGTONE" "state:started"
  hangup
  until_ok 20 "警報" siren
  adb shell am broadcast -n $PKG/.ActionReceiver -a stop >/dev/null
  until_ok 15 "警報音が止まる" silent
  retry "タイルで OFF" ringer 1 -- tile
  until_ok 20 "バイブへ戻る" ringer 1
  until_ok 15 "着信音量が 4 に戻る" volume ring 4
  sleep 3
  until_ok 5 "おやすみモードは ON のまま" zen 1
  adb shell cmd notification set_dnd off
  until_ok 15 "おやすみモード OFF" zen 0

  step "お気に入りだけ鳴らす別のモードと重なっても、だれの電話でも鳴る"
  adb shell am broadcast -n $PKG/.OtherModeReceiver >/dev/null
  until_ok 15 "別のモードが ON" zen 1
  adb logcat -c
  retry "タイルで ON" loud "" -- tile
  until_ok 20 "着信音量が最大" volume ring 7
  until_ok 15 "別のモードを止める" has "logcat -d -s NightRing" "another mode blocks calls"
  until_ok 15 "問題なし" has "logcat -d -s NightRing" "problems=\[\]"
  until_ok 5 "他の通知は無音のまま" zen 1
  call
  until_ok 10 "着信音が鳴る" has "dumpsys audio | grep USAGE_NOTIFICATION_RINGTONE" "state:started"
  hangup
  until_ok 20 "警報" siren
  adb shell am broadcast -n $PKG/.ActionReceiver -a stop >/dev/null
  # 短い間に何度もタイルを押すとシステム UI が受け付けなくなるので、通知の「OFFにする」と同じ経路で切る
  adb shell am broadcast -n $PKG/.ActionReceiver -a night_off >/dev/null
  until_ok 20 "バイブへ戻る" ringer 1
  sleep 3
  until_ok 5 "おやすみモードを手動 ON で固定しない" zen 0
}

part_alarm() {
  night_on

  step "ロック中の不在着信で警報"
  adb shell locksettings set-pin 1111 >/dev/null
  adb shell input keyevent SLEEP; sleep 2
  call
  never 3 "着信中に警報の画面" screen
  hangup
  until_ok 15 "警報音と全画面" alarming
  sleep 1; shot alarm

  step "警報中の再着信で引っ込む"
  call
  until_ok 15 "画面が消える" noscreen
  until_ok 15 "警報音が止まる" silent
  hangup
  until_ok 15 "また不在なら鳴る" alarming

  step "プロセスが落ちても鳴り直す"
  crash
  until_ok 75 "警報音が戻る" siren

  step "止める"
  until_ok 15 "画面" screen
  tap 止める
  until_ok 15 "警報音が止まる" silent
  until_ok 15 "画面が消える" noscreen
  until_ok 15 "アラーム音量が元に戻る" volume alarm 2
  never 7 "止めた後の警報音" siren

  step "着信中にプロセスが落ちても不在と分かる"
  call
  crash
  hangup
  until_ok 20 "警報音と全画面" alarming

  step "折り返す"
  tap 折り返す
  until_ok 20 "発信中" state 2
  until_ok 15 "警報音が止まる" silent
  hangup; adb shell input keyevent ENDCALL
  until_ok 15 "通話が終わる" state 0
  never 5 "自分からかけた後の警報音" siren

  step "電話に出たら鳴らさない"
  call
  adb emu gsm accept $NUM >/dev/null
  until_ok 20 "通話中" state 2
  sleep 3
  hangup
  until_ok 15 "通話が終わる" state 0
  never 5 "出た後の警報音" siren
}

part_boot() {
  night_on
  adb shell locksettings set-pin 1111 >/dev/null

  step "再起動後、ロック解除前の不在着信"
  # 権限の保存は最大 1 分ほど遅れる。その前に再起動すると許可が失われる
  local rest=$((100 - (SECONDS - INSTALLED)))
  ((rest <= 0)) || sleep "$rest"
  adb reboot; sleep 5; adb wait-for-device
  until_ok 150 "起動" has "getprop sys.boot_completed" 1
  has "dumpsys package $PKG" "READ_PHONE_STATE: granted=true" || fail "再起動で権限が失われた"
  has "dumpsys user" "RUNNING_LOCKED" || fail "ロック解除前になっていない"
  until_ok 60 "電話が使える" has "getprop gsm.sim.state" "LOADED|READY"
  settle
  call; hangup
  until_ok 60 "ロック解除前でも警報音" siren
  until_ok 15 "全画面" screen
  shot locked-boot
  tap 止める
  until_ok 15 "警報音が止まる" silent
}

adbwifi() { setting adb_wifi_enabled "$1"; } # 1=ワイヤレスデバッグ ON
# 設定だけでなく、adbd が実際に待ち受けているか
adblive() {
  adbwifi 1 || return 1
  [[ $(adb shell getprop service.adb.tls.port) =~ ^[1-9] ]] && return
  # Android 17 はこの値を使わない。OS が最後に受け取ったポートを見る (止まると 0)
  [[ $(adb logcat -d -s AdbDebuggingManager | grep 'Received tls port=' | tail -1) =~ port=[1-9] ]]
}
watching() { has "dumpsys activity services $PKG" "WirelessService"; }
ssid()    { has "cmd wifi status" "SSID: \"AndroidWifi\""; }
# 画面に見えるまで下へ送ってから押す
find_text() { # 見える所まで画面を送る
  local size y last=
  size=$(adb shell wm size | grep -oE '[0-9]+x[0-9]+' | tail -1)
  for _ in $(seq 24); do
    dump_ui
    y=$(read_ui | grep -oE "text=\"$1\"[^>]*bounds=\"\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]" | grep -oE '[0-9]+\]$' | tr -d ']' | head -1 || true)
    # 画面の下端に半分隠れているときは、もう少し送る
    # Android 11 は画面の外の部品を位置 0 で返す
    if [ -n "$y" ] && ((y > 0 && y < ${size#*x} * 85 / 100)); then
      # まだ動いている間に押すと、止める操作になって空振りする
      [ "$y" = "$last" ] && return
      last=$y; sleep 1; continue
    fi
    adb shell input swipe $((${size%x*} / 2)) $((${size#*x} * 6 / 10)) $((${size%x*} / 2)) $((${size#*x} * 4 / 10)) 400
    sleep 1
  done
  fail "見つからない: $1"
}
find_tap() { find_text "$1"; tap "$1"; }
reconnect() {
  adb shell svc wifi disable
  until_ok 20 "Wi-Fi が切れると OFF" adbwifi 0
  adb shell svc wifi enable
  until_ok 60 "Wi-Fi に再接続" ssid
}

part_wireless() {
  adb shell pm grant $PKG android.permission.WRITE_SECURE_SETTINGS
  adb shell settings put secure location_mode 3
  adb shell settings put global development_settings_enabled 1
  adb shell svc wifi enable
  until_ok 60 "Wi-Fi に接続" ssid
  until_ok 5 "最初は OFF" adbwifi 0
  adb shell am start -W -n $PKG/.MainActivity >/dev/null

  step "Wi-Fi を覚えると ON"
  retry "見張りが動く" watching "" -- find_tap "覚えた Wi-Fi で自動的に入れる"
  never 3 "覚える前に ON" adbwifi 1
  find_tap "この Wi-Fi を覚える"
  # 初めてのアクセスポイントでは OS が確認を出す
  sleep 3; shot wireless-confirm
  dump_ui
  if [[ $(read_ui) == *"Always allow on this network"* ]]; then
    tap "Always allow on this network"
    tap "Allow"
  fi
  until_ok 15 "ON" adblive

  step "つなぎ直しても自動で ON"
  adb shell input keyevent HOME
  reconnect
  until_ok 30 "自動で ON" adblive

  step "タイル。手動の OFF は上書きしない"
  adb shell cmd statusbar add-tile $PKG/.WirelessTileService; sleep 3
  retry "OFF" adbwifi 0 -- wtile
  never 8 "勝手に ON へ戻る" adbwifi 1
  retry "ON" adbwifi 1 -- wtile
  until_ok 15 "接続を受けられる" adblive
  reconnect
  until_ok 30 "手動で入れ直した後も自動で ON" adblive

  step "他で切り替えても、開いたままの画面の表示が追いつく"
  adb shell am start -W -n $PKG/.MainActivity >/dev/null
  find_text "ワイヤレスデバッグを切る"
  # 自分の待ち受けを探せないと、止まったことにも気づけない
  until_ok 60 "待ち受けを見つける" has "logcat -d -s NightRing" "wireless listening: true"
  adb shell settings put global adb_wifi_enabled 0
  until_ok 10 "OFF の表示" ui_has "ワイヤレスデバッグを入れる"
  adb shell settings put global adb_wifi_enabled 1
  until_ok 10 "ON の表示" ui_has "ワイヤレスデバッグを切る"
  until_ok 15 "接続を受けられる" adblive

  step "時間帯 (8:00〜20:00)"
  adb shell am start -W -n $PKG/.MainActivity >/dev/null
  find_tap "時間帯を決める"
  sleep 2; shot wireless
  adb shell input keyevent HOME
  reconnect
  until_ok 30 "時間帯の中なので ON" adblive
  clock 19:59:50
  until_ok 30 "20:00 に OFF" adbwifi 0
  reconnect
  never 8 "時間帯の外で ON" adbwifi 1
  clock 07:59:50
  until_ok 30 "8:00 に ON" adblive

  step "忘れた Wi-Fi では入れない"
  adb shell am start -W -n $PKG/.MainActivity >/dev/null
  find_tap "「AndroidWifi」を忘れる"
  adb shell input keyevent HOME
  reconnect
  never 8 "知らない Wi-Fi で ON" adbwifi 1
}

# 夜間着信アプリの画面は Android 10 以上で、発信係だけは Android 9 でも確かめる
setup_dial() {
  step "準備"
  for _ in 1 2 3; do adb root >/dev/null 2>&1 && break; sleep 3; done
  sleep 2; adb wait-for-device
  adb shell settings put global hide_error_dialogs 1
  if [ "$SDK" -ge 29 ]; then adb install -r -g "$APK" >/dev/null; fi
  adb install -r -g "$DIALER_APK" >/dev/null
  INSTALLED=$SECONDS
  adb shell dumpsys deviceidle whitelist +$DPKG >/dev/null
  settle
}
listening() { has "logcat -d -s NightDialer" "listening"; }
ui_has()    { dump_ui; [[ $(read_ui) == *"$1"* ]]; }
# <コード> <番号>  同じ端末の発信係へ、アプリの画面を通さずに頼む
ask() {
  adb shell "CLASSPATH=\$(pm path $DPKG | cut -d: -f2) app_process / $DPKG.Cli '$1' '$2'" | tee "$OUT/ask.txt"
}
asked() { [[ $(ask "$1" "$2") == *"$3"* ]] || fail "答えが違う (期待: $3): $(cat "$OUT/ask.txt")"; echo "ok: $3"; }
# 通話が無いときの終話キーは、画面を消してしまう
end_call() {
  hangup || true; sleep 1
  state 0 || adb shell input keyevent ENDCALL
  until_ok 15 "通話が終わる" state 0
  adb shell input keyevent WAKEUP; adb shell wm dismiss-keyguard
}

pc_dial()  { has "am broadcast -n $PKG/.DialReceiver $1" "$2"; }

part_dial() {
  local code
  step "発信係が待ち受ける"
  adb shell am start -W -n $DPKG/.MainActivity >/dev/null
  until_ok 30 "待ち受け" listening
  until_ok 30 "設定は済んでいる" ui_has "発信の頼みを待っています"
  shot dialer
  code=$(read_ui | grep -oE 'text="[2-9A-Z]{4}(-[2-9A-Z]{4}){3}"' | cut -d'"' -f2)
  [ -n "$code" ] || fail "登録コードが出ていない"
  adb shell input keyevent HOME

  step "断るべき頼み"
  asked "2222-2222-2222-2222" $NUM "ok=false"
  asked "$code" "*21*$NUM#" "この番号には発信できません"
  never 3 "発信" state 2

  step "発信する"
  asked "$code" $NUM "ok=true"
  until_ok 5 "発信中" state 2
  asked "$code" $NUM "通話中です"
  end_call

  if [ "$SDK" -lt 29 ]; then
    step "再起動しても待ち受ける"
    local rest=$((100 - (SECONDS - INSTALLED)))
    ((rest <= 0)) || sleep "$rest"
    adb reboot; sleep 5; adb wait-for-device
    until_ok 150 "起動" has "getprop sys.boot_completed" 1
    until_ok 90 "待ち受け" listening
    until_ok 60 "電話が使える" has "getprop gsm.sim.state" "LOADED|READY"
    settle
    asked "$code" $NUM "ok=true"
    return
  fi

  step "登録する"
  until_ok 60 "Wi-Fi に接続" has "ip -4 addr show wlan0" "inet "
  call; hangup
  until_ok 15 "着信が終わる" state 0
  # 着信が切れた直後の Android 11 では、-W を付けると戻ってこないことがある
  adb shell am start -n $PKG/.MainActivity >/dev/null
  find_tap "着信履歴から発信"
  until_ok 15 "登録の画面" ui_has "発信する携帯を登録"
  adb shell input text "$code"
  adb shell input keyevent ENTER
  until_ok 40 "登録できる" ui_has "を登録しました"
  tap 閉じる

  step "履歴から発信する"
  until_ok 15 "着信履歴" ui_has "03-1234-5678"
  shot call-log
  tap "03-1234-5678"
  until_ok 15 "確認" ui_has "発信しますか"
  never 3 "確認の前に発信" state 2
  shot dial-confirm
  tap "発信する"
  until_ok 30 "発信中" state 2
  end_call

  step "PC から adb で頼む"
  until_ok 20 "発信係の名前を答える" pc_dial "" "result=1, data="
  until_ok 5 "発信できない番号は断る" pc_dial "--es number '*21*$NUM#'" "result=0, data=.*発信できません"
  until_ok 1 "発信する" pc_dial "--es number $NUM" "result=1, data=.*発信しました"
  until_ok 5 "発信中" state 2
  end_call
}

if [ "$PART" = dial ]; then setup_dial; else setup; fi
"part_$PART"
crashed && fail "アプリが落ちた"
echo "ok: アプリは落ちていない"
loops=$(adb logcat -d | grep -c 'zen_mode_changed' || true)
[ "$loops" -lt 30 ] || fail "おやすみモードの切り替えが繰り返されている ($loops 回)"
echo "ok: おやすみモードの切り替えは $loops 回"
hardened || fail "フォアグラウンドサービスの外で音声を操作した"
echo "ok: Android 17 の音声制限に掛かる操作なし"
echo; echo "すべて通過 (API $SDK $PART)"
