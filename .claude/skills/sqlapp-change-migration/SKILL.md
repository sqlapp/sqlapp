---
name: sqlapp-change-migration
description: Implement or fix sqlapp bulk migration, checkpoint, verification, restart or staged publish behavior. Use when changing migration execution semantics, transaction outcomes or artifact validation; not for merely configuring an existing migration or adding a dialect capability.
metadata:
  internal: true
---

# Change migration execution safely

Read root and affected module `AGENTS.md`, `docs/development/design-principles.md`
and the relevant guide under `docs/migration/`. Use
`docs/development/ai-guide.md` to locate the current implementation. Specifications
describe intent; confirm actual entry points and implemented status in source.

## Select the owning layer

- `sqlapp-command`: `BulkMigration`, file/YAML I/O, operational reports and the
  high-level workflow. Start with `BulkMigrationTest` in
  `sqlapp-command/src/test/java/dev/sqlapp/data/db/command/migration/bulk`.
- `sqlapp-core`: reusable planning and execution in
  `dev.sqlapp.jdbc.bulk.migration`, with `BulkMigrationJobExecutorTest` as a
  starting point. Shared schema planning lives in `dev.sqlapp.data.schemas.migration`.
- Dialect module: vendor transaction, SQL and catalog behavior. A shared executor
  must not grow database-name branches to work around vendor differences.
- Gradle plugin: property exposure only. Use `sqlapp-add-gradle-task` when the
  command's public configuration must also be exposed there.

Trace a call from the high-level entry point to the changed execution path and
back to its result. Keep the facade composed from the same planners, validators
and executors used by advanced callers.

## Define the changed transition before editing

For the affected phase, record the precondition, durable evidence, database side
effect, commit boundary and observable outcome. Distinguish failure before commit,
confirmed rollback, confirmed commit and an unknown commit outcome. Inspect the
existing state types instead of inventing a parallel status system.

Check only the relevant boundaries, but follow them through restart and repair:

- Checkpoint progress versus committed rows; retry must not skip or duplicate data.
- Plan identity, resolved object/data-set IDs and configuration/data fingerprints;
  reject mismatched evidence before writes. Do not invent a safe fingerprint default.
- Parent/child load order, cursor validity across commits and parameter limits.
- Nontransactional DDL, sequence synchronization and cleanup after partial failure.
- Staging cleanup: known rollback can permit cleanup; unknown commit outcome needs
  reconciliation, not an automatic destructive retry.
- Verification and cutover reports: expose warnings, unsupported items and lost
  guarantees. Successful execution is not proof of equivalent data.

Preserve the original Schema when building a converted target candidate. Keep
ordinary CREATE generation strict; heterogeneous conversion belongs at the
migration boundary. When row-data XML is involved, check that the command actually
supports conversion before transforming it.

## Prove observable outcomes

Add a focused regression for the changed transition, including the relevant failure
and restart path. Use existing injected failures or local test doubles where
possible. For actual SQL use disposable embedded fixtures as existing tests do;
they cannot prove a vendor's DDL rollback or commit-status guarantees.

```powershell
.\gradlew.bat :sqlapp-command:test --tests '*BulkMigrationTest'
.\gradlew.bat :sqlapp-core:test --tests '*BulkMigrationJobExecutorTest'
```

Choose the affected test first, then module and dependent tests. Do not run an
external database without authorization. If vendor verification is unavailable,
state the exact guarantee that remains unverified.

Update the owning migration guide and use `sqlapp-docs-sync` for translations.
Report public configuration/artifact changes, database effects, failure semantics,
executed checks and remaining limitations. Editing the implementation does not
authorize running it against the user's data.
