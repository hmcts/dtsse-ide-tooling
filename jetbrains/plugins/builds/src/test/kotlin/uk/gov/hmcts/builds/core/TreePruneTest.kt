package uk.gov.hmcts.builds.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class TreePruneTest {
    private val tree = mapOf("a" to listOf("b", "c"), "b" to listOf("d"), "d" to listOf("a"))

    @Test
    fun includesDescendantsOfRemovedElements() {
        assertEquals(setOf("b", "d", "a", "c"), subtreeOf(listOf("b")) { tree[it].orEmpty() })
        assertEquals(setOf("c"), subtreeOf(listOf("c")) { tree[it].orEmpty() })
    }

    @Test
    fun emptyWhenNothingRemoved() {
        assertEquals(emptySet<String>(), subtreeOf(emptyList<String>()) { tree[it].orEmpty() })
    }
}
