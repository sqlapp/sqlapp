# Change a schema

Generate change SQL from two Schema XML files, check it, and apply it as a versioned
migration. Follow the safety rules in [SKILL.md](../SKILL.md).

```text
before.xml + after.xml -> SQL -> risk check -> rehearsal -> plan -> approval -> apply -> drift check
```

Steps 1 to 6 do not change the shared database. If the project already has
hand-written migrations and the user only wants one more, write the SQL file, then
start at step 5. The paths below are examples; keep the project's own.

## 1. Export the schema before the change

```groovy
tasks.named('exportSchemaXml') {
    dataSource {
        jdbcUrl = providers.environmentVariable('SQLAPP_JDBC_URL')
        username = providers.environmentVariable('SQLAPP_DB_USER')
        password = providers.environmentVariable('SQLAPP_DB_PASSWORD')
    }
    includeSchemas.add('public')
    target = 'catalog'
    dumpRows = false
    outputDirectory = layout.projectDirectory.dir('schema')
    outputFileName = 'before.xml'
}
```

If the project keeps a reviewed snapshot, use that file instead of overwriting it.
A catalog export also lists settings, roles and privileges and can be long: search
it for the tables you need instead of reading all of it.

For replayable histories, use
`replayMigrations` to generate the before XML instead. Configure its connection
explicitly; the migration connection is never inherited. See the
[migration replay guide](https://sqlapp.dev/docs/gradle-plugin/migration-replay.html).
For a history that starts from existing structure, supply the paired
`baselineSchemaFile` and `baselineVersion`; the baseline must contain no
application rows. Review `baselineHistoryTableName` when the original history
name differs. Keep the XML-only path for reviewed snapshots.

## 2. Prepare the schema after the change

Copy `before.xml` to `after.xml` and edit only what the user asked for. If the
wanted schema exists in a development database, export it from there instead. Keep
the product and version attributes, and the same catalog and schema names in both files.

A renamed column is a DROP and an ADD unless it is declared, and **its values are
lost**. Declare it in `schema/renames.yaml`, with the names as the Schema XML
records them:

```yaml
formatVersion: 1
columns:
  - table: {catalog: app, schema: public, name: customer}
    from: fax_number
    to: fax
```

`catalog` must match too: it is the `name` of the `<catalog>` element or the
`catalogName` of a `<schema>` root. Use `null` only when the XML records neither. A
`RENAME_UNUSED` warning means that the declaration matched nothing and the column
would still be dropped.

A renamed table is a DROP and a CREATE unless it is declared, and **all its rows are
lost**. Add a `tables:` list to the same file, with `catalog`, `schema`, `from` and `to`
in each entry. `generateDiffSql` stops with an error for a database without support;
never work around it with a DROP and a CREATE.

Then add the declaration to both tasks that compare the files. Leave this block out
when nothing is renamed:

```groovy
['generateDiffSql', 'diagnoseDdlRisk'].each { name ->
    tasks.named(name) {
        renameDetection = 'EXPLICIT'
        renamesFile = layout.projectDirectory.file('schema/renames.yaml')
    }
}
```

## 3. Generate the SQL

```groovy
tasks.named('generateDiffSql') {
    originalFile = layout.projectDirectory.file('schema/before.xml')
    targetFile = layout.projectDirectory.file('schema/after.xml')
    outputDirectory = layout.buildDirectory.dir('sql/diff')
    outputAsMultiFiles = true
    withVersionDown = false
}
```

Use an empty output directory for each change: file numbers continue from the files
already in it. Read every statement. The SQL must contain what the user asked for
and nothing else; an unexpected DROP usually means a missing rename declaration or a
difference between the two XML files. No files means no differences. A line with only
`;` is a separator, not a statement.

## 4. Diagnose the risks

```groovy
tasks.named('diagnoseDdlRisk') {
    beforeSchemaFile = layout.projectDirectory.file('schema/before.xml')
    afterSchemaFile = layout.projectDirectory.file('schema/after.xml')
    reportFile = layout.buildDirectory.file('reports/ddl-risk.json')
    markdownReportFile = layout.buildDirectory.file('reports/ddl-risk.md')
}
```

The task fails on unsuppressed `ERROR` findings, such as a dropped table or column.
Show the findings to the user. Go back to step 2 to fix the change, or, if the user
accepts the loss, add a suppression to a `policyFile` with the reason they gave.

`WARNING` findings can still fail on existing rows. With the user's agreement, set
`liveDataEnabled = true` and a `dataSource` to count the rows that would fail. This
runs counting queries, which can be slow on large tables.

No findings does not mean safe: a change that no rule covers, such as a rename or a
new nullable column, is counted as out of scope (`NO_APPLICABLE_RULE`).

Locks, table rewrites and online DDL are **not** checked, and hand-written SQL is not
analyzed. Say so when the tables are large or in use.

## 5. Rehearse on a disposable database

`rehearseDdl` creates the old schema, runs the SQL, compares the result with
`after.xml` and drops what it created. It needs an empty, disposable database of
the same product; use a separate connection, never the one from step 1. For HSQLDB
or H2 an in-memory URL such as `jdbc:hsqldb:mem:rehearsal` is enough. For other products, use a throwaway container if
the project has one, or ask the user.

```groovy
tasks.named('rehearseDdl') {
    beforeSchemaFile = layout.projectDirectory.file('schema/before.xml')
    afterSchemaFile = layout.projectDirectory.file('schema/after.xml')
    rehearsalEnabled = true // disposable database only, see the safety rules
    dataSource {
        jdbcUrl = providers.environmentVariable('SQLAPP_REHEARSAL_JDBC_URL')
        username = providers.environmentVariable('SQLAPP_REHEARSAL_USER')
        password = providers.environmentVariable('SQLAPP_REHEARSAL_PASSWORD')
    }
    reportFile = layout.buildDirectory.file('reports/ddl-rehearsal.json')
    markdownReportFile = layout.buildDirectory.file('reports/ddl-rehearsal.md')
}
```

By default it generates the difference itself and does not know rename declarations. For
renamed columns, and for hand-written or edited SQL, copy the files to `sqlDirectory` as
in step 6 first, and list them in order with `sqlFiles.from(...)`.
The tables are empty, so failures that depend on rows are not found. Table spaces,
users, roles and privileges are not rehearsed.

`FAILED` means that the SQL or its result is wrong: fix it. If the schema before the
change cannot be created (`INDETERMINATE`), or the task stops with `INTERNAL_ERROR`,
the SQL was not tried. In that case, or without a disposable database, report that
the SQL was not rehearsed and let the user decide whether to continue. The guide
lists the verified databases.

## 6. Plan the migration

Copy the reviewed SQL into the project's `sqlDirectory` with numbers higher than the
existing files; the names from `generateDiffSql` fit. The `migration` tasks share one
extension:

```groovy
migration {
    sqlDirectory = layout.projectDirectory.dir('migration/up')
    dataSource {
        jdbcUrl = providers.environmentVariable('SQLAPP_JDBC_URL')
        username = providers.environmentVariable('SQLAPP_DB_USER')
        password = providers.environmentVariable('SQLAPP_DB_PASSWORD')
    }
}
tasks.named('migrationPlan') {
    outputFile = layout.buildDirectory.file('reports/migration-plan.json')
    dryRunOutputFile = layout.buildDirectory.file('reports/migration-plan.sql')
    failOnBlockers = true
}
```

Run `./gradlew migrationPlan`. Show the user the target, the pending files, the SQL,
the open findings and the checks that were not run. Pending files that are not part
of this change will be applied too; point them out. Also say that the first
`migration` creates a history table, and that these steps produce no SQL to undo the
change. For a renamed column, search the project for uses of the old name and point out
that applications must change at the same time.

## 7. Apply after approval

Copy the approved `migration-plan.json` out of `build` and name the copy in the
extension, so that a changed file or database state stops the run. Then run
`./gradlew migration`:

```groovy
migration {
    expectedPlanFile = layout.projectDirectory.file('migration/approved-plan.json')
}
```

Afterwards compare the database with `after.xml`:

```groovy
tasks.named('checkSchemaDrift') {
    expectedSchemaFile = layout.projectDirectory.file('schema/after.xml')
    dataSource {
        jdbcUrl = providers.environmentVariable('SQLAPP_JDBC_URL')
        username = providers.environmentVariable('SQLAPP_DB_USER')
        password = providers.environmentVariable('SQLAPP_DB_PASSWORD')
    }
    reportFile = layout.buildDirectory.file('reports/schema-drift.json')
    markdownReportFile = layout.buildDirectory.file('reports/schema-drift.md')
}
```

The history table can appear as an extra object. If `migration` fails,
some statements may already be committed: check the history and the schema before
doing anything else, and do not use `migrationRepair` without the user's approval.

## Guides

- [Schema XML, SQL and HTML](https://sqlapp.dev/docs/gradle-plugin/schema-sql-and-html.html)
- [Column renames](https://sqlapp.dev/docs/gradle-plugin/column-renames.html)
- [DDL risk diagnostics](https://sqlapp.dev/docs/gradle-plugin/ddl-risk-diagnostics.html)
- [DDL rehearsal](https://sqlapp.dev/docs/gradle-plugin/ddl-rehearsal.html)
- [Versioned migrations](https://sqlapp.dev/docs/gradle-plugin/versioned-migrations.html)
- [Schema drift](https://sqlapp.dev/docs/gradle-plugin/schema-drift.html)
