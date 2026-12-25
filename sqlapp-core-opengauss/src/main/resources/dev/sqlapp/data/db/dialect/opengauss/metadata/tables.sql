SELECT
    current_database() AS catalog_name
  , n.nspname AS schema_name
  , c.relname AS table_name
  , CASE c.relkind
      WHEN 'r' THEN 'TABLE'
      WHEN 'f' THEN 'FOREIGN TABLE'
      ELSE NULL
    END AS table_type
  , d.description AS remarks
  , c.oid AS table_id
  , sp.spcname
  , c.relpersistence
  , c.relhasoids
  , c.parttype
  , c.reloptions::text AS storage_options
  , CASE WHEN c.parttype <> 'n' THEN pg_catalog.pg_get_tabledef(c.oid) END AS table_definition
  , c.relpages::bigint * 8 * 1024 AS data_length
  , tstat.*
FROM pg_catalog.pg_class c
INNER JOIN pg_catalog.pg_namespace n
  ON (c.relnamespace = n.oid)
LEFT OUTER JOIN pg_catalog.pg_description d
  ON (c.oid = d.objoid
  AND d.classoid = 'pg_catalog.pg_class'::regclass
  AND d.objsubid = 0)
LEFT OUTER JOIN pg_catalog.pg_tablespace sp
  ON (c.reltablespace = sp.oid)
LEFT OUTER JOIN pg_catalog.pg_stat_all_tables tstat
  ON (c.oid = tstat.relid)
WHERE 1=1
  /* Incremental materialized views keep internal mlog and map tables. */
  AND NOT EXISTS (SELECT 1 FROM pg_catalog.unnest(c.reloptions) o WHERE o LIKE 'internal\_mask=%')
  /*if isNotEmpty(oid)*/
  AND c.oid IN /*oid*/(1)
  /*end*/
  /*if isNotEmpty(relkind)*/
  AND c.relkind::varchar IN /*relkind*/('r')
  /*end*/
  /*if isNotEmpty(schemaName)*/
  AND n.nspname IN /*schemaName*/('%')
  /*end*/
  /*if isNotEmpty(tableName)*/
  AND c.relname IN /*tableName*/('%')
  /*end*/
ORDER BY n.nspname, c.relname
