package com.cardforge

import com.cardforge.TestBoard.continuous
import com.cardforge.TestBoard.defense
import com.cardforge.TestBoard.itself
import com.cardforge.TestBoard.monster
import com.cardforge.TestBoard.monsters
import com.cardforge.TestBoard.setFaceDown
import com.cardforge.TestBoard.spell
import com.cardforge.data.DefaultData
import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/**
 * 攻撃の見通し（duel-ux-05）。「この相手を攻撃したら、誰も応答しなければどうなるか」が、
 * そのあと実際に攻撃したときのエンジンの処理と同じになること。裏側の相手の中身は漏らさないこと。
 */
class AttackPreviewTest {

    // --- 手で組んだ盤面 -------------------------------------------------------

    /** 見通しを取り、誰も応答しないまま実際に攻撃して、当たった瞬間の結果と比べる。 */
    private fun previewThenAttack(
        state: GameState,
        engine: GameEngine,
        attacker: CardInstance,
        target: CardInstance?
    ): Pair<AttackPreview, BoardSignal?> {
        val preview = engine.previewAttack(attacker, target)
        val recorder = SignalRecorder()
        state.listener = recorder
        runBlocking { engine.declareAttack(attacker, target) }
        state.listener = null
        val strike = recorder.signals.singleOrNull { it.kind == BoardSignalKind.STRIKE }
        if (preview is AttackPreview.Battle) assertEquals(preview.result, strike?.battle)
        else assertEquals("戦闘にならないなら当たらない", null, strike)
        return preview to strike
    }

    @Test
    fun `a stronger attacker destroys an attack position monster and deals the difference`() {
        val (state, engine) = TestBoard.game()
        val dragon = monster("竜", atk = 1800)
        val guard = monster("門番", atk = 1500)
        state.players[0].monsterZones[0] = dragon
        state.players[1].monsterZones[0] = guard

        val (preview, _) = previewThenAttack(state, engine, dragon, guard)

        preview as AttackPreview.Battle
        assertEquals(BattleOutcome.ATTACKER_WINS, preview.result.outcome)
        assertEquals(listOf(guard), preview.result.destroyed)
        assertEquals(300, preview.result.damage)
        assertEquals(1, preview.result.damagedPlayer)
        assertFalse(preview.lethal)
        assertEquals("「門番」が破壊される。Bに300ダメージ。", preview.text)
        assertEquals(7700, state.players[1].life)
    }

    @Test
    fun `a defense position monster with more defense blocks and the attacker's player takes the difference`() {
        val (state, engine) = TestBoard.game()
        val dragon = monster("竜", atk = 1800)
        val wall = defense(monster("壁", atk = 0, def = 2000))
        state.players[0].monsterZones[0] = dragon
        state.players[1].monsterZones[0] = wall

        val (preview, _) = previewThenAttack(state, engine, dragon, wall)

        preview as AttackPreview.Battle
        assertEquals(BattleOutcome.BLOCKED, preview.result.outcome)
        assertEquals("どちらも破壊されない。Aに200ダメージ。", preview.text)
        assertEquals(7800, state.players[0].life)
    }

    @Test
    fun `equal attack destroys both and a tie with defense changes nothing`() {
        val (state, engine) = TestBoard.game()
        val a = monster("甲", atk = 1500)
        val b = monster("乙", atk = 1500)
        val a2 = monster("丙", atk = 1000)
        val wall = defense(monster("壁", def = 1000))
        state.players[0].monsterZones[0] = a
        state.players[0].monsterZones[1] = a2
        state.players[1].monsterZones[0] = b
        state.players[1].monsterZones[1] = wall

        val tie = engine.previewAttack(a2, wall) as AttackPreview.Battle
        assertEquals(BattleOutcome.STANDOFF, tie.result.outcome)
        assertEquals("どちらも破壊されない。ダメージは無い。", tie.text)

        val (both, _) = previewThenAttack(state, engine, a, b)
        both as AttackPreview.Battle
        assertEquals(BattleOutcome.BOTH_DESTROYED, both.result.outcome)
        assertEquals("「乙」と「甲」が破壊される。ダメージは無い。", both.text)
        assertTrue(state.players[0].graveyard.contains(a) && state.players[1].graveyard.contains(b))
    }

