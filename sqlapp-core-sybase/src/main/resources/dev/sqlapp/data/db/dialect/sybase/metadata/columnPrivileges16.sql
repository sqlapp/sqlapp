SELECT
  db_name() AS catalog_name
, user_name(o.uid) AS schema_name
, o.name AS object_name
, c.name AS column_name
, p.action AS action_id
, a.name AS privilege_name
, p.protecttype AS protect_type
, user_name(p.uid) AS grantee
, user_name(p.grantor) AS grantor
, object_name(p.predid) AS predicate_name
FROM sysprotects p
INNER JOIN sysobjects o
  ON (p.id = o.id)
INNER JOIN syscolumns c
  ON (p.id = c.id)
LEFT JOIN master.dbo.spt_values a
  ON (a.type = 'T' AND a.number = p.action)
WHERE o.type IN ('U', 'V')
  AND p.columns IS NOT NULL
  AND convert(int, substring(p.columns, 1, 1)) & 1 = 0
  AND convert(int, substring(p.columns, c.colid / 8 + 1, 1)) & power(2, c.colid % 8) <> 0
  /*if isNotEmpty(schemaName) */
  AND user_name(o.uid) IN /*schemaName;type=VARCHAR*/('%')
  /*end*/
  /*if isNotEmpty(tableName) */
  AND o.name IN /*tableName;type=VARCHAR*/('%')
  /*end*/
  /*if isNotEmpty(columnName) */
  AND c.name IN /*columnName;type=VARCHAR*/('%')
  /*end*/
ORDER BY user_name(o.uid), o.name
, CASE WHEN p.protecttype = 2 THEN 1 ELSE 0 END
, CASE WHEN p.uid = 0 THEN 0 WHEN p.grantor = o.uid THEN 1 ELSE 2 END
, user_name(p.uid), p.action, c.colid
