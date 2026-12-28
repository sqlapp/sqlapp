# Replay migrations to create the before Schema XML

[Development index](README.md) · [Migration TODO](TODO.md) · [DDL rehearsal](../gradle-plugin/ddl-rehearsal.md)

Status: stage 1 implemented; stages 2 and 3 pending. Updated: 2026-12-28.

The independent task and the scope below are agreed. Empty-database replay is
implemented as `ReplayMigrationsCommand` and `replayMigrations`; see the
[user guide](../gradle-plugin/migration-replay.md). Baseline settings below remain
planned API, and external-database verification remains pending.

## Purpose and entry point

Create the before Schema XML by applying the current migration files to an
empty, disposable database. Feed the result to `generateDiffSql.originalFile`.
Keep `generateDiffSql` and its XML-only workflow independent of a database.

```groovy
replayMigrations {
    dataSource { /* explicitly configure an empty, disposable database */ }
    replayEnabled = true
    outputFile = layout.buildDirectory.file('schema/before.xml')
    // Optional: includeSchemas, keepObjects, target ('schema' by default; 'catalog' for multiple schemas)
    // Stage 2: baselineSchemaFile together with baselineVersion
}
tasks.named('generateDiffSql') {
    originalFile = tasks.named('replayMigrations').flatMap { it.outputFile }
}
```

Inherit migration SQL directories, recursive discovery, encoding, repeatable
enablement and applicable SQL execution settings from the migration extension.
Allow task-local overrides, including `setupSqlDirectory` for replay data.
Use an explicit mapping of applicable settings rather than copying the extension
wholesale.

Never inherit `dataSource`: it may identify production. Missing replay connection
settings are an error. Do not inherit `expectedPlanFile`,
`preMigrationSchemaFile` or `executionReportFile`; they describe the real
environment. Ignore `lastChangeNumber` and replay through the last available
version. Do not inherit down, repair or history-only execution modes.

## Target scope and safety

- Require `replayEnabled = true` and a dedicated disposable database.
- Default the initial scope to the connection's current schema. `includeSchemas`
  can change the scope; the current schema used for replay history must also be
  checked. Fail clearly when a required schema identity cannot be resolved.
  Resolve the current schema through the dialect's SchemaReader, rather than
  assuming JDBC Connection.getSchema is populated. A case-only mismatch with a
  reported schema is an error before mutation, not evidence of nonexistence.
- Before any mutation, require these schemas to be empty or missing, using the
  object checks of rehearsal. Record the schema names visible before execution.
- Include schemas newly created during replay, identified by the difference
  between schema-name inventories before and after execution. Discover them
  again on failure for cleanup. Baseline creation is part of replay.
- Inventorying names is not permission to export or drop every schema in the
  catalog. Preserve pre-existing schemas outside the checked scope and system
  schemas. In particular, PostgreSQL's `schemas.sql` does not itself exclude
  system schemas.
- The database must be exclusive to this run: name differences cannot distinguish
  concurrent users' new schemas. SQL must not modify pre-existing schemas outside
  the checked scope. Use appropriate database privileges; scope discovery is not
  a sandbox for arbitrary SQL or server-wide changes.
- Unless `keepObjects = true`, attempt cleanup after success and failure. Remove
  objects in the checked empty schemas and new schemas, including replay history;
  drop newly created schemas, but preserve schemas that existed before execution.

Reuse rehearsal safety and cleanup mechanisms where possible, but provide the
scope explicitly. `DdlRehearsal` currently obtains it from before/after models;
replay has no such models. Do not call the whole rehearsal with artificial models
or claim that extracting its existing methods alone solves scope discovery.

Cleanup failure emits a visible warning with remaining objects or the failed
inspection, and does not invalidate an otherwise successful XML read. Retain
access to the cleanup outcome in the command result. The next run must still
perform its empty-target check. `keepObjects` supports inspection without a
separate diagnostic XML option.

## Execution and history

Reuse `MigrationCommand` and its file discovery, dialect SQL splitter, SQL
conversion, transaction policy and commit behavior. Do not replace it with a
loop of independently committed SQL statements. The normal order remains setup,
versioned UP SQL, enabled repeatables, then finalize.

Use a dedicated replay history table name in the connection's current schema,
with its repeatable companion. Normal history can be created before setup and
V1, so using the real configuration such as `app.changelog` would fail when V1
creates `app`. Check the dedicated names for collisions before mutation.

Exclude both dedicated history tables from the output model using their resolved
identities. For baseline input, remove the two history tables identified by the
real migration configuration before creating baseline objects. Account for
associated constraints and indexes so internal history metadata is not exported.
Do not remove application tables by a substring or suffix match.

