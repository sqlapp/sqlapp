/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-jdbc.
 *
 * sqlapp-jdbc is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-jdbc is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-jdbc.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.jdbc.client;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.jdbc.client.WriteEntities.Employee;

/**
 * Executed by {@code testWithoutBeanValidationProvider} with
 * jakarta.validation-api present but no Bean Validation provider on the runtime
 * classpath.
 */
class BeanValidationNoProviderTest {

	@TempDir
	Path root;

	@Test
	void defaultsReturnsAndFailsInOpenWhenProviderIsMissing() throws Exception {
		assertDoesNotThrow(() -> Class.forName("jakarta.validation.Validation"));

		final TestDatabase database = TestDatabase.h2();
		try {
			final Catalog catalog = WriteFixture.catalog();
			WriteFixture.create(database, SqlappJdbcClient.builder(database).build().dialect(), catalog);
			final SqlappJdbcClient jdbc = SqlappJdbcClient.builder(database).schema(catalog).register(Employee.class)
					.build();
			final Path csv = Files.writeString(root.resolve("emp.csv"), "code,name\nA,alpha\n", StandardCharsets.UTF_8);

			final ImportValueValidator validator = BeanValidation.defaults();
			final ImportException ex = assertThrows(ImportException.class, () -> jdbc.importFile(csv)
					.into(Employee.class).valueValidator(validator).validate(ImportOperation.INSERT));
			assertEquals(ImportException.Reason.UNSUPPORTED, ex.getReason());
		} finally {
			database.shutdown();
		}
	}
}
