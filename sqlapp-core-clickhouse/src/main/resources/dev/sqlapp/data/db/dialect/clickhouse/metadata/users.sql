SELECT name, toString(id) AS id, storage
FROM system.users
/*if isNotEmpty(userName)*/
WHERE name IN /*userName*/('%')
/*end*/
ORDER BY name
