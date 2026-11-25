package app.macndroid.ui

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import app.macndroid.R
import app.macndroid.core.Computer
import app.macndroid.core.Link
import app.macndroid.core.Pause
import app.macndroid.core.Prefs
import app.macndroid.service.MacMusic
import org.json.JSONObject

/**
 * One home-screen widget that changes shape with its size, like Google's own (Keep, YouTube Music). A plain Android
 * widget (RemoteViews) in Material You colours (res/values-v31); on Android 12+ the launcher gets a layout per size
 * and picks the one that fits as it's resized:
 *  - 1×1 ([Size.One]): the logo, a switch for sharing: filled while on, dimmed with a pause badge while paused.
 *  - 2×1 ([Size.Pill]): a pill with where sharing stands and the main button, Send files.
 *  - One row, wider ([Size.Row3], [Size.Row4]): Send files as a wide pill, then clipboard, notifications on the
 *    computer (switch), sharing (switch, the logo) and, with room, open the app.
 *  - 2×2 ([Size.Clover]): a four-leaf shape, one button per leaf and Send files in the middle.
 *  - 3×2 and up ([Size.Player]): the computer's music (Play on phone, play/pause) over the row of buttons; taller
 *    ([Size.Full]) adds the connection and previous/next.
 * Pause appears only for music; sharing is the logo, so the two never look alike.
 */
object Widgets {
    private enum class Size { One, Pill, Row3, Row4, Clover, Player, PlayerWide, Full, FullWide }

    /** Each layout and the smallest size (dp) it's shown at; the launcher picks the largest that fits. One row is
     *  about 100 dp tall on a Pixel and 80 on a Samsung, so two rows start at 150. */
    private val SIZES = listOf(
        Size.One to SizeF(40f, 40f),
        Size.Pill to SizeF(110f, 40f),
        Size.Row3 to SizeF(200f, 40f),
        Size.Row4 to SizeF(280f, 40f),
        Size.Clover to SizeF(110f, 150f),
        Size.Player to SizeF(200f, 150f),
        Size.PlayerWide to SizeF(280f, 150f),
        Size.Full to SizeF(200f, 250f),
        Size.FullWide to SizeF(280f, 250f),
    )

    /** Redraw the widget (pausing, connecting, the computer's music changing…). */
    fun refresh(ctx: Context) {
        val app = ctx.applicationContext
        val mgr = AppWidgetManager.getInstance(app) ?: return
        val ids = runCatching { mgr.getAppWidgetIds(ComponentName(app, MacNDroidWidget::class.java)) }.getOrDefault(IntArray(0))
        if (ids.isEmpty()) return
        val views = build(app)
        ids.forEach { runCatching { mgr.updateAppWidget(it, views) } }
    }

    private fun build(ctx: Context): RemoteViews {
        val s = State()
        preview?.let { (w, h) ->
            val pick = SIZES.filter { it.second.width <= w && it.second.height <= h }.maxByOrNull { it.second.width * it.second.height }
            return views(ctx, pick?.first ?: Size.One, s)
        }
        return if (Build.VERSION.SDK_INT >= 31) RemoteViews(SIZES.associate { (size, min) -> min to views(ctx, size, s) })
               else views(ctx, Size.Player, s)
    }

    /** What every size shows, read once per update. */
    private class State {
        val paused = Pause.active
        val connected = Link.isConnected || (preview != null && previewTrack != null)
        val computer = Prefs.pairing.value?.macName ?: Computer.your
        val track = if (preview != null) previewTrack else MacMusic.current
        val musicOn = Prefs.macMusic.value || preview != null
        val music = musicOn && connected && track != null
        val art = track?.art?.let(::thumb)
        val playOn = Link.PLAY_ON in Link.computerCaps || preview != null
        val paired = Prefs.pairing.value != null || preview != null
        val notifications = Prefs.mirrorNotifications.value
    }

