package dev.sqlapp.data.db.dialect.mysql;

import java.util.function.Supplier;
import dev.sqlapp.data.db.dialect.Dialect;

/** MySQL 8.0.3 atomic DDL and renamed InnoDB dictionary catalog boundary. */
public class MySql803 extends MySql801 {
	private static final long serialVersionUID = 1L;

	protected MySql803(Supplier<Dialect> nextVersionDialectSupplier) {
		super(nextVersionDialectSupplier);
	}
}
