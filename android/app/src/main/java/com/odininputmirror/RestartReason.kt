package com.odininputmirror

import com.odininputmirror.domain.model.MirrorSettings
import com.odininputmirror.domain.model.MirrorStartRequest

/**
 * Why replacing the running mirror with [request] is not a no-op, for the log: a restart loop is
 * only diagnosable from what changed between two ticks. Mirrors the comparison that decides a
 * Restart; when none of it differs, the restart is the one an app update earns.
 */
internal fun restartReason(running: MirrorSettings, request: MirrorStartRequest): String {
    val changes = buildList {
        if (running.source != request.source) add("source ${running.source} -> ${request.source}")
        if (running.sourceGuid != request.sourceGuid) add("source guid ${running.sourceGuid} -> ${request.sourceGuid}")
        if (running.target != request.target) add("target ${running.target} -> ${request.target}")
        if (running.targetGuid != request.targetGuid) add("target guid ${running.targetGuid} -> ${request.targetGuid}")
        request.hideNodes.filterNot { it in running.startedHideNodes }.forEach { add("node $it not hidden") }
    }
    return changes.ifEmpty { listOf("daemon binary updated") }.joinToString(", ")
}
