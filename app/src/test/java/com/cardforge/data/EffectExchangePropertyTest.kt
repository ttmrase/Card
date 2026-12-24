package com.cardforge.data

import com.cardforge.EffectGen
import com.cardforge.RgCardGen
import com.cardforge.model.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * 保存した効果の書き出しと取り込みを、たくさんの効果と壊した文で確かめる。
 *
 * - 往復: 生成した効果（[EffectGen] と、生成したカードのテストの [RgCardGen]）2,000個以上を書き出し、空のライブラリに
 *   取り込むと、同じ効果（ID・名前・中身）になる。1つずつ書き出して、チャットで崩れた形にしても同じ。
 * - 壊した文: 正しい文を1万回、途中で切る・文字を消す・足す・入れ替える。どれも例外を投げず、止まらず、記憶も増え続けない。
 */
class EffectExchangePropertyTest {

    private val base = RgCardGen.base()

    /** 生成した効果。EffectGen（効果番号・制限・場合分けの形）と RgCardGen（効果の型を全部使う）。 */
    private fun generated(): List<EffectPreset> {
        val out = mutableListOf<EffectText>()
        val gen = EffectGen(20261223)
        repeat(1200) { out += gen.effect() }
        val tokens = base.cards.filter { it.isToken }.map { it.id }
        for (seed in 1L..400L) {
            val rg = RgCardGen(seed, base.master, tokens)
            CardKind.entries.forEach { out += rg.effect(it) }
        }
        return out.mapIndexed { i, e -> EffectPreset("gen-$i", "生成$i", e) }
    }

    @Test
    fun `thousands of generated effects come back equal through export and import`() {
        val all = generated()
        val usable = all.filter { !it.effect.isEmpty }
        assertTrue("usable=${usable.size}", usable.size >= 2000)
        val source = base.copy(effectPresets = all)
        var imported = Library()
        // 100個ずつの文にして、空のライブラリへ順に取り込む。
        all.chunked(100).forEach { chunk ->
            val file = readEffectFile(exportEffectsText(source, chunk)).getOrThrow()
            val empty = chunk.count { it.effect.isEmpty }
            if (empty > 0) assertTrue(file.notes.toString(), file.notes.any { it.startsWith("処理の無い効果が${empty}個ありました") })
            val plan = planEffectImport(imported, file)
            assertTrue(plan.effects.all { it.status == ImportStatus.NEW })
            imported = mergeEffectImport(imported, plan).library
        }
        assertEquals(usable, imported.effectPresets)
        // 指している属性などは、元のライブラリと同じ ID・名前で足されている。
        MasterKind.entries.forEach { kind ->
            val ids = imported.master.entries(kind).map { it.id }.toSet()
            assertEquals(base.master.entries(kind).filter { it.id in ids }, imported.master.entries(kind).sortedBy { e -> base.master.entries(kind).indexOfFirst { it.id == e.id } })
        }
    }

    @Test
    fun `single shared effects survive the damage a chat app does`() {
        val rng = Random(7)
        val usable = generated().filter { !it.effect.isEmpty }.shuffled(rng).take(400)
        for (preset in usable) {
            val text = exportEffectsText(base, listOf(preset))
            assertTrue(!text.contains('\n'))
            val width = rng.nextInt(20, 120)
            val damaged = when (rng.nextInt(4)) {
                0 -> "これ使ってみて！\r\n" + text.chunked(width).joinToString("\r\n") + "\r\n\r\nby 名無し"
                1 -> "\uFEFF" + text.replace("\"", "”")
                2 -> text.replace(",", ",\u00A0").chunked(width).joinToString("\n")
                else -> "> 引用\n$text\n}}"
            }
            val file = readEffectFile(damaged).getOrElse { throw AssertionError("${preset.name}: ${it.message}\n$damaged") }
            val item = file.effects.single()
            assertEquals(preset.name, item.name)
            assertEquals(preset.name, preset.effect, item.effect)
        }
    }

