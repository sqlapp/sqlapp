# Schema model

[Documentation index](../README.md) · [Section index](README.md)

The sqlapp Schema model is the canonical representation shared by metadata
readers, XML files, SQL factories, documentation generation, normalization,
and migration features. Build or modify this model when an operation should be
portable across database dialects.

The model is provided by `dev.sqlapp:sqlapp-core`. See
[Java API getting started](../getting-started/java-api.md) for dependency setup
and [Published artifacts](../artifacts.md) when live JDBC or database-specific SQL
also requires a dialect module.

Schema XML attribute values preserve line feeds, carriage returns and tabs using
numeric character references. This retains multiline SQL expressions, including
line-comment boundaries, without changing attribute names or XML structure.
Previously written XML that already lost these characters cannot recover them.
XML text and CDATA also preserve supplementary Unicode characters, including
characters in SQL view statements, without splitting their surrogate pairs.

## Object hierarchy

Enum labels in columns and domains retain declaration order in XML and clones.
Schema equality and differences include label order: reordering the same labels
produces a `values` change. SET values also retain their significant order.
Keep the declaration order when supplying values through the Set API.
This does not add ALTER support: PostgreSQL enum-domain changes are rejected by
the existing domain ALTER factory; openGauss B column changes use the existing
TEXT intermediate conversion. Review generated SQL before applying a change.
Label text storage and the XML format are unchanged.

Domain XML retains source `length`, including LOB sizes and
decimal floating-point precision. This also applies to array domains, so editing
the model before saving XML preserves the source size used for DDL generation.

The common relational hierarchy is:

```text
Catalog
└── Schema
    ├── Table
    │   ├── Column
    │   ├── Constraint
    │   ├── Index
    │   └── Row data (when loaded)
    ├── View and materialized view
    ├── Projection (physical storage representation; separate from views/indexes)
    ├── Sequence
    ├── Routine
    ├── Function
    ├── Trigger
    └── other schema objects
```

A workflow can use the smallest meaningful root. A single-schema application
may start with `Schema`; a metadata snapshot containing multiple schemas
normally uses `Catalog`. Schema XML preserves the selected root type.

Add objects through their owning collections. The collection establishes the
parent relationship used for qualified names, constraint resolution, XML, and
SQL generation.

```java
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;

Catalog catalog = new Catalog("application");
Schema schema = new Schema("public");
Table customer = new Table("customer");

catalog.getSchemas().add(schema);
schema.getTables().add(customer);
```

Construct a child, populate it, and add it to one owner. Do not reuse the same
mutable child instance in multiple parent collections; create or clone an
independent model when two workflows need separate ownership.

## Named-type references

`Column` and `TypeColumn` can hold structured references to named `Type` and
`Domain` objects alongside outer `arrayDimension`:

- **Named `Type` references** use `TypeStructure.namedType(...)`
  (`TypeStructure.Kind.TYPE`).
- **Named `Domain` references** use `domainName`, `domainSchemaName`,
  `domainColumnName`, and `domainReferenceSemantics`
  (`DomainReferenceSemantics.TYPE_NAME` where the domain name is the column type,
  such as PostgreSQL domains/enums and Db2 LUW distinct/array types;
  `DomainReferenceSemantics.ASSOCIATION` where the column retains its own
  physical type and size, such as Oracle 23ai data use case domains).

Call `inspectNamedTypeReference()` on a column or
`SchemaUtils.inspectNamedTypeReferences(...)` on a schema tree to inspect
resolution status and structured diagnostics. Renaming a `Type`, `Domain`,
`DomainColumn`, or `Schema` updates in-model references automatically. Batch DDL
generation (`SqlFactoryRegistry.createDdlSql`, `createDdlDiffSql`, and
`DdlGenerationScope`) orders dependent `CREATE`, `ALTER`, and `DROP` operations
and emits non-executable `-- WARNING:` comments for unresolved external
prerequisites (or throws when `Options.setRequireResolvedNamedTypeReferences(true)`
is enabled without declaring them in `Options.getExternalNamedTypePrerequisites()`).
Live database round-trip tests cover PostgreSQL 18.4, Db2 LUW 12.1, and Oracle
23ai; nested `TYPE` nodes inside `TypeStructure` and cross-schema object moves
remain deferred.

