package app.tunnelight

import android.app.Application
import android.content.*
import android.net.Uri
import android.net.VpnService
import android.os.*
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.tunnelight.data.*
import app.tunnelight.ui.TunneLight
import app.tunnelight.vpn.BoxVpnService
import app.tunnelight.vpn.Stage
import app.tunnelight.vpn.Tunnel
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow

class MainActivity : ComponentActivity(), ServiceConnection {
    private val vm by viewModels<LightModel>()
    private var bound = false
    private val callback =
        Messenger(
            Handler(Looper.getMainLooper()) { m ->
                if (m.what == BoxVpnService.UPDATE) vm.tunnel = Tunnel.unpack(m.data)
                true
            }
        )
    private val consent =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (it.resultCode == RESULT_OK && VpnService.prepare(this) == null) vm.start()
            else vm.tell("未获 VPN 授权，节点已保留")
        }
    private val qr =
        registerForActivityResult(ScanContract()) { result ->
            result.contents?.let {
                vm.pendingInput = it
                vm.sheet = Sheet.Add
            }
        }
    private val backup =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) {
            vm.backup(it, true)
        }
    private val restore =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { vm.backup(it, false) }
    private val notifications =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            if (!it) vm.tell("可在系统设置开启连接通知")
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            TunneLight(
                vm,
                connect = {
                    val request = VpnService.prepare(this)
                    if (request == null) vm.start() else consent.launch(request)
                },
                scan = {
                    qr.launch(
                        ScanOptions()
                            .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                            .setOrientationLocked(false)
                            .setBeepEnabled(false)
                            .setPrompt("扫描节点或订阅二维码")
                    )
                },
                file = { export ->
                    if (export) backup.launch("TunneLight-backup.json")
                    else restore.launch(arrayOf("application/json", "text/plain"))
                },
                alerts = {
                    if (Build.VERSION.SDK_INT >= 33)
                        notifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                    else
                        startActivity(
                            Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, packageName)
                        )
                },
            )
        }
    }

    override fun onStart() {
        super.onStart()
        bound =
            bindService(
                Intent(this, BoxVpnService::class.java).setAction(BoxVpnService.WATCH),
                this,
                BIND_AUTO_CREATE,
            )
    }

    override fun onStop() {
        if (bound) unbindService(this)
        vm.endpoint = null
        bound = false
        super.onStop()
    }

    override fun onServiceConnected(name: ComponentName, service: IBinder) {
        vm.endpoint = Messenger(service)
        vm.send(BoxVpnService.REGISTER, callback)
    }

    override fun onServiceDisconnected(name: ComponentName) {
        vm.endpoint = null
        vm.tunnel = Tunnel(Stage.FAILED, error = "服务已退出，请重新连接")
    }
}

sealed interface Sheet {
    data object Add : Sheet

    data class Preview(val batch: Batch, val merged: Profile, val lostBindings: Int) : Sheet

    data object Nodes : Sheet

    data class Edit(val rule: Rule, val index: Int = -1) : Sheet

    data object Apps : Sheet

    data class Remove(val origin: String) : Sheet

    data class Backup(val export: Boolean) : Sheet

    data class Restore(val snapshot: Profile) : Sheet
}

data class Notice(val text: String, val undo: (() -> Unit)? = null)

class LightModel(app: Application) : AndroidViewModel(app) {
    private val storage = Storage(app)
    private val notices = Channel<Notice>(Channel.CONFLATED)
    val messages = notices.receiveAsFlow()
    var endpoint: Messenger? = null
    var profile by mutableStateOf(Profile())
        private set

    var tunnel by mutableStateOf(Tunnel())
    var loading by mutableStateOf(true)
    var loadError by mutableStateOf(false)
    var busy by mutableStateOf(false)
    var sheet by mutableStateOf<Sheet?>(null)
    var tab by mutableIntStateOf(0)
    var pendingInput by mutableStateOf("")
    var importError by mutableStateOf("")
    var backupPass = ""
    var tcp by mutableStateOf<Map<String, Int>>(emptyMap())
    var testing by mutableStateOf(false)
    private val importGeneration = AtomicInteger()
    private val context
        get() = getApplication<Application>()

    init {
        load()
    }

    fun load() =
        viewModelScope.launch {
            loading = true
            runCatching { withContext(Dispatchers.IO) { storage.load() } }
                .onSuccess {
                    profile = it
                    loadError = false
                }
                .onFailure { loadError = true }
            loading = false
        }

    fun tell(text: String, undo: (() -> Unit)? = null) {
        notices.trySend(Notice(text, undo))
    }

