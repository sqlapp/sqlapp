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

package dev.sqlapp.jdbc.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.StringWriter;
import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.schemas.DbCommonObject;

/** Audit roles in Java schema declarations: runtime policy, not structure. */
class AuditDeclarationTest {

	@DbTable("employee")
	public static class Employee {
		@DbId
		public Long id;
		@DbColumn(length = 100)
		public String name;
		@DbColumn(scale = 6)
		public LocalDateTime createdAt;
		@DbColumn(scale = 6)
		public LocalDateTime updatedAt;
		@DbColumn(length = 100)
		public String updatedBy;
	}

	@DbTable("employee")
	public static class AnnotatedEmployee {
		@DbId
		public Long id;
		@DbColumn(length = 100)
		public String name;
		@DbCreatedAt(source = AuditSource.DATABASE)
		@DbColumn(scale = 6)
		public LocalDateTime createdAt;
		@DbUpdatedAt
		@DbColumn(scale = 6)
		public LocalDateTime updatedAt;
		@DbUpdatedBy
		@DbColumn(length = 100)
		public String updatedBy;
	}

	@DbTable("employee")
	public static class CombinedRoles {
		@DbId
		public Long id;
		@DbCreatedAt
		@DbUpdatedAt
		public LocalDateTime createdAt;
	}

	private static String xml(final DbCommonObject<?> object) {
		try {
			final StringWriter writer = new StringWriter();
			object.writeXml(writer);
			return writer.toString();
		} catch (final Exception e) {
			throw new AssertionError(e);
		}
	}

	@Test
	void auditRolesChangeNeitherTheFingerprintNorTheSchema() {
		final SchemaDeclaration plain = SchemaDeclaration.builder().declare(EntityMapping.of(Employee.class)).build();
		final SchemaDeclaration audited = SchemaDeclaration.builder().declare(EntityMapping.of(Employee.class)
				.createdAt("createdAt", AuditSource.DATABASE).updatedAt("updatedAt").updatedBy("updatedBy")).build();
		assertEquals(plain.structuralFingerprint(), audited.structuralFingerprint());
		assertEquals(xml(plain.compile().candidate()), xml(audited.compile().candidate()));
	}

	@Test
	void annotationsAndMappingsCompileTheSameColumns() {
		final String annotated = xml(
				SchemaDeclaration.builder().declare(AnnotatedEmployee.class).build().compile().candidate());
		final String plain = xml(SchemaDeclaration.builder().declare(Employee.class).build().compile().candidate());
		assertEquals(plain, annotated);
	}

	@Test
	void databaseValuesAreReported() {
		final List<SchemaDeclarationResult.Note> notes = SchemaDeclaration.builder().declare(AnnotatedEmployee.class)
				.build().compile().notes().stream()
				.filter(n -> n.code() == SchemaDeclarationResult.Code.DATABASE_AUDIT_VALUE).toList();
		assertEquals(1, notes.size(), notes.toString());
		assertTrue(notes.get(0).object().endsWith(".createdAt"), notes.toString());
		assertTrue(notes.get(0).message().contains("default or trigger"), notes.toString());
	}

	@Test
	void combinedRolesFail() {
		final SchemaDeclarationException e = assertThrows(SchemaDeclarationException.class,
				() -> SchemaDeclaration.builder().declare(CombinedRoles.class).build().compile());
		assertTrue(e.getMessage().contains("combines the audit roles"), e.getMessage());
	}
}
