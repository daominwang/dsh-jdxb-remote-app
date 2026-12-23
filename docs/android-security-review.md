# 安全设计与审查摘要

本文是 Android 客户端「DSH节点小宝远程」的公开安全说明，概述代码实际采用的控制、历史独立审查中修复的问题以及残余风险。它不替代对具体版本源码的审计，也不构成对任何真实手机环境的安全保证。

## 1. 资产与威胁模型

需要保护的资产：

1. 电脑端 DSH 的访问密钥（单主人全权秘密，泄露等价于远程控制主人 DSH）；
2. 由密钥换取的 `jdxb_session` 签名 Cookie；
3. 本机保存的服务器 origin 配置及其完整性；
4. 桌面 DSH 主题/其他本地设置不被 App 意外修改。

假设 Android 系统、Keystore、BiometricPrompt 与 WebView 沙箱本身可信；不防护已 root/被攻破的设备、恶意系统框架或用户主动泄露密钥。网络层为节点小宝私有组网上的明文 HTTP；同一私有组网内的被动监听风险由组网自身承担，App 不提供额外 TLS。

## 2. 服务器地址与导航约束

- `ServerUrl` 只接受 `http://`、单个 `100.64.0.0/10` 规范点分 IPv4、显式十进制端口 `1..65535` 和可选单个根斜杠；拒绝 userinfo、路径、query、fragment、前导零、符号、空白、小数、HTTP 默认端口省略、HTTPS 和范围外地址。
- 校验后生成唯一 `Origin` 对象（scheme/host/port），后续登录请求、WebView 导航、Cookie 与错误文案全部从该对象派生。
- `JdxbNavigation` 对每个 WebView 导航分类：仅同源是 `ALLOWED`，同源登录路径为 `LOGIN`，其他主机、端口、协议、开放重定向、`javascript:` 等一律 `BLOCKED`。
- 合成调色板 bootstrap 仅在完全同源且路径精确匹配 `/__jdxb_native__/palette-bootstrap` 时注入；不会向其他 origin 写入或泄露任何内容。

## 3. 访问秘密与身份验证

- `SecretVault` 使用 Android Keystore 中 auth-per-use 的 AES-256-GCM 密钥加密访问秘密；加密/解密通过 `BiometricPrompt` 与 `CryptoObject(Cipher)` 绑定系统身份验证。
- 未通过系统验证前不读取明文秘密、不写新秘密、不自动登录；无安全锁屏/生物识别时不退化为明文存储。
- 明文仅在内存中短暂用于原生登录请求；不写日志、不写剪贴板、不写外部文件；`SecretWipeTask` 在取消/清除时显式清零可清零的字节缓冲并删除密文/销毁密钥。
- 清单关闭系统备份（`allowBackup=false`、`fullBackupContent=false`），窗口启用 `FLAG_SECURE` 防止截屏/最近任务缩略图残留。
- 明文秘密不写入 SharedPreferences；其中只保存规范化服务器地址、密文/IV 等非明文材料（具体字段以源码为准）。

## 4. 原生登录与 Cookie 处理

- 登录只用原生 `JdxbClient` 向已校验 origin 的 `/__jdxb/session` 发送表单；不把秘密交给 WebView 页面脚本。
- 仅当返回 `HTTP 303`、`Location` 合法且 `Set-Cookie` 中的 `jdxb_session` 通过校验时，才写入 WebView `CookieManager` 并加载 DSH；否则不进入 DSH 页面。
- 会话过期（被重定向回登录页或收到未授权响应）时停止加载、重新要求系统身份验证后再登录，不无限循环或静默回退。
- 退出登录/清除秘密要求系统确认 Cookie 已被移除并 `flush`；若不能确认，不显示成功并提示重试。WebView 缓存、历史/表单和 WebStorage 的清理尽力而为，系统不提供逐项回执，界面文案需与此一致。

## 5. 改址/改端口的状态机

仅更改端口也属于更换 origin。`OriginSwitchCoordinator` 与 `AuthLifecycleGuard`、`ConfigCommitGuard`、`CookieClearTracker` 等协作，保证：

1. 明确向用户展示新旧 origin，并说明将向新地址发送访问密钥；取消不改变任何设置。
2. 确认后先作废旧认证、清除 Cookie/尽力清理 WebView 数据；清理失败则保留旧配置并可重试，不向新地址发送秘密。
3. 旧会话确认清除后，要求重新通过系统身份验证；未完成验证时地址不切换。
4. 新配置写入失败时回滚旧配置；若回滚也无法确认，明确警告用户，不声称成功。
5. 访问秘密在以上步骤全部满足前不读取、不发送。

## 6. 调色板与桌面隔离

桌面若安装第三方 `dsh-opencode-palette`，其选择保存在桌面浏览器 localStorage；新 App WebView 缺少该选择时可能回退默认深色，并通过 DSH 主题同步把宿主偏好写成深色。客户端仅在自身 WebView 登录成功后、加载真实 DSH 前，通过 `shouldInterceptRequest` 返回同源合成页 `/__jdxb_native__/palette-bootstrap`，向**本 App 的 localStorage** 写入桌面所用的调色板偏好（`theme`、`mode`、`size`、`fontKey`、`followAppearance` 等 UI 状态），然后跳转 `/`。它不调用 DSH 设置接口、不注入覆盖颜色 CSS/JS、不修改桌面配置或服务端文件。该快照为静态 UI 偏好，不含账号、Cookie、访问密钥或聊天数据。

## 7. 独立审查中发现并已修复的问题

项目在开发阶段进行过独立安全审查与复审。以下问题类型已在后续版本修复并由回归测试覆盖：

- **认证生命周期竞争**：认证进行中进入后台可能绕过回前台重新验证 → 引入认证生命周期守卫与状态测试。
- **Cookie 清除结果被忽略**：系统回调失败或未 flush 仍可能显示成功 → 引入清除跟踪、失败重试入口与真实文案。
- **路径点段规范化**：导航分类对路径点段做规范化，避免同源登录路径被别名绕过。
- **取消任务的内存卫生**：未开始任务取消时尽量显式清零明文缓冲。
- **错误文案不一致**：超时/5xx/网络不可达提示与实际行为对齐并要求带当前 origin。
- **发布归档卫生**：仅使用正式签名、`debuggable=false` 的 release 包作为发行版；debug 包不用于正式分发。

## 8. 残余风险与验证边界

- JVM 单元测试无法替代真实 Android Keystore、BiometricPrompt 回调时序、CookieManager 持久化、WebView 实际导航与系统弹窗交互；这些必须在目标真机/系统版本上验收，尤其生物识别取消、锁屏变更、切后台、配置回滚和清 Cookie 失败路径。
- 第三方调色板实现变化会使快照失效；只影响外观，不影响认证边界。
- 访问秘密在电脑端插件 profile 中明文保存，在 mesh 明文 HTTP 跳上传输；手机端 Keystore 保护不改变服务端与网络层风险。
- 服务端为单主人无状态签名会话，没有远程全局注销；App 的退出/清除仅保证本机清理。
- 本项目按 MIT License 现状提供，不附带任何明示或默示安全保证。发现漏洞请优先通过 GitHub 仓库的私下安全报告渠道联系维护者，不要在公开 issue 中贴出真实访问密钥、Cookie、组网地址或日志。
