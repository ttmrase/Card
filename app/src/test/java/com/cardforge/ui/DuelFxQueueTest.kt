package com.cardforge.ui

import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Rect
import com.cardforge.game.BoardSignalKind
import com.cardforge.game.CardInstance
import com.cardforge.game.FlipCause
import com.cardforge.game.GameState
import com.cardforge.game.NegatedAction
import com.cardforge.game.PlayerState
import com.cardforge.game.StatusKind
import com.cardforge.game.StatusLine
import com.cardforge.model.CardDef
import com.cardforge.model.CardKind
import com.cardforge.model.ZoneType
import com.cardforge.model.newId
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 演出の順番待ち（[DuelFx]）の決まり：いつ次の演出を始めるか、演出の番が来るまで盤面に何を見せておくか、
 * 攻撃の構えがいつ解けるか。画面は出さず、コマの時計を手で 16ms ずつ進めて確かめる。
 */
class DuelFxQueueTest {

    private fun state() = GameState(listOf(PlayerState(0, "A"), PlayerState(1, "B")))

    private fun card(name: String, kind: CardKind = CardKind.MONSTER) =
        CardInstance(newId(), CardDef(id = newId(), name = name, kind = kind, atk = 1000, def = 1000))

    private fun rect(x: Float, y: Float) = Rect(x, y, x + 72f, y + 100f)

    /** 演出を回す道具。[frames] コマ進め、コマごとに [each]（時刻 ms）を呼ぶ。 */
    private class Run(val state: GameState, val fx: DuelFx) {
        val starts = ArrayList<Pair<BoardSignalKind, Long>>()
        var now = 0L

        fun startOf(kind: BoardSignalKind, index: Int = 0): Long =
            starts.filter { it.first == kind }.getOrNull(index)?.second ?: error("no start of $kind #$index in $starts")
    }

    private fun play(
        state: GameState,
        fx: DuelFx = DuelFx(state),
        frames: Int = 200,
        each: (Run) -> Unit = {}
    ): Run = runBlocking {
        val run = Run(state, fx)
        val clock = BroadcastFrameClock()
        val job = launch(clock) { fx.run(onStart = { run.starts += it.kind to run.now }) }
        repeat(frames) {
            repeat(8) { yield() }
            run.now += 16
            clock.sendFrame(run.now * 1_000_000)
            repeat(8) { yield() }
            Snapshot.sendApplyNotifications()
            each(run)
        }
        job.cancel()
        run
    }

    // -- 次の演出までの間 ------------------------------------------------------

    @Test
    fun `the results of a battle start together with the hit`() {
        val s = state()
        val a = card("a")
        val b = card("b")
        s.signal(BoardSignalKind.STRIKE, "x", playerIndex = 0)
        s.signal(BoardSignalKind.DAMAGE, "B", playerIndex = 1, amount = 500, lifeBefore = 8000)
        s.signal(BoardSignalKind.DESTROYED, "a", card = a, playerIndex = 1)
        s.signal(BoardSignalKind.DESTROYED, "b", card = b, playerIndex = 0)
        val run = play(s)
        val strike = run.startOf(BoardSignalKind.STRIKE)
        val damage = run.startOf(BoardSignalKind.DAMAGE)
        val first = run.startOf(BoardSignalKind.DESTROYED, 0)
        val second = run.startOf(BoardSignalKind.DESTROYED, 1)
        assertTrue("damage ${damage - strike} ms after the hit", damage - strike in 60..200)
        // ふつうのダメージのあとの間（320ms）ではなく、当たりのまとまりとして、すぐに砕ける。
        assertTrue("destruction ${first - damage} ms after the damage", first - damage in 16..120)
        assertTrue("the second destruction ${second - first} ms after the first", second - first in 32..160)
    }

    @Test
    fun `damage that is not part of a battle keeps its own gap`() {
        val s = state()
        s.signal(BoardSignalKind.DAMAGE, "B", playerIndex = 1, amount = 500, lifeBefore = 8000)
        s.signal(BoardSignalKind.DESTROYED, "a", card = card("a"), playerIndex = 1)
        val run = play(s)
        val gap = run.startOf(BoardSignalKind.DESTROYED) - run.startOf(BoardSignalKind.DAMAGE)
        assertTrue("was $gap ms", gap >= DuelFx.gapOf(BoardSignalKind.DAMAGE))
    }

    @Test
    fun `the same event on several cards is staggered instead of queued one by one`() {
        val s = state()
        val fx = DuelFx(s)
        repeat(3) { i ->
            val c = card("c$i")
            fx.place(c, rect(100f * i, 300f), faceUp = true, rotated = false)
            s.signal(BoardSignalKind.SENT_TO_GRAVEYARD, "c$i", card = c, playerIndex = 0)
        }
        val run = play(s, fx)
        val t = (0..2).map { run.startOf(BoardSignalKind.SENT_TO_GRAVEYARD, it) }
        assertTrue("starts $t", t[1] - t[0] in 32..140 && t[2] - t[1] in 32..140)
        assertTrue(t[1] - t[0] < DuelFx.gapOf(BoardSignalKind.SENT_TO_GRAVEYARD))
    }

