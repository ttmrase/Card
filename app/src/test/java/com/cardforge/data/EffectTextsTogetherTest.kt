package com.cardforge.data

import com.cardforge.model.AttributeFilter
import com.cardforge.model.CardDef
import com.cardforge.model.CardKind
import com.cardforge.model.CardScope
import com.cardforge.model.CreateTokenAction
import com.cardforge.model.DamageAction
import com.cardforge.model.DestroyAction
import com.cardforge.model.DrawAction
import com.cardforge.model.EffectClause
import com.cardforge.model.EffectPreset
import com.cardforge.model.EffectText
import com.cardforge.model.Library
import com.cardforge.model.MasterData
import com.cardforge.model.NamedEntry
import com.cardforge.model.PlayerRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 保存した効果の文が、1回の貼り付けにいくつも入っているとき（レビュー RX-4）と、断りの文（RX-6）。
 *
 * チャットの発言を2つまとめてコピーして貼ると、文が2つ入る。以前は初めの1つだけを読み、残りを黙って捨てた。
 * 初めの文が途中で切れていると、黙って2つ目を読んだ。いまは全部を読んで1つにまとめ、読めなかったものがあれば知らせる。
 */
class EffectTextsTogetherTest {

    private fun draw(n: Int) = EffectText(clauses = listOf(EffectClause(actions = listOf(DrawAction(PlayerRef.SELF, n)))))
    private fun damage(n: Int) = EffectText(clauses = listOf(EffectClause(actions = listOf(DamageAction(PlayerRef.OPPONENT, n)))))
    private fun destroy(attributeId: String) =
        EffectText(clauses = listOf(EffectClause(actions = listOf(DestroyAction(CardScope(filters = listOf(AttributeFilter(attributeId))))))))

    private fun textOf(library: Library): String = exportEffectsText(library, library.effectPresets)

    private val a = textOf(Library(effectPresets = listOf(EffectPreset("a1", "Aさんの効果1", draw(1)), EffectPreset("a2", "Aさんの効果2", draw(2)))))
    private val b = textOf(
        Library(
            effectPresets = listOf(
                EffectPreset("b1", "Bさんの効果1", damage(100)), EffectPreset("b2", "Bさんの効果2", damage(200)),
                EffectPreset("b3", "Bさんの効果3", damage(300))
            )
        )
    )

    private fun read(text: String): EffectFile = readEffectFile(text).getOrElse { throw AssertionError(it.message) }
    private fun refusal(text: String): String = readEffectFile(text).exceptionOrNull()!!.also { assertTrue(it is ImportReadError) }.message!!

    // -- いくつもの文 -------------------------------------------------------------------------------------------

    @Test
    fun `two texts copied together from a chat are both read, and the reader says so`() {
        val file = read("Aさん 12:01\n$a\nBさん 12:03\n$b")
        assertEquals(listOf("Aさんの効果1", "Aさんの効果2", "Bさんの効果1", "Bさんの効果2", "Bさんの効果3"), file.effects.map { it.name })
        assertEquals(listOf("保存した効果の文が2つ入っていました。両方を読みました。"), file.notes)
        assertFalse(file.repaired)
        val plan = planEffectImport(Library(), file)
        assertEquals("新しい効果5個", plan.summary)
        assertEquals(5, mergeEffectImport(Library(), plan).library.effectPresets.size)
    }

    @Test
    fun `three texts are all read`() {
        val c = textOf(Library(effectPresets = listOf(EffectPreset("c1", "Cさんの効果", draw(3)))))
        val file = read("$a $b\r\n> $c")
        assertEquals(6, file.effects.size)
        assertEquals(listOf("保存した効果の文が3つ入っていました。全部を読みました。"), file.notes)
    }

    @Test
    fun `one text alone is read without any note, as before`() {
        assertTrue(read(a).notes.isEmpty())
        assertTrue(read("こんにちは {笑}\n$a\nでは、また }}").notes.isEmpty())
    }

