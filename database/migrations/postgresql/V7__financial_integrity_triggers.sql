-- InventryPro — V7: database-level protection for ledgers.
--
-- Posted journals, stock movements, tax transactions and audit logs are append-only. The application has no
-- code path that edits them; these triggers stop anyone (or any future code) from doing so by accident.
--
-- Creating triggers needs the TRIGGER privilege and, when binary logging is on, log_bin_trust_function_creators=1
-- (see docs/MYSQL_DATABASE.md). The @inventrypro_restore session variable is set only by scripts/db-import.sh
-- during a data-only restore, where rows are loaded after the triggers already exist.

