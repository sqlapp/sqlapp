# sqlapp Gradle example

This standalone Java 25 / Gradle 9.8.1 build is the official Gradle example,
using Kotlin DSL in `build.gradle.kts` and `settings.gradle.kts`,
imported from `satotatsu/sqlapp-gradle-example`. It is intentionally absent from
the parent build's `settings.gradle`. Copy this directory to use it independently.
The former checkout is preserved; local settings, databases, generated output,
exported rows and duplicate files have not been imported.

## Start

```shell
./gradlew tasks --all
```

On Windows use `.\gradlew.bat`. The task catalog itself does not connect to a
database. Dependencies are downloaded on the first run. `sqlappVersion` pins both
the published plugin and dialect to the same release; `db` and `jdbc_driver`
select the database runtime. Defaults select HSQLDB.

Run database tasks from this directory: the example JDBC URL is relative to the
process working directory, so invoking them with `-p` from elsewhere changes
where the local database is located.

For the bundled fictional order-processing SQL:

1. Copy `src/main/config/dataSource.properties.example` to
   `src/main/config/local/dataSource.properties` (create the `local` directory).
2. Run `./gradlew mkdirTest migration` to create and populate a local sample DB.
3. Run `./gradlew exportSchemaXml`, review `schemas/latest/catalog.xml`, and copy
   it to `schemas/baseline/catalog.xml`.
4. Run `./gradlew generateHtmlDocs` and open `html/index.html`.

Run only the tasks needed. `migrationDown` drops sample tables, and `mvSchemaXml`
replaces the baseline. Review their inputs before execution. Conversion tasks
retain their input files by default. Dictionaries and generator spreadsheets are
sample inputs; database snapshots and exported data must be generated locally.
MySQL diagnostic tasks (`showConnections`, `showErrors`, `showWarnings`) require
an explicitly configured MySQL connection.

## Design a schema change

