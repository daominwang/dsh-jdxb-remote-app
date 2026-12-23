# 构建与验证摘要

本文记录当前公开预览版 **1.1.1（versionCode 5）** 的自动化构建结果、产物校验与验证边界。内部构建日志、机器路径、签名材料位置和逐条人工验证流水不随公开仓库分发。

## 1. 构建环境

- Windows、Android Studio 自带 JBR 21（JDK 17+ 要求满足）
- Android SDK Platform 36、Build-Tools 36.1.0
- Gradle Wrapper 8.11.1、Android Gradle Plugin 8.10.1
- 离线依赖缓存可用；构建脚本以 `--rerun-tasks --console=plain --no-daemon --offline` 强制重跑任务

## 2. Release 构建结果（1.1.1，2026-12-23）

执行维护者的签名构建脚本（从仓库外受保护位置读取发布密钥库与 DPAPI 保护的口令；不记录口令）：

| 任务 | 结果 |
| --- | --- |
| Gradle 构建 | `BUILD SUCCESSFUL in 35s`，72 actionable tasks: 72 executed |
| `testDebugUnitTest` | 62/62 通过，0 failures / 0 errors / 0 skipped（14 个测试类） |
| `testReleaseUnitTest` | 62/62 通过，0 failures / 0 errors / 0 skipped（14 个测试类） |
| `assembleRelease` | 产出已签名 release APK |
| `lintRelease` | `0 errors, 8 warnings`，无 error；warning 为既有类型（启用 JavaScript、Android 12+ 备份规则属性、未使用资源等） |

构建脚本 fail-closed：缺少任一 `JDXB_RELEASE_*` 签名环境变量时，release 打包任务在设计上直接失败，不会产出未签名正式包。

## 3. 发布产物

- 文件名：`dsh-jdxb-remote-1.1.1-release.apk`（通过 GitHub Releases 附件分发，不提交到 Git）
- 大小：**101,120 bytes**
- SHA-256：`5077d80e8597cd93f91809bb3630e3c3bfd41d3f8fd87cd69fcff1a7a4c8a98a`
- `apksigner verify --verbose --print-certs`：`Verifies`，1 个签名者，APK Signature Scheme **v2: true**，v1/v3/v3.1/v4 为 false（`minSdk 30` 使用 v2 签名）。
- 签名证书：RSA 4096，证书主题 `CN=DSH JDXB Remote, OU=Android Release, O=DSH JDXB Remote, L=Local, C=CN`，证书 SHA-256 `b4a8c1727bae05a6e7bd4c1d3748d25348f4585ca5629b9ea847d13f4e710de5`（与历史 1.0.0–1.0.2 正式包为同一发布证书，可覆盖升级同签名旧安装）。
- `aapt2 dump badging`：`package: name='dev.dsh.jdxbremote' versionCode='5' versionName='1.1.1'`，`targetSdkVersion:'34'`，应用标签「DSH节点小宝远程」，启动 Activity `dev.dsh.jdxbremote.MainActivity`；未出现 `application-debuggable`。
- 权限：仅 `android.permission.INTERNET` 与 `android.permission.USE_BIOMETRIC`。
- `zipalign -c -P 16 -v 4`：`Verification successful`（4 字节与 16 KiB 对齐）。

## 4. 本版隐私加固

1.1.1 相比历史 1.1.0 的功能与安全逻辑不变，只做了发布隐私加固：

- 移除源码与测试中硬编码的真实组网 IP，将保留的默认地址改为中性的参数化占位 `http://100.64.1.2:18443`；设置页帮助文案明确说明它只是格式示例、不是真实主机、不会自动发现电脑。已安装旧版用户保存在本机的旧地址仍按原有兼容规则解析，不受影响；新装用户必须改为自己的地址。
- 对发布 APK 的全部 zip 条目做字节级扫描：未出现旧真实组网 IP、本机用户名、个人路径、keystore 路径或口令文件名；仅按预期包含新的中性占位地址与公钥证书。证书指纹属公开信息。
- 构建脚本去除机器特定的 JDK 候选路径，仅从标准环境变量探测。

## 5. 验证边界（未声称已实测）

- 以上为 JVM 单元测试、lint、Gradle 构建、签名/对齐/清单与二进制隐私扫描。
- 本轮**未重新在真机或模拟器安装运行 1.1.1**：Android Keystore、BiometricPrompt 真实回调时序、CookieManager 对自定义端口的持久化、WebView 实际导航、系统确认弹窗、改址回滚与清理失败路径仍需在目标设备验收。
- 历史版本曾在 Android 13 模拟器完成安装/冷启动到设置页，并在 Android 16 真机通过 adb 同签名覆盖安装；这些记录只说明历史构建，不代表 1.1.1 已完成真机端到端验收。
- 真实手机通过节点小宝虚拟组网登录桌面 DSH 的最后一跳取决于用户自己的组网、防火墙与桌面配置，无法由本项目 CI 或 JVM 单测保证。

## 6. 可复现性说明

Android Gradle Plugin 在重建签名块时会写入随机化的 SDK 依赖元数据，因此同一源码的重复构建不保证整包 SHA-256 位级一致；应以正式发布附件及其公布的 SHA-256、证书指纹和版本号为准。复现构建步骤见仓库 [README](../README.md)。
