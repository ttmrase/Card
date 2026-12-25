package com.cardforge

import com.cardforge.game.CpuCardPrint
import com.cardforge.learn.CheckTally
import com.cardforge.learn.CheckVerdict
import com.cardforge.learn.CheckedModel
import com.cardforge.learn.CpuTraining
import com.cardforge.learn.CpuTrainingFile
import com.cardforge.learn.CpuTrainingHolder
import com.cardforge.learn.CpuTrainingStore
import com.cardforge.learn.TrainedCard
import com.cardforge.learn.TrainedModel
import com.cardforge.learn.TrainingCore
import com.cardforge.learn.TrainingLoad
import com.cardforge.learn.TrainingSettings
import com.cardforge.learn.TrainingStoreForgotten
import com.cardforge.learn.TrainingTotals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

/**
 * 「CPUを鍛える」のファイル（[CpuTrainingStore]）：読み書きの往復、直したカード・消したカード、壊れた・ありえないファイル、
 * 途中で落ちる書き込み、二人の書き手、忘れる、鍛え方の決めごとが変わったとき（A1-R3・R4・R7・R8・R10）。
 */
class TrainingStoreTest {

    private val starter by lazy { LearnLibraries.byName("starter") }

    private fun dir(): File = Files.createTempDirectory("cpu-training").toFile().also { it.deleteOnExit() }

    /** 学んだ CPU（スターターのデッキのカードに値、重み2つ）と、20 組「強い」と出た確かめ。 */
    private fun sampleFile(): CpuTrainingFile {
        val lib = starter.library
        val ids = starter.trainDecks.flatMap { it.cardIds }.distinct().sorted()
        val cards = ids.mapIndexed { i, id -> TrainedCard(id, CpuCardPrint.of(lib.card(id)!!), 30.0 * (i % 7) - 90, 12.5 * (i % 5)) }
        val model = TrainedModel(mapOf("incoming" to 0.56, "minGain" to 34.0), cards, games = 1600)
        val tally = List(20) { 10 to 16 }.fold(CheckTally()) { t, (w, n) -> t.plusGroup(w, n, 16) }.looked()
        val checked = CheckedModel(model, "OFF", tally, tally.verdict(), 1_700_000_000_000L)
        // 判定の番号はファイルの通しの数（looks）を超えない（版 2）。
        return CpuTrainingFile(play = checked, totals = TrainingTotals(games = 1600, sessions = 3, lastAt = 1_700_000_000_000L), looks = 1)
    }

    private fun write(dir: File, text: String) = File(dir, CpuTrainingFile.FILE_NAME).writeText(text)

    @Test
    fun `a saved file reads back the same`() {
        val d = dir()
        val store = CpuTrainingStore(d)
        val f = sampleFile()
        store.update { f }
        val back = store.load()
        assertTrue(back is TrainingLoad.Ok)
        assertEquals(f, (back as TrainingLoad.Ok).file)
        assertEquals(CheckVerdict.STRONGER, back.file.play!!.verdict)
        // 対戦の口：強いと出たので、既定で使う。重みとカードの値がそのまま入る。
        val t = CpuTraining.tuningFor(starter.library, store)
        assertNotNull(t)
        assertEquals(0.56, t!!.weights.incoming, 1e-12)
        assertEquals(f.play!!.model.cards.count { it.field != 0.0 || it.hand != 0.0 }, t.cards.size)
        // 種類と版はいつも書く。
        val text = store.file.readText()
        assertTrue(text, text.contains("\"kind\":\"cardforge.cpu-training\"") && text.contains("\"format\":${CpuTrainingFile.FORMAT}"))
    }

