/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.health;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.alloydb.AlloyDB15;
import dev.sqlapp.data.db.dialect.alloydb.AlloyDB17;
import dev.sqlapp.data.db.dialect.aurora.mysql.AuroraMySql80;
import dev.sqlapp.data.db.dialect.aurora.mysql.AuroraMySql84;
import dev.sqlapp.data.db.dialect.aurora.postgres.AuroraPostgres14;
import dev.sqlapp.data.db.dialect.aurora.postgres.AuroraPostgres17;
import dev.sqlapp.data.db.dialect.cockroach.CockroachDB;
import dev.sqlapp.data.db.dialect.edb.oracle.EdbOracle14;
import dev.sqlapp.data.db.dialect.edb.oracle.EdbOracle15;
import dev.sqlapp.data.db.dialect.edb.oracle.EdbOracle16;
import dev.sqlapp.data.db.dialect.edb.oracle.EdbOracle17;
import dev.sqlapp.data.db.dialect.edb.oracle.EdbOracle18;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.OceanBaseMySql43;
import dev.sqlapp.data.db.dialect.opengauss.OpenGauss;
import dev.sqlapp.data.db.dialect.tidb.TiDb75;
import dev.sqlapp.data.db.dialect.yugabyte.Yugabyte11;
import dev.sqlapp.data.db.dialect.yugabyte.Yugabyte15;
import dev.sqlapp.data.db.dialect.mysql.sql.MySqlCreateUserFactory;
import dev.sqlapp.data.db.dialect.mysql.sql.MySqlDropUserFactory;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.User;

