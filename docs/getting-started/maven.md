# Maven getting started

[Documentation index](../README.md) · [Section index](README.md)

A Maven build can use sqlapp in two ways:

- `sqlapp-maven-plugin` exports Schema XML and generates HTML documentation and sqlapp-jdbc entities;
- the Java libraries give application code the Schema, SQL and command APIs.

The other tasks exist only in the Gradle plugin `dev.sqlapp.db`.

sqlapp requires Java 25. The examples use the `YOUR_SQLAPP_VERSION` placeholder; use the version
available in your artifact repository and keep every sqlapp module aligned.

## Generate database documentation with the Maven plugin

`sqlapp-maven-plugin` has three goals. It is published with versions after `0.96.0`.

| Goal | Purpose |
|---|---|
| `exportSchemaXml` | Reads the structure of a database and writes Schema XML |
| `generateHtmlDocs` | Generates HTML documentation and ER diagrams from Schema XML, without a database connection |
| `generateJavaEntities` | Generates [sqlapp-jdbc entities](#generate-sqlapp-jdbc-entities-with-the-maven-plugin) from Schema XML, without a database connection |

Declare the dialect and the JDBC driver as dependencies of the plugin. Maven then
resolves them with your repositories, mirrors and credentials, and they do not become
dependencies of the application:

```xml
<build>
  <plugins>
    <plugin>
      <groupId>dev.sqlapp</groupId>
      <artifactId>sqlapp-maven-plugin</artifactId>
      <version>YOUR_SQLAPP_VERSION</version>
      <configuration>
        <jdbcUrl>jdbc:postgresql://localhost:5432/app</jdbcUrl>
        <username>app</username>
        <passwordEnv>APP_DB_PASSWORD</passwordEnv>
        <includeSchemas>
          <includeSchema>public</includeSchema>
        </includeSchemas>
      </configuration>
      <dependencies>
        <dependency>
          <groupId>dev.sqlapp</groupId>
          <artifactId>sqlapp-core-postgres</artifactId>
          <version>YOUR_SQLAPP_VERSION</version>
        </dependency>
        <dependency>
          <groupId>org.postgresql</groupId>
          <artifactId>postgresql</artifactId>
          <version>YOUR_JDBC_DRIVER_VERSION</version>
        </dependency>
      </dependencies>
    </plugin>
  </plugins>
</build>
```

```shell
mvn sqlapp:exportSchemaXml sqlapp:generateHtmlDocs
```

The documentation starts at `target/sqlapp/html/index.html`. These two goals are not bound to a
lifecycle phase, so an ordinary build does not connect to the database.

### Parameters of `exportSchemaXml`

| Parameter | Property | Default | Meaning |
|---|---|---|---|
| `jdbcUrl`, `username`, `driverClassName` | `sqlapp.jdbcUrl`, `sqlapp.username`, `sqlapp.driverClassName` | None | Connection. The driver class is normally found from the URL |
| `passwordEnv` | `sqlapp.passwordEnv` | None | Name of the environment variable that holds the password |
| `password` | `sqlapp.password` | None | Password. Maven writes it to its debug output (`-X`), so prefer `passwordEnv` |
| `dataSourceFiles` | `sqlapp.dataSourceFiles` | None | [Settings files](../gradle-plugin/getting-started.md) with HikariCP names and dialect options, as the Gradle plugin reads them. The other parameters override them |
| `target` | `sqlapp.target` | `catalog` | Object type to read |
| `outputDirectory` | `sqlapp.schemaDirectory` | `target/sqlapp` | Directory of the XML file |
| `outputFileName` | `sqlapp.outputFileName` | `Catalog.xml` for `catalog` | File name |
| `includeSchemas`, `excludeSchemas`, `includeTables`, `excludeTables` | Same name after `sqlapp.` | All | Objects to read |
| `onlyCurrentSchema` | `sqlapp.onlyCurrentSchema` | `false` | Reads only the current schema of the connection |
| `dumpRows` | `sqlapp.dumpRows` | `false` | Also writes the table rows. The Gradle task has the default `true` |
| `includeRowDumpTables`, `excludeRowDumpTables` | Same name after `sqlapp.` | All | Tables whose rows are written |
| `skip` | `sqlapp.skip` | `false` | Skips the goals |

### Parameters of `generateHtmlDocs`

| Parameter | Property | Default | Meaning |
|---|---|---|---|
| `targetFile` | `sqlapp.targetFile` | `target/sqlapp/Catalog.xml` | Schema XML file |
| `outputDirectory` | `sqlapp.htmlDirectory` | `target/sqlapp/html` | Directory of the HTML files |
| `locale` | `sqlapp.locale` | Locale of the JVM | Language tag of headings and labels |
| `viewpointsFile`, `viewpointId` | Same name after `sqlapp.` | None | [Schema viewpoints](../schema/viewpoints.md) |
| `dictionaryFileDirectory`, `foreignKeyDefinitionDirectory` | Same name after `sqlapp.` | None | Dictionary files and virtual foreign keys |

In a multi-module build, run the goals with `--non-recursive`, or every module repeats them.

### Projects that are built with Java 17 or 21

The plugin needs Maven 3.9 or later, and Maven itself must run on Java 25. For the
documentation goals the application does not need Java 25. Keep the normal build on its JDK and generate the documentation in a
separate CI job, for example with GitHub Actions:

```yaml
- uses: actions/setup-java@v5
  with:
    distribution: temurin
    java-version: '25'
- run: mvn --batch-mode --non-recursive sqlapp:exportSchemaXml sqlapp:generateHtmlDocs
  env:
    APP_DB_PASSWORD: ${{ secrets.APP_DB_PASSWORD }}
```

## Generate sqlapp-jdbc entities with the Maven plugin

`generateJavaEntities` generates the entity classes of [sqlapp-jdbc](../data/sqlapp-jdbc.md)
from a Schema XML file. It runs in the `generate-sources` phase and adds its output to the
sources of the project, so `mvn compile` generates and compiles the classes:

```xml
<dependencies>
  <dependency>
    <groupId>dev.sqlapp</groupId>
    <artifactId>sqlapp-jdbc</artifactId>
    <version>YOUR_SQLAPP_VERSION</version>
  </dependency>
</dependencies>

<build>
  <plugins>
    <plugin>
      <groupId>dev.sqlapp</groupId>
      <artifactId>sqlapp-maven-plugin</artifactId>
      <version>YOUR_SQLAPP_VERSION</version>
      <executions>
        <execution>
          <goals>
            <goal>generateJavaEntities</goal>
          </goals>
          <configuration>
            <schemaFile>src/main/db/Catalog.xml</schemaFile>
            <packageName>com.example.entities</packageName>
            <tables>
              <table>CUSTOMER</table>
              <table>
                <schema>PUBLIC</schema>
                <name>ORDERS</name>
              </table>
            </tables>
          </configuration>
        </execution>
      </executions>
    </plugin>
  </plugins>
</build>
```

Commit the Schema XML file. The build then needs no database connection, a dialect or a JDBC
driver. When the database has changed, export the file again, with the connection
configured as in the previous section, and review the difference:

```shell
mvn sqlapp:exportSchemaXml -Dsqlapp.schemaDirectory=src/main/db
mvn compile
```

| Parameter | Property | Default | Meaning |
|---|---|---|---|
| `schemaFile` | `sqlapp.schemaFile` | Required | Schema XML file |
| `packageName` | `sqlapp.packageName` | Required | Package of the generated classes |
| `outputDirectory` | `sqlapp.entityDirectory` | `target/generated-sources/sqlapp` | Directory of the sources. Use it only for this goal |
| `tables` | `sqlapp.tables` | All ordinary tables | Tables, by name or with `catalog`, `schema` and `name` |
| `viewpointsFile`, `viewpointId` | Same name after `sqlapp.` | None | Select the tables with a [viewpoint](../schema/viewpoints.md) instead of `tables` |
| `configFile` | `sqlapp.entityConfigFile` | None | YAML file with overrides of names and types |
| `validationClasspath` | `sqlapp.validationClasspath` | None | Compiled types to check custom Java types against |
| `dryRun` | `sqlapp.dryRun` | `false` | Checks and reports without writing files |
| `addCompileSourceRoot` | `sqlapp.addCompileSourceRoot` | `true` | Compiles the sources with the project |
| `skip` | `sqlapp.skip` | `false` | Skips the goal |

The generated code, the overrides file and the diagnostics are the same as in the Gradle
task. See [Generate Java entities](../gradle-plugin/java-entities.md).

`sqlapp-jdbc` itself needs Java 25, so a project that uses these classes is built and run on
Java 25 in any case.

## Schema model and PostgreSQL runtime

This minimal `pom.xml` adds the public core API, the PostgreSQL dialect, and an
application-selected JDBC driver:

```xml
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0
                             https://maven.apache.org/xsd/maven-4.0.0.xsd">
  <modelVersion>4.0.0</modelVersion>

  <groupId>com.example</groupId>
  <artifactId>database-tooling</artifactId>
  <version>1.0.0-SNAPSHOT</version>

  <properties>
    <maven.compiler.release>25</maven.compiler.release>
    <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
    <sqlapp.version>YOUR_SQLAPP_VERSION</sqlapp.version>
    <postgresql.version>YOUR_JDBC_DRIVER_VERSION</postgresql.version>
  </properties>

  <dependencies>
    <dependency>
      <groupId>dev.sqlapp</groupId>
      <artifactId>sqlapp-core</artifactId>
      <version>${sqlapp.version}</version>
    </dependency>

    <dependency>
      <groupId>dev.sqlapp</groupId>
      <artifactId>sqlapp-core-postgres</artifactId>
      <version>${sqlapp.version}</version>
      <scope>runtime</scope>
    </dependency>

    <dependency>
      <groupId>org.postgresql</groupId>
      <artifactId>postgresql</artifactId>
      <version>${postgresql.version}</version>
      <scope>runtime</scope>
    </dependency>
  </dependencies>
</project>
```

Replace the driver placeholder before building. The dialect supplies sqlapp's
database-specific metadata and SQL behavior. The JDBC driver supplies the
connection. Both are needed for a live JDBC workflow.

Maven Central is searched by Maven's default repository configuration. When a
release is stored in another repository, configure that repository in the
organization's Maven settings or project according to its repository policy;
the sqlapp coordinates remain `dev.sqlapp:<artifact>:<version>`.

## Choose the API artifact

| Java code uses | Compile dependency | Additional runtime dependencies |
|---|---|---|
| Schema model, XML, shared SQL API | `sqlapp-core` | Dialect and JDBC driver for database-specific or live JDBC work |
| Export, HTML, conversion, generation, or migration commands | `sqlapp-command` | Matching dialect and JDBC driver when the command connects to a database |
| ELK diagram rendering directly | `sqlapp-elk-svg` | Dependencies brought by that artifact |
| Shared test utilities | `sqlapp-core-test` with `test` scope | Driver/dialect required by the test |

`sqlapp-command` exposes the core model and ELK renderer transitively. An
application using command classes does not need to repeat `sqlapp-core` unless
it deliberately wants to document or constrain that dependency.

For example, replace the `sqlapp-core` dependency above when compiling against
command classes:

```xml
<dependency>
  <groupId>dev.sqlapp</groupId>
  <artifactId>sqlapp-command</artifactId>
  <version>${sqlapp.version}</version>
</dependency>
```

See [Published artifacts and dependency selection](../artifacts.md) for every
database artifact and its current JDBC dependency behavior.

## Compile scope or runtime scope

Use the default compile scope when application source imports classes from an
artifact. Use `runtime` when the artifact is only discovered or loaded during
execution.

The earlier example declares the dialect and driver at runtime because the
application can resolve them through JDBC metadata and Java `ServiceLoader`
without importing vendor-specific classes. Remove `<scope>runtime</scope>` when
source code directly imports a dialect implementation or JDBC driver class.

Declare the JDBC driver explicitly even when the selected dialect currently
brings one transitively. An explicit version keeps driver upgrades, security
maintenance, and compatibility decisions visible in the consuming project.

Define one `${sqlapp.version}` property and use it for every sqlapp dependency so
versions cannot drift accidentally, or import the BOM as described in
[Align versions with the BOM](../artifacts.md#align-versions-with-the-bom). A BOM does not
set the versions of plugins and their dependencies.

## Use the Java API

After adding dependencies, follow [Java API getting started](java-api.md)
for complete examples of:

- constructing the canonical Schema model;
- writing and reading Schema XML;
- resolving a dialect from a JDBC connection;
- generating database-specific SQL; and
- managing Connection and DataSource ownership.

A source file that imports only `dev.sqlapp.data.schemas.*` and shared API
packages compiles against `sqlapp-core`. Dialect discovery occurs at runtime,
so test the packaged application as well as Maven compilation.

## Verify the resolved dependency graph

Display sqlapp and JDBC dependencies:

```shell
./mvnw dependency:tree "-Dincludes=dev.sqlapp:*,org.postgresql:postgresql"
```

Use `mvnw.cmd` on Windows when the project has a Maven Wrapper. Without a
wrapper, use the equivalent `mvn` command installed by the development
environment.

Check that:

1. every `dev.sqlapp` artifact has the intended version;
2. exactly the required database dialects are present;
3. the selected JDBC driver version wins conflict resolution; and
4. test-only utilities and drivers do not leak into the application runtime.

For a wider diagnostic tree, omit `-Dincludes`. Maven's nearest-definition
conflict resolution can select a transitive version that differs from the one
expected by the application; pin the application-owned JDBC driver directly.

## Package and service discovery

Dialect resolvers are registered under `META-INF/services` and discovered with
Java `ServiceLoader`. Ordinary Maven JAR and classpath packaging preserves
these resources. If an application builds an uber JAR, verify that its shading
or assembly configuration merges service descriptor files instead of keeping
only one dependency's descriptor.

After packaging, run a non-production connection check and confirm that
`DialectResolver.getInstance().getDialect(connection)` returns the expected
dialect class. A successful JDBC connection alone does not prove that the
sqlapp dialect was packaged.

## Common Maven problems

| Symptom | Check |
|---|---|
| `UnsupportedClassVersionError` | Run Maven and the application on Java 25 or later |
| sqlapp artifact cannot be resolved | Version, repository availability, mirrors, proxy, and offline mode |
| JDBC URL has no suitable driver | JDBC driver is present at application runtime |
| Generic dialect is returned | Matching `sqlapp-core-{db}` JAR and preserved `META-INF/services` files |
| Method or class mismatch at runtime | All sqlapp artifacts resolve to one version |
| Code cannot import a dialect/driver class | Move that dependency from runtime scope to compile scope |

The [compatibility matrix](../compatibility.md) lists implemented database-version
boundaries and current real-engine test evidence. Validate metadata and
generated SQL against a disposable instance of the same database product and
version before production use.
