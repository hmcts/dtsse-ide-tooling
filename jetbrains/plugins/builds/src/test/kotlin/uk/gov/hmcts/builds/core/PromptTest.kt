package uk.gov.hmcts.builds.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PromptTest {
    private val template =
        "Investigate the failed Jenkins build {buildUrl}. Repo {repo} (local clone {clonePath}), {pr} branch {branch}, commit {commit}. Failed stage: {failedStage}. Use the Jenkins MCP. Don't push."

    private val full = PromptVars(
        buildUrl = "https://b/job/x/7/",
        repo = "pcs-api",
        clonePath = "/w/apps/pcs/pcs-api",
        pr = "PR #123",
        branch = "feat/x",
        commit = "abc123",
        failedStage = "Functional tests",
    )

    @Test
    fun fillsEveryPlaceholder() {
        assertEquals(
            "Investigate the failed Jenkins build https://b/job/x/7/. Repo pcs-api (local clone /w/apps/pcs/pcs-api), PR #123 branch feat/x, commit abc123. Failed stage: Functional tests. Use the Jenkins MCP. Don't push.",
            renderPrompt(template, full),
        )
    }

    @Test
    fun dropsClausesAndParentheticalsWhosePlaceholdersAreEmpty() {
        assertEquals(
            "Investigate the failed Jenkins build https://b/job/x/7/. Repo pcs-api. Use the Jenkins MCP. Don't push.",
            renderPrompt(template, full.copy(clonePath = "", pr = "", branch = "", commit = "", failedStage = "")),
        )
    }

    @Test
    fun keepsAClauseWithAtLeastOneValueAndTidiesSpacing() {
        assertTrue(
            renderPrompt(template, full.copy(pr = "")).contains("Repo pcs-api (local clone /w/apps/pcs/pcs-api), branch feat/x, commit abc123."),
        )
    }

    @Test
    fun keepsAParentheticalWithAValueAndLeavesUnknownPlaceholders() {
        assertEquals("Do {unknown} for pcs-api (abc123) now", renderPrompt("Do {unknown} for {repo} ({commit}) now", full))
    }

    @Test
    fun namesTheTerminal() = assertEquals("Claude: pcs-api PR-123 #7", terminalName("pcs-api", "PR-123", 7))
}
