SELECT p.Host, p.User, p.Db, p.Table_name, p.Table_priv,
       COALESCE(u.is_role, CASE WHEN p.User = 'PUBLIC' AND p.Host = '' THEN 'Y' END) AS is_role
FROM mysql.tables_priv p
LEFT JOIN mysql.user u ON u.User = p.User AND u.Host = p.Host
WHERE 1=1
  /*if isNotEmpty(schemaName)*/
  AND p.Db IN /*schemaName*/('%')
  /*end*/
  /*if isNotEmpty(objectName)*/
  AND p.Table_name IN /*objectName*/('%')
  /*end*/
ORDER BY p.Db, p.Table_name, p.User, p.Host
