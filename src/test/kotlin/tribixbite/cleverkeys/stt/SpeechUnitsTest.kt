package tribixbite.cleverkeys.stt

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/** [SpeechUnits]: what one committed piece of dictated text is, and that joining loses nothing. */
class SpeechUnitsTest {

    /** The units of [text], with `_` for a space before one. */
    private fun shown(text: String): List<String> = SpeechUnits.split(text).map { (if (it.spaceBefore) "_" else "") + it.text }

    @Test
    fun otherScriptsSplitAtWhitespaceOnly() {
        val whitespace = Regex("\\s+")
        for (text in listOf(
            "Hello, world. It's 5 o'clock — e-mail “me” …",
            "  leading and trailing \n\t ",
            "부모가 저지르는 큰 실수 중 하나는",
            "Спектрдин башка жагынан",
            "यह हिन्दी है",
            "می‌خواهم بروم",
            "cafe\u0301 au lait",
            "one",
            "🙂 👨‍👩‍👧 ok",
        )) {
            val words = text.split(whitespace).filter { it.isNotEmpty() }
            assertWithMessage(text).that(SpeechUnits.split(text).map { it.text }).isEqualTo(words)
            assertWithMessage(text).that(SpeechUnits.join(SpeechUnits.split(text))).isEqualTo(words.joinToString(" "))
        }
    }

    @Test
    fun noTextHasNoUnits() {
        for (text in listOf("", " ", "\n \t")) assertThat(SpeechUnits.split(text)).isEmpty()
        assertThat(SpeechUnits.join(emptyList())).isEmpty()
    }

    @Test
    fun japaneseAndChineseSplitIntoCharactersAndRuns() {
        assertThat(shown("弁当せいで、50円。")).containsExactly("弁", "当", "せ", "い", "で", "、", "50", "円", "。").inOrder()
        assertThat(shown("コーヒー々ゝ")).containsExactly("コ", "ー", "ヒ", "ー", "々", "ゝ").inOrder()
        assertThat(shown("这是，结束！")).containsExactly("这", "是", "，", "结", "束", "！").inOrder()
        assertThat(shown("iPhoneを買った Android も")).containsExactly("iPhone", "を", "買", "っ", "た", "_Android", "_も").inOrder()
        // Quotation marks that Latin text shares are a run of their own.
        assertThat(shown("他说“你好”")).containsExactly("他", "说", "“", "你", "好", "”").inOrder()
        // Fullwidth letters and digits are words, as their ASCII forms are.
        assertThat(shown("ＮＨＫの１９時")).containsExactly("ＮＨＫ", "の", "１９", "時").inOrder()
    }

    @Test
    fun aMarkStaysWithItsCharacter() {
        // Thai vowel signs and tone marks; SARA AM is drawn on the letter before it.
        assertThat(shown("ที่น้ำ")).containsExactly("ที่", "น้ำ").inOrder()
        assertThat(shown("ผู้เชี่ยว")).containsExactly("ผู้", "เ", "ชี่", "ย", "ว").inOrder()
        assertThat(shown("ໃນປີ 1963 ນໍ້າຖ້ວມ")).containsExactly("ໃ", "ນ", "ປີ", "_1963", "_ນໍ້", "າ", "ຖ້", "ວ", "ມ").inOrder()
        assertThat(shown("ນຳ")).containsExactly("ນຳ")
        // か + combining voicing mark, halfwidth ｶﾞ, and a Han character with a variation selector.
        assertThat(shown("か\u3099き")).containsExactly("か\u3099", "き").inOrder()
        assertThat(shown("ｶﾞｽ")).containsExactly("ｶﾞ", "ｽ").inOrder()
        assertThat(shown("葛\uDB40\uDD00城")).containsExactly("葛\uDB40\uDD00", "城").inOrder()
        // A letter stacked under another (Khmer coeng, Burmese virama) is part of it.
        assertThat(shown("ខ្មែរ")).containsExactly("ខ្មែ", "រ").inOrder()
        assertThat(shown("မန္တ")).containsExactly("မ", "န္တ").inOrder()
    }