/** Products built on another one must not inherit its health check and index usage report. */
class DerivedProductHealthCheckTest {
	@Test
	void oracleStatisticsAreNotEnabledByOracleCompatibilityModes() {
		for (final Dialect dialect : List.of(new EdbOracle14(), new EdbOracle18(),
				new dev.sqlapp.data.db.dialect.opengauss.OpenGaussA(7, 0, 0),
				new OceanBaseMySql43())) {
			assertFalse(dialect.createSqlFactoryRegistry().getSqlFactory(new dev.sqlapp.data.schemas.Table("t"), SqlType.ANALYZE)
					instanceof dev.sqlapp.data.db.dialect.oracle.sql.OracleAnalyzeTableFactory);
		}
	}
	@Test
	void oracleRoutinePrivilegesAreNotEnabledByOracleCompatibilityModes() {
		for (final Dialect dialect : List.of(new EdbOracle14(), new EdbOracle18(),
				new dev.sqlapp.data.db.dialect.opengauss.OpenGaussA(7, 0, 0),
				new OceanBaseMySql43())) {
			for (final SqlType type : List.of(SqlType.GRANT, SqlType.REVOKE))
				assertFalse(dialect.createSqlFactoryRegistry().getSqlFactory(new dev.sqlapp.data.schemas.RoutinePrivilege(), type)
						instanceof dev.sqlapp.data.db.dialect.oracle.sql.OracleGrantRoutinePrivilegeFactory);
			assertFalse(dialect.getCatalogReader().getRoutinePrivilegeReader()
					instanceof dev.sqlapp.data.db.dialect.oracle.metadata.OracleRoutinePrivilegeReader);
		}
	}
	@Test
	void sqlServerStagedReplacementDoesNotLeakToAzureOrAse() {
		var provider = new dev.sqlapp.data.db.dialect.sqlserver.bulk.SqlServerAtomicTableReplacementProvider();
		assertFalse(provider.supports(new dev.sqlapp.data.db.dialect.sqlserver.AzureSqlDatabase()));
		assertFalse(provider.supports(DialectResolver.getInstance().getDialect("ASE", 15, 7, 0)));
	}
	@Test
	void sqlServerAliasFactoriesStayInSqlServer() {
		for(var dialect:List.of(DialectResolver.getInstance().getDialect("MySQL",8,4,0),
				DialectResolver.getInstance().getDialect("MariaDB",11,4,0),DialectResolver.getInstance().getDialect("PostgreSQL",16,0,0))) {
			assertFalse(dialect.createSqlFactoryRegistry().getSqlFactory(new dev.sqlapp.data.schemas.Domain("d"),SqlType.CREATE)
					instanceof dev.sqlapp.data.db.dialect.sqlserver.sql.SqlServer2005CreateDomainFactory);
		}
	}
	@Test
	void sqlServerAnalyzeFactoryStaysInSqlServer() {
		for (final var dialect : List.of(DialectResolver.getInstance().getDialect("MySQL", 8, 4, 0),
				DialectResolver.getInstance().getDialect("MariaDB", 11, 4, 0),
				DialectResolver.getInstance().getDialect("PostgreSQL", 16, 0, 0))) {
			assertFalse(dialect.createSqlFactoryRegistry().getSqlFactory(new dev.sqlapp.data.schemas.Table("t"), SqlType.ANALYZE)
					instanceof dev.sqlapp.data.db.dialect.sqlserver.sql.SqlServerAnalyzeTableFactory);
		}
	}
	@Test
	void sqlServerOptimizeFactoryDoesNotReachSybase() {
		// ASE shares Transact-SQL conventions, but not SQL Server index maintenance syntax.
		for (final var dialect : List.of(DialectResolver.getInstance().getDialect("ASE", 15, 5, 0),
				DialectResolver.getInstance().getDialect("ASE", 15, 7, 0))) {
			assertFalse(dialect.createSqlFactoryRegistry().getSqlFactory(new dev.sqlapp.data.schemas.Table("t"), SqlType.OPTIMIZE)
					instanceof dev.sqlapp.data.db.dialect.sqlserver.sql.SqlServerOptimizeTableFactory);
		}
	}
	@Test
	void sqlServerUserFactoriesDoNotReachSybase() {
		for (final var dialect : List.of(DialectResolver.getInstance().getDialect("ASE", 15, 5, 0),
				DialectResolver.getInstance().getDialect("ASE", 15, 7, 0))) {
			var registry = dialect.createSqlFactoryRegistry();
			assertFalse(registry.getSqlFactory(new User("app"), SqlType.CREATE)
					instanceof dev.sqlapp.data.db.dialect.sqlserver.sql.SqlServer2005CreateUserFactory);
			assertFalse(registry.getSqlFactory(new User("app"), SqlType.DROP)
					instanceof dev.sqlapp.data.db.dialect.sqlserver.sql.SqlServer2005DropUserFactory);
		}
	}
	@Test
	void sqlServerFilegroupFactoriesDoNotReachSybase() {
		var registry = DialectResolver.getInstance().getDialect("ASE", 15, 7, 0).createSqlFactoryRegistry();
		var space = new dev.sqlapp.data.schemas.TableSpace("archive").setCatalogName("db");
		assertFalse(registry.getSqlFactory(space, SqlType.CREATE)
				instanceof dev.sqlapp.data.db.dialect.sqlserver.sql.SqlServer2005CreateTableSpaceFactory);
		assertFalse(registry.getSqlFactory(space, SqlType.DROP)
				instanceof dev.sqlapp.data.db.dialect.sqlserver.sql.SqlServer2005DropTableSpaceFactory);
	}
	@Test
	void sqlServerTableTypeFactoriesDoNotReachSybase() {
		var registry = DialectResolver.getInstance().getDialect("ASE", 15, 7, 0).createSqlFactoryRegistry();
		var type = new dev.sqlapp.data.schemas.Type("batch");
		assertFalse(registry.getSqlFactory(type, SqlType.CREATE)
				instanceof dev.sqlapp.data.db.dialect.sqlserver.sql.SqlServer2008CreateTypeFactory);
		assertFalse(registry.getSqlFactory(type, SqlType.DROP)
				instanceof dev.sqlapp.data.db.dialect.sqlserver.sql.SqlServer2008DropTypeFactory);
	}
	@Test
	void sqlServerLinkedServerDropDoesNotReachSybaseOrAzureDatabase() {
		var link = new dev.sqlapp.data.schemas.PublicDbLink("warehouse");
		var ase = DialectResolver.getInstance().getDialect("ASE", 15, 7, 0).createSqlFactoryRegistry();
		assertFalse(ase.getSqlFactory(link, SqlType.DROP)
				instanceof dev.sqlapp.data.db.dialect.sqlserver.sql.SqlServer2005DropPublicDbLinkFactory);
		var azure = DialectResolver.getInstance().getDialect("Azure SQL Database", 12, 0, 0).createSqlFactoryRegistry();
		assertThrows(UnsupportedOperationException.class, () -> azure.createSqlRequired(link, SqlType.DROP));
	}
	@Test
	void sqlServerRoutinePermissionFactoriesStayInSqlServer() {
		for(final var dialect:List.of(DialectResolver.getInstance().getDialect("MySQL",8,4,0),
				DialectResolver.getInstance().getDialect("MariaDB",11,4,0),
				DialectResolver.getInstance().getDialect("PostgreSQL",16,0,0))) {
			assertFalse(dialect.createSqlFactoryRegistry().getSqlFactory(new dev.sqlapp.data.schemas.RoutinePrivilege(),SqlType.GRANT)
					instanceof dev.sqlapp.data.db.dialect.sqlserver.sql.SqlServer2005GrantRoutinePrivilegeFactory);
		}
	}
	@Test
	void sqlServerObjectAndColumnPermissionFactoriesStayInSqlServer() {
		for (final var dialect : List.of(DialectResolver.getInstance().getDialect("MySQL",8,4,0),
				DialectResolver.getInstance().getDialect("MariaDB",11,4,0),
				DialectResolver.getInstance().getDialect("PostgreSQL",16,0,0))) {
			final var registry = dialect.createSqlFactoryRegistry();
			assertFalse(registry.getSqlFactory(new dev.sqlapp.data.schemas.ObjectPrivilege(), SqlType.GRANT)
					instanceof dev.sqlapp.data.db.dialect.sqlserver.sql.SqlServer2005GrantObjectPrivilegeFactory);
			assertFalse(registry.getSqlFactory(new dev.sqlapp.data.schemas.ColumnPrivilege(), SqlType.GRANT)
					instanceof dev.sqlapp.data.db.dialect.sqlserver.sql.SqlServer2005GrantColumnPrivilegeFactory);
		}
	}
	@Test
	void sqlServerMembershipFactoriesStayInSqlServer() {
		final var edge = new dev.sqlapp.data.schemas.RoleMember().setMemberRoleName("app").setGranteeName("user");
		for (final var dialect : List.of(DialectResolver.getInstance().getDialect("MySQL", 8, 4, 0),
				DialectResolver.getInstance().getDialect("MariaDB", 11, 4, 0),
				DialectResolver.getInstance().getDialect("PostgreSQL", 16, 0, 0))) {
			assertFalse(dialect.createSqlFactoryRegistry().getSqlFactory(edge, SqlType.GRANT)
					instanceof dev.sqlapp.data.db.dialect.sqlserver.sql.SqlServer2012GrantRoleMemberFactory);
			assertFalse(dialect.createSqlFactoryRegistry().getSqlFactory(edge, SqlType.REVOKE)
					instanceof dev.sqlapp.data.db.dialect.sqlserver.sql.SqlServer2012RevokeRoleMemberFactory);
		}
	}
	@Test
	void sqlServerRoleFactoriesStayInSqlServer() {
		final var role = new dev.sqlapp.data.schemas.Role("app");
		for (final var dialect : List.of(DialectResolver.getInstance().getDialect("MySQL", 8, 4, 0),
				DialectResolver.getInstance().getDialect("MariaDB", 11, 4, 0),
				DialectResolver.getInstance().getDialect("PostgreSQL", 16, 0, 0))) {
			assertFalse(dialect.createSqlFactoryRegistry().getSqlFactory(role, SqlType.CREATE)
					instanceof dev.sqlapp.data.db.dialect.sqlserver.sql.SqlServer2005CreateRoleFactory);
			assertFalse(dialect.createSqlFactoryRegistry().getSqlFactory(role, SqlType.DROP)
					instanceof dev.sqlapp.data.db.dialect.sqlserver.sql.SqlServer2005DropRoleFactory);
		}
	}
	@Test
	void mySqlGeneralTablespacesDoNotLeakToDerivedProducts() {
		for (final var dialect : List.of(new AuroraMySql80(), new AuroraMySql84(), new TiDb75(),
				new OceanBaseMySql43(), DialectResolver.getInstance().getDialect("MariaDB", 11, 4, 0))) {
			assertFalse(dialect.getCatalogReader().getTableSpaceReader() instanceof dev.sqlapp.data.db.dialect.mysql.metadata.MySqlTableSpaceReader);
			final var registry = dialect.createSqlFactoryRegistry();
			final var space = new dev.sqlapp.data.schemas.TableSpace("app");
			assertFalse(registry.getSqlFactory(space, SqlType.CREATE) instanceof dev.sqlapp.data.db.dialect.mysql.sql.MySqlCreateTableSpaceFactory);
			assertFalse(registry.getSqlFactory(space, SqlType.DROP) instanceof dev.sqlapp.data.db.dialect.mysql.sql.MySqlDropTableSpaceFactory);
		}
	}

