# sqlapp-dbtest

Loads rows from YAML, JSON, CSV or Excel files before a database test and compares the tables with
files after it, with JUnit 6 annotations or a Java API:

```java
@Test
@DataSet("users.yml")
@ExpectedDataSet("users-expected.yml")
void renamesUser() {
    service.rename(1, "Sato");
}
```

In Spring tests use [`sqlapp-dbtest-spring`](../sqlapp-dbtest-spring/README.md).

See [the guide](../docs/data/database-tests.md). The design is in the
[specification](../docs/development/sqlapp-dbtest-spec.md).
