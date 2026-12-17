#!/usr/bin/env bash
set -uo pipefail

mkdir -p emulator_artifacts/target_logs
adb install -r -g app/build/outputs/apk/debug/app-debug.apk
adb shell appops set com.shadiao.manager MANAGE_EXTERNAL_STORAGE allow || true
adb shell rm -rf /sdcard/SDTargetAPKs /sdcard/SDTargetLogs || true
adb shell mkdir -p /sdcard/SDTest /sdcard/SDTargetAPKs /sdcard/SDTargetLogs/details /sdcard/SDTargetLogs/repacked /sdcard/SDTargetLogs/screenshots || true
adb shell "echo hello_shadiao > /sdcard/SDTest/demo.txt" || true

for f in target_apks/*.apk; do
  [ -f "$f" ] && adb push "$f" /sdcard/SDTargetAPKs/ || true
done

# 真实启动主界面并模拟手指点击操作与截图
adb shell am start -n com.shadiao.manager/.SplashActivity
sleep 4
adb exec-out screencap -p > emulator_artifacts/01_main.png || true

adb shell uiautomator dump /sdcard/ui_main.xml >/dev/null 2>&1 || true
adb pull /sdcard/ui_main.xml emulator_artifacts/ui_main.xml >/dev/null 2>&1 || true
python3 - << 'EOF'
import re, subprocess, xml.etree.ElementTree as ET
try:
    tree = ET.parse("emulator_artifacts/ui_main.xml")
    for node in tree.getroot().iter("node"):
        txt = (node.attrib.get("text") or "") + " " + (node.attrib.get("content-desc") or "")
        if "SDTargetAPKs" in txt or "SDTest" in txt or "设置" in txt:
            m = re.findall(r"\d+", node.attrib.get("bounds", ""))
            if len(m) == 4:
                x = (int(m[0]) + int(m[2])) // 2
                y = (int(m[1]) + int(m[3])) // 2
                subprocess.run(["adb", "shell", "input", "tap", str(x), str(y)], check=False)
                break
except Exception as e:
    print("UI tap skip:", e)
EOF
sleep 2
adb exec-out screencap -p > emulator_artifacts/02_after_tap.png || true

ANDROID_TEST_APK="app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
if [ ! -f "$ANDROID_TEST_APK" ]; then
  ANDROID_TEST_APK=$(find app/build/outputs/apk -name "*androidTest*.apk" | head -n 1 || true)
fi
echo "安装测试包: $ANDROID_TEST_APK"
adb install -r -g "$ANDROID_TEST_APK"
adb logcat -c
TEST_EXIT=0
: > emulator_artifacts/crash_watchdog.log

# 2. 仅在逐个模拟点击 27 项真实菜单按钮期间开启实机录屏（省内存、不空录）
adb shell screenrecord --size 720x1560 --bit-rate 700000 --time-limit 180 /sdcard/SDTargetLogs/emulator_demo.mp4 &
REC_PID=$!
for IDX in $(seq 0 26); do
  echo "=== 模拟点击菜单项 #$IDX ===" | tee -a emulator_artifacts/crash_watchdog.log
  OUT=$(adb shell am instrument -w -e class "com.shadiao.manager.RealMenuClickThroughTest" -e menu_item_index "$IDX" com.shadiao.manager.test/androidx.test.runner.AndroidJUnitRunner 2>&1) || true
  echo "$OUT" >> emulator_artifacts/crash_watchdog.log
  if echo "$OUT" | grep -qE "INSTRUMENTATION_FAILED|Process crashed|FAILURES!!!"; then
    TEST_EXIT=1
    echo "[WATCHDOG] 菜单项 #$IDX 导致闪退或失败，已记录日志并自动重启软件继续 #$((IDX+1))" | tee -a emulator_artifacts/crash_watchdog.log
    adb shell am force-stop com.shadiao.manager || true
    adb shell am start -n com.shadiao.manager/.SplashActivity || true
    sleep 2
  fi
done

# 结束录屏
adb shell pkill -INT screenrecord || true
sleep 2
kill $REC_PID 2>/dev/null || true

# 1. 按测试类逐个运行基础全功能与靶场测试，任一崩溃自动重启继续下一项
for CLS in EmulatorSmokeTest ChecklistPart1Tests ChecklistPart2Tests EmulatorCoreStressTests EmulatorSupplement26Tests MtParityEmulatorTests SdNativeV47EmulatorTests EmulatorReverseTests BenchmarkTargetReverseTest; do
  echo "=== 运行测试类: $CLS ===" | tee -a emulator_artifacts/crash_watchdog.log
  OUT=$(adb shell am instrument -w -e class "com.shadiao.manager.$CLS" com.shadiao.manager.test/androidx.test.runner.AndroidJUnitRunner 2>&1) || true
  echo "$OUT" >> emulator_artifacts/crash_watchdog.log
  if echo "$OUT" | grep -qE "INSTRUMENTATION_FAILED|Process crashed|FAILURES!!!"; then
    TEST_EXIT=1
    echo "[WATCHDOG] $CLS 发生异常或崩溃，强制清理并重启软件继续下一项" | tee -a emulator_artifacts/crash_watchdog.log
    adb shell am force-stop com.shadiao.manager || true
    adb shell am start -n com.shadiao.manager/.SplashActivity || true
    sleep 2
  fi
done

# 拉取全部截图、录屏与日志

adb logcat -d > emulator_artifacts/logcat.txt || true
adb pull /sdcard/SDTargetLogs/. emulator_artifacts/target_logs/ || true
mkdir -p emulator_artifacts/app_internal_logs
adb exec-out "run-as com.shadiao.manager tar -cf - files/crash_logs files/runtime_logs files/task_reports 2>/dev/null" | tar -xf - -C emulator_artifacts/app_internal_logs 2>/dev/null || true

: > emulator_artifacts/repack_install_check.txt
for r in emulator_artifacts/target_logs/repacked/*.apk; do
  [ -f "$r" ] || continue
  echo "--- 安装验证: $(basename "$r") ---" >> emulator_artifacts/repack_install_check.txt
  adb install -r "$r" >> emulator_artifacts/repack_install_check.txt 2>&1 || true
done

python3 - << 'EOF' >> emulator_artifacts/test_summary.txt
import glob, xml.etree.ElementTree as ET
total = failures = errors = skipped = 0
for f in glob.glob("app/build/outputs/androidTests/connected/debug/**/*.xml", recursive=True):
    root = ET.parse(f).getroot()
    total += int(root.attrib.get("tests", 0))
    failures += int(root.attrib.get("failures", 0))
    errors += int(root.attrib.get("errors", 0))
    skipped += int(root.attrib.get("skipped", 0))
