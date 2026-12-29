SELECT m.Host, m.User, m.Role, m.Admin_option, u.is_role, 'N' AS IS_DEFAULT
FROM mysql.roles_mapping m
LEFT JOIN mysql.user u ON u.User = m.User AND u.Host = m.Host
WHERE 1=1
  /*if isNotEmpty(granteeKind)*/
  AND m.User = /*granteeUser*/'' AND m.Host = /*granteeHost*/'' AND u.is_role = /*granteeKind*/'N'
  /*end*/
ORDER BY m.User, m.Host, m.Role
