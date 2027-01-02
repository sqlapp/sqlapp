/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.dbtest.spi;

import java.util.Optional;

import javax.sql.DataSource;

import org.junit.jupiter.api.extension.ExtensionContext;

/**
 * Finds the {@code DataSource} of a JUnit test outside its fields, for example in
 * an application context. Implementations are found with
 * {@link java.util.ServiceLoader} and are asked before the fields of the test class.
 */
public interface DataSourceLookup {

	/**
	 * @param context the context of the test method
	 * @param name    the name given in the annotation, or an empty string
	 * @return empty when this lookup does not apply to the test or has no such
	 *         {@code DataSource}
	 * @throws dev.sqlapp.dbtest.DbTestException when several fit and none is preferred
	 */
	Optional<DataSource> find(ExtensionContext context, String name);
}
