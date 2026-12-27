# Writes and transactions

Read the rules in [SKILL.md](../SKILL.md) first.

## Map the tables

```java
@DbTable("customers")
public class Customer {
    public Long id; // identity column: null before the insert
    public String email;
    public String name;
    public String status;
    @DbVersion
    public Integer version;
}
```

```java
@DbTable("products")
public record Product(String code, String name, BigDecimal price) {
}
```

```java
var jdbc = SqlappJdbcClient.builder(dataSource)
    .register(Customer.class, Product.class)
    .build();
```

- Private fields with getters and setters work too.
- `build()` reads the tables from the database once and fails for a missing table or
  column. Create the client after the migrations have run, and restart after a schema
  change. To build it without a connection, supply the Schema model with `schema(...)`.
- Without `@DbTable` the table is the class name in snake_case (`OrderLine` is
  `order_line`). Use `@DbColumn("...")` for another column name and `@DbTransient` for a
  property without a column.
- The primary key and identity columns come from the database, not from annotations.

## Write objects

```java
var customer = new Customer();
customer.email = "alice@example.com";
customer.name = "Alice";
customer.status = "ACTIVE";
jdbc.insert(customer);
Long id = customer.id; // set by the insert

Customer stored = jdbc.find(Customer.class, id).orElseThrow();
stored.name = "Alice Smith";
jdbc.updateColumns(stored, "name");
```

| Call | Note |
|---|---|
| `insert` | Generated properties must be null. A null property inserts NULL, not the column default; use `WriteOptions.defaults().defaultWhenNull("status")` for the default |
| `update` | Writes **every** mapped column, also nulls. For a part of them use `updateColumns` |
| `delete` | By primary key |
| `merge` | Native UPSERT. See below |

Records are never changed. Read generated values with `result.generatedValuesOf(record)`.

An affected count of 0 is not an error. When exactly one row must change, pass
`WriteOptions.defaults().expectOne()` or use a version property.

### Concurrent changes

With `@DbVersion`, `update` and `delete` fail when another transaction has changed the row:

```java
try {
    jdbc.update(edited);
} catch (WriteException e) {
    if (e.getReason() != WriteException.Reason.VERSION_CONFLICT) {
        throw e;
    }
    reloadAndAskAgain(edited.id);
}
```

Do not read the new version and write the old values again: that loses the other change.
SQL that you write yourself must check and increase the version itself. With Spring the
exception is `OptimisticLockingFailureException`.

### Insert or update

```java
jdbc.batchMerge(List.of(
    new Product("P1", "Pen", new BigDecimal("1.20")),
    new Product("P2", "Ink", new BigDecimal("4.50"))));
```

The primary key decides, or `WriteOptions.defaults().matchKey("email")` with the columns of
a unique constraint. `merge` is refused for a type with `@DbVersion`, on databases without a
native statement, and on MySQL and MariaDB when the table has more than one unique key. Do
not replace it with a SELECT followed by an INSERT; tell the user.

### Batches

`batchInsert`, `batchUpdate`, `batchDelete` and `batchMerge` take a collection and run in
one transaction. `WriteOptions.defaults().batchSize(1000)` changes the size of the JDBC
batches, not the commits.

## Write with SQL

```java
long closed = jdbc.sql("""
    UPDATE customers SET status = 'CLOSED', version = version + 1
    WHERE status = /*status*/'INACTIVE'
    """)
    .param("status", "INACTIVE")
    .update();
```

`batchUpdate(List.of(Map.of(...), ...))` runs the same SQL for many parameter maps, and
`updateAndReturnKeys("id")` returns generated keys.

## Parents with children

```java
@DbTable("orders")
public class Order {
    public Long id;
    public Long customerId;
    @DbChildren
    public List<OrderLine> lines = new ArrayList<>();
}
```

```java
@DbTable("order_lines")
public class OrderLine {
    public Long id;
    public Long orderId; // foreign key: filled from the parent
    public String productCode;
    public int quantity;
}
```

```java
var jdbc = SqlappJdbcClient.builder(dataSource)
    .register(Order.class, OrderLine.class)
    .build();
var line = new OrderLine();
line.productCode = "P1";
line.quantity = 2;
var order = new Order();
order.customerId = customerId;
order.lines.add(line);
jdbc.insertTree(order);
```

The database needs exactly one foreign key from the child to the parent table, or name it
with `@DbChildren(foreignKey = "...")`. Register the child types as well. `find` does not
load the children.

## Transactions

Without Spring each call commits on its own. Combine calls with `inTransaction`, or with
`useTransaction` when there is no result:

```java
long changed = jdbc.inTransaction(tx -> {
    tx.merge(new Product("P3", "Paper", new BigDecimal("3.00")));
    return tx.sql("UPDATE products SET price = price * 2 WHERE code = /*code*/'P0'")
        .param("code", "P1")
        .update();
});
```

- Use only `tx` inside the callback. A call on `jdbc` runs in its own transaction.
- The transaction rolls back when the callback throws, and after any failed write, even
  when the callback catches the exception.

### Spring

Build the client with `SqlappJdbcSpring.builder(dataSource)`, or inject the
`SqlappJdbcClient` of the Spring Boot starter:

```properties
sqlapp.jdbc.entities=com.example.Customer,com.example.Product
```

```java
@Service
public class ProductService {
    private final SqlappJdbcClient jdbc;

    public ProductService(SqlappJdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public void save(List<Product> products) {
        jdbc.batchMerge(products);
    }
}
```

Writes need an active read-write transaction and fail without one. Do not build the client
with `SqlappJdbcClient.builder(dataSource)` in a Spring application: it would not take part
in `@Transactional`.

## After a failure

- Failed writes throw `WriteException`. `getReason()` tells the cause and
  `getTransactionOutcome()` whether the changes were rolled back. With `UNKNOWN`, check
  the database before you try again.
- The client does not retry. Before you insert the same mutable objects again, set their
  generated ids to null, or create new objects.

More: [object writes](https://sqlapp.dev/docs/data/sqlapp-jdbc.html#writing-objects),
[UPSERT by database](https://sqlapp.dev/docs/data/sqlapp-jdbc.html#merge-upsert),
[audit values](https://sqlapp.dev/docs/data/sqlapp-jdbc.html#audit-values) and
[Spring Boot settings](https://sqlapp.dev/docs/data/sqlapp-jdbc.html#spring-boot).
