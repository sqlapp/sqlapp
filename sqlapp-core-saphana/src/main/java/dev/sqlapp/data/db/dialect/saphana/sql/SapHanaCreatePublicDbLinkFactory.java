/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.saphana.sql;

import dev.sqlapp.data.db.dialect.saphana.util.SapHanaSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractCreateNamedObjectFactory;
import dev.sqlapp.data.schemas.PublicDbLink;

/**
 * {@code CREATE REMOTE SOURCE}. The driver class name is the adapter and the
 * data source is the configuration.
 */
public class SapHanaCreatePublicDbLinkFactory extends AbstractCreateNamedObjectFactory<PublicDbLink, SapHanaSqlBuilder> {
	@Override
	protected void addCreateObject(final PublicDbLink source, final SapHanaSqlBuilder builder) {
		if (isBlank(source.getDriverClassName()) || isBlank(source.getDataSource()))
			throw new IllegalArgumentException(
					"SAP HANA remote source requires driverClassName (adapter) and dataSource (configuration): "
							+ source.getName());
		final String location = source.getSpecifics().get("LOCATION");
		if (!isBlank(location) && !"indexserver".equalsIgnoreCase(location))
			throw new IllegalArgumentException(
					"SAP HANA remote source on a data provisioning agent requires explicit DDL: " + source.getName());
		builder._add("CREATE REMOTE SOURCE ").name(source.getName())._add(" ADAPTER ").name(source.getDriverClassName());
		builder._add(" CONFIGURATION ")._add(SapHanaCreateEventFactory.literal(source.getDataSource()));
		addCredential(source, builder);
	}

	private static void addCredential(final PublicDbLink source, final SapHanaSqlBuilder builder) {
		final String type = source.getSpecifics().get("CREDENTIAL_TYPE");
		if (isBlank(type) && isBlank(source.getUserId()) && source.getPassword() == null)
			return;
		if (!isBlank(type) && !"PASSWORD".equalsIgnoreCase(type))
			throw new IllegalArgumentException(
					"SAP HANA remote source credential type " + type + " requires explicit DDL: " + source.getName());
		if (isBlank(source.getUserId()) || source.getPassword() == null || source.isPasswordEncrypted())
			throw new IllegalArgumentException("SAP HANA remote source " + source.getName()
					+ " has a technical user. Set userId and a plaintext password, which metadata does not contain,"
					+ " or remove specifics CREDENTIAL_TYPE to create it without credentials");
		builder._add(" WITH CREDENTIAL TYPE 'PASSWORD' USING ")._add(SapHanaCreateEventFactory.literal(
				"user=" + quote(source.getUserId()) + ";password=" + quote(source.getPassword())));
	}

	private static String quote(final String value) {
		return "\"" + value.replace("\"", "\"\"") + "\"";
	}

	private static boolean isBlank(final String value) {
		return value == null || value.isBlank();
	}
}
