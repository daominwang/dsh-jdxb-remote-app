# 构建与验证摘要

本文记录当前公开预览版 **1.1.2（versionCode 6）** 的自动化构建结果、产物校验与验证边界。内部构建日志、机器路径、签名材料位置和逐条人工验证流水不随公开仓库分发。

## 1. 构建环境

- Windows、Android Studio 自带 JBR 21（JDK 17+ 要求满足）
- Android SDK Platform 36、Build-Tools 36.1.0
- Gradle Wrapper 8.11.1、Android Gradle Plugin 8.10.1
- 离线依赖缓存可用；构建脚本以 `--rerun-tasks --console=plain --no-daemon --offline` 强制重跑任务

## 2. Release 构建结果（1.1.2，2026-12-31）

执行维护者的签名构建脚本（从仓库外受保护位置读取发布密钥库与 DPAPI 保护的口令；不记录口令）：

| 任务 | 结果 |
| --- | --- |
| Gradle 构建 | `BUILD SUCCESSFUL in 28s`，72 actionable tasks: 72 executed |
| `testDebugUnitTest` | 64/64 通过，0 failures / 0 errors / 0 skipped（14 个测试类） |
| `testReleaseUnitTest` | 64/64 通过，0 failures / 0 errors / 0 skipped（14 个测试类） |
| `assembleRelease` | 产出已签名 release APK |
| `lintRelease` | `0 errors, 7 warnings`，无 error；warning 为既有类型（启用 JavaScript、未使用资源） |

构建脚本 fail-closed：缺少任一 `JDXB_RELEASE_*` 签名环境变量时，release 打包任务在设计上直接失败，不会产出未签名正式包。

## 3. 发布产物

- 文件名：`dsh-jdxb-remote-1.1.2-release.apk`（通过 GitHub Releases 附件分发，不提交到 Git）
- 大小：**104,672 bytes**
- SHA-256：`c4201689ed5e0832d2af7c8eefb3dfd0c4b88c7aa09c95115196cd47f6f1a4b4`
- `apksigner verify --verbose --print-certs`：`Verifies`，1 个签名者，APK Signature Scheme **v2: true**，v1/v3/v3.1/v4 为 false（`minSdk 30` 使用 v2 签名）。
- 签名证书：RSA 4096，证书主题 `CN=DSH JDXB Remote, OU=Android Release, O=DSH JDXB Remote, L=Local, C=CN`，证书 SHA-256 `b4a8c1727bae05a6e7bd4c1d3748d25348f4585ca5629b9ea847d13f4e710de5`（与历史正式包为同一发布证书，可覆盖升级同签名旧安装）。
- `aapt2 dump badging`：`package: name='dev.dsh.jdxbremote' versionCode='6' versionName='1.1.2'`，`targetSdkVersion:'34'`，应用标签「DSH节点小宝远程」，启动 Activity `dev.dsh.jdxbremote.MainActivity`；未出现 `application-debuggable`。
- 权限：仅 `android.permission.INTERNET` 与 `android.permission.USE_BIOMETRIC`。
- `zipalign -c -P 16 -v 4`：`Verification successful`（4 字节与 16 KiB 对齐）。

## 4. 本版修复与加固

1.1.2 相对 1.1.1 的变更：

- 取消登录时不再在 `JdxbClient` 仍可能读取明文时提前清零 `SecretWipeTask` 的密钥字节；登录执行器改为缓存线程池，取消后的旧任务不再阻塞下一次登录。
- 退出登录、Cookie 清理未确认、秘密/Keystore 清理未确认状态持久化到应用私有安全状态；进程重建后不会自动登录，并保留重试提示。
- Android 12+ 增加 `data_extraction_rules.xml`，显式关闭云备份与设备间（D2D）迁移。
- README 同步说明跨进程保留的退出/清理状态。

1.1.1 保留的发布隐私加固：默认地址使用中性占位 `http://100.64.1.2:18443`，不包含真实组网 IP 或个人路径。

## 5. 验证边界（未声称已实测）

- 以上为 JVM 单元测试、lint、Gradle 构建、签名/对齐/清单验证。
- 本轮**未重新在真机或模拟器安装运行 1.1.2**：Android Keystore、BiometricPrompt 真实回调时序、CookieManager 对自定义端口的持久化、WebView 实际导航、系统确认弹窗、改址回滚与清理失败路径仍需在目标设备验收。
- 历史版本曾在 Android 13 模拟器完成安装/冷启动到设置页，并在 Android 16 真机通过 adb 同签名覆盖安装；这些记录只说明历史构建，不代表 1.1.2 已完成真机端到端验收。
- 真实手机通过节点小宝虚拟组网登录桌面 DSH 的最后一跳取决于用户自己的组网、防火墙与桌面配置，无法由本地自动化或 JVM 单测保证。

## 6. 可复现性说明

Android Gradle Plugin 在重建签名块时会写入随机化的 SDK 依赖元数据，因此同一源码的重复构建不保证整包 SHA-256 位级一致；应以正式发布附件及其公布的 SHA-256、证书指纹和版本号为准。复现构建步骤见仓库 [README](../README.md)。
