/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.client;

class BulkInputHsqlTest extends BulkInputH2Test {
	@Override
	TestDatabase open() throws Exception {
		return TestDatabase.hsql();
	}

	@Override
	ImportRoute insertRoute() {
		return ImportRoute.BULK_INSERT;
	}
}
