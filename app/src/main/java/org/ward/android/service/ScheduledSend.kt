package org.ward.android.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.ward.android.WardCore

data class ScheduledMessage(
    val id: String,
    val chatId: Long,
    val accountId: Long,
    val text: String,
    val at: Long,
    val attempts: Int = 0,
    val silent: Boolean = false
)

/**
 * Scheduled text messages are small enough to live in SharedPreferences instead of a new Room
 * table. An AlarmManager broadcast wakes the process at the requested time; the receiver owns a
 * unique id so duplicate alarms replace rather than duplicate the pending send.
 */
object ScheduledSendStore {
    private const val PREFS = "ward_scheduled"
    private const val KEY = "messages"
    private const val MAX_ATTEMPTS = 3
    private val gson = Gson()

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun all(context: Context): List<ScheduledMessage> {
        val raw = prefs(context).getString(KEY, "[]").orEmpty()
        return runCatching {
            gson.fromJson<List<ScheduledMessage>>(raw,
                object : TypeToken<List<ScheduledMessage>>() {}.type)
        }.getOrDefault(emptyList())
    }

    private val lock = Any()
    private val _version = MutableStateFlow(0L)
    val version: StateFlow<Long> = _version

    fun forChat(context: Context, chatId: Long): List<ScheduledMessage> =
        all(context).filter { it.chatId == chatId }.sortedBy { it.at }

    fun add(context: Context, message: ScheduledMessage) {
        synchronized(lock) {
            val next = all(context).filterNot { it.id == message.id } + message
            save(context, next, commit = false)
        }
        schedule(context, message)
        _version.value = _version.value + 1
    }

    fun update(context: Context, message: ScheduledMessage) {
        add(context, message)
    }

    fun cancel(context: Context, id: String) {
        val alarm = context.getSystemService(AlarmManager::class.java)
        val intent = Intent(context, ScheduledSendReceiver::class.java)
            .setData(android.net.Uri.parse("ward://scheduled/$id"))
            .putExtra(ScheduledSendReceiver.EXTRA_ID, id)
        val pending = PendingIntent.getBroadcast(context, id.hashCode(), intent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)
        if (pending != null) {
            alarm?.cancel(pending)
            pending.cancel()
        }
        remove(context, id, commit = false)
    }

    fun remove(context: Context, id: String, commit: Boolean = false) {
        synchronized(lock) {
            save(context, all(context).filterNot { it.id == id }, commit = commit)
        }
        _version.value = _version.value + 1
    }

    private fun save(context: Context, messages: List<ScheduledMessage>, commit: Boolean = false) {
        val editor = prefs(context).edit().putString(KEY, gson.toJson(messages))
        if (commit) editor.commit() else editor.apply()
    }

    fun rescheduleAll(context: Context) {
        all(context).forEach { schedule(context, it) }
    }

    private fun schedule(context: Context, message: ScheduledMessage) {
        val alarm = context.getSystemService(AlarmManager::class.java) ?: return
        val intent = Intent(context, ScheduledSendReceiver::class.java)
            .setData(android.net.Uri.parse("ward://scheduled/${message.id}"))
            .putExtra(ScheduledSendReceiver.EXTRA_ID, message.id)
        val pending = PendingIntent.getBroadcast(context, message.id.hashCode(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        // Inexact delivery avoids the special exact-alarm permission. A scheduled message may
        // arrive a little later while the device is dozing, which is the right trade-off here.
        alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,
            message.at.coerceAtLeast(System.currentTimeMillis() + 1_000L), pending)
    }

    suspend fun deliver(context: Context, id: String): Boolean {
        val message = all(context).firstOrNull { it.id == id } ?: return false
        WardCore.init(context)
        val core = WardCore.get()
        val chat = core.dao.chat(message.chatId)
        val account = core.dao.account(message.accountId)
        if (chat == null || account == null) {
            remove(context, id, commit = true)
            return false
        }
        if (!core.isOnline(message.accountId)) {
            runCatching { core.connectAccount(account) }
            // BroadcastReceiver has a limited background window; if the server is slow, leave the
            // message pending and let the next alarm try again.
            for (i in 0 until 8) {
                if (core.isOnline(message.accountId)) break
                delay(1_000L)
            }
        }
        if (!core.isOnline(message.accountId)) {
            if (message.attempts + 1 >= MAX_ATTEMPTS) {
                remove(context, id, commit = true)
            } else {
                val updated = message.copy(at = System.currentTimeMillis() + 120_000L, attempts = message.attempts + 1)
                synchronized(lock) {
                    val next = all(context).filterNot { it.id == updated.id } + updated
                    save(context, next, commit = true)
                }
                schedule(context, updated)
            }
            return false
        }
        val sentMsg = runCatching { core.sendText(chat, message.text, null, silent = message.silent) }.getOrNull()
        var sent = sentMsg != null
        if (sentMsg != null && account.isMatrix) {
            // MatrixSession.sendChat executes asynchronously; wait briefly so goAsync() keeps
            // the process alive until the HTTP send completes.
            for (i in 0 until 20) {
                val cur = core.dao.message(sentMsg.id)
                if (cur != null && cur.status != 0) {
                    sent = cur.status > 0
                    break
                }
                delay(250L)
            }
        }
        if (sent) {
            remove(context, id, commit = true)
            return true
        }
        if (message.attempts + 1 >= MAX_ATTEMPTS) {
            remove(context, id, commit = true)
        } else {
            val updated = message.copy(at = System.currentTimeMillis() + 120_000L, attempts = message.attempts + 1)
            synchronized(lock) {
                val next = all(context).filterNot { it.id == updated.id } + updated
                save(context, next, commit = true)
            }
            schedule(context, updated)
        }
        return false
    }
}

class ScheduledSendReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(EXTRA_ID) ?: return
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                ScheduledSendStore.deliver(context.applicationContext, id)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val EXTRA_ID = "scheduled_id"
    }
}
