# sqlapp-dbtest: test data and expected data

[Development index](README.md) · [Design principles](design-principles.md)

Status: approved (2027-01-02); stages 1 to 3 are implemented, see the
[user guide](../data/database-tests.md).

## Goal

Load rows before a database test and compare the tables after it, with one file each:

```java
@DataSet("users.yml")
@ExpectedDataSet("users-expected.yml")
@Test
void renamesUser() {
    service.rename(1, "Sato");
}
```

The main use is integration tests of ordinary Java and Spring applications, as Database
Rider does, without DbUnit. The application may use JPA, MyBatis, Spring JDBC or anything
else. Migration verification is not a requirement of this design; see
[Later work](#later-work).

## Decisions

| Item | Decision | Reason |
|---|---|---|
| Modules | `sqlapp-dbtest` (engine, Java API, JUnit extension) and `sqlapp-dbtest-spring` | `sqlapp-test` is too close to the existing `sqlapp-core-test`, which holds internal test base classes |
| Dependencies of `sqlapp-dbtest` | `sqlapp-core` only; the JUnit API is `compileOnly` | No persistence layer, ELK or connection pool settings reach the tests of an application |
| Dependencies of `sqlapp-dbtest-spring` | `sqlapp-dbtest`, `spring-jdbc`, `spring-test`; JPA optional | See [Spring](#spring) |
| JUnit version | JUnit 6 only | JUnit 5 is not supported or tested (maintainer decision, 2027-01) |
| Wrong database | Loading into a host that is not allowed is an error | See [Protection against a wrong database](#protection-against-a-wrong-database) (maintainer decision, 2027-01) |
| File shape | Top-level key is the table, value is a list of rows | Familiar from Database Rider and short |
| Dynamic values | `${...}` with MVEL, through the existing `ExpressionConverter` | One expression language across sqlapp. No `regex:` or `[DAY,NOW]` notation |

`sqlapp-dbtest` does not use `ImportDataCommand`. That command sets auto-commit to false and
commits by itself, so it cannot join a transaction that the test rolls back, and by default
it reads every schema. `TableFileReader` ignores a file whose name matches no table, which
would hide a misspelled name in a test.

## Data set files

```yaml
users:
  - { id: 1, name: Sato, note: null }
  - { id: 2, name: Suzuki }
orders: []
```

Files are YAML, JSON, [CSV or Excel](#csv-and-excel). A file name is resolved from the classpath, first relative to
the test class and then from the root.

- A table or column name is resolved against the database, qualified with the schema when
  necessary. An unknown or ambiguous name is an error that lists the candidates.
- A table key repeated in one file, or a column key repeated in one row, is an error. Jackson
  accepts repeated keys by default, so the reader enables
  `StreamReadFeature.STRICT_DUPLICATE_DETECTION`.
- Several files can be given, as in `@DataSet({"master.yml", "case1.yml"})`. They are merged
  before anything runs: the rows of a table named in more than one file are joined in file
  order, and `CLEAN_INSERT` deletes once, before the first insert.
- Expressions can run code. Data set files are trusted like test source code.

### Absent key and explicit null

The loader keeps the presence of each key. The two cases are never merged:

| | Loading | Comparing |
|---|---|---|
| Key absent | The column is left out of the INSERT, so the database default applies | The column is not compared |
| `note: null` | `NULL` is inserted; the default does not apply | The actual value must be `NULL` |
| Table absent | The table is not touched | The table is not checked |
| `orders: []` | The table is emptied by `CLEAN_INSERT` | The table must have no rows |

`Row.isUnset(Column)` exists and can hold the presence in the Schema model. The existing
bulk insert executors write every selected column of the table it receives, also
unset ones, as explicit values. So the loader splits the rows into consecutive groups with
the same set of keys and passes a copy of the table that holds only those columns. Row order
is kept. `sqlapp-jdbc` file import already uses such a reduced table copy. An empty row
(`- {}`) is an error when loading. When comparing it stands for one row with any values.

### Notation of values

- Binary: UUID text or Base64, which includes `!!binary` of YAML. Other text is an error,
  because the general converter would store its UTF-8 bytes without a warning.
- A nested map or list is allowed in a JSON or character column and is stored as JSON.
- An array column takes a list.
- A column that the database computes cannot be loaded; it can be compared.

A database without its dialect module on the classpath is an error. The general dialect would
work in part and report wrong differences.

## Loading

| Strategy | Meaning |
|---|---|
| `CLEAN_INSERT` (default) | Delete all rows of the tables in the file, children first, then insert, parents first |
| `INSERT` | Insert only |

- Only tables named in the file are deleted from.
- Deletion uses `DELETE`, never `TRUNCATE`, because `TRUNCATE` commits implicitly in some
  databases.
- The order comes from `Table.TableOrder`. Its sorter appends the tables of a foreign key
  cycle without an error, so the loader must detect a cycle itself and name its tables when
  a constraint then fails.
- Rows of a self-referencing table are inserted in file order.
- When a table outside the file still refers to a deleted row, the test fails. The message
  names the referencing tables and suggests adding them to the file, for example as
  `orders: []`. The loader does not delete from them by itself. The lookup of referencing
  tables runs only after a failure, so it does not slow down normal tests.
- An identity column present in the file is inserted with its value, see
  [Explicit identity values](#explicit-identity-values).
- A value that the database refuses or a duplicate key fails the test on every database.

### Explicit identity values

Rows are inserted through `BulkInsertResolver` with the method `AUTO` and
`insertOptions(keepIdentity)` of the resolved executor. `keepIdentity` is true only for a
group of rows that names the identity column. The resolver selects the executor of the
dialect, which already handles explicit identity values where the database needs it.
`JdbcBatchBulkInsertExecutor` by itself does not, so the method `JDBC_BATCH` must not be
forced.

State read from the code on 2027-01-02; the Docker tests have to confirm it:

| Database | `GENERATED BY DEFAULT`, serial or `AUTO_INCREMENT` | `GENERATED ALWAYS` |
|---|---|---|
| PostgreSQL | `COPY` | `COPY`, which writes the given values without `OVERRIDING SYSTEM VALUE` |
| SQL Server | Bulk copy that keeps identity values, without `SET IDENTITY_INSERT` | The same; there is only one kind |
| H2 | JDBC batch | JDBC batch with `OVERRIDING SYSTEM VALUE` |
| MySQL | `LOAD DATA LOCAL`, or a JDBC batch where the server or driver refuses it | Not applicable |
| Oracle | JDBC batch | Not possible |
| Others | The executor of the dialect | To be checked per dialect; refused where the database accepts no value |

Where the database accepts no explicit value, loading fails and leaves no change. The message
names the column and the two remedies: leave the key out of the file, or declare the column
`GENERATED BY DEFAULT`. The refusal comes from the database, not from a check in advance,
because the metadata of some dialects, such as Oracle, does not contain the kind of identity.

### Transactions

The engine gets connections through a small interface of its own. Each connection states
whether the engine owns its transaction:

- Owned: the engine commits after loading, and rolls back when loading fails.
- Borrowed: the engine never commits, closes or changes settings, and never runs a statement
  that commits implicitly unless the test asks for it. It sets a savepoint of its own, so that
  a failed load can be undone without the earlier changes of the test. With auto-commit on
  there is no such protection.

### Identity counters

After explicit keys are loaded, the next automatic key can collide with them.
`GeneratedKeyCounters` in `sqlapp-core` raises the counter after loading. On some databases
that statement is DDL and would commit a borrowed transaction, which breaks the rollback of
a `@Transactional` test.

State of the existing providers, read from the code on 2027-01-02. The transaction behavior
in the last column is not tested yet:

| Database | How the identity counter is raised | In a borrowed transaction |
|---|---|---|
| MySQL, MariaDB, OceanBase (MySQL), HSQLDB, SQLite, Access | The database follows inserted keys; no statement | Safe |
| PostgreSQL | `setval` | Does not commit. A rollback does not undo it, which only leaves a gap |
| openGauss | `setval`; `ALTER TABLE` for `AUTO_INCREMENT` columns | To be verified |
| DuckDB 2.0 and later | `setval` | To be verified |
| SQL Server | `DBCC CHECKIDENT` | Expected to be safe |
| H2 | `ALTER TABLE ... RESTART WITH` | Expected to commit implicitly |
| Oracle | `ALTER TABLE ... MODIFY` | Commits implicitly |
| Db2 | `ALTER TABLE ... RESTART WITH`, only on explicit request | Transactional, but not run by default |
| Others | No provider | Not synchronized |

`Dialect.isDdlRollbackable()` exists and is false for H2 and Oracle. It is the basis of the
decision, but a provider must also be able to state that its statement is not DDL.

| `syncCounters` | Owned transaction | Borrowed transaction |
|---|---|---|
| `AUTO` (default) | Raise | Raise when this does not commit; otherwise skip and report |
| `ALWAYS` | Raise, also where the provider needs an explicit request (Db2) | Raise, even if it commits. The documentation states that the rollback is then lost |
| `OFF` | Do nothing | Do nothing |

In a joined Spring transaction the engine first tries to raise the counter on a separate
connection, before it changes a row, because `@Transactional` tests on H2 with generated keys are
common and their first insert would collide. The raise is not rolled back, as with `setval` in
PostgreSQL. Without a second connection, or when the test already holds a lock on the table, the
table above applies. A failed attempt to get a second connection is not repeated for that
`DataSource`.

`AUTO` skips instead of failing, because many tests never insert another row into the table.
A skip is reported only when the counter is really behind: as a warning that names the
table, the column and the remedies (leave the key out of the file, run the test without a
surrounding transaction, or `ALWAYS`), and in the result of the Java API as the action
`BEHIND`.

`GeneratedKeyCounters.inspect` does the check of `synchronize` without the restart, and
`GeneratedKeyCounterProvider.restartCommitsImplicitly` tells whether the restart commits.

Counters are only raised, never moved back. A test must not expect that the next key is 1.

## Comparing

- Only the tables and columns in the file are read and compared. A separate
  `ignoreColumns` is therefore not necessary in stage 1.
- The number of rows must be equal.
- When every expected row of a table has all primary key columns, rows are matched by key.
  Otherwise the order does not matter and each expected row must match a different actual
  row. Rows can name different columns, so this is a maximum matching, not a sort.
- Two expected rows with the same primary key are an error in the data set.
- Without a key, each unmatched expected row is shown next to the remaining actual row with
  the fewest different columns. This pairing is only for the message.
- All differences of all tables are reported together, limited to a readable number:

```text
users: 1 row differs, 1 row is missing
  id=1  name: expected "Sato" but was "Satoh"
  id=3  missing
```

### Equality of values

The comparison uses the column type. The general converters truncate a fraction when they
convert to an integer, which is right for loading but would report a false match here.

| Type | Rule |
|---|---|
| Integer and decimal | Numeric value; scale is ignored, so `100` equals `100.0`. `1.5` never equals `1` |
| `REAL`, `DOUBLE` | The expected value is converted to the column type, then compared exactly |
| Boolean, including `BIT` with one bit | Same truth value. In a numeric column, `true` and `false` stand for `1` and `0` |
| UUID | Same UUID, in any letter case and whether the driver returns `UUID`, text or bytes. UUID text is also accepted for a 16-byte binary column, in the standard byte order |
| Character | Exact. Trailing spaces are ignored only for fixed-length types |
| `NULL` and empty string | Different, except in Oracle, which stores an empty string as `NULL` |
| Date and time without a zone | Same local value. The expected value is rounded to the precision of the column |
| Date and time with a zone | Same instant. An expected value without an offset uses the configured default time zone, see [time zone values](time-zone-values.md) |
| JSON | Same structure; the order of object keys does not matter. Numbers are compared by value, so `1` equals `1.0` |
| Array | Same elements in the same order |
| Binary | Same bytes |

An expected value that cannot be converted to the column type without loss is an error in
the data set, not a difference. The rounding of `DATETIME` in SQL Server to 1/300 second is
not modeled; leave such a column out or load a value that it holds exactly.

### Matchers

An expected value can be a condition, written as an expression:

- The functions `notNull()`, `matches(regex)` and `near(value, tolerance)` of `Matchers` are
  imported into the expressions. A tolerance for a date or time is a duration.
- An expression that reads the variable `value` is a condition. It is recognized by the variables
  that MVEL reports for the compiled expression, so it needs no function around it. It sees the
  comparable form of the actual value, with plain types. A condition that fails on `NULL` does not
  match; a failure for another value is an error in the data set.
- A name that is neither `now`, `today` nor `value` is an error. The evaluator alone would return
  `null` for it.
- Rows are matched by key only when all key values are exact.
- A matcher stands for a whole column value. In a file that is loaded it is an error.

### Clock

`now` and `today` come from one `java.time.Clock`, which is read once per call: by default the
system clock, otherwise the one of `DbTest.withClock` or of the only `Clock` field of the test
class. Several fields are an error only when an expression needs the time. A column without a zone
takes the local value of `now`, as `LocalDateTime.now(clock)` in the application does.

## CSV and Excel

- A CSV file is one table with the name of the file, an Excel sheet one with the name of the
  sheet. A file or sheet without rows is a table without rows, so an unnamed extra sheet is
  reported as an unknown table instead of being ignored.
- An empty cell is `NULL`, because both formats lose the difference between absent and empty.
  Quoted `""` in CSV is an empty text, as in PostgreSQL.
- A CSV record with more or fewer values than the first line is an error.
- `WorkbookSheets` in `sqlapp-core` reads and writes all sheets, without Apache POI types. The row
  iterators still read the first sheet only.

## Writing a data set

`DbTest.write(file, tables)` writes what the same class reads back to equal rows:

- Computed columns are left out. A text that looks like an expression is written as one that
  returns it.
- A number that a cell would round is written as text. Names and values that the format cannot
  hold are errors, and an existing file is replaced only after all rows were converted.
- It only reads the database, so the allowed hosts are not checked.
- There is no annotation and no filter for rows.

## Java API

```java
DbTest db = DbTest.of(dataSource);
db.load("users.yml");
service.rename(1, "Sato");
db.assertMatches("users-expected.yml");
```

The annotations call this API and add no behavior of their own. `load` returns the affected
tables, row counts and counter results.

### Metadata cache

Reading the metadata of a whole schema for each test method is too slow. The engine reads
only the tables named in the file, in one set-based request, and keeps them per
`DataSource`. A test that changes tables calls `db.clearMetadata()`.

- The cache refers to the `DataSource` weakly and by identity, and its entries do not refer
  back to it. A `DataSource` created for one test class can then be collected.
- The key of a table is its resolved catalog, schema and name as the database reports them,
  so `users` and `public.users` share one entry. An unqualified name is resolved with the
  current catalog and schema of the connection, which are part of that lookup.

## JUnit

`@DataSet` and `@ExpectedDataSet` register the extension. They can be placed on a class or a
method; the method wins. This applies to each annotation separately: a method with only
`@ExpectedDataSet` still uses the `@DataSet` of its class.

- Loading runs in `beforeTestExecution`, after every `@BeforeEach` method. A
  `@BeforeEach` method therefore does not see the rows; it can use the Java API.
- Comparing runs in `afterTestExecution`. This is before `@AfterEach` and before Spring rolls
  the transaction back.
- When the test method itself failed, the comparison is skipped so that it does not hide the
  first failure.
- Without Spring, the `DataSource` comes from a field of the test class. More than one
  candidate is an error unless the annotation names one.

## Spring

`sqlapp-dbtest-spring` supplies the `DataSource` of the test context and the connection. It
is found with `ServiceLoader` when it is on the test classpath, like the dialect providers
of `sqlapp-core`. There is no separate annotation, and `DbTest.of(dataSource)` uses it too.
A test class without a Spring context behaves as if the module were absent. With several
`DataSource` beans the primary one is used, unless the annotation names a bean. A name that is
no bean is looked up as a field. Several beans without a primary one are an error.

The engine defines two extension points in `dev.sqlapp.dbtest.spi`: `DataSourceLookup` for the
annotations and `TransactionParticipant` for the connection. Neither refers to Spring.

- In a transaction that manages this `DataSource`, the engine borrows its connection through
  `DataSourceUtils`. Rows are visible to the test and disappear with its rollback.
- Otherwise, for example in a test that calls a running server, the engine uses its own
  connection and commits. This includes an active transaction that manages only another
  `DataSource`.
- A `DataSource` wrapped in a `DelegatingDataSource`, such as
  `TransactionAwareDataSourceProxy`, is the same one as its target.
- JTA transactions are not supported.
- The existing `SpringConnectionProvider` of `sqlapp-jdbc-spring` is not used: its
  `acquireForWrite()` refuses to write without an active transaction, and it would add
  `sqlapp-jdbc` to the dependencies.

### JPA

The engine works below the persistence context, so the module keeps both in step in a
borrowed transaction:

| | Before | After |
|---|---|---|
| Loading | `flush()`, so that pending changes are neither lost nor written over the loaded rows | `clear()`, so that later reads see the loaded rows |
| Comparing | `flush()` | Nothing |

- `clear()` detaches entities that the test already holds. The guide states this; normally
  loading comes first.
- This concerns every `EntityManager` bound to the current transaction whose factory uses
  this `DataSource`. A factory that does not report its `DataSource` is included.
- A transaction marked as rollback-only is treated in the same way, since its changes can
  still be compared. When `flush()` fails, the test fails with that exception as the cause.
- The second-level cache is not changed. A test that enables it has to evict it.
- With an owned connection no persistence context is touched.
- A JPA transaction that uses this `DataSource` without exposing its JDBC connection is an
  error. An owned connection would commit rows although the test rolls back.

## Use with sqlapp-jdbc

An application that uses `sqlapp-jdbc` entities is tested like any other. The modules do not
depend on each other, and `sqlapp-dbtest` does not know entity mappings.

- **Null values differ.** An entity insert writes every mapped property, so a null property
  becomes an explicit `NULL`. In a data set an absent key leaves the column to the database
  default. Write `note: null` to load what the entity insert would write.
- **Version and audit columns are not filled in.** A `NOT NULL` column without a database
  default, such as one mapped with `@DbVersion`, must be in the file when loading. When
  comparing, leave out the key to ignore the column.
- **Time and actor.** The [clock](#clock) is a `java.time.Clock`, so a test can give
  the same object to `SqlappJdbcClient.Builder.auditClock`. The actor is fixed with
  `auditActorProvider`.
- **Transactions.** With Spring both use the connection of the current transaction. Entity
  writes have run when the call returns, so no flush is needed before comparing.

Entities are not accepted as a data set or as expected data. `insert(entity)` already loads
them, and comparing through the mapping under test can hide a mapping error that affects
writing and reading in the same way. If expected data in Java is requested, the API takes
table names and row maps instead.

## Protection against a wrong database

`CLEAN_INSERT` deletes whole tables, so a test that is connected to a shared database by
mistake loses data. The protection is mandatory:

- Embedded databases and loopback addresses work without any setting.
- For any other host the first load fails before it changes a row. The message shows the
  host and the one setting that allows it: a list of host names in
  `sqlapp.dbtest.allowedHosts`. A CI job whose database has another host name needs it.
- The host comes from the JDBC URL that the connection reports. For a URL with several hosts,
  every host must be allowed or be a loopback address.
- Where the URL has an alias instead of a host, for example an Oracle TNS name, the alias is
  the name to allow. When neither can be determined, as with an Oracle LDAP URL, loading fails
  in the same way.
- A loopback address that is forwarded to a remote database, for example through an SSH
  tunnel, cannot be recognized.
- The check covers every strategy and both the annotations and the Java API. Comparing only
  reads and is not checked.
- The setting belongs to the project, not to each test. There is no setting that turns the
  check off for all hosts.

The list is separated by commas. Names are compared exactly, ignoring case; a wildcard is an
error. The first source that is present is used:

1. the system property `sqlapp.dbtest.allowedHosts`;
2. the environment variable `SQLAPP_DBTEST_ALLOWED_HOSTS`;
3. the key `sqlapp.dbtest.allowedHosts` in `sqlapp-dbtest.properties` at the root of the test
   classpath, which also works when a test is started from an IDE.

## Stages

| Stage | Scope |
|---|---|
| 1 | YAML and JSON, `CLEAN_INSERT` and `INSERT`, comparison, identity counters, metadata cache, Java API, JUnit |
| 2 | Spring: shared transaction, `DataSource` lookup, JPA `flush()` and `clear()` |
| 3 | Matchers (not null, pattern, tolerance, MVEL condition), fixed clock, CSV and Excel, writing a data set from the database |

Stage 2 follows directly after stage 1, because Spring applications are the main use.

### Later work

Not part of stages 1 to 3. The first two are the next candidates, in this order:

- **Creating tables** from Schema XML or SQL files, once before the first test and never per
  test, because DDL is slow and commits implicitly in several databases. `sqlapp-core` can
  read Schema XML and generate the DDL. A compiled `sqlapp-jdbc` declaration can be passed as
  a Schema, without a new dependency. An application that uses Flyway or Liquibase keeps
  creating its tables with them.
- **Testcontainers** in a module of its own, `sqlapp-dbtest-testcontainers`: it supplies the
  `DataSource` and allows the host of a container that it started itself. Without it, a
  container already works like any other `DataSource`.

The rest only after a concrete request:

- more strategies (update, upsert, delete);
- turning constraints off for foreign key cycles;
- standalone sequences used by column defaults;
- a Schema supplied by the caller instead of reading metadata, for example the one given to
  `SqlappJdbcClient.Builder.schema`;
- expected data as row maps in Java;
- generated rows with `sqlapp-testdata`. It depends on `sqlapp-command`, so this needs a
  module of its own;
- moving `MigrationTransformationTestRunner` to this comparison. It exists in
  `sqlapp-command` and compares values as text, so `100.0` and `100` differ there.

## Acceptance

- H2 in ordinary tests; PostgreSQL, MySQL, Oracle and SQL Server in the Docker tests of
  `sqlapp-core-dialect-test`.
- Absent key and explicit null: a column with a default, for loading and comparing, with
  both kinds of row in one table.
- Borrowed transaction: after a rollback the tables are as before, on every database above
  and with a counter that is behind. On H2 and Oracle `AUTO` skips and reports it.
- Owned transaction: an insert with an automatic key succeeds after loading explicit keys.
- `1.5` in an integer column, `100` and `100.0`, `NULL` and empty string, equal instants with
  different offsets.
- Explicit identity values for each row of the identity table, in one file with a table that
  has no identity column; a refused `GENERATED ALWAYS` column leaves no change.
- A duplicate key and a value that is too long fail on every database, also with the
  `LOAD DATA LOCAL` route of MySQL.
- UUID keys as a native type, text and 16 bytes; boolean columns as `BOOLEAN`, `BIT` and a
  number.
- Two files that share a table, and a repeated key in one file.
- Duplicate rows without a primary key, and rows that name different columns.
- An unlisted child table, a foreign key cycle, and misspelled table and column names give
  the described messages.
- A host that is not allowed, or cannot be determined, is refused before any row changes; an
  allowed host and a loopback address work. A URL with one allowed and one other host is
  refused.
- A second test method with the same tables reads no metadata. A `DataSource` that is no longer
  used can be collected.
- Spring with and without `@Transactional`, with two data sources, and with pending JPA
  changes before loading and before comparing. An entity read before loading is read again
  with the loaded values.
- Spring with `sqlapp-jdbc` entities as a test dependency: loading, an entity write and
  comparing share one transaction, and a rollback removes all of it.
- Every matcher on `NULL` and on each kind of column, and a fixed clock whose zone differs from
  the one of the computer.
- A table with every kind of column is equal after writing and loading it in each format, also
  with texts that YAML, CSV or an expression could change.
- The runtime classpath of `sqlapp-dbtest` has no `sqlapp-jdbc`, `sqlapp-command` or JUnit.

The new modules also need entries in `settings.gradle`, `sqlapp-bom` and
[Artifacts](../artifacts.md), a user guide and its translation.
