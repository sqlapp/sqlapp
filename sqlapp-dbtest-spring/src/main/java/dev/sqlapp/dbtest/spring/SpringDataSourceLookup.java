/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.dbtest.spring;

import java.util.Arrays;
import java.util.Optional;

import javax.sql.DataSource;

import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.platform.commons.support.AnnotationSupport;
import org.springframework.beans.factory.NoUniqueBeanDefinitionException;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.junit.jupiter.SpringExtension;

import dev.sqlapp.dbtest.DbTestException;
import dev.sqlapp.dbtest.spi.DataSourceLookup;

/** Uses the {@code DataSource} bean of the application context of a Spring test. */
public final class SpringDataSourceLookup implements DataSourceLookup {

	@Override
	public Optional<DataSource> find(final ExtensionContext context, final String name) {
		if (!isSpringTest(context)) {
			return Optional.empty();
		}
		final ApplicationContext beans = SpringExtension.getApplicationContext(context);
		if (!name.isEmpty()) {
			return beans.containsBean(name) && beans.isTypeMatch(name, DataSource.class)
					? Optional.of(beans.getBean(name, DataSource.class))
					: Optional.empty();
		}
		try {
			return Optional.ofNullable(beans.getBeanProvider(DataSource.class).getIfAvailable());
		} catch (final NoUniqueBeanDefinitionException e) {
			throw new DbTestException("Several DataSource beans and none is primary: " + e.getBeanNamesFound()
					+ "; choose one with the dataSource attribute of the annotation", e);
		}
	}

	/**
	 * Asking the extension for a context would try to create one, so a test without
	 * Spring is recognized first. Nested classes inherit the extensions.
	 */
	private static boolean isSpringTest(final ExtensionContext context) {
		for (Class<?> type = context.getRequiredTestClass(); type != null; type = type.getEnclosingClass()) {
			if (AnnotationSupport.findRepeatableAnnotations(type, ExtendWith.class).stream()
					.flatMap(extendWith -> Arrays.stream(extendWith.value())).anyMatch(SpringExtension.class::equals)
					|| !AnnotationSupport
							.findAnnotatedFields(type, RegisterExtension.class,
									field -> SpringExtension.class.isAssignableFrom(field.getType()))
							.isEmpty()) {
				return true;
			}
		}
		return false;
	}
}
