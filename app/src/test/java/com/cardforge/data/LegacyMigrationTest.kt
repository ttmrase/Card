package com.cardforge.data

import com.cardforge.model.*
import com.cardforge.text.EffectTextRenderer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 古い保存データの読み替えで、カード全体の【制限】が名指ししている効果番号がずれないこと
 * （b3 の報告: 永続効果を前に足すときと、召喚の縛りだけの効果を消すときに、番号を付け替えていなかった）。
 *
 * データは、読み替えが読む古い形の JSON（continuous 欄・summonLocks 欄・効果としての restrictSummon）で書く。
 */
class LegacyMigrationTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val json = Json { ignoreUnknownKeys = true }

    private fun old(text: String): CardDef = json.decodeFromString(CardDef.serializer(), text)

    private val draw = """{"actions":[{"type":"draw","who":"SELF","count":1}]}"""
    private val damage = """{"actions":[{"type":"damage","who":"OPPONENT","amount":500}]}"""
    private val restrictOnly = """{"mode":"ON_ACTIVATION","actions":[{"type":"restrictSummon","who":"SELF","summon":"SPECIAL","filters":[],"except":true}]}"""

    /** 古い形のカード: 永続効果が1つ、番号の効果が2つ、「②は1ターンに1度」。 */
    private val withContinuous = """
        {"id":"c1","name":"旧カード","kind":"MONSTER",
         "continuous":[{"type":"statBuff","stat":"ATK","amount":300}],
         "effect":{"limits":[{"times":1,"clauseIndices":[1]}],
                   "clauses":[$draw,$damage]}}
    """

    /** 古い形のカード: 効果①ドロー、②召喚の縛りだけ、③ダメージ。制限は③だけ・②だけ・全部の3つ。 */
    private val withRestrictionOnly = """
        {"id":"c2","name":"旧魔法","kind":"SPELL",
         "effect":{"limits":[{"times":1,"clauseIndices":[2]},{"times":2,"clauseIndices":[1]},{"times":3,"clauseIndices":[0,1,2]}],
                   "clauses":[$draw,$restrictOnly,$damage]}}
    """

    private fun EffectText.clauseOf(limit: UsageLimit): List<Action> = limit.clauseIndices.flatMap { clauses[it].actions }

    @Test
    fun `continuous effects put in front shift the numbers the limits name`() {
        val card = LegacyMigration.migrate(old(withContinuous))
        val effect = card.effect!!
        assertTrue(card.continuous.isEmpty())
        assertEquals(3, effect.clauses.size)
        assertTrue(effect.clauses[0].mode.isContinuous)
        assertTrue(effect.clauses[0].actions.single() is ModifyStatAction)
        // 「②は1ターンに1度」は、ダメージの効果（いまは③）のまま。以前はドロー（②）を指していた。
        assertEquals(listOf(2), effect.limits.single().clauseIndices)
        assertTrue(effect.clauseOf(effect.limits.single()).single() is DamageAction)
        assertTrue(EffectTextRenderer.render(card, MasterData()).contains("③"))
    }

    @Test
    fun `dropping a restriction-only effect renumbers the limits and drops a limit that named only it`() {
        val card = LegacyMigration.migrate(old(withRestrictionOnly))
        val effect = card.effect!!
        assertEquals(listOf(DrawAction::class, DamageAction::class), effect.clauses.map { it.actions.single()::class })
        // 召喚の縛りは、カード全体の【制限】の縛りへ。
        assertEquals(listOf(PlayLock(PlayerRef.SELF, RestrictionKind.SPECIAL_SUMMON, emptyList(), true)), effect.playLocks)
        // 「③だけ」→「②だけ」（ダメージ）、「②だけ」→ 消えた効果だけを指していたので取り除く（全ての効果には広げない）、
        // 「全部」→ 残った2つ。以前は番号がそのままで、③は無い効果、②はダメージを指していた。
        assertEquals(listOf(1 to 1, 3 to 2), effect.limits.map { it.times to it.clauseIndices.size })
        assertEquals(listOf(listOf(1), listOf(0, 1)), effect.limits.map { it.clauseIndices })
        assertTrue(effect.clauseOf(effect.limits[0]).single() is DamageAction)
        // 名指しした効果が無い、という止まるほどの問題は出ない。
        val issues = validateCard(card, MasterData(), Library(cards = listOf(card)))
        assertFalse(issues.joinToString { it.text }, issues.any { it.blocksSaving })
    }

    @Test
    fun `both conversions together keep every limit on its effect`() {
        val text = """
            {"id":"c3","name":"旧カード3","kind":"MONSTER",
             "continuous":[{"type":"statBuff","stat":"ATK","amount":300},{"type":"cannotAttack"}],
             "effect":{"limits":[{"times":1,"clauseIndices":[2]},{"times":2,"clauseIndices":[0]}],
                       "summonLocks":[{"who":"OPPONENT","summon":"NORMAL"}],
                       "clauses":[$draw,
                                  {"actions":[{"type":"damage","who":"OPPONENT","amount":100}],
                                   "summonLocks":[{"who":"SELF","summon":"ANY"}]},
                                  $damage]}}
        """
        val effect = LegacyMigration.migrate(old(text)).effect!!
        // 永続2つ（前）＋ ドロー・100ダメージ・500ダメージ。
        assertEquals(5, effect.clauses.size)
        assertEquals(listOf(listOf(4), listOf(2)), effect.limits.map { it.clauseIndices })
        assertEquals(500, (effect.clauseOf(effect.limits[0]).single() as DamageAction).amount)
        assertTrue(effect.clauseOf(effect.limits[1]).single() is DrawAction)
        // 古い縛りの欄は、新しい欄へ移っている。
        assertTrue(effect.summonLocks.isEmpty() && effect.clauses.all { it.summonLocks.isEmpty() })
        assertEquals(RestrictionKind.NORMAL_SUMMON, effect.playLocks.single().kind)
        assertEquals(RestrictionKind.ANY_SUMMON, effect.clauses[3].playLocks.single().kind)
    }

    @Test
    fun `cards in the current form are left as they are and migrating twice changes nothing`() {
        DefaultData.seed().cards.forEach { assertEquals(it.name, it, LegacyMigration.migrate(it)) }
        listOf(withContinuous, withRestrictionOnly).forEach {
            val once = LegacyMigration.migrate(old(it))
            assertEquals(once, LegacyMigration.migrate(once))
        }
    }

    @Test
    fun `an old library file loads with the limits on the right effects`() {
        val dir = folder.newFolder()
        File(dir, "library.json").writeText("""{"cards":[${withContinuous.trim()},${withRestrictionOnly.trim()}],"decks":[]}""")
        val repo = LibraryRepository(dir, null, CoroutineScope(SupervisorJob() + Dispatchers.IO)).also { it.load() }
        assertEquals(null, repo.loadProblem)
        val c1 = repo.library.card("c1")!!.effect!!
        val c2 = repo.library.card("c2")!!.effect!!
        assertEquals(listOf(2), c1.limits.single().clauseIndices)
        assertEquals(listOf(listOf(1), listOf(0, 1)), c2.limits.map { it.clauseIndices })
    }
}