    @Test
    fun `when the first text is cut off, the second is read and the reader says one could not be read`() {
        val file = read(a.take(a.length - 30) + "\n" + b)
        assertEquals(listOf("Bさんの効果1", "Bさんの効果2", "Bさんの効果3"), file.effects.map { it.name })
        assertEquals(
            listOf(
                "保存した効果の文が、ほかに1つ入っていましたが、途中で切れているか書き換わっていて読めませんでした。" +
                    "その文は、もう一度そのままコピーして取り込んでください。"
            ),
            file.notes
        )
    }

    @Test
    fun `when the second text is cut off, the first is read and the reader says one could not be read`() {
        val file = read(a + "\n" + b.take(b.length / 2))
        assertEquals(listOf("Aさんの効果1", "Aさんの効果2"), file.effects.map { it.name })
        assertEquals(listOf(EffectImportMessages.damagedTexts(1)), file.notes)
        // 2つとも読め、もう1つが切れているなら、両方の知らせが出る。
        val three = read("$a\n$b\n" + a.take(a.length / 2))
        assertEquals(5, three.effects.size)
        assertEquals(listOf(EffectImportMessages.severalTexts(2), EffectImportMessages.damagedTexts(1)), three.notes)
    }

    @Test
    fun `a text whose quotes were replaced is still read next to one that was not`() {
        val mangled = a.replace('"', '”')
        val file = read("$mangled\n$b")
        assertEquals(5, file.effects.size)
        assertTrue(file.repaired)
        assertEquals(listOf(EffectImportMessages.REPAIRED, EffectImportMessages.severalTexts(2)), file.notes)
        // 直さなくても読める文だけなら、直したとは言わない（挨拶に全角の空白があっても）。
        val plain = read("どうぞ　使ってください\n$a\n$b")
        assertFalse(plain.repaired)
        assertEquals(listOf(EffectImportMessages.severalTexts(2)), plain.notes)
    }

    @Test
    fun `the same id naming different entries in two texts keeps each effect on its own entry`() {
        // 2人の文で、たまたま（か、わざと）同じ ID が別の属性を指している。
        val one = textOf(Library(master = MasterData(attributes = listOf(NamedEntry("x", "闇"))), effectPresets = listOf(EffectPreset("p", "闇を破壊", destroy("x")))))
        val two = textOf(Library(master = MasterData(attributes = listOf(NamedEntry("x", "光"))), effectPresets = listOf(EffectPreset("p", "光を破壊", destroy("x")))))
        val local = Library(master = MasterData(attributes = listOf(NamedEntry("dark", "闇"), NamedEntry("light", "光"))))
        val merged = mergeEffectImport(local, planEffectImport(local, read("$one\n$two"))).library
        assertEquals(listOf("闇を破壊", "光を破壊"), merged.effectPresets.map { it.name })
        assertEquals(destroy("dark"), merged.effectPresets[0].effect)
        assertEquals(destroy("light"), merged.effectPresets[1].effect)
        assertEquals(local.master, merged.master)
        // ID の重なる保存した効果は、どちらも入る（別の ID になる）。
        assertEquals(2, merged.effectPresets.map { it.id }.toSet().size)
        // 手元に無い属性なら、2つとも足す。
        val fresh = mergeEffectImport(Library(), planEffectImport(Library(), read("$one\n$two"))).library
        assertEquals(listOf("闇", "光"), fresh.master.attributes.map { it.name })
        assertEquals(fresh.master.attributes.map { destroy(it.id) }, fresh.effectPresets.map { it.effect })
    }

    @Test
    fun `the same id naming the same entry in two texts is one entry`() {
        val master = MasterData(attributes = listOf(NamedEntry("x", "闇")))
        val one = textOf(Library(master = master, effectPresets = listOf(EffectPreset("p1", "闇を破壊", destroy("x")))))
        val two = textOf(Library(master = master, effectPresets = listOf(EffectPreset("p2", "闇をもう1体破壊", destroy("x")))))
        val file = read("$one\n$two")
        assertEquals(master, file.master)
        assertEquals(listOf(destroy("x"), destroy("x")), file.effects.map { it.effect })
    }

