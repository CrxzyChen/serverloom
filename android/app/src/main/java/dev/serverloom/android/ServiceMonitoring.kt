package dev.serverloom.android

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import androidx.core.app.NotificationCompat
import androidx.work.*
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import mobilecore.Mobilecore

internal const val SERVICE_WORK = "nodetern-service-monitor"
internal const val OPEN_SERVICES = "dev.serverloom.OPEN_SERVICES"

internal fun serviceNetwork(ctx: Context): Boolean? =
    runCatching { ctx.getSystemService(ConnectivityManager::class.java).activeNetwork != null }.getOrNull()

// One encrypted book and one writer for both interactive updates and scheduled
// observations. WorkManager never receives host names, IDs or key material.
internal object ServiceMonitoring {
    private val running = mutableMapOf<Binding, Job>()
    private val slots = Semaphore(3)
    val revision = MutableStateFlow(0L)

    private fun vault(ctx: Context) = Vault(ctx.applicationContext, SERVICE_VAULT)
    private fun inventory(ctx: Context) =
        Vault(ctx.applicationContext, "inventory").load()?.let(Inventory::read) ?: Inventory()

    @Synchronized
    fun read(ctx: Context) = ServiceBook.read(vault(ctx).load())

    private fun persist(ctx: Context, book: ServiceBook) {
        vault(ctx).save(book.json())
        revision.value++
    }