    @Test
    fun `a battle protection keeps the loser on the field and the preview says so`() {
        val (state, engine) = TestBoard.game()
        val dragon = monster("竜", atk = 1800)
        val guard = monster("門番", atk = 1500)
        val banner = spell(
            "守りの旗", continuous(GrantProtectionAction(monsters(PlayerRef.SELF), ProtectionKind.BATTLE_DESTRUCTION))
        )
        state.players[0].monsterZones[0] = dragon
        state.players[1].monsterZones[0] = guard
        state.players[1].spellTrapZones[0] = banner

        val (preview, _) = previewThenAttack(state, engine, dragon, guard)

        preview as AttackPreview.Battle
        assertEquals(emptyList<CardInstance>(), preview.result.destroyed)
        assertEquals(listOf(guard), preview.result.survived)
        assertEquals("「門番」は戦闘では破壊されない。Bに300ダメージ。", preview.text)
        assertSame(guard, state.players[1].monsterZones[0])
    }

    @Test
    fun `a rule against taking battle damage brings the damage to zero`() {
        val (state, engine) = TestBoard.game()
        val dragon = monster("竜", atk = 1800)
        val fog = spell("霧", continuous(RestrictAction(PlayerRef.SELF, RestrictionKind.TAKE_BATTLE_DAMAGE)))
        state.players[0].monsterZones[0] = dragon
        state.players[1].spellTrapZones[0] = fog

        val (preview, _) = previewThenAttack(state, engine, dragon, null)

        preview as AttackPreview.Battle
        assertEquals(BattleOutcome.DIRECT, preview.result.outcome)
        assertEquals(0, preview.result.damage)
        assertTrue(preview.result.damagePrevented)
        assertEquals("戦闘ダメージは0になる（制限による）。", preview.text)
        assertEquals(8000, state.players[1].life)
    }

    @Test
    fun `a face-down defender is counted after it turns face-up, with its own continuous effect`() {
        val (state, engine) = TestBoard.game()
        val dragon = monster("竜", atk = 1800)
        // 表になると守備力が1000上がる。裏側の間は働かない。
        val shell = setFaceDown(
            monster("甲羅", def = 1000, effect = continuous(ModifyStatAction(itself, StatKind.DEF, 1000)))
        )
        state.players[0].monsterZones[0] = dragon
        state.players[1].monsterZones[0] = shell
        assertEquals(1000, engine.defOf(shell))

        // B（持ち主）からは中身が見えているので、表になったあとの値で見通す。
        val forOwner = engine.previewAttack(dragon, shell, viewer = 1) as AttackPreview.Battle
        assertEquals(BattleOutcome.BLOCKED, forOwner.result.outcome)
        assertEquals(2000, forOwner.result.defense)
        // 見通しは盤面を変えない。
        assertTrue(shell.faceDown)
        assertEquals(1000, engine.defOf(shell))

        val (preview, _) = previewThenAttack(state, engine, dragon, shell)
        assertEquals(forOwner.result, (preview as AttackPreview.Battle).result)
        assertEquals(7800, state.players[0].life)
    }

    @Test
    fun `a face-down defender the viewer cannot see gives no result and nothing that depends on it`() {
        val (state, engine) = TestBoard.game()
        val dragon = monster("竜", atk = 1800)
        state.players[0].monsterZones[0] = dragon

        // 中身の違う2枚の裏側のカードで、攻撃する側に見せるものが全く同じであること。
        val seen = listOf(
            setFaceDown(monster("甲羅", def = 3000)),
            setFaceDown(monster("紙人形", def = 0, effect = continuous(GrantProtectionAction(itself, ProtectionKind.BATTLE_DESTRUCTION))))
        ).map { card ->
            state.players[1].monsterZones[0] = card
            val preview = engine.previewAttack(dragon, card, viewer = 0)
            assertTrue(preview is AttackPreview.Unknown)
            assertFalse(preview.text.contains(card.card.name))
            preview as AttackPreview.Unknown
            Triple(preview.text, preview.attack, preview.attacker)
        }
        assertEquals(seen[0], seen[1])
        assertEquals("裏側のモンスターなので、結果は分からない。", seen[0].first)

        // 公開されている裏側のカードなら、相手にも見通せる。
        val shown = state.players[1].monsterZones[0]!!
        shown.revealedUntilTurn = state.turn
        assertTrue(engine.previewAttack(dragon, shown, viewer = 0) is AttackPreview.Battle)
    }

