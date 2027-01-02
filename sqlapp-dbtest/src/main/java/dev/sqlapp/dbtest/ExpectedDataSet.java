/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.dbtest;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import org.junit.jupiter.api.extension.ExtendWith;

/**
 * Compares tables with data set files after the test method, before every
 * {@code @AfterEach} method. Nothing is compared when the test itself failed. An
 * annotation on the method replaces the one on the class.
 */
@Documented
@Inherited
@Retention(RetentionPolicy.RUNTIME)
@Target({ ElementType.TYPE, ElementType.METHOD })
@ExtendWith(DbTestExtension.class)
public @interface ExpectedDataSet {

	/**
	 * YAML, JSON, CSV or Excel files on the classpath, looked up relative to the test class and
	 * then from the root. Tables and columns that they do not name are not compared.
	 */
	String[] value();

	/**
	 * Name of the {@code DataSource} field of the test class, or of the Spring bean with
	 * {@code sqlapp-dbtest-spring}. Needed only when there are several.
	 */
	String dataSource() default "";
}
