/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.mariadb;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mariadb.jdbc.MariaDbDataSource;
import org.testcontainers.mariadb.MariaDBContainer;

import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports.Binding;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Sequence;
import dev.sqlapp.jdbc.sql.SequenceGenerator;
import dev.sqlapp.jdbc.sql.SequenceGetter;
import dev.sqlapp.jdbc.sql.SequenceValueGenerator;
import dev.sqlapp.jdbc.sql.SqlEvaluationOptions;

/** Every run owns its local container; sequence reservations are intentionally nontransactional. */
class MariadbSequenceBatchDockerTest {
	private static final String SCHEMA = "other`schema";
	private static final String PREFIX = "`other``schema`.";

	@ParameterizedTest
	@ValueSource(strings = { "10.3", "10.5", "11.4", "11.8", "12.1" })
	void fetchesActualValuesWithBoundedQueriesAndNativeSequenceSemantics(final String version) throws Exception {
		try (var db = new MariaDBContainer("mariadb:" + version).withUrlParam("sslMode", "disable")
				.withUrlParam("connectTimeout", "5000").withUrlParam("socketTimeout", "10000")
				.withCreateContainerCmdModifier(cmd -> cmd.getHostConfig()
						.withPortBindings(new PortBinding(Binding.bindIp("127.0.0.1"), new ExposedPort(3306))))) {
			db.start();
			try (var connection = connect(db,"root",db.getPassword()); var statement = connection.createStatement()) {
				final var dialect = DialectResolver.getInstance().getDialect(connection);
				System.out.println("MariaDB sequence batch verification: " + connection.getMetaData().getDatabaseProductVersion()
						+ "; JDBC " + connection.getMetaData().getDriverVersion());
				statement.execute("CREATE DATABASE " + PREFIX.substring(0,PREFIX.length()-1));
				statement.execute("SET SESSION max_recursive_iterations=0");
				statement.execute("CREATE SEQUENCE " + PREFIX + "`select``sequence` START WITH 3 INCREMENT BY 4 NOCACHE");
				final var sequence = sequence("select`sequence");
				assertTrue(raw(connection,dialect,sequence,0).isEmpty());
				assertTrue(raw(connection,dialect,sequence,-1).isEmpty());
				assertEquals(List.of(BigInteger.valueOf(3)),raw(connection,dialect,sequence,1));
				assertArithmetic(raw(connection,dialect,sequence,1001),7,4,1001);
				final var counts = new ArrayList<Integer>();
				final int[] queries = {0};
				try (var generator = new SequenceGenerator(counting(connection,queries,counts),dialect,sequence)) {
					assertTrue(generator.get(0).isEmpty()); assertEquals(0,queries[0]);
					assertArithmetic(numbers(generator.get(2501)),4011,4,2501);
					assertEquals(List.of(1000,1000,501),counts);
					assertEquals(3,queries[0]);
				}
				statement.execute("CREATE SEQUENCE " + PREFIX + "getter START WITH 20 INCREMENT BY 2 NOCACHE");
				try (var getter = new SequenceGetter(connection,dialect,sequence("getter"),7)) {
					for (int i=0; i<20; i++) assertEquals(20L+2*i,getter.get(Long.class));
				}
				statement.execute("CREATE SEQUENCE " + PREFIX + "descending START WITH 10 INCREMENT BY -3 MINVALUE 1 MAXVALUE 10 NOCACHE");
				try (var generator = new SequenceValueGenerator(connection,dialect,sequence("descending"))) {
					assertArithmetic(numbers(generator.generateValues(4)),10,-3,4);
					assertThrows(SQLException.class, () -> generator.generateValues(1));
				}
				statement.execute("CREATE SEQUENCE " + PREFIX + "cycling START WITH 7 INCREMENT BY 3 MINVALUE 1 MAXVALUE 7 CYCLE NOCACHE");
				assertEquals(List.of(BigInteger.valueOf(7),BigInteger.ONE,BigInteger.valueOf(4),BigInteger.valueOf(7),BigInteger.ONE),
						raw(connection,dialect,sequence("cycling"),5));
				statement.execute("CREATE SEQUENCE " + PREFIX + "cycling_down START WITH 1 INCREMENT BY -3 MINVALUE 1 MAXVALUE 10 CYCLE NOCACHE");
				assertEquals(List.of(BigInteger.ONE,BigInteger.TEN,BigInteger.valueOf(7),BigInteger.valueOf(4),BigInteger.ONE),
						raw(connection,dialect,sequence("cycling_down"),5));
				statement.execute("CREATE SEQUENCE " + PREFIX + "exhausting START WITH 1 MINVALUE 1 MAXVALUE 3 NOCACHE");
				assertThrows(SQLException.class, () -> raw(connection,dialect,sequence("exhausting"),4));
				assertThrows(SQLException.class, () -> raw(connection,dialect,sequence("exhausting"),1));
				assertThrows(SQLException.class, () -> raw(connection,dialect,sequence("missing"),1));
				statement.execute("CREATE SEQUENCE " + PREFIX + "large_number START WITH 9223372036854775804 MAXVALUE 9223372036854775806 NOCACHE");
				assertEquals(List.of(new BigInteger("9223372036854775804"),new BigInteger("9223372036854775805")),
						raw(connection,dialect,sequence("large_number"),2));
				if (version.equals("11.8") || version.equals("12.1")) {
					statement.execute("CREATE SEQUENCE " + PREFIX + "unsigned_number AS BIGINT UNSIGNED START WITH 9223372036854775810 NOCACHE");
					try (var generator = new SequenceValueGenerator(connection,dialect,sequence("unsigned_number"))) {
						assertEquals(List.of(new BigInteger("9223372036854775810"),new BigInteger("9223372036854775811")),
								numbers(generator.generateValues(2)));
					}
				}
				statement.execute("CREATE SEQUENCE " + PREFIX + "rolled_back START WITH 100 INCREMENT BY 2 NOCACHE");
				connection.setAutoCommit(false);
				try {
					assertArithmetic(raw(connection,dialect,sequence("rolled_back"),2),100,2,2);
					connection.rollback();
					assertArithmetic(raw(connection,dialect,sequence("rolled_back"),1),104,2,1);
				} finally { connection.rollback(); connection.setAutoCommit(true); }
				statement.execute("CREATE USER limited@'%' IDENTIFIED BY 'sequence-test-only'");
				statement.execute("GRANT SELECT ON " + PREFIX + "rolled_back TO limited@'%'");
				try (var limited = connect(db,"limited","sequence-test-only")) {
					assertThrows(SQLException.class, () -> raw(limited,dialect,sequence("rolled_back"),2));
					statement.execute("GRANT INSERT ON " + PREFIX + "rolled_back TO limited@'%'");
					assertArithmetic(raw(limited,dialect,sequence("rolled_back"),2),106,2,2);
				}
				statement.execute("SET SESSION sql_mode='NO_BACKSLASH_ESCAPES'");
				assertArithmetic(raw(connection,dialect,sequence("rolled_back"),1),110,2,1);
				statement.execute("CREATE SEQUENCE " + PREFIX + "concurrent_seq START WITH 1 INCREMENT BY 5 CACHE 16");
				final var start = new CountDownLatch(1);
				try (var executor = Executors.newFixedThreadPool(2)) {
					final var tasks = new ArrayList<java.util.concurrent.Future<List<BigInteger>>>();
					for (int i=0; i<2; i++) tasks.add(executor.submit(() -> {
						try (var independent = connect(db,"root",db.getPassword());
								var generator = new SequenceValueGenerator(independent,dialect,sequence("concurrent_seq"))) {
							start.await();
							return numbers(generator.generateValues(1200));
						}
					}));
					start.countDown();
					final var values = new ArrayList<BigInteger>();
					for (final var task : tasks) {
						final var batch = task.get(30,TimeUnit.SECONDS); assertEquals(1200,batch.size()); values.addAll(batch);
					}
					assertEquals(2400,new HashSet<>(values).size());
					assertTrue(values.stream().allMatch(n -> n.subtract(BigInteger.ONE).mod(BigInteger.valueOf(5)).signum()==0));
				}
			}
		}
	}