    @Test
    fun `the names in the text are the ones the viewer may see`() {
        val (state, engine) = TestBoard.game()
        val dragon = monster("竜", atk = 1800)
        val shell = setFaceDown(monster("甲羅", def = 500))
        state.players[0].monsterZones[0] = dragon
        state.players[1].monsterZones[0] = shell

        assertEquals("「甲羅」が破壊される。ダメージは無い。", engine.previewAttack(dragon, shell, viewer = 1).text)
        assertEquals("「甲羅」が破壊される。ダメージは無い。", engine.previewAttack(dragon, shell).text)
    }

    @Test
    fun `an attack on a monster that cannot be attacked is declared but does nothing`() {
        val (state, engine) = TestBoard.game()
        val dragon = monster("竜", atk = 1800)
        // 「相手はこのカードを攻撃対象にできない」は、攻撃する側に掛かる制限。
        val shy = monster(
            "隠者", effect = continuous(
                RestrictAction(PlayerRef.OPPONENT, RestrictionKind.BE_ATTACKED, filters = listOf(NameFilter("隠者")))
            )
        )
        state.players[0].monsterZones[0] = dragon
        state.players[1].monsterZones[0] = shy

        val (preview, _) = previewThenAttack(state, engine, dragon, shy)

        preview as AttackPreview.NoBattle
        assertEquals("「隠者」は攻撃対象にできない。", preview.text)
        assertTrue("宣言はしたので、もう攻撃できない", dragon.hasAttacked)
        assertEquals(8000, state.players[1].life)
    }

    @Test
    fun `a direct attack needs an empty field or a permission`() {
        val (state, engine) = TestBoard.game()
        val dragon = monster("竜", atk = 1800)
        val guard = monster("門番")
        state.players[0].monsterZones[0] = dragon
        state.players[1].monsterZones[0] = guard

        val blocked = engine.previewAttack(dragon, null)
        assertEquals("相手フィールドにモンスターがいるため直接攻撃はできない。", (blocked as AttackPreview.NoBattle).text)

        state.players[0].permissions.add(PlayPermission(PermissionKind.DIRECT_ATTACK, emptyList(), false, state.turn))
        val (preview, _) = previewThenAttack(state, engine, dragon, null)
        preview as AttackPreview.Battle
        assertEquals(BattleOutcome.DIRECT, preview.result.outcome)
        assertEquals("Bに1800ダメージ。", preview.text)
        assertEquals(6200, state.players[1].life)
    }

    @Test
    fun `a monster that cannot attack gets the engine's reason`() {
        val (state, engine) = TestBoard.game(phase = Phase.MAIN1)
        val dragon = monster("竜", atk = 1800)
        state.players[0].monsterZones[0] = dragon

        val preview = engine.previewAttack(dragon, null)

        preview as AttackPreview.CannotAttack
        assertEquals(engine.whyCannotAttack(dragon), preview.reason)
        assertEquals("攻撃できるのはバトルフェイズ。", preview.text)
    }

    @Test
    fun `a blow that brings the life to zero is lethal`() {
        val (state, engine) = TestBoard.game()
        val dragon = monster("竜", atk = 1800)
        state.players[0].monsterZones[0] = dragon
        state.players[1].life = 1800

        val (preview, _) = previewThenAttack(state, engine, dragon, null)

        preview as AttackPreview.Battle
        assertTrue(preview.lethal)
        assertEquals("Bに1800ダメージ。Bのライフが0になり、決着がつく。", preview.text)
        assertTrue(state.finished)
        assertEquals(0, state.winnerIndex)
    }

