/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.aurora.postgres;

class AuroraPostgres17TransformIntegrationTest extends AuroraPostgresTransformIntegrationSupport {
	@Override
	protected String image() {
		return "postgres:17.9";
	}
}
