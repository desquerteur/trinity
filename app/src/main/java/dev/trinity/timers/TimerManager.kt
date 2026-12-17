package dev.trinity.timers

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import dev.trinity.R
import dev.trinity.TrinityApp
import dev.trinity.core.TLog
import dev.trinity.service.TrinityService
import dev.trinity.ui.MainActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Timers, alarms and reminders of this phone. They live in a JSON file, are armed with
 * AlarmManager (exact, also in doze; re-armed after a reboot and on every start) and are watched by a
 * 1-second ticker while Trinity runs, whichever comes first rings them. Ringing = a chime, the spoken
 * text and the alert face, repeated until someone says "Stopp" or the wake word, taps the face or
 * presses Stop in the notification (at most [RING_MS]).
 */
class TimerManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val language: () -> String,
    private val assistantName: () -> String,
) {
    private val file = File(context.filesDir, "timers.json")
    private val lock = Any()
    /** id -> when it was deleted, stopped or done ringing (tombstones, shared with the other phones). */
    private val gone = HashMap<String, Long>()
    /** Rung on this phone already (the shared list keeps fired items a few minutes). */
    private val fired = java.util.Collections.synchronizedSet(HashSet<String>())
    private val _items = MutableStateFlow(load())
    val items: StateFlow<List<TimerItem>> = _items
    private val _ringing = MutableStateFlow<TimerItem?>(null)
    private val rings = RingQueue()
    private var ringJob: Job? = null // guarded by lock; Stop is latched even before audio starts
    /** The item ringing right now, if any. */
    val ringing: StateFlow<TimerItem?> = _ringing

    /** Plays the ring (chime + voice + face) until it is stopped; set by the runtime. */
    var ringer: (suspend (TimerItem, String) -> Unit)? = null
    /** Silences the ring; returns false if nothing was ringing. */
    var stopper: (() -> Boolean)? = null
    /** Sends timers and tombstones to the shared system config (0.3.30); set by the runtime. */
    var push: (suspend (List<dev.trinity.core.SharedTimer>, Map<String, Long>) -> Unit)? = null

    private fun TimerItem.shared() = dev.trinity.core.SharedTimer(id, kind, label, fireAt, durationMs, createdAt)
    private fun dev.trinity.core.SharedTimer.item() = TimerItem(id, kind, label, fireAt, durationMs, createdAt)
    private fun send(timers: List<TimerItem>, g: Map<String, Long>) {
        val p = push ?: return
        scope.launch { runCatching { p(timers.map { it.shared() }, g) }.onFailure { TLog.w(TAG, "sync: ${it.message}") } }
    }

    /**
     * The shared config changed (any phone added, deleted or stopped something): take over its
     * timers and tombstones, arm what is new, disarm what is gone, silence a ring stopped elsewhere.
     */
    fun onSystem(timers: List<dev.trinity.core.SharedTimer>, sharedGone: Map<String, Long>) {
        val (added, removed) = synchronized(lock) {
            sharedGone.forEach { (k, v) -> if (v > (gone[k] ?: 0L)) gone[k] = v }
            val incoming = timers.filter { it.id !in gone && it.id !in fired }.map { it.item() }
            val merged = (_items.value + incoming).distinctBy { it.id }.filter { it.id !in gone }.sortedBy { it.fireAt }
            val old = _items.value
            if (merged == old) emptyList<TimerItem>() to emptyList<TimerItem>()
            else {
                _items.value = merged; save()
                merged.filter { m -> old.none { it.id == m.id } } to old.filter { o -> merged.none { it.id == o.id } }
            }
        }
        removed.forEach { disarm(it); TLog.i(TAG, "${it.kind} ${it.id} deleted on another phone") }
        added.forEach { arm(it); TLog.i(TAG, "${it.kind} ${it.id} set on another phone") }
        // Check identity and request Stop under the same lock as active-item handovers.
        synchronized(lock) {
            _ringing.value?.let { r ->
                if (r.id in gone) { TLog.i(TAG, "ring of ${r.id} stopped on another phone"); stopRinging() }
            }
        }
    }

    /** Sends everything this phone knows (after a reconnect: what changed while it was offline). */
    fun resync() = send(_items.value, synchronized(lock) { HashMap(gone) })

    @Volatile private var pending: Pair<TimerParser.Cmd.NeedTime, Long>? = null
    @Volatile private var started = false

    private val de get() = language() != "en"

    fun start() {
        if (started) return
        started = true
        val now = System.currentTimeMillis()
        synchronized(lock) {
            // missed while the phone was off: a timer is useless after 10 minutes, a reminder still helps for 12 hours
            val (stale, keep) = _items.value.partition { now - it.fireAt > (if (it.kind == "timer") 10 * 60_000L else 12 * 3_600_000L) }
            if (stale.isNotEmpty()) { TLog.i(TAG, "dropped ${stale.size} missed"); _items.value = keep; save() }
        }
        rearm()
        resync() // timers from before 0.3.30 (this phone only) join the shared list
        scope.launch {
            while (isActive) {
                delay(1000)
                val now2 = System.currentTimeMillis()
                _items.value.filter { it.fireAt <= now2 }.forEach { fire(it.id) }
            }
        }
        TLog.i(TAG, "${_items.value.size} timer(s) armed")
    }

    // ------------------------------------------------------------------ voice / chat commands

    /** Answers a timer/alarm/reminder request, or null if [text] is about something else. */
    fun handle(text: String): String? {
        val now = System.currentTimeMillis()
        var cmd: TimerParser.Cmd? = TimerParser.parse(text, now, _ringing.value != null, _items.value.isNotEmpty(), assistantName())
        if (cmd == null) {
            val p = pending
            if (p != null && now - p.second < 90_000) cmd = TimerParser.completeTime(text, now, p.first)
            if (cmd == null) { pending = null; return null }
        }
        pending = null
        val de = this.de
        return when (cmd) {
            is TimerParser.Cmd.Set -> {
                if (_items.value.size >= MAX_ITEMS) return if (de) "Es laufen schon $MAX_ITEMS Timer und Erinnerungen, mehr geht nicht." else "There are already $MAX_ITEMS timers and reminders."
                val item = add(cmd.kind, cmd.label, cmd.fireAt, cmd.durationMs)
                TimerText.confirm(item, cmd.connector, now, de)
            }
            is TimerParser.Cmd.NeedTime -> {
                pending = cmd to now
                when (cmd.kind) {
                    "timer" -> if (de) "Wie lange soll der Timer laufen?" else "How long should the timer run?"
                    "alarm" -> if (de) "Für wann soll ich den Wecker stellen?" else "When should I wake you?"
                    else -> if (de) "Wann soll ich dich erinnern?" else "When should I remind you?"
                }
            }
            is TimerParser.Cmd.ListAll -> listAnswer(cmd.kind, now, de)
            is TimerParser.Cmd.Cancel -> cancelAnswer(cmd, now, de)
            TimerParser.Cmd.Stop -> { stopRinging(); "Okay." }
        }
    }

    private fun listAnswer(kind: String?, now: Long, de: Boolean): String {
        val list = _items.value.filter { kind == null || it.kind == kind }.sortedBy { it.fireAt }
        if (list.isEmpty()) return when (kind) {
            "reminder" -> if (de) "Du hast keine Erinnerungen." else "You have no reminders."
            "alarm" -> if (de) "Es ist kein Wecker gestellt." else "No alarm is set."
            "timer" -> if (de) "Es läuft gerade kein Timer." else "No timer is running."
            else -> if (de) "Es läuft gerade kein Timer und es ist nichts geplant." else "There are no timers, alarms or reminders."
        }
        val kinds = list.map { it.kind }.toSet()
        val head = if (list.size == 1) "" else if (de) when (kinds.singleOrNull()) {
            "timer" -> "Es laufen ${list.size} Timer. "
            "reminder" -> "Du hast ${list.size} Erinnerungen. "
            "alarm" -> "Es sind ${list.size} Wecker gestellt. "
            else -> "Du hast ${list.size} Timer, Wecker und Erinnerungen. "
        } else "You have ${list.size}. "
        return head + list.take(5).joinToString(". ") { TimerText.line(it, now, de) } + "."
    }

    private fun cancelAnswer(c: TimerParser.Cmd.Cancel, now: Long, de: Boolean): String {
        val cands = _items.value.filter { c.kind == null || it.kind == c.kind }.sortedBy { it.fireAt }
        if (cands.isEmpty()) return listAnswer(c.kind, now, de)
        val targets = if (c.all) cands else cands.filter { item ->
            c.words.any { w -> item.label.lowercase().contains(w.take(maxOf(4, w.length - 2))) }
        }.ifEmpty { listOf(cands.first()) }
        targets.forEach { cancel(it.id) }
        val rest = cands.size - targets.size
        val what = targets.singleOrNull()?.let { TimerText.name(it, de).replaceFirstChar { ch -> ch.lowercase() } }
        return if (de) (if (what != null) "Okay, $what ist gelöscht." else "Okay, alle ${targets.size} sind gelöscht.") +
            (if (rest > 0) " Es ${if (rest == 1) "läuft" else "laufen"} noch $rest." else "")
        else (if (what != null) "Okay, I cancelled $what." else "Okay, I cancelled all ${targets.size}.") + (if (rest > 0) " $rest still set." else "")
    }

    // ------------------------------------------------------------------ items

    fun add(kind: String, label: String, fireAt: Long, durationMs: Long): TimerItem {
        val now = System.currentTimeMillis()
        val item = TimerItem(UUID.randomUUID().toString().replace("-", "").take(10), kind, label, fireAt, durationMs, now)
        synchronized(lock) { _items.value = (_items.value + item).sortedBy { it.fireAt }; save() }
        arm(item)
        send(listOf(item), emptyMap())
        TLog.i(TAG, "set ${item.kind} ${item.id}, rings in ${(fireAt - now) / 1000} s")
        return item
    }

    /** A plain timer from the web UI. */
    fun setTimer(ms: Long, label: String): String {
        val item = add("timer", label, System.currentTimeMillis() + ms, ms)
        return TimerText.confirm(item, "", System.currentTimeMillis(), de)
    }

    fun cancel(id: String): Boolean {
        val item = synchronized(lock) {
            _items.value.firstOrNull { it.id == id }?.also { gone[id] = System.currentTimeMillis(); _items.value = _items.value - it; save() }
        } ?: return false
        disarm(item)
        send(emptyList(), mapOf(id to System.currentTimeMillis()))
        TLog.i(TAG, "cancelled ${item.kind} ${item.id}")
        return true
    }

    fun cancelAll() = _items.value.forEach { cancel(it.id) }

    /** Buttons target the alert they displayed. Voice and legacy API calls target the current one. */
    fun stopRinging(expectedId: String? = null): Boolean = synchronized(lock) {
        if (expectedId != null && expectedId != _ringing.value?.id) return@synchronized false
        val job = ringJob
        if (job != null) {
            job.cancel()
            stopper?.invoke()
            true
        } else stopper?.invoke() ?: false
    }

    /** Rings [id] now (alarm, ticker or notification); does nothing if it already rang or was cancelled. */
    fun fire(id: String) {
        val item = synchronized(lock) {
            _items.value.firstOrNull { it.id == id }?.also { fired += id; _items.value = _items.value - it; save() }
        } ?: return
        disarm(item)
        val late = System.currentTimeMillis() - item.fireAt
        TLog.i(TAG, "ringing ${item.kind} ${item.id} (${late} ms late)")
        scope.launch { ring(item) }
    }

    private suspend fun ring(item: TimerItem) {
        val text = TimerText.ring(item, de)
        var wake: PowerManager.WakeLock? = null
        try {
            rings.ring(
                // A timer stopped on another phone while waiting must not wake or ring here later.
                admit = { job ->
                    synchronized(lock) {
                        if (item.id in gone) false else { ringJob = job; _ringing.value = item; true }
                    }
                },
                play = {
                    wake = wakeScreen()
                    notifyRing(item, text)
                    currentCoroutineContext().ensureActive()
                    ringer?.invoke(item, text) ?: delay(5000)
                },
                finish = {
                    try {
                        val at = System.currentTimeMillis()
                        synchronized(lock) {
                            _ringing.value = null
                            ringJob = null
                            runCatching { context.getSystemService(NotificationManager::class.java).cancel(NOTIF_ID) }
                            gone[item.id] = maxOf(gone[item.id] ?: 0L, at)
                            save()
                        }
                        send(emptyList(), mapOf(item.id to at))
                    } finally {
                        runCatching { if (wake?.isHeld == true) wake?.release() }
                        TLog.i(TAG, "ring of ${item.id} ended")
                    }
                },
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Exception) {
            TLog.e(TAG, "ring", t)
        }
    }

    // ------------------------------------------------------------------ AlarmManager

    fun rearm() = _items.value.forEach(::arm)

    private fun pi(id: String, flags: Int = PendingIntent.FLAG_UPDATE_CURRENT): PendingIntent? = PendingIntent.getBroadcast(
        context, id.hashCode(),
        Intent(context, TimerReceiver::class.java).setAction(TimerReceiver.ACTION_FIRE).setData(Uri.parse("trinity-timer:$id")).putExtra("id", id),
        PendingIntent.FLAG_IMMUTABLE or flags,
    )

    private fun arm(item: TimerItem) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        val op = pi(item.id) ?: return
        runCatching {
            if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) {
                val show = PendingIntent.getActivity(context, 4, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
                am.setAlarmClock(AlarmManager.AlarmClockInfo(item.fireAt, show), op)
            } else {
                TLog.w(TAG, "exact alarms not allowed; ${item.id} may ring a little late in doze")
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, item.fireAt, op)
            }
        }.onFailure {
            TLog.w(TAG, "arm ${item.id}: ${it.message}")
            runCatching { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, item.fireAt, op) }
        }
    }

    private fun disarm(item: TimerItem) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        pi(item.id, PendingIntent.FLAG_NO_CREATE)?.let { runCatching { am.cancel(it); it.cancel() } }
    }

    // ------------------------------------------------------------------ screen + notification while ringing

    @Suppress("DEPRECATION")
    private fun wakeScreen(): PowerManager.WakeLock? = runCatching {
        (context.getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE, "trinity:ring")
            .apply { setReferenceCounted(false); acquire(RING_MS + 15_000) }
    }.getOrNull()

    private fun notifyRing(item: TimerItem, text: String) = runCatching {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Timers, alarms and reminders", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Shown while a timer, alarm or reminder rings; Trinity plays its own sound"
            setSound(null, null)
        })
        val open = PendingIntent.getActivity(context, 2, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
        // Extras alone do not distinguish PendingIntents. A delayed tap must retain its original ID.
        val stopIntent = Intent(context, TimerReceiver::class.java).setAction(TimerReceiver.ACTION_STOP)
            .setData(Uri.fromParts("trinity-stop", item.id, null))
        val stop = PendingIntent.getBroadcast(context, 3, stopIntent, PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(TimerText.title(item, de))
            .setContentText(text)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setOngoing(true)
            .setContentIntent(open)
            .setFullScreenIntent(open, true)
            .addAction(0, if (de) "Stopp" else "Stop", stop)
            .build()
        nm.notify(NOTIF_ID, n)
    }.onFailure { TLog.w(TAG, "notification: ${it.message}") }

    // ------------------------------------------------------------------ storage

    private fun load(): List<TimerItem> = runCatching {
        if (!file.isFile) return emptyList()
        val raw = file.readText().trim()
        // 0.3.30 format {items, gone}; before: a plain array of items
        val a = if (raw.startsWith("[")) JSONArray(raw) else JSONObject(raw).let { o ->
            o.optJSONObject("gone")?.let { g -> g.keys().forEach { k -> gone[k] = g.getLong(k) } }
            o.optJSONArray("items") ?: JSONArray()
        }
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            TimerItem(o.getString("id"), o.getString("kind"), o.optString("label"), o.getLong("fireAt"), o.optLong("durationMs"), o.optLong("createdAt"))
        }.sortedBy { it.fireAt }
    }.getOrElse { TLog.w(TAG, "timers.json unreadable: ${it.message}"); emptyList() }

    private fun save() {
        val a = JSONArray()
        _items.value.forEach {
            a.put(JSONObject().put("id", it.id).put("kind", it.kind).put("label", it.label).put("fireAt", it.fireAt)
                .put("durationMs", it.durationMs).put("createdAt", it.createdAt))
        }
        val now = System.currentTimeMillis()
        gone.entries.removeAll { now - it.value > 2 * 24 * 3_600_000L }
        val g = JSONObject().apply { gone.forEach { (k, v) -> put(k, v) } }
        runCatching {
            val tmp = File(file.path + ".tmp")
            tmp.writeText(JSONObject().put("items", a).put("gone", g).toString())
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        }.onFailure { TLog.w(TAG, "save: ${it.message}") }
    }

    companion object {
        private const val TAG = "Timer"
        private const val CHANNEL = "trinity-ring"
        private const val NOTIF_ID = 9
        private const val MAX_ITEMS = 20
        /** Longest a ring goes on when nobody stops it. */
        const val RING_MS = 120_000L
    }
}

