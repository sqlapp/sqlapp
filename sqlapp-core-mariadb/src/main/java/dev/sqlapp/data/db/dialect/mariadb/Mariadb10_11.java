/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb;

import java.util.function.Supplier;
import dev.sqlapp.data.db.dialect.Dialect;

/** MariaDB 10.1.1 adds SET DEFAULT ROLE and mysql.user.default_role. */
public class Mariadb10_11 extends Mariadb10_05 {
	private static final long serialVersionUID = 1L;

	protected Mariadb10_11(final Supplier<Dialect> nextVersionDialectSupplier) {
		super(nextVersionDialectSupplier);
	}
}
