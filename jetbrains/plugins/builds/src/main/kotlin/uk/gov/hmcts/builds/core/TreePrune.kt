package uk.gov.hmcts.builds.core

/** Every element of [removed] plus all their descendants, as reported by [childrenOf]. */
fun <T> subtreeOf(removed: Collection<T>, childrenOf: (T) -> List<T>): Set<T> {
    val seen = LinkedHashSet<T>()
    val pending = ArrayDeque(removed)
    while (pending.isNotEmpty()) {
        val next = pending.removeFirst()
        if (seen.add(next)) pending.addAll(childrenOf(next))
    }
    return seen
}