    private fun schedule(ctx: Context, active: Boolean) {
        val manager = WorkManager.getInstance(ctx)
        if (!active) {
            manager.cancelUniqueWork(SERVICE_WORK)
            return
        }
        // A local offline observation is useful even when no SSH call can
        // run. Keep one periodic job and preserve its existing enqueue time.
        val request = PeriodicWorkRequestBuilder<ServiceWatchWorker>(SERVICE_PERIOD, TimeUnit.MINUTES)
            .addTag(SERVICE_WORK)
            .build()
        manager.enqueueUniquePeriodicWork(SERVICE_WORK, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    private fun ServiceBook.scope(target: Binding) = activeWatches.filter { it.target == target }
        .associate { it.uid to it.watch!!.revision }

    private fun replace(ctx: Context, old: ServiceBook, next: ServiceBook, reconcile: Boolean = false) {
        if (old != next) {
            for ((target, job) in running.toMap()) if (old.scope(target) != next.scope(target)) job.cancel()
            persist(ctx, next)
        }
        if (reconcile || old.activeWatches.isEmpty() != next.activeWatches.isEmpty())
            schedule(ctx, next.activeWatches.isNotEmpty())
    }

    @Synchronized
    fun reconcile(ctx: Context) {
        if (!vault(ctx).exists) return
        val old = read(ctx)
        val next = old.current(inventory(ctx).hosts)
        replace(ctx, old, next, next.activeWatches.isNotEmpty())
    }

    // The same lock guards enrollment and result commits. Never discard
    // saved follows if a proposed inventory update cannot be written.
    @Synchronized
    fun writeInventory(ctx: Context, next: Inventory, save: () -> Unit) {
        running.toMap().forEach { (target, job) ->
            if (target.find(next.hosts)?.unattended != true) job.cancel()
        }
        save()
        if (!vault(ctx).exists) return
        // Storage failure here cannot roll back the inventory. Every future
        // read still checks the new binding and reconcile retries pruning.
        runCatching {
            val old = read(ctx)
            replace(ctx, old, old.current(next.hosts))
        }
    }

    @Synchronized
    fun saveForeground(ctx: Context, next: ServiceBook): ServiceBook {
        val old = read(ctx)
        // A worker can finish while the UI is querying. Keep its latest
        // incident, receipt and settings even if the UI held an earlier copy.
        val merged = next.current(inventory(ctx).hosts).mergeWatches(old)
        replace(ctx, old, merged)
        return merged
    }

    @Synchronized
    fun configure(ctx: Context, row: ServiceFollow, mode: MonitorMode): ServiceBook {
        val old = read(ctx)
        val entry = old.rows.singleOrNull {
            it.uid == row.uid && it.target == row.target && it.kind == row.kind && it.id == row.id
        }
        require(entry != null && entry.watch?.revision == row.watch?.revision) { "关注项已变化，请重新核对" }
        val host = entry.target.find(inventory(ctx).hosts)
        require(host != null && (mode == MonitorMode.Pause || host.unattended)) {
            "后台检查需要已配置且无需交互解锁的连接"
        }
        val watch = (entry.watch ?: ServiceWatch()).configure(mode, nowSeconds())
        val next = ServiceBook(old.rows.map { if (it.uid == row.uid) it.copy(watch = watch) else it })
        replace(ctx, old, next, true)
        return next
    }

    @Synchronized
    fun manage(ctx: Context, selected: List<ServiceFollow>, action: WatchAction, minutes: Int, stage: String): ServiceBook {
        val old = read(ctx)
        val hosts = inventory(ctx).hosts
        for (row in selected) {
            val host = requireNotNull(row.target.find(hosts))
            if (action == WatchAction.Enable || action == WatchAction.Record) require(host.unattended)
        }
        val next = old.manage(selected, action, nowSeconds(), minutes, stage)
        replace(ctx, old, next, action == WatchAction.Enable || action == WatchAction.Record)
        return next
    }

    @Synchronized
    private fun start(ctx: Context, target: Binding, scope: Map<String, String>, job: Job): Host? {
        job.ensureActive()
        if (scope.isEmpty() || running[target]?.isActive == true || read(ctx).scope(target) != scope) return null
        val host = target.find(inventory(ctx).hosts)?.takeIf { it.unattended } ?: return null
        running[target] = job
        return host
    }

    private suspend fun inspect(ctx: Context, host: Host, kinds: Set<ServiceKind>): ServiceReading? {
        if (serviceNetwork(ctx) == false)
            return ServiceReading(nowSeconds(), kinds.associateWith { ServiceSource("offline") })
        return try {
            withTimeoutOrNull(24_000L) {
                val link = Mobilecore.newLink(host.target().toString())
                try {
                    link.io {
                        val key = Vault(ctx, "inventory").openIdentity(host)
                        try { connect(key, "") } finally { key.fill(0) }
                    }
                    ServiceReading.read(link.io {
                        watchedServices(ServiceKind.Docker in kinds, ServiceKind.Systemd in kinds)
                    })
                } finally {
                    link.close()
                }
            } ?: ServiceReading(nowSeconds(), kinds.associateWith { ServiceSource("timeout") })
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    @Synchronized
    private fun finish(ctx: Context, target: Binding, scope: Map<String, String>, job: Job, reading: ServiceReading?) {
        if (running[target] !== job || !job.isActive) return
        val book = read(ctx)
        if (book.scope(target) != scope || target.find(inventory(ctx).hosts)?.unattended != true) return
        val batch = newId()
        val now = nowSeconds()
        val fresh = reading?.takeUnless { it.stale(now) }
        val rows = book.rows.map { row ->
            if (row.target != target || row.uid !in scope) row
            else row.copy(watch = row.watch!!.advance(row, fresh?.sources?.get(row.kind), now, batch))
        }
        job.ensureActive()
        val next = ServiceBook(rows)
        persist(ctx, next)
        val pending = rows.mapNotNull { it.watch?.events?.firstOrNull()?.takeIf { e -> e.batch == batch } }
        val gaps = rows.count { it.watch?.health?.gap?.batch == batch }
        if (pending.isEmpty() && gaps == 0 || !job.isActive) return
        // A failed or uncertain notification handoff is never replayed.
        val receipt = runCatching { notify(ctx, target, batch, pending, gaps) }.getOrDefault("failed")
        persist(ctx, ServiceBook(rows.map { row ->
            val w = row.watch
            if (w == null || !w.matchesBatch(batch)) row
            else row.copy(watch = w.copy(
                events = w.events.map { if (it.batch == batch) it.copy(delivery = receipt) else it },
                health = w.health?.let { h ->
                    if (h.gap?.batch == batch) h.copy(gap = h.gap.copy(delivery = receipt)) else h
                },
            ))
        }))
    }

    private fun notify(ctx: Context, target: Binding, batch: String, events: List<ServiceAlarm>, gaps: Int): String {
        if (!notificationsAllowed(ctx)) return "blocked"
        val intent = Intent(ctx, MainActivity::class.java)
            .setAction(OPEN_SERVICES).setIdentifier(batch).putExtra("batch", batch)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val action = PendingIntent.getActivity(ctx, 4, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val recovered = events.count { it.recovery }
        val summary = listOfNotNull(
            if (events.isNotEmpty()) "${events.size - recovered} 项异常 · $recovered 项恢复" else null,
            if (gaps > 0) "$gaps 项检查中断" else null,
        ).joinToString(" · ")
        val notice = NotificationCompat.Builder(ctx, ALERT_CHANNEL)
            .setSmallIcon(R.drawable.ic_event)
            .setContentTitle("NodeTern · 服务监控")
            .setContentText("$summary，解锁后查看关注服务")
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentIntent(action)
            .setAutoCancel(true)
            .build()
        // Distinct hosts must not overwrite each other's notifications.
        val tag = MessageDigest.getInstance("SHA-256")
            .digest((target.id + "\u0000" + target.revision).toByteArray()).b64()
        ctx.getSystemService(NotificationManager::class.java).notify(tag, 1051, notice)
        return "posted"
    }

    suspend fun run(ctx: Context): Boolean = withContext(Dispatchers.IO) {
        val book = read(ctx)
        val failed = AtomicBoolean(false)
        // Visit the least recently checked hosts first, even after the OS
        // interrupted a long batch. Each host consumes at most one connection.
        val targets = book.activeWatches.groupBy { it.target }.entries.sortedBy { (_, rows) ->
            rows.minOf { it.watch!!.checkedAt }
        }
        supervisorScope {
            targets.map { (target, rows) ->
                launch {
                    try {
                        slots.withPermit {
                            val job = coroutineContext.job
                            val scope = book.scope(target)
                            val host = start(ctx, target, scope, job) ?: return@withPermit
                            try {
                                val reading = inspect(ctx, host, rows.map { it.kind }.toSet())
                                ensureActive()
                                finish(ctx, target, scope, job, reading)
                            } finally {
                                synchronized(this@ServiceMonitoring) {
                                    if (running[target] === job) running.remove(target)
                                }
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        failed.set(true)
                    }
                }
            }.joinAll()
        }
        !failed.get()
    }
}

class ServiceWatchWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        if (applicationContext.needsUniversalPackage()) return Result.success()
        return try {
            if (ServiceMonitoring.run(applicationContext)) Result.success() else Result.retry()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Result.retry()
        }
    }
}
