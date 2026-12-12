package com.cardforge.audio

import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.snapshots.Snapshot
import com.cardforge.data.AppSettings
import com.cardforge.game.BoardSignalKind
import com.cardforge.game.CardInstance
import com.cardforge.game.GameEngine
import com.cardforge.game.GameState
import com.cardforge.game.Interaction
import com.cardforge.model.Phase
import com.cardforge.game.PlayerState
import com.cardforge.model.ActivationLocation
import com.cardforge.model.ActivationMode
import com.cardforge.model.CardDef
import com.cardforge.model.CardKind
import com.cardforge.model.DrawAction
import com.cardforge.model.EffectClause
import com.cardforge.model.EffectText
import com.cardforge.model.EffectTiming
import com.cardforge.model.MasterData
import com.cardforge.model.PlayerRef
import com.cardforge.model.newId
import com.cardforge.ui.DuelFx
import com.cardforge.ui.Feedback
import com.cardforge.ui.SoundOutput
import com.cardforge.ui.signalPeaked
import com.cardforge.ui.signalStarted
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertTrue
import org.junit.Test

private class SayYes : Interaction {
    override suspend fun chooseCards(
        playerIndex: Int,
        prompt: String,
        candidates: List<CardInstance>,
        min: Int,
        max: Int
    ): List<CardInstance> = candidates.take(max.coerceAtLeast(min).coerceAtLeast(1))

    override suspend fun chooseZone(playerIndex: Int, prompt: String, freeZones: List<Int>) = freeZones.firstOrNull()
    override suspend fun confirm(playerIndex: Int, prompt: String) = true
    override suspend fun chooseOption(playerIndex: Int, prompt: String, options: List<String>) = 0
}

/**
 * 攻撃が「当たる」音と振動（攻撃の山場）が、その戦闘のダメージより先に出ること。
 *
 * 合図が溜まっていると、次の合図までの間を詰めて追いつく。以前は、その詰めた間が攻撃の山場
 * （攻撃の長さの 0.4）より短くなり、ダメージの音・振動・LP の演出が、攻撃が当たる前に始まっていた。
 * 「破壊されたとき」の効果を持つモンスターを倒すだけで、ATTACK・DAMAGE・DESTROYED・ACTIVATED・DRAW が
 * 一度に積まれるので、ふつうの対戦で起きる。
 *
 * 本物の演出の順番待ち（[DuelFx]）、音と振動の割り当て、音の間引きを、16ms ごとに手で進めるコマの時計で動かす。
 * （査読 r6 の再現テストを元にしたもの）
 */
class CueOrderTest {

    /** 本物のエンジンで、2000 の攻撃力で「破壊されたとき 1枚ドロー」を持つ 1500 のモンスターを攻撃する。 */
    private fun battle(): GameState = runBlocking {
        val state = GameState(listOf(PlayerState(0, "A"), PlayerState(1, "B")), MasterData())
        state.turnPlayerIndex = 0
        state.turn = 3
        state.phase = Phase.BATTLE
        val engine = GameEngine(state, SayYes())
        val attacker = CardInstance(newId(), CardDef(id = newId(), name = "攻め手", kind = CardKind.MONSTER, atk = 2000, def = 1000))
        attacker.summonedOnTurn = 1
        val defender = CardInstance(
            newId(),
            CardDef(
                id = newId(), name = "置き土産", kind = CardKind.MONSTER, atk = 1500, def = 1000,
                effect = EffectText(
                    locations = listOf(ActivationLocation.FIELD, ActivationLocation.GRAVEYARD),
                    clauses = listOf(
                        EffectClause(
                            timing = EffectTiming.ON_DESTROYED,
                            mode = ActivationMode.MANDATORY,
                            actions = listOf(DrawAction(PlayerRef.SELF))
                        )
                    )
                )
            )
        )
        state.players[0].monsterZones[0] = attacker
        state.players[1].monsterZones[0] = defender
        repeat(3) { state.players[1].deck.add(CardInstance(newId(), CardDef(id = newId(), name = "山札", kind = CardKind.MONSTER))) }
        state.signals.clear()
        engine.declareAttack(attacker, defender)
        state
    }

