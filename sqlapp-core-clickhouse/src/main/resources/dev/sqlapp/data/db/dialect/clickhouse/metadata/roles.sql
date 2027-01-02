SELECT name, toString(id) AS id, storage
FROM system.roles
/*if isNotEmpty(roleName)*/
WHERE name IN /*roleName*/('%')
/*end*/
ORDER BY name
