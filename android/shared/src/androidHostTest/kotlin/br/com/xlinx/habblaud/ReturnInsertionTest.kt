package br.com.xlinx.habblaud

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReturnInsertionTest {
    @Test fun newlineAtCursorOrOverSelectionIsReturn() {
        assertTrue(isReturnInsertion(TextFieldValue("oi", TextRange(2)), TextFieldValue("oi\n", TextRange(3))))
        assertTrue(isReturnInsertion(TextFieldValue("abc", TextRange(1, 3)), TextFieldValue("a\n", TextRange(2))))
    }

    @Test fun otherEditsAreNotReturn() {
        // Colar várias linhas, digitar letra, ou cursor fora do lugar não enviam.
        assertFalse(isReturnInsertion(TextFieldValue("oi", TextRange(2)), TextFieldValue("oi\nx\n", TextRange(5))))
        assertFalse(isReturnInsertion(TextFieldValue("oi", TextRange(2)), TextFieldValue("oix", TextRange(3))))
        assertFalse(isReturnInsertion(TextFieldValue("oi", TextRange(2)), TextFieldValue("oi\n", TextRange(0))))
    }
}
