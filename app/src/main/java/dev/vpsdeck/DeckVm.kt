package dev.vpsdeck

import android.app.Application
import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.vpsdeck.core.*
import dev.vpsdeck.store.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class Page(val title: String) {
    SERVERS("服务器"),
    TERMINAL("终端"),
    FILES("文件"),
    MONITOR("监控"),
    SETTINGS("设置"),
}

enum class PanelErrorKind { DEVICE, NETWORK, TLS }

data class PanelIssue(val kind: PanelErrorKind, val detail: String)

class DeckVm(app: Application) : AndroidViewModel(app) {
    private val deck = app as DeckApp
    private val mutex = Mutex()
    private var session: VaultSession? = null
    private var generation = 0
    private var lastInput = SystemClock.elapsedRealtime()
    private var backgroundAt: Long? = null
    val foreground = MutableStateFlow(false)
    var catalog by mutableStateOf<Catalog?>(null)
        private set

    var options by mutableStateOf(Options())
        private set

    var lockMessage by mutableStateOf("")
    var busy by mutableStateOf(false)
        private set

    var page by mutableStateOf(Page.SERVERS)
    val tabs = mutableStateListOf<Terminal>()
    var tabId by mutableStateOf("")
    val selected
        get() = tabs.firstOrNull { it.id == tabId }

    val metrics = mutableStateMapOf<String, List<Metrics>>()
    val metricErrors = mutableStateMapOf<String, String>()
    private val monitors = mutableMapOf<String, Job>()
    private var forceSample by mutableIntStateOf(0)

    fun refresh() {
        forceSample++
    }

    private fun track(tab: Terminal) {
        val id = tab.serverId
        if (monitors.containsKey(id)) return
        monitors[id] = viewModelScope.launch {
            var previous: Link? = null
            while (isActive) {
                val source =
                    tabs
                        .asSequence()
                        .filter { it.serverId == id }
                        .mapNotNull { it.connection.value }
                        .firstOrNull { it.connected }
                if (source == null) {
                    metrics.remove(id)
                    metricErrors.remove(id)
                    previous = null
                    delay(600)
                    continue
                }
                if (previous !== source) metrics.remove(id)
                previous = source
                val existing = metrics[id].orEmpty()
                val revision = forceSample
                try {
                    val current =
                        runInterruptible(Dispatchers.IO) { source.metrics(existing.lastOrNull()) }
                    ensureActive()
                    if (source.connected) metrics[id] = (existing + current).takeLast(90)
                    metricErrors.remove(id)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    metricErrors[id] = "无法读取系统指标，请检查远程 shell 与 /proc 权限"
                }
                val updated = SystemClock.elapsedRealtime()
                while (isActive && source.connected && revision == forceSample) {
                    val interval =
                        when {
                            !foreground.value -> 60
                            page == Page.MONITOR && selected?.serverId == id -> options.refresh
                            page == Page.SERVERS -> maxOf(options.refresh, 12)
                            else -> maxOf(options.refresh, 30)
                        }
                    if (SystemClock.elapsedRealtime() - updated >= interval * 1000L) break
                    delay(600)
                }
            }
        }
    }

    val notices = MutableSharedFlow<String>(extraBufferCapacity = 10)

    fun notice(text: String) {
        notices.tryEmit(text)
    }

    var editor by mutableStateOf<Any?>(null)
    var fileNavigationBlock by mutableStateOf<String?>(null)

    var panelServerId by mutableStateOf<String?>(null)
        private set
    var panelTrust by mutableStateOf<Pair<Server, ConnectionFailure.Trust>?>(null)
        private set
    var panelError by mutableStateOf<PanelIssue?>(null)
        private set
    var panelEntry by mutableStateOf<String?>(null)
        private set
    private var panelBridge: PanelBridge? = null
    private var releasePanelView: (() -> Unit)? = null

