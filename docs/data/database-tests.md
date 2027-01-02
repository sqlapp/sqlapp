# Test data and expected data for database tests

[Data processing](README.md) · [Published artifacts](../artifacts.md)

`sqlapp-dbtest` loads rows from a file before a database test and compares the tables with
another file after it. The application under test can use any persistence library.

## Quick start

JUnit 6 is required for the annotations. Add the module, the dialect of the database and the
JDBC driver to the tests:

```groovy
dependencies {
    testImplementation 'dev.sqlapp:sqlapp-dbtest:<sqlapp-version>'
    testRuntimeOnly 'dev.sqlapp:sqlapp-core-postgres:<sqlapp-version>'
    testRuntimeOnly 'org.postgresql:postgresql:<jdbc-driver-version>'
}
```

Put the files next to the test class in `src/test/resources`:

```yaml
# users.yml
users:
  - { id: 1, name: Satoh }
  - { id: 2, name: Suzuki, note: null }
orders: []
```

```java
class UserServiceTest {
    final DataSource dataSource = TestDatabase.dataSource();
    final UserService service = new UserService(dataSource);

    @Test
    @DataSet("users.yml")
    @ExpectedDataSet("users-expected.yml")
    void renamesUser() {
        service.rename(1, "Sato");
    }
}
```

The tables must exist. The `DataSource` comes from a field of the test class. When there are
several, name the field with `dataSource`.

- An annotation on a method replaces the same annotation on the class.
- Rows are loaded after every `@BeforeEach` method and compared before `@AfterEach`. When
  the test method fails, the comparison is skipped.
