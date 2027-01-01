# Database health check

`checkDatabaseHealth` reads the catalog of a live database and reports states that
tend to become an outage:

- sequences and identity columns that run out of values,
- indexes that exist but are not used by the database, because an operation left them
  unusable or the index is disabled,
- constraints that existing rows can violate, or that are not enforced at all,
- PostgreSQL databases that approach transaction ID wraparound, where the server
  refuses every write.

It only reads catalog views. It changes nothing and is separate from
`planMaintenance` and `applyMaintenance`.

Supported databases:

- **PostgreSQL 10 and later.** Products built on PostgreSQL, such as Aurora,
  AlloyDB, EDB and YugabyteDB, are not supported.
- **CockroachDB 24.3 and later.** Tested on v24.3.39 and v25.4.24. Checks
  sequence usage (`HLT001`, `HLT002`), invalid indexes (`HLT003`) and
  unvalidated constraints (`HLT008`). Wraparound (`HLT006`, `HLT007`),
  partitioned-index attachment (`HLT005`) and `NOT ENFORCED` (`HLT009`) do not
  apply to CockroachDB.
- **SQL Server 2016 and later and Azure SQL.** Tested on SQL Server 2017 and 2022;
  not tested on SQL Server 2016 or Azure SQL.
- **MySQL 5.7 and later.** Tested on 5.7, 8.0, 8.4 and 9. Products compatible with
  MySQL, such as Aurora MySQL and OceanBase, are not supported.
- **MariaDB 10.5 and later.** Tested on 10.5, 11.4 and 11.8.
- **TiDB 7.5 and later (7.x and 8.x).** Tested on v7.5.6 and v8.5.4. Checks
  `AUTO_INCREMENT` usage (`HLT001`, `HLT002`); user sequences are reported as
  indeterminate because TiDB does not expose sequence positions in the catalog.
- **Oracle Database 12c and later.** Tested on 18c XE and 23ai Free; not tested on 12c,
  19c, 21c or a standby. No view of the Diagnostics Pack is read.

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
| `HLT001` | At least `warnAtPercent` of the values of a sequence or identity column are used | `WARNING` | All |
| `HLT002` | At least `errorAtPercent` of the values are used, or none is left | `ERROR` | All |
| `HLT003` | An index is invalid: a concurrent operation did not finish, or on Oracle the index is `UNUSABLE` or its function is not valid | `ERROR` | PostgreSQL, CockroachDB, Oracle |
| `HLT004` | An index is disabled | `WARNING` | SQL Server, MySQL (MyISAM), MariaDB (MyISAM, Aria) |
| `HLT005` | The index of a partitioned table is not attached for every partition | `INFO` | PostgreSQL |
| `HLT006` | At least `wraparoundWarnAtPercent` of the transaction IDs or multixact IDs are used | `WARNING` | PostgreSQL |
| `HLT007` | At least `wraparoundErrorAtPercent` of them are used | `ERROR` | PostgreSQL |
| `HLT008` | A constraint is not validated: existing rows can violate it | `WARNING` | PostgreSQL, CockroachDB, SQL Server, Oracle |
| `HLT009` | A constraint is disabled or `NOT ENFORCED`: no row is checked | `INFO` | All except MariaDB, TiDB and CockroachDB; on MySQL check constraints from 8.0.16 |

The limit of a sequence is the narrowest of its own range and the types of the
columns that it fills. A `bigint` sequence that fills an `integer` column is
reported when the column runs out. Only columns whose `DEFAULT` refers to the
sequence are known, and on PostgreSQL also the owning column. A sequence used in a
trigger or by an application is checked against its own range only, and the finding
says so.

On MySQL and MariaDB an identity column is an `AUTO_INCREMENT` column. On MySQL a counter
at the highest value of its type means that at most one value is left. The remaining values
are counted in steps of the global `auto_increment_increment`.

On MariaDB sequences are checked too. The next value of a sequence is ahead by up to the
cache size.

On Oracle the next value is `LAST_NUMBER`, which is ahead by up to the cache size. A
sequence with `SCALE` is checked against the digits that its prefix leaves. Session
sequences are not checked, because every session starts them again.

### Indexes

An index that another session is building is not reported on PostgreSQL.

On Oracle an index becomes `UNUSABLE` when its table or a partition is moved or
exchanged. Queries silently work without it, but changes of the table fail when it
enforces a unique or primary key. A function-based index whose function is missing or
invalid makes every insert fail. A partial index is unusable on purpose for partitions
with `INDEXING OFF`, and this is not reported.

An invisible index is not reported: the server keeps it up to date, and hiding it is a
decision.