    fun openPanel(s: Server) {
        val current = catalog?.servers?.singleOrNull { it.id == s.id } ?: return
        closePanel()
        if (!current.panelEnabled) {
            editor = current
            return
        }
        panelServerId = current.id
        val route = catalog?.routes?.singleOrNull { it.id == current.routeId }
        if (route == null) {
            panelError = PanelIssue(PanelErrorKind.NETWORK, "尚未关联有效代理")
            return
        }
        lateinit var bridge: PanelBridge
        fun fail(failure: ConnectionFailure) {
            viewModelScope.launch {
                if (panelBridge !== bridge) return@launch
                releasePanel()
                if (failure is ConnectionFailure.Trust) {
                    panelTrust = current to failure
                    return@launch
                }
                val kind = when (failure) {
                    is ConnectionFailure.Device -> PanelErrorKind.DEVICE
                    is ConnectionFailure.Tls -> PanelErrorKind.TLS
                    else -> PanelErrorKind.NETWORK
                }
                panelError = PanelIssue(kind, failure.message.orEmpty())
            }
        }
        bridge = PanelBridge(
            deck.gate, current, route,
            onTrustIssue = ::fail,
            onError = ::fail,
        )
        panelBridge = bridge
        viewModelScope.launch {
            try {
                val entry = withContext(Dispatchers.IO) { bridge.start() }
                if (panelBridge === bridge) panelEntry = entry
            } catch (e: CancellationException) {
                bridge.close()
                throw e
            } catch (_: Exception) {
                fail(ConnectionFailure.Device("无法启动本机回环监听，请检查本地端口"))
            }
        }
    }

    fun attachPanel(entry: String, release: () -> Unit): Boolean {
        if (panelEntry != entry) return false
        releasePanelView = release
        return true
    }

    fun panelFailed(entry: String, detail: String) {
        if (panelEntry != entry) return
        releasePanel()
        panelError = PanelIssue(PanelErrorKind.DEVICE, detail)
    }

    private fun releasePanel() {
        panelBridge?.close()
        panelBridge = null
        panelEntry = null
        releasePanelView?.invoke()
        releasePanelView = null
    }

    fun closePanel() {
        releasePanel()
        panelServerId = null
        panelTrust = null
        panelError = null
    }

    fun trustPanelCert(s: Server, observed: String) {
        val (pending, issue) = panelTrust ?: return
        val current = catalog?.servers?.singleOrNull { it.id == s.id } ?: return
        if (busy || current != pending || s != current || panelServerId != s.id ||
            !current.panelHttps || current.panelCertPin.isNotEmpty() || issue.changed ||
            issue.observed != observed
        ) return
        val pinned = current.copy(panelCertPin = observed)
        pinned.validate()
        // A certificate confirmation must not disconnect unrelated terminal sessions.
        change({ old ->
            old.copy(servers = old.servers.map { if (it.id == s.id) pinned else it })
        }) {
            if (panelTrust?.second === issue) openPanel(pinned)
        }
    }

    fun canNavigate(): Boolean {
        val reason = fileNavigationBlock ?: return true
        notice(reason)
        return false
    }

    private var testTicket: ProxyGate.Attempt? = null
    var testing by mutableStateOf<String?>(null)
        private set

    val tests = mutableStateMapOf<String, ConnectionState>()
    var testTrust by mutableStateOf<Pair<Server, ConnectionFailure.Trust>?>(null)
    var sorting by mutableIntStateOf(0)

    init {
        viewModelScope.launch {
            deck.options.values.catch { emit(Options(auto = false)) }.collect { options = it }
        }
        viewModelScope.launch {
            while (isActive) {
                delay(1000)
                if (expired()) lock()
            }
        }
    }

    fun updateOptions(value: Options) {
        options = value
        viewModelScope.launch {
            try {
                deck.options.update(value)
            } catch (_: Exception) {
                notice("无法保存偏好设置")
            }
        }
    }

    fun touch() {
        lastInput = SystemClock.elapsedRealtime()
    }

    private fun expired(): Boolean {
        if (catalog == null) return false
        val now = SystemClock.elapsedRealtime()
        return backgroundAt?.let { now - it >= options.lockSeconds * 1000L }
            ?: (now - lastInput >= 15 * 60 * 1000L)
    }

    fun background() {
        foreground.value = false
        backgroundAt = SystemClock.elapsedRealtime()
        if (expired()) lock()
    }

    fun resume() {
        if (expired()) lock()
        foreground.value = true
        backgroundAt = null
        touch()
    }

