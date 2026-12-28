/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.firebird;

/** Firebird 5.0 Transform in a disposable container. */
class Firebird50TransformIntegrationTest extends FirebirdTransformIntegrationSupport {
	@Override
	protected String tag() {
		return "v5.0";
	}
}
