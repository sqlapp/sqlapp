SELECT p.Host, p.User, p.Db, p.Routine_name, p.Routine_type, p.Proc_priv,
       COALESCE(u.is_role, CASE WHEN p.User = 'PUBLIC' AND p.Host = '' THEN 'Y' END) AS is_role
FROM mysql.procs_priv p
LEFT JOIN mysql.user u ON u.User = p.User AND u.Host = p.Host
WHERE 1=1
  /*if isNotEmpty(objectName)*/
  AND p.Routine_name IN /*objectName*/('%')
  /*end*/
ORDER BY p.Db, p.Routine_name, p.Routine_type, p.User, p.Host
