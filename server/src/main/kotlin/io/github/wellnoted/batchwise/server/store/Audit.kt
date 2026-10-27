package io.github.wellnoted.batchwise.server.store

import io.github.wellnoted.batchwise.core.state.Change
import kotlinx.serialization.Serializable

@Serializable
enum class ProposalStatus { PENDING, APPROVED, REJECTED }

@Serializable
data class Proposal(
    val id: String,
    val actorId: String,
    val actorName: String,
    val summary: String,
    val changes: List<Change>,
    val status: ProposalStatus = ProposalStatus.PENDING,
    val createdAt: String,
    val decidedAt: String? = null,
    val decidedBy: String? = null,
    /** The last audit event when it was proposed, so approving can tell whether its records changed since. */
    val baseSeq: Long? = null,
    /** The event an approval made, for undoing it. */
    val auditId: String? = null,
)

/**
 * One applied batch of changes. It's the audit log, the undo record and the
 * sync feed in one: [seq] increases by one per event, [applied] holds the
 * changes as whole records ([Change.wholeRecords]: what was made, so any app
 * version can apply it, and applying it again does no harm), [changes]
 * describes what was asked for, and [inverse] reverses it.
 */
@Serializable
data class AuditEvent(
    val at: String,
    val actorId: String,
    val actorName: String,
    val summary: String,
    /** Human-readable descriptions of the changes as they were asked for. */
    val changes: List<String>,
    val proposalId: String? = null,
    val id: String = "",
    val seq: Long = 0,
    val applied: List<Change> = emptyList(),
    val inverse: List<Change> = emptyList(),
    val keys: List<String> = emptyList(),
    /** Set when this event undid another one. */
    val undoOf: String? = null,
    /** The device that originated the change, for sync. Null for server-side writes. */
    val deviceId: String? = null,
)
