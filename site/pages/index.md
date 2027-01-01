---
layout: home
title: Document any database. Generate relational test data. Migrate with proof.
description: sqlapp reads a database once into a shared Schema model for deep HTML/ER documentation, million-row relational test-data generation, verified data migration, pre-deploy schema checks, and live database diagnostics across 33 database dialects.
hero:
  name: sqlapp
  text: One Schema model. Deep ER docs, relational test data, and verified migration.
  tagline: Read your database once to generate clickable ER diagrams with RDB-specific objects, build million-row relational test datasets from Excel rules, and move or diagnose databases with proof across 33 dialects.
  image:
    src: /design/logo/sqlapp-desktop-icon.svg
    alt: sqlapp
  actions:
    - theme: brand
      text: Get started in 2 tasks
      link: /start
    - theme: alt
      text: Explore live demos
      link: /demos
    - theme: alt
      text: Why sqlapp
      link: /docs/getting-started/why-sqlapp
features:
  - title: Deep DB documentation & clickable ER diagrams
    details: Go beyond basic tables and FKs. Capture partitions, inheritance, tablespaces, sequences, views, triggers and DDL in one offline HTML site—with clickable SVG ER diagrams that jump straight to table definitions, logical names, and viewpoints.
    link: /docs/schema/html-documentation
  - title: Relational test-data generation at scale
    details: Generate Excel rule templates directly from DB metadata, connect parent/child values through SQL or file lookups, and load million-row datasets via JDBC batch or native bulk insert (COPY, LOAD DATA, bulk copy).
    link: /docs/data/test-data-generation
  - title: Verified data migration & Staged Migration
    details: Transfer related tables in dependency order and verify with row counts plus ordered row hashes. Modernize legacy schemas step by step with Load → Transform (SQL models + tests) → Publish.
    link: /docs/migration/README
  - title: 33 database dialects, one model
    details: PostgreSQL, Oracle, SQL Server, MySQL, MariaDB, Db2, DuckDB, ClickHouse, TiDB, OceanBase, openGauss and cloud/distributed databases—plus products few tools cover, including HiRDB, Dr.Sum, Db2 for i, Db2 for z/OS and Microsoft Access.
    link: /docs/compatibility#database-dialect-matrix
  - title: sqlapp Desktop & Java libraries
    details: Edit the ER diagram of a Gradle project, compare schemas and review migrations, and run JDBC/CSV/Access transfers without YAML in sqlapp Desktop (portable packages with Java included)—or use Java entity generation and experimental sqlapp-jdbc (with Spring Boot starter).
    link: /sqlapp-swing/README
  - title: Schema change safety & DB diagnostics
    details: Generate diff SQL, replay SQL history, catch DDL risks before deploy, rehearse on disposable DBs, detect drift, publish PR SARIF—and run read-only health checks, index usage, slow query reports, and planned maintenance.
    link: /docs/gradle-plugin/ddl-risk-diagnostics
---

## See what one Schema XML produces

Read a database once into Schema XML, then reuse that model across every workflow without extra credentials or live queries.

```mermaid
erDiagram
    CUSTOMER ||--o{ CUSTOMER_ORDER : "FK_ORDER_CUSTOMER"
    CUSTOMER {
        BIGINT CUSTOMER_ID PK "NOT NULL"
        VARCHAR CUSTOMER_NAME "NOT NULL"
    }
    CUSTOMER_ORDER {
        BIGINT ORDER_ID PK "NOT NULL"
        BIGINT CUSTOMER_ID FK "NOT NULL"
        DATE ORDER_DATE "NOT NULL"
    }
```

In the generated HTML site, clicking a table heading in the SVG diagram opens its full definition, partitioning/tablespace details, constraints, and dialect-specific `CREATE` DDL—and browser Back restores your zoom, pan, search, and selection.

- **Try the live generated output right now**: [Clickable ER diagram](/demos/offline-demo/relationships.html) · [20-table business database reference](/docs/examples/gradle-html/index.html) · [All live demos](/demos)
- **Add to Gradle in 2 tasks**: [Copy-paste PostgreSQL / MySQL / Oracle quick start](/start) · [Practical recipes (Cookbook)](/docs/getting-started/cookbook)

## Pick your starting point

| What you want to do | Start here |
|---|---|
| Generate offline HTML & clickable ER diagrams (with partitions, viewpoints & DDL) | [HTML database documentation](/docs/schema/html-documentation) |
| Generate relational test data (up to millions of rows) from Excel rules | [Relational test-data generation](/docs/data/test-data-generation) |
| Transfer & verify data between databases, or modernize a legacy schema | [Data movement & migration](/docs/migration/README) · [Staged Migration](/docs/gradle-plugin/migration-models#staged-migration) |
| Design and change a project's schema, or transfer data, in a GUI | [sqlapp Desktop](/sqlapp-swing/README) |
| Generate Java entities & run 2-way SQL / object-tree writes *(sqlapp-jdbc: experimental)* | [Java entity generation](/docs/gradle-plugin/java-entities) · [sqlapp-jdbc](/docs/data/sqlapp-jdbc) · [Java API](/docs/getting-started/java-api) |
| Check schema changes for data-loss risks, drift, replay, or CI SARIF alerts | [DDL risk diagnostics](/docs/gradle-plugin/ddl-risk-diagnostics) · [Schema drift](/docs/gradle-plugin/schema-drift) · [Migration replay](/docs/gradle-plugin/migration-replay) |
| Diagnose live databases & plan recurring maintenance | [Health check](/docs/gradle-plugin/database-health) · [Index usage](/docs/gradle-plugin/index-usage) · [Slow queries](/docs/gradle-plugin/slow-query-report) · [Partitions](/docs/gradle-plugin/partition-maintenance) · [Row purge](/docs/gradle-plugin/row-purge) |

## How sqlapp compares with other tools

sqlapp complements migration runners (Flyway, Liquibase), documentation generators (SchemaSpy, tbls), SQL modeling tools (dbt), and Java SQL mappers (MyBatis). See [Why sqlapp](/docs/getting-started/why-sqlapp) for a side-by-side comparison and when sqlapp is not the right tool.

## Before you choose

The [Compatibility Matrix](/docs/compatibility#database-dialect-matrix) records tested versions and real-engine verification evidence for all 33 dialect modules (9 experimental). The repository targets Java 25; published releases on Maven Central / Gradle Plugin Portal may differ, so match documentation to your release. sqlapp is open source under the [GNU LGPL v3+](/LICENSE).
