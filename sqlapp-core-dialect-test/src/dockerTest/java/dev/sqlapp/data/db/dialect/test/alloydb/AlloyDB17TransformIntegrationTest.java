/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.alloydb;

class AlloyDB17TransformIntegrationTest extends AlloyDBTransformIntegrationSupport {
	@Override
	protected String image() {
		return "google/alloydbomni:17.9.0";
	}
}