The target XML must also omit real migration history: document configuring
`exportSchemaXml.excludeObjects` for the versioned and repeatable history tables.
Otherwise a history table present only in target would generate CREATE SQL.
The table-only filter is not mapped to the export command. For catalog output,
also filter target roles, users, memberships, privileges, settings and system
schemas; the [guide's tested catalog example](../gradle-plugin/migration-replay.md)
uses explicit schema inclusion and a converter for catalog-level collections.

Keep ordinary migration behavior: configured setup and finalize run even when no
versioned SQL or repeatable needs applying. History loading adds a placeholder
row that can be selected as pending; an absence of pending SQL files does not
mean the execution-phase gate is closed. Finalize is a normal migration phase,
not failure cleanup. Whether ordinary migration should change this behavior is
a separate decision, outside replay implementation.

## Baseline (stage 2)

Require `baselineSchemaFile` and `baselineVersion` together. The version explicitly
states the last change already represented by the XML; do not infer it from XML
content or the first SQL filename.

1. Read the baseline, remove real history objects, and create its objects using
   the connected dialect's Schema SQL factories in the checked scope.
2. Use `MigrationInsertCommand` with `lastChangeToApply = baselineVersion` and the
   dedicated replay history. Disable repeatables for this step. The insert
   command suppresses versioned SQL and setup/finalize, but would otherwise still
   execute enabled repeatables.
3. Run `MigrationCommand` for the remaining history through its last version.

Mark available versioned files at or below `baselineVersion` as applied. If none
exist, there is nothing to mark; do not require a history row for the exact
baseline version. Support histories whose older SQL was removed and replaced by
the baseline XML. For example, baseline version 5 with only version 10 present
marks no versions and then executes version 10. If the declared baseline version
exceeds the highest available file version, emit a warning rather than reject
it: this may be a configuration mistake, but does not prove the baseline invalid.
An empty versioned directory is valid; there is no highest file version to compare.
Never replay available baseline-covered files as new changes.

Fail before any mutation when `sqlDirectory` is unset or does not exist; the
existing file discovery treats a missing directory as empty. A path that exists
but is not a directory is also an error. An existing directory without versioned
SQL is valid with a baseline. Without a baseline, warn when there is neither
versioned SQL nor an enabled repeatable.

## Output and reproducibility limits

Use the metadata readers of `exportSchemaXml`. Output `schema` by default;
multiple selected or newly created output schemas require explicit `catalog`.
This supersedes the initially agreed catalog default after integration review.
Explicitly disable row dumping. Export selected schemas plus newly created
schemas, not unrelated pre-existing catalog objects. Every selected schema must
exist after replay; otherwise fail and preserve the existing XML. Follow the
schema reader's order, as export does, rather than selection/creation order.
Schema collection differences match schema names independently of list order;
other collection comparison semantics remain unchanged.

Require the disposable environment to use the same schema names and compatible
XML hierarchy as target. MySQL and MariaDB schemas are databases: a different
disposable database name can otherwise become DROP/CREATE differences. Initial
support does not remap catalog or schema identities. Document checking relevant
catalog identities as well as root type before diffing.

Write UTF-8 XML to a temporary file and replace `outputFile` only after replay and
metadata reading succeed. Replay or read failure fails the task and preserves
any previous XML; dependent diff execution must not consume it as a fresh result.
Cleanup warnings alone permit publication. Clean up temporary output on failure.

This produces the result of applying the current files in one migration run,
not every historical deployment state. Current repeatables execute once after
versioned SQL when enabled. Old versions of repeatables and setup/finalize, or
their historical invocation timing, cannot be reconstructed from current files.
Versioned SQL depending on an earlier repeatable may require a baseline and a
replayable subsequent history.

Execute DML in migration files. If SQL requires pre-existing rows, use a task-local
setup directory after baseline creation and before pending versioned SQL. Add no
fixture-specific setting. Missing rows that cause execution failure are errors;
successful replay does not prove correctness against production data.

Required roles, tablespaces and other server objects must be prepared in the
disposable instance. Initial support does not automatically provision, export or
clean up server objects. Do not silently skip SQL that needs them. DDL transaction
limitations remain those of the normal executor and database.

Do not add fingerprints, freshness caches or diagnostic XML in the initial
version. Replay on every invocation; disable Gradle up-to-date skipping and build
cache reuse for the database execution task. Retain Configuration Cache support
where existing task infrastructure permits it.

## Implementation scope and verification

Business logic belongs in `sqlapp-command`; the Gradle task only exposes properties
and invokes the command. Extract shared target-checking and cleanup support into
`sqlapp-core` only where it serves both rehearsal and replay. Keep vendor behavior
in dialects. No dependency additions or XML format changes are planned.

1. Stage 1: reject an unset, missing or non-directory `sqlDirectory` before any
   mutation; test warnings for an existing directory with neither versioned SQL
   nor an enabled repeatable and no baseline. Add empty-database replay with
   HSQLDB tests for current/explicit/new schema
   scope, non-empty refusal, system/unrelated schema preservation, dedicated
   history before V1 creates an application schema, both history exclusions,
   migration order, repeatables, setup/finalize execution with no pending SQL,
   row-free output, cleanup warnings,
   partial failures, `keepObjects` and protection of existing XML. Test explicit
   connection requirements and safe extension-setting inheritance at task level,
   plus task output wiring, repeated execution and Configuration Cache.
2. Stage 2: baseline tests for paired settings, history stripping, marking only
   available baseline-covered files with repeatables disabled, pruned histories
   (baseline 5 with only version 10), a baseline above the last file version
   producing a warning, an empty versioned directory, subsequent execution and
   setup/finalize execution when the baseline leaves no pending SQL.
3. Stage 3: explicitly authorized PostgreSQL, MySQL and MariaDB integration tests
   for readers, identifiers, schema/database naming, privileges and
   non-transactional DDL cleanup. HSQLDB success is not verification of these DBs.

At implementation time update the task reference, schema/SQL guide, an executable
Gradle example and matching Japanese documentation. Explain both XML-only and
replay workflows, history exclusion on target, naming constraints, data/server
prerequisites and cleanup warnings. Existing task APIs and XML formats remain
unchanged; new public task and command properties must match their documentation.

## Implementation references

- [MigrationCommand](../../sqlapp-command/src/main/java/dev/sqlapp/data/db/command/migration/schema/MigrationCommand.java): history initialization, pending-work gate and execution phases.
- [MigrationInsertCommand](../../sqlapp-command/src/main/java/dev/sqlapp/data/db/command/migration/schema/MigrationInsertCommand.java): history-only version marking and suppressed hooks.
- [DbVersionHandler](../../sqlapp-command/src/main/java/dev/sqlapp/data/db/command/migration/schema/DbVersionHandler.java): history placeholder and selection of pending rows.
- [DdlRehearsal](../../sqlapp-core/src/main/java/dev/sqlapp/data/schemas/diagnostics/DdlRehearsal.java): model-derived scope and cleanup outcome.
- [ExportSchemaXmlCommand](../../sqlapp-command/src/main/java/dev/sqlapp/data/db/command/ExportSchemaXmlCommand.java): metadata readers and row-dump setting.
- [RepeatableMigrationTest](../../sqlapp-command/src/test/java/dev/sqlapp/data/db/command/migration/schema/RepeatableMigrationTest.java): existing embedded execution tests.

During specification drafting, the implementation references were inspected
without running tests or connecting to a database. The supplied Claude review reported separate
in-memory HSQLDB checks: finalize executed on a second migration run with no
pending SQL; baseline version 5 with only version 10 marked no applied versions
and executed version 10; history configured as `APP.changelog` failed before V1
could create `APP`. These reported checks have not been independently rerun here
and do not verify the replay task or external databases. Implementation checks
are recorded separately below.

## Stage 1 implementation and verification

This section records the initial implementation checks. The subsequent review
corrections and their verification are recorded in the next section.

Implemented on 2026-12-28 in `sqlapp-core`, `sqlapp-command` and
`sqlapp-gradle-plugin`. No dependency or existing XML/API format changes were
needed. Shared scope validation and cleanup are in `DisposableSchemaScope`;
ordinary migration execution remains in `MigrationCommand`. The replay task
extends `AbstractDbTask`, not the extension-copying task base. It inherits only
explicitly selected SQL properties through providers.

Stage 1 adds no baseline properties. Additional validation rejects a path that
is a file instead of a directory, invalid setup/finalize directories and an
ambiguous schema-root output. Exact schema identity remains required, but a
case-only mismatch is now a configuration error. The integration review changed
the default root from catalog to schema, as described above.

Executed with Java 25 and the repository wrapper. The commands below omit the
machine-local Gradle cache-location override; no external database was used.

```powershell
.\gradlew.bat :sqlapp-core-hsql:test --tests '*HsqlDdlRehearsalTest' :sqlapp-command:test --tests '*RehearseDdlCommandTest' --console=plain
```

Passed after extracting common scope checks and cleanup.

```powershell
.\gradlew.bat :sqlapp-core-hsql:test :sqlapp-command:test --tests '*ReplayMigrationsCommandTest' --tests '*RehearseDdlCommandTest' --tests '*migration.schema.MigrationCommandTest*' --tests '*MigrationTransactionPolicyTest' --tests '*MigrationExecutionFailureTest' --tests '*RepeatableMigrationTest' :sqlapp-gradle-plugin:test --tests '*ReplayMigrationsTaskTest' --tests '*DbPluginTaskGroupTest' --tests '*DatabaseTaskUpToDateTest' --tests '*ConfigurationCacheTest.replayMigrationsReusesConfigurationCacheAndAlwaysRuns' --tests '*ConfigurationCacheTest.runnableReplayExampleExecutesWithTheLocalPlugin' --tests '*RehearseDdlTaskTest' --tests '*SkillExamplesTest' --console=plain
```

HSQLDB module: 242 tests passed. Selected command tests: 37 passed. The Gradle
selection initially had one failure in the new public-skill URL (missing the
HTML suffix); the link was corrected. The replay example and Configuration Cache
tests passed, including actual execution on the second cache-backed invocation.

```powershell
.\gradlew.bat :sqlapp-command:test --tests '*ReplayMigrationsCommandTest' :sqlapp-gradle-plugin:test --tests '*ReplayMigrationsTaskTest' --tests '*DbPluginTaskGroupTest' --tests '*DatabaseTaskUpToDateTest' --tests '*ConfigurationCacheTest.replayMigrationsReusesConfigurationCacheAndAlwaysRuns' --tests '*ConfigurationCacheTest.runnableReplayExampleExecutesWithTheLocalPlugin' --tests '*RehearseDdlTaskTest' --tests '*SkillExamplesTest' --console=plain
```

Passed after correction: 11 command tests and 16 Gradle tests. The executable
example's actual Groovy configuration and SQL fixtures were run through TestKit
with the locally built plugin; the entire companion example project was not run
against a published plugin. Compilation also caught and corrected an invalid
Lombok annotation on the initial result record. Wrapper cache access initially
failed in the restricted environment; subsequent authorized runs used the existing
Gradle cache.

```powershell
node --test site/scripts/translations.test.mjs site/scripts/check-output.test.mjs site/scripts/demo-tabs.test.mjs
python -B scripts/check_documentation.py
node site/scripts/translations.mjs
```

Site script tests: 7 passed. Guide/specification relative file links and changed
files' whitespace were checked. The repository documentation check still reports
the unrelated configuration-cache audit page as unreachable. The translation
check reports no missing required pages, but five existing stale/invalid pages:
compatibility, roadmap, command API, Gradle index and task reference. Replay's
new English/Japanese guide and added index/reference rows match; unrelated
translation drift was not accepted. Only the reviewed replay guide and main
documentation index hashes were accepted.

Not executed: baseline tests, external-database tests, whole core/command/plugin
test suites, the full existing Configuration Cache suite, VitePress production
build or publishing. No tracked generated output was intentionally changed, and
unrelated worktree changes were preserved.

## Review corrections and verification

The integration review identified a destructive regression in schema lookup:
filtering reader results by exact case silently converted an existing schema
into a missing one. `DisposableSchemaScope.read` now rejects a case-only match.
When the filtered reader returns nothing, it checks the unfiltered schema-name
inventory before declaring absence. An existing name whose full metadata cannot
be read is also an error. `DdlRehearsal` separately records the names confirmed
missing during its preflight; only those names can enter schema creation/drop.
The fake-reader safety test returns an empty or populated case variant and
asserts that no JDBC statement, including CREATE or DROP, executes.

The ordering issue was also in shared diff code: `diffObjects` applied an LCS
to the schema list, so moving a schema could produce a DROP/CREATE pair and
duplicate additions/deletions. A core regression test failed before correction.
`DbObjectDifferenceCollection` now matches only `SchemaCollection` entries by
name, respecting the collection's existing lookup rules. Other collection and
column-order semantics are unchanged. Added/deleted schemas and changes inside
a matched schema remain differences. Replay output also follows metadata reader
order, matching export.

The agreed default changes from catalog to schema. Multiple output schemas now
need explicit catalog selection. Every selected schema must exist after replay;
missing selection fails before replacing XML. The current schema comes from the
dialect SchemaReader instead of assuming JDBC's schema accessor is populated.
An embedded test simulates a null JDBC schema accessor and verifies reader use;
this is not MySQL/MariaDB server verification.

Integration coverage uses the same SQL with explicitly named primary keys in
separate in-memory HSQLDB databases. Exported target XML and replayed XML feed
the real diff command in both directions for schema and multi-schema catalog
roots; both directions must produce zero operations. The catalog case also
reverses target schema order and checks both directions. TestKit executes the
actual Gradle tasks for both root types with provider-wired input files and
checks that neither direction writes migration SQL.

The catalog export example is maintained in `examples/gradle/replay-catalog.gradle`.
Its exact source is checked against the guide fence before TestKit executes it.
It includes only application schemas and removes catalog roles, users,
memberships, privileges and settings through the export converter. History uses
the supported object filter: the table-only filter was not mapped to the export
command. An initial applied-script test caught an unavailable model type import;
the example now detects the catalog API at runtime, without a compile-time model
type reference in the applied script.

Shared default build outputs disappeared during some compile attempts, producing
missing-class errors. Subsequent validation isolates output paths under
`build/replay-review-verification` with a temporary init script, without changing
repository build configuration. The script is:

```groovy
gradle.beforeProject { p ->
    if (p.rootProject.projectDir.name == 'sqlapp') {
        p.layout.buildDirectory.set(new File(p.rootProject.projectDir,
            'build/replay-review-verification/' + (p.path == ':' ? 'root' : p.path.substring(1).replace(':', '/'))))
    }
}
```

The focused corrected run passed 2 core order-diff tests, 13 HSQLDB rehearsal
tests and 17 command tests. The isolated catalog TestKit run also passed. Broader
final verification uses the following command (the local Gradle cache-location
override is omitted):

```powershell
$replayInitPath = Join-Path $env:TEMP 'sqlapp-replay-review.init.gradle'
.\gradlew.bat --init-script $replayInitPath :sqlapp-core:test :sqlapp-core-hsql:test :sqlapp-command:test --tests '*ReplayMigrationsCommandTest' --tests '*ReplayMigrationsDiffIntegrationTest' --tests '*RehearseDdlCommandTest' --tests '*migration.schema.MigrationCommandTest*' --tests '*MigrationTransactionPolicyTest' --tests '*MigrationExecutionFailureTest' --tests '*RepeatableMigrationTest' --tests '*GenerateDiffSql*' :sqlapp-gradle-plugin:test --tests '*ReplayMigrationsTaskTest' --tests '*DbPluginTaskGroupTest' --tests '*DatabaseTaskUpToDateTest' --tests '*ConfigurationCacheTest.replayMigrationsReusesConfigurationCacheAndAlwaysRuns' --tests '*ConfigurationCacheTest.runnableReplayExampleExecutesWithTheLocalPlugin' --tests '*ConfigurationCacheTest.replayGuideExportsAndBothDiffTasksProduceNoSql' --tests '*RehearseDdlTaskTest' --tests '*SkillExamplesTest' --console=plain
```

Final result: BUILD SUCCESSFUL. Core reported 3049 cases: 3048 passed and the
existing `CachedScriptEvaluatorTest.testGetEvalExecutor` was skipped. HSQLDB:
244 passed. Selected command tests: 48 passed. Selected Gradle tests: 18 passed,
including both parameterized schema/catalog task integrations. Total: 3358 passed,
one skipped, zero failures/errors. This supersedes the initial implementation's
note that the whole core suite had not been run. Site script tests were rerun:
7 passed. Guide/specification file links and changed-file whitespace checks passed.
The documentation and translation checks retain only the unrelated findings
reported above. No tracked generated output was changed; isolated build outputs
are intentionally ignored verification artifacts.

External databases, baseline execution, publication and the complete companion
example project remain outside this verification. HiRDB changes and its existing
upgrade notes were preserved during verification. English/Japanese replay
guides, the replay task-reference defaults and a separate upgrade section were
updated together. Existing unrelated translation drift and the unreachable audit
page remain as reported above.

The subsequent independent review reports a full run of all four modules in a
copy of the worktree: 5148 cases, zero failures, 39 skipped. This is reviewer-
provided evidence, not a run performed by the implementation agent. The reviewer
approved stage 1 for commit and requested separate commits for the schema diff
fix and replay, excluding HiRDB, fetch-size and snapshot changes. Baseline and
external-server verification remain pending; PostgreSQL verification must cover
temporary schemas such as `pg_temp_*` so they are not treated as new application
schemas. The independently observed ignored export table filter is tracked in
the migration TODO.