    @Test
    fun `an effect with nowhere to show does not hold the queue`() {
        // デッキの中のカードを対象に取った：照準を出す場所が無い。次の演出を待たせない。
        val hidden = state()
        hidden.signal(BoardSignalKind.TARGETED, "デッキのカード", card = card("deck"), playerIndex = 0)
        hidden.signal(BoardSignalKind.DAMAGE, "B", playerIndex = 1, amount = 100, lifeBefore = 8000)
        val quick = play(hidden)
        val short = quick.startOf(BoardSignalKind.DAMAGE) - quick.startOf(BoardSignalKind.TARGETED)
        assertTrue("was $short ms", short <= 100)

        // 場にあるカードなら、照準を見せる間を置く。
        val shown = state()
        val fx = DuelFx(shown)
        val target = card("field")
        fx.place(target, rect(0f, 300f), faceUp = true, rotated = false)
        shown.signal(BoardSignalKind.TARGETED, "x", card = target, playerIndex = 0)
        shown.signal(BoardSignalKind.DAMAGE, "B", playerIndex = 1, amount = 100, lifeBefore = 8000)
        val slow = play(shown, fx)
        val long = slow.startOf(BoardSignalKind.DAMAGE) - slow.startOf(BoardSignalKind.TARGETED)
        assertTrue("was $long ms", long >= DuelFx.gapOf(BoardSignalKind.TARGETED))
    }

    @Test
    fun `signals queued together wait for the board layout only once`() {
        val s = state()
        // 3つまでなら、溜まったときの「間を詰める」は働かない（間は決めたとおり）。
        repeat(3) { s.signal(BoardSignalKind.RECOVER, "A", playerIndex = 0, amount = 100, lifeBefore = 1000) }
        val run = play(s, frames = 120)
        val t = (0..2).map { run.startOf(BoardSignalKind.RECOVER, it) }
        val gap = DuelFx.gapOf(BoardSignalKind.RECOVER)
        // 2つ目からは、並べ直しを待つ2コマ（32ms）を挟まない。延びるのは、コマの刻みの分（2コマ未満）だけ。
        for (i in 1..2) assertTrue("starts $t", t[i] - t[i - 1] in gap..(gap + 31))
    }

    // -- 演出の番が来るまで、盤面に見せておくもの ------------------------------

    @Test
    fun `arriving cards stay hidden until their effect lands`() {
        val s = state()
        val fx = DuelFx(s)
        val summoned = card("s")
        val added = card("h")
        fx.anchor(Anchor.hand(0), Rect(0f, 700f, 400f, 800f))
        fx.place(summoned, rect(100f, 400f), faceUp = true, rotated = false)
        fx.place(added, rect(200f, 700f), faceUp = true, rotated = false)
        s.signal(BoardSignalKind.SUMMONED, "s", card = summoned, playerIndex = 0)
        s.signal(
            BoardSignalKind.ADDED_TO_HAND, "カード（デッキから）", card = added, playerIndex = 0,
            from = ZoneType.DECK, to = ZoneType.HAND
        )
        assertTrue(fx.isHidden(summoned) && fx.isHidden(added))
        var landedAt = -1L
        var startedAt = -1L
        val run = play(s, fx) { r ->
            val p = fx.playing.firstOrNull { it.signal.kind == BoardSignalKind.ADDED_TO_HAND }
            if (p != null && startedAt < 0) startedAt = r.now
            if (startedAt >= 0 && landedAt < 0 && !fx.isHidden(added)) landedAt = r.now
        }
        assertTrue(run.starts.size == 2 && startedAt >= 0 && landedAt > startedAt)
        // 着くのは演出の終わり近く（[DuelFx.HAND_LAND]）。それまでは手札に出さない。
        val flight = landedAt - startedAt
        val length = DuelFx.durationOf(BoardSignalKind.ADDED_TO_HAND)
        assertTrue("shown after $flight ms of $length", flight >= length * 0.7 && flight <= length + 48)
        assertFalse(fx.isHidden(summoned))
    }

    @Test
    fun `cards drawn together land one after another`() {
        val s = state()
        val fx = DuelFx(s)
        val cards = List(3) { card("d$it") }
        fx.anchor(Anchor.hand(0), Rect(0f, 700f, 400f, 800f))
        fx.anchor(Anchor.deck(0), Rect(300f, 620f, 344f, 664f))
        cards.forEachIndexed { i, c -> fx.place(c, rect(40f + 80f * i, 700f), faceUp = true, rotated = false) }
        s.signal(BoardSignalKind.DRAW, "A", playerIndex = 0, amount = 3, cards = cards)
        val shownAt = LongArray(3) { -1 }
        play(s, fx) { r ->
            cards.forEachIndexed { i, c -> if (shownAt[i] < 0 && !fx.isHidden(c)) shownAt[i] = r.now }
        }
        assertTrue("shown at ${shownAt.toList()}", shownAt[0] > 0 && shownAt[0] < shownAt[1] && shownAt[1] < shownAt[2])
    }

