# 轻喵 Android

通过手机流量、Wi-Fi 或局域网连接正在运行的 LightMao 桌面端，在手机上选择电脑里的项目、打开或新建会话、发任务、查看回复和停止执行。模型调用、文件操作、权限和计费均沿用电脑上的当前账号。手机无需填写 API Key。

## 开始使用

1. 安装 Android 8.0 及以上版本可用的 APK。在电脑上启动包含「手机遥控」的桌面版并登录。Windows 用户可在「文件 → 设置 → 常规」中找到入口。
2. 外出前在电脑选择「公网 · 手机流量或 Wi-Fi」，点「开启配对」。请保持电脑唤醒、联网并运行轻喵。此模式无需公网 IP 或路由器端口映射。已有的局域网配对需先断开。仅在家里使用时，也可在同一局域网选电脑的 IPv4 地址直连。
3. 手机扫描二维码。也可以从相册选择配对截图，或粘贴电脑复制的完整配对码。配对码包含一次性凭据，3 分钟内有效，请勿分享。
4. 选择项目和会话，发送文字任务。打开会话时自动更新状态，执行中点「停止」并确认可中断任务。需要权限确认或决策时请回到电脑处理。
5. 可在手机「我的电脑」点「断开」，或在电脑点「关闭连接」。断开后，已提交的任务会继续执行。

一次只允许一台手机，配对最长 12 小时。看到「公网已连接」后可以关闭 Wi-Fi 验证。公网会话凭据由 Android Keystore 加密保存在本机，手机应用重启后可在有效期内恢复。局域网凭据只在内存中保存。电脑退出账号、重新配对或彻底退出轻喵后需要重新扫码。手机离线断开时会清除本机凭据，若要立即撤销电脑侧授权，请在电脑上点「关闭连接」。

会话打开时自动刷新。暂时断网时只重试读取，不自动补发任务。发送后若未收到确认，请先刷新查看结果。每次显示最近 50 条消息，超长回复可回到电脑查看。

## 构建

Android Studio 打开本目录，使用 JDK 17 或 21、SDK Platform 35、Build Tools 35.0.0。运行 `.\gradlew.bat :app:assembleDebug` 或 `./gradlew :app:assembleDebug`，包装器会下载并校验 Gradle 8.11.1。原生 Java 界面使用 ZXing Core 3.5.3 离线识别二维码。

Windows 还可设置 `JAVA_HOME`、`ANDROID_HOME` 后执行以下命令。脚本直接使用 Android SDK 工具，首次下载 ZXing 并检查 SHA-256，使用本机 Android 调试证书签名。

```powershell
.\build-debug.ps1
adb install -r build\LightMao-Android-debug.apk
```

调试时可选择电脑端「USB 调试 · 127.0.0.1」，记下开启配对后显示的端口，将下方两个端口都替换为实际值，再扫码。重新开启配对会更换端口。

```sh
adb reverse tcp:54321 tcp:54321
```

## 接口

公网使用 `LM2|手机中继标识|一次性密钥`。客户端仅连接固定的轻喵 HTTPS 中继地址。配对成功后换用独立的会话密钥。见桌面仓库 `deploy/phone-relay/README.md`。

局域网使用 `LM1|IPv4:port|证书 SHA-256 十六进制指纹|一次性随机值`。客户端在 HTTPS 握手时校验指纹及地址。向 `/v1` POST JSON，使用 Bearer 凭据，首次 `pair` 换取临时连接令牌。两种模式均支持以下操作。

| 操作 | 字段 | 用途 |
| --- | --- | --- |
| projects | 无 | 列出可用项目 |
| sessions | project、可选 cursor | 分页浏览会话 |
| create | project | 新建会话 |
| view | session | 读取最近消息、当前任务和进度 |
| send | session、prompt | 提交文字任务 |
| stop | run | 停止指定任务 |
| disconnect | 无 | 撤销连接 |

配套桌面实现见 LightMao 仓库的 `apps/desktop/phone.cjs` 与 `apps/web/src/features/PhoneRemote.tsx`。客户端不会接收桌面登录令牌或直接访问本地 Agent 的任意路径。
