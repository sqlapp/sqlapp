# sqlapp-dbtest-spring

Lets [`sqlapp-dbtest`](../sqlapp-dbtest/README.md) use the `DataSource` bean of a Spring test
and join its transaction. Put it on the test classpath; there is nothing to configure:

```java
@SpringBootTest
@Transactional
class UserServiceTest {
    @Autowired UserService service;

    @Test
    @DataSet("users.yml")
    @ExpectedDataSet("users-expected.yml")
    void renamesUser() {
        service.rename(1, "Sato");
    }
}
```

See [Spring in the guide](../docs/data/database-tests.md#spring).