    @Test
    fun `a flipped card keeps its old look on the board until the flip plays`() {
        val s = state()
        val fx = DuelFx(s)
        val c = card("flip")
        // 相手の裏側守備モンスター（見ている人には裏）。
        fx.place(c, rect(100f, 200f), faceUp = false, rotated = true, set = true)
        assertNull("nothing is pending yet", fx.heldLook(c))
        // 表になり、合図が積まれ、盤面は表の見た目で置き直される。
        s.signal(BoardSignalKind.FLIPPED, "「flip」", card = c, playerIndex = 1, flip = FlipCause.FLIP_SUMMON)
        fx.place(c, rect(100f, 200f), faceUp = true, rotated = false)
        val before = fx.heldLook(c)
        assertNotNull(before)
        assertTrue("the board still shows the back, sideways", !before!!.faceUp && before.rotated && before.set)
        var flip: FxPlay? = null
        play(s, fx) { if (flip == null) flip = fx.playing.firstOrNull { it.signal.kind == BoardSignalKind.FLIPPED } }
        assertNull("after the flip the board shows the real look", fx.heldLook(c))
        val p = flip ?: error("the flip did not play")
        assertTrue("from the back", p.from?.faceUp == false && p.from?.set == true)
        assertTrue("to the face", p.after?.faceUp == true && p.after?.set == false)
    }

    @Test
    fun `the ghost of a card flipped by an attack and then destroyed turns face-up when the flip plays`() {
        val s = state()
        val fx = DuelFx(s)
        val c = card("victim")
        fx.place(c, rect(100f, 200f), faceUp = false, rotated = true, set = true)
        // エンジンは、表にして、当てて、破壊するまでを1度に済ませる。盤面の枠は、表の見た目を1度も置かない。
        s.signal(BoardSignalKind.FLIPPED, "「victim」", card = c, playerIndex = 1, flip = FlipCause.ATTACKED)
        s.signal(BoardSignalKind.DESTROYED, "「victim」", card = c, playerIndex = 1)
        assertEquals(listOf(false), fx.ghosts().map { it.second.faceUp })
        var afterFlip: Boolean? = null
        var shards: FxPlay? = null
        play(s, fx) {
            val flipping = fx.playing.any { it.signal.kind == BoardSignalKind.FLIPPED }
            if (flipping && afterFlip == null) afterFlip = fx.ghosts().firstOrNull()?.second?.faceUp
            if (shards == null) shards = fx.playing.firstOrNull { it.signal.kind == BoardSignalKind.DESTROYED }
        }
        assertEquals("the ghost is face-up once the flip has started", true, afterFlip)
        assertTrue("it is destroyed face-up, where it was", shards?.from?.faceUp == true && shards?.from?.rotated == true)
    }

    @Test
    fun `a spell that already left stays on its slot while its activation plays`() {
        val s = state()
        val fx = DuelFx(s)
        val trap = card("trap", CardKind.TRAP)
        // 伏せてあった罠。発動して、処理を終え、合図を出さずに墓地へ行った（もうどの枠にも無い）。
        fx.place(trap, rect(100f, 100f), faceUp = false, rotated = false, set = true)
        s.signal(BoardSignalKind.ACTIVATED, "「trap」", card = trap, playerIndex = 1)
        val ghost = fx.ghosts().singleOrNull()
        assertTrue("shown face-up where it was", ghost?.first === trap && ghost.second.faceUp && !ghost.second.set)
        play(s, fx)
        assertTrue("gone with its effect", fx.ghosts().isEmpty())
    }