    @Test
    fun `an edited card starts again and a deleted card is dropped`() {
        val lib = starter.library
        val f = sampleFile()
        val edited = f.play!!.model.cards.first { it.field != 0.0 }.id
        val deleted = f.play!!.model.cards.last { it.field != 0.0 && it.id != edited }.id
        val changed = lib.copy(cards = lib.cards.mapNotNull {
            when (it.id) {
                edited -> it.copy(atk = it.atk + 1000)
                deleted -> null
                else -> it
            }
        })
        // 対戦の口：直したカードと消したカードの値は使わない。ほかは使う。
        val t = CpuTraining.tuningFor(changed, f)!!
        assertFalse(t.cards.containsKey(edited))
        assertFalse(t.cards.containsKey(deleted))
        val s = CpuTraining.summary(changed, f)
        assertEquals(2, s.cardsDropped)
        assertEquals(f.play!!.model.cards.count { it.field != 0.0 || it.hand != 0.0 } - 2, s.cardsWithValues)
        // 見た目だけの書き換え（フレーバー・絵）は、値を残す。
        val cosmetic = lib.copy(cards = lib.cards.map { if (it.id == edited) it.copy(flavor = "書き換えた") else it })
        assertTrue(CpuTraining.tuningFor(cosmetic, f)!!.cards.containsKey(edited))

        // 鍛える続き（A1-R4）：直したカードの並びの値は 0 から、消したカードは並びから落ちる。続けて何局打っても戻らない。
        val decks = starter.trainDecks
        val core0 = TrainingCore(lib, decks, null, TrainingSettings.PRODUCT)
        val x = core0.snapshot.current.indices.map { i -> if (i < 13) 0.0 else 1.0 }
        val stored = core0.snapshot.copy(current = x, champion = x, league = listOf(x))
        val core1 = TrainingCore(changed, decks, stored, TrainingSettings.PRODUCT)
        val note = core1.resume
        assertEquals(1, note.cardsReset)
        assertEquals(1, note.cardsDropped)
        val m = core1.champion
        assertNull(m.cards.firstOrNull { it.id == deleted })
        assertNull(m.cards.firstOrNull { it.id == edited })
        assertEquals(m.cards.size, core1.snapshot.cards.size - 1)
        assertTrue(m.cards.all { it.print == CpuCardPrint.of(changed.card(it.id)!!) })
        // 直したカードの並びは、学び直した値だけを持ち、前の指紋で戻ることはない。
        val slot = core1.snapshot.cards.indexOfFirst { it.id == edited }
        assertEquals(CpuCardPrint.of(changed.card(edited)!!), core1.snapshot.cards[slot].print)
        assertEquals(0.0, core1.snapshot.champion[13 + 2 * slot], 0.0)
        assertEquals(0.0, core1.snapshot.league[0][13 + 2 * slot + 1], 0.0)
    }

    @Test
    fun `damaged and absurd files are refused and never applied`() {
        val good = CpuTrainingFile.encode(sampleFile())
        val bad = linkedMapOf(
            "truncated" to good.take(good.length / 2),
            "empty" to "",
            "garbage" to "{{{{",
            "not ours" to """{"cards":[],"decks":[]}""",
            "newer" to good.replace("\"format\":${CpuTrainingFile.FORMAT}", "\"format\":${CpuTrainingFile.FORMAT + 1}"),
            "huge weight" to good.replace("\"incoming\":0.56", "\"incoming\":1.0E300"),
            "negative gain" to good.replace("\"minGain\":34.0", "\"minGain\":-1.0E9"),
            "nan" to good.replace("\"incoming\":0.56", "\"incoming\":NaN"),
            "card value" to good.replaceFirst(Regex("\"field\":-?[0-9.]+"), "\"field\":5000.0"),
            "verdict" to good.replace("\"verdict\":\"STRONGER\"", "\"verdict\":\"WEAKER\""),
            "tally" to good.replace(Regex("\"wins\":[0-9]+"), "\"wins\":9999"),
            "negative totals" to good.replace("\"games\":1600,\"sessions\"", "\"games\":-5,\"sessions\"")
        )
        for ((label, text) in bad) {
            assertTrue("$label did not change the text", text != good)
            val d = dir()
            write(d, text)
            val store = CpuTrainingStore(d)
            val l = store.load()
            assertTrue("$label: $l", l is TrainingLoad.Refused)
            assertNull(label, CpuTraining.tuningFor(starter.library, store))
            assertNotNull(label, CpuTraining.refusal(starter.library, store))
            assertNotNull(label, CpuTraining.summary(starter.library, store).fileProblem)
            // 使わないファイルは書き換えない。
            store.update { it.copy(nextCheckGroup = 5) }
            assertEquals(label, text, store.file.readText())
            // 忘れれば、また使える。
            CpuTraining.forget(store)
            assertTrue(label, store.load() is TrainingLoad.Ok)
        }
        // 確かめ：同じ置き換えを正しい値ですると読める（置き換えそのものは壊していない）。
        val d = dir()
        write(d, good.replace("\"incoming\":0.56", "\"incoming\":0.6"))
        assertTrue(CpuTrainingStore(d).load() is TrainingLoad.Ok)
    }

    @Test
    fun `a write that dies in the middle leaves the old file readable`() {
        val d = dir()
        val first = sampleFile()
        CpuTrainingStore(d).update { first }
        val before = File(d, CpuTrainingFile.FILE_NAME).readText()
        val dying = CpuTrainingStore(d) { target: File, bytes: ByteArray ->
            target.outputStream().use { it.write(bytes, 0, bytes.size / 2) }
            throw IOException("power lost")
        }
        try {
            dying.update { it.copy(totals = it.totals.copy(games = 9999)) }
            fail("the write should have failed")
        } catch (e: IOException) {
            assertEquals("power lost", e.message)
        }
        assertEquals(before, File(d, CpuTrainingFile.FILE_NAME).readText())
        val l = CpuTrainingStore(d).load()
        assertTrue(l is TrainingLoad.Ok)
        assertEquals(first, (l as TrainingLoad.Ok).file)
        // 書きかけの一時ファイルは残らない。
        assertEquals(listOf(CpuTrainingFile.FILE_NAME, "cpu-training.json.lock").sorted(), d.list()!!.sorted())
    }

