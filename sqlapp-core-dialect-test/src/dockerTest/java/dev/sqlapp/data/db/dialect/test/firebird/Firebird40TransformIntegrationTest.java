/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.firebird;

/** Firebird 4.0 Transform in a disposable container. */
class Firebird40TransformIntegrationTest extends FirebirdTransformIntegrationSupport {
	@Override
	protected String tag() {
		return "v4.0";
	}
}
