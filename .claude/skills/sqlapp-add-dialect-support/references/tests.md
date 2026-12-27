# Tests for a feature on another database

On Windows PowerShell use `.\gradlew.bat`. Start with the smallest scope.

## Unit tests of the dialect module

```shell
./gradlew :sqlapp-core-<db>:test --tests '*<ClassName>Test'
./gradlew :sqlapp-core-<db>:test
```

Resolve the dialect as a connection would, so that the version gate is tested too:

```java
DialectResolver.getInstance().getDialect("MariaDB", 10, 4, null).createIndexUsageReader() // null
DialectResolver.getInstance().getDialect("MariaDB", 10, 5, null).createIndexUsageReader() // supported
```

Test pure functions, such as parsing a definition or converting a unit, without a database.

## Derived products

```shell
./gradlew :sqlapp-core-dialect-test:test --tests '*DerivedProductHealthCheckTest'
```

The `test` task of this module runs only `dev/sqlapp/data/db/dialect/test/**`, which needs
no database. Put further checks across several dialects there. The tests in
`dev/sqlapp/data/db/command` connect to databases of a local environment and are left out;
do not enable them.

## Docker tests

```shell
./gradlew :sqlapp-core-dialect-test:dockerTest --tests '*<Database><Feature>DockerTest'
```

- Name the class `<Database><Feature>DockerTest` in the package of the database, and
  parameterize it over the images. Use the image tags that the other tests of the
  database use.
- Cover: the ordinary result, a user **without** the privilege, a source that is switched
  off, names that need quoting, and a rule that differs between the versions.
- Compare with values that the test itself caused, such as an index that was read three
  times. Allow for servers that write statistics with a delay.
- Use only containers that the test starts. An external database needs the explicit
  permission of the user.
- Do not run several database packages at the same time; each container needs memory.

## Failures that are not yours

The user and other sessions edit and build the same checkout. Before you call a failure a
regression, check whether the failing file has uncommitted changes that are not yours
(`git status`, `git diff <file>`). Do not repair or revert such a file; say what blocked
the test and run it again later.