	@Test
	void mySqlUserFactoriesDoNotLeakToDerivedProducts() {
		for (final var dialect : List.of(new AuroraMySql80(), new AuroraMySql84(), new TiDb75(),
				new OceanBaseMySql43(), DialectResolver.getInstance().getDialect("MariaDB", 11, 4, 0))) {
			final var registry = dialect.createSqlFactoryRegistry();
			final var user = new User("'app'@'%'");
			assertFalse(registry.getSqlFactory(user, SqlType.CREATE) instanceof MySqlCreateUserFactory);
			assertFalse(registry.getSqlFactory(user, SqlType.DROP) instanceof MySqlDropUserFactory);
		}
	}

	@Test
	void mariaDbIndexMaintenanceDoesNotLeakToOtherMySqlProducts() {
		assertNotNull(DialectResolver.getInstance().getDialect("MariaDB",10,5,0).createIndexMaintenanceSupport());
		assertNotNull(DialectResolver.getInstance().getDialect("MySQL",8,4,0).createIndexMaintenanceSupport());
		for (final var dialect : List.of(new AuroraMySql80(),new AuroraMySql84(),new TiDb75(),new OceanBaseMySql43(),
				DialectResolver.getInstance().getDialect("MariaDB",10,3,0)))
			assertNull(dialect.createIndexMaintenanceSupport());
	}

