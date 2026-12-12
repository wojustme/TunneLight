package app.tunnelight.vpn

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.*
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.app.NotificationCompat
import app.tunnelight.MainActivity
import app.tunnelight.R
import app.tunnelight.data.AUTO
import app.tunnelight.data.Compiler
import app.tunnelight.data.Profile
import app.tunnelight.data.Storage
import io.nekohasekai.libbox.*
import java.io.File
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.*

class BoxVpnService : VpnService(), CommandServerHandler {
    companion object {
        const val WATCH = "app.tunnelight.WATCH"
        const val START = "app.tunnelight.START"
        const val APPLY = "app.tunnelight.APPLY"
        const val STOP = "app.tunnelight.STOP"
        const val REGISTER = 1
        const val CLEAR = 2
        const val TEST = 3
        const val UPDATE = 4
        private const val CHANNEL = "tunnel"
        private const val NOTIFY = 4
        @Volatile internal var stage = Stage.IDLE
        private var initialized = false

        fun command(context: Context, action: String) {
            val intent = Intent(context, BoxVpnService::class.java).setAction(action)
            if (action == START) context.startForegroundService(intent)
            else context.startService(intent)
        }
    }

    private val queue = ScheduledThreadPoolExecutor(1).apply {
        removeOnCancelPolicy = true
        executeExistingDelayedTasksAfterShutdownPolicy = false
    }
    private var idleTrim: ScheduledFuture<*>? = null
    private var pendingStats: ScheduledFuture<*>? = null
    private var lastSent: Tunnel? = null
    private val epoch = AtomicLong()
    private val platform by lazy {
        AndroidPlatform(this) { available -> submit { networkChanged(available) } }
    }
    private val folder by lazy { File(noBackupFilesDir, "box").apply { mkdirs() } }
    private val storage by lazy { Storage(this) }
    private var server: CommandServer? = null
    private var client: Monitor? = null
    private var observer: Messenger? = null
    private var state = Tunnel()
    private var accepted: Profile? = null
    private var clearedAt = 0L
    private var networkEpoch = 0L
    private var stream = 0L
    @Volatile private var currentStart = 0
    private val notifications
        get() = getSystemService(NotificationManager::class.java)

    private fun submit(work: () -> Unit) {
        if (!queue.isShutdown) runCatching { queue.execute(work) }
    }

    private val control by lazy {
        Messenger(
            Handler(Looper.getMainLooper()) { message ->
                val endpoint = message.replyTo
                when (message.what) {
                    REGISTER ->
                        submit {
                            idleTrim?.cancel(false)
                            lastSent = null
                            observer = endpoint
                            publish()
                            subscribe()
                        }
                    CLEAR ->
                        submit {
                            clearedAt = System.currentTimeMillis()
                            state = state.copy(history = emptyList())
                            publish()
                        }
                    TEST ->
                        submit {
                            runCatching { checkNotNull(client).probe() }
                                .onFailure {
                                    state = state.copy(error = "测速未启动，请在连接后重试")
                                    publish()
                                }
                        }
                }
                true
            }
        )
    }

    override fun onBind(intent: Intent): IBinder? =
        if (intent.action == WATCH) control.binder else super.onBind(intent)

    override fun onUnbind(intent: Intent): Boolean {
        if (intent.action != WATCH) return super.onUnbind(intent)
        submit { detach() }
        // Keep the cached Messenger eligible for onRebind and a subsequent
        // onUnbind while the system's separate VPN binding keeps us alive.
        return true
    }

    private fun detach() {
        observer = null
        lastSent = null
        unsubscribe()
        scheduleIdleTrim()
    }

    // Avoid paging out hot code during a transfer. Check only a few times after
    // UI detach or a tile start, without a permanent background subscription.
    private fun scheduleIdleTrim(attempts: Int = 4) {
        idleTrim?.cancel(false)
        if (observer != null || accepted == null || queue.isShutdown) return
        val box = server ?: return
        val before = box.transferredBytes()
        if (before < 0) return
        idleTrim = queue.schedule({
            if (observer == null && state.stage == Stage.UP && server === box) {
                if (box.transferredBytes() == before) Libbox.trimIdleMemory()
                else if (attempts > 1) scheduleIdleTrim(attempts - 1)
            }
        }, 8, TimeUnit.SECONDS)
    }

