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
 * Loads data set files before the test method, after every {@code @BeforeEach}
 * method. An annotation on the method replaces the one on the class.
 */
@Documented
@Inherited
@Retention(RetentionPolicy.RUNTIME)
@Target({ ElementType.TYPE, ElementType.METHOD })
@ExtendWith(DbTestExtension.class)
public @interface DataSet {

	/**
	 * YAML, JSON, CSV or Excel files on the classpath, looked up relative to the test class and
	 * then from the root. Several files are merged before anything runs.
	 */
	String[] value();

	LoadStrategy strategy() default LoadStrategy.CLEAN_INSERT;

	SyncCounters syncCounters() default SyncCounters.AUTO;

	/**
	 * Name of the {@code DataSource} field of the test class, or of the Spring bean with
	 * {@code sqlapp-dbtest-spring}. Needed only when there are several.
	 */
	String dataSource() default "";
}
