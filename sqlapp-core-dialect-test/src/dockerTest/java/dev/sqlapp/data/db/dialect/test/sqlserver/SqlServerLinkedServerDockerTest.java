/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.sqlserver;

import static org.junit.jupiter.api.Assertions.*;
import java.io.StringReader;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.mssqlserver.MSSQLServerContainer;
import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports.Binding;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.sqlserver.sql.SqlServer2005DropPublicDbLinkFactory;
import dev.sqlapp.data.db.dialect.test.CountingJdbc;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.PublicDbLink;
import dev.sqlapp.data.schemas.SchemaUtils;

/** Local linked-server catalog entries only: no remote query or connectivity test. */
class SqlServerLinkedServerDockerTest {
	private static final String NAME = "link';].名";
	private static String n(String text) { return "N'" + text.replace("'", "''") + "'"; }

	@ParameterizedTest
	@ValueSource(strings = {"2017-latest", "2025-latest"})
	void metadataDoesNotDuplicateMappingsAndDropRequiresExplicitPolicy(String version) throws Exception {
		try (var db = new MSSQLServerContainer("mcr.microsoft.com/mssql/server:" + version).acceptLicense()
				.withCreateContainerCmdModifier(cmd -> cmd.getHostConfig().withPortBindings(
						new PortBinding(Binding.bindIp("127.0.0.1"), new ExposedPort(1433))))) {
			db.start();
			try (var c = db.createConnection(""); var s = c.createStatement()) {
				s.execute("CREATE DATABASE SQLAPP_LINKS"); s.execute("USE SQLAPP_LINKS");
				s.execute("CREATE LOGIN mapped_local WITH PASSWORD=" + n(db.getPassword()));
				s.execute("CREATE LOGIN limited WITH PASSWORD=" + n(db.getPassword()));
				s.execute("CREATE USER limited FOR LOGIN limited");
				// Registration does not access a remote database.
				s.execute("EXEC master.sys.sp_addlinkedserver @server=" + n(NAME) + ", @srvproduct=N'SQL Server'");
				s.execute("EXEC master.sys.sp_addlinkedsrvlogin @rmtsrvname=" + n(NAME)
						+ ", @useself=N'False', @locallogin=N'mapped_local', @rmtuser=N'remote_person', @rmtpassword=" + n(db.getPassword()));
				s.execute("EXEC master.sys.sp_serveroption @server=" + n(NAME) + ", @optname='connect timeout', @optvalue='7'");
				for (int i=0; i<8; i++) s.execute("EXEC master.sys.sp_addlinkedserver @server=N'bulk_" + i + "', @srvproduct=N'SQL Server'");
				var dialect = DialectResolver.getInstance().getDialect(c);
				var reader = dialect.getCatalogReader().getPublicDbLinkReader(); reader.setCatalogName(c.getCatalog());
				var count = new AtomicInteger();
				var counted = CountingJdbc.wrap(c, text -> text.contains("FROM sys.servers ss"), count);
				var links = reader.getAllFull(counted); assertEquals(9, links.size()); assertEquals(1, count.get());
				var link = links.stream().filter(l -> NAME.equals(l.getName())).findFirst().orElseThrow();
				assertNotEquals("0", link.getId()); assertNull(link.getUserId()); assertNull(link.getPassword());
				assertEquals("true", link.getSpecifics().get("is_linked"));
				assertEquals("7", link.getSpecifics().get("connect_timeout"));
				assertNotNull(link.getSpecifics().get("provider"));
				String xml = link.asXml(); assertFalse(xml.contains("remote_person")); assertFalse(xml.contains("provider_string"));
				final PublicDbLink restored = SchemaUtils.readXml(new StringReader(xml));
				var registry = dialect.createSqlFactoryRegistry();
				var factory = (SqlServer2005DropPublicDbLinkFactory) registry.getSqlFactory(restored, SqlType.DROP);
				assertThrows(SQLException.class, () -> s.execute(factory.createSql(restored).getFirst().getSqlText()));
				reader.setObjectName(NAME); count.set(0);
				assertEquals(1, reader.getAllFull(counted).size()); assertEquals(1, count.get());
				factory.setDropLogins(true);
				String drop = factory.createSql(restored).getFirst().getSqlText();
				s.execute("BEGIN TRANSACTION");
				try { assertThrows(SQLException.class, () -> s.execute(drop)); }
				finally { s.execute("IF @@TRANCOUNT>0 ROLLBACK"); }
				s.execute("EXECUTE AS LOGIN='limited'");
				try { assertThrows(SQLException.class, () -> s.execute(drop)); }
				finally { s.execute("REVERT"); }
				s.execute("USE master"); s.execute("GRANT ALTER ANY LINKED SERVER TO limited"); s.execute("USE SQLAPP_LINKS");
				s.execute("EXECUTE AS LOGIN='limited'");
				try { s.execute(drop); }
				finally { s.execute("REVERT"); }
				assertTrue(reader.getAll(c).isEmpty());
				assertThrows(SQLException.class, () -> s.execute(drop)); // Missing is an error, not success.
				s.execute("EXEC master.sys.sp_droplinkedsrvlogin @rmtsrvname=N'bulk_0', @locallogin=NULL");
				// An unmapped linked server can be removed with the safe default policy.
				s.execute(registry.createSqlRequired(new PublicDbLink("bulk_0"), SqlType.DROP).getFirst().getSqlText());
				// Concatenating operations must not redeclare return-status variables in one scope.
				s.execute(factory.createSql(new PublicDbLink("bulk_1")).getFirst().getSqlText() + ";\n"
						+ factory.createSql(new PublicDbLink("bulk_2")).getFirst().getSqlText());
				String local;
				try (var rows = s.executeQuery("SELECT name FROM sys.servers WHERE server_id=0")) {
					assertTrue(rows.next()); local = rows.getString(1);
				}
				var localLink = new PublicDbLink(local);
				assertThrows(SQLException.class, () -> s.execute(registry.createSqlRequired(localLink, SqlType.DROP).getFirst().getSqlText()));
				assertTrue(c.getAutoCommit());
				System.out.println("SQL Server linked servers: " + c.getMetaData().getDatabaseProductVersion()
						+ "; JDBC " + c.getMetaData().getDriverVersion() + "; " + version);
			}
		}
	}
}
