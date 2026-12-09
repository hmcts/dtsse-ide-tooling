package uk.gov.hmcts.docmosis

/** Where an instruction sits in its part; `label` is the human-readable form, such as `paragraph 2`. */
data class NodeLocation(
    val part: String,
    val paragraph: Int,
    val label: String? = null,
    val cells: List<CellRef> = emptyList(),
)

data class CellRef(val table: Int, val row: Int, val cell: Int)

/**
 * The parts of an instruction tree node that schema inference reads. `type` is one of
 * `field`, `condition`, `repeat`, `else` and `comment`.
 */
interface InstructionNode {
    val type: String
    val text: String
    /** Names the instruction reads, with any `$root.`, `$parent.` or `$this.` prefix kept. */
    val dataRefs: List<String>
    val row: Boolean?
    val children: List<InstructionNode>
    val location: NodeLocation?
}