    fun unlock() {
        if (busy || session != null) return
        val token = generation
        busy = true
        lockMessage = ""
        viewModelScope.launch {
            try {
                mutex.withLock {
                    val prefs = deck.options.values.first()
                    val pair = withContext(Dispatchers.IO) { deck.vault.unlock() }
                    if (generation != token || !foreground.value) {
                        pair.first.close()
                        return@withLock
                    }
                    session = pair.first
                    options = prefs
                    catalog = pair.second
                    touch()
                    if (prefs.auto) pair.second.servers.firstOrNull { it.auto }?.let { connect(it) }
                }
            } catch (_: Exception) {
                lockMessage = "密钥未解锁。请用系统锁屏密码重试。更换锁屏方式或恢复备份后，原密钥可能已失效。"
            } finally {
                busy = false
            }
        }
    }

    fun lock() {
        closePanel()
        generation++
        fileNavigationBlock = null
        testTicket?.close()
        testTicket = null
        testing = null
        tests.clear()
        testTrust = null
        editor = null
        tabs.toList().forEach { it.close() }
        tabs.clear()
        monitors.values.forEach { it.cancel() }
        monitors.clear()
        metrics.clear()
        metricErrors.clear()
        tabId = ""
        deck.gate.invalidate()
        session?.close()
        session = null
        catalog = null
        page = Page.SERVERS
        lockMessage = ""
    }

    fun wipe() {
        if (busy) return
        lock()
        busy = true
        viewModelScope.launch {
            try {
                mutex.withLock {
                    withContext(Dispatchers.IO) { deck.vault.erase() }
                    deck.options.update(Options())
                }
                lockMessage = "本地密钥和配置已清除"
            } catch (_: Exception) {
                lockMessage = "清除未完成，请重试或清除应用数据"
            } finally {
                busy = false
            }
        }
    }

    override fun onCleared() {
        lock()
    }

    fun change(modify: (Catalog) -> Catalog, done: () -> Unit = {}) {
        val key = session ?: return
        val token = generation
        if (busy) return
        busy = true
        viewModelScope.launch {
            try {
                mutex.withLock {
                    if (token != generation) return@withLock
                    val next = modify(requireNotNull(catalog))
                    require(next.servers.all { s -> next.routes.any { it.id == s.routeId } })
                    require(next.servers.count { it.auto } <= 1)
                    require(next.encode().size <= 1500000)
                    withContext(Dispatchers.IO) { key.save(next) }
                    if (token == generation) {
                        catalog = next
                        done()
                    }
                }
            } catch (_: Exception) {
                notice("未保存。请检查关联配置、数据大小和设备空间")
            } finally {
                busy = false
            }
        }
    }

    private fun drop(ids: Set<String>) {
        if (panelServerId in ids) closePanel()
        tabs.filter { it.serverId in ids }.forEach { closeTab(it) }
        ids.forEach { tests.remove(it) }
        if (testing in ids) cancelTest()
        if (testTrust?.first?.id in ids) testTrust = null
    }

    fun saveServer(s: Server, after: () -> Unit = {}) {
        s.validate()
        if (panelServerId == s.id) closePanel()
        change({ old ->
            val others =
                old.servers
                    .filterNot { it.id == s.id }
                    .map { if (s.auto && it.auto) it.copy(auto = false) else it }
            old.copy(servers = others + s)
        }) {
            drop(setOf(s.id))
            editor = null
            after()
        }
    }

    fun deleteServer(s: Server) {
        if (panelServerId == s.id) closePanel()
        change({ it.copy(servers = it.servers - s) }) {
            drop(setOf(s.id))
            editor = null
        }
    }

    fun favorite(s: Server) =
        change({
            it.copy(
                servers =
                    it.servers.map { v -> if (s.id == v.id) v.copy(favorite = !v.favorite) else v }
            )
        })

    fun saveRoute(r: Route) {
        r.validate()
        if (catalog?.servers?.any { it.id == panelServerId && it.routeId == r.id } == true)
            closePanel()
        change({ c -> c.copy(routes = c.routes.filterNot { it.id == r.id } + r) }) {
            drop(catalog!!.servers.filter { it.routeId == r.id }.map { it.id }.toSet())
            editor = null
        }
    }