    private fun views(ctx: Context, size: Size, s: State): RemoteViews = when (size) {
        Size.One -> one(ctx, s)
        Size.Pill -> pill(ctx, s)
        Size.Row3, Size.Row4 -> RemoteViews(ctx.packageName, R.layout.widget_row).apply { buttons(ctx, this, s, open = size == Size.Row4) }
        Size.Clover -> clover(ctx, s)
        Size.Player, Size.PlayerWide, Size.Full, Size.FullWide ->
            player(ctx, s, tall = size == Size.Full || size == Size.FullWide, wide = size == Size.PlayerWide || size == Size.FullWide)
    }

    // MARK: 1×1

    private fun one(ctx: Context, s: State) = RemoteViews(ctx.packageName, R.layout.widget_one).apply {
        setViewVisibility(R.id.on, if (s.paused) View.GONE else View.VISIBLE)
        setViewVisibility(R.id.off, if (s.paused) View.VISIBLE else View.GONE)
        setViewVisibility(R.id.badge, if (s.paused) View.VISIBLE else View.GONE)
        setViewVisibility(R.id.label, View.GONE)
        setContentDescription(R.id.root, if (s.paused) "Sharing paused. Tap to resume." else "Sharing on. Tap to pause.")
        setOnClickPendingIntent(R.id.root, action(ctx, ACTION_TOGGLE_PAUSE))
    }

    // MARK: 2×1

    private fun pill(ctx: Context, s: State) = RemoteViews(ctx.packageName, R.layout.widget_pill).apply {
        // Where sharing stands first (short), then with which computer (may be cut short).
        setTextViewText(R.id.title, when {
            !s.paired -> "Mac n Droid"
            s.paused -> "Paused"
            s.connected -> "Sharing"
            else -> "Away"
        })
        setTextViewText(R.id.sub, if (s.paired) s.computer.replaceFirstChar { it.uppercase() } else "Not paired")
        tint(this, R.id.logo, if (s.paused) R.color.w_off_icon else R.color.w_text)
        setOnClickPendingIntent(R.id.status, activity(ctx, MainActivity::class.java, 3))
        setOnClickPendingIntent(R.id.primary, activity(ctx, PickFilesActivity::class.java, 1))
    }

    // MARK: 2×2

    private fun clover(ctx: Context, s: State) = RemoteViews(ctx.packageName, R.layout.widget_clover).apply {
        setOnClickPendingIntent(R.id.primary, activity(ctx, PickFilesActivity::class.java, 1))
        setOnClickPendingIntent(R.id.t_clip, activity(ctx, SendClipboardActivity::class.java, 2))
        setOnClickPendingIntent(R.id.t_open, activity(ctx, MainActivity::class.java, 3))
        switches(ctx, this, s, tiles = false)
    }

    // MARK: one row of buttons (also under the music)

    /** The main button and the tonal ones; [open]: room for the fourth (open the app). */
    private fun buttons(ctx: Context, rv: RemoteViews, s: State, open: Boolean, label: Boolean = false) = rv.apply {
        setOnClickPendingIntent(R.id.primary, activity(ctx, PickFilesActivity::class.java, 1))
        setViewVisibility(R.id.primary_label, if (label) View.VISIBLE else View.GONE)
        setOnClickPendingIntent(R.id.t_clip, activity(ctx, SendClipboardActivity::class.java, 2))
        setViewVisibility(R.id.t_open, if (open) View.VISIBLE else View.GONE)
        setOnClickPendingIntent(R.id.t_open, activity(ctx, MainActivity::class.java, 3))
        switches(ctx, this, s, tiles = true)
    }

    /** Notifications on the computer and sharing: switches, quieter (outlined, dimmed) while off. */
    private fun switches(ctx: Context, rv: RemoteViews, s: State, tiles: Boolean) {
        rv.setImageViewResource(R.id.t_notif, if (s.notifications) R.drawable.ic_w_bell else R.drawable.ic_w_bell_off)
        rv.setContentDescription(R.id.t_notif,
            if (s.notifications) "Notifications on ${Computer.word}: on. Tap to turn off." else "Notifications on ${Computer.word}: off. Tap to turn on.")
        rv.setOnClickPendingIntent(R.id.t_notif, action(ctx, ACTION_TOGGLE_NOTIFS))
        rv.setContentDescription(R.id.t_share, if (s.paused) "Sharing paused. Tap to resume." else "Sharing on. Tap to pause.")
        rv.setOnClickPendingIntent(R.id.t_share, action(ctx, ACTION_TOGGLE_PAUSE))
        for ((id, on) in listOf(R.id.t_notif to s.notifications, R.id.t_share to !s.paused)) {
            if (tiles) rv.setInt(id, "setBackgroundResource", if (on) R.drawable.widget_tonal else R.drawable.widget_tonal_off)
            tint(rv, id, if (on) R.color.w_btn_icon else R.color.w_off_icon)
        }
    }

