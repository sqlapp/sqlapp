/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.metadata;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.opengauss.OpenGaussSqlCompatibility;
import dev.sqlapp.data.db.dialect.opengauss.resolver.OpenGaussDialectResolver;

/** The source forms below are the ones gs_package holds on openGauss 7.0. */
class OpenGaussPackageSourcesTest {
	private final dev.sqlapp.data.db.dialect.opengauss.OpenGauss dialect = OpenGaussDialectResolver.dialect(7, 0, 0, OpenGaussSqlCompatibility.A);

	@Test
	void rebuildsTheSpecificationWithItsRights() {
		assertEquals("""
				CREATE OR REPLACE PACKAGE s.pk AUTHID CURRENT_USER IS
				  g_count int := 1;
				  FUNCTION add_one(x int) RETURN int;
				END pk;""", OpenGaussPackageSources.specification(dialect, "s", "pk", false, """
				 PACKAGE  DECLARE  g_count int := 1;
				  FUNCTION add_one(x int) RETURN int;
				END \
				"""));
		assertTrue(OpenGaussPackageSources
				.specification(dialect, "s", "SpecOnly", true, " PACKAGE  DECLARE  c_max CONSTANT int := 10;\nEND ")
				.matches("(?s)CREATE OR REPLACE PACKAGE s\\.\"SpecOnly\" AUTHID DEFINER IS\n.*\nEND \"SpecOnly\";"));
	}

	@Test
	void rebuildsTheBodyWithAndWithoutInitialization() {
		String declarations = """
				 PACKAGE  DECLARE  l_hidden int := 5;
				  FUNCTION add_one(x int) RETURN int IS
				  BEGIN
				    RETURN x + g_count;
				  END;

				END
				""";
		assertEquals("""
				CREATE OR REPLACE PACKAGE BODY s.pk IS
				  l_hidden int := 5;
				  FUNCTION add_one(x int) RETURN int IS
				  BEGIN
				    RETURN x + g_count;
				  END;
				BEGIN
				  g_count := 2;
				END pk;""", OpenGaussPackageSources.body(dialect, "s", "pk", declarations,
				" INSTANTIATION \nBEGIN\n  g_count := 2;\nEND\n"));
		assertTrue(OpenGaussPackageSources.body(dialect, "s", "pk", declarations, null)
				.endsWith("    RETURN x + g_count;\n  END;\nEND pk;"));
	}

	@Test
	void refusesAnUnrecognizedSourceForm() {
		var failure = assertThrows(IllegalStateException.class,
				() -> OpenGaussPackageSources.specification(dialect, "s", "pk", false, "IS x int; END pk;"));
		assertTrue(failure.getMessage().contains("pk"), failure.getMessage());
		assertThrows(IllegalStateException.class,
				() -> OpenGaussPackageSources.body(dialect, "s", "pk", " PACKAGE  DECLARE  x int;\nEND ", "BEGIN NULL; END"));
	}

	@Test
	void policiesComeFromPgRlspolicyWithoutWithCheck() {
		assertTrue(OpenGaussPolicyReader.SQL.contains("pg_catalog.pg_rlspolicy"));
		assertTrue(OpenGaussPolicyReader.SQL.contains("CREATE ROW LEVEL SECURITY POLICY"));
		assertFalse(OpenGaussPolicyReader.SQL.contains("polwithcheck"));
	}
}
