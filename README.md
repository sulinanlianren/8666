# SD管理器 (ShadiaoManager) v4.4.0

- applicationId：`com.shadiao.manager`
- versionName：`4.4.0`
- minSdk：26 / targetSdk：34 / compileSdk：35
- 构建环境：Gradle 8.9 / AGP 8.7.3 / Kotlin 2.0.21

## 主要功能
- 双栏文件管理、批量重命名、多格式压缩包、回收站、外部分享定位
- APK 解析与 V1/V2/V3 签名/验签、ARSCLib 二进制资源/AXML 解码回编译、DEX/Smali/Java 反编译、ZipAlign 流式对齐、签名校验扫描与补丁

## 自动化测试
- 本地单元测试：`./gradlew :app:assembleDebug testDebugUnitTest --no-daemon`
- 云端 Android 14 模拟器测试：`.github/workflows/android-emulator.yml`（`EmulatorSmokeTest`、`EmulatorCore100Tests`、`EmulatorReverse150Tests`）
