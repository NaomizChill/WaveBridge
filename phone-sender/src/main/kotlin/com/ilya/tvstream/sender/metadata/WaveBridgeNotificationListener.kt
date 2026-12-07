package com.ilya.tvstream.sender.metadata

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.os.Parcelable
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.ilya.tvstream.shared.protocol.RemoteAction
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet

data class NotificationMediaFallback(
    val title: String?,
    val artist: String?,
    val largeIcon: Bitmap?,
    val isMediaStyle: Boolean = false
)

/**
 * Required by Android's MediaSessionManager.getActiveSessions() so WaveBridge can read
 * track titles/covers and execute remote commands from the TV remote, and provides
 * active MediaStyle notification fallback (e.g. ReVanced largeIcon/title/text).
 */
class WaveBridgeNotificationListener : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        activeInstance = this
        cachedNotifications.clear()
        runCatching { activeNotifications?.toList().orEmpty() }
            .getOrDefault(emptyList())
            .forEach { sbn ->
                cachedNotifications[notificationKey(sbn)] = sbn
            }
    }

    override fun onListenerDisconnected() {
        if (activeInstance === this) {
            activeInstance = null
        }
        cachedNotifications.clear()
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        if (activeInstance === this) {
            activeInstance = null
        }
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        cachedNotifications[notificationKey(sbn)] = sbn
        if (isMediaLike(sbn.notification)) {
            changeListeners.forEach { listener -> runCatching { listener(sbn.packageName) } }
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null) return
        cachedNotifications.remove(notificationKey(sbn))
        if (isMediaLike(sbn.notification)) {
            changeListeners.forEach { listener -> runCatching { listener(sbn.packageName) } }
        }
    }

    companion object {
        @Volatile
        private var activeInstance: WaveBridgeNotificationListener? = null
        private val cachedNotifications = ConcurrentHashMap<String, StatusBarNotification>()
        private val changeListeners = CopyOnWriteArraySet<(String) -> Unit>()

        internal fun addChangeListener(listener: (String) -> Unit) {
            changeListeners.add(listener)
        }

        internal fun removeChangeListener(listener: (String) -> Unit) {
            changeListeners.remove(listener)
        }

        internal fun findMediaFallback(context: Context, packageName: String): NotificationMediaFallback? {
            if (packageName.isBlank()) return null
            val merged = LinkedHashMap<String, StatusBarNotification>()
            cachedNotifications.values
                .filter { it.packageName == packageName }
                .forEach { merged[notificationKey(it)] = it }
            activeInstance?.let { instance ->
                runCatching { instance.activeNotifications?.toList().orEmpty() }
                    .getOrDefault(emptyList())
                    .filter { it.packageName == packageName }
                    .forEach { merged[notificationKey(it)] = it }
            }
            if (merged.isEmpty()) return null

            val ranked = merged.values.sortedByDescending { scoreNotification(it.notification) }
            var bestTitle: String? = null
            var bestArtist: String? = null
            var bestBitmap: Bitmap? = null
            var anyMediaStyle = false

            for (sbn in ranked) {
                val n = sbn.notification ?: continue
                if (isTransportOrMediaStyle(n)) {
                    anyMediaStyle = true
                }
                val extras = n.extras
                if (bestTitle == null) {
                    bestTitle = extractCharSequence(extras, Notification.EXTRA_TITLE)
                        ?: extractCharSequence(extras, Notification.EXTRA_TITLE_BIG)
                }
                if (bestArtist == null) {
                    bestArtist = extractCharSequence(extras, Notification.EXTRA_TEXT)
                        ?: extractCharSequence(extras, Notification.EXTRA_SUB_TEXT)
                }
                if (bestBitmap == null) {
                    bestBitmap = extractBitmap(context, n, extras)
                }
                if (bestTitle != null && bestArtist != null && bestBitmap != null) break
            }

            if (bestTitle == null && bestArtist == null && bestBitmap == null) return null
            return NotificationMediaFallback(
                title = bestTitle,
                artist = bestArtist,
                largeIcon = bestBitmap,
                isMediaStyle = anyMediaStyle
            )
        }

        internal fun findLatestExtras(packageName: String): Bundle? {
            if (packageName.isBlank()) return null
            return collectNotificationsForPackage(packageName)
                .sortedByDescending { scoreNotification(it.notification) }
                .firstOrNull()
                ?.notification
                ?.extras
        }

        internal fun dispatchMediaAction(packageName: String, action: RemoteAction): Boolean {
            if (packageName.isBlank()) return false
            val snapshot = collectNotificationsForPackage(packageName)
            val pi = findMediaActionIntent(snapshot, action) ?: return false
            return runCatching {
                pi.send()
                true
            }.getOrDefault(false)
        }

        internal fun findMediaActionIntent(
            notifications: List<StatusBarNotification>,
            action: RemoteAction
        ): PendingIntent? {
            if (action == RemoteAction.SEEK_TO) return null
            val ranked = notifications.sortedByDescending { scoreNotification(it.notification) }
            for (sbn in ranked) {
                val n = sbn.notification ?: continue
                val actions = n.actions ?: continue
                if (actions.isEmpty()) continue
                val match = matchNotificationAction(actions, n.extras, action)
                if (match?.actionIntent != null) return match.actionIntent
            }
            return null
        }

        private fun collectNotificationsForPackage(packageName: String): List<StatusBarNotification> {
            val merged = LinkedHashMap<String, StatusBarNotification>()
            cachedNotifications.values
                .filter { it.packageName == packageName }
                .forEach { merged[notificationKey(it)] = it }
            activeInstance?.let { instance ->
                runCatching { instance.activeNotifications?.toList().orEmpty() }
                    .getOrDefault(emptyList())
                    .filter { it.packageName == packageName }
                    .forEach { merged[notificationKey(it)] = it }
            }
            return merged.values.toList()
        }

        private fun matchNotificationAction(
            actions: Array<Notification.Action>,
            extras: Bundle?,
            target: RemoteAction
        ): Notification.Action? {
            val indexed = actions.mapIndexedNotNull { idx, act ->
                val title = act.title?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
                if (act.actionIntent == null || isExcludedCustomActionTitle(title)) null else idx to title
            }
            if (indexed.isEmpty()) return null

            val semanticMatchIdx = indexed.firstOrNull { (_, title) ->
                when (target) {
                    RemoteAction.PREVIOUS -> hasAnyKeyword(title, PREV_KEYWORDS)
                    RemoteAction.NEXT -> hasAnyKeyword(title, NEXT_KEYWORDS)
                    RemoteAction.PLAY -> hasAnyKeyword(title, PLAY_KEYWORDS) && !hasAnyKeyword(title, PAUSE_KEYWORDS)
                    RemoteAction.PAUSE -> hasAnyKeyword(title, PAUSE_KEYWORDS) && !hasAnyKeyword(title, PLAY_KEYWORDS)
                    RemoteAction.TOGGLE -> hasAnyKeyword(title, PLAY_KEYWORDS) || hasAnyKeyword(title, PAUSE_KEYWORDS)
                    RemoteAction.SEEK_TO -> false
                }
            }?.first
            if (semanticMatchIdx != null) {
                return actions[semanticMatchIdx]
            }

            // Do not blindly toggle via positional fallback if explicit PLAY/PAUSE conflicts with visible action label
            if (target == RemoteAction.PLAY && indexed.any { (_, t) -> hasAnyKeyword(t, PAUSE_KEYWORDS) }) {
                return null
            }
            if (target == RemoteAction.PAUSE && indexed.any { (_, t) -> hasAnyKeyword(t, PLAY_KEYWORDS) }) {
                return null
            }

            val compact = extras?.getIntArray(Notification.EXTRA_COMPACT_ACTIONS)
            val fallbackIdx: Int? = when (target) {
                RemoteAction.PREVIOUS -> compact?.firstOrNull()?.takeIf { compact.size >= 3 }
                RemoteAction.TOGGLE, RemoteAction.PLAY, RemoteAction.PAUSE -> when {
                    compact != null && compact.size >= 3 -> compact[1]
                    compact != null && compact.isNotEmpty() -> compact[0]
                    indexed.size == 1 -> indexed[0].first
                    else -> null
                }
                RemoteAction.NEXT -> compact?.lastOrNull()?.takeIf { compact.size >= 3 }
                RemoteAction.SEEK_TO -> null
            }
            return fallbackIdx?.takeIf { idx -> indexed.any { it.first == idx } }?.let { actions[it] }
        }

        private fun hasAnyKeyword(title: String, keywords: List<String>): Boolean =
            title.isNotEmpty() && keywords.any { title.contains(it) }

        private fun isExcludedCustomActionTitle(title: String): Boolean =
            title.isNotEmpty() && EXCLUDED_CUSTOM_KEYWORDS.any { title.contains(it) }

        private val PREV_KEYWORDS = listOf(
            "предыдущ", "назад", "previous", "prev", "rewind", "skip back",
            "anterior", "atrás", "atras", "retroceder", "rebobinar",
            "上一首", "上一曲", "上一个", "后退", "倒回"
        )
        private val NEXT_KEYWORDS = listOf(
            "следующ", "вперёд", "вперед", "next", "forward", "skip next",
            "siguiente", "próxima", "proxima", "adelantar", "avanzar",
            "下一首", "下一曲", "下一个", "前进", "快进"
        )
        private val PLAY_KEYWORDS = listOf(
            "воспр", "играт", "продолж", "play", "resume",
            "reproducir", "reanudar", "continuar", "iniciar",
            "播放", "继续", "恢复"
        )
        private val PAUSE_KEYWORDS = listOf(
            "пауз", "приостанов", "pause", "stop", "останов",
            "pausa", "pausar", "detener", "parar",
            "暂停", "停止"
        )
        private val EXCLUDED_CUSTOM_KEYWORDS = listOf(
            "избран", "любим", "нравит", "favorite", "favourite", "like", "unlike",
            "dislike", "повтор", "repeat", "перемеш", "shuffle", "подел", "share",
            "favorito", "me gusta", "no me gusta", "repetir", "aleatorio", "compartir",
            "喜欢", "收藏", "赞", "踩", "循环", "单曲", "随机", "分享"
        )

        private fun notificationKey(sbn: StatusBarNotification): String =
            sbn.key?.takeIf { it.isNotBlank() } ?: "${sbn.packageName}:${sbn.tag.orEmpty()}:${sbn.id}"

        private const val EXTRA_LARGE_ICON_KEY = "android.largeIcon"

        private fun isMediaLike(notification: Notification?): Boolean {
            if (notification == null) return false
            val extras = notification.extras
            if (notification.category == Notification.CATEGORY_TRANSPORT) return true
            if (extras?.containsKey(Notification.EXTRA_MEDIA_SESSION) == true) return true
            if (extras?.getString(Notification.EXTRA_TEMPLATE)?.contains("MediaStyle", ignoreCase = true) == true) {
                return true
            }
            if (notification.getLargeIcon() != null) return true
            if (extras?.containsKey(EXTRA_LARGE_ICON_KEY) == true) return true
            if (extras?.containsKey(Notification.EXTRA_LARGE_ICON_BIG) == true) return true
            return false
        }

        private fun isTransportOrMediaStyle(notification: Notification): Boolean {
            val extras = notification.extras
            return extras?.containsKey(Notification.EXTRA_MEDIA_SESSION) == true ||
                notification.category == Notification.CATEGORY_TRANSPORT ||
                extras?.getString(Notification.EXTRA_TEMPLATE)?.contains("MediaStyle", ignoreCase = true) == true
        }

        private fun scoreNotification(notification: Notification?): Int {
            if (notification == null) return 0
            val extras = notification.extras
            var score = 0
            if (isTransportOrMediaStyle(notification)) {
                score += 4
            }
            if (notification.getLargeIcon() != null ||
                extras?.containsKey(Notification.EXTRA_LARGE_ICON_BIG) == true ||
                extras?.containsKey(EXTRA_LARGE_ICON_KEY) == true ||
                extras?.containsKey(Notification.EXTRA_PICTURE) == true
            ) {
                score += 2
            }
            if (extractCharSequence(extras, Notification.EXTRA_TITLE) != null) {
                score += 1
            }
            return score
        }

        private fun extractCharSequence(extras: Bundle?, key: String): String? =
            extras?.getCharSequence(key)?.toString()?.trim()?.takeIf { it.isNotEmpty() }

        private fun extractBitmap(context: Context, notification: Notification, extras: Bundle?): Bitmap? {
            if (extras != null) {
                extractBitmapOrIconFromExtra(context, extras, Notification.EXTRA_LARGE_ICON_BIG)?.let { return it }
                extractBitmapOrIconFromExtra(context, extras, Notification.EXTRA_PICTURE)?.let { return it }
                extractBitmapOrIconFromExtra(context, extras, EXTRA_LARGE_ICON_KEY)?.let { return it }
            }
            notification.getLargeIcon()?.let { icon ->
                iconToBitmap(context, icon)?.let { return it }
            }
            @Suppress("DEPRECATION")
            val legacy = notification.largeIcon
            return legacy?.takeIf { isValidBitmap(it) }
        }

        private fun extractBitmapOrIconFromExtra(context: Context, extras: Bundle, key: String): Bitmap? {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                // android.largeIcon is typically Icon on modern Media3 notifications; checking Icon first avoids Bundle warnings.
                val preferIcon = key == EXTRA_LARGE_ICON_KEY
                if (preferIcon) {
                    runCatching { extras.getParcelable(key, Icon::class.java) }.getOrNull()
                        ?.let { iconToBitmap(context, it) }
                        ?.let { return it }
                    runCatching { extras.getParcelable(key, Bitmap::class.java) }.getOrNull()
                        ?.takeIf { isValidBitmap(it) }
                        ?.let { return it }
                } else {
                    runCatching { extras.getParcelable(key, Bitmap::class.java) }.getOrNull()
                        ?.takeIf { isValidBitmap(it) }
                        ?.let { return it }
                    runCatching { extras.getParcelable(key, Icon::class.java) }.getOrNull()
                        ?.let { iconToBitmap(context, it) }
                        ?.let { return it }
                }
                return null
            }
            @Suppress("DEPRECATION")
            val parcelable: Parcelable? = runCatching { extras.getParcelable<Parcelable>(key) }.getOrNull()
            return when (parcelable) {
                is Bitmap -> parcelable.takeIf { isValidBitmap(it) }
                is Icon -> iconToBitmap(context, parcelable)
                else -> null
            }
        }

        private fun iconToBitmap(context: Context, icon: Icon): Bitmap? = runCatching {
            val drawable = icon.loadDrawable(context) ?: return@runCatching null
            if (drawable is BitmapDrawable && isValidBitmap(drawable.bitmap)) {
                return@runCatching drawable.bitmap
            }
            val rawW = drawable.intrinsicWidth.takeIf { it > 0 } ?: 144
            val rawH = drawable.intrinsicHeight.takeIf { it > 0 } ?: 144
            val (tw, th) = MediaKindDetector.fitInsideBox(rawW, rawH, 512)
            val bmp = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            drawable.setBounds(0, 0, tw, th)
            drawable.draw(canvas)
            bmp.takeIf { isValidBitmap(it) }
        }.getOrNull()

        private fun isValidBitmap(bmp: Bitmap?): Boolean =
            bmp != null && !bmp.isRecycled && bmp.width > 0 && bmp.height > 0
    }
}
