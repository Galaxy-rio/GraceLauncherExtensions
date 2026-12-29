package com.galaxyrio.gracelauncher.search

import org.junit.Assert.*
import org.junit.Test

class SearchContractTest {
    @Test fun fileNamesHaveNoWildcards() {
        assertEquals("Report\\_20\\%\\\\账单.pdf", literalLike("Report_20%\\账单.pdf"))
    }

    @Test fun tokensAreOpaqueScopedAndExpire() {
        val target = OpenTarget.Cloud("private-id")
        val id = ResultTokens.put(target, 10)
        assertFalse(id.contains(target.id))
        assertEquals(target, ResultTokens.resolve(id, "cloud", 11))
        assertNull(ResultTokens.resolve(id, "files", 11))
        assertNull(ResultTokens.resolve("private-id", "cloud", 11))
        assertNull(ResultTokens.resolve(id, "cloud", 600_010))
        ResultTokens.invalidate("cloud")
        assertNull(ResultTokens.resolve(id, "cloud", 11))
    }

    @Test fun retainedResultsAreBounded() {
        val first = ResultTokens.put(OpenTarget.Cloud("file"), 100)
        repeat(256) { ResultTokens.put(OpenTarget.Cloud(it.toString()), 100) }
        assertNull(ResultTokens.resolve(first, "cloud", 101))
        ResultTokens.invalidate("cloud")
    }

    @Test fun disconnectingOneAccountPreservesOtherAccountsResults() {
        val first = ResultTokens.put(OpenTarget.Cloud("one/42"), 10)
        val other = ResultTokens.put(OpenTarget.Cloud("two/42"), 10)
        ResultTokens.invalidateAccount("one")
        assertNull(ResultTokens.resolve(first, "cloud", 11))
        assertEquals(OpenTarget.Cloud("two/42"), ResultTokens.resolve(other, "cloud", 11))
        ResultTokens.invalidate("cloud")
    }
}