### Constraints

`HLT008` finds what a change in two steps or a bulk load left behind: a constraint
added with `NOT VALID` (PostgreSQL) or `WITH NOCHECK`, or enabled again without
`WITH CHECK` (SQL Server), or enabled with `ENABLE NOVALIDATE` (Oracle). New rows are checked, old rows are not, and the optimizer
cannot rely on the constraint. The finding names the statement that validates it.
That statement reads the whole table and fails when a row violates the constraint, so
look for such rows first.

`HLT009` is only an information, because a constraint can be off on purpose. To treat
it as a problem, raise its severity with `ruleSeverities` in the policy file.

A constraint that a table inherits or a partition receives is reported once, for the
parent. A SQL Server constraint with `NOT FOR REPLICATION` is not reported as
unvalidated, because the server never trusts it, even after a validation. The
constraints of Oracle views are not reported, because they are never enforced.

MySQL does not record whether existing rows were checked, for example after a load with
`foreign_key_checks = 0`, so `HLT008` is listed as unsupported there.
MariaDB does not record it either, and it cannot turn off a single constraint, so neither
`HLT008` nor `HLT009` exists there.

### Transaction ID wraparound

PostgreSQL normally prevents wraparound by itself: autovacuum cleans up a table from
an age of `autovacuum_freeze_max_age`, 200 million by default, which is about 9%. A
database that reaches 50% therefore shows that autovacuum is blocked or cannot keep
up. The finding names what to look at:

- the three oldest tables of the connected database, also temporary tables that a
  crashed session left behind,
- old transactions, prepared transactions and replication slots that hold the cleanup
  back.

One run checks every database of the server, because one old database stops the writes
of all. Run the task on the reported database to see its tables. `schemas` does not
apply to these rules; leave out a database by its name in `excludeObjects`.

## Settings

| Setting | Default | Meaning |
|---|---|---|
| `rules` | every rule the database supports | Rule IDs to check. A named rule that the database does not support fails the task |
| `schemas` | every user schema | Schema names or `*` patterns |
| `excludeObjects` | none | Names or `*` patterns of `schema.sequence`, `schema.table`, `schema.table.index`, `schema.table.constraint` or `schema.table.column`, or of a database for `HLT006` and `HLT007` |
| `warnAtPercent` | `70` | Threshold of `HLT001` |
| `errorAtPercent` | `85` | Threshold of `HLT002`; greater than `warnAtPercent`, at most 100 |
| `wraparoundWarnAtPercent` | `50` | Threshold of `HLT006`, in percent of 2,147,483,648 IDs |
| `wraparoundErrorAtPercent` | `75` | Threshold of `HLT007`; greater than `wraparoundWarnAtPercent`, at most 100 |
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

- **PostgreSQL and CockroachDB:** the last value of a sequence needs `SELECT` or `USAGE` on the
  sequence. On PostgreSQL 14 and later, the role `pg_read_all_data` covers every
  sequence. Indexes, constraints and the PostgreSQL wraparound rules need no privilege.
- **SQL Server:** the catalog views leave out objects that the user may not see,
  without an error. Grant `VIEW DEFINITION` on the database; no other privilege is
  needed.
- **SQL Server:** when a column default names a sequence without a schema and several
  schemas have a sequence of that name, these sequences are indeterminate.
- **MySQL, MariaDB and TiDB:** the server leaves out tables without a privilege, without an error. Grant
  `SELECT` on `*.*`, directly or through a default role.
- **TiDB:** `information_schema.SEQUENCES` does not expose the current sequence position, so user sequences are reported as indeterminate. Leave them out with `excludeObjects` or set `failOnIndeterminate = false` if needed.
- **MySQL and MariaDB:** a MyISAM or Aria table that numbers its rows separately for each
  value of a leading column has no next value in the catalog, so the column is
  indeterminate.
- **MariaDB:** a sequence without the `SELECT` privilege is indeterminate.
- **MariaDB 10.5:** the server does not let a user read a table whose column default uses a
  sequence on which the user has not both `SELECT` and `INSERT`. The table is indeterminate.
  Grant them on the sequence, or leave the table out with `excludeObjects`. MariaDB 10.6 has no such limit.
- **Oracle:** `SELECT_CATALOG_ROLE` makes every schema visible. Without it only the
  objects that the user can access are read.

On MySQL, MariaDB and Oracle a user who sees only some schemas can still run a complete check of
those. Name them in `schemas`, without a pattern: on MySQL and MariaDB databases on which the user
has `SELECT`, on Oracle the schema of the user.

```groovy
checkDatabaseHealth {
    schemas = ['APP']
}
```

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
