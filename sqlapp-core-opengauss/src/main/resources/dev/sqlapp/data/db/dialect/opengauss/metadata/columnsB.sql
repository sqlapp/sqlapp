SELECT
	  current_database() AS catalog_name
	, n.nspname
	,c.relname
	,c.relkind
	,a.attname
	/* dolphin creates an anonymous enum type for an ENUM column and a set type
	   for a SET column; both are read as the column type that created them. */
	,CASE WHEN t.typtype = 'e' AND t.typname LIKE '%\_anonymous\_enum\_%'
	      THEN concat('enum(', (SELECT string_agg(quote_literal(e.enumlabel), ',' ORDER BY e.enumsortorder)
	           FROM pg_catalog.pg_enum e WHERE e.enumtypid = t.oid), ')')
	      WHEN t.typtype = 's'
	      THEN concat('set(', (SELECT string_agg(quote_literal(st.setlabel), ',' ORDER BY st.setsortorder)
	           FROM pg_catalog.pg_set st WHERE st.settypid = t.oid), ')')
	      ELSE t.typname END AS typname
	,a.atttypid
	/* Name of the column type, or of the element type of an array type. */
	, CASE WHEN en.nspname = 'pg_catalog' THEN format_type(et.oid, null)
	       ELSE concat(quote_ident(en.nspname), '.', quote_ident(et.typname)) END AS type_name
	,a.attnotnull
	,a.atttypmod
	,a.attndims
	,a.attlen
	,a.attnum
	,col_description(c.oid, a.attnum) AS remarks
	,pg_catalog.pg_get_expr(def.adbin, def.adrelid) AS adsrc
	/* openGauss keeps the generated kind in pg_attrdef, not pg_attribute. */
	,CASE WHEN def.adgencol = 's' THEN 's' END AS attgenerated
	,dsc.description
	,t.typbasetype
	,CASE WHEN t.typtype = 's' OR (t.typtype = 'e' AND t.typname LIKE '%\_anonymous\_enum\_%') THEN 'b'
	      ELSE t.typtype END AS typtype
	,pg_catalog.pg_get_expr(def.adbin_on_update, def.adrelid) AS on_update
	/* openGauss has no identity columns. A serial column is read as its nextval
	   default and its sequence as a schema sequence, as on PostgreSQL 10+. */
	,NULL::text AS sequence_name
	,case when (CASE WHEN a.attndims > 0 THEN t.typelem ELSE t.oid END) IN (1042, 1043, 3969) /*CHAR,VARCHAR,NVARCHAR2*/
	      then CASE WHEN a.atttypmod < 0 THEN null ELSE a.atttypmod -4 END
	      when (CASE WHEN a.attndims > 0 THEN t.typelem ELSE t.oid END) IN (1560, 1562) /*BIT,VARBIT*/
	      then CASE WHEN a.atttypmod < 0 THEN null ELSE a.atttypmod END
	      when t.typname IN ('binary', 'varbinary') AND t.typnamespace = 11 /*pg_catalog*/
	      then CASE WHEN a.atttypmod < 0 THEN null ELSE a.atttypmod -4 END
	      else null
	 end AS max_length
	,case (CASE WHEN a.attndims > 0 THEN t.typelem ELSE t.oid END)
	      when 1700 then
	           case when a.atttypmod = -1 then null
	                else ((a.atttypmod-4)>>16) &65535
	           end
	      else null
	 end AS numeric_precision
	,case (CASE WHEN a.attndims > 0 THEN t.typelem ELSE t.oid END)
	      when 1700 then
	           case when a.atttypmod = -1 then null
	                /* dolphin reads # as a comment; scales are not negative here. */
	                else (a.atttypmod-4) & 65535
	           end
	      else null
	 end AS numeric_scale
	,case when (CASE WHEN a.attndims > 0 THEN t.typelem ELSE t.oid END) IN (1082) /*date*/
	      then 0
	      when (CASE WHEN a.attndims > 0 THEN t.typelem ELSE t.oid END) IN (1083, 1114, 1184, 1266) /*time, timestamp, timetz, timestamptz*/
	      then case when a.atttypmod < 0 then 6 else a.atttypmod end
	      else null
	 end AS datetime_scale
	,case when (CASE WHEN a.attndims > 0 THEN t.typelem ELSE t.oid END) IN (1186) /*interval*/
	      then case when ((a.atttypmod)&65535)=65535 then null else (a.atttypmod)&65535 end
	      else null
	 end AS interval_scale
	,case when (CASE WHEN a.attndims > 0 THEN t.typelem ELSE t.oid END) IN (1186) then /*interval*/
	      case ((a.atttypmod)>>16)
		      when 32767 then 'interval'
		      when 4 then 'interval year'
		      when 2 then 'interval month'
		      when 8 then 'interval day'
		      when 6 then 'interval year to month'
		      when 8 then 'interval day'
		      when 1024 then 'interval hour'
		      when 1032 then 'interval day to hour'
		      when 2048 then 'interval minute'
		      when 3072 then 'interval hour to minute'
		      when 3080 then 'interval day to minute'
		      when 4096 then 'interval second'
		      when 6144 then 'interval minute to second'
		      when 7168 then 'interval hour to second'
		      when 7176 then 'interval day to second'
		      else 'interval'
		end
	     else null
	 end as interval_type_name
FROM pg_catalog.pg_class c
INNER JOIN pg_catalog.pg_namespace n
  ON (c.relnamespace = n.oid)
INNER JOIN pg_catalog.pg_attribute a
  ON (c.oid=a.attrelid)
INNER JOIN pg_catalog.pg_type t
  ON (a.atttypid = t.oid)
INNER JOIN pg_catalog.pg_type et
  ON (et.oid = CASE WHEN t.typelem <> 0 AND t.typinput = 'pg_catalog.array_in'::regproc THEN t.typelem ELSE t.oid END)
INNER JOIN pg_catalog.pg_namespace en
  ON (et.typnamespace = en.oid)
LEFT OUTER JOIN pg_catalog.pg_attrdef def
  ON (a.attrelid=def.adrelid AND a.attnum = def.adnum)
LEFT OUTER JOIN pg_catalog.pg_description dsc
  ON (c.oid=dsc.objoid AND a.attnum = dsc.objsubid)
LEFT OUTER JOIN pg_catalog.pg_class dc
  ON (dc.oid=dsc.classoid AND dc.relname='pg_class')
LEFT OUTER JOIN pg_catalog.pg_namespace dn
  ON (dc.relnamespace=dn.oid AND dn.nspname='pg_catalog')
WHERE a.attnum > 0
  AND NOT a.attisdropped 
  /*if isNotEmpty(relkind) */
  AND c.relkind::varchar IN /*relkind*/('r','v','f','m','p')
  /*end*/
  /*if isNotEmpty(schemaName) */
  AND n.nspname IN /*schemaName*/('%')
  /*end*/
  /*if isNotEmpty(tableName) */
  AND c.relname IN /*tableName*/('%')
  /*end*/
  /*if isNotEmpty(columnName) */
  AND a.attname IN /*columnName*/('%')
  /*end*/
ORDER BY n.nspname, c.relname, a.attnum
