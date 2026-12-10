package com.cardforge.audio

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 効果音の一覧。
 *
 * [peak] は仕上げの最大音量（0〜1）。[priority] は同時に鳴らしきれないときに残す順
 * （大きいほど残す）。[minGapMs] は同じ音を続けて鳴らすときの最短の間隔。
 */
enum class Sfx(
    val peak: Float,
    val priority: Int,
    val minGapMs: Int,
    val group: Group,
    val tier: Tier,
    /** 山を潰す強さ。打撃のように一瞬だけ大きい音を、同じ最大音量のまま大きく聞かせる。 */
    val squash: Double = 0.0
) {
    // -- 盤面の出来事 --
    TURN_MINE(0.52f, 7, 400, Group.DUEL, Tier.MID),
    TURN_OPP(0.61f, 7, 400, Group.DUEL, Tier.MID),
    SUMMON(0.76f, 6, 120, Group.DUEL, Tier.MAJOR, squash = 2.0),
    ACTIVATE(0.56f, 6, 150, Group.DUEL, Tier.MID),
    ACTIVATE_TRAP(0.52f, 6, 150, Group.DUEL, Tier.MID),
    ATTACK_SWING(0.36f, 5, 120, Group.DUEL, Tier.MINOR),
    ATTACK_HIT(0.95f, 8, 90, Group.DUEL, Tier.MAJOR, squash = 2.6),
    TARGET(0.31f, 3, 90, Group.DUEL, Tier.MINOR),
    DESTROY(0.95f, 8, 90, Group.DUEL, Tier.MAJOR, squash = 2.6),
    GRAVEYARD(0.53f, 3, 90, Group.DUEL, Tier.MINOR),
    BANISH(0.67f, 5, 110, Group.DUEL, Tier.MID),
    RETURN(0.41f, 3, 90, Group.DUEL, Tier.MINOR),
    VANISH(0.41f, 3, 90, Group.DUEL, Tier.MINOR),
    DAMAGE(0.92f, 8, 120, Group.DUEL, Tier.MAJOR, squash = 2.6),
    DAMAGE_BIG(0.95f, 9, 200, Group.DUEL, Tier.MAJOR, squash = 2.8),
    RECOVER(0.50f, 6, 150, Group.DUEL, Tier.MID),
    DRAW(0.44f, 3, 60, Group.DUEL, Tier.MINOR),
    SET(0.61f, 4, 80, Group.DUEL, Tier.MINOR, squash = 1.0),
    FLIP(0.38f, 4, 80, Group.DUEL, Tier.MINOR),
    POSITION(0.62f, 3, 80, Group.DUEL, Tier.MINOR),
    PHASE(0.34f, 3, 120, Group.DUEL, Tier.MINOR),
    PHASE_BATTLE(0.80f, 5, 200, Group.DUEL, Tier.MID, squash = 1.6),
    COUNTER(0.29f, 2, 70, Group.DUEL, Tier.MINOR),
    NEGATE(0.78f, 6, 150, Group.DUEL, Tier.MID, squash = 1.4),
    PROMPT(0.46f, 7, 300, Group.DUEL, Tier.MID),
    VICTORY(0.67f, 10, 1000, Group.DUEL, Tier.MAJOR, squash = 0.8),
    DEFEAT(0.74f, 10, 1000, Group.DUEL, Tier.MID, squash = 1.0),

    // -- 画面の操作 --
    UI_TAP(0.24f, 1, 40, Group.UI, Tier.UI),
    UI_CONFIRM(0.28f, 2, 80, Group.UI, Tier.UI),
    UI_CANCEL(0.37f, 2, 80, Group.UI, Tier.UI),
    UI_ERROR(0.39f, 2, 150, Group.UI, Tier.UI),
    CARD_SELECT(0.31f, 2, 40, Group.UI, Tier.UI),
    SAVE(0.63f, 4, 300, Group.UI, Tier.MID),
    DELETE(0.66f, 4, 200, Group.UI, Tier.MINOR, squash = 1.2),
    DUEL_START(0.84f, 9, 1000, Group.UI, Tier.MAJOR, squash = 1.8);

    enum class Group { UI, DUEL }

    /**
     * 音量の段。聞こえる大きさ（50ms の実効値）をこの段ごとにそろえる。
     * MAJOR: 勝利・打撃・破壊 / MID: 発動・ターン・回復・敗北 / MINOR: カードの移動 / UI: 画面の操作。
     */
    enum class Tier { MAJOR, MID, MINOR, UI }

    /** 書き出すファイルの名前。 */
    val fileName: String get() = name.lowercase() + ".wav"
}