    /** 積まれた合図を演出の順番待ちで流し、「時刻 種類 名前」の記録を返す。 */
    private fun play(state: GameState, speed: Float, frames: Int = 250): List<String> = runBlocking {
        val fx = DuelFx(state)
        fx.speed = speed
        val clock = BroadcastFrameClock()
        val log = ArrayList<String>()
        var now = 0L
        val limiter = SoundLimiter { now }
        val out = object : SoundOutput {
            override fun prepare() {}
            override fun play(sfx: Sfx, volume: Float, rate: Float, limited: Boolean): Boolean {
                val p = limiter.request(sfx)
                log += "$now ${if (p == null) "drop" else "sound"} ${sfx.name}"
                return p != null
            }
            override val preparing: Boolean get() = false
        }
        val feedback = Feedback(out, { c: Int -> log += "$now haptic $c"; Unit }, { AppSettings() }, { now })
        val job = launch(clock) {
            fx.run(
                onStart = { log += "$now start ${it.kind}"; feedback.signalStarted(it, 0) },
                onCue = { log += "$now cue ${it.kind}"; feedback.signalPeaked(it) }
            )
        }
        repeat(frames) {
            repeat(6) { yield() }
            now += 16
            clock.sendFrame(now * 1_000_000)
            repeat(6) { yield() }
            Snapshot.sendApplyNotifications()
        }
        job.cancel()
        log
    }

    private fun timeOf(log: List<String>, what: String): Long? =
        log.firstOrNull { it.endsWith(what) }?.substringBefore(' ')?.toLong()

    @Test
    fun `the hit of a real battle is heard before its damage at every speed`() {
        val failures = ArrayList<String>()
        for (speed in listOf(1f, 1.6f, 2.5f)) {
            val state = battle()
            val kinds = state.signals.map { it.kind }
            // 攻撃の宣言、当たった瞬間（STRIKE。当たる音はここで鳴る）、ダメージ、破壊の順。
            assertTrue(
                "the engine queued $kinds",
                kinds.take(4) == listOf(
                    BoardSignalKind.ATTACK, BoardSignalKind.STRIKE, BoardSignalKind.DAMAGE, BoardSignalKind.DESTROYED
                )
            )
            val log = play(state, speed)
            val hit = log.indexOfFirst { it.endsWith("sound ATTACK_HIT") }
            val damage = log.indexOfFirst { it.endsWith("sound DAMAGE") || it.endsWith("sound DAMAGE_BIG") }
            val damageStart = log.indexOfFirst { it.endsWith("start DAMAGE") }
            if (hit < 0 || damage < 0 || damage < hit || damageStart < hit) {
                failures += "speed $speed: " + log.joinToString(" | ")
            }
        }
        assertTrue("the battle damage came before the attack landed:\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun `the next effect never starts before the cue of the one before it, however long the queue`() {
        val failures = ArrayList<String>()
        for (speed in listOf(1f, 1.6f, 2.5f)) {
            for (extra in listOf(0, 2, 6)) {
                val state = GameState(listOf(PlayerState(0, "A"), PlayerState(1, "B")))
                state.signal(BoardSignalKind.ATTACK, "a", playerIndex = 0)
                state.signal(BoardSignalKind.DAMAGE, "d", playerIndex = 1, amount = 500, lifeBefore = 8000)
                state.signal(BoardSignalKind.DESTROYED, "x", playerIndex = 1)
                repeat(extra) { state.signal(BoardSignalKind.DRAW, "t", playerIndex = 1, amount = 1) }
                val log = play(state, speed)
                val hit = timeOf(log, "cue ATTACK")
                val damage = timeOf(log, "start DAMAGE")
                if (hit == null || damage == null || damage <= hit) {
                    failures += "speed $speed, ${2 + extra} queued behind the attack: hit at $hit ms, damage at $damage ms"
                }
            }
        }
        assertTrue("an effect started before the attack landed:\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun `a summon still lands before the next effect starts`() {
        // 召喚の山場（降り始め）も同じ決まり。続けざまに召喚されても、次は前のカードが降りてから。
        for (speed in listOf(1f, 2.5f)) {
            val state = GameState(listOf(PlayerState(0, "A"), PlayerState(1, "B")))
            repeat(9) { state.signal(BoardSignalKind.SUMMONED, "s$it", playerIndex = 0) }
            val log = play(state, speed, frames = 400)
            val starts = log.filter { it.endsWith("start SUMMONED") }.map { it.substringBefore(' ').toLong() }
            val cues = log.filter { it.endsWith("cue SUMMONED") }.map { it.substringBefore(' ').toLong() }
            assertTrue("speed $speed: $log", starts.size == 9 && cues.size == 9)
            for (i in 0 until 8) {
                assertTrue("speed $speed: summon ${i + 2} started at ${starts[i + 1]} before cue ${i + 1} at ${cues[i]}", starts[i + 1] > cues[i])
            }
        }
    }
}