    fun send(code: Int, reply: Messenger? = null) {
        runCatching {
                checkNotNull(endpoint).send(Message.obtain(null, code).apply { replyTo = reply })
            }
            .onFailure { tell("服务尚未就绪，请稍后再试") }
    }

    private fun command(action: String) {
        runCatching { BoxVpnService.command(context, action) }.onFailure { tell("无法启动服务，请在前台重试") }
    }

    fun start() {
        if (!busy && !tunnel.stage.active && profile.nodes.isNotEmpty())
            command(BoxVpnService.START)
    }

    fun stop() = command(BoxVpnService.STOP)

    fun change(next: Profile, text: String = "配置已保存", reversible: Boolean = false) {
        if (busy || loading) return
        val before = profile
        val after = next.copy(revision = before.revision + 1)
        busy = true
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { storage.save(after) }
                profile = after
                loadError = false
                if (tunnel.stage.active) {
                    if (after.nodes.isEmpty()) stop() else command(BoxVpnService.APPLY)
                }
                tell(
                    text,
                    if (reversible)
                        ({ if (profile.revision == after.revision) change(before, "已撤销") })
                    else null,
                )
            } catch (_: Exception) {
                tell("写入失败，原配置已保留")
            } finally {
                busy = false
            }
        }
    }

    fun close() {
        importGeneration.incrementAndGet()
        pendingInput = ""
        importError = ""
        backupPass = ""
        sheet = null
    }

    fun preview(value: String, refresh: Boolean = false) {
        if (busy) return
        val generation = importGeneration.incrementAndGet()
        busy = true
        importError = ""
        viewModelScope.launch {
            try {
                val before = profile
                val preview =
                    withContext(Dispatchers.IO) {
                        val batch = Import.read(value)
                        val merged = before.merge(batch)
                        Sheet.Preview(batch, merged, before.countLostBindings(merged))
                    }
                if (generation != importGeneration.get()) return@launch
                pendingInput = ""
                sheet = preview
            } catch (_: Exception) {
                if (generation == importGeneration.get()) {
                    if (refresh) tell("订阅更新失败，保留现有节点")
                    else importError = "无法导入。检查链接格式、网络或订阅内容，网络订阅需使用 HTTPS。"
                }
            } finally {
                busy = false
            }
        }
    }

    fun backup(uri: Uri?, export: Boolean) {
        val password = backupPass
        close()
        if (uri == null) return
        busy = true
        viewModelScope.launch {
            try {
                val candidate =
                    withContext(Dispatchers.IO) {
                        if (export) {
                            val bytes = Crypto.export(profile, password).toByteArray()
                            checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use {
                                it.write(bytes)
                            }
                            null
                        } else {
                            val encoded =
                                checkNotNull(context.contentResolver.openInputStream(uri)).use {
                                    stream ->
                                    val source = okio.Buffer()
                                    val buffer = ByteArray(8192)
                                    while (true) {
                                        val n = stream.read(buffer)
                                        if (n < 0) break
                                        source.write(buffer, 0, n)
                                        require(source.size <= 16 * 1024 * 1024)
                                    }
                                    source.readUtf8()
                                }
                            Crypto.restore(encoded, password)
                        }
                    }
                if (candidate == null) tell("已导出加密备份") else sheet = Sheet.Restore(candidate)
            } catch (_: Exception) {
                tell(if (export) "备份写入失败" else "备份无效或密码不正确，原配置未变更")
            } finally {
                busy = false
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun test() {
        if (testing) return
        testing = true
        viewModelScope.launch {
            try {
                if (tunnel.stage == Stage.UP) {
                    send(BoxVpnService.TEST)
                    delay(6500)
                } else {
                    val nodes = profile.nodes
                    tcp = emptyMap()
                    val limited = Dispatchers.IO.limitedParallelism(8)
                    nodes
                        .map { node ->
                            async(limited) {
                                val start = SystemClock.elapsedRealtime()
                                val elapsed =
                                    runCatching {
                                            Socket().use {
                                                it.connect(
                                                    InetSocketAddress(node.host, node.port),
                                                    3000,
                                                )
                                            }
                                            (SystemClock.elapsedRealtime() - start)
                                                .toInt()
                                                .coerceAtLeast(1)
                                        }
                                        .getOrDefault(-1)
                                node.id to elapsed
                            }
                        }
                        .awaitAll()
                        .also { tcp = it.toMap() }
                }
            } finally {
                testing = false
            }
        }
    }
}
