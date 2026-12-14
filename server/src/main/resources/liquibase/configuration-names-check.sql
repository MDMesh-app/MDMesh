-- Configuration names are unique within a customer, ignoring upper and lower case and spaces at either end (the index
-- configurations_customer_name_key). This stops, listing the first 20 clashes, while some are not. Run by changeset
-- 26.12.08-configuration-name-unique, and before an update changes anything by setup.sh and the native installer
-- (mdm_config_names_check, install/lib/db.sh), where psql exits 3 on the exception.
-- Never edit this file, not even a comment. Liquibase keeps its checksum on every install that ran the changeset, and
-- a changed byte makes each of those servers refuse to start. Change the check in a new changeset with its own file,
-- or add the new checksum to this changeset as <validCheckSum>.
DO $$
DECLARE
    total int;
    list text;
BEGIN
    IF to_regclass('configurations') IS NULL THEN RETURN; END IF;   -- a database the server never started: no names yet
    SELECT count(*), string_agg(clash, '; ' ORDER BY n) FILTER (WHERE n <= 20) INTO total, list
    FROM (SELECT row_number() OVER (ORDER BY min(c.id)) AS n,
                 coalesce(cu.name, 'customer ' || c.customerId) || ': '
                     || string_agg('#' || c.id || ' "' || c.name || '"', ', ' ORDER BY c.id) AS clash
          FROM configurations c LEFT JOIN customers cu ON cu.id = c.customerId
          WHERE c.customerId IS NOT NULL
          GROUP BY c.customerId, cu.name, lower(btrim(c.name))
          HAVING count(*) > 1) clashes;
    IF total > 0 THEN
        RAISE EXCEPTION 'Configurations were not changed: some have the same name, ignoring upper and lower case and '
            'spaces at either end. Rename all but one in each group, then update again. %.',
            list || CASE WHEN total > 20 THEN '; and ' || (total - 20) || ' more' ELSE '' END;
    END IF;
END $$;
