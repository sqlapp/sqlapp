---
name: sqlapp
description: Use the sqlapp Gradle plugin (dev.sqlapp.db) to export and compare database schemas, generate and check change SQL, run versioned migrations, transfer tables between databases, generate HTML/ER documentation, generate test data, find slow queries and other problems, and maintain partitions and expired rows. Use when a build applies dev.sqlapp.db or the user mentions sqlapp, for example "add a column with sqlapp", "スキーマの差分SQLを作って", "OracleからPostgreSQLへ移行したい", "ER図を作って", "テストデータを作って", "遅いSQLを調べて" or "古いデータを削除したい". Do not use for Java code with the sqlapp-jdbc client (use the sqlapp-jdbc skill) or for developing sqlapp itself.
---

# sqlapp

sqlapp reads a database into Schema XML and works from that file: comparison,
change SQL, checks, documentation and transfers. Tasks run through the project's
Gradle Wrapper (`./gradlew <task>`, in PowerShell `.\gradlew.bat <task>`).

## Before the first task

1. Find the build that applies `dev.sqlapp.db` and note its version. sqlapp needs
   Java 25. If the plugin is missing, follow
   [getting started](https://sqlapp.dev/docs/gradle-plugin/getting-started.html)
   and ask before adding it to the build.
2. Check that the runtime classpath has the dialect module of the database
   (`dev.sqlapp:sqlapp-core-<db>`, same version as the plugin) and its JDBC driver.
3. Reuse the tasks, file locations and connection settings that the build already
   has. Match its DSL: the examples here are Groovy; for `build.gradle.kts` see the
   [Kotlin DSL guide](https://sqlapp.dev/docs/gradle-plugin/kotlin-dsl.html).
4. Do not guess task or property names. The website describes the current version,
   which can be newer than the installed one. `./gradlew tasks` lists the installed
   tasks in groups whose names start with `sqlapp`. Gradle does not list the
   properties of a task: take them from the examples in this skill and the
   [task reference](https://sqlapp.dev/docs/gradle-plugin/task-reference.html). An
   unknown property fails the build before the task runs.

## Safety rules

**Credentials and data**

- Pass connections through environment variables
  (`providers.environmentVariable('SQLAPP_JDBC_URL')`) or the mechanism the build
  already uses. Never write credentials to a file, and never print or read their values.
- Do not list environment variables (`env`, `printenv`, `Get-ChildItem Env:`), not even
  filtered by name: other secrets can match. To see whether one variable is set, use
  `[ -n "$SQLAPP_JDBC_URL" ] && echo set`, in PowerShell `Test-Path Env:SQLAPP_JDBC_URL`.
- Set `dumpRows = false` on `exportSchemaXml`. The default is `true`, which writes
  table rows into the XML. Export rows only when the user asks for them.

**Changing a database**

- Before a task that changes a database, show the user the target, the task and
  what it will change, and wait for approval. Approval of a review or plan covers
  only that review or plan; if it changes, ask again.
- Set `allowExecution = true` and `expectedConfigurationFingerprint` only after the
  user has approved the review they belong to. Copying the fingerprint from a report
  is not an approval.
- Set `rehearsalEnabled = true` only for a database that you created for the rehearsal,
  such as an in-memory one, or that the user has confirmed to be disposable.
- Never edit a versioned SQL file that has been applied. Add a new one.

**Failed checks**

- Do not make a check pass by adding suppressions, lowering severities or turning off
  `failOn...` options. Fix the cause, or ask the user to accept the finding and
  record their reason.
- Say which checks were not run. Do not describe a skipped or `INDETERMINATE` check
  as passed.

## Choose a workflow

| The user wants to | Start with | Effect on the database | Read |
|---|---|---|---|
| Create before Schema XML from migration history or a baseline | `replayMigrations` | Disposable DB only; explicit replay connection and opt-in; paired baseline file/version when needed | [references/schema-change.md](references/schema-change.md) |
| Generate Java runtime entities from Schema XML (including typed JSON Map/Bean overrides) | `generateJavaEntities` | None; review sources, warnings and manifest | [Guide](https://sqlapp.dev/docs/gradle-plugin/java-entities.html) |
| Change a schema: generate, check and apply SQL | `generateDiffSql` | None until `migration` | [references/schema-change.md](references/schema-change.md) |
| Move tables or data to another database | `transferDatabase` | Review only by default | [references/cross-database-transfer.md](references/cross-database-transfer.md) |
| Assess Access before moving to Oracle or SQL Server | `assessDatabaseMigration` | None | [Guide](https://sqlapp.dev/docs/gradle-plugin/database-migration-assessment.html) |
| Assess an Oracle version upgrade or move | `assessMigration` | None, or reads only with a `dataSource` | [Guide](https://sqlapp.dev/docs/gradle-plugin/oracle-migration-assessment.html) |
| Generate HTML documentation and ER diagrams | `exportSchemaXml`, then `generateHtmlDocs` | Reads metadata | [Guide](https://sqlapp.dev/docs/gradle-plugin/schema-sql-and-html.html) |
| Generate test data | `exportSchemaXml`, then the generator tasks | The insert **changes it** | [references/test-data.md](references/test-data.md) |
| Check that a database matches its Schema XML | `checkSchemaDrift` | Reads metadata | [references/diagnosis.md](references/diagnosis.md) |
| Find exhausted sequences, unusable indexes and unvalidated constraints | `checkDatabaseHealth` | Reads catalog views | [references/diagnosis.md](references/diagnosis.md) |
| Find slow queries | `reportSlowQueries` | Reads catalog views | [references/diagnosis.md](references/diagnosis.md) |
| Find duplicate or unused indexes | `reportIndexUsage` | Reads catalog views | [references/diagnosis.md](references/diagnosis.md) |
| Maintain partitions | `planMaintenance`, then `applyMaintenance` | `applyMaintenance` **changes it** | [references/maintenance.md](references/maintenance.md) |
| Delete expired rows | `planMaintenance`, then `applyMaintenance` | `applyMaintenance` **changes it** | [references/maintenance.md](references/maintenance.md) |
| Transform data with tested SQL models | `executeMigrationModels` | **Changes it** | [Guide](https://sqlapp.dev/docs/gradle-plugin/migration-models.html) |
| Show findings on pull requests | `sarifReportFile` of the check tasks | Same as the check | [Guide](https://sqlapp.dev/docs/gradle-plugin/ci-sarif.html) |

Connecting to a file database such as HSQLDB can rewrite its files, or create empty ones,
even when a task only reads.

Supported databases and versions differ per task. Check the guide before promising
that a task works on the user's database. For anything not listed, look in the
[task reference](https://sqlapp.dev/docs/gradle-plugin/task-reference.html), which
states the database effect of every task.

### HTML documentation and ER diagrams

```groovy
tasks.named('exportSchemaXml') {
    dataSource {
        jdbcUrl = providers.environmentVariable('SQLAPP_JDBC_URL')
        username = providers.environmentVariable('SQLAPP_DB_USER')
        password = providers.environmentVariable('SQLAPP_DB_PASSWORD')
    }
    includeSchemas.add('public') // as the database records it, for example PUBLIC
    target = 'schema'            // one schema; use 'catalog' for several
    dumpRows = false
    outputDirectory = layout.buildDirectory.dir('schema')
    outputFileName = 'docs.xml'
}
tasks.named('generateHtmlDocs') {
    dependsOn(tasks.named('exportSchemaXml'))
    targetFile = layout.buildDirectory.file('schema/docs.xml')
    outputDirectory = layout.buildDirectory.dir('docs/database')
}
```

Run `./gradlew generateHtmlDocs` and open `index.html`; `relationships.html` has the ER
diagrams. If the project already has a Schema XML, use it as `targetFile` and leave out
the export. With `target = 'catalog'` the pages also list database users, privileges and
settings, which can include server paths: tell the user before they share them. Share the
whole output folder; `clean` deletes it while it is under `build`.

## When a task fails

1. Read the report file, not only the console. The check tasks write their reports
   before they fail the build.
2. Separate a failed policy (a finding to resolve) from an execution failure
   (configuration, classpath, connection or permission).
3. Fix the cause and run the same task again.
4. If a task that changes a database failed, do not simply run it again. Earlier
   steps may be committed. Inspect the report and the database state first, and
   report both to the user.

For setup problems see
[troubleshooting](https://sqlapp.dev/docs/gradle-plugin/troubleshooting.html).

## Scalar formats

For CSV/TSV formatting use the converter settings documented in
[custom tasks](https://sqlapp.dev/docs/gradle-plugin/custom-tasks-and-migrations.html#scalar-converter-settings).
Use category settings first, exact type overrides second and converter/factory
class registration last. Do not retain converter instances in Gradle task state.
The executable offline example is `examples/gradle/converters.gradle`.
