package com.corepack.pet.workspace

enum class ProposalStatus { PENDING, APPROVED, REJECTED }

/** Runs a real-world action (post, send, order, pay, schedule). Only ever called by ApprovalGate.approve. */
interface ActionExecutor {
    fun execute(proposalId: String, tool: String, args: Map<String, Any?>)
}

sealed interface ApproveResult {
    object Executed : ApproveResult
    data class NeedsConfirmation(val reason: String) : ApproveResult
    object AlreadyDecided : ApproveResult
    object Unknown : ApproveResult
    data class Failed(val message: String) : ApproveResult
}

/** The only path from a proposal to a real-world action.
 *  - Nothing runs until approve() is called by the user.
 *  - High-risk proposals need a second, confirmed approve.
 *  - A proposal runs at most once. A failed run stays pending so the user can retry. */
class ApprovalGate(private val executor: ActionExecutor, proposals: List<ProposalUi>) {
    private class Entry(var proposal: ProposalUi, var status: ProposalStatus = ProposalStatus.PENDING)

    private val entries = LinkedHashMap<String, Entry>().also { m -> proposals.forEach { m[it.id] = Entry(it) } }

    fun status(id: String): ProposalStatus? = entries[id]?.status
    fun proposal(id: String): ProposalUi? = entries[id]?.proposal
    fun pending(): List<ProposalUi> = entries.values.filter { it.status == ProposalStatus.PENDING }.map { it.proposal }

    fun approve(id: String, confirmed: Boolean = false): ApproveResult {
        val e = entries[id] ?: return ApproveResult.Unknown
        if (e.status != ProposalStatus.PENDING) return ApproveResult.AlreadyDecided
        if (e.proposal.risk == "high" && !confirmed)
            return ApproveResult.NeedsConfirmation("High-risk action: ${e.proposal.actionSummary}. Confirm to run it.")
        e.status = ProposalStatus.APPROVED          // mark first so a double tap cannot run it twice
        return try {
            executor.execute(e.proposal.id, e.proposal.actionTool, e.proposal.actionArgs)
            ApproveResult.Executed
        } catch (ex: Exception) {
            e.status = ProposalStatus.PENDING
            ApproveResult.Failed(ex.message ?: ex::class.simpleName ?: "action failed")
        }
    }

    fun reject(id: String): Boolean {
        val e = entries[id] ?: return false
        if (e.status != ProposalStatus.PENDING) return false
        e.status = ProposalStatus.REJECTED
        return true
    }

    /** Edit changes the action's arguments (for example the message text). It stays pending: editing is never approving. */
    fun edit(id: String, changes: Map<String, Any?>): Boolean {
        val e = entries[id] ?: return false
        if (e.status != ProposalStatus.PENDING) return false
        e.proposal = e.proposal.copy(actionArgs = e.proposal.actionArgs + changes)
        return true
    }
}