## Tables and columns

Physical projections have their own Schema collection, XML and reference
semantics. See [Physical projections](projections.md).

Columns use the database-neutral `DataType` enum for types that sqlapp can
represent across dialects. Length, precision, scale, nullability, identity,
default, remarks, and dialect-specific details are separate properties.

```java
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;

Table orders = new Table("orders");

Column orderId = new Column("order_id")
        .setDataType(DataType.BIGINT)
        .setNotNull(true);
Column customerId = new Column("customer_id")
        .setDataType(DataType.BIGINT)
        .setNotNull(true);
Column description = new Column("description")
        .setDataType(DataType.VARCHAR)
        .setLength(500);

orders.getColumns().add(orderId);
orders.getColumns().add(customerId);
orders.getColumns().add(description);
```

Add columns before constraints and indexes that reference them. Reuse the
column instances retrieved from `table.getColumns()` when creating those
references; this keeps names and parent relationships consistent.

Collections support iteration and name lookup:

```java
Column id = orders.getColumns().get("order_id");

for (Column column : orders.getColumns()) {
    System.out.println(column.getName());
}
```

Named object collections use the following lookup rules:

- `get(name)` returns one object, or null when missing. It looks up a specific
  name first and then an ordinary name.
- `getAll(...)` resolves every requested name using the same lookup rules,
  preserving request order and repeated names. All array, list and collection
  overloads throw `IllegalArgumentException` identifying the first missing name.
- `getAllPresent(...)` explicitly skips missing names, preserving request order
  and repeated names. Bulk lookups reject null inputs and null name elements.
- `find(name)` returns all ordinary-name matches in collection order and respects
  `caseSensitive`, as do single and bulk lookups. `findIgnoreCase(name)` explicitly
  ignores case regardless of that setting. These searches do not match specific
  names; use them to enumerate routine overloads sharing an ordinary name.

Single and bulk lookups retain their existing specific-name-first selection;
when selecting a routine overload, pass its specific name rather than relying
on an ordinary name shared by multiple routines. `Row.getAll(...)` also rejects
missing column names, while retaining null values of existing columns.

Identifier case and quoting rules differ between databases. Preserve the names
reported by metadata when round-tripping an existing database, and let the
selected dialect handle SQL identifier quoting.

## Primary and unique constraints

`Table.setPrimaryKey` is the shortest way to create a primary-key constraint:

```java
orders.setPrimaryKey("pk_orders", orderId);
```

For a composite key, pass columns in key order:

```java
orders.setPrimaryKey(
        "pk_orders",
        orders.getColumns().get("tenant_id"),
        orders.getColumns().get("order_id"));
```

Use the constraint collection for another unique constraint:

```java
orders.getConstraints().addUniqueConstraint(
        "uq_orders_external_id",
        orders.getColumns().get("external_id"));
```

The referenced columns must already belong to the table. Constraint names may
be optional in some databases, but stable explicit names make generated diffs
and DDL easier to review.

## Foreign keys

Create both tables and columns before adding their relationship. The child
columns and referenced parent columns must be in matching order.

```java
Table customer = schema.getTables().get("customer");
Table orderTable = schema.getTables().get("orders");

orderTable.getConstraints().addForeignKeyConstraint(
        "fk_orders_customer",
        orderTable.getColumns().get("customer_id"),
        customer.getColumns().get("customer_id"));
```

Composite foreign keys use arrays:

```java
orderTable.getConstraints().addForeignKeyConstraint(
        "fk_orders_account",
        new Column[] {
                orderTable.getColumns().get("tenant_id"),
                orderTable.getColumns().get("account_id")
        },
        new Column[] {
                account.getColumns().get("tenant_id"),
                account.getColumns().get("account_id")
        });
```

Do not rely on a short table name when it is ambiguous across schemas. sqlapp
resolves relationships using catalog, schema, table, and column identity where
that information is available.

## Indexes

Add an index with references to columns already owned by the table:

```java
import dev.sqlapp.data.schemas.Index;

orders.getIndexes().add(new Index(
        "idx_orders_customer",
        orders.getColumns().get("customer_id")));
```

Indexes and unique constraints are different model objects. Use a unique
constraint for a relational uniqueness rule and an index for an access path or
database-specific index behavior. A dialect may implement them with related
DDL, but keeping the intended object type improves metadata comparison.

`visible` and `enabled` are different. An index with `visible="false"` is ignored by the
optimizer but still maintained (`INVISIBLE` on Oracle and MySQL, `IGNORED` on MariaDB);
`enabled="false"` means that the database does not maintain it.

`nullsDistinct` of a unique index or constraint is `Distinct`, `NotDistinct` or
`AllDistinct`. Without a value the default of the database applies, and the defaults
differ: a unique key of SQL Server allows one null, most other databases allow many. H2
and PostgreSQL 15 or later read and generate it; other dialects do not generate a clause.

`fillFactor` of an index or unique constraint is the percentage of a page that is filled when
the index is built, from 1 to 100. Without a value the default of the database applies.

```java
orders.getIndexes().get("idx_orders_customer").setFillFactor(80);
```

Databases that configure free space get the remainder, so `80` becomes `PCTFREE 20`.

| Database | Index | Unique constraint |
| --- | --- | --- |
| PostgreSQL and its derived databases, SQL Server, Oracle, SAP ASE | Read and generated | Read and generated |
| HiRDB | Read and generated | Primary key only |
| Db2 LUW, Db2 for z/OS, SAP HANA | Read and generated | Not supported |
| Informix | Generated only | Not supported |

Other dialects ignore the value. Informix does not record it in the catalog, so a comparison
with the database always reports it. A transfer to another database product drops it.

## Statistics

`getStatistics()` has the values that the database observed, such as row counts and sizes.
They are not part of the definition: the default comparison ignores them, and no DDL uses
them. Settings belong in a property or in `specifics`.

```java
Long rows = orders.getStatistics().getRowCount();
Long bytes = orders.getIndexes().get("idx_orders_customer").getStatistics().getDataBytes();
Long allRows = ObjectStatistics.totalRowCount(orders);
```

Sizes are bytes, and a value that the database does not report is null. Row counts come
from the catalog and are estimates on most databases. `totalRowCount`, `totalDataBytes`,
`totalIndexBytes`, `totalAllocatedBytes` and `totalLobBytes` add the partitions when the
database records values only for them. `getFragmentationPercent()` exposes logical
fragmentation (0 to 100) when available. Other values of a database stay available by key,
such as `getStatistics().get("seq_scan")`.

Index sizes (`getDataBytes()` of an index) come from these sources:

| Database | Source | Condition |
| --- | --- | --- |
| PostgreSQL, openGauss | `pg_class.relpages` | After `VACUUM` or `ANALYZE` |
| SQL Server | `sys.allocation_units`; `sysindexes` in 2000 | |
| Oracle | `LEAF_BLOCKS` | After statistics are gathered; the tablespace is in `USER_TABLESPACES` |
| Db2 LUW, Db2 for z/OS | `NLEAF` | After `RUNSTATS` |
| Db2 for i | `QSYS2.SYSINDEXSTAT` | |
| MySQL, MariaDB | `mysql.innodb_index_stats` | InnoDB with persistent statistics and `SELECT` on the table |
| Informix | `sysindices.leaves` | After `UPDATE STATISTICS` |
| SAP ASE | `used_pages` | 15.0 or later |
| ClickHouse | `data_compressed_bytes` of a skipping index | 21.11 or later |