    @Test
    fun `two writers at once lose nothing`() {
        val d = dir()
        val a = CpuTrainingStore(d)
        val b = CpuTrainingStore(d)
        a.update { sampleFile() }
        val n = 150
        val errors = java.util.concurrent.ConcurrentLinkedQueue<Throwable>()
        val t1 = Thread { runCatching { repeat(n) { a.update { f -> f.copy(totals = f.totals.copy(games = f.totals.games + 1)) } } }.onFailure { errors += it } }
        val t2 = Thread { runCatching { repeat(n) { b.update { f -> f.copy(nextCheckGroup = f.nextCheckGroup + 1) } } }.onFailure { errors += it } }
        val reader = Thread {
            // 錠を取らずにファイルを直接読む：名前の付け替えで置き換えるので、いつ読んでも全部そろったファイル。
            runCatching {
                repeat(300) {
                    val l = CpuTrainingStore.decode(File(d, CpuTrainingFile.FILE_NAME).readText())
                    if (l !is TrainingLoad.Ok) error("read $l")
                }
            }.onFailure { errors += it }
        }
        t1.start(); t2.start(); reader.start()
        t1.join(); t2.join(); reader.join()
        assertTrue(errors.toString(), errors.isEmpty())
        val f = (a.load() as TrainingLoad.Ok).file
        assertEquals(1600 + n, f.totals.games)
        assertEquals(n.toLong(), f.nextCheckGroup)
    }

    @Test
    fun `forgetting removes everything and turns away a later write of an older session`() {
        val d = dir()
        val store = CpuTrainingStore(d)
        store.update { sampleFile() }
        val since = store.generation
        CpuTraining.forget(store)
        assertFalse(store.file.exists())
        assertNull(CpuTraining.tuningFor(starter.library, store))
        assertFalse(CpuTraining.summary(starter.library, store).trained)
        try {
            store.update(since) { sampleFile() }
            fail("a write after forget must be refused")
        } catch (e: TrainingStoreForgotten) {
        }
        assertFalse(store.file.exists())
    }

    @Test
    fun `the switch follows the player and goes back to the default for a new model`() {
        val d = dir()
        val store = CpuTrainingStore(d)
        val f = sampleFile()
        store.update { f }
        assertNotNull(CpuTraining.tuningFor(starter.library, store))
        assertTrue(CpuTraining.setUse(store, false))
        assertNull(CpuTraining.tuningFor(starter.library, store))
        assertTrue(CpuTraining.summary(starter.library, store).chosenByPlayer)
        // 差が見えない CPU：既定では使わない。プレイヤーは使うこともできる。
        val even = List(20) { if (it % 2 == 0) 11 to 16 else 5 to 16 }.fold(CheckTally()) { t, (w, n) -> t.plusGroup(w, n, 16) }.looked()
        val other = f.play!!.copy(model = f.play!!.model.copy(weights = mapOf("incoming" to 0.6)), tally = even, verdict = even.verdict())
        store.update { it.copy(play = other) }
        assertEquals(CheckVerdict.NO_DIFFERENCE, other.verdict)
        // 前の CPU についての「使わない」は、新しい CPU には効かない（既定：差が無いので使わない）。
        assertFalse(CpuTraining.summary(starter.library, store).chosenByPlayer)
        assertNull(CpuTraining.tuningFor(starter.library, store))
        assertTrue(CpuTraining.setUse(store, true))
        assertNotNull(CpuTraining.tuningFor(starter.library, store))
        CpuTraining.clearUseChoice(store)
        assertNull(CpuTraining.tuningFor(starter.library, store))
    }

    @Test
    fun `the summary warns when the chosen time cannot reach a first champion`() {
        val fresh = CpuTraining.summary(starter.library, CpuTrainingFile())
        assertFalse(fresh.trained)
        assertEquals(listOf("まだ鍛えていません。"), fresh.lines)
        assertNotNull(fresh.adviceFor(5))
        val slow = CpuTraining.summary(starter.library, CpuTrainingFile(totals = TrainingTotals(games = 40, sessions = 1, gamesPerMinute = 20.0)))
        // 5 分 × 20 局 × 0.7 = 70 局、これまでと合わせて 110 局：まだ足りない。
        assertEquals(70, slow.estimateGames(5))
        assertTrue(slow.adviceFor(5)!!.contains("まだ足りません"))
        val fast = CpuTraining.summary(starter.library, CpuTrainingFile(totals = TrainingTotals(games = 4000, sessions = 5, gamesPerMinute = 200.0)))
        assertNull(fast.adviceFor(15))
    }

