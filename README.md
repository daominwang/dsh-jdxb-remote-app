# DSH节点小宝远程 · Android 客户端

[插件仓库 dsh-jdxb-remote](https://github.com/daominwang/dsh-jdxb-remote) · [安全设计](docs/android-security-review.md) · [构建与验证](docs/android-verification.md)

「DSH节点小宝远程」是 [dsh-jdxb](https://github.com/daominwang/dsh-jdxb-remote) 插件的轻量原生 Android 客户端。它把运行在电脑上的 DeepSeek Harness（DSH）Web 界面包装在受控的 WebView 中，供手机通过节点小宝虚拟组网访问自己的电脑；App 不包含 DSH 服务端、不实现远程代理，也不修改 DSH、插件或桌面的文件。

> **项目状态：公开预览版源码，版本 1.1.2（versionCode 6）。** 正式签名 APK 仅通过本仓库的 GitHub Releases 分发；请勿从第三方转存站点下载，也不要使用 debug 包作为日常版本。

## 功能

- **轻量 WebView 客户端**：保留 DSH 桌面端完整页面能力，不重复实现聊天 UI。
- **节点小宝虚拟组网专用**：只接受 `http://<100.64.0.0/10 内规范 IPv4>:<显式端口 1..65535>` 的 origin，默认不接受 HTTPS 公网域名、其他私网地址或省略端口。
- **可配置服务器与端口**：可在设置页修改组网 IP 与入口端口，与插件详情页的端口设置配套；改址或仅改端口都会先清除旧会话并要求重新验证。
- **系统生物识别保护访问秘密**：秘密经 Android Keystore 的 auth-per-use AES-256-GCM 密钥加密保存；每次读取、更新或自动登录都需通过 `BiometricPrompt` 系统验证。
- **防泄露默认值**：禁止截屏/最近任务预览（`FLAG_SECURE`），关闭备份，不写日志、不写剪贴板、不落盘明文秘密；退出登录或清除秘密时按系统回调确认清理 Cookie/WebView 数据。
- **桌面调色板对齐**：登录后在 App 自己的同源 WebView 中预置桌面调色板快照，避免新 WebView 因缺少第三方 `dsh-opencode-palette` 的 localStorage 选择而把桌面主题带偏。该逻辑只影响本 App 的 WebView。
- **无统计、无广告、无第三方 SDK**：除用户配置的服务器 origin 外不发起网络请求。

## 环境要求

| 项目 | 要求 |
| --- | --- |
| 手机 | Android 11 及以上（`minSdk 30`），支持系统生物识别或锁屏凭据 |
| 电脑 | 运行 DSH 并安装 `dsh-jdxb` 插件，显式启用 `jdxb-mesh`，提供固定端口、正确 `publicUrl` 与访问密钥 |
| 网络 | 手机与电脑安装节点小宝 App、登录同一账号并加入同一私有网络/VPN |
| 构建 | JDK 17 或更高（Android Studio JBR 21 可用）、Android SDK Platform 36、Build-Tools 36.1.0、Gradle Wrapper（Android Gradle Plugin 8.10.1） |

## 安装正式 APK

1. 打开本仓库的 [Releases](https://github.com/daominwang/dsh-jdxb-remote-app/releases)，下载最新正式签名的 `dsh-jdxb-remote-<版本>-release.apk` 并核对页面公布的 SHA-256。
2. 在手机上允许当前浏览器/文件管理器“安装未知应用”，安装 APK。应用包名为 `dev.dsh.jdxbremote`，显示名称为「DSH节点小宝远程」。
3. 同一发布证书签名的更新包可直接覆盖安装；若此前安装过 Android Debug 证书签名的测试包，需要先卸载旧包（会丢失其中的加密秘密），再安装正式包并重新输入访问密钥。
4. 源码仓库不跟踪任何 APK/AAB；正式签名包只在 Releases 分发，旧版或含过期占位地址的构建不用于公开发布。

> 发布证书由维护者离线保管。其他贡献者可从源码构建 debug 包或用自己的证书签名，但无法为正式包生成可覆盖升级的同一签名。

## 首次配置与使用

1. **电脑端**：确认 `dsh-jdxb` 正在 `jdxb-mesh` 模式下真实监听。在本机 DSH 的插件详情页查看并复制完整入口地址（`http://<电脑组网IP>:<端口>`）与当前访问密钥。
2. **手机端网络**：先打开节点小宝 App，登录与电脑相同的账号并连接虚拟组网/VPN，保持在线。
3. **首次打开 App**：在设置页填写**你自己电脑**的服务器地址，格式为 `http://<电脑组网IP>:<端口>`。输入框的默认值 `http://100.64.1.2:18443` 只是保留的格式占位，不是维护者的电脑、不是自动发现结果，也不保证可达；请务必改为详情页展示的实际地址。
4. **输入访问密钥**：粘贴/输入从本机详情页复制的访问密钥，点击“验证身份、保存并连接”。通过系统指纹、面部或锁屏密码验证后，App 才加密保存秘密并通过原生 `POST /__jdxb/session` 登录。
5. **后续使用**：在未主动退出且没有未确认清理的情况下，再次打开或切回前台后需重新通过系统身份验证来解锁已保存的秘密并自动登录；退出登录状态与未确认清理会跨进程保留，重启后不会自动登录。签名会话默认 12 小时，过期后 App 会要求重新验证并登录。
6. **修改服务器/端口**：在设置页提交新地址后会显示确认框。确认将作废当前登录与验证状态，清除 WebView Cookie 并尽力清理缓存/WebStorage，再次通过系统身份验证后才会向新地址发送访问密钥。若电脑端插件更换了端口，请同时更新手机端地址与节点小宝侧映射。
7. **退出或清除秘密**：“退出登录”清除本机 WebView Cookie，保留加密秘密；“清除秘密”销毁 Keystore 密钥与密文并清除 Cookie。注销状态与未确认的清理结果会持久化到下次启动，清理确认成功前不会自动登录，需按页面提示重试。若怀疑电脑端访问密钥已泄露，请先在 DSH 插件详情页轮换密钥，再在本 App 清除秘密并用新密钥重新保存。

完整步骤见插件仓库的[手机使用指南](https://github.com/daominwang/dsh-jdxb-remote/blob/main/docs/mobile-guide.md)。

## 构建

### Debug 构建

在仓库根目录执行（Windows 示例；其他平台使用 `./gradlew`）：

```powershell
.\gradlew.bat clean testDebugUnitTest assembleDebug lintDebug --console=plain --no-daemon --offline
```

也可用 Android Studio 打开仓库根目录，选择 `app` 的 `debug` 变体，通过 Build → Build APK(s) 生成 `app/build/outputs/apk/debug/app-debug.apk`。`--offline` 需要本机已有相应 Gradle/AGP 依赖缓存；首次在干净环境构建可去掉它，由 Gradle 从 Google Maven / Maven Central 解析。

### Release 构建

`app/build.gradle` 只从环境变量读取签名材料：`JDXB_RELEASE_STORE_FILE`、`JDXB_RELEASE_STORE_PASSWORD`、`JDXB_RELEASE_KEY_ALIAS`、`JDXB_RELEASE_KEY_PASSWORD`。缺少任意一项时，任何 release 打包/安装任务都会在设计上直接失败，不会静默产出未签名正式包。签名密钥库、口令文件和明文口令**绝不能提交到仓库**。

Windows 维护者可使用 [scripts/build-release.ps1](scripts/build-release.ps1)：它从仓库外的受保护目录（默认 `%LOCALAPPDATA%\dsh-jdxb\android-signing`）读取 `.p12` 与 Windows DPAPI 加密口令，只在构建子进程环境中短暂使用，随后清除环境变量。该脚本假定当前 Windows 用户能解密 DPAPI 文件；其他平台/贡献者可自行导出环境变量并调用 Gradle。发布归档由维护者在构建校验后复制到本地 `dist/`（该目录被 Git 忽略）并上传 GitHub Releases。

构建输出：
- debug：`app/build/outputs/apk/debug/app-debug.apk`
- release：`app/build/outputs/apk/release/app-release.apk`（正式签名时）

## 安全模型

| 风险 | 处理 |
| --- | --- |
| 访问秘密被其他 App/备份/调试读取 | Android Keystore auth-per-use AES-256-GCM；`BiometricPrompt` 绑定 `CryptoObject`；`allowBackup=false`、`fullBackupContent=false`、`FLAG_SECURE`；不写日志/剪贴板/文件 |
| 恶意 URL、开放重定向、其他端口或协议 | 严格解析 `http://` + 规范组网 IPv4 + 显式端口；所有 WebView 导航、原生请求、Cookie 与登录目标均绑定到同一已保存 origin；其他主机/端口/协议一律拦截 |
| 改址时把秘密发给不可信主机 | 改址（含仅改端口）先确认、清 Cookie/缓存/旧认证，再要求系统重新验证后才读取/发送秘密；失败则保留或回滚原配置 |
| 认证期间切后台/生命周期竞争 | `AuthLifecycleGuard`、`CookieClearTracker`、`SecretWipeTask`、`OriginSwitchCoordinator`、`ConfigCommitGuard` 等协作，取消/回滚未完成的敏感操作 |
| Cookie 清理失败却显示成功 | 以系统回调与 flush 确认为准；清 Cookie 失败可重试，清除秘密失败会明确警告 |
| 调色板同步把桌面主题带偏 | 只在 App 自己的 WebView 首次加载前通过同源合成 bootstrap 写入客户端 localStorage 快照；不修改服务端、插件、DSH 文件或桌面配置 |

边界：App 只是客户端外壳。节点小宝组网内使用明文 HTTP，链路保密性取决于私有组网本身；手机被 root、系统本身被攻破、或用户主动把访问密钥交给他人不在防护范围内。“退出登录”只清除本机数据，服务端没有全局注销端点，必要时请在电脑端轮换访问密钥。

详细设计、已修复问题与残余风险见 [docs/android-security-review.md](docs/android-security-review.md)。

## 已知限制

- **仅支持节点小宝虚拟组网 HTTP 入口**：不直接支持公网 HTTPS 域名、自签证书固定或浏览器插件；如果插件仅以 `loopback` + HTTPS 网关运行，请使用手机浏览器或另行开发客户端。
- **默认地址是占位符**：`100.64.1.2` 仅用于示意格式，App 不自动发现电脑；首次使用必须手动填写自己的地址。
- **单平台 JVM 验证为主**：自动化测试运行在 JVM，覆盖 URL/导航/客户端/协调器/文案等；Android Keystore、BiometricPrompt 真机回调时序、CookieManager 落盘、WebView 导航、系统弹窗与主 Activity 的回调接线仍需在真实设备上验收。公开仓库的构建记录不等同于所有真机均通过。
- **调色板快照是静态的**：App 内置了特定桌面第三方调色板状态；若你桌面使用不同主题或插件升级后修改存储键，外观可能与桌面不一致（不影响认证与远程控制）。App 不会读取手机外部的桌面设置。
- **依赖第三方插件行为**：调色板对齐针对 `dsh-opencode-palette` v2 localStorage 行为设计，第三方更新可能使其失效。
- **正式签名只有维护者能完成**：发布密钥与 DPAPI 口令不在仓库内，丢失后无法向已安装用户发布同签名升级包；请维护者离线备份。
- **仅原生 `http://` 单跳**：不建议在公共 Wi-Fi、共享组网、不可信 VPN 或直接公网映射中使用；敏感环境请自行叠加可信网络层。

## 隐私说明

App 不收集、不上报遥测或崩溃日志，不申请除 `INTERNET` 与 `USE_BIOMETRIC` 外的权限。访问秘密只保存在本机 App 私有存储的密文中，系统验证通过后在内存中短暂用于向已保存 origin 登录。服务器地址与加密秘密保存在应用私有 SharedPreferences；卸载应用或清除秘密会删除这些数据（系统级备份已禁用）。调色板 bootstrap 只向本 App WebView 的 localStorage 写入 UI 偏好，不包含账号、密钥或访问记录。

## 目录结构

```text
app/src/main/java/dev/dsh/jdxbremote/   客户端逻辑（URL、导航、Keystore、认证生命周期、调色板等）
app/src/main/res/                       主题、字符串、图标
app/src/test/java/dev/dsh/jdxbremote/   JVM 单元测试
scripts/build-release.ps1               Windows 维护者签名构建脚本
docs/                                   安全设计与构建验证摘要
```

## 许可

Android 客户端以 MIT License 发布，Copyright © 2026 daominwang，详见 [LICENSE](LICENSE)。服务端插件 `dsh-jdxb` 是另一个仓库，基于 UUMit 的 MIT 许可上游修改，其许可与署名以插件仓库为准。DeepSeek Harness、UUMit、节点小宝均为各自权利人的产品或商标，本项目与它们无官方关联或背书。
