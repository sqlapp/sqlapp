# Diagnose a database

Find out why a database is slow, what will break soon, and whether it still matches its
Schema XML. Follow the safety rules in [SKILL.md](../SKILL.md).

These tasks only read. They do not repair anything: propose the repair, and
change the database only after the user agrees.

## Choose the task

| Question | Use | Databases |
|---|---|---|
| Is something about to fail? Sequences that run out, invalid indexes, unvalidated constraints, transaction ID wraparound | `checkDatabaseHealth` | PostgreSQL, CockroachDB, SQL Server, MySQL, MariaDB, TiDB, Oracle |
| Which statements take the time? Did a release make them slower? | `reportSlowQueries` | PostgreSQL, CockroachDB, MySQL, Oracle, SQL Server, TiDB, Db2, SAP HANA, openGauss, H2, ClickHouse |
| Which indexes are duplicate or unused? | `reportIndexUsage` | PostgreSQL, CockroachDB, SQL Server, MySQL, MariaDB, TiDB, Oracle |
| Does the database still match the expected schema? | `checkSchemaDrift` | Those that `exportSchemaXml` reads |

Minimum versions are in the guides. Products built on another one, such as Aurora or
AlloyDB, are mostly not supported by the first three; the task then fails and says so.

For "the database is slow", start with `reportSlowQueries`. Run the other tasks only when
their question matters to the user.

## Configure

Add only the tasks you need:

```groovy
['checkDatabaseHealth', 'reportSlowQueries', 'reportIndexUsage', 'checkSchemaDrift'].each { name ->
    tasks.named(name) {
        dataSource {
            jdbcUrl = providers.environmentVariable('SQLAPP_JDBC_URL')
            username = providers.environmentVariable('SQLAPP_DB_USER')
            password = providers.environmentVariable('SQLAPP_DB_PASSWORD')
        }
        reportFile = layout.buildDirectory.file("reports/${name}.json")
    }
}
tasks.named('checkDatabaseHealth') {
    markdownReportFile = layout.buildDirectory.file('reports/checkDatabaseHealth.md')
}
tasks.named('reportSlowQueries') {
    htmlReportFile = layout.buildDirectory.file('reports/reportSlowQueries.html')
}
tasks.named('reportIndexUsage') {
    markdownReportFile = layout.buildDirectory.file('reports/reportIndexUsage.md')
}
tasks.named('checkSchemaDrift') {
    expectedSchemaFile = layout.projectDirectory.file('schema/expected.xml')
    markdownReportFile = layout.buildDirectory.file('reports/checkSchemaDrift.md')
}
```

A missing privilege or a statistics source that is switched off is a normal first result.
Tell the user which `GRANT` or setting the report or the guide names. Do not run it
yourself, and do not switch to an administrator account to avoid it.

## Health check

Run `./gradlew checkDatabaseHealth`. By default it fails on an `ERROR` finding and also when
something could not be checked.

- Report every finding with its rule, object and severity, `ERROR` first.
- An indeterminate result is not a pass. It usually means a missing privilege.
- The statement that validates a constraint (`HLT008`) reads the whole table and fails
  when a row violates it. Look for such rows first.
- For wraparound (`HLT006`, `HLT007`) look for what holds the cleanup back: old
  transactions, prepared transactions and replication slots. The finding names them.

## Slow queries

Run `./gradlew reportSlowQueries`.

1. Check `complete` in the JSON report. When it is `false`, name the reasons; statements are
   missing from the ranking.
2. Start with the total time, not the mean time: a fast statement that runs very often can
   cost more than a slow one that runs once a day.
3. Set `schemaFile` to a Schema XML of the same database to see the row counts, indexes and
   partition keys of the tables behind each statement.
4. The report has no execution plans. Before you propose an index, ask the user for the
   plan of the statement, or for permission to run `EXPLAIN` on it. Plain `EXPLAIN` does not
   run the statement; `EXPLAIN ANALYZE` **does**, also an `UPDATE` or `DELETE`.

PostgreSQL, MySQL and Oracle count since the last reset, so the numbers can include old
problems. SQL Server, TiDB and CockroachDB report a period, `window`, 24 hours by default; do not set
`window` for the others.

Literals are masked, but table and column names are not: treat the report like a schema
document.

### Compare before and after a release

Keep a JSON report from before the release outside `build`, then compare:

```groovy
tasks.named('reportSlowQueries') {
    baselineReportFile = layout.projectDirectory.file('reports/before-release.json')
    failOnRegression = true
}
```

Both reports must come from the same database. `BELOW_MINIMUM` lists statements that got
slower but ran too rarely to decide.

## Index usage

Run `./gradlew reportIndexUsage`. The candidates are hints and never fail the build.

- `DUPLICATE` is certain. `REDUNDANT` and `UNUSED` are not: a yearly job, a replica or a
  query hint can need an index without a counted read.
- "Not decided" is not "unused". The counters do not cover `minObservationPeriod`, 30 days
  by default. Do not shorten the period to get candidates.
- Before you propose to drop an index, name what was not checked: replicas, rare jobs
  and query hints.
- When the user decides to drop one, use the workflow in
  [schema-change.md](schema-change.md), and keep its definition to create it again.

## Schema drift

`expectedSchemaFile` is the reviewed Schema XML of the project. Do not export it from the
database that you want to check: the comparison would always match.

- `DRIFT001` (missing) and `DRIFT002` (not expected) name objects on one side only.
  Renames are not recognized and appear as both.
- `INDETERMINATE` is usually an expression that the database rewrote, for example `0` as
  `'0'::integer`. Compare the two texts in the report.
- Routines, triggers, privileges and partitions are not compared. The report lists them as out
  of scope; say so.

Ask the user which side is right before you propose a repair. If the database is wrong,
use [schema-change.md](schema-change.md); if the file is outdated, update it.

## Accept a finding

The Markdown reports of the health and drift checks contain an entry for the `policyFile`
for each finding. Add it only when the user accepts the finding, with the reason they gave.

## Guides

- [Database health](https://sqlapp.dev/docs/gradle-plugin/database-health.html)
- [Slow query report](https://sqlapp.dev/docs/gradle-plugin/slow-query-report.html)
- [Index usage report](https://sqlapp.dev/docs/gradle-plugin/index-usage.html)
- [Schema drift](https://sqlapp.dev/docs/gradle-plugin/schema-drift.html)
- [Reports on pull requests](https://sqlapp.dev/docs/gradle-plugin/ci-sarif.html)
