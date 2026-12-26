SELECT
      s.name AS schema_name
    , t.name AS table_name
    , SUM(p.rows) AS rows
FROM sys.tables t
INNER JOIN sys.schemas s
  ON (t.schema_id = s.schema_id)
INNER JOIN sys.partitions p
  ON (t.object_id = p.object_id
  AND p.index_id < 2)
WHERE 1=1
  /*if isNotEmpty(schemaName) */
  AND s.name IN /*schemaName;type=NVARCHAR*/('%')
  /*end*/
GROUP BY s.name, t.name
