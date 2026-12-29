# VPS Deck 0.5.0 · 六套主题与终端修复

**请选择一个适合当前安装的 APK。请勿先卸载旧版。**

| 当前安装 | 直接下载 | 应用 ID |
| --- | --- | --- |
| VPS Deck 自检 0.4.3，需保留原配置 | [兼容版，覆盖安装](https://raw.githubusercontent.com/www499/VPS-Deck/refs/tags/v0.5.0/VPS-Deck-0.5.0-compat.apk) | dev.vpsdeck.check |
| VPS Deck 常规版，或全新安装 | [标准版](https://raw.githubusercontent.com/www499/VPS-Deck/refs/tags/v0.5.0/VPS-Deck-0.5.0-standard.apk) | dev.vpsdeck |

两包功能相同，数据独立。兼容版升级后桌面名称为「VPS Deck · 兼容」。更新会结束当前进程，重要远程任务请先用 tmux 保留。旧安装签名不同时请停止升级，避免因卸载丢失密钥和配置。

## 本次更新

- 在「设置 → 外观主题」或已连接终端的「⋮ → 切换主题」即时切换，选择保存在设备上。
- 深海青、冰川蓝、暮光紫、松林绿、琥珀金、晨雾白六套预设。五套深色主题可以叠加 OLED 纯黑。
- 包含 0.4.3 的 W02 离线终端加载修复。可通过「设置 → 终端 → 离线终端自检」检查中文回显。
- 继续要求配置 SOCKS5 或 HTTP CONNECT 代理。请核对外部代理的 DIRECT 规则，应用无法验证实际出口。

## 安装包校验

最低 Android 10，目标 Android 16，包含 ARM64。版本码 8。两包均为关闭调试的 Release，采用与本项目云端 0.4.3 相同的**测试证书**，不用于应用商店发行。GitHub Actions 在其他构建机生成的证书可能不同。

[下载 SHA256SUMS](https://raw.githubusercontent.com/www499/VPS-Deck/refs/tags/v0.5.0/SHA256SUMS)

~~~
085bdfc3043d7072911f208f3652c207eed06105f9535bcf44795ba58f9770bf  VPS-Deck-0.5.0-compat.apk
eeeaa28c488d9ab9b789471293320ac182f344841aa0a1aa83e9142d20f963f7  VPS-Deck-0.5.0-standard.apk
~~~

测试证书 SHA-256
05db52459010bb2eb8c64fe4f2068f4b945dde6cdee48364a5d193facc9d0ae0

此版本标签用于分发安装包，GitHub 自动生成的 Source code 压缩包也只含两份 APK、本说明和校验文件。
