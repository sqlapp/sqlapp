SELECT
	  current_database() AS catalog_name
	, n.nspname
	,c.relname
	,c.relkind
	,a.attname
	,t.typname
	,a.atttypid
	/* Name of the column type, or of the element type of an array type. */
	, CASE WHEN en.nspname = 'pg_catalog' THEN format_type(et.oid, null)
	       ELSE quote_ident(en.nspname) || '.' || quote_ident(et.typname) END AS type_name
	,a.attnotnull
	,a.atttypmod
	,a.attndims
	,a.attlen
	,a.attnum
	,col_description(c.oid, a.attnum) AS remarks
	,pg_catalog.pg_get_expr(def.adbin, def.adrelid) AS adsrc
	,dsc.description
	,t.typbasetype
	,t.typtype
	,tn.nspname AS declared_type_schema
	,en.nspname AS element_type_schema
	,et.typname AS element_type_name
	,et.typtype AS element_typtype
	,ec.relkind AS element_relkind
	,CASE WHEN t.typelem <> 0 AND t.typinput = 'pg_catalog.array_in'::regproc THEN 1 ELSE 0 END AS is_array_type
	,CASE WHEN a.attcollation <> 0 AND a.attcollation <> t.typcollation THEN coll.collname ELSE NULL END AS collation_name
	,CASE WHEN a.attcollation <> 0 AND a.attcollation <> t.typcollation THEN cn.nspname ELSE NULL END AS collation_schema
	,seqcls.relname AS sequence_name
	,seq.seqstart AS identity_start
	,seq.seqincrement AS identity_increment
	,seq.seqmax AS identity_maximum
	,seq.seqmin AS identity_minimum
	,seq.seqcycle AS identity_cycle
	, CASE WHEN pg_catalog.has_sequence_privilege(seq.seqrelid, 'SELECT,USAGE') THEN pg_catalog.pg_sequence_last_value(seq.seqrelid) END AS identity_last_value
	, CASE WHEN pg_catalog.has_sequence_privilege(seq.seqrelid, 'SELECT') AND NOT (seqcls.relpersistence = 'u' AND pg_catalog.pg_is_in_recovery()) AND pg_catalog.pg_sequence_last_value(seq.seqrelid) IS NULL THEN seq.seqrelid::regclass::text END AS identity_unissued_relation
	,a.attidentity
	,'' AS attgenerated
	,CASE WHEN (CASE WHEN a.attndims > 0 THEN t.typelem ELSE t.oid END) IN (1042, 1043) /*CHAR,VARCHAR*/
	 THEN CASE WHEN a.atttypmod < 0 THEN null ELSE a.atttypmod -4 END
	 WHEN (CASE WHEN a.attndims > 0 THEN t.typelem ELSE t.oid END) IN (1560, 1562) /*BIT,VARBIT*/
	 THEN CASE WHEN a.atttypmod < 0 THEN null ELSE a.atttypmod END
	 else null
	END AS max_length
	,CASE (CASE WHEN a.attndims > 0 THEN t.typelem ELSE t.oid END)
	 WHEN 1700 then
	     case WHEN a.atttypmod = -1 THEN null
	     else ((a.atttypmod-4)>>16) &65535
	     end
	 else null
	END AS numeric_precision
	,CASE (CASE WHEN a.attndims > 0 THEN t.typelem ELSE t.oid END)
	 WHEN 1700 then
	     case WHEN a.atttypmod = -1 THEN null
	     else (((a.atttypmod-4) &2047) #1024)-1024
	     end
	 else null
	END AS numeric_scale
	,CASE WHEN (CASE WHEN a.attndims > 0 THEN t.typelem ELSE t.oid END) IN (1082) /*date*/
	 THEN 0
	 WHEN (CASE WHEN a.attndims > 0 THEN t.typelem ELSE t.oid END) IN (1083, 1114, 1184, 1266) /*time, timestamp, timetz, timestamptz*/
	 THEN case WHEN a.atttypmod < 0 THEN 6 else a.atttypmod end
	 else null
	END AS datetime_scale
	,CASE WHEN (CASE WHEN a.attndims > 0 THEN t.typelem ELSE t.oid END) IN (1186) /*interval*/
	 THEN case WHEN ((a.atttypmod)&65535)=65535 THEN null else (a.atttypmod)&65535 end
	 else null
	END AS interval_scale
	,CASE
	 WHEN (CASE WHEN a.attndims > 0 THEN t.typelem ELSE t.oid END) IN (1186) THEN /*interval*/
		 CASE ((a.atttypmod)>>16)
			  WHEN 32767 THEN 'interval'
			  WHEN 4 THEN 'interval year'
			  WHEN 2 THEN 'interval month'
			  WHEN 8 THEN 'interval day'
			  WHEN 6 THEN 'interval year to month'
			  WHEN 8 THEN 'interval day'
			  WHEN 1024 THEN 'interval hour'
			  WHEN 1032 THEN 'interval day to hour'
			  WHEN 2048 THEN 'interval minute'
			  WHEN 3072 THEN 'interval hour to minute'
			  WHEN 3080 THEN 'interval day to minute'
			  WHEN 4096 THEN 'interval second'
			  WHEN 6144 THEN 'interval minute to second'
			  WHEN 7168 THEN 'interval hour to second'
			  WHEN 7176 THEN 'interval day to second'
			  else 'interval'
		END
	 ELSE null
	 END AS interval_type_name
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
INNER JOIN pg_catalog.pg_namespace tn
  ON (t.typnamespace = tn.oid)
LEFT OUTER JOIN pg_catalog.pg_class ec
  ON (et.typrelid = ec.oid)
LEFT OUTER JOIN pg_catalog.pg_collation coll
  ON (coll.oid = a.attcollation)
LEFT OUTER JOIN pg_catalog.pg_namespace cn
  ON (cn.oid = coll.collnamespace)
LEFT OUTER JOIN pg_catalog.pg_attrdef def
  ON (a.attrelid=def.adrelid AND a.attnum = def.adnum)
LEFT OUTER JOIN pg_catalog.pg_description dsc
  ON (c.oid=dsc.objoid AND a.attnum = dsc.objsubid)
LEFT OUTER JOIN pg_catalog.pg_class dc
  ON (dc.oid=dsc.classoid AND dc.relname='pg_class')
LEFT OUTER JOIN pg_catalog.pg_namespace dn
  ON (dc.relnamespace=dn.oid AND dn.nspname='pg_catalog')
LEFT OUTER JOIN pg_depend dep
  ON (
  dep.refclassid = ('pg_class'::regclass)::oid
  AND dep.refobjid = c.oid
  AND dep.refobjsubid = a.attnum
)  
LEFT OUTER JOIN pg_sequence seq 
  ON (
      dep.classid = ('pg_class'::regclass)::oid
      AND dep.objid = seq.seqrelid
      AND dep.deptype = 'i'::"char"
)
LEFT OUTER JOIN pg_class seqcls
  ON (
      seq.seqrelid = seqcls.oid
)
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
