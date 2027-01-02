/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.dbtest;

import java.lang.annotation.Annotation;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.ServiceLoader;
import java.util.function.Function;

import javax.sql.DataSource;

import org.junit.jupiter.api.extension.AfterTestExecutionCallback;
import org.junit.jupiter.api.extension.BeforeTestExecutionCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.platform.commons.support.AnnotationSupport;
import org.junit.platform.commons.support.HierarchyTraversalMode;
import org.junit.platform.commons.support.ReflectionSupport;

import dev.sqlapp.dbtest.spi.DataSourceLookup;

/**
 * JUnit extension behind {@link DataSet} and {@link ExpectedDataSet}, which
 * register it.
 */
public final class DbTestExtension implements BeforeTestExecutionCallback, AfterTestExecutionCallback {

	@Override
	public void beforeTestExecution(final ExtensionContext context) {
		final Found<DataSet> found = find(context, DataSet.class);
		if (found != null) {
			final DataSet dataSet = found.annotation();
			dbTest(context, dataSet.dataSource(), found.declaringClass())
					.load(new LoadOptions(dataSet.strategy(), dataSet.syncCounters()), dataSet.value());
		}
	}

	@Override
	public void afterTestExecution(final ExtensionContext context) {
		if (context.getExecutionException().isPresent()) {
			return;
		}
		final Found<ExpectedDataSet> found = find(context, ExpectedDataSet.class);
		if (found != null) {
			final ExpectedDataSet expected = found.annotation();
			dbTest(context, expected.dataSource(), found.declaringClass()).assertMatches(expected.value());
		}
	}

	private record Found<A extends Annotation>(A annotation, Class<?> declaringClass) {
	}

	/** The annotation of the method, or of the nearest class, its superclasses and enclosing classes. */
	private static <A extends Annotation> Found<A> find(final ExtensionContext context, final Class<A> type) {
		final Method method = context.getRequiredTestMethod();
		final A onMethod = AnnotationSupport.findAnnotation(method, type).orElse(null);
		if (onMethod != null) {
			return new Found<>(onMethod, method.getDeclaringClass());
		}
		for (Class<?> outer = context.getRequiredTestClass(); outer != null; outer = outer.getEnclosingClass()) {
			final A onClass = AnnotationSupport.findAnnotation(outer, type).orElse(null);
			if (onClass != null) {
				Class<?> declaring = outer;
				while (declaring.getSuperclass() != null && !declaring.isAnnotationPresent(type)) {
					declaring = declaring.getSuperclass();
				}
				while (declaring.getSuperclass() != null && declaring.getDeclaredAnnotation(type) == null
						&& declaring.getSuperclass().isAnnotationPresent(type)) {
					declaring = declaring.getSuperclass();
				}
				return new Found<>(onClass, declaring == Object.class ? outer : declaring);
			}
		}
		return null;
	}

	private static DbTest dbTest(final ExtensionContext context, final String name, final Class<?> base) {
		return DbTest.of(dataSource(context, name)).relativeTo(base);
	}

	private static DataSource dataSource(final ExtensionContext context, final String name) {
		for (final DataSourceLookup lookup : ServiceLoader.load(DataSourceLookup.class)) {
			final Optional<DataSource> found = lookup.find(context, name);
			if (found.isPresent()) {
				return found.get();
			}
		}
		return fromFields(context, name);
	}

	private static DataSource fromFields(final ExtensionContext context, final String name) {
		final List<String> names = new ArrayList<>();
		final List<DataSource> found = new ArrayList<>();
		// The innermost instance comes last; an outer one is used only without a match there.
		for (final Object instance : context.getRequiredTestInstances().getAllInstances().reversed()) {
			for (final Field field : ReflectionSupport.findFields(instance.getClass(),
					field -> DataSource.class.isAssignableFrom(field.getType()),
					HierarchyTraversalMode.BOTTOM_UP)) {
				if (!name.isEmpty() && !name.equals(field.getName())) {
					continue;
				}
				final DataSource value = read(field, instance);
				if (value != null && found.stream().noneMatch(other -> other == value)) {
					found.add(value);
					names.add(field.getName());
				}
			}
			if (!found.isEmpty()) {
				break;
			}
		}
		final String testClass = context.getRequiredTestClass().getName();
		if (found.isEmpty()) {
			throw new DbTestException(name.isEmpty()
					? "No DataSource for " + testClass
							+ ": add a field of type javax.sql.DataSource that is set before the test method runs,"
							+ " or sqlapp-dbtest-spring to use the one of a Spring context"
					: "No DataSource field " + name + " with a value in " + testClass);
		}
		if (found.size() > 1) {
			throw new DbTestException("Several DataSource fields in " + testClass + ": " + names
					+ "; choose one with the dataSource attribute of the annotation");
		}
		return found.getFirst();
	}

	private static DataSource read(final Field field, final Object instance) {
		final Function<Object, Object> reader = target -> ReflectionSupport.tryToReadFieldValue(field, target)
				.getOrThrow(e -> new DbTestException("Cannot read the DataSource field " + field.getName(), e));
		return (DataSource) reader.apply(Modifier.isStatic(field.getModifiers()) ? null : instance);
	}
}
