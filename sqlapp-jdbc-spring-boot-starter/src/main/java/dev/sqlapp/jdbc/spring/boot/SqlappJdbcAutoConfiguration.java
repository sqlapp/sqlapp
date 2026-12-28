/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.spring.boot;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;

import javax.sql.DataSource;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnSingleCandidate;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.annotation.Bean;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;

import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.DbCommonObject;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaCollection;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.jdbc.client.SqlappJdbcClient;
import dev.sqlapp.jdbc.spring.SqlappJdbcSpring;

/**
 * Creates a {@link SqlappJdbcClient} that takes part in Spring transactions.
 * <p>
 * It backs off when the application defines a client, and when the DataSource
 * is ambiguous: with several DataSources, mark one as primary or define the
 * clients with {@link SqlappJdbcSpring#builder(DataSource)}. Startup discovers
 * table metadata when entities are configured without an explicit Schema.
 * SQL-only clients and clients with explicit Schema do not connect at startup.
 * No DDL is run.
 * </p>
 */
@AutoConfiguration(after = DataSourceAutoConfiguration.class)
@ConditionalOnSingleCandidate(DataSource.class)
@ConditionalOnProperty(prefix = "sqlapp.jdbc", name = "enabled", matchIfMissing = true)
@EnableConfigurationProperties(SqlappJdbcProperties.class)
public class SqlappJdbcAutoConfiguration {

	@Bean
	@DependsOnDatabaseInitialization
	@ConditionalOnMissingBean
	SqlappJdbcClient sqlappJdbcClient(final DataSource dataSource, final SqlappJdbcProperties properties,
			final ResourceLoader resourceLoader, final ObjectProvider<SqlappJdbcClientCustomizer> customizers) {
		final SqlappJdbcClient.Builder builder = SqlappJdbcSpring.builder(dataSource);
		if (resourceLoader.getClassLoader() != null) {
			builder.resourceClassLoader(resourceLoader.getClassLoader());
		}
		if (properties.getResourceRoot() != null) {
			builder.resourceRoot(properties.getResourceRoot());
		}
		properties.getSchemaLocations().forEach(location -> addSchema(builder, location));
		builder.register(properties.getEntities().toArray(Class<?>[]::new));
		customizers.orderedStream().forEach(customizer -> customizer.customize(builder));
		return builder.build();
	}

	private static void addSchema(final SqlappJdbcClient.Builder builder, final Resource location) {
		final DbCommonObject<?> schema;
		try (InputStream stream = location.getInputStream()) {
			schema = SchemaUtils.readXml(stream);
		} catch (final IOException e) {
			throw new UncheckedIOException(
					"Cannot read the Schema XML " + location.getDescription() + " of sqlapp.jdbc.schema-locations", e);
		}
		if (schema instanceof final Catalog catalog) {
			builder.schema(catalog);
		} else if (schema instanceof final Schema single) {
			builder.schema(single);
		} else if (schema instanceof final SchemaCollection schemas) {
			schemas.forEach(builder::schema);
		} else {
			throw new IllegalArgumentException("The Schema XML " + location.getDescription()
					+ " of sqlapp.jdbc.schema-locations must hold a catalog, schemas or a schema");
		}
	}
}