/** AlarmManager fires a timer here; the notification's Stop button lands here too. */
class TimerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val rt = TrinityApp.runtime
        when (intent.action) {
            ACTION_FIRE -> {
                // the process may have been started just for this: bring the node (voice, face) up as well
                if (rt.store.current.onboarded) runCatching { TrinityService.start(context) }.onFailure { TLog.w("Timer", "service start: ${it.message}") }
                intent.getStringExtra("id")?.let { rt.timers.fire(it) }
            }
            ACTION_STOP -> intent.data?.schemeSpecificPart?.let { rt.timers.stopRinging(it) }
        }
    }

    companion object {
        const val ACTION_FIRE = "dev.trinity.TIMER_FIRE"
        const val ACTION_STOP = "dev.trinity.TIMER_STOP"
    }
}

/** After a reboot: arm the timers again and start Trinity (dedicated phones come back on their own). */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val rt = TrinityApp.runtime
        if (!rt.store.current.onboarded) return
        // Explicit timers survive a reboot independently of the always-on assistant.
        rt.timers.rearm()
        // Device owner or the explicit "open after restart" overlay opt-in.
        // On regular devices the boot broadcast must not start a voice service.
        if (!dev.trinity.admin.DeviceControl.canStartFromBackground(context)) {
            TLog.i("Timer", "boot: assistant autostart off")
            return
        }
        runCatching { TrinityService.start(context) }.onFailure { TLog.w("Timer", "service start after boot: ${it.message}") }
        dev.trinity.admin.DeviceControl.applyOwnerPolicies(context)
        dev.trinity.admin.DeviceControl.openAfterBoot(context)
    }
}