    @Test
    fun `an effect that counts the attack declared this turn is applied as the engine applies it`() {
        val (state, engine) = TestBoard.game()
        val dragon = monster("竜", atk = 1500)
        val guard = monster("門番", atk = 1800)
        // 「自分が攻撃宣言したターン、自分のモンスターの攻撃力+500」。宣言してから効き出す。
        val drum = spell(
            "陣太鼓",
            continuous(
                ModifyStatAction(monsters(PlayerRef.SELF), StatKind.ATK, 500),
                conditions = listOf(
                    EventCondition(GameEventType.ATTACK_DECLARED, who = PlayerRef.SELF, window = EventWindow.THIS_TURN)
                )
            )
        )
        state.players[0].monsterZones[0] = dragon
        state.players[0].spellTrapZones[0] = drum
        state.players[1].monsterZones[0] = guard
        assertEquals(1500, engine.atkOf(dragon))

        val (preview, _) = previewThenAttack(state, engine, dragon, guard)

        preview as AttackPreview.Battle
        assertEquals(2000, preview.result.attack)
        assertEquals(BattleOutcome.ATTACKER_WINS, preview.result.outcome)
    }

    @Test
    fun `a preview leaves the board, the log, the signals and this turn's events as they were`() {
        val (state, engine) = TestBoard.game()
        val dragon = monster("竜", atk = 1800)
        val shell = setFaceDown(monster("甲羅", def = 500))
        state.players[0].monsterZones[0] = dragon
        state.players[1].monsterZones[0] = shell
        val board = snapshot(state)
        val log = state.log.size
        val signals = state.signals.size
        val events = state.eventsThisTurn.size

        listOf<CardInstance?>(shell, null).forEach { target ->
            listOf(null, 0, 1).forEach { viewer -> engine.previewAttack(dragon, target, viewer) }
        }

        assertEquals(emptyList<String>(), diff(board, snapshot(state)))
        assertEquals(log, state.log.size)
        assertEquals(signals, state.signals.size)
        assertEquals(events, state.eventsThisTurn.size)
        assertFalse(dragon.hasAttacked)
        assertTrue(shell.faceDown)
    }

    @Test
    fun `previews also work while drawing (read-only snapshot) and while composing (mutable snapshot)`() {
        val (state, engine) = TestBoard.game()
        val dragon = monster("竜", atk = 1800)
        val shell = setFaceDown(monster("甲羅", def = 500))
        state.players[0].monsterZones[0] = dragon
        state.players[1].monsterZones[0] = shell
        val expected = engine.previewAttack(dragon, shell)

        // 描画中のような、読むだけのスナップショットの中。
        val reading = androidx.compose.runtime.snapshots.Snapshot.takeSnapshot()
        val whileDrawing = try {
            reading.enter { engine.previewAttack(dragon, shell) to engine.endTurnCheck(state.players[0]) }
        } finally {
            reading.dispose()
        }
        assertEquals(expected, whileDrawing.first)
        assertEquals(listOf(dragon), whileDrawing.second.attackers)

        // 画面を組み立てる最中のような、書き込めるスナップショットの中。反映しても盤面は変わらない。
        val composing = androidx.compose.runtime.snapshots.Snapshot.takeMutableSnapshot()
        val whileComposing = try {
            composing.enter { engine.previewAttack(dragon, shell) }.also { composing.apply().check() }
        } finally {
            composing.dispose()
        }
        assertEquals(expected, whileComposing)
        assertTrue(shell.faceDown)
        assertFalse(dragon.hasAttacked)
        assertEquals(Phase.BATTLE, state.phase)
    }

    // --- 種を決めた自己対戦 ---------------------------------------------------

    private class Tally {
        var compared = 0
        var unknown = 0
        var interrupted = 0
        val problems = mutableListOf<String>()
    }

