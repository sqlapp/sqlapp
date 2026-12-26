# Database health check

`checkDatabaseHealth` reads the catalog of a live database and reports states that
tend to become an outage:

- sequences and identity columns that run out of values,
- indexes that exist but are not used by the database, because a concurrent build
  failed or the index is disabled.

It only reads catalog views. It changes nothing and is separate from
`planMaintenance` and `applyMaintenance`.

Supported databases:

- **PostgreSQL 10 and later.** Products built on PostgreSQL, such as Aurora,
  AlloyDB, EDB, YugabyteDB and CockroachDB, are not supported.
- **SQL Server 2016 and later and Azure SQL.** Tested on SQL Server 2017 and 2022;
  not tested on SQL Server 2016 or Azure SQL.

On any other database the task fails, because nothing could be checked. The design
is described in the
[database health check specification](../development/database-health-check-design.md).

## Minimal example

```groovy
checkDatabaseHealth {
    dataSource {
        jdbcUrl = providers.environmentVariable('SQLAPP_JDBC_URL')
        username = providers.environmentVariable('SQLAPP_DB_USER')
        password = providers.environmentVariable('SQLAPP_DB_PASSWORD')
    }
    reportFile = layout.buildDirectory.file('reports/database-health.json')
    markdownReportFile = layout.buildDirectory.file('reports/database-health.md')
}
```

Only `dataSource` is required. The console always shows a summary. The reports are
written before the task fails. They never contain the connection URL or the user.

## Rules

| Rule | Meaning | Severity | Database |
|---|---|---|---|
| `HLT001` | At least `warnAtPercent` of the values of a sequence or identity column are used | `WARNING` | Both |
| `HLT002` | At least `errorAtPercent` of the values are used, or none is left | `ERROR` | Both |
| `HLT003` | An index is invalid because a concurrent operation did not finish | `ERROR` | PostgreSQL |
| `HLT004` | An index is disabled | `WARNING` | SQL Server |
| `HLT005` | The index of a partitioned table is not attached for every partition | `INFO` | PostgreSQL |

The limit of a sequence is the narrowest of its own range and the types of the
columns that it fills. A `bigint` sequence that fills an `integer` column is
reported when the column runs out. Only columns whose `DEFAULT` refers to the
sequence are known, and on PostgreSQL also the owning column. A sequence used in a
trigger or by an application is checked against its own range only, and the finding
says so.

An index that another session is building is not reported.

## Settings

| Setting | Default | Meaning |
|---|---|---|
| `rules` | every rule the database supports | Rule IDs to check. A named rule that the database does not support fails the task |
| `schemas` | every user schema | Schema names or `*` patterns |
| `excludeObjects` | none | Names or `*` patterns of `schema.sequence`, `schema.table`, `schema.table.index` or `schema.table.column` |
| `warnAtPercent` | `70` | Threshold of `HLT001` |
| `errorAtPercent` | `85` | Threshold of `HLT002`; greater than `warnAtPercent`, at most 100 |
| `failOnSeverity` | `ERROR` | `INFO`, `WARNING`, `ERROR` or `NONE` |
| `failOnIndeterminate` | `true` | Fail when something could not be checked |
| `policyFile` | none | YAML policy with severity overrides, suppressions and failure conditions, as for [`checkSchemaDrift`](schema-drift.md) |
| `statementTimeout` | `PT60S` | ISO-8601 timeout of each catalog query |
| `reportFile`, `markdownReportFile` | none | JSON and Markdown report |

Names are compared exactly, including case. Set `failOnSeverity` and
`failOnIndeterminate` either on the task or in the policy file, not in both.

## Privileges and incomplete checks

What could not be checked is reported as indeterminate, and it fails the task by
default, unlike in `checkSchemaDrift` and `diagnoseDdlRisk`.

- **PostgreSQL:** the last value of a sequence needs `SELECT` or `USAGE` on the
  sequence. The role `pg_read_all_data` (PostgreSQL 14 and later) covers every
  sequence. Indexes need no privilege.
- **SQL Server:** the catalog views leave out objects that the user may not see,
  without an error. Grant `VIEW DEFINITION` on the database; no other privilege is
  needed.
- **SQL Server:** when a column default names a sequence without a schema and several
  schemas have a sequence of that name, these sequences are indeterminate.

A suppression accepts a finding, not an indeterminate outcome. Leave out an object
that the user may not read with `excludeObjects`, or set
`failOnIndeterminate = false`.

## Accepting a finding

The Markdown report shows for each finding the entry to add to the policy file:

```yaml
suppressions:
  - id: "accept-disabled-index"
    ruleId: HLT004
    target:
      schema: dbo
      type: INDEX
      parent: orders
      name: ix_orders_bulk
    reason: "Disabled between nightly loads"
```

An excluded object is not checked at all. A suppressed finding stays in the report.
