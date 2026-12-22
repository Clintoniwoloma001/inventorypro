-- InventryPro — V7: database-level protection for ledgers.
--
-- Posted journals, stock movements, tax transactions and audit logs are append-only. The application has no
-- code path that edits them; these triggers stop anyone (or any future code) from doing so by accident.
--
-- The inventrypro.restore setting is set only during a data-only restore (SET inventrypro.restore = 'on'), where
-- rows are loaded after the triggers already exist.

-- Rejects the change with the message given as the trigger's argument.
CREATE FUNCTION trg_reject_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION USING ERRCODE = '45000', MESSAGE = TG_ARGV[0];
END
$$;

CREATE FUNCTION trg_journal_entries_open_period() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF COALESCE(current_setting('inventrypro.restore', true), '') = '' AND NOT EXISTS (
       SELECT 1 FROM accounting_periods p
        WHERE p.tenant_id = NEW.tenant_id AND p.id = NEW.period_id AND p.status = 'OPEN'
          AND NEW.entry_date BETWEEN p.period_start AND p.period_end) THEN
    RAISE EXCEPTION USING ERRCODE = '45000', MESSAGE = 'Journal date is outside an open accounting period';
  END IF;
  RETURN NEW;
END
$$;

CREATE TRIGGER trg_journal_entries_bi BEFORE INSERT ON journal_entries FOR EACH ROW
  EXECUTE FUNCTION trg_journal_entries_open_period();
CREATE TRIGGER trg_journal_entries_bu BEFORE UPDATE ON journal_entries FOR EACH ROW
  EXECUTE FUNCTION trg_reject_change('Posted journal entries are immutable; post a reversal');
CREATE TRIGGER trg_journal_entries_bd BEFORE DELETE ON journal_entries FOR EACH ROW
  EXECUTE FUNCTION trg_reject_change('Posted journal entries cannot be deleted; post a reversal');

CREATE TRIGGER trg_journal_lines_bu BEFORE UPDATE ON journal_lines FOR EACH ROW
  EXECUTE FUNCTION trg_reject_change('Posted journal lines are immutable; post a reversal');
CREATE TRIGGER trg_journal_lines_bd BEFORE DELETE ON journal_lines FOR EACH ROW
  EXECUTE FUNCTION trg_reject_change('Posted journal lines cannot be deleted; post a reversal');

CREATE TRIGGER trg_stock_movements_bu BEFORE UPDATE ON stock_movements FOR EACH ROW
  EXECUTE FUNCTION trg_reject_change('Stock movements are immutable; post a correcting movement');
CREATE TRIGGER trg_stock_movements_bd BEFORE DELETE ON stock_movements FOR EACH ROW
  EXECUTE FUNCTION trg_reject_change('Stock movements cannot be deleted; post a correcting movement');

-- A balance may only change to the exact figures recorded on a new movement for the same product and warehouse.
CREATE FUNCTION trg_stock_balances_start_zero() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF COALESCE(current_setting('inventrypro.restore', true), '') = ''
     AND (NEW.quantity <> 0 OR NEW.total_value <> 0 OR NEW.reserved_quantity <> 0) THEN
    RAISE EXCEPTION USING ERRCODE = '45000', MESSAGE = 'Stock balances must start at zero';
  END IF;
  RETURN NEW;
END
$$;

CREATE FUNCTION trg_stock_balances_match_movement() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF (NEW.quantity <> OLD.quantity OR NEW.total_value <> OLD.total_value) THEN
    IF NEW.last_movement_id IS NULL OR NEW.last_movement_id IS NOT DISTINCT FROM OLD.last_movement_id OR NOT EXISTS (
         SELECT 1 FROM stock_movements m
          WHERE m.tenant_id = NEW.tenant_id AND m.id = NEW.last_movement_id
            AND m.product_id = NEW.product_id AND m.warehouse_id = NEW.warehouse_id
            AND m.balance_quantity = NEW.quantity AND m.balance_value = NEW.total_value) THEN
      RAISE EXCEPTION USING ERRCODE = '45000', MESSAGE = 'Stock balance change has no matching stock movement';
    END IF;
  END IF;
  RETURN NEW;
END
$$;

CREATE TRIGGER trg_stock_balances_bi BEFORE INSERT ON stock_balances FOR EACH ROW
  EXECUTE FUNCTION trg_stock_balances_start_zero();
CREATE TRIGGER trg_stock_balances_bu BEFORE UPDATE ON stock_balances FOR EACH ROW
  EXECUTE FUNCTION trg_stock_balances_match_movement();

CREATE TRIGGER trg_tax_transactions_bu BEFORE UPDATE ON tax_transactions FOR EACH ROW
  EXECUTE FUNCTION trg_reject_change('Tax transactions are immutable');
CREATE TRIGGER trg_tax_transactions_bd BEFORE DELETE ON tax_transactions FOR EACH ROW
  EXECUTE FUNCTION trg_reject_change('Tax transactions cannot be deleted');

CREATE TRIGGER trg_audit_logs_bu BEFORE UPDATE ON audit_logs FOR EACH ROW
  EXECUTE FUNCTION trg_reject_change('Audit logs are immutable');
CREATE TRIGGER trg_audit_logs_bd BEFORE DELETE ON audit_logs FOR EACH ROW
  EXECUTE FUNCTION trg_reject_change('Audit logs cannot be deleted');

CREATE TRIGGER trg_platform_audit_logs_bu BEFORE UPDATE ON platform_audit_logs FOR EACH ROW
  EXECUTE FUNCTION trg_reject_change('Audit logs are immutable');
CREATE TRIGGER trg_platform_audit_logs_bd BEFORE DELETE ON platform_audit_logs FOR EACH ROW
  EXECUTE FUNCTION trg_reject_change('Audit logs cannot be deleted');
