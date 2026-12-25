package com.cardforge

import android.content.Context
import android.media.AudioManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import com.cardforge.data.LibraryRepository
import com.cardforge.ui.AppHidden
import com.cardforge.ui.AppRoot
import com.cardforge.ui.Feedback
import com.cardforge.ui.LocalFeedback
import com.cardforge.ui.SoundEngine
import com.cardforge.ui.theme.CardForgeTheme

class MainActivity : ComponentActivity() {

    /** 効果音。この画面と一緒に作り、一緒に片付ける。 */
    private var sounds: SoundEngine? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 音量ボタンが、いつでも効果音（メディア音量）に効くようにする。
        // 指定しないと、音が鳴っていない間は着信音量が変わってしまう。
        volumeControlStream = AudioManager.STREAM_MUSIC

        val repository = repositoryFor(applicationContext)
        val engine = SoundEngine(applicationContext)
        sounds = engine
        // 音を切っている人の端末では、音を作ることも読み込むこともしない。
        if (repository.settings.soundOn) engine.prepare()

        setContent {
            CardForgeTheme {
                val view = LocalView.current
                val feedback = remember(view) { Feedback(engine, view) { repository.settings } }
                CompositionLocalProvider(LocalFeedback provides feedback) {
                    // 保存データを読めなかったときは、AppRoot が先へ進む前に知らせて選んでもらう。
                    // 「アプリを閉じる」なら、何も書き換えずに終わる。
                    AppRoot(repository, onQuit = { finish() })
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        // 裏に回ったら、鳴っている音を止める。
        sounds?.pause()
        // 裏では鍛えない：「CPUを鍛える」が動いていれば、その画面が止める（画面の作り直しのための onStop では知らせない）。
        if (!isChangingConfigurations) AppHidden.fire()
    }

    override fun onDestroy() {
        sounds?.release()
        sounds = null
        super.onDestroy()
    }

    private companion object {
        /**
         * 保存データの係は、アプリが動いている間ずっと同じものを使う。
         * 画面が作り直されるたびに作ると、前の係がまだ書いている最中のファイルを
         * 新しい係が読み、古い内容で上書きしてしまうことがある。
         */
        private var repository: LibraryRepository? = null

        fun repositoryFor(appContext: Context): LibraryRepository =
            repository ?: LibraryRepository(appContext).also {
                it.load()
                repository = it
            }
    }
}
