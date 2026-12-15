package dev.serverloom.android

import android.content.Context
import androidx.work.*
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import mobilecore.Mobilecore
import org.json.JSONObject

// The work database contains opaque identifiers only. The worker reopens the
// encrypted inventory and validates every binding before authenticating. It
// has no shell, file mutation, passphrase, AI or collector installation path.
internal object Patrol {
    val revision = MutableStateFlow(0L)
    private val running = mutableMapOf<String, Job>()
    private val slots = Semaphore(3)

    private fun name(id: String) = "serverloom-patrol-$id"

    @Synchronized
    fun read(context: Context) = PatrolBook.read(Vault(context.applicationContext, "patrol").load())

    private fun persist(context: Context, book: PatrolBook) {
        Vault(context.applicationContext, "patrol").save(book.json())
        revision.value++
    }

    private fun inventory(context: Context) =
        Vault(context, "inventory").load()?.let(Inventory::read) ?: Inventory()

    private fun schedule(context: Context, plan: PatrolPlan, replace: Boolean) {
        val manager = WorkManager.getInstance(context)
        if (!plan.enabled) {
            manager.cancelUniqueWork(name(plan.id))
            return
        }
        val request =
            PeriodicWorkRequestBuilder<PatrolWorker>(plan.minutes.toLong(), TimeUnit.MINUTES)
                .setInputData(workDataOf("plan" to plan.id, "revision" to plan.revision))
                .setConstraints(
                    Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
                )
                .addTag("serverloom-mobile-patrol")
                .build()
        manager.enqueueUniquePeriodicWork(
            name(plan.id),
            if (replace) ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE
            else ExistingPeriodicWorkPolicy.KEEP,
            request,
        )
    }

    @Synchronized
    fun reconcile(context: Context) {
        read(context).plans.filter { it.enabled }.forEach { schedule(context, it, false) }
    }

    @Synchronized
    fun save(context: Context, draft: PatrolPlan, creating: Boolean) {
        val book = read(context)
        val prior = book.plans.find { it.id == draft.id }
        check(
            if (creating) prior == null && book.plans.size < 16
            else prior?.revision == draft.revision
        ) {
            "计划已变化或达到 16 个上限，请刷新"
        }
        check(
            draft.name.isNotBlank() &&
                draft.name.length <= 48 &&
                visibleText(draft.name, false) &&
                draft.minutes in patrolIntervals &&
                draft.limits.map { it.id } == defaults.map { it.id } &&
                draft.limits.all { it.validate() }
        ) {
            "请检查名称、频率和阈值"
        }
        if (draft.enabled || creating)
            check(draft.authorized(inventory(context)) != null) {
                "连接已变化或无法在后台解锁，请重新选择"
            }
        val retain = prior != null && prior.targets == draft.targets && prior.limits == draft.limits
        val next =
            draft.copy(
                revision = newId(),
                pausedForChange = false,
                last = if (retain) prior!!.last else 0,
                observations =
                    if (!retain) emptyMap()
                    else
                        prior!!.observations.mapValues { (_, h) ->
                            h.copy(rules = h.rules.mapValues { (_, r) -> r.copy(count = 0) })
                        },
            )
        running[next.id]?.cancel()
        val changed =
            if (prior == null) listOf(next) + book.plans
            else book.plans.map { if (it.id == next.id) next else it }
        persist(context, book.copy(plans = changed))
        schedule(context, next, true)
    }

    @Synchronized
    fun remove(context: Context, plan: PatrolPlan) {
        val book = read(context)
        check(book.plans.any { it.id == plan.id && it.revision == plan.revision }) { "计划已变化，请刷新" }
        running[plan.id]?.cancel()
        persist(context, book.copy(plans = book.plans.filterNot { it.id == plan.id }))
        WorkManager.getInstance(context).cancelUniqueWork(name(plan.id))
    }

