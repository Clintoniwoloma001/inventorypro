-- InventryPro — V4: catalogue, units of measurement, stock ledger and stock documents.

CREATE TABLE units (
  id               BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id        BIGINT       NOT NULL,
  code             VARCHAR(20)  NOT NULL,
  name             VARCHAR(60)  NOT NULL,
  allows_fraction  BOOLEAN      NOT NULL DEFAULT FALSE,
  is_active        BOOLEAN      NOT NULL DEFAULT TRUE,
  created_by       BIGINT       NULL,
  created_at       DATETIME(6)  NOT NULL,
  updated_at       DATETIME(6)  NOT NULL,
  UNIQUE KEY uk_units_tenant (tenant_id, id),
  UNIQUE KEY uk_units_code (tenant_id, code),
  CONSTRAINT fk_units_tenant FOREIGN KEY (tenant_id) REFERENCES tenants (id)
) ENGINE=InnoDB;

CREATE TABLE product_categories (
  id           BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id    BIGINT       NOT NULL,
  name         VARCHAR(100) NOT NULL,
  sku_prefix   VARCHAR(10)  NULL,
  parent_id    BIGINT       NULL,
  is_active    BOOLEAN      NOT NULL DEFAULT TRUE,
  created_by   BIGINT       NULL,
  created_at   DATETIME(6)  NOT NULL,
  updated_at   DATETIME(6)  NOT NULL,
  UNIQUE KEY uk_categories_tenant (tenant_id, id),
  UNIQUE KEY uk_categories_name (tenant_id, name),
  CONSTRAINT fk_categories_tenant FOREIGN KEY (tenant_id) REFERENCES tenants (id),
  CONSTRAINT fk_categories_parent FOREIGN KEY (tenant_id, parent_id) REFERENCES product_categories (tenant_id, id)
) ENGINE=InnoDB;

CREATE TABLE products (
  id               BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id        BIGINT        NOT NULL,
  sku              VARCHAR(50)   NOT NULL,
  barcode          VARCHAR(60)   NULL,
  name             VARCHAR(180)  NOT NULL,
  description      VARCHAR(2000) NULL,
  category_id      BIGINT        NULL,
  brand            VARCHAR(80)   NULL,
  base_unit_id     BIGINT        NOT NULL,
  purchase_price   DECIMAL(19,2) NOT NULL DEFAULT 0,
  selling_price    DECIMAL(19,2) NOT NULL DEFAULT 0,
  wholesale_price  DECIMAL(19,2) NULL,
  reorder_level    DECIMAL(19,4) NOT NULL DEFAULT 0,
  reorder_quantity DECIMAL(19,4) NOT NULL DEFAULT 0,
  tax_code_id      BIGINT        NULL,
  is_stocked       BOOLEAN       NOT NULL DEFAULT TRUE,
  track_serial     BOOLEAN       NOT NULL DEFAULT FALSE,
  track_batch      BOOLEAN       NOT NULL DEFAULT FALSE,
  image_file_id    BIGINT        NULL,
  status           VARCHAR(20)   NOT NULL DEFAULT 'ACTIVE',
  deleted_at       DATETIME(6)   NULL,
  created_by       BIGINT        NULL,
  created_at       DATETIME(6)   NOT NULL,
  updated_at       DATETIME(6)   NOT NULL,
  UNIQUE KEY uk_products_tenant (tenant_id, id),
  UNIQUE KEY uk_products_sku (tenant_id, sku),
  UNIQUE KEY uk_products_barcode (tenant_id, barcode),
  KEY ix_products_name (tenant_id, name),
  KEY ix_products_category (tenant_id, category_id),
  CONSTRAINT fk_products_tenant FOREIGN KEY (tenant_id) REFERENCES tenants (id),
  CONSTRAINT fk_products_category FOREIGN KEY (tenant_id, category_id) REFERENCES product_categories (tenant_id, id),
  CONSTRAINT fk_products_unit FOREIGN KEY (tenant_id, base_unit_id) REFERENCES units (tenant_id, id),
  CONSTRAINT fk_products_tax FOREIGN KEY (tenant_id, tax_code_id) REFERENCES tax_codes (tenant_id, id),
  CONSTRAINT fk_products_image FOREIGN KEY (tenant_id, image_file_id) REFERENCES stored_files (tenant_id, id),
  CONSTRAINT ck_products_prices CHECK (purchase_price >= 0 AND selling_price >= 0 AND (wholesale_price IS NULL OR wholesale_price >= 0)),
  CONSTRAINT ck_products_tracking CHECK (NOT (track_serial AND track_batch)),
  CONSTRAINT ck_products_status CHECK (status IN ('ACTIVE','INACTIVE','ARCHIVED'))
) ENGINE=InnoDB;

