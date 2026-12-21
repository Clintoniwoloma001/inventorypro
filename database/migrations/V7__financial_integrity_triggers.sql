-- InventryPro — V7: database-level protection for ledgers.
--
-- Posted journals, stock movements, tax transactions and audit logs are append-only. The application has no
-- code path that edits them; these triggers stop anyone (or any future code) from doing so by accident.
--
-- Creating triggers needs the TRIGGER privilege and, when binary logging is on, log_bin_trust_function_creators=1
-- (see docs/MYSQL_DATABASE.md). The @inventrypro_restore session variable is set only by scripts/db-import.sh
-- during a data-only restore, where rows are loaded after the triggers already exist.

DELIMITER //

CREATE TRIGGER trg_journal_entries_bi BEFORE INSERT ON journal_entries FOR EACH ROW
BEGIN
  IF @inventrypro_restore IS NULL AND NOT EXISTS (
       SELECT 1 FROM accounting_periods p
        WHERE p.tenant_id = NEW.tenant_id AND p.id = NEW.period_id AND p.status = 'OPEN'
          AND NEW.entry_date BETWEEN p.period_start AND p.period_end) THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Journal date is outside an open accounting period';
  END IF;
END//

CREATE TRIGGER trg_journal_entries_bu BEFORE UPDATE ON journal_entries FOR EACH ROW
BEGIN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Posted journal entries are immutable; post a reversal';
END//

CREATE TRIGGER trg_journal_entries_bd BEFORE DELETE ON journal_entries FOR EACH ROW
BEGIN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Posted journal entries cannot be deleted; post a reversal';
END//

CREATE TRIGGER trg_journal_lines_bu BEFORE UPDATE ON journal_lines FOR EACH ROW
BEGIN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Posted journal lines are immutable; post a reversal';
END//

CREATE TRIGGER trg_journal_lines_bd BEFORE DELETE ON journal_lines FOR EACH ROW
BEGIN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Posted journal lines cannot be deleted; post a reversal';
END//

CREATE TRIGGER trg_stock_movements_bu BEFORE UPDATE ON stock_movements FOR EACH ROW
BEGIN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Stock movements are immutable; post a correcting movement';
END//

CREATE TRIGGER trg_stock_movements_bd BEFORE DELETE ON stock_movements FOR EACH ROW
BEGIN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Stock movements cannot be deleted; post a correcting movement';
END//

-- A balance may only change to the exact figures recorded on a new movement for the same product and warehouse.
CREATE TRIGGER trg_stock_balances_bi BEFORE INSERT ON stock_balances FOR EACH ROW
BEGIN
  IF @inventrypro_restore IS NULL AND (NEW.quantity <> 0 OR NEW.total_value <> 0 OR NEW.reserved_quantity <> 0) THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Stock balances must start at zero';
  END IF;
END//

CREATE TRIGGER trg_stock_balances_bu BEFORE UPDATE ON stock_balances FOR EACH ROW
BEGIN
  IF (NEW.quantity <> OLD.quantity OR NEW.total_value <> OLD.total_value) THEN
    IF NEW.last_movement_id IS NULL OR NEW.last_movement_id <=> OLD.last_movement_id OR NOT EXISTS (
         SELECT 1 FROM stock_movements m
          WHERE m.tenant_id = NEW.tenant_id AND m.id = NEW.last_movement_id
            AND m.product_id = NEW.product_id AND m.warehouse_id = NEW.warehouse_id
            AND m.balance_quantity = NEW.quantity AND m.balance_value = NEW.total_value) THEN
      SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Stock balance change has no matching stock movement';
    END IF;
  END IF;
END//

CREATE TRIGGER trg_tax_transactions_bu BEFORE UPDATE ON tax_transactions FOR EACH ROW
BEGIN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Tax transactions are immutable';
END//

CREATE TRIGGER trg_tax_transactions_bd BEFORE DELETE ON tax_transactions FOR EACH ROW
BEGIN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Tax transactions cannot be deleted';
END//

CREATE TRIGGER trg_audit_logs_bu BEFORE UPDATE ON audit_logs FOR EACH ROW
BEGIN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Audit logs are immutable';
END//

CREATE TRIGGER trg_audit_logs_bd BEFORE DELETE ON audit_logs FOR EACH ROW
BEGIN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Audit logs cannot be deleted';
END//

CREATE TRIGGER trg_platform_audit_logs_bu BEFORE UPDATE ON platform_audit_logs FOR EACH ROW
BEGIN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Audit logs are immutable';
END//

CREATE TRIGGER trg_platform_audit_logs_bd BEFORE DELETE ON platform_audit_logs FOR EACH ROW
BEGIN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Audit logs cannot be deleted';
END//

DELIMITER ;