    // Serialize inventory commits against worker enrollment and result commit.
    // Disable affected plans first. An interrupted save must never transfer
    // permission to a new endpoint, account, key or host fingerprint.
    @Synchronized
    fun writeInventory(context: Context, next: Inventory, save: () -> Unit) {
        if (Vault(context, "patrol").exists) {
            val book = read(context)
            val paused = book.plans.filter { it.enabled && it.authorized(next) == null }
            if (paused.isNotEmpty()) {
                paused.forEach { running[it.id]?.cancel() }
                val plans =
                    book.plans.map {
                        if (it in paused)
                            it.copy(enabled = false, revision = newId(), pausedForChange = true)
                        else it
                    }
                persist(context, book.copy(plans = plans))
                plans.filter { it.pausedForChange }.forEach { schedule(context, it, false) }
            }
        }
        save()
    }

    @Synchronized
    fun markRead(context: Context, key: String?) {
        val book = read(context)
        if (book.events.none { !it.read && (key == null || key == it.key) }) return
        persist(
            context,
            book.copy(
                events =
                    book.events.map {
                        if (key == null || it.key == key) it.copy(read = true) else it
                    }
            ),
        )
    }

    @Synchronized
    fun mute(context: Context, target: Binding, rule: String, hours: Int) {
        require(hours in listOf(0, 1, 6, 24) && (rule.isEmpty() || rule in rules))
        val book = read(context)
        val now = nowSeconds()
        val kept =
            book.mutes.filterNot { it.until <= now || (it.target == target && it.rule == rule) }
        val next = if (hours == 0) kept else kept + Mute(target, rule, now + hours * 3600L)
        persist(context, book.copy(mutes = next))
    }

    @Synchronized
    private fun start(context: Context, id: String, version: String, job: Job): List<Host>? {
        val plan =
            read(context).plans.singleOrNull { it.enabled && it.id == id && it.revision == version }
                ?: return null
        if (running[id]?.isActive == true) return null
        val hosts = plan.authorized(inventory(context))
        if (hosts == null) {
            writeInventory(context, inventory(context)) {}
            return null
        }
        running[id] = job
        return hosts
    }

    private suspend fun inspect(context: Context, host: Host): Status {
        return try {
            withTimeoutOrNull(15_000L) {
                val link = Mobilecore.newLink(host.target().toString())
                try {
                    link.io {
                        val key = Vault(context, "inventory").openIdentity(host)
                        try {
                            connect(key, "")
                        } finally {
                            key.fill(0)
                        }
                    }
                    Status.read(JSONObject(link.io { status() }))
                } finally {
                    link.close()
                }
            } ?: Status("timeout", "")
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Status("failed", "")
        }
    }

    @Synchronized
    private fun finish(
        context: Context,
        id: String,
        version: String,
        job: Job,
        rows: Map<String, Status>,
    ) {
        if (running[id] !== job || !job.isActive) return
        val book = read(context)
        val plan =
            book.plans.singleOrNull { it.enabled && it.id == id && it.revision == version }
                ?: return
        if (plan.authorized(inventory(context)) == null) return
        val now = nowSeconds()
        val update = plan.observe(rows, now)
        val mutes = book.mutes.filter { it.until > now }
        val next =
            book.copy(
                plans = book.plans.map { if (it.id == id) update.plan else it },
                events = (update.events + book.events).take(200),
                mutes = mutes,
            )
        persist(context, next)
        val notify = update.events.filter { event -> mutes.none { it.matches(event, now) } }
        if (notify.isNotEmpty()) runCatching { Inbox.notify(context, notify, local = true) }
    }

    suspend fun run(context: Context, id: String, version: String): Boolean =
        withContext(Dispatchers.IO) {
            val job = coroutineContext.job
            val hosts = start(context, id, version, job) ?: return@withContext false
            try {
                val results = coroutineScope {
                    hosts
                        .map { h ->
                            async {
                                slots.withPermit {
                                    ensureActive()
                                    h.id to inspect(context, h)
                                }
                            }
                        }
                        .awaitAll()
                        .toMap()
                }
                ensureActive()
                finish(context, id, version, job, results)
                true
            } finally {
                synchronized(this@Patrol) { if (running[id] === job) running.remove(id) }
            }
        }
}

class PatrolWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        if (applicationContext.needsUniversalPackage()) return Result.success()
        val id = inputData.getString("plan") ?: return Result.failure()
        val version = inputData.getString("revision") ?: return Result.failure()
        return try {
            Patrol.run(applicationContext, id, version)
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Result.retry()
        }
    }
}