-- Controlled conversions: 1 of this unit = factor base units of this product (e.g. 1 roll = 100 m).
CREATE TABLE product_units (
  id              BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id       BIGINT        NOT NULL,
  product_id      BIGINT        NOT NULL,
  unit_id         BIGINT        NOT NULL,
  factor          DECIMAL(19,4) NOT NULL,
  barcode         VARCHAR(60)   NULL,
  selling_price   DECIMAL(19,2) NULL,
  wholesale_price DECIMAL(19,2) NULL,
  is_active       BOOLEAN       NOT NULL DEFAULT TRUE,
  created_by      BIGINT        NULL,
  created_at      DATETIME(6)   NOT NULL,
  updated_at      DATETIME(6)   NOT NULL,
  UNIQUE KEY uk_product_units_tenant (tenant_id, id),
  UNIQUE KEY uk_product_units_unit (tenant_id, product_id, unit_id),
  UNIQUE KEY uk_product_units_barcode (tenant_id, barcode),
  CONSTRAINT fk_product_units_product FOREIGN KEY (tenant_id, product_id) REFERENCES products (tenant_id, id),
  CONSTRAINT fk_product_units_unit FOREIGN KEY (tenant_id, unit_id) REFERENCES units (tenant_id, id),
  CONSTRAINT ck_product_units_factor CHECK (factor > 0 AND factor <> 1)
) ENGINE=InnoDB;

-- Weighted average cost is held per product per warehouse: average = total_value / quantity.
CREATE TABLE stock_balances (
  id                 BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id          BIGINT        NOT NULL,
  product_id         BIGINT        NOT NULL,
  warehouse_id       BIGINT        NOT NULL,
  quantity           DECIMAL(19,4) NOT NULL DEFAULT 0,
  reserved_quantity  DECIMAL(19,4) NOT NULL DEFAULT 0,
  total_value        DECIMAL(19,2) NOT NULL DEFAULT 0,
  last_movement_id   BIGINT        NULL,
  updated_at         DATETIME(6)   NOT NULL,
  UNIQUE KEY uk_stock_balances (tenant_id, product_id, warehouse_id),
  KEY ix_stock_balances_wh (tenant_id, warehouse_id),
  CONSTRAINT fk_stock_bal_product FOREIGN KEY (tenant_id, product_id) REFERENCES products (tenant_id, id),
  CONSTRAINT fk_stock_bal_wh FOREIGN KEY (tenant_id, warehouse_id) REFERENCES warehouses (tenant_id, id),
  CONSTRAINT ck_stock_bal_qty CHECK (quantity >= 0),
  CONSTRAINT ck_stock_bal_reserved CHECK (reserved_quantity >= 0 AND reserved_quantity <= quantity),
  CONSTRAINT ck_stock_bal_value CHECK (total_value >= 0 AND (quantity > 0 OR total_value = 0))
) ENGINE=InnoDB;

-- Append-only stock ledger. quantity and value are signed, in base units and tenant currency.
CREATE TABLE stock_movements (
  id                BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id         BIGINT        NOT NULL,
  movement_type     VARCHAR(30)   NOT NULL,
  product_id        BIGINT        NOT NULL,
  warehouse_id      BIGINT        NOT NULL,
  branch_id         BIGINT        NOT NULL,
  movement_date     DATE          NOT NULL,
  quantity          DECIMAL(19,4) NOT NULL,
  value             DECIMAL(19,2) NOT NULL,
  unit_cost         DECIMAL(19,6) NOT NULL,
  balance_quantity  DECIMAL(19,4) NOT NULL,
  balance_value     DECIMAL(19,2) NOT NULL,
  entered_unit_id   BIGINT        NULL,
  entered_quantity  DECIMAL(19,4) NULL,
  batch_no          VARCHAR(60)   NULL,
  source_type       VARCHAR(30)   NOT NULL,
  source_id         BIGINT        NOT NULL,
  source_line_id    BIGINT        NULL,
  source_number     VARCHAR(40)   NULL,
  notes             VARCHAR(255)  NULL,
  created_by        BIGINT        NULL,
  created_at        DATETIME(6)   NOT NULL,
  UNIQUE KEY uk_stock_mov_tenant (tenant_id, id),
  KEY ix_stock_mov_product (tenant_id, product_id, warehouse_id, id),
  KEY ix_stock_mov_date (tenant_id, movement_date),
  KEY ix_stock_mov_source (tenant_id, source_type, source_id),
  KEY ix_stock_mov_batch (tenant_id, product_id, warehouse_id, batch_no),
  CONSTRAINT fk_stock_mov_product FOREIGN KEY (tenant_id, product_id) REFERENCES products (tenant_id, id),
  CONSTRAINT fk_stock_mov_wh FOREIGN KEY (tenant_id, warehouse_id) REFERENCES warehouses (tenant_id, id),
  CONSTRAINT fk_stock_mov_branch FOREIGN KEY (tenant_id, branch_id) REFERENCES branches (tenant_id, id),
  CONSTRAINT fk_stock_mov_unit FOREIGN KEY (tenant_id, entered_unit_id) REFERENCES units (tenant_id, id),
  CONSTRAINT fk_stock_mov_user FOREIGN KEY (tenant_id, created_by) REFERENCES users (tenant_id, id),
  CONSTRAINT ck_stock_mov_qty CHECK (quantity <> 0),
  CONSTRAINT ck_stock_mov_type CHECK (movement_type IN
    ('OPENING','PURCHASE_RECEIPT','PURCHASE_RETURN','SALE','SALE_RETURN','SALE_CANCEL',
     'TRANSFER_OUT','TRANSFER_IN','ADJUSTMENT_IN','ADJUSTMENT_OUT','DAMAGE','STOCKTAKE'))
) ENGINE=InnoDB;

