---
name: sqlapp-add-dialect-support
description: Enhance a sqlapp database Dialect's metadata readers or extend an existing feature to another database or version, such as slow query reports, health checks or maintenance. Covers metadata fidelity, version gates, derived products, tests and documentation. Use for requests such as "Dialectのメタデータ取得を改善して", "reportIndexUsageをDb2に対応して" or "support row purge on Vertica". Not for reviewing a dialect (sqlapp-dialect-review) or adding a new Gradle task (sqlapp-add-gradle-task).
metadata:
  internal: true
---

# Extend a feature to another database

## Metadata reader enhancements

For metadata reader changes, read
[the metadata checklist](references/metadata-checklist.md) before implementation.
Identify the affected readers, shared Schema properties, SQL factories and tests;
follow the metadata through Schema XML and DDL recreation. Apply the relevant
checklist cases to implementation and regression tests. Check the version resolver
and derived Dialects, and report API/model changes and unverified DB versions.
The feature-hook workflow below applies when extending an optional feature;
metadata improvements do not require introducing such a hook.

The feature already has a database-independent part in `sqlapp-core` and a hook in
`Dialect` that returns `null` for "not supported". The work is one implementation in the
dialect module, the version that enables it, and the evidence that it works.

## 1. Learn the feature from its last extension

1. Find the hook and everyone who overrides it:
   `git grep -nE 'create(SlowQueryReader|IndexUsageReader|HealthCatalogReader|RowPurgeSupport)\('`.
   Partition and index maintenance have `createPartition...` and
   `createIndexMaintenanceSupport`.
2. Look at the commit that added the most similar database, and use its file list as the
   checklist: `git log --oneline --grep=<taskName>`, then `git show --stat <commit>`.
   Good examples: `1f25d46b7` (index usage on Oracle), `fde8ffd41` (index usage on
   MariaDB, inheriting from MySQL).
3. Read the design page of the feature in `docs/development/` and its user guide in
   `docs/gradle-plugin/`. The design page often lists the databases that are planned next
   and why others were left out.
4. Check `git status`. If someone else has the same extension uncommitted, stop and ask.

## 2. Decide the facts before writing code

Write down, with the source of each fact (vendor manual or a query on a real server):

- the catalog views, the version in which each column appeared, and the privilege they need;
- what the numbers mean: unit, cumulative or per interval, when they are reset;
- what the server does **not** record. A missing number is reported as unknown or
  undecided, never as zero;
- license conditions, for example the Diagnostics Pack of Oracle.

Judge the result by how the feature is used (see "Usability before strictness" in
`docs/development/design-principles.md`): a missing optional privilege reduces the report
and is named in it, and only an unusable source fails the task.

## 3. Implement

- Put the class in `dev.sqlapp.data.db.dialect.<db>.<feature>` of `sqlapp-core-<db>`. Extend
  the class of the nearest compatible database and override only the differences.
- Override the hook in the **oldest** dialect class whose servers support it. Later
  versions inherit it.
- Read the catalog with set-based queries, never one query for each object. Document an
  unavoidable exception, as `MariadbIndexUsageReader.withoutOverlaps` does.
- Change shared code in `sqlapp-core` only when the feature lacks a concept, and then rerun
  the tests of the databases that already use it.

### Derived products

A product that extends the changed class **inherits the feature silently**: Aurora, AlloyDB,
EDB, YugabyteDB, CockroachDB, openGauss, MariaDB, TiDB, OceanBase. Find them with
`git grep -nE 'extends <ChangedClass>\b'`, and follow the subclasses further. For each one
decide: verified and supported, or override the hook to return `null`.

`DerivedProductHealthCheckTest` in `sqlapp-core-dialect-test/src/test` records these
decisions. Update it, and run it: the tests of the dialect module do not cover it.

## 4. Test

Read [references/tests.md](references/tests.md) for the commands and what each level
must cover. The minimum is:

- a unit test in the dialect module: the first supported version returns the class, the
  version before it returns `null`, and the parsing and mapping of values;
- the derived products test;
- a Docker test in `sqlapp-core-dialect-test/src/dockerTest` on the oldest and newest
  supported version, if an image exists. It starts disposable containers only.

Run the Docker test before you write that a version is verified. If it cannot run, write
"not tested on ..." in the guide and in the report.

## 5. Update the documents

| File | Change |
|---|---|
| `docs/gradle-plugin/<feature>.md` | Supported versions, privileges, limits of this database |
| `docs/gradle-plugin/task-reference.md`, `docs/gradle-plugin/README.md` | The list of databases, where it is named |
| `docs/compatibility.md` | The row of the database: range **and** the versions that were really run |
| `docs/development/dialect-feature-matrix.md` | The feature column, if there is one |
| Design page of the feature | Status, facts from step 2, decisions |
| `sqlapp-core-<db>/README.md` | Only if it lists such features |
| `skills/sqlapp/references/` | Where a reference names the supported databases |

Then use the `sqlapp-docs-sync` skill for the Japanese pages and the manifest.

## 6. Report

State the supported versions, the versions run in Docker, the derived products and the
decision for each, required privileges, what the server does not record, the commands with
their results, and what was not run.