    @Test
    fun `a set trap opens when its activation plays, not when the attack it answers starts`() {
        val s = state()
        val fx = DuelFx(s)
        val attacker = card("attacker")
        val trap = card("trap", CardKind.TRAP)
        val done = card("done", CardKind.TRAP)
        fx.place(attacker, rect(100f, 500f), faceUp = true, rotated = false)
        s.players[1].spellTrapZones[0] = trap
        fx.place(trap, rect(100f, 100f), faceUp = false, rotated = false, set = true)
        fx.place(done, rect(200f, 100f), faceUp = false, rotated = false, set = true)
        // 攻撃の宣言に、罠が2枚続けて応じる。2枚目は、もう処理を終えて墓地にある。
        s.signal(BoardSignalKind.ATTACK, "「attacker」", card = attacker, playerIndex = 0)
        s.signal(BoardSignalKind.ACTIVATED, "「trap」", card = trap, playerIndex = 1)
        s.signal(BoardSignalKind.ACTIVATED, "「done」", card = done, playerIndex = 1)
        fx.place(trap, rect(100f, 100f), faceUp = true, rotated = false)
        var openBefore = 0
        var setAfter = 0
        play(s, fx) { r ->
            val opened = r.starts.count { it.first == BoardSignalKind.ACTIVATED }
            val look = fx.heldLook(trap)
            if (opened == 0 && look?.set != true) openBefore++
            if (opened > 0 && look != null) setAfter++
            val ghost = fx.ghosts().firstOrNull { it.first === done }?.second
            // 残像は、次の番になったら表にする（始まるまでの2コマは、並べ直しを待っているだけ）。
            if (opened == 0 && s.signals.first().card !== done && ghost?.set != true) openBefore++
        }
        assertEquals("frames in which a trap was open before its turn", 0, openBefore)
        assertEquals("frames in which the trap stayed set after its activation started", 0, setAfter)
    }

    @Test
    fun `a card played from the hand stays in sight until its flight starts`() {
        val s = state()
        val fx = DuelFx(s)
        val c = card("summoned")
        fx.anchor(Anchor.hand(0), Rect(0f, 700f, 400f, 820f))
        fx.place(c, rect(50f, 710f), faceUp = true, rotated = false)
        s.players[0].monsterZones[0] = c
        s.signal(BoardSignalKind.SUMMONED, "「summoned」", card = c, playerIndex = 0)
        fx.place(c, rect(100f, 500f), faceUp = true, rotated = false)
        var gone = 0
        val run = play(s, fx, frames = 10) { r ->
            val waiting = fx.ghosts().firstOrNull { it.first === c }?.second
            val inSight = waiting != null && waiting.rect.top == 710f && fx.ghostAlpha(c) == 1f
            if (r.starts.isEmpty() && !inSight) gone++
            if (r.starts.isNotEmpty() && waiting != null) gone++
        }
        assertTrue("the summon played", run.starts.isNotEmpty())
        assertEquals("frames in which the card was nowhere, or twice", 0, gone)
    }

    @Test
    fun `a card that waits for an earlier effect does not lie on the hand`() {
        val s = state()
        val fx = DuelFx(s)
        val tribute = card("tribute")
        val c = card("summoned")
        fx.anchor(Anchor.hand(0), Rect(0f, 700f, 400f, 820f))
        fx.place(tribute, rect(200f, 500f), faceUp = true, rotated = false)
        fx.place(c, rect(50f, 710f), faceUp = true, rotated = false)
        s.players[0].monsterZones[0] = c
        // リリースと召喚は、1つの処理で続けて積まれる。手札はすぐに詰めて並べ直す。
        s.signal(BoardSignalKind.SENT_TO_GRAVEYARD, "「tribute」", card = tribute, playerIndex = 0)
        s.signal(BoardSignalKind.SUMMONED, "「summoned」", card = c, playerIndex = 0)
        fx.place(c, rect(100f, 500f), faceUp = true, rotated = false)
        var over = 0
        val run = play(s, fx) { if (fx.ghosts().any { it.first === c }) over++ }
        assertEquals("both played", 2, run.starts.size)
        assertEquals("frames in which the card lay on the closed-up hand", 0, over)

        // 前の演出が済んでいれば、次の召喚は、また飛び始めるまで手札に見えている。
        val next = card("next")
        fx.place(next, rect(50f, 710f), faceUp = true, rotated = false)
        s.players[0].monsterZones[1] = next
        s.signal(BoardSignalKind.SUMMONED, "「next」", card = next, playerIndex = 0)
        fx.place(next, rect(200f, 500f), faceUp = true, rotated = false)
        assertTrue("in sight again", fx.ghosts().any { it.first === next })
    }

    @Test
    fun `a spell played from the hand leaves the hand while its band enters`() {
        val s = state()
        val fx = DuelFx(s)
        val spell = card("spell", CardKind.SPELL)
        fx.place(spell, rect(50f, 710f), faceUp = true, rotated = false)
        s.signal(BoardSignalKind.ACTIVATED, "「spell」", card = spell, playerIndex = 0)
        val seen = ArrayList<Float>()
        play(s, fx, frames = 40) { if (fx.playing.isNotEmpty()) seen += fx.handGhostLeave(spell) }
        assertEquals("it is still there when the band starts", 0f, seen.first(), 0.05f)
        assertEquals("and gone well before the band leaves", 1f, seen.last(), 0f)
        assertTrue("without a jump", seen.zipWithNext().all { (a, b) -> b - a in 0f..0.2f })

        // このあと無効にされるカードは、印を押す場所として残る。
        val t = state()
        val other = DuelFx(t)
        other.place(spell, rect(50f, 710f), faceUp = true, rotated = false)
        t.signal(BoardSignalKind.ACTIVATED, "「spell」", card = spell, playerIndex = 0)
        t.signal(
            BoardSignalKind.NEGATED, "「spell」の発動", card = spell, playerIndex = 0,
            negated = NegatedAction.ACTIVATION
        )
        play(t, other, frames = 30) {
            if (t.signals.isNotEmpty()) assertEquals("it waits for the mark", 0f, other.handGhostLeave(spell), 0f)
        }
    }

