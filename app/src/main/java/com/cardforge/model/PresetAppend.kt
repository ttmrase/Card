package com.cardforge.model

// ===========================================================================
// 保存した効果を「効果を追加」で足す（EffectPresetDialog の「効果を追加」）。
//
// 以前は保存した効果の①②…だけを後ろにつないでいた。保存した効果の、効果番号より前に書いた共通指定
// （【場所】【条件】【コスト】【制限】【発動後】、割り込めなくする指定）は黙って捨てられ、
// 「1ターンに1度」も「ライフを1000払う」も無い効果が足されていた。
// ===========================================================================

/**
 * 保存した効果 [preset] の①②…を、この効果の後ろに足す。[kind] は足す先のカードの種類。
 *
 * 足した効果は、保存した効果だったときと同じ意味になるようにする:
 * - 保存した効果の共通の【条件】【コスト】【制限】の縛りは、足す効果それぞれの欄に移す（足した効果にだけ掛かる）。
 * - 共通の【場所】【発動後】、割り込めなくする指定は、足す効果に自前の指定が無いときだけ、その効果の欄に移す。
 *   どちらにも無く、足す先のカードに共通の指定があるときは、省略時の決まり（【場所】はフィールド、【発動後】は
 *   カードの種類の既定）をその効果に明記する（足す先の共通の指定に、黙って従わせない）。
 *   割り込めなくする指定は「無し」を書けないので、足す先の共通の指定に従う。
 * - カード全体の発動回数の【制限】は、足す先のカード全体の【制限】に加え、掛ける効果番号を足した後の番号にする
 *   （「全ての効果」に掛けていたものは、足した効果全部の番号を名指しする。足す先の効果には掛けない）。
 *   効果ごとの【制限】の番号も同じように付け替える。
 * - 処理の無い効果（作りかけ）は足さない（番号だけの空の効果は、カードを保存できなくする）。
 *
 * 足す先の共通の【条件】【コスト】【制限】の縛りは、足した効果にも掛かる（共通の指定は全ての効果に掛かる決まり）。
 * 例: `card = card.copy(effect = (card.effect ?: EffectText()).appendingPreset(preset.effect, card.kind))`
 */
fun EffectText.appendingPreset(preset: EffectText, kind: CardKind): EffectText {
    val kept = preset.clauses.indices.filter { preset.clauses[it].hasWork }
    if (kept.isEmpty()) return this
    val newIndex = kept.withIndex().associate { (position, old) -> old to clauses.size + position }

    val fallbackLocations =
        if (preset.locations.isEmpty() && locations.isNotEmpty()) listOf(ActivationLocation.FIELD) else preset.locations
    val presetAfter = preset.afterActivation
        ?: afterActivation?.takeIf { it != EffectText.defaultAfterActivation(kind) }?.let { EffectText.defaultAfterActivation(kind) }

    val added = kept.map { old ->
        val clause = preset.clauses[old]
        clause.copy(
            locations = clause.locations.ifEmpty { fallbackLocations },
            conditions = preset.conditions + clause.conditions,
            costs = preset.costs + clause.costs,
            playLocks = preset.playLocks + clause.playLocks,
            summonLocks = preset.summonLocks + clause.summonLocks,
            noResponseFrom = clause.noResponseFrom ?: preset.noResponseFrom,
            afterActivation = clause.afterActivation ?: presetAfter,
            limits = clause.limits.map { limit ->
                limit.copy(clauseIndices = limit.clauseIndices.mapNotNull { newIndex[it] })
            }
        )
    }
    val movedLimits = preset.limits.mapNotNull { limit ->
        val indices = if (limit.clauseIndices.isEmpty()) newIndex.values.toList()
        else limit.clauseIndices.mapNotNull { newIndex[it] }
        // 保存した効果に無い効果だけを名指ししていた制限は、どこにも掛からないので足さない。
        if (indices.isEmpty()) null else limit.copy(clauseIndices = indices)
    }
    return copy(clauses = clauses + added, limits = limits + movedLimits)
}

/**
 * [preset] を「効果を追加」で足すと、カードがそのままでは動かなくなる理由（保存を止める確認 validateCard の
 * 「止める」もののうち、足す前には無かったもの）。足しても困らなければ null。
 * 例えばモンスターに「発動時」の効果（魔法・罠のもの）を足すと、その効果は処理されない。
 * 例: `card.issueAfterAppending(preset.effect, master, library)?.let { show(it.text) }`
 */
fun CardDef.issueAfterAppending(preset: EffectText, master: MasterData, library: Library): CardIssue? {
    val before = validateCard(this, master, library).filter { it.blocksSaving }.toSet()
    val after = copy(effect = (effect ?: EffectText()).appendingPreset(preset, kind))
    return validateCard(after, master, library).firstOrNull { it.blocksSaving && it !in before }
}