print(f"AndroidTest Summary: total={total}, failures={failures}, errors={errors}, skipped={skipped}")
EOF
# 仅移除重打包测试 APK 本身（安装校验结果已写入 repack_install_check.txt），保留 100% 完整日志、截图与录屏
rm -rf emulator_artifacts/target_logs/repacked emulator_artifacts/target_logs/test_inputs
find emulator_artifacts -name "*.apk" -delete || true

# 按类别拆分为多个 <=35MB 的无损分包，确保不删减任何信息又能直接上传 AI
mkdir -p upload_parts/part1_reports upload_parts/part2_screenshots upload_parts/part3_video

# Part 1: 完整无删减日志与报告
cp -r emulator_artifacts/*.txt emulator_artifacts/*.xml emulator_artifacts/*.log upload_parts/part1_reports/ 2>/dev/null || true
cp -r emulator_artifacts/app_internal_logs upload_parts/part1_reports/ 2>/dev/null || true
cp -r emulator_artifacts/target_logs/*.txt emulator_artifacts/target_logs/*.json emulator_artifacts/target_logs/details upload_parts/part1_reports/ 2>/dev/null || true
cp -r app/build/reports/androidTests/connected upload_parts/part1_reports/androidTest_report 2>/dev/null || true
cp -r app/build/reports/tests/testDebugUnitTest upload_parts/part1_reports/unitTest_report 2>/dev/null || true

# Part 2: 全部高清实机截图
cp emulator_artifacts/*.png upload_parts/part2_screenshots/ 2>/dev/null || true
cp -r emulator_artifacts/target_logs/screenshots upload_parts/part2_screenshots/reverse_screens 2>/dev/null || true
cp -r emulator_artifacts/target_logs/menu_screenshots upload_parts/part2_screenshots/menu_clicks 2>/dev/null || true

# Part 3: 完整实机录屏（若超过 35MB 自动无损切分）
if [ -f emulator_artifacts/target_logs/emulator_demo.mp4 ]; then
  MP4_SIZE=$(wc -c < emulator_artifacts/target_logs/emulator_demo.mp4)
  if [ "$MP4_SIZE" -gt 36700160 ]; then
    split -b 34m -d emulator_artifacts/target_logs/emulator_demo.mp4 upload_parts/part3_video/emulator_demo.mp4.part_
  else
    cp emulator_artifacts/target_logs/emulator_demo.mp4 upload_parts/part3_video/
  fi
fi

cat emulator_artifacts/test_summary.txt || true
cat emulator_artifacts/target_logs/benchmark_summary.txt || true
cat emulator_artifacts/target_logs/menu_clickthrough_report.txt || true
cat emulator_artifacts/repack_install_check.txt || true
exit $TEST_EXIT