Open this directory with **Open project** in the Schema designer of
[sqlapp Desktop](../../sqlapp-swing/README.md#schema-designer). It copies the baseline to
`schemas/design/catalog.xml`, where you change it. Then generate the SQL from the
baseline to the design, without a database connection:

```shell
./gradlew generateDesignDiffSql
```

Review the files in `src/main/sql/generated`. A renamed table or column appears as DROP
and ADD unless it is declared. The designer records renames in
`schemas/design/catalog.renames.yaml`; when that file exists and the selected plugin
exposes `renameDetection` and `renamesFile`, `generateDesignDiffSql` enables `EXPLICIT`
rename detection with it automatically. See
[rename declarations](../../docs/gradle-plugin/column-renames.md).

## Check a schema change

`diagnoseDdlRisk` compares the fictional `src/main/ddl-risk/before.xml` and
`after.xml` without a database connection and writes
`build/reports/ddl-risk/ddl-risk.json` and `ddl-risk.md`. `policy.yaml` accepts
the two intended drops with a reason; the other findings are warnings and do not
fail the build. The task is available from sqlapp 0.95.0; with an older
`sqlappVersion` the configuration block does nothing.

```shell
./gradlew diagnoseDdlRisk
```

## Transform with a Java tree step

`executeMigrationModels` runs `src/transform/models.yaml` on PostgreSQL: a SQL
model selects the active lines of a fictional legacy order table, the Java tree
step `transform.BuildOrders` writes orders and their lines through the
`JdbcTreeDataSession` that sqlapp passes to it, and a second model summarizes
the orders. The step is ordinary Java source in `src/transform/java`, compiled
by this build like the generator extensions in `src/main/java`, and the task
receives the compiled classes through `stepClasspath`. Edit `BuildOrders.java`
and run the task again; Gradle recompiles it first. Change the step's `version`
in the YAML when its logic changes.

1. Use a disposable PostgreSQL database and run
   `psql -f src/transform/postgres-setup.sql` on it. It drops and recreates the
   `transform_demo` schema.
2. Copy `src/main/config/transform-dataSource.properties.example` to
   `src/main/config/local/transform-dataSource.properties` and adjust the URL and
   user. The password is read from the `SQLAPP_TRANSFORM_PASSWORD` environment
   variable.
3. Run `./gradlew executeMigrationModels`.

The task uses its own PostgreSQL runtime, so it does not depend on `db`. The
step classes compile against `sqlapp-core` with `compileOnly`: sqlapp provides
its classes at run time, and `stepClasspath` must not contain them. Tree steps
from YAML need sqlapp 0.95.0 or later; with an older `sqlappVersion` the
configuration block does nothing.

## Develop against local artifacts

From the root of the sqlapp checkout, publish the plugin, its marker and the
modules that this example uses to your local Maven repository, unsigned:

```shell
./gradlew --init-script examples/gradle/gradle/publish-local.init.gradle publishForExample
```

Then run the example with the `version` in the `gradle.properties` of the checkout:

```shell
./gradlew -PuseLocalSqlapp=true -PsqlappVersion=0.96.0 tasks --all
```

This opt-in adds `mavenLocal()` ahead of remote repositories for both plugin and
dialect resolution. Use the version you published. The default uses published
artifacts and has no dependency on a parent checkout.

## Formatting

From this directory, use:

```shell
./gradlew spotlessApply
./gradlew spotlessCheck
```

Spotless 8.12.0 runs ktfmt 0.64 with Kotlin language style, UTF-8 and LF line
endings. Only `build.gradle.kts` and `settings.gradle.kts` are formatted. Java,
Groovy, generated files and the parent build are outside this target.
`check` (and therefore `build`) runs the formatting check, and CI also runs
`spotlessCheck` explicitly. Checks report differences; use `spotlessApply` to fix
them. The formatter dependencies are downloaded on first use.

## Guides

With a matching plugin/core build containing the new TableOptions methods, the
existing `importData` block can also express its table options as follows (older
published builds continue to use the existing setters, as this sample does):

```kotlin
tableOptions {
    commitPerTable(true)
    dmlBatchSize(500)
    optimisticLockColumn { column -> column.name == "lock_version" || column.name == "version_no" }
}
```

`generateData` reads only `xlsx` generator configurations by default. Conversion
tasks retain the originals; to use converted YAML, run
`./gradlew -PgeneratorFormat=yaml generateData`. The supported values are `xlsx`,
`yaml`, `json` and `toml` (generator configuration, not data export). Selecting one
format prevents duplicate generation when equivalent files coexist. An invalid
format or an empty selection fails explicitly before database access.

`copyLib` synchronizes runtime dependencies into `libs/`, removing stale files;
`deploy` invokes it. `cleanLib` deletes that directory explicitly. `generateData`
builds and loads Java extensions from this project's main sources. Data conversion
supports the listed Excel, JSON, YAML and CSV tasks; TOML output is not supported.

Run the database-free smoke checks with:

```shell
./gradlew --init-script gradle/verify-example.init.gradle copyLib deploy verifyExample
```

The canonical guides live in the sqlapp repository:

- [Task catalog and workflow map](../../docs/gradle-plugin/example-project.md)
- [Gradle plugin guide](../../docs/gradle-plugin/README.md)
- [Getting started](../../docs/gradle-plugin/getting-started.md)

When copying this directory outside the repository, use the
[online guides](https://sqlapp.dev/).

## Migration replay

This example uses only a private in-memory HSQLDB database. Follow the setup above to publish the plugin containing this change locally, then run from the repository root.

```shell
./gradlew -p examples/gradle replayMigrations -PuseLocalSqlapp=true
```

The example uses dedicated replay SQL. See the [replay guide](../../docs/gradle-plugin/migration-replay.md).

To start from the included version-5 baseline instead, run:

```shell
./gradlew -p examples/gradle replayMigrations -PuseLocalSqlapp=true -PreplayBaseline=true
```

This applies `replay-baseline.gradle` after the regular replay configuration.
It marks the deliberately invalid covered version 1 without executing it, then
executes version 10 and the repeatable view. The output is
`build/schema/replay-baseline-before.xml`. Both examples use private in-memory
databases; neither reads the migration extension's connection.

## Scalar formats

Add `apply(from = "converters.gradle")` to the build script, then run `./gradlew convertFormattedCsv --configuration-cache`.
It converts fictional local JSONL into formatted CSV without a database.

## Java entity generation

Use a plugin release containing `generateJavaEntities`. The offline
`java-entities.gradle` configures the registered task with the bundled fictional
`schemas/baseline/catalog.xml`, package `example.entities` and the default output
`build/generated/sources/sqlapp/entities`. No connection settings are read.

```shell
./gradlew generateJavaEntities --preview
./gradlew generateJavaEntities
./gradlew -PcompileEntities=true compileJava
```

The last command explicitly connects generated sources to compilation; without
that property, generation and compilation are independent. The example includes
the matching sqlapp-jdbc dependency. Review warnings and commit the manifest with
sources if you track them. See the [guide](../../docs/gradle-plugin/java-entities.md)
for source-of-truth selection, overrides and safe regeneration.
