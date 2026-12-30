/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb;

import java.util.function.Supplier;
import dev.sqlapp.data.db.dialect.Dialect;

/** MariaDB 10.6.1 atomic DDL boundary. */
public class Mariadb10_61 extends Mariadb10_50 {
	private static final long serialVersionUID = 1L;
	protected Mariadb10_61(final Supplier<Dialect> next) { super(next); }
}
