# AquaData LSDFMS — Code Style and Engineering Rules

## 1. General principles

- Preserve the existing project structure and conventions unless a change is necessary and documented.
- Inspect before editing. Do not replace working modules merely to introduce a preferred framework or architecture.
- Prefer straightforward, readable, debuggable production code over clever abstractions.
- Keep changes focused and incremental.
- Use English for identifiers, filenames introduced by the implementation, API names, and code comments. Preserve Spanish domain labels in the user interface where appropriate.
- Keep user-facing language consistent with the existing application and its Spanish-language academic context.

## 2. Code organization

- Follow the language and framework already used by the project.
- Keep UI, API/orchestration, LSDFMS storage logic, indexing, compaction, and concurrency responsibilities separated.
- Do not create duplicate implementations of existing services. Extend or refactor the current implementation only when the behavior requires it.
- Avoid oversized classes and methods with unrelated responsibilities.
- Prefer explicit data structures and algorithms that can be explained during an academic review.
- Do not introduce a dependency for functionality that can be implemented clearly with the project's current tools, especially for the core `INDEX` and `PACK` algorithms.

## 3. Naming and language

- Use descriptive English names for classes, methods, variables, constants, and files introduced or modified.
- Use consistent casing according to the language's established conventions.
- Avoid abbreviations unless they are established domain terms such as `LSDFMS`, `INDEX`, `PACK`, `RAF`, or `API`.
- Names should communicate intent rather than implementation trivia.

## 4. Comments and documentation

- Write comments only when they explain a non-obvious technical reason, invariant, concurrency constraint, file-format detail, or recovery requirement.
- Do not add comments that merely restate the code.
- Avoid vague comments, TODOs without an owner/condition, decorative separators, and conversational commentary.
- Prefer clear code and precise method names over explanatory comment blocks.
- Document public interfaces, file formats, algorithms, and operational procedures where that information is needed to maintain or verify the system.

## 5. Error handling and observability

- Never silently swallow exceptions.
- Include enough context in errors and logs to identify the operation, file/component, and failure stage without exposing secrets.
- Close file handles and other resources reliably.
- Validate external input, file lengths, offsets, record boundaries, metadata references, and operation states.
- Do not report a task as successful until the underlying operation has completed and its output has been validated.
- Do not display fabricated progress, resource usage, timings, or cloud status.

## 6. File and storage rules

- Keep the repository's persisted formats explicit and documented.
- Treat record offsets and index references as integrity-critical data.
- Use bounded buffers and streaming/chunked processing where appropriate; do not load the entire large-scale repository into memory without a documented reason.
- Make file replacement and compaction recoverable. Do not destroy the source before the replacement has been validated.
- Keep temporary files identifiable and clean them safely after successful completion.
- Ensure metadata and indexes remain consistent after writes, deletions, and `PACK`.

## 7. Concurrency and parallelism

- Document task boundaries, shared state, synchronization, cancellation, and error propagation.
- Avoid unsynchronized shared mutable state.
- Do not let multiple workers write to the same file region or metadata structure without a deliberate coordination strategy.
- Prefer deterministic partitioning and reproducible work assignment.
- Ensure worker failures are propagated to the operation coordinator.
- Do not equate multithreading on one host with multi-node distributed processing; describe the actual execution topology accurately.
- Measure serial and parallel runs under comparable conditions and verify result equivalence.

## 8. UI and UX

- Follow the approved Ambiental / Sostenible visual direction.
- Use consistent spacing, typography, color tokens, and component behavior.
- Prioritize legibility, accessibility, responsive behavior, and clear operational feedback.
- Distinguish idle, queued, running, completed, cancelled, and failed states where applicable.
- Require confirmation for destructive operations.
- Bind dashboards and charts to real backend data; do not hardcode demo metrics as live values.

## 9. Formatting and code quality

- Keep all changed files formatted using the formatter already adopted by the repository.
- Do not introduce a second formatter or conflicting configuration without need.
- Remove dead code only after confirming it is unused and outside required teaching/reference material.
- Avoid unnecessary dependencies, abstractions, generated files, and broad refactors.
- Keep secrets, credentials, private IP configuration, and machine-specific paths out of committed source.

## 10. Testing and verification policy

- Do not write unit tests after writing implementation code.
- Strongly prefer end-to-end tests as the primary verification mechanism for complete user-visible workflows.
- Choose medium-to-hard scenarios rather than only the simplest happy path.
- Verify realistic combinations such as multiple files, variable-length records, several index fields, deletions followed by compaction, and concurrent processing.
- At the end of E2E runs, produce a verifiable and repeatable artifact: report, logs, screenshots, checksums, or output dataset.
- If isolated testing is unavoidable, first document all plausible failure modes and then design the test/code accordingly.
- Avoid tautological tests and change-detector tests.
- Do not add regression tests for a bug fix unless there is a genuine gap in behavioral E2E coverage.
- Never claim verification that was not actually run.

## 11. Git and commits

- Commit at significant, coherent checkpoints.
- Use Conventional Commit style: `prefix: description`.
- Keep commit descriptions concise and specific.
- Format and run the relevant verification before committing.
- Do not bundle unrelated refactors and feature work into one commit.
- Do not rewrite shared history unless explicitly requested.

## 12. Definition of done

A change is complete only when:
- the implementation matches the relevant requirement;
- existing working behavior has been preserved or intentionally migrated;
- errors and edge cases are handled;
- formatting is applied;
- relevant E2E verification has been run;
- a repeatable artifact is available for substantial workflows;
- documentation reflects actual behavior;
- the change is committed at an appropriate checkpoint.
