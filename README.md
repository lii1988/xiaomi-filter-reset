# NFC 读写工具

一个不联网的 Android 应用，提供三项功能：

- **读取** NFC 标签的 UID、技术类型和 NDEF 内容。
- **写入** 一条文本记录到可写的 NDEF 标签。
- **重置小米空气净化器滤芯计数**：自动从标签 UID 推算密码，认证后将 NTAG213 第 8 页清零，使净化器显示 100%。

## 构建和安装

### Android Studio

用 **File → Open** 打开包含 `settings.gradle` 的项目根目录，不要单独打开 `app` 或 `src`。等待 Gradle Sync 完成；如果需要设置 Gradle JDK，在 Android Studio 的 Gradle 设置中选 JDK 17，并在 SDK Manager 安装 Android SDK Platform 34。

通过 USB 连接开启了 USB 调试的 Android 手机，在顶部选择 `app` 和你的设备，然后点 **Run ▶**。NFC 功能需要带 NFC 的真机。

如果手机装过 PowerShell 生成的 APK，Android Studio 版可能因签名不同而无法覆盖安装。确认不需要旧版的应用数据后，可先从手机卸载旧版，再点 **Run ▶**。

也可以在项目根目录运行 `.\gradlew.bat :app:assembleDebug`，APK 会生成在 `app\build\outputs\apk\debug\app-debug.apk`。

### 独立 PowerShell 打包

需要 JDK 17、Android SDK Platform 34 和 Android Build Tools 36.1.0。用 PowerShell 在项目目录运行：

```powershell
.\build.ps1
```

如果 JDK 工具不在 `PATH` 且未设置 `JAVA_HOME`，请用 `-JavaHome` 指定 JDK 安装目录，例如 `.\build.ps1 -JavaHome 'C:\Program Files\Java\jdk-17'`。

输出为 `build\nfc-ndef-debug.apk`。可把 APK 传到 Android 手机后打开安装；也可在已授权 USB 调试的手机上用 `adb install -r build\nfc-ndef-debug.apk` 安装。这个 APK 不能在 iPhone 上运行。

## 使用

### NFC 标签读写

1. 在手机设置里打开 NFC，再打开应用。背面靠近标签，即可读取 UID、技术类型和 NDEF 内容。
2. 要写入文本，先移开标签，然后输入文本，点「准备写入文本」并确认。
3. 把要写入的 NDEF 标签贴近手机，等到显示「写入成功，已读回验证」再移开。每次确认只尝试写一张标签，会覆盖原来的全部 NDEF 记录。
4. 如果显示「写入未确认」，先在只读模式下重新读取，确认标签上现有的内容。

### 重置小米滤芯计数

1. 从净化器中抽出滤芯。NFC 贴片在滤芯底部。
2. 点击「重置小米滤芯计数」并确认。
3. 将滤芯底部的 NFC 贴片贴近手机背面（天线通常在手机上半部），保持不动。
4. 等待显示 ✅ 重置成功。屏幕会显示推算的密码、重置前后第 8 页的值。
5. 将滤芯装回净化器，寿命应显示为 100%。若仍显示旧百分比，关机后重新拔插滤芯再开机。

如果显示认证失败，说明这张标签不是使用同一套密码算法的小米 NTAG213 滤芯，不会被写入。

## 滤芯重置原理

小米空气净化器（2S、3H/3C、4/4 Lite/4 Pro、Pro/Pro H 等）的滤芯底部贴有 NXP NTAG213 NFC 标签，第 8 页存储 little-endian uint32 用量计数（0 = 100%）。从第 4 页起读写均需密码。

密码算法（由 [Flamingo-tech](https://github.com/Flamingo-tech/xiaomi-air-purifier-reverse-engineering) 和 Proxmark 社区逆向）：

1. 对标签 7 字节 UID 计算 SHA-1，得到 20 字节摘要 `h`。
2. 取 `h[0]` 的值为 `i`，密码 4 字节依次为 `h[i%20]`、`h[(i+5)%20]`、`h[(i+13)%20]`、`h[(i+17)%20]`。

重置时发送 `PWD_AUTH`（`0x1B` + 密码）认证，再用 `WRITE`（`0xA2 0x08 0x00 0x00 0x00 0x00`）将第 8 页清零，最后读回验证。

> 计数清零不会让滤材变干净。HEPA/活性炭滤芯脏了仍需清洗或更换。
