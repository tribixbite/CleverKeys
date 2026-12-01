package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** [TypedWordReconcile] with the N-f case (Note10+ r41, 2026-11-30): `Xyz` typed into a blurred page. */
class TypedWordReconcileTest {

    @Test
    fun aWordTheEditorNeverReceivedIsDropped() {
        // The field stayed empty.
        assertThat(TypedWordReconcile.editorLacksTypedWord("Xyz", "")).isTrue()
        // Other text, not ending with the word.
        assertThat(TypedWordReconcile.editorLacksTypedWord("Xyz", "hello ")).isTrue()
        // Case matters: the tracker keeps what was typed.
        assertThat(TypedWordReconcile.editorLacksTypedWord("Xyz", "xyz")).isTrue()
    }

    @Test
    fun aWordTheEditorHoldsIsKept() {
        assertThat(TypedWordReconcile.editorLacksTypedWord("Xyz", "Xyz")).isFalse()
        assertThat(TypedWordReconcile.editorLacksTypedWord("wor", "hello wor")).isFalse()
    }

    @Test
    fun noWordOrNoAnswerDecidesNothing() {
        assertThat(TypedWordReconcile.editorLacksTypedWord("", "")).isFalse()
        // An unanswered read (null) proves nothing.
        assertThat(TypedWordReconcile.editorLacksTypedWord("Xyz", null)).isFalse()
    }

    @Test
    fun theReadCoversTheWordAndAMargin() {
        assertThat(TypedWordReconcile.readLength("Xyz")).isEqualTo(3 + TypedWordReconcile.READ_MARGIN)
    }
}
