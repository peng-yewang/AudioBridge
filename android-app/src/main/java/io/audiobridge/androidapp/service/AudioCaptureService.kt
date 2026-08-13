package io.audiobridge.androidapp.service

import android.Manifest
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import io.audiobridge.androidapp.AudioBridgeAndroidApplication
import io.audiobridge.androidapp.capture.AndroidPlaybackCaptureSource
import io.audiobridge.androidapp.capture.CaptureException
import io.audiobridge.androidapp.network.TcpSenderTransport
import io.audiobridge.androidapp.network.TransportConfig
import io.audiobridge.androidapp.session.SenderController
import io.audiobridge.androidapp.session.SenderDependencies
import io.audiobridge.androidapp.session.SenderFailureCategory
import io.audiobridge.androidapp.session.SenderStopReason
import io.audiobridge.androidapp.ui.SenderNotice
import io.audiobridge.androidapp.ui.SenderStatusStore
import io.audiobridge.androidapp.ui.TransportConfigInput
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class AudioCaptureService : Service() {
    private lateinit var statusStore: SenderStatusStore
    private lateinit var coordinator: ServiceSessionCoordinator

    @Volatile
    private var dispatcherOwner: SenderDispatcherOwner? = null

    @Volatile
    private var serviceScope: CoroutineScope? = null

    @Volatile
    private var mediaProjection: MediaProjection? = null

    @Volatile
    private var projectionCallback: MediaProjection.Callback? = null

    override fun onCreate() {
        super.onCreate()
        statusStore = (application as AudioBridgeAndroidApplication).senderStatusStore
        coordinator = ServiceSessionCoordinator(cleanupActions())

        ServiceNotification.createChannel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val projectionData = intent?.projectionData()
        val parsed = ServiceCommandParser.parse(
            action = intent?.action,
            host = intent?.getStringExtra(EXTRA_HOST),
            port = intent?.intExtraOrNull(EXTRA_PORT),
            resultCode = intent?.intExtraOrNull(EXTRA_RESULT_CODE),
            hasProjectionData = projectionData != null,
        )
        return ServiceCommandHandler(
            coordinator = coordinator,
            onEnterForeground = {
                startForeground(
                    ServiceNotification.NOTIFICATION_ID,
                    ServiceNotification.build(this),
                )
            },
            onStartAccepted = { command ->
                checkNotNull(projectionData) { "Validated START command has no projection data" }
                beginSession(command, projectionData)
            },
            onStartFailure = { failure ->
                statusStore.publishFailure(
                    category = if (failure is SecurityException) {
                        SenderFailureCategory.PERMISSION
                    } else {
                        SenderFailureCategory.UNEXPECTED_INTERNAL
                    },
                    message = failure.message ?: "Unable to enter media projection foreground mode",
                    cause = failure,
                )
            },
            onRejected = { statusStore.publishNotice(SenderNotice.SERVICE_COMMAND_REJECTED) },
        ).handle(parsed)
    }

    override fun onDestroy() {
        coordinator.requestStop(SenderStopReason.USER_REQUEST)
        if (!coordinator.startClaimed) coordinator.completeWithoutController()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun beginSession(command: ServiceCommand.Start, projectionData: Intent) {
        val owner = try {
            SenderDispatcherOwner.create()
        } catch (failure: Throwable) {
            statusStore.publishFailure(
                SenderFailureCategory.UNEXPECTED_INTERNAL,
                failure.message ?: "Unable to create sender execution lanes",
                failure,
            )
            coordinator.completeWithoutController()
            return
        }
        dispatcherOwner = owner
        val scope = CoroutineScope(SupervisorJob() + owner.controlDispatcher)
        serviceScope = scope
        scope.launch(owner.captureDispatcher) {
            setupSession(command, projectionData, owner, scope)
        }
    }

    private suspend fun setupSession(
        command: ServiceCommand.Start,
        projectionData: Intent,
        owner: SenderDispatcherOwner,
        scope: CoroutineScope,
    ) {
        if (coordinator.stopRequested) {
            coordinator.completeWithoutController()
            return
        }
        try {
            val projectionManager = getSystemService(MediaProjectionManager::class.java)
            val projection = projectionManager.getMediaProjection(command.resultCode, projectionData)
                ?: error("MediaProjection permission data was rejected")
            mediaProjection = projection

            val callback = object : MediaProjection.Callback() {
                override fun onStop() {
                    coordinator.requestStop(SenderStopReason.PROJECTION_REVOKED)
                }
            }
            projectionCallback = callback
            projection.registerCallback(callback, Handler(Looper.getMainLooper()))

            val controller = SenderController(
                SenderDependencies(
                    createTransport = { config -> TcpSenderTransport(config) },
                    createCapture = {
                        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
                            PackageManager.PERMISSION_GRANTED
                        ) {
                            throw CaptureException("Audio recording permission was revoked")
                        }
                        AndroidPlaybackCaptureSource.create(projection)
                    },
                    controlDispatcher = owner.controlDispatcher,
                    captureDispatcher = owner.captureDispatcher,
                    senderDispatcher = owner.senderDispatcher,
                    cleanupDispatcher = owner.cleanupDispatcher,
                ),
            )
            controller.start(TransportConfig(command.host, command.port))
            if (!coordinator.attachController(controller::requestStop)) {
                controller.requestStop(SenderStopReason.USER_REQUEST)
            }
            observeController(controller, scope)
        } catch (failure: Throwable) {
            val category = if (failure is SecurityException) {
                SenderFailureCategory.PERMISSION
            } else {
                SenderFailureCategory.UNEXPECTED_INTERNAL
            }
            statusStore.publishFailure(
                category = category,
                message = failure.message ?: "Unable to start playback capture",
                cause = failure,
            )
            coordinator.completeWithoutController()
        }
    }

    private fun observeController(controller: SenderController, scope: CoroutineScope) {
        val snapshots: Job = scope.launch {
            controller.snapshots.collect(statusStore::publish)
        }
        scope.launch {
            while (isActive) {
                val terminal = controller.awaitTermination(CONTROLLER_AWAIT_WINDOW_MILLIS)
                if (terminal != null) {
                    statusStore.publish(terminal)
                    snapshots.cancel()
                    coordinator.controllerTerminated()
                    return@launch
                }
            }
        }
    }

    private fun cleanupActions(): ServiceSessionCleanupActions =
        object : ServiceSessionCleanupActions {
            override fun stopProjection() {
                val projection = mediaProjection.also { mediaProjection = null } ?: return
                val callback = projectionCallback.also { projectionCallback = null }
                var failure: Throwable? = null
                if (callback != null) {
                    try {
                        projection.unregisterCallback(callback)
                    } catch (caught: Throwable) {
                        failure = caught
                    }
                }
                try {
                    projection.stop()
                } catch (caught: Throwable) {
                    if (failure == null) failure = caught else failure.addSuppressed(caught)
                }
                failure?.let { throw it }
            }

            override fun cancelServiceScope() {
                serviceScope.also { serviceScope = null }?.cancel()
            }

            override fun closeDispatchers() {
                dispatcherOwner.also { dispatcherOwner = null }?.close()
            }

            override fun stopForeground() {
                stopForeground(STOP_FOREGROUND_REMOVE)
            }

            override fun stopService() {
                stopSelf()
            }

            override fun reportCleanupFailure(failure: Throwable) {
                statusStore.publishFailure(
                    SenderFailureCategory.UNEXPECTED_INTERNAL,
                    failure.message ?: "Sender service cleanup failed",
                    failure,
                )
            }
        }

    private fun Intent.intExtraOrNull(name: String): Int? =
        if (hasExtra(name)) getIntExtra(name, 0) else null

    @Suppress("DEPRECATION")
    private fun Intent.projectionData(): Intent? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getParcelableExtra(EXTRA_PROJECTION_DATA, Intent::class.java)
        } else {
            getParcelableExtra(EXTRA_PROJECTION_DATA)
        }

    companion object {
        private const val EXTRA_HOST = "io.audiobridge.androidapp.extra.HOST"
        private const val EXTRA_PORT = "io.audiobridge.androidapp.extra.PORT"
        private const val EXTRA_RESULT_CODE = "io.audiobridge.androidapp.extra.RESULT_CODE"
        private const val EXTRA_PROJECTION_DATA = "io.audiobridge.androidapp.extra.PROJECTION_DATA"
        private const val CONTROLLER_AWAIT_WINDOW_MILLIS = 1_000L

        fun startIntent(
            context: Context,
            config: TransportConfigInput,
            resultCode: Int,
            projectionData: Intent,
        ): Intent =
            Intent(context, AudioCaptureService::class.java)
                .setAction(ServiceCommandParser.ACTION_START)
                .putExtra(EXTRA_HOST, config.host)
                .putExtra(EXTRA_PORT, config.port)
                .putExtra(EXTRA_RESULT_CODE, resultCode)
                .putExtra(EXTRA_PROJECTION_DATA, projectionData)

        fun stopIntent(context: Context): Intent =
            Intent(context, AudioCaptureService::class.java)
                .setAction(ServiceCommandParser.ACTION_STOP)
    }
}