    @Test
    fun `a face is drawn only for cards the viewer may know`() {
        fun reveal(viewer: Int?, hiddenFrom: Set<Int>): Boolean {
            val s = state()
            val fx = DuelFx(s)
            fx.viewer = viewer
            val c = card("searched")
            s.signal(
                BoardSignalKind.ADDED_TO_HAND, "カード（デッキから）", card = c, playerIndex = 1,
                from = ZoneType.DECK, to = ZoneType.HAND, cardHiddenFrom = hiddenFrom
            )
            var first: FxPlay? = null
            play(s, fx, frames = 30) { if (first == null) first = fx.playing.firstOrNull() }
            return first?.reveal ?: error("did not play")
        }
        // 相手（1）がデッキから加えたカード：自分（0）には裏、相手自身には表、2人で見る画面（null）には裏。
        assertFalse(reveal(viewer = 0, hiddenFrom = setOf(0)))
        assertTrue(reveal(viewer = 1, hiddenFrom = setOf(0)))
        assertFalse(reveal(viewer = null, hiddenFrom = setOf(0)))
        // 墓地から回収したカード（相手も見ていた）：誰にでも表。
        assertTrue(reveal(viewer = 0, hiddenFrom = emptySet()))
        assertTrue(reveal(viewer = null, hiddenFrom = emptySet()))
    }

    // -- 攻撃の構え ------------------------------------------------------------

    private class Battle(val state: GameState, val fx: DuelFx, val attacker: CardInstance, val target: CardInstance)

    private fun declared(): Battle {
        val s = state()
        val fx = DuelFx(s)
        val attacker = card("attacker")
        val target = card("target")
        fx.place(attacker, rect(100f, 500f), faceUp = true, rotated = false)
        fx.place(target, rect(100f, 200f), faceUp = true, rotated = false)
        s.signal(BoardSignalKind.ATTACK, "「attacker」", card = attacker, playerIndex = 0, target = target)
        return Battle(s, fx, attacker, target)
    }

    @Test
    fun `the attacker waits in front of its target while the engine holds the attack`() {
        val b = declared()
        b.fx.engineHolds = { true }
        var reached = 0f
        play(b.state, b.fx, frames = 120) { reached = b.fx.stance?.let { -it.shift().y } ?: reached }
        val stance = b.fx.stance
        assertNotNull("still engaged after 1.9 s", stance)
        assertEquals(StanceEnd.NONE, stance!!.mode)
        assertTrue("the board card is hidden while the stance shows it", b.fx.isHidden(b.attacker))
        // 相手の手前まで（枠の高さ1つ分より先へ）進んで止まっている。相手には重ならない。
        assertTrue("moved $reached px toward the target", reached > 100f && reached < 300f - 100f)
        assertTrue("a waiting stance does not block prompts or the cpu", b.fx.settled && b.fx.caughtUp)
    }

    @Test
    fun `an attack that ends without a strike lets the attacker return`() {
        val b = declared()
        // 決着の合図も問い合わせも無いまま、エンジンの処理が終わっている（攻撃は中断された）。
        b.fx.engineHolds = { false }
        var engagedFor = 0L
        play(b.state, b.fx, frames = 120) { r -> if (b.fx.stance != null) engagedFor = r.now }
        assertNull(b.fx.stance)
        assertFalse(b.fx.isHidden(b.attacker))
        assertTrue("released after $engagedFor ms", engagedFor in 400..1300)
    }

    @Test
    fun `a strike ends the stance with a hit and a negated attack pushes it back`() {
        val hit = declared()
        hit.fx.engineHolds = { true }
        hit.state.signal(BoardSignalKind.STRIKE, "x", card = hit.attacker, playerIndex = 0, target = hit.target)
        val modes = LinkedHashSet<StanceEnd>()
        var pushed = false
        play(hit.state, hit.fx, frames = 120) {
            hit.fx.stance?.let { modes += it.mode }
            if (hit.fx.recoilOf(hit.target).y < 0f) pushed = true
        }
        assertEquals(listOf(StanceEnd.NONE, StanceEnd.HIT), modes.toList())
        assertNull("back on its slot", hit.fx.stance)
        assertTrue("the target was pushed away from the attacker", pushed)

        val negated = declared()
        negated.fx.engineHolds = { true }
        negated.state.signal(
            BoardSignalKind.NEGATED, "「attacker」の攻撃", card = negated.attacker, playerIndex = 0,
            target = negated.target, negated = NegatedAction.ATTACK
        )
        val seen = LinkedHashSet<StanceEnd>()
        val run = play(negated.state, negated.fx, frames = 120) { negated.fx.stance?.let { seen += it.mode } }
        assertEquals(listOf(StanceEnd.NONE, StanceEnd.REPEL), seen.toList())
        assertNull(negated.fx.stance)
        assertTrue("no strike was played", run.starts.none { it.first == BoardSignalKind.STRIKE })
    }

