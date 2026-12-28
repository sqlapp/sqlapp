# sqlapp-jdbc file import

[Development index](README.md) · [sqlapp-jdbc specification](sqlapp-jdbc-spec.md) · [Bulk insert](../data/bulk-insert.md)

Status: stages 1, 2 (XLSX) and 3 (staged SQL processing and diff preview) are
implemented (2026-12-26). For the use see
[Importing files](../data/sqlapp-jdbc.md#importing-files). Text about what exists
"today" describes the state before stage 1. See [Measurements](#measurements) for time
and memory.

## Goal and scope

Load a file into a mapped table with validation, in one call:

```java
ImportResult result = jdbc.importFile(Path.of("products.csv"))
        .into(Product.class)
        .merge();
```

Optional settings stay out of the default path:

```java
ImportResult result = jdbc.importFile(Path.of("products.csv"))
        .charset("windows-31j")
        .into(Product.class)
        .mapColumn("Item code", "code")
        .ignoreColumns("memo")
        .rtrim("code", "name")
        .emptyToNull("description")
        .dateFormat("releasedOn", "yyyy/MM/dd")
        .matchKey("code")
        .staging(StagingMode.REQUIRED)
        .merge();
```

| Stage | Scope |
|---|---|
| 1 (this page) | CSV and TSV; `validate(operation)`, `insert()`, `update()`, `merge()`; column mapping; value normalization; located error list |
| 2 (implemented) | XLSX: sheet/header selection, leading zeros, saved formula results, dates, disk-backed shared strings |
| 3 (implemented) | SQL processing of staged rows (`FileImport.withStaged`) and NULL-safe difference preview (`StagedImport.previewDiff`, `FileImport.previewDiff`) |
| Not placed | Query result export, applying only the valid rows |

Stage 1 reads a `Path`. Streams that can be read only once are excluded because
the file is read twice (see [Execution](#execution)).

## Placement

No new module and no new dependency. The entry point and the validation belong in
`sqlapp-jdbc`. File parsers and bulk executors are already in `sqlapp-core`, on
which `sqlapp-jdbc` depends. `sqlapp-command` already depends on `sqlapp-jdbc`, so
`ImportDataCommand` can later use the same code; stage 1 does not change it.

| Need | Existing part | Gap |
|---|---|---|
| Parse CSV and TSV | `TextFileReader`, `CsvParser`, `TsvParser` | Their settings change values, see [Reading](#reading) |
| Resolve table, columns and properties | `EntityBinding`, registered Schema tables | None known |
| Load rows | `BulkInsertResolver`, `BulkUpsertResolver`, `JdbcBatchBulkInsertExecutor` | Route selection |
| Detect duplicate keys | `BulkUpsertPlan` | Stops at the first duplicate; compares Java values only |
| Own or join a transaction | `SqlappJdbcClient` transaction handling | None known |
| Validate all rows and list errors | None | New |

`CsvRowIteratorHandler` is not used. It skips unknown header names, drops extra
fields, treats missing fields as unset without an error, and decodes a `File`
with replacement of malformed bytes. An import must report these cases.

CSV and TSV are read by univocity-parsers with settings of their own, see
[Parser settings](#parser-settings).

A package-private source interface supplies the header and then records of
values with a location. Values are objects, not only text, so typed formats can be
added later. Mapping, normalization, validation and loading do not know the format.

## Reading

Defaults, with what the existing parsers do. Their behavior was checked
by running univocity-parsers 2.9.1 with the settings the two classes create.

| Case | CSV | TSV |
|---|---|---|
| Empty field | `NULL` | `NULL` |
| `""` | Empty string | Two quote characters; TSV has no empty string |
| Leading and trailing spaces | Kept | Kept; `TsvParser` removes them |
| Line starting with `#` | Data | Data; `TsvParser` drops the line as a comment |
| Field longer than 16 Mi characters | Error with a location | Same |
| Text after a closing quote | Error; reading stops. Spaces there are dropped | Not applicable |
| Quote that is not closed | Error, except when the file happens to end with a quote | Not applicable |
| Line breaks | LF and CR LF, also mixed; CR alone is an error | LF, CR LF and CR, also mixed |
| `\t`, `\n`, `\r`, `\\` | Data | Decoded, as sqlapp writes them; another backslash is data |

- The format comes from the file extension; `.format(...)` overrides it.
- The charset is UTF-8 unless set. A byte order mark is removed. Malformed input is
  an error, never replaced.
- The first line is the header. A blank line is skipped when the header has two or
  more columns. With one column it is a record whose value is `NULL`.
- A record with fewer or more fields than the header is an error.

### Parser settings

A strict parser of our own was written first and compared with univocity-parsers 2.9.1
on 24,000 random small inputs. With these settings univocity read every input that the
strict parser accepted in the same way, so the own parser was dropped:

- The line separator is LF, not detected. Detection uses one separator for the file and
  stored a CR in a value or joined records when line breaks were mixed.
- `keepQuotes` tells the CR of a CR LF from one in a quoted value, and shows a quote
  that is not closed.
- For TSV the line breaks are made LF before parsing, which is exact because a line
  break in a value is an escape there. The last line gets one too; without it the parser
  lost a backslash at the end of the file.
- Lines are counted by the import. The line of the parser leaves out line breaks in
  quoted values.

Reading 240 MiB (3 million records) took about 1.7 s for CSV and 1.9 s for TSV with a
128 MiB heap, the same as the own parser. This is the parser alone, without validation
or a database.

Files of the transfer commands with the format TSV quote their values. The import does
not remove quotes from TSV, so such a file fails at its header.

Changing the defaults of `TsvParser` itself would also fix `ImportDataCommand`, but
is an incompatible change to a shared class and is a separate task.

## Columns

A header name matches a column name or a mapped property name, ignoring case.
`mapColumn(header, column)` overrides this. These are errors before any row is read:

- a header name that matches nothing, unless it is in `ignoreColumns`;
- a repeated header name, or two header names for one column;
- a setting that names an unknown column;
- a generated, computed or hidden column in the file. `keepIdentity()` allows
  an identity column.

**A column that is not in the file is not changed.**

| Operation | Column not in the file | Field is `NULL` | Field is an empty string |
|---|---|---|---|
| Update of an existing row | Keeps its value | Set to `NULL` | Set to an empty string |
| Insert of a new row | Left out of the INSERT, so the database default applies | `NULL` is inserted; the default does not apply | An empty string is inserted |

For `insert()` and `merge()`, a `NOT NULL` column that has no default, is not
generated and is not in the file is an error before any row is read. The default is
taken from the registered Schema, so the Schema must match the database. Oracle
stores an empty string as `NULL`; validation applies the `NOT NULL` check
accordingly.

To get this behavior, the executors receive a copy of the Schema table that holds
only the file's columns. `BulkUpsertPlan` otherwise updates every writable non-key
column of the table, which would overwrite missing columns with `NULL`.

`update()` and `merge()` use the primary key unless `matchKey(...)` names another
unique key. Every key column must be in the file and must not be `NULL`.
`updateColumns(...)` limits what is updated; other columns in the file are then
used only for new rows.

**Primary key columns are never updated.** This matters when `matchKey(...)` names
another key, such as `code`, and the file also has `id`:

| Operation | `id` in the file, matched by `code` |
|---|---|
| `merge()` | Used only for new rows. An existing row keeps its `id`, also when the file has another value; the result lists the column as not updated |
| `update()` | Refused before any row is read, because the column would have no effect; use `ignoreColumns` |
| Either, with `id` in `updateColumns` | Refused |

`BulkUpsertPlan` excludes only the match key and identity columns from its default,
so the import always passes the update columns explicitly. The JDBC batch route must
produce the same SQL semantics; where the dialect's UPSERT cannot leave a column out
of the update, the import is refused, as `EntityWriter` does today.

A type with a version property is refused for `update()` and `merge()`, because the
bulk route neither checks nor increments the version.

## Normalization and conversion

Input is kept as read. Every change of a value is requested explicitly.

| Setting | Effect |
|---|---|
| `rtrim`, `ltrim`, `trim` | Remove U+0020 only. Tabs, line breaks and the ideographic space U+3000 stay |
| `trimCharacters(column, characters)` | Replaces the removed set for that column, for example to add U+3000 |
| `emptyToNull`, `blankToNull` | Empty string, or empty and only-space string, to `NULL` |
| `nullIf(column, values...)` | Listed texts to `NULL` |
| `dateFormat`, `numberFormat` | Pattern for parsing the text |
| `replaceValues(column, map)` | Replaces listed texts |

The order is fixed and does not depend on the order of the calls:

1. Trim
2. Replace values
3. Decide `NULL`
4. Convert to the column type
5. Validate type, length, precision and `NOT NULL`
6. Check duplicate keys

Conversion uses the whole text: `12abc` is not 12, and a number that does not fit the
column scale is an error, not rounded. The shared `Converters` are not strict enough (they
accept `now` as a date and any number as a boolean), so the text is converted first by
the import. Length is checked only
for columns whose length is in characters; the database checks byte lengths.

## Validation result

Validation reads the whole file and collects errors. If there is at least one,
nothing is written and `ImportValidationException` carries the report.

`validate(ImportOperation)` returns the same report without writing:

```java
ImportReport report = jdbc.importFile(Path.of("products.csv"))
        .into(Product.class)
        .validate(ImportOperation.MERGE);
```

The operation is required, because the rules differ:

| Rule | `INSERT` | `UPDATE` | `MERGE` |
|---|---|---|---|
| Match key columns in the file and not `NULL` | Not required; a generated key can be left out | Required | Required |
| `NOT NULL` columns without a default in the file | Required | Not required | Required |
| Duplicate keys in the file | Checked for the primary key when all its columns are in the file | Checked for the match key | Checked for the match key |

It uses the same code as step 1 and step 2 of [Execution](#execution), including the
route and its refusals, so `merge()` does not refuse for a reason that
`validate(MERGE)` could have reported. It needs a connection only to find the dialect.
A successful validation is no guarantee: the database still checks its own
constraints, and the file or the transaction can differ at the time of the import.

Each error has the file, line, column name in the file, target column, error code,
message and value. The line is the physical line where the record starts. The existing
`getLineNumber()` counts records, which differs when a quoted value contains a line
break, so the position must come from the parser instead. The exception message and
`toString()` leave the value out, because it can be personal data; it is available
through an accessor.

At most 100 errors are kept; `maxErrors(n)` changes this. At the limit reading
stops, and the report says so:

- `isComplete()` is false: the rest of the file was not checked.
- `readRows()` is the number of records checked, not the number in the file.

A complete report means that the checks on this page ran for every record. Foreign
keys, unique keys other than the match key, `CHECK` constraints and triggers are
still checked by the database during execution.

### Duplicate keys

Duplicate match keys in the file are errors, with the lines of both records, after
normalization. All keys are kept in memory during validation; this limits the file
size and must be measured.

Java equality can differ from the database collation: keys that differ only in
case or in trailing spaces can be the same key there. Two such records would update
one row twice, and on some routes the last one wins without an error. Stage 1 must
not hide this:

- Staging routes (see [Choosing the staging table](#choosing-the-staging-table)) check
  for duplicates in the staging table with SQL before changing the target. The staging columns must have the collation of the target. This is a
  small addition to the staging executors.
- Routes without staging cannot check this. `ImportResult` says that the collation
  was not checked.

## Execution

1. Resolve mapping, route and options; refuse what cannot work, before reading rows.
2. Read and validate the whole file. No database transaction is open.
3. Read the file again and load it with the same normalization, in the transaction or
   with the phases in [Loading the staging table](#loading-the-staging-table). Memory
   use does not grow with the number of rows, apart from the keys above.
4. If the content differs from the first read (SHA-256), fail before the target is
   changed, or roll back on a route without staging.

When the import joins a transaction, that transaction stays open during step 2.

### Nothing written on errors, and atomicity

These are two separate guarantees:

- **Validation errors**: nothing is written, because validation ends before the first
  write. This holds on every route.
- **SQL failure during loading**: all changes of the target are undone. This needs a
  route on which every change of the target is part of one transaction. Commits while
  loading a staging table do not affect this. The exception is a lost answer to a
  commit or rollback, see [Unknown outcome](#unknown-outcome).

Stage 1 uses only routes that give both. Outside a transaction the client commits
or rolls back. In `inTransaction`, on a borrowed connection and with Spring it joins,
and the owner must roll back after a failure. This is the same contract as other
writes of the client.

| Operation | First choice | Otherwise | Otherwise |
|---|---|---|---|
| `insert()` | Bulk insert that joins a transaction | JDBC batch INSERT | — |
| `merge()` | Bulk upsert that joins a transaction | JDBC batch of the dialect's native UPSERT | Refused |
| `update()` | Bulk upsert with inserts disabled | JDBC batch UPDATE | — |

`supportsCallerTransactionAtomicity()` decides the first choice. It returns false for
the bulk upsert of Oracle, SAP HANA, Sybase ASE, Vertica, Databricks and Phoenix,
and for the bulk insert of ClickHouse and Databricks. As a result, from reading the
code:

- **Oracle and SAP HANA** merge with JDBC batches of `MERGE` and can join a
  transaction. This is slower than staging; how much must be measured. `AUTO` keeps
  this route on Oracle also when the import owns its connection, because creating the
  staging table needs the `CREATE TABLE` privilege, which production accounts often
  lack. `REQUIRED` selects staging for large files.
- **H2** has no bulk provider but has a verified native UPSERT, so it uses JDBC
  batches.
- **Sybase ASE, Vertica, Databricks and Phoenix** have neither for `merge()`: refused
  before the file is read.
- **ClickHouse, Databricks and Phoenix**: a JDBC batch alone does not make an import atomic.
  Every operation is refused there unless the target is shown to support a transaction.
- **MySQL and MariaDB**: the target table must use a transactional engine. The bulk
  insert checks this only when it owns the transaction, so the import needs the same
  check on every route.

**The match key means the same on every route.** `INSERT ... ON DUPLICATE KEY UPDATE`
of MySQL and MariaDB reacts to any unique key: a record `id=2, code=A` would update an
existing row `id=1, code=A` although the match key is `id`. Their staging route joins
on the match key and fails on such a record instead. The JDBC batch route for
`merge()` is therefore refused when the dialect's UPSERT matches any unique key
(`NativeUpsertStrategy.matchesAnyUniqueKey()`) and the table has more than one primary
key, unique constraint or unique index. `EntityWriter` has the same rule. The check uses
the complete Schema table, before it is reduced to the columns of the file; a key whose
columns are not in the file counts too. A unique key that is missing from the Schema
cannot be detected.

### Choosing the staging table

`staging(...)` selects whether the rows go through a staging table. The table above
is the default, `AUTO`.

| Mode | Behavior | Reason to choose it |
|---|---|---|
| `AUTO` (default) | The table above; the result names the route and whether it used staging | No preference |
| `REQUIRED` | Staging or an error; never replaced by another route | Large files; duplicate check with the database collation |
| `NONE` | No staging table is created; a bulk upsert that needs none is still used, otherwise JDBC batches | No permission for temporary tables; small files; DDL not wanted |

The choice changes the route, not the validation, the column rules or the demand
that a failed load is undone.

- `REQUIRED` is refused where the bulk upsert does not use a staging table
  (CockroachDB, DuckDB, Firebird, HSQLDB, SQLite) or does not exist (H2). Executors do
  not report this today, so they need a small method for it.
- `REQUIRED` on Oracle works only when the import owns its connection: creating and
  dropping the staging table commits. A table
  [created beforehand](#a-staging-table-created-beforehand) removes this limit. The target is changed by one `MERGE`, so a
  failure leaves it unchanged. Inside a transaction it is refused. SAP HANA, Sybase
  ASE and Vertica may work the same way, but stay refused until a real database shows
  that a failure leaves the target unchanged.
- `REQUIRED` with `insert()` is refused in stage 1. The bulk upsert without updates
  skips existing keys, while `insert()` must fail on them. It needs its own
  `INSERT ... SELECT`.
- `NONE` with `merge()` needs a native UPSERT of the dialect; otherwise it is refused.
  PostgreSQL before 15 is refused when a column is for new rows only, because the
  generated `ON CONFLICT` would update it. SQL Server is refused with identity values.
  On MySQL and MariaDB it is also refused for a table with several unique keys.

Normally the staging table is created and dropped by the import. Keeping the staged
rows afterwards belongs to stage 3.

#### A staging table created beforehand

`stagingTable("IMPORT_PRODUCTS")` names a table that already exists, usually created by
the database administrator. It implies `REQUIRED`. The import runs no DDL, so on Oracle
it needs no `CREATE TABLE` privilege and can join a transaction.

```sql
CREATE GLOBAL TEMPORARY TABLE IMPORT_PRODUCTS
  ON COMMIT PRESERVE ROWS
  AS SELECT CODE, NAME, PRICE FROM PRODUCTS WHERE 1 = 0;
```

- Supported on Oracle and PostgreSQL. The MySQL executor adds a marker column to its
  staging table, so an ordinary table does not fit; the others are not implemented.
- Before anything is written, the database resolves the names of the staging table and
  the target. The import is refused when they are the same table, when one is a view or
  a remote table, or when the staging table takes part in inheritance or partitioning
  on PostgreSQL, because emptying it could delete rows of the target. This is one
  catalog query on PostgreSQL and two name lookups on Oracle per import.
- The table must have every column that is staged. It must be empty for the session;
  otherwise the import is refused, so rows of another run are never applied.
- A temporary table keeps the rows of sessions apart. An ordinary table is not protected
  against two imports at the same time; that is the responsibility of the caller.
- The rows are removed with `DELETE` in the transaction that changes the target, never
  with `TRUNCATE`, which commits on Oracle.
- With `ON COMMIT DELETE ROWS` a split load loses its rows. The row count check in phase
  3 finds this and the target stays unchanged. Inside a joined transaction, where the
  load is not split, such a table works.
- If a split load fails, the import tries to remove its rows; if it cannot, the failure
  names the table.

### Loading the staging table

Rows are loaded with the direct load of the database when it can be used. Otherwise
JDBC batches are committed after a fixed number of rows, so that the undo or log of
one transaction does not grow with the file. Only the load is split. **The target
is always changed in one transaction, after all rows are staged.**

| Database | Load into staging |
|---|---|
| PostgreSQL and compatible | Direct: `COPY` |
| SQL Server | Direct: `SQLServerBulkCopy` |
| MySQL, MariaDB | Direct: `LOAD DATA LOCAL INFILE`; split JDBC batches when local files are disabled |
| Vertica | Direct: `VerticaCopyStream` |
| Oracle, Db2, Informix, SAP HANA, Sybase ASE | Split JDBC batches |

`stagingCommitRows(n)` sets the number of rows; the default is 10,000, to be
confirmed by [measurement](#measurements). A commit happens after exactly that number of rows. It has no effect on a direct load, which is one
transaction; the result names the load method and the number of commits.

When the import owns its connection, the phases are:

1. Create the staging table.
2. Load it: one direct load, or batches with commits.
3. Check that the staged row count equals the records read, and check duplicate keys.
4. Change the target in one transaction and commit.
5. Drop the staging table.

A failure in steps 1 to 3 leaves the target untouched, and the import can be started
again from the beginning. A failure in step 5 comes after the commit: the import is
reported as committed, with the cleanup failure and the table name.

Limits:

- **In a joined transaction the load is not split**, because a commit would also commit
  the work of the caller. The load is then part of that transaction. Setting
  `stagingCommitRows` there is refused instead of ignored.
- The final change of the target still grows with the number of rows. Splitting it
  would give up undoing a failed import and is not offered.
- The staging rows must survive a commit. The executors for Oracle, Db2 and Vertica
  declare `ON COMMIT PRESERVE ROWS`; for the others this relies on the default
  of the database and must be tested.
- All phases need the same database session. A pooler that can change the session
  after a commit, such as PgBouncer in transaction mode, loses the staging table. The
  import then fails without changing the target.
- On Oracle the table definition outlives the session. If the process ends before
  step 5, the empty table must be dropped by hand; its name is logged when created.

Today the bulk upsert executors run all phases in one call and, except on Oracle, in
one transaction. The phases must be separated in `sqlapp-core`. Existing callers keep
the present behavior unless they set the new option.

The default of `supportsCallerTransactionAtomicity()` is true. Before a database is
listed as supported, a failure after the first batch must be shown to leave no row.

### Unknown outcome

When the connection fails during the commit, the database may have committed. When a
rollback fails, the state is not confirmed either. The import reports this as
`TransactionOutcome.UNKNOWN`, never as "nothing was written".

| Failure | Outcome | Connection | Staging table |
|---|---|---|---|
| Creating, loading or checking the staging table, also a failed commit of a part | `NOT_REQUIRED`: the target was not written | Discarded if the rollback or the cleanup failed, otherwise released | Dropped after a confirmed rollback |
| Changing the target, rollback confirmed | `ROLLED_BACK` | Released | Dropped |
| Changing the target, rollback failed | `UNKNOWN` | Discarded | Not dropped |
| Final commit failed | `UNKNOWN` | Discarded | Not dropped |
| Dropping the staging table after the commit | `COMMITTED`, with the cleanup failure | Discarded | Name reported |
| Any failure in a joined transaction | `PENDING`; the owner must roll back | Stays with its owner | Not dropped; name reported |

- After an unknown outcome no more SQL runs on that connection, because a `DROP` can
  commit. A session table disappears with the session. The Oracle table definition
  remains; its name is in the failure, and it is not dropped through another connection.
- The import never retries. The message for `UNKNOWN` says that the target must be
  checked before the import is repeated: repeating `insert()` can add the rows twice
  when the key is generated by the database. Repeating a `merge()` can overwrite changes
  made in the meantime.
- On Oracle the final `MERGE` runs with the phases above and is committed explicitly. It
  must not rely on the commit caused by dropping the staging table, as that would hide
  a failed commit.

Failures during execution are thrown as `ImportException`, which carries the
`ImportResult` with the phase, the outcome and the name of a remaining staging table.

## Result

`ImportResult` reports facts and does not derive numbers the driver did not give:

- table, operation, route and why a first choice was not used;
- whether a staging table was used, how it was loaded and the number of commits;
- records read, and affected rows as reported by the driver, or unknown;
- match key, columns written, columns in the Schema that were not in the file;
- whether the key collation was checked;
- transaction outcome as `TransactionOutcome`, see [Unknown outcome](#unknown-outcome);
- columns in the file that were used only for new rows.

It does not split `merge()` into inserted and updated rows, since most routes return
one number. For `update()`, records without a matching row are not an error; affected
rows can be lower than records read, and drivers differ in counting unchanged rows.

## Acceptance

Unit tests on H2 and HSQLDB:

- Missing column, `NULL` and empty string for update, insert and merge, including a
  database default.
- TSV values with outer spaces and lines starting with `#` are loaded unchanged.
- Unknown, repeated and ignored headers; short and long records; malformed bytes;
  byte order mark; quoted line breaks with correct line numbers.
- Order of normalization, the default trim character and keys that become equal after
  trimming.
- Error list, the error limit and an incomplete report; no write with any error.
- Match by another unique key with the primary key in the file: existing rows keep
  their primary key on every route; `update()` and an explicit update of it are refused.
- MySQL and MariaDB: a direct merge into a table with two unique keys is refused, also
  when the second key is not in the file; the staging route fails and changes nothing.
- A failing final commit and a failing rollback, with a connection proxy: outcome
  `UNKNOWN`, connection discarded, no SQL afterwards. A failing commit of a staging part
  leaves the target unchanged.
- `validate` for each operation accepts and refuses the same files as the operation.
- Split load: commits at the expected rows; a failure after a commit leaves the target
  unchanged; refused in a joined transaction; fallback when `local_infile` is off.
- Each staging mode selects or refuses the expected route, without a fallback for
  `REQUIRED` and without creating a table for `NONE`.
- Failure after the first batch leaves no row; joining and rolling back
  `inTransaction`; a file changed between the two reads.

Real databases, when authorized: PostgreSQL, Oracle, MySQL and SQL Server first.
Check the selected route, rollback after a partial load, collation duplicates and a
file large enough to show that memory does not grow with the rows.

The user guide gets a section in [sqlapp-jdbc](../data/sqlapp-jdbc.md), with its
Japanese counterpart, when stage 1 is implemented.

## Measurements

Measured on 2026-12-20 in Docker on one development computer, one run each, with a
512 MiB heap. The file has five columns: code, name, number, decimal and time; one
million records are 56 MiB. The time includes validation and the commit. These are
observations, not guarantees. `./gradlew :sqlapp-core-dialect-test:dockerTest
--tests '*.measureImport' -PimportRows=1000000,50000` repeats them.

| One million records, seconds | `insert()` | `merge()`, all new | `merge()`, all existing | Load of the staging table |
|---|---|---|---|---|
| PostgreSQL 17 | 14 | 21 | 21 | Direct |
| SQL Server 2022 | 15 | 18 | 15 | Direct |
| MySQL 8.4, `local_infile` on | 13 | 23 | 252 | Direct |
| MySQL 8.4, `local_infile` off, `rewriteBatchedStatements=true` | 120 | 127 | 363 | Batches |
| MySQL 8.4, `local_infile` off | 608 | 527 | 861 | Batches |
| Oracle 23ai | 59 | 124 | 114 | None (JDBC batches) |

| 50,000 records, seconds | `insert()` | `merge()`, default route | `merge()`, `NONE` |
|---|---|---|---|
| Db2 11.5 | 18 | 6.5 | 23 |
| Informix 14.10 | 8.5 | 8.6 | 15 |
| Oracle 23ai | - | 6.6 (3.2 with `REQUIRED`) | 6.6 |
| PostgreSQL 17 | - | 1.0 | 10 |
| SQL Server 2022 | 1.6 | 1.1 | 567 (6.1 with `sendStringParametersAsUnicode=false`) |

- `stagingCommitRows` of 1,000, 10,000 and 100,000 differed by less than 20 percent on
  Oracle, MySQL, Db2 and Informix, so the default stays 10,000.
- The target is changed in one transaction, and splitting the staging load does not
  make it smaller. With the log size of the test images, Db2 (SQLCODE -964) and Informix
  ("Long transaction aborted") refused 200,000 records. The Db2 target was unchanged.
  On Informix the rollback failed as well, so the outcome was reported as `UNKNOWN`.
- Validation alone, with keys of one short column, needed a heap between 192 and 256
  MiB for one million records and between 384 and 512 MiB for three million, because the
  keys of all records are kept.
- With SQL Server the JDBC batch searched a VARCHAR key with Unicode parameters. The time
  grew much faster than the number of rows: 47 seconds for 20,000.

## Decisions

Agreed on 2026-12-20:

1. One validation error means that nothing is written. Applying only the valid rows is
   deferred.
2. A column that is not in the file is not updated; an insert leaves it to the
   database default.
3. Missing column, `NULL` and empty string are different.
4. Trim removes only U+0020 by default and runs before conversion and the duplicate
   check.
5. Reaching the error limit is reported as an incomplete validation.
6. Routes that cannot undo a failed load are refused before execution.
7. The caller can choose whether a staging table is used.
8. Staging is loaded with a direct load when available, otherwise with a commit after a
   fixed number of rows. The target is changed in one transaction.
9. Primary key columns are never updated, the match key means the same on every route, an
   unknown transaction outcome is reported as such, and validation names its operation.
10. In `AUTO`, JDBC batches replace a bulk route that cannot join a transaction, and the
    result names the route.
11. On Oracle, `AUTO` does not use a staging table; `REQUIRED` does.
12. The default of `stagingCommitRows` is 10,000, subject to measurement.
13. A header that matches nothing is an error.
14. The duplicate check with the database collation is an option that only the import
    enables; existing `BulkUpsertResolver` callers are unchanged.
15. A staging table created beforehand can be named, and then no DDL runs.

## Stage 2 XLSX contract

See [Excel workbooks](../data/sqlapp-jdbc.md#excel-workbooks) for the implemented
API, cell semantics and limits. ExcelImportTest covers selected sheets and headers,
sparse rows, formatting, cached and missing formula results, errors, date epochs,
50,000 unique shared strings, and validation before writes in embedded H2.
Legacy XLS and formula evaluation are outside this stage.

## Additional structured formats

JSONL, YAML and flat typed Parquet are implemented (2026-12-20). The public
entry point and execution phases are shared with CSV/TSV and XLSX. See
[JSONL and YAML records](../data/sqlapp-jdbc.md#jsonl-and-yaml-records) and
[Parquet records](../data/sqlapp-jdbc.md#parquet-records) for field-set, type,
resource-limit and fingerprint contracts. The existing ParquetRowIteratorHandler
is adapted without adding dependencies or changing shared core conversion.
StructuredFileImportTest covers object errors, original positions, exact scalar
lexemes, 50,000 JSONL/YAML records, H2/HSQLDB insert/update/merge, defaults and
pre-write validation, and typed Parquet values including binary/date/timestamp.
External database transports and end-to-end large-file performance remain
unverified for these formats.

### Named record presence

JSONL/YAML resolve each record against the registered Schema, not the first row.
Omitted fields retain existing values on update and use database defaults on
insert; explicit NULL remains a write. Key-only updates are no-ops, key-only
merges can insert defaults, and empty sequences/files need no inferred header.
Required-field and key checks, aliases, mapping and normalization remain shared
with ImportColumns/InputValidator. Duplicate-key tracking spans column shapes.
The shared BulkExecution transaction coordinator executes ordered JDBC batches
through ImportBatch; SQL comes from the existing core factories. Staging settings
are explicitly unsupported for these formats. Column-plan caching is bounded,
and results aggregate the columns actually present across records.
SparseObjectImportTest verifies JSONL/YAML on H2/HSQLDB, including rollback after
an earlier shape was written, joined transactions, optional mappings, defaults,
explicit NULL and post-validation content changes.