    // MARK: 3×2 and larger

    private fun player(ctx: Context, s: State, tall: Boolean, wide: Boolean) = RemoteViews(ctx.packageName, R.layout.widget_player).apply {
        // The connection line (tall sizes).
        setViewVisibility(R.id.header, if (tall) View.VISIBLE else View.GONE)
        setTextViewText(R.id.header_text, when {
            !s.paired -> "Mac n Droid · Not paired"
            s.paused -> "Sharing with ${s.computer} paused"
            s.connected -> "Connected to ${s.computer}"
            else -> "${s.computer.replaceFirstChar { it.uppercase() }} is away"
        })
        // The computer's music, or why there isn't any.
        val t = s.track
        val music = s.music && t != null
        setViewVisibility(R.id.play_small, if (music && !tall) View.VISIBLE else View.GONE)
        setViewVisibility(R.id.here_small, if (music && s.playOn && !tall) View.VISIBLE else View.GONE)
        setViewVisibility(R.id.controls, if (music && tall) View.VISIBLE else View.GONE)
        setViewVisibility(R.id.here, if (s.playOn) View.VISIBLE else View.GONE)
        setViewVisibility(R.id.here_label, if (wide) View.VISIBLE else View.GONE)
        if (music && t != null) {
            setTextViewText(R.id.title, t.title)
            setTextViewText(R.id.subtitle, listOf(t.artist, t.app).filter { it.isNotBlank() }.joinToString(" · ")
                .ifEmpty { "On ${s.computer}" })
            for (id in listOf(R.id.play, R.id.play_small)) {
                setImageViewResource(id, if (t.playing) R.drawable.ic_w_pause else R.drawable.ic_w_play)
                setContentDescription(id, if (t.playing) "Pause" else "Play")
                setOnClickPendingIntent(id, action(ctx, ACTION_MUSIC, if (t.playing) "pause" else "play"))
            }
            setOnClickPendingIntent(R.id.prev, action(ctx, ACTION_MUSIC, "prev"))
            setOnClickPendingIntent(R.id.next, action(ctx, ACTION_MUSIC, "next"))
            setOnClickPendingIntent(R.id.here, action(ctx, ACTION_PLAY_HERE))
            setOnClickPendingIntent(R.id.here_small, action(ctx, ACTION_PLAY_HERE))
        } else {
            setTextViewText(R.id.title, when {
                !s.paired -> "Not paired"
                !s.connected -> "${s.computer.replaceFirstChar { it.uppercase() }} is away"
                !s.musicOn -> "Music on ${Computer.word} is off"
                else -> "Nothing playing"
            })
            setTextViewText(R.id.subtitle, when {
                !s.paired -> "Open Mac n Droid to pair"
                !s.connected -> "Open Mac n Droid on ${Computer.your}"
                !s.musicOn -> "Turn it on in Mac n Droid"
                else -> "Music and videos on ${s.computer} show here"
            })
        }
        setOnClickPendingIntent(R.id.music, activity(ctx, MainActivity::class.java, 5))
        val art = s.art
        val showArt = music && art != null
        if (showArt) setImageViewBitmap(R.id.art, art)
        // Three cells wide with the buttons beside it: the title needs the room more than the cover does.
        setViewVisibility(R.id.art_frame, if (music && !wide && !tall) View.GONE else View.VISIBLE)
        setViewPadding(R.id.texts, if (music && !wide && !tall) 4.dp(ctx) else 12.dp(ctx), 0, 0, 0)
        setViewVisibility(R.id.art, if (showArt) View.VISIBLE else View.GONE)
        setViewVisibility(R.id.art_placeholder, if (showArt) View.GONE else View.VISIBLE)
        // Not playing: the logo instead of a music note says this is about sharing.
        setImageViewResource(R.id.art_placeholder, if (music) R.drawable.ic_w_music else R.drawable.ic_stat_logo)
        buttons(ctx, this, s, open = wide)
    }

