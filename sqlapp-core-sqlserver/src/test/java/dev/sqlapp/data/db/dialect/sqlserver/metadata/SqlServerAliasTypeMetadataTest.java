package dev.sqlapp.data.db.dialect.sqlserver.metadata;

import static org.junit.jupiter.api.Assertions.*;
import java.lang.reflect.Proxy;
import java.sql.ResultSet;
import java.util.HashMap;
import java.util.Map;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.sqlserver.DialectHolder;
import dev.sqlapp.data.schemas.Domain;
import dev.sqlapp.jdbc.ExResultSet;

class SqlServerAliasTypeMetadataTest {
	private Domain read(String type,long bytes,int precision,int scale) throws Exception {
		Map<String,Object> values=new HashMap<>(Map.of("domain_name","d","base_type_name",type,
				"max_length",bytes,"precision",precision,"scale",scale,"is_nullable",true));
		Object[] last={null};
		var rs=(ResultSet)Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{ResultSet.class},(proxy,m,args)->{
			if(m.getName().equals("wasNull"))return last[0]==null;
			Object value=args!=null&&args.length>0?values.get(args[0]):null;last[0]=value;
			return switch(m.getName()) {
			case "getString","getNString" -> value==null?null:value.toString();
			case "getLong" -> value==null?0L:((Number)value).longValue();
			case "getInt" -> value==null?0:((Number)value).intValue();
			case "getBoolean" -> Boolean.TRUE.equals(value);
			case "getObject" -> value;
			default -> null;
			};
		});
		return new SqlServer2005DomainReader(DialectHolder.defaultDialect2025).createDomain(new ExResultSet(rs) {
			@Override public boolean contains(String key){return values.containsKey(key);}
		});
	}
	@Test
	void preservesNativePrecisionAndUnicodeLengths() throws Exception {
		var numeric=read("decimal",13,21,4);assertEquals(21L,numeric.getLength());assertEquals(4,numeric.getScale());
		assertEquals(21L,read("nvarchar",42,0,0).getLength());
		assertEquals(42L,read("nvarchar",42,0,0).getOctetLength());
		assertEquals(53L,read("float",8,53,0).getLength());
		for(String type:new String[]{"time","datetime2","datetimeoffset"})
			for(int precision:new int[]{0,3,7}) {
				var d=read(type,8,27,precision);assertEquals((long)precision,d.getLength());assertNull(d.getScale());
			}
	}
	@Test
	void namesContainingDotsDoNotChangeSchemaFilters() {
		var reader=new SqlServer2005DomainReader(DialectHolder.defaultDialect2025);
		reader.setSchemaName("schema.name");reader.setObjectName("type.name");
		assertEquals("schema.name",reader.getSchemaName());assertEquals("type.name",reader.getObjectName());
	}
	@Test
	void queryUsesOnly2005CatalogColumnsAndNativeIdentity() throws Exception {
		try(var in=getClass().getResourceAsStream("domains2005.sql")) {
			String sql=new String(in.readAllBytes(),StandardCharsets.UTF_8);
			assertFalse(sql.contains("is_table_type"));assertFalse(sql.contains("t.name<>bt.name"));
			assertTrue(sql.contains("WHERE t.is_user_defined = 1"));assertTrue(sql.contains("has_bound_default"));
		}
	}
}
