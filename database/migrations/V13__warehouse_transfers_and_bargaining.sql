-- InventryPro — V13: bargaining at the till, the owner's warehouse, and warehouse-to-shop transfers confirmed by the shop.

-- ---------------------------------------------------------------- bargaining
-- Staff with sales.negotiate may agree a price with the customer, down to the product's lowest price (min_price).
-- Going below it needs sales.price_override. The list price is kept on each sale line, so reports show what was given away.
INSERT INTO permissions (code, module, description, sort_order) VALUES
  ('sales.negotiate', 'Sales', 'Agree the price with the customer (bargain), down to each product''s lowest price', 44),
  ('warehouse.manage', 'Inventory', 'The warehouse: its stock, sending goods to shops, and ordering into it (owner only)', 31);

INSERT INTO role_permissions (tenant_id, role_id, permission_code)
SELECT r.tenant_id, r.id, 'sales.negotiate' FROM roles r
 WHERE r.code IN ('BUSINESS_ADMINISTRATOR', 'STORE_MANAGER', 'SALES_REPRESENTATIVE', 'CASHIER')
   AND NOT EXISTS (SELECT 1 FROM role_permissions x WHERE x.tenant_id = r.tenant_id AND x.role_id = r.id AND x.permission_code = 'sales.negotiate');

ALTER TABLE products
  ADD COLUMN min_price DECIMAL(19,2) NULL AFTER wholesale_price,
  ADD COLUMN warehouse_reorder_level DECIMAL(19,4) NULL AFTER reorder_quantity,
  ADD COLUMN warehouse_reorder_quantity DECIMAL(19,4) NULL AFTER warehouse_reorder_level,
  ADD CONSTRAINT ck_products_min_price CHECK (min_price IS NULL OR min_price >= 0);

ALTER TABLE sale_lines ADD COLUMN list_price DECIMAL(19,2) NULL AFTER unit_price;
-- Earlier sales were sold at the list price unless a manager changed it; that difference was not kept.
UPDATE sale_lines SET list_price = unit_price WHERE list_price IS NULL;

-- ---------------------------------------------------------------- warehouses
-- A store is a SHOP (sells, seen by its branch's staff) or a WAREHOUSE (holds stock for the shops; only the owner sees it).
ALTER TABLE warehouses
  ADD COLUMN kind VARCHAR(12) NOT NULL DEFAULT 'SHOP' AFTER name,
  ADD CONSTRAINT ck_warehouses_kind CHECK (kind IN ('SHOP', 'WAREHOUSE'));

-- ---------------------------------------------------------------- transfers
-- REQUESTED: a shop asked for stock from the warehouse. IN_TRANSIT: the owner sent it (stock left the warehouse).
-- RECEIVED: the shop confirmed what arrived (any shortfall is written off and flagged). CANCELLED: withdrawn or returned.
ALTER TABLE stock_transfers DROP CHECK ck_transfers_status;
ALTER TABLE stock_transfers
  MODIFY dispatched_on DATE NULL,
  ADD COLUMN requested_by BIGINT NULL AFTER notes,
  ADD COLUMN requested_at DATETIME(6) NULL AFTER requested_by,
  ADD COLUMN dispatched_by BIGINT NULL AFTER requested_at,
  ADD COLUMN dispatched_at DATETIME(6) NULL AFTER dispatched_by,
  ADD COLUMN received_at DATETIME(6) NULL AFTER received_by,
  ADD COLUMN received_value DECIMAL(19,2) NULL AFTER total_value,
  ADD COLUMN shortage_value DECIMAL(19,2) NOT NULL DEFAULT 0 AFTER received_value,
  ADD COLUMN receipt_notes VARCHAR(500) NULL AFTER notes,
  ADD COLUMN cancelled_by BIGINT NULL,
  ADD COLUMN cancelled_at DATETIME(6) NULL,
  ADD CONSTRAINT ck_transfers_status CHECK (status IN ('REQUESTED', 'IN_TRANSIT', 'RECEIVED', 'CANCELLED')),
  ADD KEY ix_transfers_to (tenant_id, to_warehouse_id, status),
  ADD KEY ix_transfers_status (tenant_id, status, id),
  ADD CONSTRAINT fk_transfers_requested_by FOREIGN KEY (tenant_id, requested_by) REFERENCES users (tenant_id, id),
  ADD CONSTRAINT fk_transfers_dispatched_by FOREIGN KEY (tenant_id, dispatched_by) REFERENCES users (tenant_id, id),
  ADD CONSTRAINT fk_transfers_received_by FOREIGN KEY (tenant_id, received_by) REFERENCES users (tenant_id, id);

ALTER TABLE stock_transfer_lines
  ADD COLUMN requested_quantity DECIMAL(19,4) NULL AFTER base_quantity,
  ADD COLUMN received_quantity DECIMAL(19,4) NULL AFTER requested_quantity,
  ADD COLUMN received_value DECIMAL(19,2) NULL AFTER value,
  ADD KEY ix_transfer_lines_doc (tenant_id, transfer_id, line_no);