/**
 * 効果音を計算で作る。純粋な関数で、同じ [Sfx] からは必ず同じ波形が返る。
 *
 * 音の決め方:
 *   ・調は D。良い出来事は長調（D・F#・A）、悪い出来事は短調や三全音（D・F・G#）。
 *   ・立ち上がりは丸く、耳に刺さる矩形波やビープは使わない。
 *   ・スマホのスピーカーで聞こえるよう、主な成分を 300Hz〜5kHz に置く。
 *     低い打撃は歪ませて倍音を足す。
 */
object SoundSynth {
    const val SAMPLE_RATE: Int = SR

    /** 音の作り方を変えたら上げる。書き出し済みのファイルを作り直す合図に使う。 */
    const val VERSION: Int = 1

    /** -1〜1 の波形。モノラル、[SAMPLE_RATE] Hz。 */
    fun render(sfx: Sfx): FloatArray = build(sfx).finish(sfx.peak, sfx.squash)

    /** 16bit の PCM にする。 */
    fun pcm16(samples: FloatArray): ShortArray = ShortArray(samples.size) {
        val v = Math.round(samples[it] * 32767f)
        v.coerceIn(-32767, 32767).toShort()
    }

    /** そのまま再生できる WAV（16bit・モノラル）にする。 */
    fun wav(samples: FloatArray): ByteArray {
        val pcm = pcm16(samples)
        val data = pcm.size * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII)).putInt(36 + data)
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII)).putInt(16)
        header.putShort(1).putShort(1).putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * 2).putShort(2).putShort(16)
        header.put("data".toByteArray(Charsets.US_ASCII)).putInt(data)
        val out = ByteArrayOutputStream(44 + data)
        out.write(header.array())
        val body = ByteBuffer.allocate(data).order(ByteOrder.LITTLE_ENDIAN)
        pcm.forEach { body.putShort(it) }
        out.write(body.array())
        return out.toByteArray()
    }

    // 音の高さ（A4 から半音いくつ離れているか）。
    private val D3 = note(-19)
    private val D4 = note(-7); private val F4 = note(-4)
    private val GS4 = note(-1); private val A4 = note(0); private val AS4 = note(1)
    private val D5 = note(5); private val F5 = note(8); private val FS5 = note(9)
    private val GS5 = note(11); private val A5 = note(12)
    private val D6 = note(17); private val E6 = note(19); private val FS6 = note(21)
    private val A6 = note(24); private val B6 = note(26)
    private val D7 = note(29); private val F7 = note(32)

    private fun build(sfx: Sfx): Mix = when (sfx) {

        // ターン開始（自分）: 角笛が4度上がり、鐘が重なる。「さあ、あなたの番」。
        Sfx.TURN_MINE -> Mix(900).apply {
            val vib = Lfo(5.0, 0.004)
            tone(0.0, 170.0, A4, gain = 0.5, env = Env(16.0, 170.0, 0.8, 40.0), wave = Wave.HORN, vib = vib)
            tone(150.0, 520.0, D5, gain = 0.6, env = Env(16.0, 520.0, 0.55, 260.0), wave = Wave.HORN, vib = vib)
            tone(150.0, 520.0, A4, gain = 0.2, env = Env(30.0, 520.0, 0.5, 260.0), wave = Wave.WARM)
            bell(152.0, D6, 560.0, 0.3)
            bell(156.0, A6, 420.0, 0.12)
            reverb(0.9, 0.5)
        }

        // ターン開始（相手）: うつろな笛が4度下がる。暗めに「相手の番」。
        Sfx.TURN_OPP -> Mix(820).apply {
            val vib = Lfo(4.5, 0.004)
            tone(0.0, 190.0, D5, gain = 0.5, env = Env(18.0, 190.0, 0.8, 50.0), wave = Wave.HOLLOW, vib = vib)
            tone(165.0, 500.0, A4, gain = 0.6, env = Env(18.0, 500.0, 0.5, 260.0), wave = Wave.HOLLOW, vib = vib)
            tone(165.0, 500.0, D4, gain = 0.3, env = Env(30.0, 500.0, 0.5, 260.0), wave = Wave.HOLLOW)
            tone(165.0, 420.0, F5, gain = 0.1, env = Env(40.0, 420.0, 0.4, 200.0), wave = Wave.FLUTE)
            reverb(0.8, 0.45)
        }

        // 召喚: 風が巻き上がり、着地の和音と光の粒。
        Sfx.SUMMON -> Mix(880).apply {
            noise(0.0, 250.0, 0.5, Env(190.0, 250.0, 1.0, 50.0), Band.BAND, 500.0, 3800.0, q = 1.3, seed = 11, curve = 1.6)
            thump(205.0, 420.0, 170.0, 170.0, 0.8, drive = 2.5)
            noise(205.0, 60.0, 0.35, Env(0.5, 55.0, 0.0, 15.0), Band.BAND, 1300.0, q = 1.0, seed = 13)
            pluck(210.0, A4, 420.0, 0.5)
            pluck(210.0, D5, 420.0, 0.46)
            pluck(214.0, A5, 400.0, 0.36)
            bell(218.0, D6, 480.0, 0.3)
            sparkle(300.0, 380.0, 6, 2400.0, 5200.0, 0.1, seed = 12)
            reverb(0.8, 0.45)
        }

        // 発動（魔法・モンスター効果）: 駆け上がる光と、鳴り続ける高い2音。
        Sfx.ACTIVATE -> Mix(820).apply {
            tone(0.0, 110.0, 620.0, 2500.0, gain = 0.5, env = Env(8.0, 110.0, 0.7, 35.0), fm = Fm(2.0, 1.2, 80.0), curve = 0.8)
            noise(0.0, 260.0, 0.16, Env(200.0, 260.0, 1.0, 50.0), Band.BAND, 2600.0, 6200.0, q = 1.0, seed = 21)
            bell(95.0, D6, 560.0, 0.5)
            bell(125.0, A6, 520.0, 0.36)
            tone(95.0, 520.0, FS6, gain = 0.1, env = Env(40.0, 520.0, 0.5, 200.0), trem = Lfo(9.0, 0.6))
            sparkle(240.0, 320.0, 5, 3000.0, 6000.0, 0.07, seed = 22)
            reverb(1.0, 0.5)
        }

        // 発動（罠）: パチンと弾けてバネが震え、三全音が下がる。不穏。
        Sfx.ACTIVATE_TRAP -> Mix(720).apply {
            click(0.0, 1.0, 2600.0, seed = 31, ms = 7.0)
            noise(0.0, 40.0, 0.5, Env(0.5, 35.0, 0.0, 12.0), Band.BAND, 1500.0, q = 1.2, seed = 32)
            tone(6.0, 300.0, 640.0, 520.0, gain = 0.42, env = Env(2.0, 300.0, 0.0, 60.0), wave = Wave.HOLLOW, vib = Lfo(27.0, 0.07), curve = 0.5)
            chime(70.0, D6, 230.0, 0.42)
            chime(150.0, GS5, 250.0, 0.42)
            chime(230.0, D5, 400.0, 0.46)
            reverb(0.8, 0.45)
        }

        // 攻撃（振りかぶり）: 加速する風切り。当たる直前まで。
        Sfx.ATTACK_SWING -> Mix(300).apply {
            noise(0.0, 290.0, 1.0, Env(215.0, 290.0, 1.0, 60.0), Band.BAND, 650.0, 3400.0, q = 1.5, seed = 41, curve = 1.8)
            tone(40.0, 240.0, 320.0, 980.0, gain = 0.12, env = Env(170.0, 240.0, 1.0, 50.0), curve = 1.8)
        }

        // 攻撃（命中）: 重い打撃と、金属の鳴り。
        Sfx.ATTACK_HIT -> Mix(430).apply {
            noise(0.0, 80.0, 0.8, Env(0.4, 70.0, 0.0, 20.0), Band.HIGH, 1700.0, q = 0.7, seed = 51)
            noise(0.0, 110.0, 0.9, Env(0.5, 100.0, 0.0, 30.0), Band.BAND, 1000.0, 600.0, q = 1.3, seed = 52)
            thump(0.0, 430.0, 200.0, 150.0, 1.0, drive = 3.0)
            tone(2.0, 300.0, 1320.0, gain = 0.3, env = Env(1.0, 300.0, 0.0, 60.0), fm = Fm(2.76, 3.0, 45.0))
            tone(2.0, 200.0, 2140.0, gain = 0.14, env = Env(1.0, 200.0, 0.0, 40.0), fm = Fm(1.72, 2.0, 30.0))
            reverb(0.5, 0.3)
        }

        // 対象に取る: 照準が合う、同じ高さの「ピピッ」。
        Sfx.TARGET -> Mix(200).apply {
            for (t in listOf(0.0, 78.0)) {
                click(t, 0.3, 3200.0, seed = 61, ms = 3.0)
                tone(t, 60.0, A6, A6 * 1.03, gain = 0.6, env = Env(2.0, 50.0, 0.25, 18.0), wave = Wave.HOLLOW)
            }
        }

        // 破壊: 割れる音、破片、崩れ落ちる砂。
        Sfx.DESTROY -> Mix(680).apply {
            noise(0.0, 90.0, 1.0, Env(0.4, 80.0, 0.0, 20.0), Band.HIGH, 2100.0, q = 0.7, seed = 71)
            noise(0.0, 120.0, 0.6, Env(0.5, 110.0, 0.0, 30.0), Band.BAND, 900.0, 500.0, q = 1.2, seed = 74)
            thump(0.0, 380.0, 190.0, 130.0, 0.6, drive = 2.5)
            val rng = Noise(72)
            for (i in 0 until 9) {
                val t = 15.0 + 300.0 * (i + rng.unit()) / 9.0
                val f = 1800.0 * StrictMath.pow(3.3, rng.unit())
                val d = 45.0 + 70.0 * rng.unit()
                tone(t, d, f, f * 0.94, gain = 0.34 * (1.0 - 0.06 * i), env = Env(0.8, d, 0.0, 15.0), fm = Fm(1.41, 1.6, 25.0))
            }
            noise(20.0, 460.0, 0.4, Env(6.0, 420.0, 0.0, 60.0), Band.BAND, 3200.0, 1100.0, q = 0.9, seed = 73)
            reverb(0.5, 0.35)
        }

        // 墓地へ: 沈んでいく、暗く短い下降。
        Sfx.GRAVEYARD -> Mix(480).apply {
            tone(0.0, 420.0, A4, D3 * 1.05, gain = 0.6, env = Env(14.0, 420.0, 0.0, 90.0), wave = Wave.WARM, curve = 0.8)
            noise(0.0, 400.0, 0.4, Env(30.0, 360.0, 0.0, 60.0), Band.LOW, 1300.0, 320.0, q = 0.8, seed = 81)
        }

        // 除外: うなりながら吸い上げられ、ふっと消える。
        Sfx.BANISH -> Mix(760).apply {
            tone(0.0, 560.0, 330.0, 1320.0, gain = 0.4, env = Env(240.0, 560.0, 1.0, 45.0), trem = Lfo(18.0, 0.7), curve = 1.5)
            tone(0.0, 560.0, 337.0, 1510.0, gain = 0.3, env = Env(240.0, 560.0, 1.0, 45.0), trem = Lfo(18.0, 0.7), curve = 1.5)
            noise(60.0, 500.0, 0.26, Env(430.0, 500.0, 1.0, 40.0), Band.BAND, 1900.0, 6000.0, q = 1.2, seed = 91, curve = 1.5)
            tone(570.0, 60.0, 2000.0, 600.0, gain = 0.5, env = Env(1.0, 60.0, 0.0, 20.0))
            reverb(0.9, 0.45)
        }

        // 手札・デッキへ戻る: さっと持ち上げる風と、軽い1音。
        Sfx.RETURN -> Mix(310).apply {
            noise(0.0, 170.0, 0.8, Env(95.0, 170.0, 1.0, 50.0), Band.BAND, 900.0, 4200.0, q = 1.2, seed = 101)
            pluck(150.0, A5, 150.0, 0.5)
        }

        // 消滅（トークン）: ぽふっと煙になり、粒が落ちる。
        Sfx.VANISH -> Mix(420).apply {
            noise(0.0, 260.0, 1.0, Env(26.0, 230.0, 0.0, 50.0), Band.BAND, 2600.0, 900.0, q = 0.7, seed = 111)
            tone(30.0, 120.0, F7, gain = 0.16, env = Env(2.0, 120.0, 0.0, 30.0))
            tone(95.0, 120.0, D7, gain = 0.15, env = Env(2.0, 120.0, 0.0, 30.0))
            tone(160.0, 150.0, A6, gain = 0.14, env = Env(2.0, 150.0, 0.0, 40.0))
        }

        // ダメージ（小）: 鈍い打撃と、濁った短い下降。
        Sfx.DAMAGE -> Mix(400).apply {
            thump(0.0, 460.0, 230.0, 130.0, 0.6, drive = 3.0)
            noise(0.0, 90.0, 0.5, Env(0.5, 80.0, 0.0, 20.0), Band.BAND, 1500.0, 800.0, q = 1.0, seed = 121)
            tone(0.0, 330.0, A4, A4 * 0.84, gain = 0.4, env = Env(3.0, 330.0, 0.0, 70.0), wave = Wave.HORN, trem = Lfo(26.0, 0.35))
            tone(0.0, 330.0, AS4, AS4 * 0.84, gain = 0.4, env = Env(3.0, 330.0, 0.0, 70.0), wave = Wave.HORN, trem = Lfo(26.0, 0.35))
        }

        // ダメージ（大・2000以上）: 2連の重い衝撃、崩れる低い響き。
        Sfx.DAMAGE_BIG -> Mix(880).apply {
            noise(0.0, 60.0, 0.8, Env(0.4, 55.0, 0.0, 15.0), Band.HIGH, 2200.0, q = 0.7, seed = 131)
            thump(0.0, 420.0, 180.0, 240.0, 1.0, drive = 4.0)
            thump(80.0, 340.0, 160.0, 220.0, 0.7, drive = 4.0)
            noise(0.0, 700.0, 0.7, Env(3.0, 640.0, 0.0, 80.0), Band.BAND, 1800.0, 500.0, q = 0.6, seed = 132)
            for ((f, g) in listOf(D4 to 0.26, GS4 to 0.3, D5 to 0.26)) {
                tone(0.0, 660.0, f, f * 0.82, gain = g, env = Env(3.0, 660.0, 0.0, 120.0), wave = Wave.HORN, trem = Lfo(22.0, 0.55))
            }
            reverb(0.6, 0.4)
        }

        // 回復: やさしく駆け上がる長調の分散和音と、きらめき。
        Sfx.RECOVER -> Mix(700).apply {
            val notes = listOf(D5, FS5, A5, D6, FS6)
            notes.forEachIndexed { i, f ->
                tone(i * 62.0, 300.0, f, gain = 0.46, env = Env(12.0, 300.0, 0.0, 80.0), wave = Wave.FLUTE)
                tone(i * 62.0, 220.0, f * 2.0, gain = 0.09, env = Env(12.0, 220.0, 0.0, 60.0))
            }
            noise(120.0, 380.0, 0.05, Env(200.0, 380.0, 0.8, 150.0), Band.BAND, 3200.0, 5600.0, q = 1.5, seed = 142)
            sparkle(260.0, 300.0, 5, 3000.0, 5200.0, 0.07, seed = 141)
            reverb(1.0, 0.5)
        }

        // ドロー: カードが滑って、指で弾く。
        Sfx.DRAW -> Mix(140).apply {
            noise(0.0, 110.0, 1.0, Env(28.0, 80.0, 0.0, 30.0), Band.BAND, 2300.0, 5200.0, q = 0.9, seed = 151)
            click(96.0, 0.7, 3200.0, seed = 152, ms = 4.0)
        }

        // セット: カードを伏せて置く、やわらかい音。
        Sfx.SET -> Mix(200).apply {
            noise(0.0, 80.0, 0.8, Env(2.0, 70.0, 0.0, 25.0), Band.LOW, 1800.0, 800.0, q = 0.8, seed = 161)
            tone(4.0, 100.0, 540.0, 300.0, gain = 0.7, env = Env(1.5, 100.0, 0.0, 25.0), wave = Wave.BODY, drive = 1.5, curve = 0.5)
            click(0.0, 0.4, 2200.0, seed = 162, ms = 4.0)
        }

        // リバース（裏→表）: めくる風と、明るい1音。
        Sfx.FLIP -> Mix(250).apply {
            noise(0.0, 100.0, 0.7, Env(65.0, 100.0, 1.0, 30.0), Band.BAND, 1500.0, 4600.0, q = 1.1, seed = 171)
            click(100.0, 0.5, 3000.0, seed = 172, ms = 4.0)
            pluck(102.0, E6, 140.0, 0.55)
        }

        // 表示形式の変更: 回す風と、木を叩くような低い音。
        Sfx.POSITION -> Mix(230).apply {
            noise(0.0, 120.0, 0.7, Env(50.0, 120.0, 0.6, 40.0), Band.BAND, 2300.0, 950.0, q = 1.1, seed = 181)
            tone(112.0, 100.0, 620.0, 420.0, gain = 0.75, env = Env(1.5, 100.0, 0.0, 30.0), wave = Wave.BODY, drive = 1.5, curve = 0.5)
            click(112.0, 0.35, 1800.0, seed = 182, ms = 4.0)
        }

        // フェイズの切り替え: 控えめな鐘1つ。
        Sfx.PHASE -> Mix(300).apply {
            bell(0.0, D5, 290.0, 0.6, bright = 0.7)
        }

        // バトルフェイズ: 太鼓2打と、空虚な4度。緊張。
        Sfx.PHASE_BATTLE -> Mix(430).apply {
            thump(0.0, 400.0, 220.0, 80.0, 0.8, drive = 2.5)
            thump(135.0, 430.0, 220.0, 90.0, 1.0, drive = 2.5)
            noise(135.0, 40.0, 0.3, Env(0.5, 35.0, 0.0, 12.0), Band.BAND, 1400.0, q = 1.0, seed = 191)
            tone(137.0, 280.0, A4, gain = 0.4, env = Env(4.0, 280.0, 0.0, 70.0), wave = Wave.HORN)
            tone(137.0, 280.0, D5, gain = 0.34, env = Env(4.0, 280.0, 0.0, 70.0), wave = Wave.HORN)
        }

        // カウンター: ガラスの小さな粒が当たる音。
        Sfx.COUNTER -> Mix(180).apply {
            click(0.0, 0.2, 3600.0, seed = 201, ms = 3.0)
            tone(0.0, 170.0, D7, gain = 0.7, env = Env(1.0, 170.0, 0.0, 40.0), fm = Fm(3.5, 1.4, 22.0))
        }

        // 無効: 力が抜けて、しぼむ。
        Sfx.NEGATE -> Mix(430).apply {
            thump(0.0, 320.0, 170.0, 80.0, 0.5, drive = 2.0)
            tone(0.0, 330.0, D5, D4, gain = 0.55, env = Env(5.0, 330.0, 0.3, 70.0), wave = Wave.HOLLOW, trem = Lfo(30.0, 0.5), curve = 0.7)
            noise(0.0, 280.0, 0.42, Env(8.0, 260.0, 0.0, 50.0), Band.BAND, 2100.0, 480.0, q = 1.2, seed = 211)
        }

        // 問い合わせ: 上がったまま終わる2音。「どうしますか？」
        Sfx.PROMPT -> Mix(380).apply {
            bell(0.0, E6, 150.0, 0.5, bright = 0.6)
            bell(115.0, B6, 250.0, 0.55, bright = 0.6)
            reverb(0.5, 0.3)
        }

        // 勝利: 駆け上がる分散和音から、D の長和音のファンファーレ。
        Sfx.VICTORY -> Mix(1200).apply {
            val run = listOf(D4, A4, D5, FS5, A5)
            run.forEachIndexed { i, f ->
                pluck(i * 82.0, f, 320.0, 0.42)
                chime(i * 82.0, f * 2.0, 220.0, 0.12)
            }
            val t = 420.0
            for ((f, g) in listOf(D5 to 0.34, FS5 to 0.3, A5 to 0.3, D6 to 0.36)) bell(t, f, 680.0, g)
            tone(t, 680.0, D5, gain = 0.22, env = Env(20.0, 680.0, 0.6, 330.0), wave = Wave.HORN)
            tone(t, 680.0, A4, gain = 0.18, env = Env(20.0, 680.0, 0.6, 330.0), wave = Wave.HORN)
            pad(t, 680.0, FS5, 0.1, attack = 50.0, release = 330.0)
            thump(t, 380.0, 190.0, 130.0, 0.35, drive = 2.0)
            sparkle(t + 30.0, 520.0, 10, 2600.0, 6000.0, 0.09, seed = 221)
            reverb(1.0, 0.6)
        }

        // 敗北: ゆっくり下がる短調の3音。最後は沈む。
        Sfx.DEFEAT -> Mix(1200).apply {
            val vib = Lfo(5.5, 0.006)
            tone(0.0, 300.0, A4, gain = 0.5, env = Env(22.0, 300.0, 0.6, 90.0), wave = Wave.HORN, vib = vib)
            tone(250.0, 300.0, F4, gain = 0.5, env = Env(22.0, 300.0, 0.6, 90.0), wave = Wave.HORN, vib = vib)
            tone(500.0, 640.0, D4, D4 * 0.955, gain = 0.56, env = Env(22.0, 640.0, 0.5, 330.0), wave = Wave.HORN, vib = vib, curve = 2.0)
            tone(500.0, 640.0, A4, A4 * 0.955, gain = 0.14, env = Env(60.0, 640.0, 0.5, 340.0), wave = Wave.WARM, curve = 2.0)
            tone(500.0, 640.0, F5, F5 * 0.955, gain = 0.07, env = Env(60.0, 640.0, 0.5, 340.0), wave = Wave.FLUTE, curve = 2.0)
            noise(480.0, 560.0, 0.1, Env(120.0, 560.0, 0.5, 300.0), Band.LOW, 1200.0, 400.0, q = 0.8, seed = 231)
            reverb(1.0, 0.6)
        }

        // ---- 画面の操作 ----

        // 触った: ごく小さな点。
        Sfx.UI_TAP -> Mix(46).apply {
            tone(0.0, 30.0, 1400.0, 1250.0, gain = 0.8, env = Env(1.0, 26.0, 0.0, 10.0))
            click(0.0, 0.4, 2600.0, seed = 241, ms = 3.0)
        }

        // 決定: 4度上がる2音。
        Sfx.UI_CONFIRM -> Mix(210).apply {
            pluck(0.0, A5, 110.0, 0.6)
            pluck(72.0, D6, 138.0, 0.7)
        }

        // 取り消し: 5度下がる丸い2音。
        Sfx.UI_CANCEL -> Mix(190).apply {
            tone(0.0, 85.0, A5, gain = 0.6, env = Env(3.0, 85.0, 0.0, 30.0), wave = Wave.TRI)
            tone(66.0, 120.0, D5, gain = 0.7, env = Env(3.0, 120.0, 0.0, 40.0), wave = Wave.TRI)
        }

        // できない: 低く丸い2打。ブザーにはしない。
        Sfx.UI_ERROR -> Mix(230).apply {
            tone(0.0, 75.0, F4, F4 * 0.97, gain = 0.9, env = Env(4.0, 75.0, 0.7, 24.0), wave = Wave.HOLLOW)
            tone(105.0, 110.0, F4, F4 * 0.94, gain = 1.0, env = Env(4.0, 110.0, 0.6, 40.0), wave = Wave.HOLLOW)
        }

        // カードを選ぶ: 紙の当たりと、高い撥弦。
        Sfx.CARD_SELECT -> Mix(120).apply {
            click(0.0, 0.6, 3000.0, seed = 251, ms = 4.0)
            pluck(2.0, E6, 112.0, 0.6)
        }

        // 保存: 鍛冶の槌が金床を打つ「カーン」と、仕上がりの光。
        Sfx.SAVE -> Mix(640).apply {
            click(0.0, 0.7, 2400.0, seed = 261, ms = 5.0)
            thump(0.0, 520.0, 260.0, 45.0, 0.5, drive = 2.0)
            tone(1.0, 460.0, A6, gain = 0.5, env = Env(1.0, 460.0, 0.0, 80.0), fm = Fm(2.41, 3.4, 55.0, floor = 0.25))
            tone(1.0, 260.0, 2637.0, gain = 0.2, env = Env(1.0, 260.0, 0.0, 50.0), fm = Fm(1.72, 2.0, 35.0))
            chime(130.0, D6, 380.0, 0.26)
            chime(130.0, A6, 340.0, 0.16)
            reverb(0.8, 0.45)
        }

        // 削除: くしゃっと潰れて、落ちる。
        Sfx.DELETE -> Mix(330).apply {
            noise(0.0, 250.0, 1.0, Env(3.0, 230.0, 0.0, 40.0), Band.BAND, 2400.0, 700.0, q = 1.0, seed = 271, trem = Lfo(47.0, 0.85))
            thump(30.0, 440.0, 180.0, 170.0, 0.45, drive = 2.5)
        }

        // デュエル開始: うねりが高まり、銅鑼が鳴る。
        Sfx.DUEL_START -> Mix(1150).apply {
            noise(0.0, 460.0, 0.4, Env(410.0, 460.0, 1.0, 45.0), Band.BAND, 700.0, 3200.0, q = 1.2, seed = 281, curve = 1.5)
            tone(0.0, 460.0, D4, D5, gain = 0.2, env = Env(380.0, 460.0, 1.0, 50.0), wave = Wave.WARM, curve = 2.2)
            tone(0.0, 460.0, A4, A5, gain = 0.14, env = Env(380.0, 460.0, 1.0, 50.0), wave = Wave.WARM, curve = 2.2)
            val t = 450.0
            thump(t, 360.0, 140.0, 200.0, 0.8, drive = 3.0)
            tone(t, 660.0, D4, gain = 0.5, env = Env(2.0, 660.0, 0.0, 200.0), fm = Fm(1.41, 3.2, 170.0, floor = 0.4))
            bell(t, D5, 640.0, 0.4)
            bell(t + 4.0, A5, 600.0, 0.32)
            noise(t, 90.0, 0.4, Env(0.5, 80.0, 0.0, 25.0), Band.HIGH, 1800.0, q = 0.7, seed = 282)
            reverb(1.0, 0.6)
        }
    }
}
