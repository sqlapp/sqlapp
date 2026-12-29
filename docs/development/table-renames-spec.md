# Table rename declarations

[Development index](README.md) · [Column rename declarations](../gradle-plugin/column-renames.md) · [Schema designer](schema-designer-spec.md)

Status: delivery 1 implemented, with its documentation; `synchronizeSchema` and the
remaining dialects (delivery 2) are not. Updated: 2026-12-29.

Server databases were checked by SQL text only. The rename SQL of PostgreSQL, MySQL,
MariaDB, Oracle and SQL Server has not been run on a server.

The maintainer has agreed to provide declared table renames before stage 3 of the
Schema designer, and to rename the settings to `renameDetection` and `renamesFile`.
See the [user guide](../gradle-plugin/column-renames.md#table-renames).

## Purpose

The schema diff matches tables by name. A renamed table is therefore a DROP and a
CREATE, and its rows are lost. Let the user declare the rename, as for columns, so
that the generated SQL keeps the table.

- A table rename is never inferred, whatever the detection mode is.
- Moving a table to another schema is not included. `from` and `to` are names in the
  same catalog and schema.
- Views, routines and triggers that contain the old name as SQL text are not
  rewritten.

## Declaration

Use the existing file with a `tables:` list.

```yaml
formatVersion: 1
tables:
  - schema: PUBLIC
    from: CUSTOMER
    to: CUSTOMERS
    note: Plural names for all master tables
columns:
  - table:
      schema: PUBLIC
      name: CUSTOMER
    from: FAX_NUMBER
    to: FAX
```

- `catalog`, `schema` and `note` are optional. Names are compared exactly, as for
  columns; a missing part means "not set".
- A column declaration can name the table by its old or its new name. This is
  unambiguous, because the new name cannot exist before the change, and it needs no
  special case when the file is reversed for version-down SQL.
- The declarations are used with `EXPLICIT`. With `NONE` or `INFER` they are an error,
  as column declarations are.

The settings are named `renameDetection` and `renamesFile`. The old names
`columnRenameDetection` and `columnRenamesFile` were removed.

## Checks

| Situation | Result |
|---|---|
| `from` only before, `to` only after | Renamed |
| `from` is gone and `to` is on both sides | Warning: already applied |
| Neither name is found | Warning: unused |
| `from` still exists after the change, or `to` exists before it | Error |
| `from` is removed but `to` does not exist after the change | Error |
| Duplicate `from` or `to`, a chain or a swap | Error |

These are the rules for columns, so that both parts of the file behave alike.

## Processing

Two things are missing: the pairing of tables, because the table collection never pairs
different names, and correct rename SQL in many dialects; see [Dialects](#dialects).

Pairing alone is not enough. Foreign keys of other tables would still show a changed
referenced table and be dropped and created again. Some dialects also refuse a rename
together with other changes: the SQLite and Spanner factories require a separate
step. Therefore process renames as a step before the ordinary diff:

1. Check the declarations against the Schema before and after.
2. Copy the Schema before the change and call `setName` on the declared tables. The
   model updates foreign keys and other named references in the copy.
3. Write the rename SQL for each pair, from tables that differ only in name, through
   the ALTER factory of the dialect.
4. Compare the copy with the Schema after the change and write the remaining SQL as
   usual.

A trial with the current model on 2026-12-28 confirmed the principle. After the copy was
renamed, both the renamed table and a table with a foreign key to it compared as
unchanged with the target. Compared directly, both were modified.

Column declarations are resolved to the new table name in step 4. The input Schema
objects are never changed.

Put this step in `sqlapp-core`, so that every consumer uses the same result:

| Consumer | Change |
|---|---|
| `generateDiffSql` | Rename SQL first; reversed for version-down |
| `synchronizeSchema` | Rename first; an applied declaration is only a warning on the next run |
| `diffSchemaXml` | Show the rename instead of a deleted and an added table |
| `diagnoseDdlRisk` | New change kind for a renamed table, with `renameSource`; no dropped-table finding |
| `generateJavaSchema` and the sqlapp-jdbc Schema declaration | Error for table renames; open whether they should accept them |
| Swing comparison and migration plan | Added with stage 3 of the Schema designer |

## Dialects

The same trial generated the SQL for a table that differs only in its name:

| Dialect | Result | Assessment |
|---|---|---|
| H2, HSQLDB | `ALTER TABLE S.P RENAME TO S.P2` | Run in memory; the row was kept |
| MySQL, MariaDB | No SQL | Defect: `MySqlAlterTableFactory` takes a rename alone for no change |
| PostgreSQL, Oracle, Vertica | New name written with its schema | Expected to be invalid; an unqualified name is needed. Not run |
| SQL Server, Sybase ASE | `ALTER TABLE ... RENAME TO` | Expected to be invalid; `sp_rename` is needed. Not run |
| SQLite, DuckDB, Informix | Unqualified new name | Plausible; not run |
| SAP HANA, ClickHouse, Spanner, Databricks | New name written with its schema | Check the documentation; not run |
| Db2, Firebird, Phoenix | Error | Db2: the ordinary Db2 factory refuses, although a rename exists in the host factory. Firebird and Phoenix: keep the error |

CockroachDB, HiRDB, Access and the derived dialects were not part of the trial.

- Each dialect states whether it can rename a table. The default is that it cannot, and
  a dialect is enabled only after its SQL was checked on a real or embedded database,
  or against the vendor documentation. Record which of the two it was.
- For every other dialect, a declared rename stops with an error that names the table
  and the dialect. Never fall back to DROP and CREATE, and never produce no SQL.
- Report objects that a database does not keep with the table, such as views and
  synonyms. Synonyms resolve by name and are not changed by the model either.
- Some databases keep generated index or constraint names that contain the old table
  name. Do not rename them unless the target Schema asks for it.

## Tests

- Rename only; rename with a column rename, a type change and a new column.
- Incoming, self-referencing and cross-schema foreign keys: no foreign key is recreated
  only because of the rename.
- Several renames in one run; every error and warning in the table above.
- Version-down returns to the original Schema.
- SQL text tests for each enabled dialect with and without schema names, and an error
  test for each other dialect. Run embedded databases with rows and check that the rows
  remain. Server databases need Docker tests; list those not run.

## Delivery

1. Declaration, checks and the shared step, with `generateDiffSql`, `diffSchemaXml`
   and `diagnoseDdlRisk`; the support statement of the dialects; and correct SQL for H2,
   HSQLDB, SQLite, DuckDB, PostgreSQL, MySQL, MariaDB, Oracle and SQL Server.
2. `synchronizeSchema` and the remaining dialects.
3. Documentation: extend the rename guide, `upgrading.md` for the renamed settings, the
   task reference and the public skill.
