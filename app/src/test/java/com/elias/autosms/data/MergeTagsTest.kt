package com.elias.autosms.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MergeTagsTest {

    @Test fun replacesWithFirstName() {
        assertEquals("Hi Ann, see you at 9", MergeTags.apply("Hi {name}, see you at 9", "Ann Lee"))
    }

    @Test fun tagIsCaseInsensitiveAndRepeatable() {
        assertEquals("Ann! Ann!", MergeTags.apply("{NAME}! {Name}!", "Ann Lee"))
    }

    @Test fun messageWithoutTagIsUntouched() {
        assertEquals("Hello  there ", MergeTags.apply("Hello  there ", "Ann"))
    }

    @Test fun blankNameFallsBackToBlankAndTidiesSpaces() {
        assertEquals("Hi, see you at 9", MergeTags.apply("Hi {name}, see you at 9", ""))
        assertEquals("Hi, see you", MergeTags.apply("Hi {name}, see you", null))
        assertEquals("Hello there", MergeTags.apply("Hello {name} there", "  "))
        assertEquals("Hello!", MergeTags.apply("Hello {name}!", ""))
        assertEquals("Hi", MergeTags.apply("{name} Hi", ""))
    }

    @Test fun numberOnlyRecipientsHaveNoFirstName() {
        assertEquals("", MergeTags.firstName("0400 000 002"))
        assertEquals("", MergeTags.firstName("+61400000001"))
        assertEquals("Hello, thanks", MergeTags.apply("Hello {name}, thanks", "+61400000001"))
    }

    @Test fun firstNameTakesFirstWord() {
        assertEquals("Mary-Jane", MergeTags.firstName("  Mary-Jane  van der Berg "))
        assertEquals("Zoë", MergeTags.firstName("Zoë"))
    }

    @Test fun hasTags() {
        assertTrue(MergeTags.hasTags("a {name} b"))
        assertFalse(MergeTags.hasTags("a b"))
    }

    @Test fun multilineKeepsLineBreaks() {
        assertEquals("Hi,\nsee you", MergeTags.apply("Hi {name},\nsee you", ""))
    }

    /** Android's ICU regex rejects an unescaped `}`; the JVM doesn't, so guard the pattern text. */
    @Test fun tagPatternEscapesBothBraces() {
        val p = MergeTags.NAME_TAG_PATTERN
        p.forEachIndexed { i, c ->
            if (c == '{' || c == '}') assertTrue("unescaped '$c' at $i in $p", i > 0 && p[i - 1] == '\\')
        }
    }
}
