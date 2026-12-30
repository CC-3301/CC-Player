package com.cc3301.ccplayer.library

import java.text.Collator
import java.text.Normalizer
import java.util.Locale

/**
 * Windows 资源管理器式名称自然排序。
 *
 * 按码点切分为同类型字符段，段类型优先级：符号 < ASCII 数字 < ASCII 拉丁字母 < 假名 < 其它 Unicode 字母（含汉字）。
 * 数字段按数值比较；ASCII 拉丁字母不区分大小写；假名段按五十音序（平/片假名同权，半角先折成全角）；
 * 其它 Unicode 字母段按中文区域排序（拼音）；符号段按原始码点比较。
 * 各段都相等时按原始 UTF-16 码元序兜底，保证结果是全序。
 */
fun compareNatural(left: String, right: String): Int {
    val leftTokens = tokenize(left)
    val rightTokens = tokenize(right)
    val commonSize = minOf(leftTokens.size, rightTokens.size)
    for (index in 0 until commonSize) {
        val comparison = compareToken(leftTokens[index], rightTokens[index])
        if (comparison != 0) return comparison
    }
    if (leftTokens.size != rightTokens.size) return leftTokens.size - rightTokens.size
    return left.compareTo(right)
}

private enum class CharKind { SYMBOL, NUMBER, LATIN, KANA, WORD }

private class Token(val kind: CharKind, val text: String)

private fun tokenize(text: String): List<Token> {
    val tokens = ArrayList<Token>(text.length)
    val run = StringBuilder()
    var kind: CharKind? = null
    fun flush() {
        if (run.isNotEmpty()) tokens += Token(kind ?: CharKind.SYMBOL, run.toString())
    }
    var index = 0
    while (index < text.length) {
        val codePoint = text.codePointAt(index)
        val nextKind = classify(codePoint)
        if (nextKind != kind) {
            flush()
            kind = nextKind
            run.setLength(0)
        }
        run.appendCodePoint(codePoint)
        index += Character.charCount(codePoint)
    }
    flush()
    return tokens
}

private fun classify(codePoint: Int): CharKind = when {
    codePoint in '0'.code..'9'.code -> CharKind.NUMBER
    codePoint in 'a'.code..'z'.code || codePoint in 'A'.code..'Z'.code -> CharKind.LATIN
    isKana(codePoint) -> CharKind.KANA
    Character.isLetter(codePoint) -> CharKind.WORD
    else -> CharKind.SYMBOL
}

/** 区间内的字母才算假名；・、゠、゛、゜等非字母仍归符号段。 */
private fun isKana(codePoint: Int): Boolean =
    (codePoint in 0x3040..0x309F || codePoint in 0x30A0..0x30FF || codePoint in 0xFF66..0xFF9D) &&
        Character.isLetter(codePoint)

private fun compareToken(left: Token, right: Token): Int {
    if (left.kind != right.kind) return left.kind.ordinal - right.kind.ordinal
    return when (left.kind) {
        CharKind.NUMBER -> compareNumbers(left.text, right.text)
        CharKind.LATIN -> compareLatin(left.text, right.text)
        CharKind.KANA -> compareKana(left.text, right.text)
        CharKind.WORD -> compareWords(left.text, right.text)
        CharKind.SYMBOL -> left.text.compareTo(right.text)
    }
}

/** 比较 ASCII 数字段：先比去前导零后的位数，再逐位比较；数值相等不回退。 */
private fun compareNumbers(left: String, right: String): Int {
    val leftDigits = left.trimStart('0')
    val rightDigits = right.trimStart('0')
    if (leftDigits.length != rightDigits.length) return leftDigits.length - rightDigits.length
    return leftDigits.compareTo(rightDigits)
}

private fun compareLatin(left: String, right: String): Int =
    left.uppercase(Locale.ROOT).compareTo(right.uppercase(Locale.ROOT))

/** Collator 非线程安全，每个线程各持一份日语与中文实例。 */
private val kanaCollator = object : ThreadLocal<Collator>() {
    override fun initialValue(): Collator = Collator.getInstance(Locale.JAPANESE)
}

private val wordCollator = object : ThreadLocal<Collator>() {
    override fun initialValue(): Collator = Collator.getInstance(Locale.SIMPLIFIED_CHINESE)
}

/** 比较假名段：半角先折成全角，再按日语 Collator 的五十音序比较。 */
private fun compareKana(left: String, right: String): Int = kanaCollator.get().compare(
    Normalizer.normalize(left, Normalizer.Form.NFKC),
    Normalizer.normalize(right, Normalizer.Form.NFKC),
)

/** 比较其它 Unicode 字母段：按中文区域排序（拼音）。 */
private fun compareWords(left: String, right: String): Int = wordCollator.get().compare(left, right)
