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
import com.cardforge.game.BoardSignalKind
import com.cardforge.model.Phase
import com.cardforge.ui.DuelConfig
import com.cardforge.ui.DuelController
import com.cardforge.ui.DuelScreen
import com.cardforge.ui.DuelTable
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
        // 場面ごとに画面の時計は 0 から始まるが、端末の時計は巻き戻らない。
        // 前の場面の 10 秒後から続けて、音の間引き（前に鳴らした時刻との比較）が本物と同じに働くようにする。
        val base = remember { SfxLog.now + 10_000 }
        LaunchedEffect(Unit) {
            while (true) withFrameMillis { SfxLog.now = base + it }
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
        },

        // 攻撃 → ダメージ → 破壊。振りかぶる音は始まりに、当たる音と振動は斬撃のコマに出る。
        "snd-attack" to {
            engine
            val repo = freshRepository()
            val c = stagedDuel(repo)
            val s = c.state
            scene("snd-attack", { WithFeedback(repo) { DuelTable(c, repo.library.master, {}, {}) } }) {
                advance(100)
                SfxLog.reset()
                val dragon = s.players[0].monsterZones[1]!!
                val alma = s.players[1].monsterZones[1]!!
                s.phase = Phase.BATTLE
                dragon.hasAttacked = true
                s.players[1].monsterZones[1] = null
                s.players[1].graveyard.add(alma)
                s.players[1].life -= 1400
                s.signal(BoardSignalKind.ATTACK, "「アララギの守護竜」", card = dragon, playerIndex = 0, target = alma)
                s.signal(BoardSignalKind.DAMAGE, "CPU", playerIndex = 1, amount = 1400, lifeBefore = 8000)
                s.signal(BoardSignalKind.DESTROYED, "「機械騎士アルマ」", card = alma, playerIndex = 1)
                // 当たる音が出たコマを撮る（斬撃が見えているはず）。
                var hitShot = false
                repeat(150) {
                    advance(16)
                    if (!hitShot && SfxLog.snapshot().any { "ATTACK_HIT" in it }) {
                        hitShot = true
                        shot("hit-frame")
                    }
                }
                dump("snd-attack (signals: ATTACK, DAMAGE 1400, DESTROYED)")
            }
        },

        // とどめの一撃 → 勝利。大きなダメージの音と強い振動、そのあと勝利の音。
        "snd-lethal" to {
            engine
            val repo = freshRepository()
            val c = stagedDuel(repo)
            val s = c.state
            scene("snd-lethal", { WithFeedback(repo) { DuelTable(c, repo.library.master, {}, {}) } }) {
                advance(100)
                SfxLog.reset()
                s.players[1].life = 0
                s.signal(BoardSignalKind.DAMAGE, "CPU", playerIndex = 1, amount = 2500, lifeBefore = 2500)
                s.finished = true
                s.winnerIndex = 0
                s.addLog("CPUのライフが0になった。勝者: あなた")
                advance(3000)
                shot("victory")
                dump("snd-lethal (lethal DAMAGE 2500, then the result overlay)")
            }
        },

        // 小さなダメージでも、とどめなら大きい方の音。負けたときは敗北の音。
        "snd-defeat" to {
            engine
            val repo = freshRepository()
            val c = stagedDuel(repo)
            val s = c.state
            scene("snd-defeat", { WithFeedback(repo) { DuelTable(c, repo.library.master, {}, {}) } }) {
                advance(100)
                SfxLog.reset()
                s.players[0].life = 0
                s.signal(BoardSignalKind.DAMAGE, "あなた", playerIndex = 0, amount = 300, lifeBefore = 300)
                s.finished = true
                s.winnerIndex = 1
                s.addLog("あなたのライフが0になった。勝者: CPU")
                advance(3000)
                dump("snd-defeat (lethal DAMAGE 300 to the viewer, then the result overlay)")
            }
        },

        // 問い合わせ（手札を捨てる選択）が出た瞬間に、知らせの音と軽い振動。
        "snd-prompt" to {
            engine
            val repo = freshRepository()
            val c = stagedDuel(repo)
            val s = c.state
            scene("snd-prompt", { WithFeedback(repo) { DuelTable(c, repo.library.master, {}, {}) } }) {
                advance(100)
                val me = s.players[0]
                repeat(4) { me.hand.add(me.deck.removeAt(0)) }
                advance(100)
                SfxLog.reset()
                tap("ターン終了")
                var promptShot = false
                repeat(120) {
                    advance(16)
                    if (!promptShot && SfxLog.snapshot().any { "PROMPT" in it }) {
                        promptShot = true
                        shot("prompt-frame")
                    }
                }
                dump("snd-prompt (end turn with ${me.hand.size} cards in hand -> discard prompt)")
            }
        },

        // 出来事が溜まったとき（間を詰めて追いつく経路）に、間引きと音量の調整が働くことを見る。
        "snd-flood" to {
            engine
            val repo = freshRepository()
            val c = stagedDuel(repo)
            val s = c.state
            scene("snd-flood", { WithFeedback(repo) { DuelTable(c, repo.library.master, {}, {}) } }) {
                advance(100)
                SfxLog.reset()
                repeat(6) { s.signal(BoardSignalKind.DRAW, "あなた", playerIndex = 0, amount = 1) }
                val cpu = s.players[1]
                val a = cpu.monsterZones[1]!!
                val b = cpu.monsterZones[3]!!
                val t = cpu.spellTrapZones[2]!!
                cpu.monsterZones[1] = null; cpu.monsterZones[3] = null; cpu.spellTrapZones[2] = null
                cpu.graveyard.addAll(listOf(a, b, t))
                listOf(a, b, t).forEach { s.signal(BoardSignalKind.SENT_TO_GRAVEYARD, "x", card = it, playerIndex = 1) }
                repeat(3) { s.signal(BoardSignalKind.DAMAGE, "CPU", playerIndex = 1, amount = 300, lifeBefore = 8000 - it * 300) }
                advance(5000)
                dump("snd-flood (6 draws, 3 to-graveyard, 3 small damages queued at once)")
            }
        },

        // 本物のエンジンで AI のターンを1つ通す。どの出来事にどの音が付くかの全体像。
        "snd-real" to {
            engine
            val repo = freshRepository()
            val deck = repo.library.decks.first()
            val c = DuelController(repo.library, DuelConfig(deck.id, deck.id, "あなた", "CPU", true, firstPlayer = 0))
            scene("snd-real", { WithFeedback(repo) { DuelTable(c, repo.library.master, {}, {}) } }) {
                SfxLog.reset()
                advance(2500)
                repeat(2) { round ->
                    val before = SfxLog.snapshot().size
                    val t0 = SfxLog.now
                    if (exists("ターン終了")) tap("ターン終了")
                    var guard = 0
                    while (guard++ < 400) {
                        advance(100)
                        if (exists("いいえ")) tap("いいえ")
                        if (exists("発動しない")) tap("発動しない")
                        if (c.state.finished) break
                        if (c.state.turnPlayerIndex == 0 && !c.aiThinking && SfxLog.now - t0 > 1500 && exists("ターン終了")) {
                            advance(1600); break
                        }
                    }
                    val lines = SfxLog.snapshot()
                    println("SFXLOG snd-real round $round: ${lines.size - before} events in ${SfxLog.now - t0} ms")
                    lines.drop(before).forEach { println("SFX  $it") }
                }
            }
        },

        // 音を切ると何も鳴らず（振動は別の設定なので残る）、設定がファイルに残り、次のデュエルでも切れたまま。
        "snd-mute" to {
            engine
            val repo = freshRepository()
            val deck = repo.library.decks.first()
            val cfg = DuelConfig(deck.id, deck.id, "あなた", "CPU", true, firstPlayer = 0)
            scene("snd-mute", { WithFeedback(repo) { DuelScreen(repo, cfg, {}) } }) {
                advance(2500)
                shot("0-on")
                SfxLog.reset()
                tapDesc("効果音を消す")
                advance(200)
                shot("1-muted")
                tap("ターン終了")
                advance(6000)
                val lines = SfxLog.snapshot()
                println("SFXLOG snd-mute: soundOn=${repo.settings.soundOn}; after muting: ${lines.count { "play" in it }} sounds, ${lines.count { "haptic" in it }} haptics")
                Thread.sleep(300)
                val f = File(System.getProperty("cardforge.files"), "settings.json")
                println("SFXLOG settings.json soundOn line = " + (if (f.exists()) f.readLines().firstOrNull { "soundOn" in it }?.trim() else "(missing)"))
                SfxLog.reset()
                tapDesc("効果音を出す")
                advance(300)
                dump("snd-mute (turning sound back on confirms with its own sound)")
            }
        }
    )
}
