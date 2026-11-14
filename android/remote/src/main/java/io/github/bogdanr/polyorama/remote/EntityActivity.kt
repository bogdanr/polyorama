package io.github.bogdanr.polyorama.remote

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import io.github.bogdanr.polyorama.agent.entity.Entity
import io.github.bogdanr.polyorama.agent.entity.EntityHost
import io.github.bogdanr.polyorama.agent.entity.EntityModels
import io.github.bogdanr.polyorama.agent.entity.EntityStage
import io.github.bogdanr.polyorama.agent.scene.SceneHost
import io.github.bogdanr.polyorama.core.entity.EntityAvatar
import io.github.bogdanr.polyorama.core.entity.EntityState
import io.github.bogdanr.polyorama.remote.ui.Glyph
import io.github.bogdanr.polyorama.remote.ui.K
import io.github.bogdanr.polyorama.remote.ui.T
import org.json.JSONObject

/**
 * The entity on the phone (plan phone-ui v5 round 2, owner 2026-11-07): the same entity as on the
 * walls ([Entity], [EntityStage] from :scenes), summoned onto the phone's own screen and listening
 * on the phone's microphone. It reaches fono the way a wall does (the room's `fono_url` when this
 * phone has a key, else fono found on the LAN over Wyoming, the Home Assistant add-on). It leaves
 * when the conversation ends, when it is sent away, or with the close button.
 */
class EntityActivity : Activity() {
    override fun dispatchKeyEvent(e: android.view.KeyEvent): Boolean = RoomKeys.volume(this, e, own = false) || super.dispatchKeyEvent(e)

    companion object {
        const val AVATAR = "avatar"; const val ASK = "ask"
        private const val MIC_REQUEST = 42

        fun intent(ctx: Context, avatar: String?, ask: String?) = Intent(ctx, EntityActivity::class.java)
            .putExtra(AVATAR, avatar).putExtra(ASK, ask)

        /** One entity per phone process (its fono finder runs for the app's life, like a wall's). */
        @Volatile private var entity: Entity? = null
        private val settings = java.util.concurrent.ConcurrentHashMap<String, String>()
        @Volatile private var modelsStarted = false
        @Volatile private var wantedPack: String? = null

        private fun entityFor(ctx: Context): Entity = entity ?: synchronized(this) {
            entity ?: Entity(ctx.applicationContext, PhoneEntityHost(ctx.applicationContext)).also { entity = it }
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var stage: FrameLayout
    private var started = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Net.keepIn(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.decorView.setBackgroundColor(Color.BLACK)
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        // A wall's 16:9 picture inside the phone's screen: the avatar is drawn for 1280x720.
        stage = object : FrameLayout(this) {
            override fun onMeasure(wSpec: Int, hSpec: Int) {
                val w = MeasureSpec.getSize(wSpec); val h = MeasureSpec.getSize(hSpec)
                var sw = w; var sh = w * 9 / 16
                if (sh > h) { sh = h; sw = h * 16 / 9 }
                super.onMeasure(MeasureSpec.makeMeasureSpec(sw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(sh, MeasureSpec.EXACTLY))
            }
        }
        root.addView(stage, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER))
        root.addView(K.iconButton(this, Glyph.CLOSE, getString(R.string.player_close), T.TEXT, T.alpha(Color.BLACK, 0.55f)) { sendAway() },
            FrameLayout.LayoutParams(T.dp(this, 48f), T.dp(this, 48f), Gravity.TOP or Gravity.START).apply {
                leftMargin = T.dp(this@EntityActivity, 20f); topMargin = T.dp(this@EntityActivity, 16f)
            })
        setContentView(root)
        immersive()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) prepare()
        else requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), MIC_REQUEST)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        // Without the microphone it can still answer a typed question; it listens to nothing else.
        if (requestCode == MIC_REQUEST) prepare()
    }

    /** The room's settings from a wall (fono's address, the avatar, the time zone), then the summon. */
    private fun prepare() {
        SceneHost.current = PhoneSceneHost
        Net.getKept("/api/entity") { r -> remember(r); summon() }
    }

    private fun remember(r: JSONObject?) {
        if (r == null) return
        r.optString("fono_url").takeIf { it.isNotEmpty() && it != "null" }?.let { settings[Entity.SETTING] = it }
        r.optString("avatar").takeIf { it.isNotEmpty() }?.let { settings[Entity.AVATAR] = it }
        r.optString("tz").takeIf { it.isNotEmpty() && it != "null" }?.let { settings["tz"] = it }
    }

    private fun summon() {
        if (started || isFinishing) return
        started = true
        val chosen = intent.getStringExtra(AVATAR)?.let { EntityAvatar.of(it) } ?: EntityAvatar.of(settings[Entity.AVATAR])
        // A god's model pack downloads once onto the phone (Mercury stands in meanwhile).
        wantedPack = chosen.pack
        if (!modelsStarted) { modelsStarted = true; EntityModels.start(applicationContext) { wantedPack } }
        chosen.pack?.let { EntityModels.ensure(it) }
        EntityStage.container = stage
        stage.post {
            val e = entityFor(this)
            if (!e.start(intent.getStringExtra(ASK)?.takeIf { it.isNotBlank() }, "phone", chosen)) { e.stop(); finish(); return@post }
            main.postDelayed(watch, 1500)
        }
    }

    /** Gone when the conversation ended and the avatar has left the stage. */
    private val watch = object : Runnable {
        override fun run() {
            val e = entity
            if (e == null || (!e.active && (EntityStage.state == EntityState.HIDDEN))) { finish(); return }
            main.postDelayed(this, 500)
        }
    }

    private fun sendAway() { entity?.stop(); main.postDelayed({ finish() }, 900) }

    override fun onBackPressed() = sendAway()

    override fun onDestroy() {
        super.onDestroy()
        main.removeCallbacksAndMessages(null)
        if (isFinishing) entity?.stop()
        if (EntityStage.container === stage) EntityStage.container = null
    }

    private fun immersive() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let {
                it.hide(WindowInsets.Type.systemBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }
    }

    /** The phone as the entity's device: the room's settings, the phone's microphone. */
    private class PhoneEntityHost(private val ctx: Context) : EntityHost {
        override fun setting(key: String): String? = settings[key]
        override val deviceId: String get() = "phone-" + (android.provider.Settings.Secure.getString(ctx.contentResolver,
            android.provider.Settings.Secure.ANDROID_ID) ?: "x").take(8)

        @android.annotation.SuppressLint("MissingPermission")
        override fun openMic(sink: (ShortArray, Int) -> Unit, from: (String) -> Unit): AutoCloseable {
            if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                from("none"); return AutoCloseable {}
            }
            val rate = Entity.RATE
            val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            // VOICE_RECOGNITION: the phone's own noise suppression tuned for speech, no AGC pumping
            val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(min, rate / 5 * 2))
            if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); from("none"); return AutoCloseable {} }
            from("phone")
            val on = java.util.concurrent.atomic.AtomicBoolean(true)
            val t = Thread({
                val buf = ShortArray(rate / 50) // 20 ms
                rec.startRecording()
                while (on.get()) {
                    val n = rec.read(buf, 0, buf.size)
                    if (n > 0) sink(buf, n)
                }
                runCatching { rec.stop() }; rec.release()
            }, "entity-phone-mic").apply { isDaemon = true; start() }
            return AutoCloseable { on.set(false); t.join(500) }
        }
    }
}
