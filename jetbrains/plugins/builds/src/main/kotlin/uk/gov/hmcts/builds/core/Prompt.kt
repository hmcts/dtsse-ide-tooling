package uk.gov.hmcts.builds.core

data class PromptVars(
    val buildUrl: String,
    val repo: String,
    val clonePath: String,
    val pr: String,
    val branch: String,
    val commit: String,
    val failedStage: String,
) {
    operator fun get(name: String): String =
        when (name) {
            "buildUrl" -> buildUrl
            "repo" -> repo
            "clonePath" -> clonePath
            "pr" -> pr
            "branch" -> branch
            "commit" -> commit
            else -> failedStage
        }
}

private val PLACEHOLDER = Regex("""\{(buildUrl|repo|clonePath|pr|branch|commit|failedStage)}""")
private val PARENTHETICAL = Regex("""\s*\([^()]*\)""")
private val CLAUSE_BOUNDARY = Regex("""(?<=[.,])\s+""")

private fun allEmpty(text: String, vars: PromptVars): Boolean {
    val names = PLACEHOLDER.findAll(text).map { it.groupValues[1] }.toList()
    return names.isNotEmpty() && names.all { vars[it].isEmpty() }
}

/**
 * Fills the placeholders, dropping any parenthetical or comma/sentence clause whose placeholders are all
 * empty. A comma left dangling before a dropped sentence-ending clause becomes a full stop.
 */
fun renderPrompt(template: String, vars: PromptVars): String {
    val withoutParens = PARENTHETICAL.replace(template) { group -> if (allEmpty(group.value, vars)) "" else group.value }
    val kept = ArrayList<String>()
    var droppedEnd: Char? = null
    fun closeRun() {
        if (droppedEnd == '.' && kept.isNotEmpty()) kept[kept.size - 1] = kept.last().replace(Regex(",$"), ".")
        droppedEnd = null
    }
    for (clause in CLAUSE_BOUNDARY.split(withoutParens)) {
        if (allEmpty(clause, vars)) {
            droppedEnd = clause.last()
            continue
        }
        closeRun()
        kept.add(clause)
    }
    closeRun()
    return kept
        .joinToString(" ")
        .replace(PLACEHOLDER) { vars[it.groupValues[1]] }
        .replace(Regex("""\s+"""), " ")
        .replace(Regex("""\s+([.,])"""), "$1")
        .trim()
}

fun terminalName(repo: String, job: String, build: Int): String = "Claude: $repo $job #$build"

const val DEFAULT_PROMPT_TEMPLATE =
    "Investigate the failed Jenkins build {buildUrl}. Repo {repo} (local clone {clonePath}), {pr} branch {branch}, commit {commit}. " +
        "Failed stage: {failedStage}. Use the Jenkins MCP for the console log and test report. Find the root cause, " +
        "say whether it is the PR, flaky or infrastructure, and propose a fix. Don't push."
