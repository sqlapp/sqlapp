SELECT name, value, description, type, toString(changed) AS changed
FROM system.server_settings
/*if isNotEmpty(settingName)*/
WHERE name IN /*settingName*/('%')
/*end*/
ORDER BY name