    /**
     * 種を決めた自己対戦を打ち、攻撃の手を選んだら、その瞬間の全ての組み合わせ（攻撃するモンスター × 相手）を見通す。
     * 選んだ攻撃は誰も応答しないまま実際に行い、見通しと比べる。
     */
    private fun playAndCompare(seed: Long, library: Library, deck: Deck, maxTurns: Int, tally: Tally) {
        val (lib, deckA, deckB) = twoSided(library, deck)
        val rng = Random(seed)
        val state = GameSetup.build(lib, deckA, "A", deckB, "B", firstPlayer = rng.nextInt(2), random = kotlin.random.Random(seed))
        val gate = DecliningGate(RandomAnswers(rng))
        val engine = GameEngine(state, gate, kotlin.random.Random(seed * 31 + 7))
        val recorder = SignalRecorder()
        state.listener = recorder

        runBlocking {
            var actions = 0
            while (!state.finished && state.turn <= maxTurns && actions++ < maxTurns * 40) {
                val me = state.turnPlayer
                val attacks = mutableListOf<Pair<CardInstance, CardInstance?>>()
                me.monsters.filter { engine.canAttack(it) }.forEach { a ->
                    engine.attackTargets().forEach { t -> attacks += a to t }
                    // 直接攻撃は、できないときも宣言だけはできる（見通しは「戦闘にならない」）。
                    attacks += a to null
                }
                if (attacks.isNotEmpty() && rng.nextInt(3) > 0) {
                    // 全ての組み合わせを、3人の見る人で見通しておく（盤面を変えないことも確かめる）。
                    val before = snapshot(state)
                    val previews = attacks.associateWith { (a, t) ->
                        Triple(engine.previewAttack(a, t), engine.previewAttack(a, t, 0), engine.previewAttack(a, t, 1))
                    }
                    diff(before, snapshot(state)).takeIf { it.isNotEmpty() }?.let {
                        tally.problems += "seed $seed T${state.turn}: preview changed the board: $it"
                    }
                    previews.forEach { (pair, p) -> checkViewers(state, pair, p, seed, tally) }

                    val (attacker, target) = attacks[rng.nextInt(attacks.size)]
                    val preview = previews.getValue(attacker to target).first
                    val lives = state.players.map { it.life }
                    val onField = (state.players[0].monsters + state.players[1].monsters).toSet()
                    val mark = recorder.signals.size
                    gate.declining = true
                    engine.declareAttack(attacker, target)
                    gate.declining = false
                    val happened = recorder.signals.drop(mark)
                    if (happened.any { it.kind == BoardSignalKind.ACTIVATED }) {
                        // 攻撃宣言や戦闘ダメージで誘発した強制の効果が割り込んだ。見通しは効果を見込まない。
                        tally.interrupted++
                    } else {
                        compare(state, preview, happened, lives, onField, seed, tally)
                    }
                    continue
                }
                val moves = mutableListOf<suspend () -> Unit>()
                engine.activatableCards(me).forEach { c -> moves += { engine.activateCard(c, me) } }
                me.hand.filter { it.card.kind == CardKind.MONSTER }.forEach { c ->
                    // 戦闘を多く見たいので、召喚は多めに選ぶ。
                    if (engine.canNormalSummon(c, me, false)) repeat(3) { moves += { engine.normalSummon(c, me, false) } }
                    if (engine.canNormalSummon(c, me, true)) moves += { engine.normalSummon(c, me, true) }
                }
                me.hand.filter { engine.canSetSpellTrap(it, me) }.forEach { c -> moves += { engine.setSpellTrap(c, me) } }
                me.monsters.filter { engine.canChangePosition(it, me) }.forEach { c -> moves += { engine.changePosition(c, me) } }
                // フェイズは早めに進める（1ターンの手数を抑えて、多くのターンのバトルフェイズを見る）。
                repeat(maxOf(3, moves.size)) { moves += { engine.advancePhase() } }
                moves += { engine.endTurnImmediately() }
                moves[rng.nextInt(moves.size)]()
            }
        }
        state.listener = null
    }