    @Test
    fun `an attacker destroyed in the battle is shattered where it is seen`() {
        val b = declared()
        b.fx.engineHolds = { true }
        b.state.signal(BoardSignalKind.STRIKE, "x", card = b.attacker, playerIndex = 0, target = b.target)
        b.state.signal(BoardSignalKind.DESTROYED, "「attacker」", card = b.attacker, playerIndex = 0)
        var shards: FxPlay? = null
        var doubled = false
        play(b.state, b.fx, frames = 120) {
            // 構えがカードを描いている間は、元の枠に残像を出さない（2枚に見えない）。
            if (b.fx.stance != null && b.fx.ghosts().isNotEmpty()) doubled = true
            if (shards == null) shards = b.fx.playing.firstOrNull { it.signal.kind == BoardSignalKind.DESTROYED }
        }
        assertFalse("the attacker was shown twice", doubled)
        val from = shards?.from ?: error("the destruction did not play")
        // 戻りきる前に砕ける：元の枠（y=500）より相手寄り。構えは、そこで終わる。
        assertTrue("shattered at y=${from.rect.top}", from.rect.top < 500f)
        assertNull(b.fx.stance)
    }

    // -- 当たったカードの傷・無効の印 ------------------------------------------

    private fun lost(b: Battle) = com.cardforge.game.BattleResult(
        outcome = com.cardforge.game.BattleOutcome.ATTACKER_WINS,
        attacker = b.attacker, defender = b.target, attackerPlayer = 0, defenderPlayer = 1,
        attack = 1000, defense = 500, destroyed = listOf(b.target), damage = 500, damagedPlayer = 1
    )

    @Test
    fun `a monster doomed by a strike looks wounded until its destruction plays`() {
        val b = declared()
        b.fx.engineHolds = { true }
        val trigger = card("trigger")
        b.state.signal(BoardSignalKind.STRIKE, "x", card = b.attacker, playerIndex = 0, target = b.target, battle = lost(b))
        b.state.signal(BoardSignalKind.DAMAGE, "B", playerIndex = 1, amount = 500, lifeBefore = 8000)
        // 戦闘ダメージで誘発した効果が、破壊より先に割り込む（回復）。その間も、当てられたカードは傷を負ったまま。
        b.state.signal(BoardSignalKind.ACTIVATED, "「trigger」", card = trigger, playerIndex = 1)
        b.state.signal(BoardSignalKind.RECOVER, "B", playerIndex = 1, amount = 1000, lifeBefore = 7500)
        b.state.signal(BoardSignalKind.DESTROYED, "「target」", card = b.target, playerIndex = 1)
        var unhurtAfterHit = 0
        var woundedAfterShatter = false
        var shards: FxPlay? = null
        var fullAt = -1L
        val run = play(b.state, b.fx, frames = 260) { r ->
            val wound = b.fx.woundOf(b.target)
            val struck = r.starts.any { it.first == BoardSignalKind.STRIKE }
            val shattering = r.starts.any { it.first == BoardSignalKind.DESTROYED }
            // 当たった最初の数コマは、ひびが伸びる前（光に隠れている）。
            if (struck && !shattering && r.now - r.startOf(BoardSignalKind.STRIKE) > 160 && wound <= 0f) unhurtAfterHit++
            if (shattering && wound > 0f) woundedAfterShatter = true
            if (fullAt < 0 && wound >= 1f) fullAt = r.now
            if (shards == null) shards = b.fx.playing.firstOrNull { it.signal.kind == BoardSignalKind.DESTROYED }
            assertEquals("the attacker is not wounded", 0f, b.fx.woundOf(b.attacker), 0f)
        }
        val wait = run.startOf(BoardSignalKind.DESTROYED) - run.startOf(BoardSignalKind.STRIKE)
        assertTrue("the destruction came $wait ms after the hit", wait > 900)
        assertEquals("frames in which the hit monster looked unhurt", 0, unhurtAfterHit)
        assertTrue("the cracks were complete ${fullAt - run.startOf(BoardSignalKind.STRIKE)} ms after the hit",
            fullAt - run.startOf(BoardSignalKind.STRIKE) in 48..200)
        assertFalse("the shards take over the wound", woundedAfterShatter)
        assertTrue("the shards are cut from the wounded card", shards?.wounded == true)
    }