CREATE TABLE product_serials (
  id            BIGINT      NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id     BIGINT      NOT NULL,
  product_id    BIGINT      NOT NULL,
  serial_no     VARCHAR(80) NOT NULL,
  status        VARCHAR(20) NOT NULL,
  warehouse_id  BIGINT      NULL,
  received_ref  VARCHAR(40) NULL,
  issued_ref    VARCHAR(40) NULL,
  sale_line_id  BIGINT      NULL,
  created_at    DATETIME(6) NOT NULL,
  updated_at    DATETIME(6) NOT NULL,
  UNIQUE KEY uk_serials (tenant_id, product_id, serial_no),
  KEY ix_serials_status (tenant_id, product_id, warehouse_id, status),
  KEY ix_serials_sale (tenant_id, sale_line_id),
  CONSTRAINT fk_serials_product FOREIGN KEY (tenant_id, product_id) REFERENCES products (tenant_id, id),
  CONSTRAINT fk_serials_wh FOREIGN KEY (tenant_id, warehouse_id) REFERENCES warehouses (tenant_id, id),
  CONSTRAINT ck_serials_status CHECK (status IN ('IN_STOCK','IN_TRANSIT','SOLD','RETURNED_TO_SUPPLIER','WRITTEN_OFF'))
) ENGINE=InnoDB;

CREATE TABLE product_batches (
  id           BIGINT      NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id    BIGINT      NOT NULL,
  product_id   BIGINT      NOT NULL,
  batch_no     VARCHAR(60) NOT NULL,
  expiry_date  DATE        NULL,
  created_at   DATETIME(6) NOT NULL,
  UNIQUE KEY uk_batches (tenant_id, product_id, batch_no),
  CONSTRAINT fk_batches_product FOREIGN KEY (tenant_id, product_id) REFERENCES products (tenant_id, id)
) ENGINE=InnoDB;

-- ---------------------------------------------------------------- stock documents

CREATE TABLE stock_adjustments (
  id               BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id        BIGINT        NOT NULL,
  adjustment_no    VARCHAR(30)   NOT NULL,
  warehouse_id     BIGINT        NOT NULL,
  branch_id        BIGINT        NOT NULL,
  adjustment_date  DATE          NOT NULL,
  reason           VARCHAR(30)   NOT NULL,
  notes            VARCHAR(500)  NULL,
  total_value      DECIMAL(19,2) NOT NULL DEFAULT 0,
  created_by       BIGINT        NULL,
  created_at       DATETIME(6)   NOT NULL,
  updated_at       DATETIME(6)   NOT NULL,
  UNIQUE KEY uk_adjustments_tenant (tenant_id, id),
  UNIQUE KEY uk_adjustments_no (tenant_id, adjustment_no),
  CONSTRAINT fk_adjustments_wh FOREIGN KEY (tenant_id, warehouse_id) REFERENCES warehouses (tenant_id, id),
  CONSTRAINT fk_adjustments_branch FOREIGN KEY (tenant_id, branch_id) REFERENCES branches (tenant_id, id),
  CONSTRAINT ck_adjustments_reason CHECK (reason IN ('DAMAGE','LOSS','THEFT','FOUND','CORRECTION','INTERNAL_USE','EXPIRED'))
) ENGINE=InnoDB;

