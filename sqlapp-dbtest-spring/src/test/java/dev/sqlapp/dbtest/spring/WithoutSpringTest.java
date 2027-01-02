/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.dbtest.spring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import dev.sqlapp.dbtest.DataSet;
import dev.sqlapp.dbtest.spi.TransactionParticipant;
import dev.sqlapp.dbtest.spi.TransactionParticipant.Participation;

class WithoutSpringTest {

	final DataSource dataSource = TestDatabase.create();

	@Test
	@DataSet("users.yml")
	void aTestWithoutSpringUsesItsField() {
		assertEquals("Satoh,Suzuki", TestDatabase.committed(dataSource));
	}

	@Test
	void joinsWithoutJpaOnTheClasspath() throws Exception {
		final String own = "dev.sqlapp.dbtest.spring.";
		final var loader = new ClassLoader(getClass().getClassLoader()) {
			@Override
			protected Class<?> loadClass(final String name, final boolean resolve) throws ClassNotFoundException {
				if (name.startsWith("jakarta.persistence.") || name.startsWith("org.springframework.orm.")) {
					throw new ClassNotFoundException(name);
				}
				if (!name.startsWith(own)) {
					return super.loadClass(name, resolve);
				}
				final Class<?> loaded = findLoadedClass(name);
				if (loaded != null) {
					return loaded;
				}
				try (var in = getResourceAsStream(name.replace('.', '/') + ".class")) {
					final byte[] bytes = in.readAllBytes();
					return defineClass(name, bytes, 0, bytes.length);
				} catch (final IOException e) {
					throw new ClassNotFoundException(name, e);
				}
			}
		};
		assertThrows(ClassNotFoundException.class, () -> loader.loadClass("jakarta.persistence.EntityManager"));
		final var participant = (TransactionParticipant) loader.loadClass(own + "SpringTransactionParticipant")
				.getConstructor().newInstance();
		assertTrue(participant.join(dataSource).isEmpty());
		new TransactionTemplate(new DataSourceTransactionManager(dataSource)).executeWithoutResult(status -> {
			try (Participation joined = participant.join(dataSource).orElseThrow()) {
				joined.flush();
				joined.clear();
				assertTrue(participant.join(TestDatabase.create()).isEmpty());
			} catch (final java.sql.SQLException e) {
				throw new IllegalStateException(e);
			}
		});
	}
}
