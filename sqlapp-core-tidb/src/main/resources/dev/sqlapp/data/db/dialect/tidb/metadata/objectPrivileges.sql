SELECT t.User, t.Host, t.Db, t.Table_name, t.Table_priv,
  IF(FIND_IN_SET('Grant', t.Table_priv) > 0, 'YES', 'NO') IS_GRANTABLE
FROM mysql.tables_priv t
WHERE 1=1
  /*if isNotEmpty(schemaName)*/
  AND t.Db IN /*schemaName*/('%')
  /*end*/
  /*if isNotEmpty(objectName)*/
  AND t.Table_name IN /*objectName*/('%')
  /*end*/
ORDER BY t.Host, t.User, t.Db, t.Table_name
