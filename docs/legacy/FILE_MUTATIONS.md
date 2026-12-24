# File mutation service

This document owns the file commit, recovery and editor synchronization contract.
For tool task IDs, deadlines and diagnostic APIs see [TOOL_TASKS.md](./TOOL_TASKS.md);
for the external HTTP endpoint and request-ID retries see [MCP_SERVER.md](./MCP_SERVER.md).

## Ownership

`mods/files/FileMutationService.lua` is the shared entry for synchronous and asynchronous
Agent file tools and file undo/redo. ToolRegistry supplies the mutation classification.
ToolExecutor delegates rather than starting a second snapshot/write pipeline.

`FileMutationEngine` owns the process-wide token, SHA-256 versions, same-directory
staging, strict atomic publication, persistent journals, conditional compensation,
history, result lookup and restart recovery. Scope, working directory and storage
are captured before scheduling; a running publication completes in its original scope.
External writers do not participate in the token protocol: Java filesystem APIs do
not provide atomic hash-compare-and-rename against those writers.

Local asynchronous mutations use the process-owned `FileMutationDispatcher`, not
Activity `xTask`/`lifecycleScope`. A queued worker must run its cancellation/scope
checks and settle even if the originating Activity is destroyed before it starts.
UI callback delivery is not required for releasing transaction ownership.

## Results and cancellation

Compatibility callers receive `(text, ok, result)`. The third result carries the
transaction ID, scope, outcome, commit state, actual path effects, history status,
durability, error code and warnings. Chat messages retain `tool_ok` and `file_result`.
The UI uses structured status instead of guessing from error words in file content.

Cancellation before publication prevents the write. Once publication starts, the
transaction finishes or compensates independently of chat continuation. The worker
releases the native token before dispatching the UI callback. Results are queryable
and replayed from durable storage; UI acknowledgments prevent repeated application.

External MCP editor callbacks have a bounded wait. A queued callback is abandoned on
timeout/cancellation; the UI thread rechecks both before taking a queued prepare. An
already-running prepare retains a native token pin until it exits: releasing the
request's ownership cannot permit a second writer while that editor save still uses
the token. Native publication itself
is not interrupted. Busy external mutation calls fail immediately instead of waiting
on the shared Lua interpreter and consuming all HTTP workers.

Failed external editor finishes discard their potentially consumed opaque snapshot.
Both notification replay and an identical request-ID retry can capture fresh recovery
state and finish the original pending synchronization without republishing the file.
After an Activity is recreated in the same project, the editor can recapture once from
the committed effects and verify their versions before applying them.

Inbound mutation admission checks for pending publications under the request's own
native token, before reserving a request ID. It does not enumerate past editor results.
Identical retries use the transaction's durable result and acknowledgment. Journal
metadata is still checked so an interrupted local write cannot be hidden by an MCP
host's in-memory state. Editor resume schedules one recovery and notification replay.

Fuzzy `replace_in_file` scans non-overlapping matches in the original text only. It
never searches inserted replacement content, including when the replacement has the
same whitespace-normalized signature as the search. A count of zero means all original
matches, not repeated replacement until no match remains.

## Editor

Editor saves use the same native coordinator and expected disk version. Each binding
has a document identity and epoch. Editor synchronization reloads an affected current
document from disk; switching to another document never forces navigation back.
Changes typed during the operation are saved to private `editor-drafts` before reload:
eight slots, at most 1 MiB each. The File menu exposes restoration into the buffer,
without automatically overwriting disk. If the draft cannot be saved, the editor keeps
the current buffer and tab binding. A published disk result stays committed, with editor
synchronization pending.

The layout helper returns a reviewed source candidate to the editor. The original
binding, buffer revision and disk version must still match. It uses the same native
save path and updates the current editor in one undo batch. If the original Activity
was recreated, the candidate can be copied instead. A failed refresh keeps the stale
save baseline and offers a reload of the committed version with draft protection.

Recovery captures UI state without saving stale buffers. Historical effects are
checked against current versions before replay so an old delete/rename cannot act
on a subsequently recreated document. Partial results apply only verified effects;
unknown paths retain their buffer and remain recovery work.

File-browser paste, cut and delete also hold the native writer token. Large manual
operations keep their existing separate file operations rather than recording bounded
Agent snapshots. Cut verifies the destination copy before removing the source;
the editor updates tabs and displays counts from the actual operation results.

## Persistence and migration

PREPARED journals contain bounded reversible snapshots before publication. Recovery
validates schema, IDs, scope, manifests, paths, reserved staging names and hashes;
unknown versions are never blindly overwritten. Publication and compensation are
not a general multi-file atomic transaction. Directory replacement may expose an
intermediate absence. Unsupported atomic moves fail rather than silently downgrading.
Directory fsync capability is separately reported.

The external MCP backend binds the transaction storage to the actual authorized project
directory. It checks shared history and recovery paths against that root; out-of-scope
records remain for local recovery. Replacing the authorized directory invalidates the
grant. Editor saves performed with an inbound token use the same project boundary.
The byte snapshot used by MCP reads and checks produces the same framed SHA-256 version
as transaction snapshots. Line ranges, batch reads and output formats do not change the
version; a change outside the returned range still invalidates it on write.

Recovery uses persistent sequence ordering. Active recovery material is retained;
completed journals no longer referenced by history are reduced to result tombstones.
User history is bounded to ten entries / 4 MiB. Snapshots are limited to 1.5 MiB and
2000 entries. Result tombstones and UI acknowledgment records remain for deduplication.

Legacy `changesets.json` import recomputes hashes from validated text/base64 snapshots,
preserves undo/redo order and uses deterministic import IDs. Source files remain as
backups. Invalid scopes, multiple different sources and occupied new history are
isolated with explicit reports rather than overwritten. Original text-only legacy
snapshots cannot reconstruct bytes that were already lost before migration.

## Verification and remaining acceptance

Lua tests cover entry routing, cancellation, identity, recovery replay, draft handling
and structured UI status. Native fault injection covers staging/publication failures,
external changes during compensation, interrupted recovery and history projection,
corrupt journals, bounded history and legacy migration.

Hang regressions cover unchanged/growing fuzzy replacements, queued process-job
cancellation without UI delivery, queued and running MCP UI timeouts, interruption,
and idempotent token pins. Real Activity teardown and main-thread congestion still
require device acceptance.

Android device acceptance remains necessary: actual shared/external storage providers,
low space/permission failures, real process death and restart, Activity recreation,
rapid project/tab changes and typing during AI operations. Desktop tests and APK builds
do not establish those guarantees. Other IDE file-management and arbitrary MCP/sandbox
writes are external writers unless explicitly routed through this coordinator.