	@Test
	void mariaDbTablePublicationDoesNotLeakToOtherMySqlProducts() {
		assertNotNull(dev.sqlapp.jdbc.bulk.migration.TablePublicationProvider.resolve(
				DialectResolver.getInstance().getDialect("MariaDB",10,6,1)));
		org.junit.jupiter.api.Assertions.assertInstanceOf(
				dev.sqlapp.data.db.dialect.mysql.bulk.MySqlTablePublicationProvider.class,
				dev.sqlapp.jdbc.bulk.migration.TablePublicationProvider.resolve(
						DialectResolver.getInstance().getDialect("MySQL",8,4,0)));
		for (final var dialect : List.of(new AuroraMySql80(),new AuroraMySql84(),new TiDb75(),new OceanBaseMySql43(),
				DialectResolver.getInstance().getDialect("MySQL",8,0,2),
				DialectResolver.getInstance().getDialect("MariaDB",10,6,0)))
			assertThrows(IllegalArgumentException.class,
					() -> dev.sqlapp.jdbc.bulk.migration.TablePublicationProvider.resolve(dialect));
	}

	@Test
	void derivedProductsAreNotSupported() {
		assertNotNull(DialectResolver.getInstance().getDialect("PostgreSQL", 17, 0, null).createHealthCatalogReader());
		assertNotNull(DialectResolver.getInstance().getDialect("PostgreSQL", 17, 0, null).createIndexUsageReader());
		for (final Dialect dialect : List.of(new AuroraPostgres14(), new AuroraPostgres17(), new AlloyDB15(),
				new AlloyDB17(), new EdbOracle14(), new EdbOracle18(), new Yugabyte11(), new Yugabyte15(),
				new OpenGauss(7, 0, 0))) {
			assertNull(dialect.createHealthCatalogReader(), dialect.getClass().getName());
			assertNull(dialect.createIndexUsageReader(), dialect.getClass().getName());
		}
		// Index and statistics maintenance and the slow query report are enabled on AlloyDB and EDB 14 to 17, where they ran on a real engine.
		for (final Dialect dialect : List.of(new AlloyDB15(), new AlloyDB17(), new EdbOracle14(), new EdbOracle15(),
				new EdbOracle16(), new EdbOracle17())) {
			assertNotNull(dialect.createIndexMaintenanceSupport(), dialect.getClass().getName());
			assertNotNull(dialect.createStatisticsMaintenanceSupport(), dialect.getClass().getName());
			assertNotNull(dialect.createSlowQueryReader(), dialect.getClass().getName());
		}
		for (final Dialect dialect : List.of(new AuroraPostgres14(), new AuroraPostgres17(), new EdbOracle18(),
				new Yugabyte11(), new Yugabyte15())) {
			assertNull(dialect.createIndexMaintenanceSupport(), dialect.getClass().getName());
			assertNull(dialect.createStatisticsMaintenanceSupport(), dialect.getClass().getName());
			assertNull(dialect.createSlowQueryReader(), dialect.getClass().getName());
		}
		// openGauss has a slow query reader of its own
		final Dialect openGauss = new OpenGauss(7, 0, 0);
		assertNull(openGauss.createIndexMaintenanceSupport());
		assertNull(openGauss.createStatisticsMaintenanceSupport());
		assertEquals("OpenGaussSlowQueryReader", openGauss.createSlowQueryReader().getClass().getSimpleName());
		// CockroachDB has its own health check, index usage, and slow query readers instead of inheriting PostgreSQL's.
		final Dialect cockroach = new CockroachDB();
		assertNull(cockroach.createStatisticsMaintenanceSupport());
		assertNotEquals("PostgresHealthCatalogReader", cockroach.createHealthCatalogReader().getClass().getSimpleName());
		assertNotEquals("PostgresIndexUsageReader", cockroach.createIndexUsageReader().getClass().getSimpleName());
		assertNotEquals("PostgresSlowQueryReader", cockroach.createSlowQueryReader().getClass().getSimpleName());
	}