    /** In the Thai and Khmer blocks, but written like $ and €: an amount is one word. */
    @Test
    fun aCurrencySignStaysWithItsAmount() {
        assertThat(shown("฿100")).containsExactly("฿100")
        assertThat(shown("ราคา฿100 บาท")).containsExactly("ร", "า", "ค", "า", "฿100", "_บ", "า", "ท").inOrder()
        assertThat(shown("៛100")).containsExactly("៛100")
    }

    @Test
    fun hanOutsideTheBasicPlaneIsNotCutInHalf() {
        assertThat(shown("𠮷野家𠀋")).containsExactly("𠮷", "野", "家", "𠀋").inOrder()
    }

    @Test
    fun theIdeographicSpaceIsASpace() {
        assertThat(shown("東京　大阪")).containsExactly("東", "京", "_大", "阪").inOrder()
        assertThat(SpeechUnits.join(SpeechUnits.split("東京　大阪"))).isEqualTo("東京 大阪")
    }

    @Test
    fun joiningGivesTheTextBack() {
        for (text in listOf(
            "うちの中学は弁当せいで持っていけない場合は50円の学校販売のパンを買う。",
            "这并不是告别，这是一个篇章的结束，也是新篇章的开始。",
            "แจเนียล เลนเชิญผู้เชี่ยวชาญด้านโรคภัยประจําสหประชาชาติ\"",
            "ຫຼັງຈາກທີ່ອ່ານຖືກສ້າງຂຶ້ນໃນປີ 1963 ນໍ້າຖ້ວມ",
            "iPhoneを買った Android も",
            "ខ្មែរ ၁၂ မြန်မာ",
            "𠮷野家 a𠀋b",
            "น ่ok", // a stray tone mark after a space is a unit by itself
        )) {
            val units = SpeechUnits.split(text)
            assertThat(SpeechUnits.join(units)).isEqualTo(text)
            // Cut anywhere, the two halves and the flag of the second make the text again.
            for (cut in 1 until units.size) {
                val joint = if (units[cut].spaceBefore) " " else ""
                assertThat(SpeechUnits.join(units.take(cut)) + joint + SpeechUnits.join(units.drop(cut))).isEqualTo(text)
            }
        }
    }

    @Test
    fun unitsOfTwoPassesNeverFuse() {
        fun glued(vararg texts: String) = texts.map { SpeechUnit(it, spaceBefore = false) }
        for (units in listOf(glued("A", "B"), glued("あ", "B"), glued("A", "い"), glued("ก", "ข"), glued("ន្", "ត"))) {
            val joined = SpeechUnits.join(units)
            assertWithMessage(joined).that(SpeechUnits.split(joined).map { it.text }).isEqualTo(units.map { it.text })
        }
    }

    @Test
    fun onlyChineseAndJapaneseMeetWithoutASpace() {
        assertThat(SpeechUnits.meetWithoutSpace("買う", "次")).isTrue()
        assertThat(SpeechUnits.meetWithoutSpace("買う。", "次")).isTrue()
        assertThat(SpeechUnits.meetWithoutSpace("買う。", "50")).isTrue()
        assertThat(SpeechUnits.meetWithoutSpace("買う", "50")).isFalse()
        assertThat(SpeechUnits.meetWithoutSpace("hello", "次")).isFalse()
        assertThat(SpeechUnits.meetWithoutSpace("ไทย", "ไทย")).isFalse()
        assertThat(SpeechUnits.meetWithoutSpace("ไทย", "次")).isFalse()
        assertThat(SpeechUnits.meetWithoutSpace("", "次")).isFalse()
        assertThat(SpeechUnits.endsCjk("か\u3099")).isTrue()
        assertThat(SpeechUnits.endsCjk("ไทย")).isFalse()
        assertThat(SpeechUnits.endsSpaceless("ที่")).isTrue()
        assertThat(SpeechUnits.endsSpaceless("한국어")).isFalse()
    }
}
