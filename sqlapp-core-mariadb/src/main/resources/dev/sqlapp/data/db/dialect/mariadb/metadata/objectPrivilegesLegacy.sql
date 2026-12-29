SELECT p.Host, p.User, p.Db, p.Table_name, p.Table_priv, 'N' AS is_role
FROM mysql.tables_priv p
WHERE 1=1
  /*if isNotEmpty(schemaName)*/
  AND p.Db IN /*schemaName*/('%')
  /*end*/
  /*if isNotEmpty(objectName)*/
  AND p.Table_name IN /*objectName*/('%')
  /*end*/
ORDER BY p.Db, p.Table_name, p.User, p.Host