    @Test
    fun `a wound goes away when the destruction never comes`() {
        val b = declared()
        b.fx.engineHolds = { false }
        b.state.signal(BoardSignalKind.STRIKE, "x", card = b.attacker, playerIndex = 0, target = b.target, battle = lost(b))
        var seen = false
        play(b.state, b.fx, frames = 120) { if (b.fx.woundOf(b.target) > 0f) seen = true }
        assertTrue("wounded at the hit", seen)
        // 割り込んだ効果で破壊されなくなったときは、ひびが少しずつ閉じる（1コマで消えない）。
        val m = declared()
        m.fx.engineHolds = { false }
        m.state.signal(BoardSignalKind.STRIKE, "x", card = m.attacker, playerIndex = 0, target = m.target, battle = lost(m))
        val closing = ArrayList<Float>()
        play(m.state, m.fx, frames = 120) { closing += m.fx.woundOf(m.target) }
        val from = closing.indexOfLast { it >= 1f }
        val to = closing.indexOfLast { it > 0f }
        assertTrue("the cracks closed in ${(to - from) * 16} ms", (to - from) * 16 in 200..500)
        // その戦闘のダメージで決着したら、倒されかけた姿のまま止まる。
        val e = declared()
        e.fx.engineHolds = { false }
        e.state.finished = true
        e.state.signal(BoardSignalKind.STRIKE, "x", card = e.attacker, playerIndex = 0, target = e.target, battle = lost(e))
        play(e.state, e.fx, frames = 120)
        assertEquals("the duel ended on this hit", 1f, e.fx.woundOf(e.target), 0f)
        // 割り込んだ効果で破壊されなくなった、など：処理が終わったら無傷に戻す。
        assertEquals(0f, b.fx.woundOf(b.target), 0f)

        // 次のターンまで傷が残ることも無い。
        val c = declared()
        c.fx.engineHolds = { true }
        c.state.signal(BoardSignalKind.STRIKE, "x", card = c.attacker, playerIndex = 0, target = c.target, battle = lost(c))
        c.state.signal(BoardSignalKind.TURN_START, "B", playerIndex = 1, amount = 2)
        play(c.state, c.fx, frames = 120)
        assertEquals(0f, c.fx.woundOf(c.target), 0f)
    }

    @Test
    fun `a card whose activation was negated shows the mark before it is destroyed`() {
        val s = state()
        val fx = DuelFx(s)
        val spell = card("spell", CardKind.SPELL)
        val trap = card("trap", CardKind.TRAP)
        fx.place(spell, rect(100f, 600f), faceUp = true, rotated = false)
        s.signal(BoardSignalKind.NEGATED, "「spell」の発動", card = spell, playerIndex = 0, negated = NegatedAction.ACTIVATION, by = trap)
        s.signal(BoardSignalKind.DESTROYED, "「spell」", card = spell, playerIndex = 0)
        val run = play(s, fx)
        val gap = run.startOf(BoardSignalKind.DESTROYED) - run.startOf(BoardSignalKind.NEGATED)
        // 印（「発動 無効」）が出そろうのは、無効の演出の 3 割（約 190ms）。それを読める間を置いてから砕く。
        assertTrue("destroyed $gap ms after the negation", gap in 440..560)

        // 別のカードの出来事は、これまでどおりの間で続く。
        val s2 = state()
        s2.signal(BoardSignalKind.NEGATED, "「spell」の発動", card = spell, playerIndex = 0, negated = NegatedAction.ACTIVATION)
        s2.signal(BoardSignalKind.DESTROYED, "「other」", card = card("other"), playerIndex = 1)
        val other = play(s2)
        val plain = other.startOf(BoardSignalKind.DESTROYED) - other.startOf(BoardSignalKind.NEGATED)
        assertTrue("was $plain ms", plain in DuelFx.gapOf(BoardSignalKind.NEGATED)..DuelFx.gapOf(BoardSignalKind.NEGATED) + 64)
    }

    // -- 区切り・早送り・印 ----------------------------------------------------

    @Test
    fun `input waits until the turn banner starts to leave`() = runBlocking {
        val s = state()
        val fx = DuelFx(s)
        s.signal(BoardSignalKind.TURN_START, "A", playerIndex = 0, amount = 1)
        val signal = s.signals.removeAt(0)
        val banner = FxPlay(signal, 1000, null, null, null)
        fx.playing += banner
        banner.progress.snapTo(DuelFx.SETTLE_AT)
        assertFalse("the banner still covers the board", fx.settled)
        banner.progress.snapTo(DuelFx.BANNER_SETTLE_AT)
        assertTrue(fx.settled)
    }