    fun deleteRoute(r: Route) {
        if (catalog!!.servers.any { it.routeId == r.id }) {
            notice("请先为关联的服务器指定其他代理")
            return
        }
        change({ it.copy(routes = it.routes - r) }) { editor = null }
    }

    fun connect(s: Server) {
        val current = catalog?.servers?.firstOrNull { it.id == s.id } ?: return
        if (tabs.size >= 8) {
            notice("最多保留 8 个终端，请先关闭一个")
            return
        }
        val route = catalog?.routes?.firstOrNull { it.id == current.routeId }
        val tab = Terminal(deck.gate, current, route)
        tabs.add(tab)
        tabId = tab.id
        page = Page.TERMINAL
        tab.start()
        track(tab)
    }

    fun openContainer(server: Server, link: Link, container: ContainerInfo) {
        if (!link.connected || catalog == null) {
            notice("SSH 已断开")
            return
        }
        if (tabs.size >= 8) {
            notice("请先关闭一个终端")
            return
        }
        val tab =
            Terminal(deck.gate, server, null, parent = link, caption = "容器 · " + container.name) {
                owner,
                w,
                h ->
                owner.containerShell(container.id, w, h)
            }
        tabs.add(tab)
        tabId = tab.id
        page = Page.TERMINAL
        tab.start()
    }

    fun reconnect(tab: Terminal) {
        if (tab.parent != null) {
            closeTab(tab)
            page = Page.MONITOR
            notice("请在 Docker 列表重新选择容器")
            return
        }
        val s = catalog?.servers?.firstOrNull { it.id == tab.serverId } ?: return
        closeTab(tab)
        connect(s)
    }

    fun closeTab(tab: Terminal) {
        if (tab.parent == null)
            tab.connection.value?.let { link ->
                tabs.filter { it.parent === link }.forEach { closeTab(it) }
            }
        tab.close()
        tabs.remove(tab)
        if (tabs.none { it.serverId == tab.serverId }) {
            monitors.remove(tab.serverId)?.cancel()
            metrics.remove(tab.serverId)
            metricErrors.remove(tab.serverId)
        }
        if (tabId == tab.id) tabId = tabs.lastOrNull()?.id.orEmpty()
    }

    fun cancelTest() {
        testTicket?.close()
        testTicket = null
        testing?.let { tests.remove(it) }
        testing = null
    }

    fun test(s: Server) {
        if (testing != null) {
            notice("已有连接测试在进行中")
            return
        }
        val route = catalog?.routes?.firstOrNull { it.id == s.routeId }
        val attempt =
            try {
                deck.gate.begin()
            } catch (_: Exception) {
                notice("当前网络不可用")
                return
            }
        testTicket = attempt
        testing = s.id
        tests[s.id] = ConnectionState(Phase.DIAL)
        viewModelScope.launch {
            try {
                val ms =
                    withContext(Dispatchers.IO) {
                        Ssh.connect(attempt, s, route) { state ->
                                if (state.phase == Phase.TUNNEL)
                                    viewModelScope.launch {
                                        if (testTicket === attempt) tests[s.id] = state
                                    }
                            }
                            .use { it.latency }
                    }
                if (attempt === testTicket)
                    tests[s.id] = ConnectionState(Phase.CLOSED, "SSH 测试成功，已断开", ms)
            } catch (e: ConnectionFailure) {
                if (attempt === testTicket) {
                    tests[s.id] =
                        ConnectionState(
                            if (e is ConnectionFailure.Proxy) Phase.PROXY_ERROR else Phase.BLOCKED,
                            e.message.orEmpty(),
                        )
                    if (e is ConnectionFailure.Trust) testTrust = s to e
                }
            } catch (_: Exception) {
                if (attempt === testTicket) tests[s.id] = ConnectionState(Phase.BLOCKED, "连接失败")
            } finally {
                attempt.close()
                if (attempt === testTicket) {
                    testing = null
                    testTicket = null
                }
            }
        }
    }

    fun trust(s: Server, observed: String, testOnly: Boolean) {
        val current = catalog?.servers?.singleOrNull { it.id == s.id } ?: return
        if (current.fingerprint.isNotEmpty() || current.host != s.host || current.port != s.port)
            return
        val pinned = current.copy(fingerprint = observed)
        saveServer(pinned) { if (testOnly) test(pinned) else connect(pinned) }
    }
}
