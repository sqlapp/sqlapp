/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.informix;

/** Informix 15.0 Transform in a disposable container. */
class Informix150TransformIntegrationTest extends InformixTransformIntegrationSupport {
	@Override
	protected String image() {
		return "icr.io/informix/informix-developer-database:15.0.1.0.3";
	}
}
