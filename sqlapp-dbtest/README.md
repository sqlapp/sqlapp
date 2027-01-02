# sqlapp-dbtest

Loads rows from YAML or JSON files before a database test and compares the tables with
files after it, with JUnit 6 annotations or a Java API:

```java
@Test
@DataSet("users.yml")
@ExpectedDataSet("users-expected.yml")
void renamesUser() {
    service.rename(1, "Sato");
}
```

See [the guide](../docs/data/database-tests.md). The design and the later stages are in the
[specification](../docs/development/sqlapp-dbtest-spec.md).