Oracle, Db2 and Informix count leaf pages only. The clustered index of SQL Server and the
primary key of InnoDB are the table itself, so their index size is null.

## Find tables from different roots

Use the direct owning collection when the root type is known:

```java
Table table = schema.getTables().get("orders");
Schema publicSchema = catalog.getSchemas().get("public");
```

`Schema.getTable(name)` also checks tables, materialized views, and views in
that order. Use `getTables()` when the caller specifically requires a physical
table.

For code that accepts several XML root types, normalize them to a table list:

```java
import dev.sqlapp.data.schemas.DbCommonObject;
import dev.sqlapp.data.schemas.SchemaUtils;

DbCommonObject<?> root = SchemaUtils.readXml(java.nio.file.Path.of("schema.xml"));
for (Table table : SchemaUtils.toTables(root)) {
    System.out.println(table.getName());
}
```

`SchemaUtils.toTables` handles `Catalog`, `SchemaCollection`, `Schema`,
`TableCollection`, and `Table`. Other root types produce an empty list.

`SchemaUtils.readXml(String)` reads only class path root resources with the
thread context class loader. `readXml(Class<?>, String)` resolves names relative
to that class, or from the class path root when the name starts with `/`.
Neither overload falls back to files or URLs. Use `Path` or `File` for files.
For URLs, explicitly open a stream and pass it to `readXml(InputStream)`;
the reader closes the stream. Use `readXml(Reader)` with a `StringReader` for XML text.

## XML round trips

Every `DbCommonObject` can write itself to a file, stream, or writer:

```java
import java.io.File;

File file = new File("schema.xml");
catalog.writeXml(file);

Catalog loaded = SchemaUtils.readXml(file);
```

The reader detects the XML root object type. Assign it to the expected type
when the file contract is known, or read it as `DbCommonObject<?>` and inspect
the type when a tool accepts several roots.

The root element carries the format version, `formatVersion="1"`. The reader
rejects any other version with an error instead of reading it with a different
meaning, and reads a file without the attribute, such as one written by an
earlier release, as the current version. The constants are in
`SchemaXmlFormat`.

XML is the interchange boundary used by many Gradle tasks. Keep a reviewed XML
snapshot when documentation or SQL generation must be reproducible without a
new database connection. See
[Schema XML, SQL, and HTML tasks](../gradle-plugin/schema-sql-and-html.md).

## Dialects and SQL generation

The model describes database objects; a `Dialect` supplies product/version
behavior. Resolve the dialect from the target JDBC connection and generate SQL
through its `SqlFactoryRegistry`:

```java
Dialect dialect = DialectResolver.getInstance().getDialect(connection);
List<SqlOperation> operations = dialect.createSqlFactoryRegistry()
        .createSql(orders, SqlType.CREATE);
```

SQL generation can return multiple operations and does not execute them.
Review all operations before execution. The complete imports and connection
ownership rules are in [Java API getting started](../getting-started/java-api.md#generate-database-specific-sql).

## Mutation and concurrency

Schema objects and their collections are mutable. Build and transform a model
within one controlled workflow. Do not let concurrent writers mutate the same
model. When two operations require independent changes, create separate models
or clone the relevant objects before modification.

When changing an existing table, consider every reference to the changed
column: primary and unique constraints, foreign keys, indexes, partitioning,
and database-specific properties. Prefer command/model transformation APIs
that update related objects together instead of editing names in isolation.

## Related documentation

- [Java API getting started](../getting-started/java-api.md)
- [Schema viewpoints](viewpoints.md)
- [Gradle Schema XML, SQL, and HTML workflows](../gradle-plugin/schema-sql-and-html.md)
- [Architecture](../development/architecture.md)
- [Compatibility matrix](../compatibility.md)