	private static Sequence sequence(final String name) {
		// Deliberately different from server metadata: the query must not extrapolate it.
		return new Sequence(name).setSchemaName(SCHEMA).setIncrementBy(999);
	}

	private static List<BigInteger> raw(final Connection c, final Dialect dialect, final Sequence sequence, final int count) throws SQLException {
		final var node = dialect.createSqlFactoryRegistry().createSqlNodes(sequence,SqlType.SEQUENCE_NEXT_VALUES).getFirst();
		final var parameters = node.eval(Map.of("context",count),SqlEvaluationOptions.of(dialect));
		try (var statement = parameters.createStatement(c)) {
			parameters.setBind(statement);
			final var values = new ArrayList<BigInteger>();
			try (var rows = statement.executeQuery()) { while (rows.next()) values.add(rows.getBigDecimal(1).toBigIntegerExact()); }
			return values;
		}
	}

	private static List<BigInteger> numbers(final List<Object> values) {
		return values.stream().map(v -> new java.math.BigDecimal(v.toString()).toBigIntegerExact()).toList();
	}

	private static void assertArithmetic(final List<BigInteger> values, final long start, final long step, final int count) {
		assertEquals(count,values.size());
		for (int i=0; i<count; i++) assertEquals(BigInteger.valueOf(start+step*i),values.get(i));
	}

	private static Connection counting(final Connection connection, final int[] queries, final List<Integer> counts) {
		return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),new Class<?>[] {Connection.class},(p,m,args) -> {
			final var value = invoke(connection,m,args);
			if (!m.getName().equals("prepareStatement")) return value;
			return Proxy.newProxyInstance(PreparedStatement.class.getClassLoader(),new Class<?>[] {PreparedStatement.class},(sp,sm,sa) -> {
				if (sm.getName().equals("setInt") && sa[0].equals(1)) counts.add((Integer)sa[1]);
				if (sm.getName().equals("executeQuery")) queries[0]++;
				return invoke(value,sm,sa);
			});
		});
	}

	private static Object invoke(final Object target, final Method method, final Object[] args) throws Throwable {
		try { return method.invoke(target,args); } catch (final InvocationTargetException e) { throw e.getCause(); }
	}

	private static Connection connect(final MariaDBContainer db, final String user, final String password) throws SQLException {
		final var source = new MariaDbDataSource(); source.setUrl(db.getJdbcUrl().replace("/"+db.getDatabaseName(),"/"));
		source.setUser(user); source.setPassword(password); return source.getConnection();
	}
}
