# Replay migrations to Schema XML

[Documentation index](../README.md) · [Task reference](task-reference.md)

`replayMigrations` creates the before Schema XML from migration SQL on an empty,
disposable database. Pass its output to `generateDiffSql`; the existing XML-only
workflow still needs no database. Only empty-database replay is implemented.
Baseline XML support is pending. Verified disposable-server scenarios are listed below.

## Configuration

```groovy
migration {
    sqlDirectory = file('src/main/resources/sql')
}
tasks.named('replayMigrations') {
    replayEnabled = true
    outputFile = layout.buildDirectory.file('schema/before.xml')
    dataSource {
        jdbcUrl = providers.environmentVariable('SQLAPP_REPLAY_JDBC_URL')
        username = providers.environmentVariable('SQLAPP_REPLAY_USER')
        password = providers.environmentVariable('SQLAPP_REPLAY_PASSWORD')
    }
}
tasks.named('generateDiffSql') {
    originalFile = tasks.named('replayMigrations').flatMap { it.outputFile }
    targetFile = file('schema/target.xml')
}
```

Provide the JDBC driver and dialect on the task runtime classpath as described
in [Getting started](getting-started.md). Review the SQL files before enabling
execution. The replay connection must be configured on the task: the migration
extension's connection is never inherited. The database must be exclusive to
this run and disposable. Verified server scenarios are listed below.
See the [embedded example](../../examples/gradle/README.md#migration-replay).

## Settings and execution

| Property | Default and meaning |
|---|---|
| `dataSource` | Required, task-local connection |
| `replayEnabled` | `false`; explicit opt-in to execution and cleanup |
| `outputFile` | Required; UTF-8 Schema XML without rows or replay history |
| `sqlDirectory` | Inherited from migration; must be an existing directory |
| `setupSqlDirectory`, `finalizeSqlDirectory` | Inherited; optional task overrides |
| `recursive`, `encoding`, `repeatableMigrations` | Inherited; command defaults are `false`, `UTF-8`, `false` |
| `rejectNonTransactional`, `lockTimeoutSeconds` | Inherited; command defaults are `false` and unset |
| `fileDirectory`, `placeholders`, `placeholderPrefix`, `placeholderSuffix`, `parameters` | Inherited SQL conversion settings, with task overrides |
| `includeSchemas` | Empty list selects the connection's current schema; exact names |
| `target` | `schema`; multiple output schemas require explicit `catalog` |
| `keepObjects` | `false`; keep created objects for inspection when enabled |

Replay applies versioned UP files in migration order, enabled repeatables, and
the normal setup/finalize phases. Configured hooks run even when no SQL files
are pending. Execution uses the normal migration executor and transaction rules,
including nontransactional files. It always runs through the last file version.
It does not inherit history-table settings, version limits, history-only modes,
plan approval, drift inputs or execution-report destinations. Every invocation
replays; Gradle up-to-date skipping and build cache reuse are disabled.

A missing or unset SQL directory is an error before mutation. An existing directory
with no versioned SQL and no enabled repeatable emits a warning. Required rows
can be prepared through a task-local setup directory; required roles, tablespaces
and other server objects must be prepared in the disposable environment. SQL
failures are errors and are never skipped. Current files cannot reconstruct old
repeatable contents or historical deployment timing.

## Scope, output and cleanup

The selected schemas and the current schema used for dedicated replay history
must be empty or missing before execution. A refusal does not run cleanup.
New schemas are discovered by comparing schema names before and after replay,
including on failure. Pre-existing schemas outside the checked scope are neither
exported nor dropped. System schemas are not added merely because they are visible.
This is not an SQL sandbox: restrict privileges and do not write SQL that modifies
pre-existing schemas outside the scope or server objects.

Names must use the database's reported spelling. A lookup that finds only a
case variant fails before any mutation, including on case-insensitive products.
Every selected schema must exist after replay; a missing name is an error and
does not replace existing XML. The current schema is resolved through the dialect
reader, including products where JDBC's schema accessor returns no value.

Use the same schema names, catalog identities and XML root hierarchy as target.
MySQL/MariaDB schemas are databases; a differently named disposable database can
produce unwanted schema DROP/CREATE differences. Name remapping is not supported.
The default output is one Schema XML root. If replay creates multiple output
schemas, it fails and asks for an explicit catalog root. Configure target export
with the same root and schema selection. Name primary keys and other generated
constraints explicitly in migration SQL: database-generated names can differ
between runs and produce real metadata differences.

Replay uses dedicated versioned and repeatable history tables in the current
schema, so a migration can create its application schema in its first file.
Both tables and their owned constraints/indexes are omitted from XML. Export
target XML with the real migration history excluded too:

```groovy
tasks.named('exportSchemaXml') {
    target = 'schema'
    includeSchemas.add('PUBLIC')
    dumpRows = false
    excludeObjects.addAll('changelog', 'changelog_repeatable')
}
```

Adapt the exclusions to your configured history names. Otherwise history present
only in target can generate unwanted CREATE SQL.

For multiple schemas, also remove catalog-level roles, users, memberships,
privileges and settings from target export. The replay XML contains only selected
schema structure, not these server objects. The following HSQLDB example is also
maintained as [replay-catalog.gradle](../../examples/gradle/replay-catalog.gradle)
and tested through the real Gradle tasks, with zero generated SQL in both
directions. Configure the export connection independently, and use your actual
schema and history names. Including only the application schemas excludes system
schemas; excluding table names alone does not remove server objects.

```groovy
// Configure the export connection separately for your target database.
tasks.named('replayMigrations') {
    target = 'catalog'
}
tasks.named('exportSchemaXml') {
    target = 'catalog'
    includeSchemas.addAll('APP', 'PUBLIC')
    excludeObjects.addAll('changelog', 'changelog_repeatable')
    dumpRows = false
    converter = { object ->
        if (object.metaClass.respondsTo(object, 'getSchemas')) {
            [object.settings, object.roles, object.users, object.roleMembers,
             object.objectPrivileges, object.columnPrivileges, object.routinePrivileges,
             object.schemaPrivileges, object.userPrivileges, object.rolePrivileges].each { it.clear() }
        }
    } as java.util.function.Consumer
}
```

Replay follows the schema reader's order, as export does. Schema collection diffs
also match schemas by name rather than list position, so order alone does not
generate schema DROP/CREATE. This does not remove genuine differences inside
schemas. The catalog filter above is verified on in-memory HSQLDB only; additional
server objects for other products still require review.

Replay or metadata-reading failure leaves an existing output XML unchanged and
fails the task, stopping dependent diff generation. Cleanup is attempted after
success and failure, except when objects are explicitly kept. Existing checked
schemas are preserved; newly created schemas are removed. Cleanup failures emit
warnings and still allow a successfully read XML to be published. Inspect and
remove remaining objects before retrying. The command exposes scope, warnings,
cleanup failure, retention and migration details through its result getter.

For Java callers use `ReplayMigrationsCommand`, configure an explicit data source,
SQL directory, output file and opt-in, then call `run()` and inspect `getResult()`.

## Verified database scenarios

Disposable Docker tests passed on PostgreSQL 18.4, MySQL 8.4.13 with both
lower-case-table-names modes 0 and 1, and MariaDB 11.4.14. They cover the dialect's
current-schema lookup, case-only mismatch refusal, unrelated-schema preservation,
success/failure cleanup, XML preservation, repeatables and zero SQL differences
against filtered schema export in both directions. MySQL uses Connector/J's
default database term, where the JDBC schema accessor returns null.

PostgreSQL catalog, toast and temporary namespaces are excluded from replay
inventory and rejected as explicit disposable targets. A separate session's
temporary table is preserved while replay creates its own temporary table.
Normal export metadata discovery is unchanged. PostgreSQL 18's named NOT NULL
constraints on history primary-key columns are retained during history-table
normalization.

These tests use container administrative users. Restricted-role combinations,
other server versions and PostgreSQL-derived products have not been verified.