	@Test
	void productsCompatibleWithMySqlAreNotSupported() {
		assertNotNull(DialectResolver.getInstance().getDialect("MySQL", 8, 4, null).createIndexUsageReader());
		assertNotNull(DialectResolver.getInstance().getDialect("MySQL", 8, 4, null).createHealthCatalogReader());
		for (final Dialect dialect : List.of(new AuroraMySql80(), new AuroraMySql84(),
				new OceanBaseMySql43())) {
			assertNull(dialect.createHealthCatalogReader(), dialect.getClass().getName());
		}
		for (final Dialect dialect : List.of(new AuroraMySql80(), new AuroraMySql84(),
				new OceanBaseMySql43())) {
			assertNull(dialect.createIndexUsageReader(), dialect.getClass().getName());
		}
		// TiDB has its own health check and index usage readers instead of inheriting MySQL's.
		assertNotEquals("MySqlHealthCatalogReader", new TiDb75().createHealthCatalogReader().getClass().getSimpleName());
		assertNotEquals("MySqlIndexUsageReader", new TiDb75().createIndexUsageReader().getClass().getSimpleName());
	}

	@Test
	void slowQueryReportOfDb2AndHanaIsNotInherited() {
		final DialectResolver resolver = DialectResolver.getInstance();
		assertNotNull(resolver.getDialect("DB2", 11, 5, null).createSlowQueryReader());
		assertNotNull(resolver.getDialect("HDB", 2, 0, null).createSlowQueryReader());
		// Not verified on a HANA Cloud tenant
		assertNull(resolver.getDialect("HDB", 4, 0, null).createSlowQueryReader());
	}

	@Test
	void slowQueryReportOfMySqlIsNotInherited() {
		assertNotNull(DialectResolver.getInstance().getDialect("MySQL", 8, 4, null).createSlowQueryReader());
		// Products with a reader of their own do not use the one of MySQL
		for (final Dialect dialect : List.of(new OceanBaseMySql43(), new TiDb75(),
				DialectResolver.getInstance().getDialect("MariaDB", 11, 8, null))) {
			assertNotEquals("MySqlSlowQueryReader", dialect.createSlowQueryReader().getClass().getSimpleName());
		}
		for (final Dialect dialect : List.of(new AuroraMySql80(), new AuroraMySql84())) {
			assertNull(dialect.createSlowQueryReader(), dialect.getClass().getName());
		}
	}
}
