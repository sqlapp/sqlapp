/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.jdbcclient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.ContainerLaunchException;
import org.testcontainers.db2.Db2Container;

import com.sqlapp.jdbc.client.ImportException;
import com.sqlapp.jdbc.client.ImportResult;
import com.sqlapp.jdbc.client.ImportRoute;
import com.sqlapp.jdbc.client.StagingMode;
import com.sqlapp.data.db.dialect.test.ReusableTestcontainers;

class SqlappJdbcDb2Test extends FileImportServerTest {

	private static final String CREATE_TABLESPACE = "CREATE USER TEMPORARY TABLESPACE JC_USERTEMP MANAGED BY AUTOMATIC STORAGE";
	private static final String IMAGE = "icr.io/db2_community/db2:11.5.8.0";

	@BeforeAll
	void startContainer() throws Exception {
		start(new SqlReadyDb2Container(IMAGE, ReusableTestcontainers.isReuseEnabled()));
		try {
			ddl(CREATE_TABLESPACE);
		} catch (final SQLException e) {
			// A reused container has it.
			if (!"42710".equals(e.getSQLState())) {
				throw e;
			}
		}
	}

	/** Rancher Desktop can miss the image's one-shot setup-complete log line. */
	private static final class SqlReadyDb2Container extends Db2Container {
		private SqlReadyDb2Container(final String image, final boolean reuse) {
			super(image);
			acceptLicense();
			withReuse(reuse);
		}

		@Override
		protected void waitUntilContainerStarted() {
			DriverManager.setLoginTimeout(2);
			final long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(10);
			SQLException lastException = null;
			while (System.nanoTime() < deadline) {
				try (Connection connection = DriverManager.getConnection(getJdbcUrl(), getUsername(), getPassword());
						Statement statement = connection.createStatement();
						ResultSet resultSet = statement.executeQuery("SELECT 1 FROM SYSIBM.SYSDUMMY1")) {
					if (resultSet.next()) {
						return;
					}
				} catch (final SQLException e) {
					lastException = e;
				}
				try {
					Thread.sleep(1000L);
				} catch (final InterruptedException e) {
					Thread.currentThread().interrupt();
					throw new ContainerLaunchException("Interrupted while waiting for Db2 readiness.", e);
				}
			}
			throw new ContainerLaunchException("Db2 did not accept JDBC connections within 10 minutes.", lastException);
		}
	}

	@Override
	ImportRoute defaultRoute() {
		return ImportRoute.STAGING;
	}

	@Override
	boolean directLoad() {
		return false;
	}

	@Override
	boolean ignoresCase() {
		return false;
	}

	/** A new database has no tablespace for declared temporary tables. */
	@Test
	void importWithoutAUserTemporaryTablespace() throws Exception {
		ddl("DROP TABLESPACE JC_USERTEMP");
		try {
			final var settings = importing(client, "code,name\nFZ1,a\n").matchKey("code");
			final ImportResult result = settings.merge();
			assertEquals(ImportRoute.JDBC_BATCH, result.getRoute());
			assertTrue(result.getDiagnostics().toString().contains("USER TEMPORARY"),
					result.getDiagnostics().toString());
			final ImportException e = assertThrows(ImportException.class, () -> importing(client, "code,name\nFZ1,b\n")
					.matchKey("code").staging(StagingMode.REQUIRED).merge());
			assertEquals(ImportException.Reason.UNSUPPORTED, e.getReason());
			assertEquals("a", find("FZ1").name);
		} finally {
			ddl(CREATE_TABLESPACE);
		}
	}

	@Override
	String truncate() {
		return super.truncate() + " IMMEDIATE";
	}
}
