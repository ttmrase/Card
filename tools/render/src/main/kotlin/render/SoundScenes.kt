package render

import android.content.Context
import android.media.SfxLog
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import com.cardforge.audio.Sfx
import com.cardforge.data.LibraryRepository
import com.cardforge.ui.Feedback
import com.cardforge.ui.LocalFeedback
import com.cardforge.ui.SoundEngine
import java.io.File

/**
 * 効果音・振動の場面。ハーネスは音を鳴らせないので、SoundPool と View の置き換えが
 * 「いつ・どの音（振動）を出したか」を [SfxLog] に記録し、それを場面の最後に印字する。
 * 書き方は Scenes.kt と README を参照。
 */
object SoundScenes {

    /**
     * 本物の SoundEngine（合成 → キャッシュに WAV → 置き換えの SoundPool に読み込み）。
     * 場面を始める前（画面を組み立てる外）で一度触って、用意を済ませておくこと。
     * 画面の組み立ての中からは、裏のスレッドの進み具合が見えず、待ちが終わらない。
     */
    private val engine: SoundEngine by lazy {
        System.setProperty("cardforge.cache", File("cache-sound").absolutePath)
        SoundEngine(Context()).also { e ->
            e.prepare()
            // 合成と読み込みは裏のスレッド。終わるまで待つ（実機では待たずに、用意できた音から鳴る）。
            val start = System.currentTimeMillis()
            while (e.preparing && System.currentTimeMillis() - start < 30_000) Thread.sleep(50)
            println("SFXLOG engine ready in ${System.currentTimeMillis() - start} ms")
        }
    }

    /**
     * 本物と同じ経路で音と振動が出るようにして [content] を置く。
     * 記録の時刻は、画面のコマの時刻に合わせて進める。
     */
    @Composable
    fun WithFeedback(repo: LibraryRepository, content: @Composable () -> Unit) {
        val feedback = remember { Feedback(engine, android.view.View()) { repo.settings } }
        LaunchedEffect(Unit) {
            while (true) withFrameMillis { SfxLog.now = it }
        }
        CompositionLocalProvider(LocalFeedback provides feedback) { content() }
    }

    private fun dump(title: String) {
        println("SFXLOG $title")
        SfxLog.snapshot().forEach { println("SFX  $it") }
    }

    fun all(): Map<String, () -> Unit> = linkedMapOf(
        // 35 音すべてが合成され、キャッシュに書かれ、読み込まれ、鳴らせることを見る。
        "snd-bank" to {
            engine
            val repo = freshRepository()
            var feedback: Feedback? = null
            scene("snd-bank", {
                WithFeedback(repo) {
                    feedback = LocalFeedback.current
                    Box(Modifier.fillMaxSize()) { Text("snd-bank") }
                }
            }) {
                advance(100)
                SfxLog.reset()
                val played = Sfx.entries.count { sfx ->
                    advance(16)
                    feedback!!.preview(sfx)
                }
                val dir = File(System.getProperty("cardforge.cache")).listFiles()?.firstOrNull { it.name.startsWith("sfx-v") }
                val files = dir?.listFiles()?.filter { it.name.endsWith(".wav") }.orEmpty()
                println("SFXLOG snd-bank: played $played of ${Sfx.entries.size}; cache ${dir?.name}: ${files.size} wav, ${files.sumOf { it.length() } / 1024} KB, leftovers ${dir?.listFiles()?.count { !it.name.endsWith(".wav") }}")
                dump("snd-bank (every sound once, limiter bypassed)")
            }
        }
    )
}
