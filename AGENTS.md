# VPS Deck 工程协作

本工程由 app 和 core 构成。最低 API 29，compileSdk 与 targetSdk 均为 36。Android 构建使用 JDK 17、Gradle Wrapper 8.13、AGP 8.11.1、Kotlin 及 Compose 编译器 2.1.21、KSP 2.1.21-2.0.2。运行时组件及许可见 docs/依赖与许可证.md。

## 本机环境和构建

- 云端实例为 Linux x86_64。新实例首先检查已有 SDK、JDK、磁盘和 KVM。需要初始化时运行 `bash setup.sh`，当前 shell 运行 `source "$HOME/android-env.sh"`。保留 ~/.gradle、~/Android/Sdk、~/.android、~/.cache/android-bootstrap 和工程构建缓存。不要例行 clean。
- 日常运行 `bash verify.sh --offline`，新增依赖或缓存不完整时去掉 --offline。构建两个带测试证书的 APK，Trial 关闭调试，Debug 用于调试。release 无签名。脚本与 Actions 都不需要发布证书。
- 本云端实例没有可用 KVM。JVM 验证只能涵盖部分 Android 行为。不要把 Robolectric、Chromium 或签名校验称作真机安装测试。

## 安全约束

- 唯一目标网络路径为 core 的 ProxyGate 与 Ssh。业务层不得创建 Socket、解析目标域名、使用进程网络绑定绕过策略或启用直连。SSH 只得到已建立的单次隧道，不应传入实际服务器地址。当前不支持可证明安全的独立系统 VPN，继续拒绝该模式。
- 维持主机指纹严格校验。首次信任前不能提交登录身份，变更时不能在告警弹窗直接覆盖。不要自动提权。运维控制、覆盖、删除与递归遍历须明确确认。
- 用户凭据和快捷命令仅写入加密目录。禁止日志记录主机凭据或终端内容。不得提交真实凭据、密钥库、测试临时目录和用户级配置。测试辅助代码只能放在测试源集。
- 修改网络、终端或锁定行为后，先复查取消和后台路径，再运行策略检查以及隔离回归。禁止把本机 Docker 套接字挂入 SSH 测试容器。

## 测试

- `python3 tools/policy_check.py` 为静态预警。`python3 tools/lab.py --record regression` 使用隔离 OpenSSH、回环代理及 strace 验证实际网络系统调用。长测加 `--seconds 1200 --record soak`，使用独立记录名。
- `python3 tools/ui_lab.py` 运行 API 29 和 36 的 Robolectric 测试。仅该套件需要额外 JDK 21 测试进程。`python3 tools/renderer_test.py` 和 `python3 tools/terminal_lab.py` 需要 Chromium 和 Python Playwright。`python3 tools/docker_lab.py` 只对随机创建的测试容器执行 CLI 操作。
- 完整依赖、环境前提、证据与设备验收范围见 docs/测试报告.md 和 docs/已知问题.md。升级依赖后重新运行 `python3 tools/audit.py` 并人工复核许可。