CREATE TABLE stock_adjustment_lines (
  id             BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id      BIGINT        NOT NULL,
  adjustment_id  BIGINT        NOT NULL,
  line_no        INT           NOT NULL,
  product_id     BIGINT        NOT NULL,
  unit_id        BIGINT        NOT NULL,
  quantity       DECIMAL(19,4) NOT NULL,
  base_quantity  DECIMAL(19,4) NOT NULL,
  unit_cost      DECIMAL(19,6) NOT NULL,
  value          DECIMAL(19,2) NOT NULL,
  batch_no       VARCHAR(60)   NULL,
  UNIQUE KEY uk_adj_lines_tenant (tenant_id, id),
  CONSTRAINT fk_adj_lines_doc FOREIGN KEY (tenant_id, adjustment_id) REFERENCES stock_adjustments (tenant_id, id),
  CONSTRAINT fk_adj_lines_product FOREIGN KEY (tenant_id, product_id) REFERENCES products (tenant_id, id),
  CONSTRAINT fk_adj_lines_unit FOREIGN KEY (tenant_id, unit_id) REFERENCES units (tenant_id, id)
) ENGINE=InnoDB;

CREATE TABLE stock_transfers (
  id                 BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id          BIGINT        NOT NULL,
  transfer_no        VARCHAR(30)   NOT NULL,
  from_warehouse_id  BIGINT        NOT NULL,
  to_warehouse_id    BIGINT        NOT NULL,
  from_branch_id     BIGINT        NOT NULL,
  to_branch_id       BIGINT        NOT NULL,
  status             VARCHAR(20)   NOT NULL,
  dispatched_on      DATE          NOT NULL,
  received_on        DATE          NULL,
  total_value        DECIMAL(19,2) NOT NULL DEFAULT 0,
  notes              VARCHAR(500)  NULL,
  received_by        BIGINT        NULL,
  created_by         BIGINT        NULL,
  created_at         DATETIME(6)   NOT NULL,
  updated_at         DATETIME(6)   NOT NULL,
  UNIQUE KEY uk_transfers_tenant (tenant_id, id),
  UNIQUE KEY uk_transfers_no (tenant_id, transfer_no),
  CONSTRAINT fk_transfers_from FOREIGN KEY (tenant_id, from_warehouse_id) REFERENCES warehouses (tenant_id, id),
  CONSTRAINT fk_transfers_to FOREIGN KEY (tenant_id, to_warehouse_id) REFERENCES warehouses (tenant_id, id),
  CONSTRAINT fk_transfers_from_branch FOREIGN KEY (tenant_id, from_branch_id) REFERENCES branches (tenant_id, id),
  CONSTRAINT fk_transfers_to_branch FOREIGN KEY (tenant_id, to_branch_id) REFERENCES branches (tenant_id, id),
  CONSTRAINT ck_transfers_warehouses CHECK (from_warehouse_id <> to_warehouse_id),
  CONSTRAINT ck_transfers_status CHECK (status IN ('IN_TRANSIT','RECEIVED','CANCELLED'))
) ENGINE=InnoDB;

CREATE TABLE stock_transfer_lines (
  id             BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id      BIGINT        NOT NULL,
  transfer_id    BIGINT        NOT NULL,
  line_no        INT           NOT NULL,
  product_id     BIGINT        NOT NULL,
  unit_id        BIGINT        NOT NULL,
  quantity       DECIMAL(19,4) NOT NULL,
  base_quantity  DECIMAL(19,4) NOT NULL,
  value          DECIMAL(19,2) NOT NULL DEFAULT 0,
  batch_no       VARCHAR(60)   NULL,
  serials        JSON          NULL,
  UNIQUE KEY uk_transfer_lines_tenant (tenant_id, id),
  CONSTRAINT fk_transfer_lines_doc FOREIGN KEY (tenant_id, transfer_id) REFERENCES stock_transfers (tenant_id, id),
  CONSTRAINT fk_transfer_lines_product FOREIGN KEY (tenant_id, product_id) REFERENCES products (tenant_id, id),
  CONSTRAINT fk_transfer_lines_unit FOREIGN KEY (tenant_id, unit_id) REFERENCES units (tenant_id, id)
) ENGINE=InnoDB;

