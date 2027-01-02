SELECT name, toString(id) AS id, storage, default_database,
       toString(default_roles_all) AS default_roles_all,
       toJSONString(default_roles_list) AS default_roles_list,
       toJSONString(default_roles_except) AS default_roles_except
FROM system.users
/*if isNotEmpty(userName)*/
WHERE name IN /*userName*/('%')
/*end*/
ORDER BY name
