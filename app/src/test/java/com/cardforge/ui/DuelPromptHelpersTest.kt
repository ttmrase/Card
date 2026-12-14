package com.cardforge.ui

import androidx.compose.runtime.mutableStateListOf
import com.cardforge.Scripted
import com.cardforge.TestBoard
import com.cardforge.game.CardInstance
import com.cardforge.game.PromptInfo
import com.cardforge.game.PromptPurpose
import com.cardforge.model.CardDef
import com.cardforge.model.CardKind
import com.cardforge.model.DrawAction
import com.cardforge.model.EffectClause
import com.cardforge.model.EffectText
import com.cardforge.model.Phase
import com.cardforge.model.PlayerRef
import com.cardforge.model.newId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 問い合わせの欄の、画面の側の決まり：候補を押したときの選び方、選ばずに進むボタンの文言、見出しの文。
 * どれも欄（PromptPanel）と盤面（DuelTable のカードを押したとき）の両方から使うので、ここで確かめる。
 */
class DuelPromptHelpersTest {

    private fun selection(
        candidates: List<CardInstance>,
        min: Int,
        max: Int,
        purpose: PromptPurpose = PromptPurpose.GENERAL,
        message: String = "カードを選択"
    ) = DuelPrompt.CardSelection(0, message, candidates, min, max, CompletableDeferred(), null, PromptInfo(purpose = purpose))

    @Test
    fun `with one card to pick a tap on another candidate replaces the pick`() {
        val a = TestBoard.monster("A")
        val b = TestBoard.monster("B")
        val prompt = selection(listOf(a, b), min = 1, max = 1)
        val picks = mutableStateListOf<CardInstance>()

        togglePick(prompt, picks, a)
        assertEquals(listOf(a), picks.toList())
        // 外してから選び直さなくてよい。
        togglePick(prompt, picks, b)
        assertEquals(listOf(b), picks.toList())
        // 選んでいるカードをもう一度押すと外れる。
        togglePick(prompt, picks, b)
        assertEquals(emptyList<CardInstance>(), picks.toList())
    }

    @Test
    fun `with several cards to pick taps add up to the maximum and no further`() {
        val cards = listOf("A", "B", "C").map { TestBoard.monster(it) }
        val prompt = selection(cards, min = 2, max = 2)
        val picks = mutableStateListOf<CardInstance>()

        cards.forEach { togglePick(prompt, picks, it) }
        assertEquals("3枚目は入らない", cards.take(2), picks.toList())
        togglePick(prompt, picks, cards[0])
        togglePick(prompt, picks, cards[2])
        assertEquals(listOf(cards[1], cards[2]), picks.toList())
    }

    @Test
    fun `a card that is not a candidate is never picked`() {
        val a = TestBoard.monster("A")
        // 同じ名前の別のカード（盤面の別の1枚を押したとき）。
        val other = TestBoard.monster("A")
        val prompt = selection(listOf(a), min = 1, max = 1)
        val picks = mutableStateListOf<CardInstance>()

        togglePick(prompt, picks, other)
        assertEquals(emptyList<CardInstance>(), picks.toList())
    }

    @Test
    fun `the decline button says what is declined`() {
        val a = TestBoard.monster("A")
        assertEquals("発動しない", declineLabel(selection(listOf(a), 0, 1, PromptPurpose.RESPONSE)))
        assertEquals("発動しない", declineLabel(selection(listOf(a), 0, 1, PromptPurpose.PHASE_ACTIVATION)))
        assertEquals("発動しない", declineLabel(selection(emptyList(), 0, 1, PromptPurpose.OPTIONAL_TRIGGER)))
        assertEquals("選ばない", declineLabel(selection(listOf(a), 0, 2, PromptPurpose.GENERAL)))
        assertEquals("選ばない", declineLabel(selection(listOf(a), 0, 2, PromptPurpose.COST)))
    }

    @Test
    fun `the engine's own response question loses its hint about the old confirm button`() {
        // 本物のエンジンに応答の問い合わせを出させる：A が召喚し、B は前のターンに伏せた罠で応答できる。
        // エンジンの文の終わり（「（発動しない場合はそのまま決定）」）が変わったら、ここで気付けるようにする。
        val script = Scripted()
        val (state, engine) = TestBoard.game(script, turn = 2, phase = Phase.MAIN1)
        val a = state.players[0]
        val b = state.players[1]
        val trap = CardInstance(
            newId(),
            CardDef(
                id = newId(), name = "待ち伏せ", kind = CardKind.TRAP,
                effect = EffectText(clauses = listOf(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, 1)))))
            )
        ).also { it.faceDown = true; it.setOnTurn = 1 }
        b.spellTrapZones[0] = trap
        repeat(3) { b.deck.add(TestBoard.monster("山札$it")) }
        val scout = TestBoard.monster("斥候")
        a.hand.add(scout)

        runBlocking { engine.normalSummon(scout, a, asSet = false) }

        val asked = script.of(PromptPurpose.RESPONSE).single()
        val prompt = DuelPrompt.CardSelection(
            asked.playerIndex, asked.prompt, asked.candidates, asked.min, asked.max, CompletableDeferred(), null, asked.info
        )
        assertEquals("エンジンの文に、前の画面のボタンの案内が付いている", true, asked.prompt.endsWith("（発動しない場合はそのまま決定）"))
        assertEquals("「斥候」の召喚 に対してカードを発動しますか？", promptTitle(prompt))
        assertEquals("発動しない", declineLabel(prompt))
    }

    @Test
    fun `the title is the engine's sentence without the old dialog's button hint`() {
        val a = TestBoard.monster("A")
        val response = selection(
            listOf(a), 0, 1, PromptPurpose.RESPONSE,
            message = "「引く斥候」の召喚 に対してカードを発動しますか？（発動しない場合はそのまま決定）"
        )
        assertEquals("「引く斥候」の召喚 に対してカードを発動しますか？", promptTitle(response))
        // ほかの文は、そのまま出す。
        assertEquals("破壊するカードを選択", promptTitle(selection(listOf(a), 1, 1, message = "破壊するカードを選択")))
        assertEquals(
            "手札が上限を超えています。捨てるカードを3枚選択",
            promptTitle(selection(listOf(a), 1, 1, message = "手札が上限を超えています。捨てるカードを3枚選択"))
        )
    }
}
