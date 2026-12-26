# VPS Deck

Android 10 及以上的本地 VPS 管理工具。Kotlin、Compose Material 3，API 36，JDK 17。手机不需要 Root、Termux 或额外的终端程序。仅连接自己有权管理的主机。

### P0

使用系统强生物认证或锁屏凭据解锁。先配置 SOCKS5 或 HTTP CONNECT，再添加主机。核对 SSH 主机公钥 SHA256 指纹后才可认证。连接测试也执行完整验证。默认服务器可在解锁后自动连接。服务器列表支持分组、搜索、收藏与排序。终端支持多标签及 tmux，长按屏幕可以选择历史输出。密码和导入的 OpenSSH 密钥仅写入本机加密目录。

独立 VPN 模式禁用。强制代理只约束本应用到代理入口的连接，无法保证外部客户端出口。务必检查 DIRECT 规则。代理认证采用 SOCKS5 用户名密码或 HTTP Basic，不是 TLS，推荐使用手机本地回环代理。

### 构建

在 Android Studio 中打开包含 settings.gradle 的工程根目录，选择 JDK 17。Codex Linux 新实例先执行 bash setup.sh，已有 SDK 的普通开发机可使用标准 ANDROID_HOME 和 JAVA_HOME。执行 bash verify.sh 生成 app/build/outputs/apk/debug/app-debug.apk。已缓存时可使用 bash verify.sh --offline。

运行 python3 tools/lab.py 需要 Debian、OpenSSH、rootless Docker 和 strace。运行 python3 tools/renderer_test.py 需要 Chromium 和 Python Playwright。GitHub Actions 的 Android debug APK 工作流只生成测试签名，未配置任何发布证书。

### P1

进入已连接的标签后可切换到文件或监控。点文件名编辑 UTF-8 文本，用行末菜单上传、下载或操作项目。编辑默认先做备份，远程替换可能更改所有权和 ACL。监控曲线由 SSH 通道读取 /proc 和系统命令生成。设置页可保存快捷命令，终端工具菜单中确认后发送。

### P2

监控页可切换资源、systemd 与 Docker。启停操作和容器终端需要确认。仅使用当前 SSH 身份，不尝试 sudo。Docker 优先使用当前用户的本机 Unix 套接字，其次使用 /var/run/docker.sock，容器 shell 需要 /bin/sh。
