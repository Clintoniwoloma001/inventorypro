-- InventryPro — V12: two more ready-made roles for every business, and indexes for the activity log and staff reports.

-- Store Manager runs the branches they are assigned to; Inventory Manager looks after products and stock.
-- New businesses get them from RoleTemplate; existing businesses get them here. A business that already has a role
-- with the same code keeps its own.
INSERT INTO roles (tenant_id, code, name, description, is_system, created_at, updated_at)
SELECT t.id, v.code, v.name, v.description, TRUE, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)
  FROM tenants t
  JOIN (SELECT 'STORE_MANAGER' AS code, 'Store Manager' AS name,
               'Runs a branch: sales, stock, ordering and the activity of the staff in the branches they are given.' AS description
        UNION ALL
        SELECT 'INVENTORY_MANAGER', 'Inventory Manager', 'Looks after products, prices, stock counts, transfers and re-ordering.') v
 WHERE NOT EXISTS (SELECT 1 FROM roles r WHERE r.tenant_id = t.id AND r.code = v.code);

INSERT INTO role_permissions (tenant_id, role_id, permission_code)
SELECT r.tenant_id, r.id, p.code
  FROM roles r JOIN permissions p ON p.code IN (
       'dashboard.view', 'dashboard.financial', 'products.view', 'products.view_cost', 'inventory.view', 'inventory.movements',
       'inventory.adjust', 'inventory.transfer', 'inventory.stocktake', 'inventory.stocktake_approve', 'sales.create', 'sales.view_own',
       'sales.view_all', 'sales.credit', 'sales.discount_override', 'sales.cancel', 'quotations.manage', 'returns.create', 'returns.approve',
       'customers.view', 'customers.manage', 'customers.balances', 'receipts.create', 'suppliers.view', 'requisitions.create',
       'requisitions.approve', 'purchases.view', 'purchases.create', 'purchases.receive', 'expenses.view', 'expenses.create',
       'reports.sales', 'reports.inventory', 'reports.procurement', 'audit.view')
 WHERE r.code = 'STORE_MANAGER'
   AND NOT EXISTS (SELECT 1 FROM role_permissions x WHERE x.tenant_id = r.tenant_id AND x.role_id = r.id);

INSERT INTO role_permissions (tenant_id, role_id, permission_code)
SELECT r.tenant_id, r.id, p.code
  FROM roles r JOIN permissions p ON p.code IN (
       'dashboard.view', 'products.view', 'products.view_cost', 'products.manage', 'inventory.view', 'inventory.movements',
       'inventory.adjust', 'inventory.transfer', 'inventory.stocktake', 'inventory.stocktake_approve', 'inventory.import',
       'inventory.import_approve', 'suppliers.view', 'requisitions.create', 'requisitions.approve', 'purchases.view', 'purchases.create',
       'purchases.receive', 'reports.inventory', 'reports.procurement')
 WHERE r.code = 'INVENTORY_MANAGER'
   AND NOT EXISTS (SELECT 1 FROM role_permissions x WHERE x.tenant_id = r.tenant_id AND x.role_id = r.id);

-- Activity by person and by branch; staff sales figures.
CREATE INDEX ix_audit_user ON audit_logs (tenant_id, user_id, created_at);
CREATE INDEX ix_audit_branch ON audit_logs (tenant_id, branch_id, created_at);
CREATE INDEX ix_sales_branch_date ON sales (tenant_id, branch_id, sale_date);
CREATE INDEX ix_sales_created_by ON sales (tenant_id, created_by, sale_date);

-- Tills: each cashier opens a till with a float and closes it with a blind cash count. The expected cash is worked out
-- from the cash they took and paid out while it was open, so missing cash shows up as a shortage the owner is told about.
CREATE TABLE till_sessions (
  id              BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id       BIGINT        NOT NULL,
  branch_id       BIGINT        NOT NULL,
  user_id         BIGINT        NOT NULL,
  status          VARCHAR(10)   NOT NULL DEFAULT 'OPEN',
  opened_at       DATETIME(6)   NOT NULL,
  opening_float   DECIMAL(19,2) NOT NULL DEFAULT 0,
  auto_opened     BOOLEAN       NOT NULL DEFAULT FALSE,
  closed_at       DATETIME(6)   NULL,
  closed_by       BIGINT        NULL,
  cash_sales      DECIMAL(19,2) NULL,
  cash_received   DECIMAL(19,2) NULL,
  cash_paid_out   DECIMAL(19,2) NULL,
  cancelled_cash  DECIMAL(19,2) NULL,
  expected_cash   DECIMAL(19,2) NULL,
  counted_cash    DECIMAL(19,2) NULL,
  variance        DECIMAL(19,2) NULL,
  notes           VARCHAR(500)  NULL,
  open_flag       TINYINT       AS (IF(status = 'OPEN', 1, NULL)) STORED,
  UNIQUE KEY uk_till_sessions_tenant (tenant_id, id),
  UNIQUE KEY uk_till_one_open (tenant_id, user_id, branch_id, open_flag),
  KEY ix_till_branch (tenant_id, branch_id, opened_at),
  CONSTRAINT ck_till_status CHECK (status IN ('OPEN', 'CLOSED')),
  CONSTRAINT ck_till_float CHECK (opening_float >= 0 AND (counted_cash IS NULL OR counted_cash >= 0)),
  CONSTRAINT fk_till_tenant FOREIGN KEY (tenant_id) REFERENCES tenants (id),
  CONSTRAINT fk_till_branch FOREIGN KEY (tenant_id, branch_id) REFERENCES branches (tenant_id, id),
  CONSTRAINT fk_till_user FOREIGN KEY (tenant_id, user_id) REFERENCES users (tenant_id, id)
) ENGINE=InnoDB;

CREATE INDEX ix_audit_action ON audit_logs (tenant_id, action, created_at);