    /** 見る人ごとの見通し：隠れた相手なら「分からない」、それ以外は隠さない見通しと同じ。 */
    private fun checkViewers(
        state: GameState,
        pair: Pair<CardInstance, CardInstance?>,
        previews: Triple<AttackPreview, AttackPreview, AttackPreview>,
        seed: Long,
        tally: Tally
    ) {
        val (all, forA, forB) = previews
        val target = pair.second
        listOf(0 to forA, 1 to forB).forEach { (viewer, p) ->
            val hidden = target != null && !state.mayKnow(target, viewer)
            when {
                hidden && p !is AttackPreview.Unknown ->
                    tally.problems += "seed $seed: P$viewer got ${p::class.simpleName} for a hidden ${target!!.card.name}"

                hidden -> {
                    tally.unknown++
                    if (p.text.contains(target!!.card.name)) tally.problems += "seed $seed: unknown text names the card"
                }

                p::class != all::class || (p is AttackPreview.Battle && p.result != (all as AttackPreview.Battle).result) ->
                    tally.problems += "seed $seed: P$viewer preview $p differs from $all"
            }
        }
    }

    private fun compare(
        state: GameState,
        preview: AttackPreview,
        happened: List<BoardSignal>,
        lives: List<Int>,
        onField: Set<CardInstance>,
        seed: Long,
        tally: Tally
    ) {
        val where = "seed $seed T${state.turn} ${preview.attacker.card.name}→${preview.defender?.card?.name ?: "直接"}"
        val strikes = happened.filter { it.kind == BoardSignalKind.STRIKE }
        val left = onField.filter { c -> state.players.none { p -> p.monsters.any { it === c } } }
        val lost = state.players.indices.map { lives[it] - state.players[it].life }
        when (preview) {
            is AttackPreview.Battle -> {
                val r = preview.result
                if (strikes.size != 1 || strikes[0].battle != r) tally.problems += "$where: strike ${strikes.map { it.battle }} != $r"
                val expectedLoss = state.players.indices.map { if (it == r.damagedPlayer) r.damage else 0 }
                if (lost != expectedLoss) tally.problems += "$where: life lost $lost, expected $expectedLoss"
                if (preview.lethal != state.finished) tally.problems += "$where: lethal ${preview.lethal} but finished ${state.finished}"
                if (!preview.lethal && left.toSet() != r.destroyed.toSet()) {
                    tally.problems += "$where: left the field ${left.map { it.card.name }}, expected ${r.destroyed.map { it.card.name }}"
                }
            }

            is AttackPreview.NoBattle -> {
                if (strikes.isNotEmpty()) tally.problems += "$where: no battle expected, got a strike"
                if (lost.any { it != 0 } || left.isNotEmpty()) tally.problems += "$where: no battle expected, got $lost / $left"
            }

            else -> tally.problems += "$where: unexpected ${preview::class.simpleName} for a legal attack"
        }
        tally.compared++
    }

    private fun run(seeds: List<Long>, library: Library, deck: Deck, maxTurns: Int): Tally {
        val tally = Tally()
        val started = System.nanoTime()
        seeds.forEach { playAndCompare(it, library, deck, maxTurns, tally) }
        println(
            "AttackPreviewTest: compared ${tally.compared} attacks, ${tally.unknown} hidden previews, " +
                "${tally.interrupted} interrupted, ${(System.nanoTime() - started) / 1_000_000} ms"
        )
        assertTrue("見通しと実際が食い違った:\n" + tally.problems.take(30).joinToString("\n"), tally.problems.isEmpty())
        return tally
    }

    @Test
    fun `the preview is what the attack does when nobody responds, starter deck`() {
        val library = DefaultData.seed()
        val tally = run(listOf(17L, 97L, 29L, 55L, 7L, 123L), library, library.decks.first(), maxTurns = 14)
        assertTrue("比べた攻撃が少なすぎる: ${tally.compared}", tally.compared >= 20)
        assertTrue("裏側の相手を見通した数が少なすぎる: ${tally.unknown}", tally.unknown >= 3)
    }

    @Test
    fun `the preview is what the attack does when nobody responds, stress cards`() {
        val (library, deck) = StressLibrary.build()
        val tally = run(listOf(8L, 23L, 31L, 42L, 64L, 5L), library, deck, maxTurns = 14)
        assertTrue("比べた攻撃が少なすぎる: ${tally.compared}", tally.compared >= 15)
    }
}
