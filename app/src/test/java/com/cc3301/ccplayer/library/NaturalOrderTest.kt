package com.cc3301.ccplayer.library

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NaturalOrderTest {
    private val comparator = Comparator<String> { left, right -> compareNatural(left, right) }

    /** 合成全序表：相邻两项前项 < 后项；覆盖五类字符段与拼音。 */
    private val fullOrderedSet = listOf(
        "!a",
        "#1",
        "1a",
        "2.jpg",
        "10.jpg",
        "a-1",
        "a1",
        "a1b",
        "aa",
        "b楼",
        "カナデモジ本",
        "クジラ雲",
        "ホシノ歌",
        "阿汤",
        "白山",
        "第2话",
        "第10话",
        "第二话",
        "二郎",
        "三味",
        "中篇",
    )

    @Test
    fun `全序表相邻项递增`() {
        for (i in 0 until fullOrderedSet.size - 1) {
            assertTrue(
                "期望 ${fullOrderedSet[i]} < ${fullOrderedSet[i + 1]}",
                compareNatural(fullOrderedSet[i], fullOrderedSet[i + 1]) < 0,
            )
        }
    }

    @Test
    fun `全序表排序后保持原序`() {
        assertEquals(fullOrderedSet, fullOrderedSet.sortedWith(comparator))
    }

    @Test
    fun `数字段按数值比较`() {
        assertOrder("ep1.mkv", "ep10.mkv", -1)
        assertOrder("ep2.mkv", "ep10.mkv", -1)
        assertOrder("ep1.mkv", "ep02.mkv", -1)
        assertOrder("ep02.mkv", "ep3.mkv", -1)
        assertOrder("第1集.mkv", "第10集.mkv", -1)
        assertOrder("第2季第10集.mkv", "第2季第2集.mkv", 1)
        assertOrder("2.jpg", "10.jpg", -1)
        assertOrder("img-2a", "img-10a", -1)
    }

    @Test
    fun `数字段数值相等时由整串码点兜底`() {
        assertOrder("01.jpg", "1.jpg", -1)
        assertOrder("01a", "1b", -1)
        assertOrder("02a", "2b", -1)
        assertOrder("第01话", "第1话", -1)
        assertOrder("ep02.mkv", "ep2.mkv", -1)
        assertOrder("007.mkv", "7.mkv", -1)
        assertOrder("0.mkv", "00.mkv", -1)
        assertOrder("第03集.mkv", "第3集.mkv", -1)
    }

    @Test
    fun `纯数字文件名按数值排序`() {
        assertOrder("1", "2", -1)
        assertOrder("9", "10", -1)
        assertOrder("100", "99", 1)
        assertOrder("0", "1", -1)
    }

    @Test
    fun `ASCII 拉丁字母段不区分大小写`() {
        assertOrder("abc.mkv", "abd.mkv", -1)
        assertOrder("B.mkv", "a.mkv", 1)
        assertOrder("Ep3.mkv", "ep03.mkv", -1)
        assertOrder("第1集.MKV", "第2集.mkv", -1)
        assertOrder("a.txt", "B.txt", -1)
        assertOrder("file 2", "file 10", -1)
        assertOrder("APPLE", "banana", -1)
    }

    @Test
    fun `拉丁段等价时由整串码点兜底`() {
        assertOrder("A1", "a1", -1)
        assertOrder("ABC.mkv", "abc.mkv", -1)
        assertOrder("a.mkv", "A.mkv", 1)
        assertOrder("a", "A1", -1)
        assertOrder("a1b", "aa", -1)
    }

    @Test
    fun `一方是另一方的前缀时短的在前`() {
        assertOrder("abc", "abcd", -1)
        assertOrder("ep1", "ep1.mkv", -1)
        assertOrder("a", "a1", -1)
        assertOrder("a1", "a1b", -1)
    }

    @Test
    fun `空名称与普通名称可比较`() {
        assertOrder("", "a", -1)
        assertEquals(0, compareNatural("", ""))
    }

    @Test
    fun `段类型优先级：符号在数字和字母前`() {
        assertOrder("~a", "1a", -1)
        assertOrder("?a", "2a", -1)
        assertOrder("[a]", "1a", -1)
        assertOrder("a[1", "a2", -1)
        assertOrder("a@1", "a2", -1)
        assertOrder("!a", "1a", -1)
        assertOrder("・", "1a", -1)
        assertOrder("😀.mkv", "阿.mkv", -1)
    }

    @Test
    fun `段类型优先级：数字先于拉丁先于假名先于其它 Unicode 字母`() {
        assertOrder("1a", "aa", -1)
        assertOrder("z", "あ", -1)
        assertOrder("z", "ア", -1)
        assertOrder("b楼", "カナデモジ本", -1)
        assertOrder("あ", "阿", -1)
        assertOrder("カナデモジ本", "阿汤", -1)
    }

    @Test
    fun `中文与全角字母按中文区域排序`() {
        assertOrder("北京.mkv", "东京.mkv", -1)
        assertOrder("未命名.mkv", "下载.mkv", -1)
        assertOrder("神.mkv", "喜.mkv", -1)
        assertOrder("二郎", "三味", -1)
        assertOrder("白山", "第二话", -1)
        assertOrder("Ａ.mkv", "阿.mkv", -1)
    }

    @Test
    fun `汉字排序权重相同时按原始码点兜底`() {
        // U+F901 与 U+66F4 是同一汉字的兼容写法，区域排序权重相同。
        assertOrder("\uF901.mkv", "\u66F4.mkv", 1)
    }

    @Test
    fun `假名按五十音序`() {
        assertOrder("か", "く", -1)
        assertOrder("く", "ほ", -1)
        assertOrder("あか", "いか", -1)
        assertOrder("カナデモジ本", "クジラ雲", -1)
        assertOrder("ア", "か", -1)
        assertOrder("カ", "が", -1)
        assertOrder("あ", "ぁ", -1)
    }

    @Test
    fun `平假名与片假名主要层级同权`() {
        assertOrder("カ", "が", -1)
        assertOrder("か", "キ", -1)
        assertEquals(
            listOf("あ", "ア", "か", "カ", "く", "ク"),
            listOf("く", "カ", "あ", "ク", "か", "ア").sortedWith(comparator),
        )
    }

    @Test
    fun `半角片假名并入假名段且与全角同权`() {
        assertEquals(
            listOf("か", "カ", "ｶ", "ク", "ｸ"),
            listOf("ｸ", "ｶ", "ク", "カ", "か").sortedWith(comparator),
        )
        assertOrder("ｶ", "く", -1)
        assertOrder("ｶ", "阿", -1)
    }

    @Test
    fun `中文与特殊字符混排可比较`() {
        assertOrder("a b#1@.mkv", "a b#2@.mkv", -1)
        assertOrder("[组]第3集.mkv", "第10集.mkv", -1)
        assertOrder("第2集.mkv", "第10集.mkv", -1)
        assertOrder("阿1.mkv", "阿2.mkv", -1)
        assertOrder("阿a.mkv", "阿b.mkv", -1)
        assertOrder("a阿.mkv", "阿a.mkv", -1)
        assertOrder("阿.mkv", "한.mkv", -1)
        assertOrder("阿.mkv", "𝐀.mkv", -1)
    }

    @Test
    fun `排序结果与输入顺序无关`() {
        val names = orderSamples()
        assertEquals(names.sortedWith(comparator), names.reversed().sortedWith(comparator))
        assertEquals(names.sortedWith(comparator), names.shuffled(Random(42)).sortedWith(comparator))
    }

    @Test
    fun `任意两项比较对称且不同名称不相等`() {
        val names = orderSamples()
        for (left in names) for (right in names) {
            val forward = compareNatural(left, right)
            val backward = compareNatural(right, left)
            assertEquals("$left 与 $right 正反比较应相反", Integer.signum(forward), -Integer.signum(backward))
            if (left != right) assertTrue("$left 与 $right 不应相等", forward != 0)
        }
    }

    @Test
    fun `任意三项满足传递性`() {
        val names = orderSamples()
        for (left in names) for (middle in names) for (right in names) {
            if (compareNatural(left, middle) <= 0 && compareNatural(middle, right) <= 0) {
                assertTrue("$left ≤ $middle ≤ $right 时应 $left ≤ $right", compareNatural(left, right) <= 0)
            }
        }
    }

    private fun orderSamples(): List<String> = (
        fullOrderedSet + listOf(
            "01.jpg", "1.jpg", "01a", "1b", "~a", "[a]", "a[1", "a2",
            "あ", "ア", "か", "カ", "く", "ク", "ｶ", "Ａ", "阿", "한", "é", "Ω", "😀",
            "ABC", "abc", "a", "A1", "ep2.mkv", "ep02.mkv", "第1集.mkv", "第10集.mkv", "",
        )
    ).distinct()

    private fun assertOrder(left: String, right: String, expected: Int) {
        assertEquals("compareNatural($left, $right)", expected, Integer.signum(compareNatural(left, right)))
        assertEquals("compareNatural($right, $left)", -expected, Integer.signum(compareNatural(right, left)))
    }
}
