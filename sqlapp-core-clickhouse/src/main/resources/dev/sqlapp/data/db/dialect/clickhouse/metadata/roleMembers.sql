SELECT coalesce(user_name, role_name) AS grantee,
       if(isNotNull(user_name), 'USER', 'ROLE') AS grantee_type,
       granted_role_name, toString(with_admin_option) AS with_admin_option,
       toString(granted_role_is_default) AS granted_role_is_default
FROM system.role_grants
/*if isNotEmpty(grantee)*/
WHERE coalesce(user_name, role_name) IN /*grantee*/('%')
/*end*/
ORDER BY grantee, granted_role_name
