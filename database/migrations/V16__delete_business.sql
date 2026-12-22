-- InventryPro — V16: a super administrator can permanently delete a business and everything it holds.
--
-- Ledgers, stock movements and audit logs stay append-only for everyone else. While the deletion runs, it names the one
-- business it is erasing in inventrypro.erase_tenant (for that transaction only); only that business's rows can go.
-- platform_audit_logs is never deletable, so the record of the deletion itself always remains.

CREATE OR REPLACE FUNCTION trg_reject_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' AND TG_TABLE_NAME <> 'platform_audit_logs'
     AND COALESCE(current_setting('inventrypro.erase_tenant', true), '') <> ''
     AND to_jsonb(OLD) ->> 'tenant_id' = current_setting('inventrypro.erase_tenant', true) THEN
    RETURN OLD;
  END IF;
  RAISE EXCEPTION USING ERRCODE = '45000', MESSAGE = TG_ARGV[0];
END
$$;

-- Business tables refer to each other in circles. Letting these checks wait until the end of a transaction that asks for
-- it (SET CONSTRAINTS ALL DEFERRED) means the tables can be emptied in any order; everything else still checks at once.
DO $$
DECLARE c record;
BEGIN
  FOR c IN SELECT con.conname, con.conrelid::regclass AS tbl FROM pg_constraint con
            WHERE con.contype = 'f' AND con.connamespace = current_schema()::regnamespace AND NOT con.condeferrable LOOP
    EXECUTE format('ALTER TABLE %s ALTER CONSTRAINT %I DEFERRABLE INITIALLY IMMEDIATE', c.tbl, c.conname);
  END LOOP;
END
$$;
