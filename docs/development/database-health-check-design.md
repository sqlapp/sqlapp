# Database health check: read-only preventive checks

[Documentation index](../README.md) · [Development index](README.md)

Status: Phase 1 and the wraparound and constraint rules of Phase 2 are implemented (2026-12-26); see the
[user guide](../gradle-plugin/database-health.md). The rest is a proposal.

`checkDatabaseHealth` reads the catalog of a live database and reports states
that tend to become an outage: sequences and identity columns that run out of
values, indexes that exist but are not used by the database, constraints that are
not validated, and PostgreSQL
databases that approach transaction ID wraparound. It changes nothing and never proposes to run a change itself.

Builds on the diagnostic model of [DDL risk diagnostics](ddl-risk-diagnostics-design.md)
and the [schema drift match check](schema-drift-match-check-design.md).

## Decisions

- **A task of its own.** `checkDatabaseHealth` is not a section of
  `maintenance.yaml`. `planMaintenance` writes a plan that can be approved and
  `applyMaintenance` runs every section by default; a check has nothing to
  apply. The reason for one maintenance workflow is the order of its kinds (rows
  are deleted before indexes are rebuilt), which a check does not have.
- **The existing diagnostic model.** Outcomes are `RuleOutcome`, severities
  `DiagnosticSeverity`, and failure conditions and suppressions
  `DiagnosticPolicy`. There is no combined OK/WARNING/ERROR/UNSUPPORTED status.
