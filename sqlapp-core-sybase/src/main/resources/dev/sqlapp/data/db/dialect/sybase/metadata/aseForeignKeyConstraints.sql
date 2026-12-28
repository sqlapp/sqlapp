SELECT
  DB_NAME() AS catalog_name
, su.name AS schema_name
, so.name AS table_name
, OBJECT_NAME(r.constrid) AS constraint_name
, ISNULL(r.pmrydbname, DB_NAME()) AS ref_catalog_name
, rsu.name AS ref_schema_name
, OBJECT_NAME(r.reftabid, DB_ID(ISNULL(r.pmrydbname, DB_NAME()))) AS ref_table_name
, n.number AS key_seq
, COL_NAME(r.tableid, CASE n.number WHEN 1 THEN r.fokey1 WHEN 2 THEN r.fokey2 WHEN 3 THEN r.fokey3 WHEN 4 THEN r.fokey4 WHEN 5 THEN r.fokey5 WHEN 6 THEN r.fokey6 WHEN 7 THEN r.fokey7 WHEN 8 THEN r.fokey8 WHEN 9 THEN r.fokey9 WHEN 10 THEN r.fokey10 WHEN 11 THEN r.fokey11 WHEN 12 THEN r.fokey12 WHEN 13 THEN r.fokey13 WHEN 14 THEN r.fokey14 WHEN 15 THEN r.fokey15 WHEN 16 THEN r.fokey16 END) AS column_name
, COL_NAME(r.reftabid, CASE n.number WHEN 1 THEN r.refkey1 WHEN 2 THEN r.refkey2 WHEN 3 THEN r.refkey3 WHEN 4 THEN r.refkey4 WHEN 5 THEN r.refkey5 WHEN 6 THEN r.refkey6 WHEN 7 THEN r.refkey7 WHEN 8 THEN r.refkey8 WHEN 9 THEN r.refkey9 WHEN 10 THEN r.refkey10 WHEN 11 THEN r.refkey11 WHEN 12 THEN r.refkey12 WHEN 13 THEN r.refkey13 WHEN 14 THEN r.refkey14 WHEN 15 THEN r.refkey15 WHEN 16 THEN r.refkey16 END,
    DB_ID(ISNULL(r.pmrydbname, DB_NAME()))) AS ref_column_name
FROM sysreferences r
INNER JOIN sysobjects so
  ON (so.id = r.tableid)
INNER JOIN sysusers su
  ON (so.uid = su.uid)
LEFT OUTER JOIN sysobjects ro
  ON (ro.id = r.reftabid AND r.pmrydbname IS NULL)
LEFT OUTER JOIN sysusers rsu
  ON (ro.uid = rsu.uid)
INNER JOIN master.dbo.spt_values n
  ON (n.type = 'P' AND n.number BETWEEN 1 AND r.keycnt)
WHERE so.type = 'U'
  AND r.frgndbname IS NULL
  /*if isNotEmpty(schemaName) */
  AND su.name IN /*schemaName;type=VARCHAR*/('%')
  /*end*/
  /*if isNotEmpty(tableName) */
  AND so.name IN /*tableName;type=VARCHAR*/('%')
  /*end*/
  /*if isNotEmpty(constraintName) */
  AND OBJECT_NAME(r.constrid) IN /*constraintName;type=VARCHAR*/('%')
  /*end*/
ORDER BY su.name, so.name, OBJECT_NAME(r.constrid), n.number