CREATE TABLE stocktakes (
  id            BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id     BIGINT        NOT NULL,
  stocktake_no  VARCHAR(30)   NOT NULL,
  warehouse_id  BIGINT        NOT NULL,
  branch_id     BIGINT        NOT NULL,
  count_date    DATE          NOT NULL,
  status        VARCHAR(20)   NOT NULL,
  notes         VARCHAR(500)  NULL,
  approved_by   BIGINT        NULL,
  approved_at   DATETIME(6)   NULL,
  created_by    BIGINT        NULL,
  created_at    DATETIME(6)   NOT NULL,
  updated_at    DATETIME(6)   NOT NULL,
  UNIQUE KEY uk_stocktakes_tenant (tenant_id, id),
  UNIQUE KEY uk_stocktakes_no (tenant_id, stocktake_no),
  CONSTRAINT fk_stocktakes_wh FOREIGN KEY (tenant_id, warehouse_id) REFERENCES warehouses (tenant_id, id),
  CONSTRAINT fk_stocktakes_branch FOREIGN KEY (tenant_id, branch_id) REFERENCES branches (tenant_id, id),
  CONSTRAINT ck_stocktakes_status CHECK (status IN ('COUNTING','SUBMITTED','APPROVED','CANCELLED'))
) ENGINE=InnoDB;

CREATE TABLE stocktake_lines (
  id                 BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id          BIGINT        NOT NULL,
  stocktake_id       BIGINT        NOT NULL,
  product_id         BIGINT        NOT NULL,
  system_quantity    DECIMAL(19,4) NOT NULL,
  counted_quantity   DECIMAL(19,4) NULL,
  variance_quantity  DECIMAL(19,4) NULL,
  variance_value     DECIMAL(19,2) NULL,
  notes              VARCHAR(255)  NULL,
  UNIQUE KEY uk_stocktake_lines (tenant_id, stocktake_id, product_id),
  CONSTRAINT fk_stocktake_lines_doc FOREIGN KEY (tenant_id, stocktake_id) REFERENCES stocktakes (tenant_id, id),
  CONSTRAINT fk_stocktake_lines_product FOREIGN KEY (tenant_id, product_id) REFERENCES products (tenant_id, id),
  CONSTRAINT ck_stocktake_counted CHECK (counted_quantity IS NULL OR counted_quantity >= 0)
) ENGINE=InnoDB;

-- ---------------------------------------------------------------- paper-record migration (opening balances)

CREATE TABLE import_batches (
  id             BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id      BIGINT        NOT NULL,
  import_no      VARCHAR(30)   NOT NULL,
  file_name      VARCHAR(255)  NOT NULL,
  file_id        BIGINT        NULL,
  branch_id      BIGINT        NOT NULL,
  warehouse_id   BIGINT        NOT NULL,
  as_of_date     DATE          NOT NULL,
  status         VARCHAR(20)   NOT NULL,
  total_rows     INT           NOT NULL DEFAULT 0,
  error_rows     INT           NOT NULL DEFAULT 0,
  stock_value    DECIMAL(19,2) NOT NULL DEFAULT 0,
  receivables    DECIMAL(19,2) NOT NULL DEFAULT 0,
  payables       DECIMAL(19,2) NOT NULL DEFAULT 0,
  approved_by    BIGINT        NULL,
  approved_at    DATETIME(6)   NULL,
  created_by     BIGINT        NULL,
  created_at     DATETIME(6)   NOT NULL,
  updated_at     DATETIME(6)   NOT NULL,
  UNIQUE KEY uk_imports_tenant (tenant_id, id),
  UNIQUE KEY uk_imports_no (tenant_id, import_no),
  CONSTRAINT fk_imports_file FOREIGN KEY (tenant_id, file_id) REFERENCES stored_files (tenant_id, id),
  CONSTRAINT fk_imports_wh FOREIGN KEY (tenant_id, warehouse_id) REFERENCES warehouses (tenant_id, id),
  CONSTRAINT fk_imports_branch FOREIGN KEY (tenant_id, branch_id) REFERENCES branches (tenant_id, id),
  CONSTRAINT ck_imports_status CHECK (status IN ('INVALID','VALIDATED','APPROVED','REJECTED'))
) ENGINE=InnoDB;

CREATE TABLE import_rows (
  id          BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id   BIGINT       NOT NULL,
  import_id   BIGINT       NOT NULL,
  sheet       VARCHAR(30)  NOT NULL,
  row_no      INT          NOT NULL,
  data        JSON         NOT NULL,
  errors      JSON         NULL,
  warnings    JSON         NULL,
  result_ref  VARCHAR(60)  NULL,
  UNIQUE KEY uk_import_rows (tenant_id, import_id, sheet, row_no),
  CONSTRAINT fk_import_rows_batch FOREIGN KEY (tenant_id, import_id) REFERENCES import_batches (tenant_id, id)
) ENGINE=InnoDB;
