/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.informix;

/** Informix 14.10 Transform in a disposable container. */
class Informix1410TransformIntegrationTest extends InformixTransformIntegrationSupport {
	@Override
	protected String image() {
		return "icr.io/informix/informix-developer-database:14.10.FC9W1DE";
	}
}
