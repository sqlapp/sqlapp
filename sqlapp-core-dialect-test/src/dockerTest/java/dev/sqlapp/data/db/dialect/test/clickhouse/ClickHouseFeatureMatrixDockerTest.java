/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.clickhouse;

import static org.junit.jupiter.api.Assertions.*;
import java.sql.DriverManager;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.DialectResolver;

/** Every target is owned by the disposable ClickHouse test harness. */
class ClickHouseFeatureMatrixDockerTest extends ClickHouseDockerTestSupport {
	@Test
	void readsNodeServerSettingsOnOldestAndNewest() throws Exception {
		for (String url : new String[] { sourceUrl(), peerUrl() }) {
			try (var connection = DriverManager.getConnection(url, "default", "")) {
				var dialect = DialectResolver.getInstance().getDialect(connection);
				var reader = dialect.getCatalogReader().getSettingReader();
				reader.setObjectName("max_connections");
				var settings = reader.getAllFull(connection);
				assertEquals(1, settings.size());
				assertEquals("max_connections", settings.getFirst().getName());
				assertNotNull(settings.getFirst().getValue());
				assertEquals("system.server_settings", settings.getFirst().getSpecifics().get("clickhouse.source"));
			}
		}
	}
}
