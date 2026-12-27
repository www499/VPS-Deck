# VPS Deck

面向 Android 10 及以上设备的原生 VPS 管理应用。支持简体中文、Material 3 深色与 OLED 主题。手机无需 Root 或 Termux。仅用于本人拥有或获准管理的主机。

**连接前必须配置 SOCKS5 或 HTTP CONNECT 代理。** 目标域名交给代理解析。代理不可用、认证失败和主机指纹变化均会中止连接。单独依赖第三方系统 VPN 时无法可靠核验按应用分流和路由覆盖，因此已禁用此选项。外部代理自己的 DIRECT 规则可能直出，请独立检查客户端。

## 使用和文档

1. 在手机设置安全锁屏，安装已签名的 Trial 测试 APK。首次解锁后添加本地代理端口。
2. 添加服务器，选择密码或导入 OpenSSH 私钥。使用独立渠道核实 SHA256 主机指纹。可以指定一台解锁后自动连接的服务器。
3. 连接后进入交互终端。底部切换文件、资源、systemd 和 Docker 管理。远程操作仅使用当前 SSH 用户权限。

- [中文使用说明](docs/使用说明.md) 包括快捷键、tmux、文件备份和数据清除。
- [网络与安全边界](docs/网络与安全.md) 解释代理、VPN、主机密钥和加密存储。
- [测试报告](docs/测试报告.md) 说明已执行检查、测试范围和复现条件。
- [已知问题和设备验收](docs/已知问题.md) 列出尚未验证的环节。
- [依赖与许可证](docs/依赖与许可证.md) 记录版本、来源和分发要求。

## 构建

直接用 Android Studio 打开本目录。使用 JDK 17、Gradle Wrapper 8.13、AGP 8.11.1、Kotlin 2.1.21、Android SDK 36、Build Tools 36.0.0。最低 API 29、目标 API 36。已有 Android 开发环境可跳过环境初始化。全新 Codex Linux x86_64 实例执行以下命令。

```bash
bash setup.sh
source "$HOME/android-env.sh"
bash verify.sh
```

缓存齐全时执行 `bash verify.sh --offline`。脚本运行核心和应用单元测试、Debug 与 Trial 的 Lint 和 APK 构建，核对 APK 签名、ZIP、入口、资源、权限、SDK 与原生库对齐，写入 `build/evidence/`。无需日常清理 Gradle 缓存。

| 构建 | 输出 | 用途 |
| --- | --- | --- |
| Trial | `app/build/outputs/apk/trial/app-trial.apk` | 推荐手工验收。禁用调试，使用构建机的测试证书 |
| Debug | `app/build/outputs/apk/debug/app-debug.apk` | 仅供调试开发，允许调试器附加 |
| Release | `./gradlew :app:assembleRelease` | 保留无签名配置，正式签名由使用者独立管理 |

两种测试包的应用 ID 相同。不同构建机可能生成不同证书，覆盖安装需要同一签名。卸载会清除本机密钥。仓库不需要、也不含签名私钥。

[GitHub Actions 工作流](.github/workflows/android.yml) 在推送、拉取请求或手动触发时编译，将两个测试 APK 和 SHA256SUMS 上传为 VPS-Deck-test，将验证日志上传为 VPS-Deck-evidence。在 [Actions 构建记录](https://github.com/www499/VPS-Deck/actions/workflows/android.yml) 中打开一次成功的构建，在页面下方的 Artifacts 下载 VPS-Deck-test，解压后选择 VPS-Deck-trial.apk。

每次 GitHub 托管构建会生成临时测试证书。请在解压目录运行 `sha256sum -c SHA256SUMS`，使用本次构建附带的校验清单。文档里旧版本的哈希只适用于当时交付的文件。若已经安装其他构建的测试包，请先核对签名，避免因卸载丢失服务器配置和凭据。

## 工程结构

- `app` 是 Android 客户端。Compose 负责界面，DeckVm 维护页面与会话状态。Room 保存 AES-GCM 密文，Android Keystore 保护目录密钥，DataStore 保存不敏感的偏好。
- `core` 是 Kotlin/JVM 核心。ProxyGate 独占代理入口连接，JSch 只获得预连接隧道。Shell 使用 PTY 双向字节流。文件、指标、运维命令和容器 PTY 复用已核验的 SSH 连接。
- `app/src/main/assets/term` 只包含本地终端资源，使用 xterm.js、受限 WebView 和原生输入连接。测试专用代码在单独的测试源集内。
- `tools` 包含策略守卫、隔离 OpenSSH、Android JVM 界面、浏览器渲染和 Docker CLI 测试。`licenses` 中的通知随应用分发。

## 已保留的版本

| 阶段 | Git 标签 | 内容 |
| --- | --- | --- |
| P0 | `p0-0.1.0` | 强制代理、主机认证、凭据、服务器、交互终端 |
| P1 | `p1-0.2.0` | SFTP、资源曲线、快捷命令 |
| P2 | `p2-0.3.0` | systemd、Docker 和容器终端 |
| 验收 | `v0.4.1` | 进一步限制 SSH 库与输入回放、子目录搜索、关闭调试的测试包、扩展回归与文档 |

查看历史可使用交付的 Git bundle 执行 `git clone VPS-Deck.git.bundle VPSDeck`。源码 ZIP 可以直接打开，未携带 .git 或本机缓存。