    override fun onCreate() {
        super.onCreate()
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, "VPN 连接", NotificationManager.IMPORTANCE_LOW)
        )
    }

    private fun notification(status: Stage): android.app.Notification {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), flags)
        val stop = PendingIntent.getService(this, 1, Intent(this, javaClass).setAction(STOP), flags)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_tunnel)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentTitle("TunneLight")
            .setContentText(status.label)
            .setContentIntent(open)
            .addAction(0, "断开", stop)
            .build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        currentStart = startId
        when (intent?.action) {
            START -> {
                startForeground(NOTIFY, notification(Stage.STARTING))
                val token = epoch.incrementAndGet()
                submit { applyProfile(token) }
            }
            APPLY -> {
                val token = epoch.get()
                submit { if (accepted != null) applyProfile(token) else stopSelf(startId) }
            }
            else -> {
                epoch.incrementAndGet()
                submit { finishTunnel(startId) }
            }
        }
        return START_NOT_STICKY
    }

    private fun initialize() {
        if (initialized) return
        Libbox.setup(
            SetupOptions().apply {
                basePath = folder.path
                workingPath = folder.path
                tempPath = cacheDir.path
                fixAndroidStack = true
                logMaxLines = 80
                crashReportSource = "android"
            }
        )
        for (name in Compiler.assets) {
            val file = File(folder, "$name.srs")
            val temp = File(folder, "$name.tmp")
            assets.open(file.name).use { input -> temp.outputStream().use { input.copyTo(it) } }
            check(temp.length() > 0 && temp.renameTo(file))
        }
        initialized = true
    }

    private fun applyProfile(token: Long) {
        if (epoch.get() != token) return
        val previous = accepted
        change(if (previous == null) Stage.STARTING else Stage.CHANGING)
        var modified = false
        var problem = "无法读取配置，请重新导入节点"
        try {
            check(prepare(this) == null)
            val profile = storage.load()
            check(profile.nodes.isNotEmpty())
            if (previous == null) {
                problem = "未检测到可用网络，请联网后重试"
                check(platform.hasUnderlyingNetwork())
            }
            problem = "内核初始化失败，请检查安装包"
            initialize()
            problem = "配置校验失败，请检查节点参数或规则"
            val selectorOnly =
                previous != null &&
                    client != null &&
                    previous.selected != AUTO &&
                    profile.selected != AUTO &&
                    previous.copy(selected = profile.selected, revision = profile.revision) ==
                        profile
            if (selectorOnly) {
                client!!.select(profile.selected)
                platform.profile = profile
            } else {
                val config = Compiler.build(profile, folder)
                Libbox.checkConfig(config)
                if (epoch.get() != token) return
                problem = "无法建立隧道，请检查 VPN 授权、应用名单和节点配置"
                modified = true
                startCore(profile, config)
            }
            if (token != epoch.get()) return
            accepted = profile
            state =
                state.copy(
                    since = state.since.takeIf { it > 0 } ?: SystemClock.elapsedRealtime(),
                    revision = profile.revision,
                    error = "",
                    lastProbe = if (previous?.selected == profile.selected) state.lastProbe else 0,
                )
            change(Stage.UP)
            if (platform.hasUnderlyingNetwork()) subscribe() else networkChanged(false)
            scheduleIdleTrim()
        } catch (e: Exception) {
            if (epoch.get() != token) return
            android.util.Log.w(
                "TunneLight",
                "VPN state transition failed: " + e.javaClass.simpleName,
            )
            if (
                previous != null &&
                    (!modified ||
                        runCatching { startCore(previous, Compiler.build(previous, folder)) }
                            .isSuccess)
            ) {
                accepted = previous
                change(Stage.UP, "新配置未生效，仍使用上次配置。请修改后重试。")
                subscribe()
            } else finishTunnel(currentStart, problem)
        }
    }

    private fun startCore(profile: Profile, json: String) {
        unsubscribe()
        platform.profile = profile
        val box =
            server
                ?: Libbox.newCommandServer(this, platform).also {
                    server = it
                    it.start()
                }
        try {
            val old = platform.descriptor
            box.startOrReloadService(json, OverrideOptions())
            check(platform.descriptor != null && platform.descriptor !== old)
            // A previous selector choice in the core cache can override a newly imported profile.
            val control = Libbox.newStandaloneCommandClient()
            try {
                control.selectOutbound(app.tunnelight.data.PROXY, profile.selected)
            } finally {
                runCatching { control.disconnect() }
            }
        } finally {
            // libbox creates a diagnostic copy even when crash reports are disabled.
            File(folder, "configuration.json").delete()
        }
    }

    private fun subscribe() {
        if (client != null || state.stage != Stage.UP || observer == null) return
        val generation = ++stream
        val monitor =
            Monitor({ platform.profile }) { mutate ->
                submit {
                    if (generation == stream && state.stage == Stage.UP) {
                        val previous = state
                        state = mutate(state)
                        if (clearedAt > 0 && state.history !== previous.history)
                            state =
                                state.copy(history = state.history.filter { it.time > clearedAt })
                        if (state != previous && pendingStats == null && !queue.isShutdown) {
                            // Merge bursty connection and latency callbacks. Commands and
                            // state changes still publish immediately.
                            pendingStats = queue.schedule({ publish() }, 120, TimeUnit.MILLISECONDS)
                        }
                    }
                }
            }
        try {
            monitor.start()
            client = monitor
        } catch (_: Exception) {
            runCatching { monitor.stop() }
            state = state.copy(error = "隧道已建立，暂时无法读取统计")
            publish()
        }
    }

    private fun unsubscribe() {
        stream++
        pendingStats?.cancel(false)
        pendingStats = null
        runCatching { client?.stop() }
        client = null
    }

    private fun publish() {
        pendingStats?.cancel(false)
        pendingStats = null
        val target = observer ?: return
        try {
            target.send(Message.obtain(null, UPDATE).apply { data = state.bundle(lastSent) })
            lastSent = state
        } catch (_: RemoteException) {
            detach()
        }
    }

    private fun change(next: Stage, error: String = "") {
        stage = next
        state = state.copy(stage = next, error = error)
        if (next.active) notifications.notify(NOTIFY, notification(next))
        TileService.requestListeningState(this, ComponentName(this, QuickTile::class.java))
        publish()
    }

    private fun networkChanged(available: Boolean) {
        if (accepted == null) return
        val id = ++networkEpoch
        if (available && state.stage == Stage.RECOVERING) {
            runCatching { server?.resetNetwork() }
            change(Stage.UP)
            subscribe()
            scheduleIdleTrim()
        } else if (!available && state.stage == Stage.UP) {
            state = state.copy(up = 0, down = 0)
            change(Stage.RECOVERING)
            queue.schedule(
                {
                    if (networkEpoch == id && stage == Stage.RECOVERING)
                        finishTunnel(currentStart, "未检测到可用网络，请联网后重试")
                },
                20,
                TimeUnit.SECONDS,
            )
        }
    }

    private fun release() {
        idleTrim?.cancel(false)
        idleTrim = null
        networkEpoch++
        unsubscribe()
        runCatching { server?.closeService() }
        runCatching { server?.close() }
        server = null
        platform.release()
        accepted = null
    }

    private fun finishTunnel(id: Int, error: String = "") {
        if (state.stage.active) change(Stage.STOPPING)
        release()
        state = Tunnel()
        change(if (error.isBlank()) Stage.IDLE else Stage.FAILED, error)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(id)
    }

    override fun onRevoke() {
        epoch.incrementAndGet()
        submit { finishTunnel(currentStart, "VPN 授权已撤销，可重新连接") }
    }

    override fun onDestroy() {
        epoch.incrementAndGet()
        submit {
            release()
            stage = Stage.IDLE
        }
        queue.shutdown()
        super.onDestroy()
    }

    override fun serviceStop() {
        epoch.incrementAndGet()
        submit { finishTunnel(currentStart) }
    }

    override fun serviceReload() {
        val token = epoch.get()
        submit { applyProfile(token) }
    }

    override fun getSystemProxyStatus() = SystemProxyStatus()

    override fun setSystemProxyEnabled(enabled: Boolean) = Unit

    override fun writeDebugMessage(message: String?) = Unit

    override fun triggerNativeCrash() = Unit

    override fun connectSSHAgent(): Int = throw UnsupportedOperationException()
}

class QuickTile : TileService() {
    private val scope = MainScope()
    private var loading: Job? = null

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onStartListening() {
        val stateNow = BoxVpnService.stage
        qsTile?.apply {
            state = if (stateNow.active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            subtitle = stateNow.label
            updateTile()
        }
    }

    override fun onClick() {
        if (loading?.isActive == true) return
        if (BoxVpnService.stage.active) {
            BoxVpnService.command(this, BoxVpnService.STOP)
            return
        }
        loading =
            scope.launch {
                val ready =
                    VpnService.prepare(this@QuickTile) == null &&
                        withContext(Dispatchers.IO) {
                            runCatching { Storage(this@QuickTile).load().nodes.isNotEmpty() }
                                .getOrDefault(false)
                        }
                if (
                    !ready ||
                        runCatching { BoxVpnService.command(this@QuickTile, BoxVpnService.START) }
                            .isFailure
                )
                    openMain()
            }
    }

    @android.annotation.SuppressLint("StartActivityAndCollapseDeprecated")
    @Suppress("DEPRECATION")
    private fun openMain() {
        val intent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34)
            startActivityAndCollapse(
                PendingIntent.getActivity(
                    this,
                    3,
                    intent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
            )
        else startActivityAndCollapse(intent)
    }
}