    @Test
    fun `a token with the same id and another name in the second text is kept apart`() {
        fun make(tokenName: String, effectName: String): String {
            val token = CardDef(id = "tok", name = tokenName, kind = CardKind.MONSTER, level = 1, isToken = true)
            val effect = EffectText(clauses = listOf(EffectClause(actions = listOf(CreateTokenAction(tokenCardId = "tok")))))
            return textOf(Library(cards = listOf(token), effectPresets = listOf(EffectPreset("p-$tokenName", effectName, effect))))
        }
        val file = read(make("羊トークン", "羊を出す") + "\n" + make("狼トークン", "狼を出す"))
        assertEquals(listOf("羊トークン", "狼トークン"), file.tokens.map { it.name })
        assertEquals(2, file.tokens.map { it.id }.toSet().size)
        val made = file.effects.map { (it.effect.clauses.single().actions.single() as CreateTokenAction).tokenCardId }
        assertEquals(file.tokens.map { it.id }, made)
    }

    @Test
    fun `an effect that is in both texts is kept once`() {
        val file = read("$a\n$a\n$b")
        assertEquals(5, file.effects.size)
        assertEquals(
            listOf("保存した効果の文が3つ入っていました。全部を読みました。", "同じ効果が重ねて入っていたので、2個分は1つにまとめました。"),
            file.notes
        )
    }

    @Test
    fun `the cap on the number of effects is for all texts together`() {
        fun many(prefix: String, count: Int) =
            textOf(Library(effectPresets = List(count) { EffectPreset("$prefix$it", "$prefix$it", damage(it + 1)) }))
        val file = read(many("a", 1500) + "\n" + many("b", 1500))
        assertEquals(MAX_EFFECTS_PER_FILE, file.effects.size)
        assertEquals("b499", file.effects.last().name)
        assertTrue(file.notes.toString(), file.notes.any { it.startsWith("効果が多すぎるので、初めの${MAX_EFFECTS_PER_FILE}個だけを読みました（残りの1000個は読んでいません）") })
    }

    @Test
    fun `more texts than the reader looks for are reported, not dropped in silence`() {
        val texts = (1..40).map { i -> textOf(Library(effectPresets = listOf(EffectPreset("p$i", "効果$i", draw(i))))) }
        val file = read(texts.joinToString("\n"))
        assertEquals((1..32).map { "効果$it" }, file.effects.map { it.name })
        assertTrue(file.notes.toString(), file.notes.contains(EffectImportMessages.TOO_MANY_TEXTS))
        // ちょうど収まる数なら、言わない。
        assertFalse(read(texts.take(32).joinToString("\n")).notes.contains(EffectImportMessages.TOO_MANY_TEXTS))
    }

    @Test
    fun `a card file next to an effect text is not read, and the reader says so`() {
        val cards = """{"formatVersion":1,"master":{},"cards":[],"decks":[]}"""
        val file = read("$a\n$cards")
        assertEquals(2, file.effects.size)
        assertFalse(file.fromCardFile)
        assertEquals(listOf(EffectImportMessages.CARD_FILE_NOT_READ), file.notes)
        // 順が逆でも同じ（保存した効果の文を読む）。
        assertEquals(file.effects, read("$cards\n$a").effects)
    }

    @Test
    fun `texts without effects next to one with effects do not stop the import`() {
        val empty = """{"file":"cardforge-effects","formatVersion":1,"effects":[]}"""
        assertEquals(2, read("$empty\n$a").effects.size)
        assertEquals(EffectImportMessages.NO_EFFECTS, refusal("$empty\n$empty"))
    }

    // -- 断りの文（RX-6）-----------------------------------------------------------------------------------------

