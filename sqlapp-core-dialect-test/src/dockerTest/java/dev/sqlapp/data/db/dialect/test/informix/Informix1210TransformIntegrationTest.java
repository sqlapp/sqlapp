/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.informix;

/** Informix 12.10 Transform in a disposable container. */
class Informix1210TransformIntegrationTest extends InformixTransformIntegrationSupport {
	@Override
	protected String image() {
		return "ibmcom/informix-developer-database:12.10.FC12W1DE";
	}
}
