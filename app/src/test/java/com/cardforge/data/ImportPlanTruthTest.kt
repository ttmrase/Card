package com.cardforge.data

import com.cardforge.model.*
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 下見が、取り込んだ結果のとおりに言うこと（r6b-03）。
 * (1) ファイルの絵が読めずに付けないカードを上書きしても、手元の絵は残る（持ち主の決定。b9-validation 項目5）。
 *     下見は「イラストはそのままです」と言う。r6b-03 のときは絵が外れ、下見は「イラストが無くなります」と言っていた。
 * (2) ファイルにも手元にも無い属性・種族・カテゴリ・カウンターを指すカード（前の版 f45d860 の書き出しでは、
 *     与える効果の場合分けなどの中だけで使う属性がファイルに入らなかった）は、下見の知らせで言う。
 */
class ImportPlanTruthTest {

    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }

    private fun read(exchange: CardExchange): ImportFile =
        readImportFile(json.encodeToString(CardExchange.serializer(), exchange)).getOrThrow()

    // -- (1) 付けない絵 ---------------------------------------------------------

    private val here = "/data/images/p.jpg"
    private val x = CardDef(id = "x", name = "X", kind = CardKind.MONSTER, atk = 1000, imagePath = here)
    private val local = Library(cards = listOf(x))
    private val localImage: (String) -> ByteArray? = { if (it == here) tinyPng(1, 2, 3) else null }

    private fun overwrite(file: ImportFile): Pair<CardImport, CardDef> {
        val plan = planImport(local, file, localImage)
        val merged = mergeImport(local, plan, ImportChoices(conflictDefault = ConflictChoice.OVERWRITE)).library
        return plan.cards.single() to merged.card("x")!!
    }

    @Test
    fun `overwriting with a picture the file cannot give says the picture stays, and it stays`() {
        val files = listOf(
            // Base64 として読めない絵。
            read(CardExchange(cards = listOf(x.copy(atk = 1200, imagePath = "/far/p.jpg")), images = mapOf("/far/p.jpg" to "%%% not base64 %%%"))),
            // 絵の中身がファイルに入っていない。
            read(CardExchange(cards = listOf(x.copy(atk = 1200, imagePath = "/far/p.jpg")))),
            // 読めるが絵の形式でない（b9: 書かない）。
            read(CardExchange(cards = listOf(x.copy(atk = 1200, imagePath = "/far/p.jpg")), images = mapOf("/far/p.jpg" to encodeImage("絵ではない".toByteArray()))))
        )
        files.forEach { file ->
            val (item, result) = overwrite(file)
            assertEquals(ImportStatus.CONFLICT, item.status)
            assertEquals(listOf("攻撃力が1000から1200に変わります", KEPT_PICTURE), item.differences)
            assertTrue(KEPT_PICTURE.startsWith("イラストはそのままです"))
            assertEquals("下見のとおり、手元の絵が残る", here, result.imagePath)
            assertEquals(1200, result.atk)
        }
        // 絵のほかに違いが無ければ、上書きしても何も変わらないので「同じ」。
        val pictureOnly = overwrite(read(CardExchange(cards = listOf(x.copy(imagePath = "/far/p.jpg")))))
        assertEquals(ImportStatus.SAME, pictureOnly.first.status)
        assertEquals(here, pictureOnly.second.imagePath)
    }

    @Test
    fun `a picture the file cannot give on a card that has none here is no difference`() {
        val bare = x.copy(imagePath = null)
        val library = Library(cards = listOf(bare))
        val same = planImport(library, read(CardExchange(cards = listOf(bare.copy(imagePath = "/far/p.jpg")))))
        assertEquals(ImportStatus.SAME, same.cards.single().status)
        val changed = planImport(library, read(CardExchange(cards = listOf(bare.copy(atk = 1200, imagePath = "/far/p.jpg")))))
        assertEquals(listOf("攻撃力が1000から1200に変わります"), changed.cards.single().differences)
    }

    @Test
    fun `a readable picture that differs still says the picture changes`() {
        val file = read(
            CardExchange(
                cards = listOf(x.copy(imagePath = "/far/q.jpg")),
                images = mapOf("/far/q.jpg" to encodeImage(tinyPng(9, 9, 9)))
            )
        )
        val (item, result) = overwrite(file)
        assertEquals(listOf("イラストが変わります"), item.differences)
        // 書いた絵の場所を渡していないので、ここでは書けなかった扱い（取り込みをやめ、何も変えない）。
        assertEquals(here, result.imagePath)
    }

    // -- (2) ファイルにも手元にも無い項目 ----------------------------------------------

    private val localMaster = MasterData(
        attributes = listOf(NamedEntry("L-light", "光"), NamedEntry("L-dark", "闇")),
        counters = listOf(NamedEntry("L-mana", "魔力"))
    )

    /** f45d860 の書き出しの形: 与える効果の場合分けの中だけで使う「光」がファイルの属性に無い。 */
    private fun grantingBranch(filter: CardFilter, id: String = "x", name: String = "光の守護者") = CardDef(
        id = id, name = name, kind = CardKind.MONSTER, attributeId = "F-dark",
        effect = EffectText(clauses = listOf(EffectClause(mode = ActivationMode.CONTINUOUS, actions = listOf(
            GrantEffectAction(
                CardScope(who = PlayerRef.SELF, selection = SelectionMode.ALL),
                EffectClause(branches = listOf(EffectBranch(actions = listOf(DestroyAction(CardScope(filters = listOf(filter)))))))
            )
        ))))
    )

    private val fileMaster = MasterData(attributes = listOf(NamedEntry("F-dark", "闇")))

    @Test
    fun `an old export whose granted branch names an attribute it did not export says so`() {
        val plan = planImport(Library(master = localMaster), read(CardExchange(master = fileMaster, cards = listOf(grantingBranch(AttributeFilter("F-light"))))))
        assertEquals(
            listOf("「光の守護者」の効果が、ファイルにも手元にも無い属性を指しています（当てはまるカードが無くなります。取り込んだ後に選び直してください）。"),
            plan.notes
        )
        // 取り込んだカードは、その参照をそのまま持つ（消すと「どのカードでも」に広がる）。確かめも知らせる。
        val merged = mergeImport(Library(master = localMaster), plan).library
        val card = merged.card("x")!!
        assertEquals(setOf("L-dark", "F-light"), CardReferences.of(card).attributes)
        assertTrue(validateCard(card, merged.master, merged).any { "削除された属性" in it.message })
    }

    @Test
    fun `references the file or the library can resolve are not mentioned`() {
        // ファイルにある（足す・手元に対応する）項目と、手元にしか無い項目（同じライブラリから書き出したファイル）。
        val withEntry = fileMaster.copy(attributes = fileMaster.attributes + NamedEntry("F-wind", "風"))
        listOf(AttributeFilter("F-wind"), AttributeFilter("L-light"), AttributeFilter("F-dark")).forEach { filter ->
            val plan = planImport(Library(master = localMaster), read(CardExchange(master = withEntry, cards = listOf(grantingBranch(filter)))))
            assertEquals(filter.toString(), emptyList<String>(), plan.notes)
        }
    }

    @Test
    fun `the card's own entries, several kinds and counters each get their own words`() {
        val card = grantingBranch(AnyFilter(listOf(RaceFilter("F-gone-race"), CategoryFilter("F-gone-cat")))).copy(
            attributeId = "F-gone-attr", categoryIds = listOf("F-gone-cat2"),
            effect = EffectText(clauses = listOf(
                EffectClause(actions = listOf(AddCounterAction(CardScope(selfOnly = true), counterId = "F-gone-counter"))),
                EffectClause(actions = listOf(DestroyAction(CardScope(filters = listOf(RaceFilter("F-gone-race"), CategoryFilter("F-gone-cat"))))))
            ))
        )
        val plan = planImport(Library(master = localMaster), read(CardExchange(master = fileMaster, cards = listOf(card))))
        assertEquals(
            listOf(
                "「光の守護者」に付いている属性・カテゴリが、ファイルにも手元にもありません（取り込んだ後に選び直してください）。",
                "「光の守護者」の効果が、ファイルにも手元にも無い種族・カテゴリを指しています（当てはまるカードが無くなります。取り込んだ後に選び直してください）。",
                "「光の守護者」の効果が、ファイルにも手元にも無いカウンターの種類を使っています（名前が「カウンター」と出ます。動きは変わりません）。"
            ),
            plan.notes
        )
    }

    @Test
    fun `many such cards make one line per kind of problem`() {
        val cards = (1..5).map { grantingBranch(AttributeFilter("F-light"), id = "c$it", name = "守護者$it") } +
            grantingBranch(RaceFilter("F-gone-race"), id = "r", name = "番人")
        val plan = planImport(Library(master = localMaster), read(CardExchange(master = fileMaster, cards = cards)))
        assertEquals(
            listOf(
                "「守護者1」「守護者2」「守護者3」ほか3枚の効果が、ファイルにも手元にも無い属性・種族を指しています" +
                    "（当てはまるカードが無くなります。取り込んだ後に選び直してください）。"
            ),
            plan.notes
        )
    }

    @Test
    fun `a card skipped as the same is not mentioned, an overwrite is`() {
        val card = grantingBranch(AttributeFilter("F-light")).copy(attributeId = "L-dark")
        val same = planImport(Library(master = localMaster, cards = listOf(card)), read(CardExchange(cards = listOf(card))))
        assertEquals(ImportStatus.SAME, same.cards.single().status)
        assertEquals(emptyList<String>(), same.notes)
        val changed = planImport(
            Library(master = localMaster, cards = listOf(card)),
            read(CardExchange(cards = listOf(card.copy(atk = 5))))
        )
        assertEquals(ImportStatus.CONFLICT, changed.cards.single().status)
        assertEquals(1, changed.notes.size)
        assertFalse(changed.notes.single().contains("カウンター"))
    }
}
