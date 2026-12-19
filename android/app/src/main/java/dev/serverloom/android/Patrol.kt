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
        Vault(context.applicationContext, "patrol").save(book.pruneHandling().json())
        revision.value++
    }

    private fun inventory(context: Context) =
        Vault(context, "inventory").load()?.let(Inventory::read) ?: Inventory()

    @Synchronized
    fun transferTarget(context: Context, binding: Binding): Host =
        binding.find(inventory(context).hosts)?.takeIf { it.unattended }
            ?: error("连接已变化或需要交互解锁，批量传输已停止")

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
        val book = read(context)
        val plans = book.plans.map {
            if (it.enabled && it.timing.since == 0L)
                it.copy(timing = it.timing.copy(since = nowSeconds()))
            else it
        }
        if (plans != book.plans) persist(context, book.copy(plans = plans))
        plans.filter { it.enabled }.forEach { schedule(context, it, false) }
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
                timing =
                    if (retain && prior!!.enabled == draft.enabled && prior.minutes == draft.minutes)
                        prior.timing
                    else PatrolTiming(since = if (draft.enabled) nowSeconds() else 0),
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
        Transfers.invalidate(next)
        if (Vault(context, "patrol").exists) {
            val book = read(context)
            val paused = book.plans.filter { it.enabled && it.authorized(next) == null }
            val favorites = book.favorites.intersect(next.hosts.mapTo(mutableSetOf()) { it.binding() })
            if (paused.isNotEmpty() || favorites != book.favorites) {
                paused.forEach { running[it.id]?.cancel() }
                val plans =
                    book.plans.map {
                        if (it in paused)
                            it.copy(enabled = false, revision = newId(), pausedForChange = true)
                        else it
                    }
                persist(context, book.copy(plans = plans, favorites = favorites))
                plans.filter { it.pausedForChange }.forEach { schedule(context, it, false) }
            }
        }
        ServiceMonitoring.writeInventory(context, next, save)
    }

    @Synchronized
    fun favorite(context: Context, target: Binding, selected: Boolean) {
        val book = read(context)
        val hosts = inventory(context).hosts.mapTo(mutableSetOf()) { it.binding() }
        check(target in hosts) { "连接已变化，请刷新" }
        val valid = book.favorites.intersect(hosts)
        persist(context, book.copy(favorites = if (selected) valid + target else valid - target))
    }

    @Synchronized
    fun activity(context: Context, target: Binding, kind: String, at: Long) {
        require(kind in activityLabels)
        val book = read(context)
        if (target.find(inventory(context).hosts) == null ||
            book.activeCases().none { it.ref.target == target && at >= it.ref.since }) return
        persist(context, book.copy(activity = (book.activity + HostActivity(target, at, kind)).takeLast(80)))
    }

    private fun resolve(context: Context, book: PatrolBook, request: CaseRequest): OpenCase {
        val item = book.activeCases().singleOrNull {
            it.ref == request.ref && it.plan.revision == request.revision
        }
        val head = book.actions.lastOrNull { it.ref == request.ref }?.id
        check(item != null && head == request.head && item.ref.target.find(inventory(context).hosts) != null) {
            "告警、处理记录或连接已变化，请重新打开"
        }
        return item
    }

    @Synchronized
    fun validateReview(context: Context, request: CaseRequest) {
        resolve(context, read(context), request)
    }

    @Synchronized
    fun handle(
        context: Context, request: CaseRequest, job: Job, stage: String = "", note: String = "",
        row: Status? = null,
    ): Handling {
        job.ensureActive()
        val book = read(context)
        val item = resolve(context, book, request)
        val history = book.actions.filter { it.ref == request.ref }
        val seen = history.lastOrNull()?.seen ?: 0L
        val record = if (row == null) {
            require(stage in handlingStages && note.length <= 360 && visibleText(note, true)) {
                "请选择处理状态，备注最多 360 字"
            }
            require(note.isNotBlank() || stage != history.lastStage()) { "请更改状态或添加备注" }
            val at = nowSeconds()
            Handling(request.ref, at = at, stage = stage, note = note.trim(), seen = maxOf(seen, at))
        } else {
            val last = item.plan.observations[request.ref.target.id]?.goodSample ?: 0L
            item.assess(row, nowSeconds(), maxOf(seen, last))
        }
        job.ensureActive()
        persist(context, book.appendHandling(record))
        return record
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
        automatic: Boolean,
    ) {
        if (running[id] !== job || !job.isActive) return
        val book = read(context)
        val plan =
            book.plans.singleOrNull { it.enabled && it.id == id && it.revision == version }
                ?: return
        if (plan.authorized(inventory(context)) == null) return
        val now = nowSeconds()
        val update = plan.observe(rows, now, automatic)
        val mutes = book.mutes.filter { it.until > now }
        val batch = newId()
        val added = update.events.map { event ->
            val muted = mutes.any { it.matches(event, now) }
            event.copy(
                origin = if (automatic) "scheduled" else "manual",
                delivery = if (muted) "muted" else "pending",
                batch = if (muted) "" else batch,
            )
        }
        val next =
            book.copy(
                plans = book.plans.map { if (it.id == id) update.plan else it },
                events = (added + book.events).take(200),
                mutes = mutes,
            )
        persist(context, next)
        val notify = added.filter { it.delivery == "pending" }
        if (notify.isNotEmpty()) {
            val results = AlertDelivery.submit(context, notify)
            runCatching {
                persist(context, next.copy(events = next.events.map { results[it.key] ?: it }))
            }
        }
    }

    @Synchronized
    fun recordRetry(context: Context, id: String, version: String) {
        val book = read(context)
        val plans = book.plans.map {
            if (it.enabled && it.id == id && it.revision == version)
                it.copy(timing = it.timing.copy(retryAt = nowSeconds()))
            else it
        }
        if (plans != book.plans) persist(context, book.copy(plans = plans))
    }

    suspend fun run(context: Context, id: String, version: String, automatic: Boolean = false): Boolean =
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
                finish(context, id, version, job, results, automatic)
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
            if (Patrol.run(applicationContext, id, version, automatic = true)) Result.success()
            else {
                // A simultaneous manual check must not consume the scheduled run.
                val current = Patrol.read(applicationContext).plans.any {
                    it.enabled && it.id == id && it.revision == version
                }
                if (current) Result.retry() else Result.success()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            runCatching { Patrol.recordRetry(applicationContext, id, version) }
            Result.retry()
        }
    }
}