private class SenderDispatcherOwner private constructor(
    val controlDispatcher: ExecutorCoroutineDispatcher,
    val captureDispatcher: ExecutorCoroutineDispatcher,
    val senderDispatcher: ExecutorCoroutineDispatcher,
    val cleanupDispatcher: ExecutorCoroutineDispatcher,
) {
    private val closed = AtomicBoolean()

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        var failure: Throwable? = null
        listOf(
            controlDispatcher,
            captureDispatcher,
            senderDispatcher,
            cleanupDispatcher,
        ).forEach { dispatcher ->
            try {
                dispatcher.close()
            } catch (caught: Throwable) {
                if (failure == null) failure = caught else failure.addSuppressed(caught)
            }
        }
        failure?.let { throw it }
    }

    companion object {
        fun create(): SenderDispatcherOwner {
            val created = mutableListOf<ExecutorCoroutineDispatcher>()
            return try {
                SenderDispatcherOwner(
                    controlDispatcher = lane("AudioBridge-Control").also(created::add),
                    captureDispatcher = lane("AudioBridge-CaptureSetup").also(created::add),
                    senderDispatcher = lane("AudioBridge-Sender").also(created::add),
                    cleanupDispatcher = lane("AudioBridge-Cleanup").also(created::add),
                )
            } catch (failure: Throwable) {
                created.forEach { dispatcher -> runCatching(dispatcher::close) }
                throw failure
            }
        }

        private fun lane(name: String): ExecutorCoroutineDispatcher =
            Executors.newSingleThreadExecutor { task ->
                Thread(task, name).apply { isDaemon = false }
            }.asCoroutineDispatcher()
    }
}
