# Move tables and data to another database

Create the tables in the target, copy the rows and verify them, also between
different products. Follow the safety rules in [SKILL.md](../SKILL.md).

```text
job YAML -> review (no changes) -> approval of its fingerprint -> execution -> result
```

## Choose the task

| Situation | Use |
|---|---|
| Both databases can be reached from one machine | `transferDatabase`, described below |
| They cannot, or files must be handed over | `exportTransferFile`, then `importTransferFile`: [file packages](https://sqlapp.dev/docs/gradle-plugin/file-transfer.html) |
| The copy needs resume, leases or approved repairs | `executeBulkMigrationJob`: [bulk migration](https://sqlapp.dev/docs/gradle-plugin/bulk-migration.html) |

Start with `transferDatabase` unless the user needs one of the others.

For a verified refresh of existing MySQL 8.0.3+ targets, the direct JDBC job also
supports TABLE_REPLACE with REQUIRE_EXISTING and verification enabled. It stages
all copies before per-table publication; coordinate external writes/DDL and keep
the publication journal and retained tables after failure. Connector/J native
transaction-state access and supported InnoDB shapes are required. See
[MySQL replacement scope](https://sqlapp.dev/docs/gradle-plugin/direct-transfer.html#mysql-verified-table-replacement).

Assessment tasks exist for two sources only. For Access to Oracle or SQL Server, run
`assessDatabaseMigration` first; for Oracle, `assessMigration`. For other sources the
review below is the assessment.

**Not transferred:** views, routines and triggers, and sequences that no column
default uses. The review names the views and triggers that use a transferred table, but
not other objects or tables missing from the job. To find those, export the source schema
as shown under "HTML documentation" in [SKILL.md](../SKILL.md) and compare the XML with
the job. List what is left out, so that the user can plan it separately.

## 1. Set up the connections

The runtime classpath needs the dialect module and JDBC driver of **both** databases.
If the request does not make clear which one is the source and which one is the
target, ask before connecting. Name both again when you ask for approval.

```groovy
tasks.named('transferDatabase') {
    configurationFile = layout.projectDirectory.file('transfer.yaml')
    allowExecution = providers.gradleProperty('execute').map { it.toBoolean() }.orElse(false)
    expectedConfigurationFingerprint = providers.gradleProperty('configurationFingerprint')
    sourceDataSource {
        jdbcUrl = providers.environmentVariable('SOURCE_JDBC_URL')
        username = providers.environmentVariable('SOURCE_JDBC_USER')
        password = providers.environmentVariable('SOURCE_JDBC_PASSWORD')
    }
    dataSource {
        jdbcUrl = providers.environmentVariable('TARGET_JDBC_URL')
        username = providers.environmentVariable('TARGET_JDBC_USER')
        password = providers.environmentVariable('TARGET_JDBC_PASSWORD')
    }
}
```

## 2. Write the job

```yaml
formatVersion: 1
source: from
target: to
tables: [PUBLIC.CUSTOMERS, PUBLIC.ORDERS]
schemaMode: CREATE_MISSING
# targetSchema: public
```

- `source` and `target` are labels, not connections. Never put a URL or a password here.
- Write table names as the source records them, and include the tables that foreign
  keys refer to.
- `schemaMode: CREATE_MISSING` creates missing tables. `REQUIRE_EXISTING`
  uses tables that are already there. The target schema itself must exist.
- By default the target tables must be empty and the copied rows are verified. Keep
  both defaults.
- To create only the tables, add `dataMode: SCHEMA_ONLY`.

Start with this small job. Add name mappings, type conversions or default conversions
only when the review shows that they are needed. Replacing existing rows
(`STAGED_REPLACE`), copying only newer rows (`INCREMENTAL`) and changing existing
tables (`APPLY_DIFFERENCES`) have their own conditions: read the
[direct transfer guide](https://sqlapp.dev/docs/gradle-plugin/direct-transfer.html)
before using them.

## 3. Review

Run `./gradlew transferDatabase` without further options. It reads both databases,
creates no tables, copies no rows and writes `transfer-review.json` to a new folder under
`build/sqlapp-transfer/direct`. The task prints the path.

Show the user:

- the tables, and whether each one is created or already exists. The copy can also create
  the table `SQLAPP_BULK_MIGRATION_CHECKPOINT` in the target
- the generated schema SQL
- the warnings, above all `[SCHEMA_DEFAULT_UNRESOLVED]` (the default is missing in
  the target), `[SCHEMA_DEFAULT_CONVERTED]` and `[SCHEMA_CHECK_CONVERTED]` (it can
  behave differently), and CHECK conditions that are not created
- the tables and objects that are not transferred. For `[SCHEMA_DEPENDENT_OBJECT]` the
  review proposes the SQL of the views in `dependent-views.sql`, next to the report
- that applications should not write to the source during the copy: the reads do not
  share one snapshot

The review has no row counts. If the user needs them, run `countAllTables` with the
`dataSource` of the source.

Fix what the user does not accept in the job, and review again.

## 4. Execute after approval

The value to approve is `review.prepared.job.fingerprint` in `transfer-review.json`.
After the user has approved that review:

```shell
./gradlew transferDatabase -Pexecute=true -PconfigurationFingerprint=sha256:...
```

Pass the values on the command line; do not store them in the build. An edited job
has a new fingerprint and needs a new review.

The fingerprint covers only the job file. Execution reviews the databases again
and does not compare the result with the approved review. If a mapping file, the
source schema or the target changed since the approval, review and ask again.

If the user also approved the proposed views, create them after the copy with a task for
the target. Do not use `migration` when it is configured for the source:

```groovy
tasks.register('createTargetViews', dev.sqlapp.gradle.plugins.SqlExecuteTask) {
    directory = layout.projectDirectory.dir('sql/target-views') // holds only the approved script
    dataSource {
        jdbcUrl = providers.environmentVariable('TARGET_JDBC_URL')
        username = providers.environmentVariable('TARGET_JDBC_USER')
        password = providers.environmentVariable('TARGET_JDBC_PASSWORD')
    }
}
```

## 5. Check the result

Read `transfer-result.json`, also after a failure. Report the copied tables, the
verification result and the remaining warnings. Do not call the migration complete
while there are unresolved defaults, missing constraints or objects from the
"not transferred" list.

After a failure, committed rows and created tables can remain. Nothing is cleaned up
or resumed automatically, and the next run refuses tables that are not empty. Show
the user what was left. Never truncate or drop target tables without their approval.

If the result of a staged replacement is uncertain, use `compareTransferStaging`
before doing anything else.
