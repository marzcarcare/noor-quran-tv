set -x
mkdir -p shots m/NoorQuranTV/Mishary_Alafasy
# VBR mp3, 42 min: loud and quiet parts so the bitrate keeps changing
ffmpeg -v error -y -f lavfi -i "aevalsrc='if(lt(mod(t\,20)\,6)\,(random(0)-0.5)\,0.02*sin(2*PI*200*t))':s=44100:d=2500" -c:a libmp3lame -q:a 4 m/NoorQuranTV/Mishary_Alafasy/001.mp3
cp m/NoorQuranTV/Mishary_Alafasy/001.mp3 m/NoorQuranTV/Mishary_Alafasy/018.mp3
ls -la m/NoorQuranTV/Mishary_Alafasy
adb install -r out/NoorQuranTV.apk
adb push m/NoorQuranTV /sdcard/
P=com.marzcarcare.noorquran.tv
adb shell pm grant $P android.permission.READ_EXTERNAL_STORAGE
S(){ adb exec-out screencap -p > shots/$1.png; }
adb logcat -c
adb shell am start -W -n $P/.MainActivity; sleep 15; S 1home
for k in DPAD_DOWN DPAD_DOWN DPAD_CENTER; do adb shell input keyevent KEYCODE_$k; sleep 1; done; sleep 9; S 2play
for i in 1 2 3; do adb shell input keyevent KEYCODE_DPAD_RIGHT; sleep 1; done; sleep 3; S 3next
adb shell input keyevent KEYCODE_DPAD_CENTER; sleep 2; S 4paused
adb shell input keyevent KEYCODE_HOME; sleep 2; adb shell am force-stop $P; sleep 1
adb shell am start -W -n $P/.MainActivity; sleep 12; S 5home
adb shell input keyevent KEYCODE_DPAD_CENTER; sleep 5; S 6resumed
adb shell input keyevent --longpress KEYCODE_DPAD_CENTER; sleep 2; S 7info
adb shell dumpsys media.audio_flinger | grep -i -A3 'noor' | head; adb shell dumpsys audio | grep -i "u/pid" | tail -3
adb logcat -d | grep -E "AndroidRuntime|chromium|ExoPlayer|MediaCodec.*rror" | tail -60 > shots/log.txt
true
