# Time zone values

[Development index](README.md)

Updated: 2026-12-27.

## Current behavior

`TIME WITH TIME ZONE` and `TIMESTAMP WITH TIME ZONE` values are held as
`java.time.OffsetTime` and `java.time.OffsetDateTime`, matching the default
classes of `DataType.TIME_WITH_TIMEZONE` and `DataType.TIMESTAMP_WITH_TIMEZONE`.

- `JavaTimeJdbcTypeHandler` reads with `ResultSet#getObject(int, Class)` and
  binds the `java.time` value with the JDBC type number. Offsets and fractional
  seconds survive the JDBC round trip.
- There is no per-row fallback. A dialect whose driver cannot read the class
  through `getObject(int, Class)` replaces the handler on its data type
  (DuckDB already uses its own handlers).
- Text output keeps non-zero fractional digits and the offset, for example
  `2026-11-20 12:34:56.1234 +05:30` and `12:34:56.1234 +05:30`. UTC is written
  as `+00:00`. Text output is also used for SQL literals; HSQLDB and DuckDB do not accept the space before the
  offset, so their types leave it out (`setCompactOffset()`).
- A value with an offset in a column without a zone, such as `OffsetDateTime` in a
  MySQL `DATETIME`, becomes local in the JVM default time zone, both as a bind value
  and as a literal. Spanner `TIMESTAMP` is an instant, so its literal is in UTC.
- A value without zone information, such as `java.sql.Timestamp`,
  `LocalDateTime` or text without an offset, receives the JVM default time
  zone. UTC is not fixed so that the zone can be changed through the JVM
  setting.

Previously the shared handler converted these values to `java.sql.Timestamp`
and `java.sql.Time`, losing the offset (and sub-millisecond digits of `TIME`).
This affected every dialect that used the shared types: Firebird 4.0+,
PostgreSQL, Oracle, SQL Server, H2 and HSQLDB.

## Memo: ZonedDateTime

`OffsetDateTime` keeps the instant and its offset, but not a region. Firebird
4.0+ and Oracle can store a region (`Asia/Tokyo`), which is reduced to an offset
such as `+09:00` when read. This was chosen because JDBC 4.2 standardizes only
`OffsetTime` and `OffsetDateTime` for these types, and driver support for
`ZonedDateTime` varies.

Revisit `ZonedDateTime` when a later JDBC specification or the target drivers
(Jaybird, ojdbc) support it consistently through `getObject(int, Class)` and
`setObject`. A change would need:

- `ZonedDateTime` as the value class for `TIMESTAMP WITH TIME ZONE`, or a
  per-dialect handler for dialects that store regions
- Text formats that write the region (`[Asia/Tokyo]`) in addition to the offset
- A decision for dialects that store only offsets, where a region cannot be
  restored
- Real-engine round-trip tests for region values

## Remaining verification

SQL literals were executed on 2026-12-27 and 2026-12-28 by `TemporalLiteralDockerTest`,
`TemporalLiteralTest`, `H2TemporalLiteralTest`, `OpenGaussValueTest`,
`OceanBaseValueTest` and `DownloadedServersValueDockerTest`: PostgreSQL 10 and 18, MySQL 5.7 and 8.4, MariaDB 10.5 and 11.8,
SQL Server 2022, Oracle 23, Db2 12.1, Firebird 5, Informix 14.10, SAP ASE, TiDB 8.5,
OceanBase 4.3, openGauss 7.0, CockroachDB 25.4, YugabyteDB 2026.1, AlloyDB Omni 16,
Vertica 25.1, SAP HANA 2.0 SPS 08, the Spanner emulator, HSQLDB, H2 and DuckDB. The
literals of the other dialects were checked only as text, except HiRDB 10-00 /
Type4 JDBC 10-00, verified on 2026-12-28 by `HiRDBValuesIntegrationTest`.
HiRDB constants were checked in INSERT, equality predicates and DEFAULT; fractional
TIME and TIMESTAMP values exceeding the column precision are explicitly refused.
See the [HiRDB verification record](../../sqlapp-core-hirdb/README.md#date-time-generated-keys-and-in-boundaries).

Real-engine round trips through each driver's `getObject(int, Class)` have not
been run for Firebird, PostgreSQL, Oracle, SQL Server and H2. Whether each
database accepts `Z` in a time zone literal has also not been verified; this
behavior predates the change. The shared tests
cover text conversion, handler calls and an HSQLDB in-memory round trip.
