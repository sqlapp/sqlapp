/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.jdbc.client;

class InsertNotExistsHsqlTest extends InsertNotExistsH2Test {
	@Override
	TestDatabase open() throws Exception {
		return TestDatabase.hsql();
	}
}
