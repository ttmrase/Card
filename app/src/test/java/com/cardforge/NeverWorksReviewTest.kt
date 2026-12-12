package com.cardforge

import com.cardforge.game.*
import com.cardforge.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「決して働かない」注意（model/CardEngineRules.kt）の、レビュー b4（r-data-3）で見つかった誤り。
 *
 * CardNeverWorksTest と同じく、注意の文が言うことを本物のエンジンで確かめる。
 * 誤った注意は、働くカードを書き直させてしまうので、まず消す（または言い切れることだけにする）。
 */
class NeverWorksReviewTest {

    private val master = MasterData()

    private fun issues(card: CardDef): List<CardIssue> =
        validateCard(card, master, Library(master = master, cards = listOf(card)))

    private fun coded(card: CardDef, code: IssueCode) = issues(card).filter { it.code == code }

    private fun monsterDef(name: String, effect: EffectText? = null, level: Int = 4) =
        CardDef(id = newId(), name = name, kind = CardKind.MONSTER, level = level, atk = 1000, def = 1000, effect = effect)

    private fun spellDef(name: String, effect: EffectText, kind: CardKind = CardKind.SPELL) =
        CardDef(id = newId(), name = name, kind = kind, effect = effect)

    private fun one(vararg actions: Action, mode: ActivationMode = ActivationMode.OPTIONAL, costs: List<Cost> = emptyList(),
                    conditions: List<Condition> = emptyList(), locations: List<ActivationLocation> = emptyList()) =
        EffectClause(mode = mode, costs = costs, conditions = conditions, locations = locations, actions = actions.toList())

    private fun effect(vararg clauses: EffectClause) = EffectText(clauses = clauses.toList())

    private fun inst(def: CardDef) = CardInstance(newId(), def)

    // ---------------------------------------------------------------------------------------------------------------
    // F1: レベルを数える素材召喚の添え書き（MATERIAL_HIDDEN_LEVELS）は、相手の見えないカードを指すときだけ
    // ---------------------------------------------------------------------------------------------------------------

    private fun ritual(material: CardScope, summon: CardScope = MaterialSummonAction().summon) = spellDef("儀式", effect(one(
        MaterialSummonAction(summon = summon, material = material, destination = MoveDestination.BANISHED,
            requirement = MaterialRequirement.LEVEL_OR_MORE))))

    private fun monsters(who: PlayerRef, vararg zones: ZoneType) =
        CardScope(who = who, zone = zones.first(), zones = zones.toList(), filters = listOf(KindFilter(CardKind.MONSTER)),
            selection = SelectionMode.CHOOSE)

    @Test
    fun `a level material summon from the opponent's graveyard or banished zone works and is not noted`() = runBlocking {
        for (zone in listOf(ZoneType.GRAVEYARD, ZoneType.BANISHED)) {
            val def = ritual(monsters(PlayerRef.OPPONENT, zone))
            assertTrue("$zone: ${issues(def).map { it.text }}", coded(def, IssueCode.MATERIAL_HIDDEN_LEVELS).isEmpty())
            val both = ritual(monsters(PlayerRef.BOTH, ZoneType.GRAVEYARD, ZoneType.BANISHED))
            assertTrue(coded(both, IssueCode.MATERIAL_HIDDEN_LEVELS).isEmpty())

            val ui = Scripted()
            ui.cards = { it.candidates.take(maxOf(it.min, 1)) }
            val (state, engine) = scriptedGame(ui)
            val a = state.players[0]
            val b = state.players[1]
            val target = inst(monsterDef("儀式の竜", level = 6))
            a.hand += target
            val theirs = inst(monsterDef("Bの竜", level = 8))
            if (zone == ZoneType.GRAVEYARD) b.graveyard += theirs else b.banished += theirs
            val card = inst(def)
            a.hand += card
            assertTrue(engine.activateCard(card, a))
            assertTrue("$zone: the ritual monster was summoned", a.monsters.any { it === target })
            assertTrue("$zone: B's monster was the material", b.banished.any { it === theirs } && b.graveyard.none { it === theirs })
        }
    }

