package uk.gov.hmcts.templatepreview.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import uk.gov.hmcts.docmosis.InstructionNode
import uk.gov.hmcts.docmosis.NodeLocation

class TestNode(
    override val type: String,
    override val text: String,
    override val dataRefs: List<String>,
    override val children: List<InstructionNode> = emptyList(),
    override val row: Boolean? = null,
) : InstructionNode {
    override val location: NodeLocation? = null
}

fun field(text: String, dataRefs: List<String> = listOf(text)): InstructionNode = TestNode("field", text, dataRefs)

fun cond(text: String, dataRefs: List<String>, children: List<InstructionNode> = emptyList(), row: Boolean = false): InstructionNode =
    TestNode("condition", text, dataRefs, children, if (row) true else null)

fun rep(name: String, children: List<InstructionNode> = emptyList()): InstructionNode = TestNode("repeat", "rs_$name", listOf(name), children)

fun otherwise(children: List<InstructionNode>): InstructionNode = TestNode("else", "else_", emptyList(), children)

fun obj(json: String): JsonObject = Json.parseToJsonElement(json) as JsonObject

fun parse(json: String): JsonElement = Json.parseToJsonElement(json)