- **What could not be checked is never shown as healthy.** See
  [Completeness](#completeness).
- **No SARIF.** `SarifReport` points at lines of a Schema XML file, and
  this check has none.

## Rules

Ruleset `sqlapp-health`, version 1. Rule IDs are never changed or reused.

| Rule | Meaning | Default severity | PostgreSQL 10+ | SQL Server 2016+, Azure SQL |
|---|---|---|---|---|
| `HLT001` | A sequence or identity column has used at least `warnAtPercent` of its values | `WARNING` | Yes | Yes |
| `HLT002` | A sequence or identity column has used at least `errorAtPercent` of its values, or has none left | `ERROR` | Yes | Yes |
| `HLT003` | An index is invalid: a concurrent build, rebuild or drop did not finish | `ERROR` | Yes | Not applicable |
| `HLT004` | An index is disabled | `WARNING` | Not applicable | Yes |
| `HLT005` | The index of a partitioned table is incomplete: not every partition has an attached index | `INFO` | Yes | Not applicable |
| `HLT006` | A database has used at least `wraparoundWarnAtPercent` of its transaction IDs or multixact IDs | `WARNING` | Yes | Not applicable |
| `HLT007` | A database has used at least `wraparoundErrorAtPercent` of them | `ERROR` | Yes | Not applicable |
| `HLT008` | A constraint is checked for new rows but not validated for the existing ones | `WARNING` | Yes | Yes |
| `HLT009` | A constraint is not enforced for any row | `INFO` | From 18 | Yes |

Two thresholds are two rules because a `DiagnosticRule` has one default
severity, and a severity override or suppression applies to a rule: with one
rule an override would give both levels the same severity. Only the more severe
of the two is reported for one object.

A disabled index can be intended, so `HLT004` is a warning. It is a different
rule from `HLT003`, which is always the remainder of a failed operation.

Products built on PostgreSQL (Aurora, AlloyDB, EDB, YugabyteDB, CockroachDB and
others) do not inherit the support. Each is added once it is checked. The lower
bound SQL Server 2016 is the range this check is offered for, not a limit of the
catalog views. Azure SQL reports product version 12; it is recognized by the
dialect resolver through `EngineEdition`.

## Sequence and identity usage

The calculation uses `BigDecimal` and dedicated catalog queries. It does not use
the column readers of the Schema model: they store the next identity value as a
`long`, which overflows for a `bigint` identity that has issued its last value.

- **Next value.** The value the generator issues next, as for `nextValue` in the
  [design principles](design-principles.md). For an unused generator it is the
  start value.
- **Range.** The intersection of the range of the generator (`MINVALUE`,
  `MAXVALUE`) and the ranges of the integer types of every column that it fills.
  With several columns, the narrowest applies.
- **Columns of a sequence.** On PostgreSQL the owning column (`OWNED BY`,
  identity) and every column whose `DEFAULT` refers to the sequence; on SQL
  Server every column whose `DEFAULT` refers to it. SQL Server lets only `db_owner`
  read `sys.sql_expression_dependencies` by default, so the reference is taken from
  the default definition, which the server stores as
  `NEXT VALUE FOR [schema].[name]`. A use inside a function,
  trigger or application is not visible in the catalog. A finding of a sequence
  without a known column says that only the range of the sequence was checked.
- **Origin.** The first value that counts as used. For an ascending generator it
  is the smaller of the start value and 1, but not below the range; for a
  descending one the larger of the start value and -1, but not above the range.
  The bound of the range is not enough: a SQL Server `bigint` sequence starting at
  1 has `MINVALUE` -2^63 and would be half used from the start. The start value
  alone is not enough either: a sequence recreated with `START WITH 2000000000`
  would look unused.
- **Usage.** Values from the origin up to, not including, the next value, divided
  by the values from the origin to the limit, both counted in steps of the
  increment. `used >= threshold` is reported, without rounding. When the next
  value is beyond the limit, no value is left and the usage is 100%. When the next
  value is the limit, one value is left.
- **`CYCLE`.** A cycling generator does not run out of its own range. It is
  still checked when a column cannot hold that whole range, because the insert
  fails at the limit of the column before the generator wraps. Its origin is the
  lower bound of the range (upper bound when descending).
- **Cache.** The catalog value can be ahead of the last value handed out, by up to
  the cache size. This is on the safe side and is not corrected.

## Index states

**PostgreSQL.** `pg_index.indisvalid = false` also holds while a concurrent
build runs, so an invalid index is decided in this order:

1. the index of a partitioned table (`relkind = 'I'`): `HLT005`. An index created
   with `ON ONLY` is invalid until every partition has an attached index;
2. named in `pg_stat_progress_create_index` (PostgreSQL 12 and later): being
   built, no finding;
3. another session holds a lock on the table that a concurrent index operation
   takes (`SHARE UPDATE EXCLUSIVE` or stronger): `INDETERMINATE`. This covers
   PostgreSQL 10 and 11, `DROP INDEX CONCURRENTLY`, and progress rows whose
   details the user cannot see;
4. otherwise `HLT003`.

Catalog rows and locks are not read at the same instant, so a build that ends in
between could look failed. When the first read has a candidate for `HLT003`, the
statement is run once more and only an index that is a candidate both times is
reported.

**SQL Server.** `sys.indexes.is_disabled = 1` on user tables and views. The reason
says so when the index is clustered, because the table is then not accessible.

## Constraint states

- **Two rules.** An unvalidated constraint is mostly the remainder of a change in two
  steps or of a bulk load. A constraint that is not enforced is a decision that the
  catalog records, so it is only an information.
- **PostgreSQL.** `pg_constraint.convalidated` of check, foreign key and not-null
  constraints of tables and domains, and `conenforced` from 18. A constraint that is
  not enforced is also not validated; only `HLT009` is reported. Rows with
  `conislocal = false` are left out: they come from a parent table, also the internal
  foreign key rows for the partitions of the referenced table. Validating the parent
  includes them.
- **SQL Server.** `is_disabled` and `is_not_trusted` of `sys.foreign_keys` and
  `sys.check_constraints`. A disabled constraint is also not trusted; only `HLT009` is
  reported. With `NOT FOR REPLICATION` a constraint stays not trusted even after
  `WITH CHECK CHECK CONSTRAINT` (checked on SQL Server 2022), so `HLT008` does not apply.
- **Not checked.** Whether a row violates the constraint, as only catalog views are read,
  and PostgreSQL foreign keys whose triggers are disabled.

## Transaction ID wraparound

- **Measure.** The age of `pg_database.datfrozenxid` and `datminmxid` in percent of
  2^31, the age at which old rows would seem to be in the future. The server stops
  shortly before: from PostgreSQL 14 with 3 million IDs left.
- **Every database of the server**, also `template0`: the oldest one stops the writes
  of all. `schemas` does not apply, because a user who limits the schemas does not
  mean to switch this off.
- **One finding for one database.** Transaction and multixact IDs have the same cause
  and the same remedy. The reason names those above the threshold, the facts have both.
- **Defaults.** 50 and 75 percent, apart from the sequence thresholds because the
  normal state differs: autovacuum acts from `autovacuum_freeze_max_age`, 200 million
  or 9%. 75% is 1.61 billion, about `vacuum_failsafe_age` (1.6 billion), where VACUUM
  of PostgreSQL 14 and later skips work that is not essential, such as index cleanup. 50% leaves
  about one billion IDs to act.
- **What to do.** The age alone does not help. The finding therefore lists the three
  oldest tables of the connected database, and what is older than
  `autovacuum_freeze_max_age` and so holds the cleanup back: sessions, prepared
  transactions and replication slots. A session that runs VACUUM is left out, because
  ending it would make the state worse. Names of prepared transactions and slots are in
  the report; users and statements are not. Every user can read
  the ages, also of the sessions of others (checked on 10, 14 and 18.4).
- **Not checked.** The space of multixact members, and settings of single tables such as
  `autovacuum_freeze_max_age`.

## Completeness

| Situation | Result |
|---|---|
| PostgreSQL: no `SELECT` or `USAGE` on a sequence | `INDETERMINATE` for the sequence. `last_value` is `NULL` both for an unused sequence and for a missing privilege, so the privilege is read in the same statement |
| PostgreSQL: unlogged sequence on a standby | `INDETERMINATE` for the sequence |
| SQL Server: no `VIEW DEFINITION` on the database | `INDETERMINATE` for the whole rule, as the catalog views leave out rows instead of failing. What is visible is still checked |
| SQL Server: a default names a sequence without a schema and several schemas have that name | `INDETERMINATE` for these sequences |
| The dialect does not support a rule | Listed as `UNSUPPORTED` in the coverage. Fails the policy when the rule was named in `rules`, or when no rule at all could be checked |
| `schemas` matches no checked object | Configuration diagnostic of severity `WARNING` |
| `excludeObjects` pattern matches nothing | Configuration diagnostic of severity `INFO`, because objects come and go |

- `failOnIndeterminate` is `true` by default **for this command only**;
  `DiagnosticPolicy.DEFAULT` does not change. A suppression does not cover an
  indeterminate outcome, so an object that a user may not read is left out with
  `excludeObjects`.
- The report records for each rule the checked and excluded number of objects and
  the catalog views that were read. A `DENY` on a single object in SQL Server is
  not detected.
- A healthy object is counted, not listed. Evaluations are written for findings
  and indeterminate outcomes.

`RuleEvaluation.changeId` holds the subject ID (`S1`, `S2`, ...) of the report. The
subject has the structured target. The catalog of a target is not set: one run
reads one database, and a suppression can then be shared between environments.

## Task settings

Only a data source is required:

```groovy
checkDatabaseHealth {
    dataSource {
        jdbcUrl = providers.environmentVariable('SQLAPP_JDBC_URL')
        username = providers.environmentVariable('SQLAPP_DB_USER')
        password = providers.environmentVariable('SQLAPP_DB_PASSWORD')
    }
}
```

| Setting | Default | Meaning |
|---|---|---|
| `rules` | every rule the database supports | Rule IDs to check |
| `schemas` | every user schema | Schema names or `*` patterns |
| `excludeObjects` | none | Names or `*` patterns of `schema.sequence`, `schema.table` or `schema.table.index` (or `.constraint`, `.column`), or of a database for the wraparound rules |
| `warnAtPercent` | `70` | Threshold of `HLT001` |
| `errorAtPercent` | `85` | Threshold of `HLT002`; greater than `warnAtPercent`, at most 100 |
| `wraparoundWarnAtPercent` | `50` | Threshold of `HLT006` |
| `wraparoundErrorAtPercent` | `75` | Threshold of `HLT007`; greater than `wraparoundWarnAtPercent`, at most 100 |
| `policyFile` | none | YAML policy with severity overrides, suppressions and failure conditions, as for `checkSchemaDrift` |
| `failOnSeverity` | `ERROR` | `INFO`, `WARNING`, `ERROR` or `NONE` |
| `failOnIndeterminate` | `true` | See [Completeness](#completeness) |
| `statementTimeout` | `PT60S` | Timeout of each catalog query |
| `reportFile` | none | JSON report |
| `markdownReportFile` | none | Markdown report |

The thresholds are a starting point and not a recommendation of a vendor. Names
are compared exactly, including case. There is no separate configuration file:
the policy file already holds what is shared.

The reports are written before the task fails on the policy. The number of
statements does not depend on the number of objects.

## Modules

| Module | Changes |
|---|---|
| `sqlapp-core` | `dev.sqlapp.data.db.health`: rules, usage calculation, check and result; `Dialect.createHealthCatalogReader()`; `EvidenceMethod.DATABASE_CATALOG` |
| `sqlapp-core-postgres`, `sqlapp-core-sqlserver` | Catalog queries |
| `sqlapp-command` | `CheckDatabaseHealthCommand`, JSON, Markdown and console report |
| `sqlapp-gradle-plugin` | `CheckDatabaseHealthTask` |

No module dependency is added.

## Phases

1. `HLT001` to `HLT005` on PostgreSQL and SQL Server.
2. `HLT006` to `HLT009` are implemented. Next: MySQL and Oracle.

Duplicate, redundant and unused indexes are not rules of this check but the separate
[index usage report](index-usage-report-design.md), because an index without reads is
a hint and not a wrong state. SARIF is not planned: a state of the database has no
line of a file to point at.

## Tests

- Without a database: thresholds hit exactly and just missed; next value one
  before, at and beyond the limit, including `bigint`; descending, negative and
  stepped sequences; `CYCLE` with a wide and a narrow column; several columns;
  origins; filters; unsupported rules; policy and default differences.
- Command: reports are written before a policy failure; invalid settings.
- Docker: PostgreSQL 10, 11, 16 and 18, SQL Server 2017 and 2022, each with a user
  without the privileges, and a concurrent build in progress.
- Docker, wraparound: PostgreSQL 10, 14 and 18.4. `pg_resetwal` moves the next IDs forward
  to 56% and 79%; a second server has an old session, prepared transaction and
  replication slot. In both the described action resolves the finding. A standby is not
  tested.

## Sources

Checked on 2026-12-26:

- PostgreSQL: [pg_sequences](https://www.postgresql.org/docs/current/view-pg-sequences.html),
  [pg_index](https://www.postgresql.org/docs/current/catalog-pg-index.html),
  [CREATE INDEX](https://www.postgresql.org/docs/current/sql-createindex.html),
  [progress reporting](https://www.postgresql.org/docs/current/progress-reporting.html),
  [explicit locking](https://www.postgresql.org/docs/current/explicit-locking.html),
  [preventing wraparound failures](https://www.postgresql.org/docs/current/routine-vacuuming.html#VACUUM-FOR-WRAPAROUND)
- SQL Server: [sys.sequences](https://learn.microsoft.com/en-us/sql/relational-databases/system-catalog-views/sys-sequences-transact-sql),
  [sys.identity_columns](https://learn.microsoft.com/en-us/sql/relational-databases/system-catalog-views/sys-identity-columns-transact-sql),
  [metadata visibility](https://learn.microsoft.com/en-us/sql/relational-databases/security/metadata-visibility-configuration),
  [HAS_PERMS_BY_NAME](https://learn.microsoft.com/en-us/sql/t-sql/functions/has-perms-by-name-transact-sql),
  [disabled indexes](https://learn.microsoft.com/en-us/sql/relational-databases/indexes/disable-indexes-and-constraints)