    @Test
    fun `a level material summon over the opponent's monster zone is noted only about face-down monsters`() = runBlocking {
        val def = ritual(monsters(PlayerRef.OPPONENT, ZoneType.MONSTER_ZONE))
        val note = coded(def, IssueCode.MATERIAL_HIDDEN_LEVELS).single()
        assertEquals(IssueTarget.Clause(0, EffectPart.STEP, 0), note.target)
        assertTrue(note.message, note.message.contains("素材にするカード：相手の裏側表示のモンスターは素材にできません（表側表示のモンスターは使えます）"))
        // 働く書き方なので、場所を墓地へ移すようには勧めない（勧めると、相手の表側のモンスターを使うカードが壊れる）。
        assertFalse(note.message, note.message.contains("墓地"))
        assertFalse(note.message, note.message.contains("手札"))
        assertFalse(note.neverWorks)

        // 表側のモンスターは使える。裏側のモンスターしかいなければ発動できない（注意の言うとおり）。
        val ui = Scripted()
        ui.cards = { it.candidates.take(maxOf(it.min, 1)) }
        val (state, engine) = scriptedGame(ui)
        val a = state.players[0]
        val b = state.players[1]
        val target = inst(monsterDef("儀式の竜", level = 6))
        a.hand += target
        val hidden = inst(monsterDef("Bの裏側の竜", level = 8)).also { it.faceDown = true; it.position = Position.DEFENSE }
        b.monsterZones[0] = hidden
        val card = inst(def)
        a.hand += card
        assertFalse("only a face-down monster: cannot be activated", engine.isActivatable(card, a))
        val open = inst(monsterDef("Bの竜", level = 8))
        b.monsterZones[1] = open
        assertTrue(engine.activateCard(card, a))
        assertTrue(a.monsters.any { it === target })
        assertTrue("the face-up monster was the material", b.banished.any { it === open })
        assertTrue("the face-down monster stayed", b.monsterZones[0] === hidden)
    }

    @Test
    fun `the note says which field it is about, and gives hand and deck advice only for the hand and the deck`() {
        // 出すモンスターの欄が相手の手札：素材の欄ではないと分かるように書く。
        val fromHand = ritual(material = MaterialSummonAction().material, summon = monsters(PlayerRef.OPPONENT, ZoneType.HAND))
        val summonNote = coded(fromHand, IssueCode.MATERIAL_HIDDEN_LEVELS).single().message
        assertTrue(summonNote, summonNote.contains("特殊召喚するモンスター：相手の手札のカードは、公開されたものを除いて選べません"))
        assertTrue(summonNote, summonNote.contains("場所に墓地など公開されている場所を選んでください"))
        assertFalse(summonNote, summonNote.contains("素材にするカード"))

        // 出すモンスターの欄が相手の墓地：働くので何も言わない（以前は「素材の場所を墓地に」と言っていた）。
        val fromGrave = ritual(material = MaterialSummonAction().material, summon = monsters(PlayerRef.OPPONENT, ZoneType.GRAVEYARD))
        assertTrue(coded(fromGrave, IssueCode.MATERIAL_HIDDEN_LEVELS).isEmpty())

        // 相手の手札と墓地：手札のことだけ言い、墓地はもう選んであるので場所の選び直しは勧めない。
        val handAndGrave = ritual(monsters(PlayerRef.BOTH, ZoneType.HAND, ZoneType.GRAVEYARD))
        val mixed = coded(handAndGrave, IssueCode.MATERIAL_HIDDEN_LEVELS).single().message
        assertTrue(mixed, mixed.contains("素材にするカード：相手の手札のカードは、公開されたものを除いて素材にできません。"))
        assertFalse(mixed, mixed.contains("選んでください"))

        // 自分のカードだけ・数だけを数える条件は、これまでどおり何も言わない。
        assertTrue(coded(ritual(monsters(PlayerRef.SELF, ZoneType.HAND, ZoneType.DECK, ZoneType.MONSTER_ZONE)), IssueCode.MATERIAL_HIDDEN_LEVELS).isEmpty())
        val byCount = spellDef("数の儀式", effect(one(MaterialSummonAction(material = monsters(PlayerRef.OPPONENT, ZoneType.HAND),
            requirement = MaterialRequirement.COUNT))))
        assertTrue(coded(byCount, IssueCode.MATERIAL_HIDDEN_LEVELS).isEmpty())
    }
}
