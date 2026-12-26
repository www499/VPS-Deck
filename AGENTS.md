# VPS Deck

以 Kotlin、Compose Material 3、Room、DataStore、Android Keystore 开发。最低 API 29，compileSdk 与 targetSdk 均为 36，Gradle 8.13，JDK 17。首次配置使用 bash setup.sh。日常优先 bash verify.sh --offline，新增依赖时去掉 --offline。保留 SDK 和 Gradle 缓存。

- 所有目标网络操作必须通过 core 的 ProxyGate 与 Ssh。业务层不得创建 Socket、解析目标域名、设置绕过 VPN 的网络绑定或启用直连。保持已知主机指纹严格校验，禁止自动信任和自动提权。
- 用户凭据只写入加密目录。禁止日志记录主机凭据和终端内容。不要提交真实凭据、密钥库、测试临时目录或 Gradle 用户级配置。
- 运行 python3 tools/lab.py 进行回环隔离测试，需要 OpenSSH、rootless Docker、strace、Python 3。运行 python3 tools/renderer_test.py 验证本地 xterm 文档，需要 Chromium 和 Python Playwright。两者不能替代 Android 设备测试。
- 每次变更先复查网络策略、锁定与后台行为、UI 的错误与取消路径。JVM 网络测试与静态检查不可声称为真机验证。
