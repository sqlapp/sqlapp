package dev.sqlapp.data.db.dialect.test.sqlserver;

import static org.junit.jupiter.api.Assertions.*;
import java.io.StringReader;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.mssqlserver.MSSQLServerContainer;
import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports.Binding;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.*;

/** Only owned disposable servers; no external database settings or CLR activation. */
class SqlServerAliasTypesDockerTest {
	private static final String SCHEMA="alias].schema";
	private static String q(String name){return "["+name.replace("]","]]")+"]";}
	private static String target(String name){return q(SCHEMA)+"."+q(name);}
	private static String text(String value){return "N'"+value.replace("'","''")+"'";}
	private static Map<String,String> fixtures(){
		Map<String,String> result=new LinkedHashMap<>();
		result.put("amount","decimal(21,4) NOT NULL"); result.put("numeric","numeric(38,10) NULL");
		result.put("name].名","nvarchar(21) NULL"); result.put("chars","char(7) NOT NULL"); result.put("nchars","nchar(9) NULL");
		result.put("longtext","varchar(max) NULL"); result.put("longunicode","nvarchar(max) NULL"); result.put("longbinary","varbinary(max) NULL");
		result.put("bytes","binary(12) NULL"); result.put("variable","varbinary(25) NULL");
		result.put("int","int NOT NULL"); result.put("large","bigint NULL"); result.put("small","smallint NULL"); result.put("tiny","tinyint NULL");
		result.put("flag","bit NULL"); result.put("uuid","uniqueidentifier NULL"); result.put("variant","sql_variant NULL");
		result.put("money","money NULL"); result.put("smallmoney","smallmoney NULL"); result.put("float","float(53) NULL"); result.put("real","real NULL");
		result.put("date","date NULL"); result.put("datetime","datetime NULL"); result.put("shortdate","smalldatetime NULL");
		result.put("moment0","datetime2(0) NULL"); result.put("moment7","datetime2(7) NULL");
		result.put("time0","time(0) NULL"); result.put("time3","time(3) NULL"); result.put("offset","datetimeoffset(2) NULL");
		result.put("legacytext","text NULL"); result.put("legacyntext","ntext NULL"); result.put("legacyimage","image NULL");
		Map<String,String> renamed=new LinkedHashMap<>();
		result.forEach((name,definition)->renamed.put("alias_"+name,definition));
		return renamed;
	}
	@ParameterizedTest
	@ValueSource(strings={"2017-latest","2025-latest","2025-latest-cs"})
	void recreatesAliasesThroughXmlAndUsesThemInColumns(String version) throws Exception {
		try(var db=new MSSQLServerContainer("mcr.microsoft.com/mssql/server:"+version.replace("-cs",""))
				.acceptLicense().withCreateContainerCmdModifier(cmd->cmd.getHostConfig().withPortBindings(
						new PortBinding(Binding.bindIp("127.0.0.1"),new ExposedPort(1433))))) {
			db.start();
			try(var c=db.createConnection("");var s=c.createStatement()) {
				s.execute("CREATE DATABASE SQLAPP_ALIAS"+(version.endsWith("-cs")?" COLLATE Latin1_General_100_CS_AS":""));
				s.execute("USE SQLAPP_ALIAS");s.execute("CREATE SCHEMA "+q(SCHEMA));
				for(var entry:fixtures().entrySet()) s.execute("CREATE TYPE "+target(entry.getKey())+" FROM "+entry.getValue());
				s.execute("CREATE TYPE "+target("table_type")+" AS TABLE(id int)");
				s.execute("CREATE TYPE "+target("bound")+" FROM int");
				s.execute("CREATE DEFAULT "+target("bound_default")+" AS 1");
				s.execute("CREATE RULE "+target("bound_rule")+" AS @value > 0");
				s.execute("EXEC sys.sp_bindefault "+text(target("bound_default"))+","+text(target("bound")));
				s.execute("EXEC sys.sp_bindrule "+text(target("bound_rule"))+","+text(target("bound")));
				final var dialect=DialectResolver.getInstance().getDialect(c);
				final var registry=dialect.createSqlFactoryRegistry(); registry.getOptions().setDecorateSchemaName(true);
				final var reader=dialect.getCatalogReader().getSchemaReader().getDomainReader();reader.setSchemaName(SCHEMA);
				final var count=new AtomicInteger(); final var rows=reader.getAll(counting(c,count));
				assertEquals(1,count.get()); assertEquals(fixtures().size()+1,rows.size());
				assertFalse(rows.stream().anyMatch(d->"table_type".equals(d.getName())||"sysname".equals(d.getName())));
				final Domain bound=rows.stream().filter(d->"bound".equals(d.getName())).findFirst().orElseThrow();
				assertThrows(IllegalArgumentException.class,()->registry.createSqlRequired(bound,SqlType.CREATE));
				reader.setObjectName("alias_name].名");assertEquals(1,reader.getAll(c).size());
				reader.setObjectName("x' OR 1=1 --");assertTrue(reader.getAll(c).isEmpty()); reader.setObjectName(null);
				final var expected=nativeSignatures(c);
				final var snapshot=new Catalog("SQLAPP_ALIAS");snapshot.setDialect(dialect);
				final var schema=new Schema(SCHEMA);snapshot.getSchemas().add(schema);
				for(var d:rows) if(!d.getName().equals("bound"))schema.getDomains().add(d);
				final Catalog restored=SchemaUtils.readXml(new StringReader(snapshot.asXml()));
				final var restoredSchema=restored.getSchemas().get(SCHEMA);
				for(var d:restoredSchema.getDomains())execute(c,registry.createSqlRequired(d,SqlType.DROP));
				for(var d:restoredSchema.getDomains())execute(c,registry.createSqlRequired(d,SqlType.CREATE));
				assertEquals(expected,nativeSignatures(c));
				var table=new Table("uses_aliases");restoredSchema.getTables().add(table);
				for(String name:List.of("amount","name].名","int","moment0","time3","offset")) {
					var d=restoredSchema.getDomains().get("alias_"+name);
					table.getColumns().add(new Column(name).setDomain(d).setNotNull(d.isNotNull()));
				}
				execute(c,registry.createSqlRequired(table,SqlType.CREATE));
				s.execute("INSERT "+target("uses_aliases")+" VALUES(123.4567,N'名前',7,'2027-01-01','12:34:56.123','2027-01-01T12:34:56.12+09:00')");
				assertThrows(SQLException.class,()->execute(c,registry.createSqlRequired(restoredSchema.getDomains().get("alias_amount"),SqlType.DROP)));
				execute(c,registry.createSqlRequired(table,SqlType.DROP));
				var wrong=new Domain("wrong_collation").setSchemaName(SCHEMA).setDataType(DataType.VARCHAR).setLength(20).setCollation("Latin1_General_100_BIN2");
				assertThrows(SQLException.class,()->execute(c,registry.createSqlRequired(wrong,SqlType.CREATE)));
				assertFalse(exists(c,"wrong_collation"));
				s.execute("CREATE USER limited_alias WITHOUT LOGIN");
				var minimal=new Domain("permitted").setSchemaName(SCHEMA).setDataType(DataType.INT);
				s.execute("EXECUTE AS USER='limited_alias'");
				try{assertThrows(SQLException.class,()->execute(c,registry.createSqlRequired(minimal,SqlType.CREATE)));}finally{s.execute("REVERT");}
				s.execute("GRANT CREATE TYPE TO limited_alias");s.execute("GRANT ALTER ON SCHEMA::"+q(SCHEMA)+" TO limited_alias");
				s.execute("EXECUTE AS USER='limited_alias'");
				try{execute(c,registry.createSqlRequired(minimal,SqlType.CREATE));execute(c,registry.createSqlRequired(minimal,SqlType.DROP));}finally{s.execute("REVERT");}
				c.setAutoCommit(false);
				try{execute(c,registry.createSqlRequired(new Domain("rolled_back").setSchemaName(SCHEMA).setDataType(DataType.INT),SqlType.CREATE));assertFalse(c.getAutoCommit());c.rollback();}
				finally{c.setAutoCommit(true);}
				assertFalse(exists(c,"rolled_back"));assertEquals("SQLAPP_ALIAS",c.getCatalog());
				System.out.println("SQL Server alias types: "+c.getMetaData().getDatabaseProductVersion()+"; JDBC "+c.getMetaData().getDriverVersion()+"; "+version+"; "+fixtures().size()+" native definitions recreated");
			}
		}
	}
	private static void execute(Connection c,List<dev.sqlapp.data.db.sql.SqlOperation> operations) throws SQLException {
		try(var s=c.createStatement()){for(var op:operations)s.execute(op.getSqlText());}
	}
	private static boolean exists(Connection c,String name) throws SQLException {
		try(var p=c.prepareStatement("SELECT COUNT(*) FROM sys.types WHERE schema_id=SCHEMA_ID(?) AND name=?")){
			p.setNString(1,SCHEMA);p.setNString(2,name);try(var rs=p.executeQuery()){rs.next();return rs.getInt(1)!=0;}
		}
	}
	private static Map<String,String> nativeSignatures(Connection c) throws SQLException {
		Map<String,String> result=new LinkedHashMap<>();
		try(var p=c.prepareStatement("SELECT t.name,bt.name,t.max_length,t.precision,t.scale,t.is_nullable,t.collation_name FROM sys.types t JOIN sys.types bt ON bt.user_type_id=t.system_type_id WHERE t.schema_id=SCHEMA_ID(?)")){
			p.setNString(1,SCHEMA);try(var rs=p.executeQuery()){
				while(rs.next())if(fixtures().containsKey(rs.getString(1))){StringBuilder value=new StringBuilder();for(int i=2;i<=7;i++)value.append(rs.getString(i)).append('|');result.put(rs.getString(1),value.toString());}
			}
		}return result;
	}
	private static Connection counting(Connection c,AtomicInteger count){
		return (Connection)Proxy.newProxyInstance(SqlServerAliasTypesDockerTest.class.getClassLoader(),new Class<?>[]{Connection.class},(p,m,args)->{
			if(m.getName().equals("prepareStatement"))count.incrementAndGet();
			try{return m.invoke(c,args);}catch(InvocationTargetException e){throw e.getCause();}
		});
	}
}