    @Test
    fun `the tail half of a genuine text is called damaged, not somebody else's`() {
        for (text in listOf(a, b)) {
            for (cut in listOf(text.length / 2, text.length / 3, text.length * 2 / 3, 10)) {
                assertEquals("cut at $cut", EffectImportMessages.DAMAGED, refusal(text.drop(cut)))
            }
        }
        // 印の文字が残っている（引用符の中に空白が入った、など）なら、やはり「書き換わっている」。
        assertEquals(EffectImportMessages.DAMAGED, refusal("""{"file":"cardforge-effects ","effects":[]}"""))
        // よその JSON は、これまでどおり。
        assertEquals(EffectImportMessages.NOT_OURS, refusal("""{"hello":"world"}"""))
        assertEquals(EffectImportMessages.NOT_OURS, refusal("""こんにちは [1,2,3] {"x":{"y":[1,{"z":2}]}} では"""))
    }

    @Test
    fun `a refusal where nothing was readable does not say that the rest will be imported`() {
        val unknown = a.replace("\"type\":\"draw\"", "\"type\":\"draw-twice\"")
        val message = refusal(unknown)
        assertEquals(
            listOf(
                EffectImportMessages.NONE_READABLE,
                "この版では読めない効果が2個ありました（「Aさんの効果1」「Aさんの効果2」）。新しい版のアプリで作ったか、文が途中で書き換わっています。",
                EffectImportMessages.NONE_READABLE_NEWER
            ),
            message.lines()
        )
        assertFalse(message, message.contains("それ以外を取り込みます"))
        // 読める効果が残っているなら、これまでどおり「それ以外を取り込みます」。
        val oneLeft = read(a.replaceFirst("\"type\":\"draw\"", "\"type\":\"draw-twice\""))
        assertEquals(
            listOf("この版では読めない効果が1個ありました（「Aさんの効果1」）。新しい版のアプリで作ったか、文が途中で書き換わっています。それ以外を取り込みます。"),
            oneLeft.notes
        )
        // 処理の無い効果だけ。
        val hollow = refusal("""{"file":"cardforge-effects","effects":[{"name":"空","effect":{"clauses":[{"actions":[]}]}}]}""")
        assertEquals(
            listOf(EffectImportMessages.NONE_READABLE, "処理の無い効果が1個ありました（「空」）。この効果は取り込みません。", EffectImportMessages.NONE_READABLE_ASK),
            hollow.lines()
        )
    }

    @Test
    fun `every refusal ends with what to do next`() {
        val refusals = listOf(
            EffectImportMessages.EMPTY, EffectImportMessages.TOO_LARGE, EffectImportMessages.NO_JSON, EffectImportMessages.DAMAGED,
            EffectImportMessages.TOO_DEEP, EffectImportMessages.NOT_OURS, EffectImportMessages.CARD_FILE, EffectImportMessages.NO_EFFECTS,
            EffectImportMessages.UNEXPECTED, EffectImportMessages.NONE_READABLE_NEWER, EffectImportMessages.NONE_READABLE_ASK
        )
        for (sentence in refusals) assertTrue(sentence, sentence.endsWith("ください。"))
        // 読む側が実際に返す文も、その文そのもの。
        assertEquals(EffectImportMessages.TOO_DEEP, refusal("{\"a\":" + "[".repeat(2000) + "]".repeat(2000) + "}"))
        assertEquals(EffectImportMessages.NO_EFFECTS, refusal("""{"file":"cardforge-effects","formatVersion":1,"effects":[]}"""))
    }

    @Test
    fun `the card import still says that the rest is imported when a saved effect in the file is unreadable`() {
        val file = """{"formatVersion":2,"master":{},"cards":[],"decks":[],"effectPresets":[""" +
            """{"id":"e","name":"未来","effect":{"clauses":[{"actions":[{"type":"timeTravel"}]}]}}]}"""
        val notes = readImportFile(file).getOrThrow().notes
        assertTrue(notes.toString(), notes.any { it.startsWith("この版では読めない効果が1個ありました（「未来」）") && it.endsWith("それ以外を取り込みます。") })
    }
}