    private fun statusTitle(s: State) = when {
        !s.paired -> "Not paired"
        s.paused -> "Sharing paused"
        s.connected -> "Sharing on"
        else -> "Away"
    }

    private fun Int.dp(ctx: Context) = (this * ctx.resources.displayMetrics.density).toInt()

    /** An icon's colour, changed after the layout is made. */
    private fun tint(rv: RemoteViews, id: Int, color: Int) {
        if (Build.VERSION.SDK_INT >= 31) rv.setColorStateList(id, "setImageTintList", color)
    }

    /** Album art small enough for a widget (they have a tight memory limit), square with rounded corners. */
    private fun thumb(b: Bitmap): Bitmap? = runCatching {
        val size = 144
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(out)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG)
        val r = size * 14f / 44f   // the same corners as the placeholder (14dp on 44dp)
        c.drawRoundRect(0f, 0f, size.toFloat(), size.toFloat(), r, r, paint)
        paint.xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SRC_IN)
        val side = minOf(b.width, b.height)
        val src = android.graphics.Rect((b.width - side) / 2, (b.height - side) / 2, (b.width + side) / 2, (b.height + side) / 2)
        c.drawBitmap(b, src, android.graphics.Rect(0, 0, size, size), paint)
        out
    }.getOrNull()

    // MARK: actions

    const val ACTION_TOGGLE_PAUSE = "app.macndroid.widget.TOGGLE_PAUSE"
    const val ACTION_MUSIC = "app.macndroid.widget.MUSIC"
    const val ACTION_PLAY_HERE = "app.macndroid.widget.PLAY_HERE"
    const val ACTION_TOGGLE_NOTIFS = "app.macndroid.widget.TOGGLE_NOTIFS"

    private fun action(ctx: Context, what: String, cmd: String = ""): PendingIntent {
        val i = Intent(ctx, WidgetActionReceiver::class.java).setAction(what).putExtra("cmd", cmd)
        return PendingIntent.getBroadcast(ctx, (what + cmd).hashCode(), i,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun activity(ctx: Context, c: Class<*>, code: Int): PendingIntent =
        PendingIntent.getActivity(ctx, 900 + code, Intent(ctx, c).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    fun handle(ctx: Context, intent: Intent) {
        when (intent.action) {
            ACTION_TOGGLE_PAUSE -> if (Pause.active) Pause.resume(ctx) else Pause.pause(ctx, null)
            ACTION_MUSIC -> intent.getStringExtra("cmd")?.takeIf { it.isNotEmpty() }?.let(MacMusic::command)
            ACTION_PLAY_HERE -> Link.post(JSONObject().put("t", "play_on_phone"))
            ACTION_TOGGLE_NOTIFS -> {
                val on = !Prefs.mirrorNotifications.value
                Prefs.setMirrorNotifications(on)
                if (on) app.macndroid.service.NotificationMirror.instance?.syncAll()
            }
        }
        refresh(ctx)
    }

    // MARK: screenshot tests

    /** Tests only: the computer's music to show. */
    @Volatile internal var previewTrack: MacMusic.Track? = null

    /** Tests only: build the layout for this size (dp) instead of the responsive set. */
    @Volatile private var preview: Pair<Float, Float>? = null

    internal fun previewViews(ctx: Context, w: Float, h: Float): RemoteViews {
        preview = w to h
        try { return build(ctx) } finally { preview = null }
    }
}

/** The widget's buttons (pause, music, Play on phone). */
class WidgetActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = Widgets.handle(context, intent)
}

/** The home-screen widget: drawn when added, resized or asked to. */
class MacNDroidWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = Widgets.refresh(context)
    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) =
        Widgets.refresh(context)
}
