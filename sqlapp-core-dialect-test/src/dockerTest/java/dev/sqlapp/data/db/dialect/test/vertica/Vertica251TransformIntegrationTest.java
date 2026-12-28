/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.vertica;

/** Vertica 25.1 Transform in a disposable container. */
class Vertica251TransformIntegrationTest extends VerticaTransformIntegrationSupport {
	@Override
	protected String image() {
		return "ratiopbc/vertica-ce:v25.1.0-0";
	}
}