- In a Spring test, add `sqlapp-dbtest-spring`; see [Spring](#spring).

## Files

A file is YAML, JSON, [CSV or Excel](#csv-and-excel). It is looked up next to the test class first and then from the root of
the classpath. Several files, as in `@DataSet({"master.yml", "case1.yml"})`, are merged before
anything runs.

| In the file | Loading | Comparing |
|---|---|---|
| A key is absent | The database default applies | The column is not compared |
| `note: null` | `NULL` is inserted | The value must be `NULL` |
| A table is absent | The table is not touched | The table is not checked |
| `orders: []` | The table is emptied | The table must have no rows |

- Unknown or ambiguous table and column names are errors. Qualify a table with its schema when
  necessary, as in `sales.orders`.
- Binary values are written in Base64. A UUID is also accepted.
- A JSON column accepts nested YAML or JSON.
- A value can be an expression such as `${1 + 2}`. Expressions can run code, so treat the files
  like test source code.

### CSV and Excel

- A `.csv` file holds one table and has its name: `users.csv`, `before/users.csv` or
  `sales.orders.csv`. It is read as UTF-8.
- An `.xlsx` file holds one table per sheet, and the sheet has the name of the table. Excel
  allows 31 characters for it.

The first line names the columns. Leave out a column to get the default or to skip it in the
comparison; single cells cannot be left out. An empty cell is `NULL`. An empty text is `""` in CSV
and `${''}` in Excel:

```text
id,name,note
1,Satoh,
2,Suzuki,""
```

Expressions work as in YAML. JSON and array columns take JSON text.

## Loading

`CLEAN_INSERT` is the default: it deletes all rows of the tables in the file and inserts the
new ones, in the order of the foreign keys. `strategy = LoadStrategy.INSERT` only inserts.
When loading fails, no change remains.

Tables that are not in the file are never deleted from. When such a table still refers to a
deleted row, the message names it. Add it to the file, for example as `orders: []`.

After keys are loaded into an identity column, its counter is raised so that the next insert
does not collide. Counters are never moved back, so do not expect that the next key is 1.

## Comparing

The number of rows must be equal. Rows are matched by primary key when every expected row has
it, and in any order otherwise. All differences are reported together:

```text
PUBLIC.USERS: 1 row differs, 1 row is missing
  ID=1  NAME: expected "Sato" but was "Satoh"
  ID=3  missing (users-expected.yml: users[1])
```

Values are compared by column type. `100` equals `100.0`, times with a zone are equal when they
are the same instant, and the key order in JSON does not matter. An expected value that the
column cannot hold, such as `1.5` for an integer, is an error in the file.

### Values that are not known exactly

Use an expression instead of leaving the column out:

```yaml
users:
  - id: 1
    public_id: ${notNull()}
    code: ${matches('U-[0-9]+')}
    score: ${near(0.3, 0.001)}
    created_at: ${near(now, '5s')}
    visits: ${value > 0 && value < 10}
```

| Expression | Accepts |
|---|---|
| `${notNull()}` | Any value except `NULL` |
| `${matches('regex')}` | A value whose whole text matches the regular expression |
| `${near(value, tolerance)}` | A number, date or time within the tolerance. For a date or time it is a duration: `'500ms'`, `'5s'`, `'2m'`, `'1h'`, `'1d'` or `'PT1M30S'` |
| An expression that uses `value` | A value for which it is true |

- In a condition, `value` is a `BigDecimal` for an integer or decimal column, a `LocalDateTime` for
  a time without a zone and an `OffsetDateTime` for one with a zone. `NULL` does not match unless the
  condition asks for it, as in `${value == null}`.
- When the primary key is such an expression, the rows of the table are matched in any order.
- These expressions stand for a whole column value, not for a part of a JSON value or an array. They
  are errors when loading.

### Current time

`now` and `today` are the time and the date at which the files of one call are read:
`${now.minusDays(1)}`, `${today}`. A column without a zone gets the local time. To fix them, give
the code under test and the files the same clock. The annotations take it from a field of type
`Clock` in the test class, also an `@Autowired` one:

```java
class UserServiceTest {
    final Clock clock = Clock.fixed(Instant.parse("2026-01-02T03:04:05Z"), ZoneOffset.UTC);
    final UserService service = new UserService(dataSource, clock);
}
```

The Java API uses `DbTest.of(dataSource).withClock(clock)`.

## Spring

Use `sqlapp-dbtest-spring` instead of `sqlapp-dbtest`. Being on the test classpath is enough:

```groovy
testImplementation 'dev.sqlapp:sqlapp-dbtest-spring:<sqlapp-version>'
```

```java
@SpringBootTest
@Transactional
class UserServiceTest {
    @Autowired UserService service;

    @Test
    @DataSet("users.yml")
    @ExpectedDataSet("users-expected.yml")
    void renamesUser() {
        service.rename(1, "Sato");
    }
}
```

- The `DataSource` bean of the test context is used; no field is necessary. With several beans
  the primary one is used. `dataSource` names another bean, or a field when no bean has that
  name.
- In a transaction that manages this `DataSource`, as with `@Transactional` on the test, rows
  are loaded and compared in that transaction and disappear with its rollback. The Java API
  with `DbTest.of(dataSource)` does the same.
- Otherwise the loaded rows are committed. This is right for a test that calls a running
  server, which uses connections of its own. It also applies when the transaction manages only
  another `DataSource`.
- In a transaction of the test, pending JPA changes are written before loading and comparing, so
  the test needs no `flush()`. After loading, the persistence context is cleared: entities that
  the test already holds are detached and have to be read again. The second-level cache is not
  changed.
- Code under test that leaves the transaction of the test, for example with `REQUIRES_NEW` or in
  another thread, does not see the loaded rows and can wait for their locks. Test it without
  `@Transactional`.

JPA needs a `JpaTransactionManager` that exposes its JDBC connection. Spring Boot with Hibernate
does this; otherwise loading and comparing fail with a message instead of committing. JTA
transactions are not supported.

## Java API

```java
DbTest db = DbTest.of(dataSource).relativeTo(UserServiceTest.class);
db.load("users.yml");
service.rename(1, "Sato");
db.assertMatches("users-expected.yml");
```

`DbTest.of(dataSource)` uses its own connection and commits the loaded rows, except in a
[Spring](#spring) transaction.
`DbTest.of(connection)` works in the current transaction of that connection and neither
commits nor closes it, so the test can roll everything back. Turn auto-commit off first;
otherwise every statement is committed at once.

On H2 and Oracle, raising an identity counter commits. In a borrowed transaction it is
therefore skipped, and a warning is logged when the counter is behind. In a
[Spring](#spring) transaction a second connection raises it before loading, so the rollback stays
complete; the warning appears only when that is not possible, as with a pool of one connection. Leave the key out of the
file if the test inserts more rows. `SyncCounters.ALWAYS` raises the counter anyway and gives
up the rollback. `SyncCounters.OFF` never raises it.

### Write a file from the database

```java
db.write(Path.of("src/test/resources/users.yml"), "users", "orders");
```

This writes all rows of the tables in the order of their primary key, as a start for a data set. The
extension selects the format, and an existing file is replaced. Columns that the database computes
are left out. In JSON values, `2.50` is written as `2.5`. Do not commit personal data from a shared
database.

### Metadata

Table metadata is read once per `DataSource`. Call `db.clearMetadata()` after a test changes
tables.

## Allowed hosts

`CLEAN_INSERT` deletes whole tables. Loading therefore works without a setting only for
embedded databases and for `localhost` and other loopback addresses. For any other host it
fails before it changes a row. Allow a host by its exact name, in the first of these that is
present:

1. the system property `sqlapp.dbtest.allowedHosts`;
2. the environment variable `SQLAPP_DBTEST_ALLOWED_HOSTS`;
3. the same key in `sqlapp-dbtest.properties` at the root of the test classpath.

```properties
sqlapp.dbtest.allowedHosts=ci-db,test-db.example.com
```

A tunnel from `localhost` to a remote database cannot be recognized.

## Limits

- An identity column declared `GENERATED ALWAYS` can refuse given keys, as in Oracle. Leave the
  key out of the file, or declare the column `GENERATED BY DEFAULT`.
- Tables whose foreign keys form a cycle have no safe order. Loading can fail then, and the
  message names the tables.
- Loading and comparing are tested on H2, PostgreSQL, MySQL, Oracle and SQL Server. They are
  not tested on other databases. The Spring integration is tested on H2 with Spring 7.1 and
  Hibernate 7.4.
- Writing a file always takes all rows of a table; there is no filter.
- Of the Excel formats only `.xlsx` is supported.