    @Test
    fun `a change of the training settings keeps what was learned`() {
        val lib = starter.library
        val decks = starter.trainDecks
        val core0 = TrainingCore(lib, decks, null, TrainingSettings.PRODUCT)
        val x = core0.snapshot.current.indices.map { i -> ((i % 9) - 4) * 0.25 }
        val stored = core0.snapshot.copy(current = x, champion = x, iteration = 420, games = 1600)
        val newer = TrainingSettings.PRODUCT.copy(version = 2, gateGames = 30, batchPairs = 4)
        val core1 = TrainingCore(lib, decks, stored, newer)
        assertTrue(core1.resume.settingsChanged)
        assertEquals(x, core1.snapshot.champion)
        assertEquals(x, core1.snapshot.current)
        assertEquals(1600, core1.snapshot.games)
        assertEquals(newer, core1.snapshot.settings)
        assertEquals(core0.model(x).key, core1.champion.key)
    }

    @Test
    fun `the file stays small for a bigger library too`() {
        // 生成カードのライブラリ（デッキ 2 つ、カード 30 種ほど）。ID は長い UUID に戻す（ユーザーのライブラリと同じ長さ）。
        val lib = LearnLibraries.byName("burn")
        val core = TrainingCore(lib.library, lib.trainDecks, null, TrainingSettings.PRODUCT)
        val x = core.snapshot.current.indices.map { i -> TrainingCore.quantize(((i * 37) % 23 - 11) * 0.123457) }
        val uuid = { i: Int -> java.util.UUID.nameUUIDFromBytes(byteArrayOf(i.toByte())).toString() }
        val snap = core.snapshot.copy(
            cards = core.snapshot.cards.mapIndexed { i, s -> s.copy(id = uuid(i)) },
            current = x, champion = x, league = List(4) { x }, games = 5000, iteration = 1500
        )
        val model = core.model(x).let { m -> m.copy(cards = m.cards.mapIndexed { i, c -> c.copy(id = uuid(i)) }) }
        val tally = List(250) { 9 to 16 }.fold(CheckTally()) { t, (w, n) -> t.plusGroup(w, n, 16) }.looked()
        val checked = CheckedModel(model, "OFF", tally, tally.verdict(), 1_700_000_000_000L)
        val f = CpuTrainingFile(trainer = snap, play = checked, candidate = checked, totals = TrainingTotals(games = 99_999, sessions = 99))
        val bytes = CpuTrainingFile.encode(f).toByteArray().size
        println("cpu-training.json, burn decks (${snap.cards.size} cards, UUID ids): $bytes bytes")
        assertTrue("$bytes", bytes < 40_000)
    }

    @Test
    fun `the file stays small`() {
        // スターターの 2 デッキ（カード 20 種ほど）で、鍛える途中・リーグ 4・確かめの途中・使う CPU と候補の全部を入れた大きさ。
        val lib = starter.library
        val core = TrainingCore(lib, starter.trainDecks, null, TrainingSettings.PRODUCT)
        val x = core.snapshot.current.indices.map { i -> TrainingCore.quantize(((i * 37) % 23 - 11) * 0.123457) }
        val snap = core.snapshot.copy(current = x, champion = x, league = List(4) { x }, games = 5000, iteration = 1500)
        val f = sampleFile().let { it.copy(trainer = snap, candidate = it.play) }
        val bytes = CpuTrainingFile.encode(f).toByteArray().size
        println("cpu-training.json, starter decks (${snap.cards.size} cards): $bytes bytes")
        assertTrue("$bytes", bytes < 20_000)
    }

    /**
     * 読むだけの呼び出し（説明・断り・対戦の口・読む・忘れる）は、鍛えたことの無い端末にフォルダーも錠のファイルも作らない
     * （独立の確かめ pc の PC-5）。書けば、フォルダーとファイルができる。
     */
    @Test
    fun `reading calls leave no folder and no lock file behind`() {
        val folder = File(dir(), "cpu-training")
        val lib = starter.library.copy(decks = starter.trainDecks)
        val holder = CpuTrainingHolder(folder) { lib }
        assertNull(holder.refusal())
        assertFalse(holder.summary().trained)
        assertNull(holder.duelTuning())
        assertNull(CpuTraining.tuningFor(lib, holder.store))
        assertTrue(holder.store.load() is TrainingLoad.Ok)
        holder.forget()
        assertFalse("reading created ${folder.listFiles()?.map { it.name }}", folder.exists())
        holder.store.update { sampleFile() }
        assertTrue(holder.store.file.exists())
        holder.forget()
        assertFalse(holder.store.file.exists())
    }
}