    @Test
    fun `the turn banner yields to an activation band that enters before it has left`() = runBlocking {
        val s = state()
        val fx = DuelFx(s)
        s.signal(BoardSignalKind.TURN_START, "A", playerIndex = 0, amount = 1)
        s.signal(BoardSignalKind.ACTIVATED, "「x」", card = card("x", CardKind.SPELL), playerIndex = 0)
        val banner = FxPlay(s.signals.removeAt(0), 1000, null, null, null)
        val band = FxPlay(s.signals.removeAt(0), 1000, null, null, null)
        fx.playing += banner
        assertEquals("alone, the banner is fully shown", 0f, fx.bandFold(banner), 0f)
        fx.playing += band
        // 帯が入って 50ms：ターンの帯は、もう半分近く引いている。130ms で消えきる。
        band.progress.snapTo(0.05f)
        assertTrue("was ${fx.bandFold(banner)}", fx.bandFold(banner) in 0.3f..0.5f)
        band.progress.snapTo(0.2f)
        assertEquals(1f, fx.bandFold(banner), 0f)
        assertEquals("the newer band does not fold for the older one", 0f, fx.bandFold(band), 0f)
    }

    @Test
    fun `a life number fades when the next number for the same player appears`() = runBlocking {
        val s = state()
        val fx = DuelFx(s)
        s.signal(BoardSignalKind.DAMAGE, "B", playerIndex = 1, amount = 800, lifeBefore = 8000)
        s.signal(BoardSignalKind.DAMAGE, "B", playerIndex = 1, amount = 1200, lifeBefore = 7200)
        s.signal(BoardSignalKind.DAMAGE, "A", playerIndex = 0, amount = 500, lifeBefore = 8000)
        val first = FxPlay(s.signals.removeAt(0), 900, null, null, null)
        val second = FxPlay(s.signals.removeAt(0), 900, null, null, null)
        val other = FxPlay(s.signals.removeAt(0), 900, null, null, null)
        fx.playing += first
        fx.playing += other
        other.progress.snapTo(0.5f)
        assertEquals("a number of the other player does not push it away", 0f, fx.numberFold(first), 0f)
        fx.playing += second
        second.progress.snapTo(0.2f)
        assertEquals(1f, fx.numberFold(first), 0f)
        assertEquals(0f, fx.numberFold(second), 0f)
    }

    @Test
    fun `hurrying shortens what is still queued and ends by itself`() {
        fun total(hurry: Boolean): Long {
            val s = state()
            val fx = DuelFx(s)
            repeat(5) { s.signal(BoardSignalKind.RECOVER, "A", playerIndex = 0, amount = 100, lifeBefore = 1000) }
            var done = -1L
            play(s, fx, frames = 400) { r ->
                if (hurry && r.now == 160L) fx.hurry()
                if (done < 0 && r.starts.size == 5 && fx.idle) done = r.now
            }
            assertTrue("the queue drained", done > 0)
            assertFalse("the hurry ended with the queue", fx.hurried)
            return done
        }
        val normal = total(hurry = false)
        val fast = total(hurry = true)
        assertTrue("normal $normal ms, hurried $fast ms", fast < normal * 0.6)
    }

    @Test
    fun `hurrying an idle board does nothing`() {
        val fx = DuelFx(state())
        fx.hurry()
        assertFalse(fx.hurried)
    }

    @Test
    fun `a bigger monster lands with a deeper sound unless the card is hidden`() {
        fun summon(level: Int, hiddenFrom: Set<Int> = emptySet()): Float {
            val c = CardInstance(newId(), CardDef(id = newId(), name = "m", kind = CardKind.MONSTER, level = level))
            val s = state()
            s.signal(BoardSignalKind.SUMMONED, "x", card = c, playerIndex = 1, cardHiddenFrom = hiddenFrom)
            return startSoundOf(s.signals.first(), viewer = 0)!!.rate
        }
        assertEquals(1f, summon(4), 0f)
        assertTrue(summon(6) < 1f && summon(8) < summon(6))
        // 裏側で特殊召喚されたカード：レベルが音の高さから分かってはいけない。
        assertEquals(1f, summon(8, hiddenFrom = setOf(0)), 0f)
    }

    @Test
    fun `status lines become slot marks and stat changes do not`() {
        assertNull(slotStatusOf(emptyList()))
        assertNull("a stat change is shown by the number's colour", slotStatusOf(listOf(StatusLine(StatusKind.STAT, "攻撃力 +500"))))
        val marks = slotStatusOf(
            listOf(
                StatusLine(StatusKind.PROTECTION, "戦闘では破壊されない"),
                StatusLine(StatusKind.ATTACK_LOCK, "攻撃できない"),
                StatusLine(StatusKind.STAT, "攻撃力 +500"),
                StatusLine(StatusKind.RESTRICTION, "このカードの表示形式は変更できない"),
                StatusLine(StatusKind.GRANTED_EFFECT, "①：1枚ドローする。")
            )
        )!!
        assertEquals(listOf("戦闘では破壊されない"), marks.protections)
        assertEquals("攻撃できない", marks.attackLock)
        assertEquals(2, marks.others.size)
    }
}