    /** 正しい文を壊す。 */
    private fun mutate(text: String, rng: Random): String {
        if (text.isEmpty()) return text
        val pool = "{}[]\":,.-0123456789aeltrufnsx 、。“”＂\u00A0\u200B\n\\"
        fun pos() = rng.nextInt(text.length)
        return when (rng.nextInt(8)) {
            0 -> text.take(pos())                                                     // 途中で切る
            1 -> text.drop(pos())                                                     // 頭が欠ける
            2 -> pos().let { text.removeRange(it, minOf(text.length, it + rng.nextInt(1, 6))) }
            3 -> pos().let { text.substring(0, it) + pool[rng.nextInt(pool.length)] + text.substring(it) }
            4 -> pos().let { text.substring(0, it) + pool[rng.nextInt(pool.length)] + text.substring(it + 1) }
            5 -> { val a = pos(); val b = pos(); val (x, y) = minOf(a, b) to maxOf(a, b); text.substring(0, y) + text.substring(x, y) + text.substring(y) }
            6 -> { val a = pos(); val b = pos(); val (x, y) = minOf(a, b) to maxOf(a, b); text.substring(0, x) + text.substring(y) + text.substring(x, y) }
            else -> buildString { text.forEach { c -> append(if (rng.nextInt(60) == 0) pool[rng.nextInt(pool.length)] else c) } }
        }.let { if (rng.nextInt(5) == 0) mutate(it, rng) else it }
    }

    @Test(timeout = 600_000)
    fun `ten thousand broken texts never throw, never hang and do not pile up memory`() {
        val usable = generated().filter { !it.effect.isEmpty }
        val rng = Random(41)
        val source = base.copy(effectPresets = usable)
        val valid = List(24) { i -> exportEffectsText(source, usable.shuffled(rng).take(1 + i % 3)) } +
            repoText(source)
        val library = Library(master = base.master, cards = base.cards, effectPresets = usable.take(30))
        val runtime = Runtime.getRuntime()
        fun used(): Long { System.gc(); return runtime.totalMemory() - runtime.freeMemory() }
        val startMemory = used()
        var refused = 0
        var planned = 0
        var slowest = 0L
        repeat(10_000) { n ->
            val text = mutate(valid[n % valid.size], rng)
            val started = System.nanoTime()
            try {
                val read = readEffectFile(text)
                read.onSuccess { file ->
                    val plan = planEffectImport(library, file)
                    plan.summary
                    plan.notes
                    mergeEffectImport(library, plan, EffectImportChoices().withAllConflicts(ConflictChoice.entries[n % 3]))
                    planned++
                }.onFailure {
                    assertTrue(it.toString(), it is ImportReadError && !it.message.isNullOrBlank())
                    refused++
                }
            } catch (t: Throwable) {
                throw AssertionError("mutation $n threw ${t::class.simpleName}: ${t.message}\n${text.take(400)}", t)
            }
            slowest = maxOf(slowest, System.nanoTime() - started)
            if (n % 2500 == 2499) {
                val grown = used() - startMemory
                assertTrue("memory grew by ${grown / 1_000_000} MB after ${n + 1}", grown < 256L * 1024 * 1024)
            }
        }
        assertTrue("refused=$refused planned=$planned", refused > 1000 && planned > 1000)
        assertTrue("slowest call ${slowest / 1_000_000} ms", slowest < 5_000_000_000L)
    }

    /** 全部の書き出し（カードの書き出しファイルに保存した効果が入ったもの）も、壊す元にする。 */
    private fun repoText(source: Library): String {
        val small = source.copy(cards = source.cards.take(5), decks = emptyList(), effectPresets = source.effectPresets.take(3))
        val dir = kotlin.io.path.createTempDirectory("effect-prop").toFile()
        dir.resolve("library.json").writeText(kotlinx.serialization.json.Json { encodeDefaults = true }.encodeToString(Library.serializer(), small))
        val repo = LibraryRepository(dir, null, kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)).also { it.load() }
        return repo.exportAll().also { dir.deleteRecursively() }
    }

    @Test(timeout = 120_000)
    fun `huge and pathological texts are refused quickly`() {
        val cases = listOf(
            "x".repeat(MAX_EFFECT_IMPORT_CHARS + 1),
            "{".repeat(MAX_EFFECT_IMPORT_CHARS),
            "{\"a\":\"" + "y".repeat(MAX_EFFECT_IMPORT_CHARS - 10),
            "{\"".repeat(MAX_EFFECT_IMPORT_CHARS / 2),
            "[" .repeat(100_000) + "{\"file\":\"cardforge-effects\"}",
            "{\"file\":\"cardforge-effects\",\"effects\":[" + List(200_000) { "1" }.joinToString(",") + "]}"
        )
        for (text in cases) {
            val started = System.nanoTime()
            val result = readEffectFile(text)
            val ms = (System.nanoTime() - started) / 1_000_000
            assertTrue("${text.take(40)}… took $ms ms", ms < 20_000)
            assertTrue(text.take(40), result.isFailure && result.exceptionOrNull() is ImportReadError)
        }
    }
}
