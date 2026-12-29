SELECT p.Host, p.User, p.Db, p.Table_name, p.Column_name, p.Column_priv, t.Table_priv,
       COALESCE(u.is_role, CASE WHEN p.User = 'PUBLIC' AND p.Host = '' THEN 'Y' END) AS is_role
FROM mysql.columns_priv p
LEFT JOIN mysql.tables_priv t
  ON t.Host = p.Host AND t.User = p.User AND t.Db = p.Db AND t.Table_name = p.Table_name
LEFT JOIN mysql.user u ON u.User = p.User AND u.Host = p.Host
WHERE 1=1
  /*if isNotEmpty(schemaName)*/
  AND p.Db IN /*schemaName*/('%')
  /*end*/
  /*if isNotEmpty(tableName)*/
  AND p.Table_name IN /*tableName*/('%')
  /*end*/
  /*if isNotEmpty(columnName)*/
  AND p.Column_name IN /*columnName*/('%')
  /*end*/
ORDER BY p.Db, p.Table_name, p.Column_name, p.User, p.Host
