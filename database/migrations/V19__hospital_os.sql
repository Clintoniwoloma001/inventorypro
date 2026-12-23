-- InventryPro — V19: Hospital OS, a second product on the same platform.
--
-- A hospital is a tenant whose product is HOSPITAL. It shares sign-in, users, roles, branches, products, stock ledger,
-- suppliers, purchasing, accounts, files, notifications, audit and subscriptions with Business OS; the tables below hold
-- what only a hospital needs. Nothing existing is removed or rewritten: every current tenant and plan stays BUSINESS.

-- ================================================================ products on the platform
ALTER TABLE tenants
  ADD COLUMN product VARCHAR(12) NOT NULL DEFAULT 'BUSINESS',
  ADD COLUMN is_demo BOOLEAN NOT NULL DEFAULT FALSE,
  ADD CONSTRAINT ck_tenants_product CHECK (product IN ('BUSINESS', 'HOSPITAL'));
CREATE INDEX ix_tenants_product ON tenants (product, status);

ALTER TABLE subscription_plans
  ADD COLUMN product VARCHAR(12) NOT NULL DEFAULT 'BUSINESS',
  ADD COLUMN discount_percent DECIMAL(5,2) NOT NULL DEFAULT 0,
  ADD COLUMN intro_percent DECIMAL(5,2) NOT NULL DEFAULT 0,
  ADD CONSTRAINT ck_plans_product CHECK (product IN ('BUSINESS', 'HOSPITAL')),
  ADD CONSTRAINT ck_plans_discount CHECK (discount_percent BETWEEN 0 AND 100 AND intro_percent BETWEEN 0 AND 100);

-- Which product a permission belongs to. SHARED ones mean the same thing in both.
ALTER TABLE permissions
  ADD COLUMN product VARCHAR(12) NOT NULL DEFAULT 'SHARED',
  ADD CONSTRAINT ck_permissions_product CHECK (product IN ('SHARED', 'BUSINESS', 'HOSPITAL'));
UPDATE permissions SET product = 'BUSINESS'
 WHERE code LIKE 'sales.%' OR code LIKE 'returns.%' OR code LIKE 'customers.%' OR code LIKE 'whatsapp.%'
    OR code IN ('quotations.manage', 'receipts.create', 'warehouse.manage', 'reports.sales');

INSERT INTO permissions (code, module, description, sort_order, product) VALUES
 ('hospital.staff.view',          'People',       'View the staff directory and staff records', 200, 'HOSPITAL'),
 ('hospital.staff.manage',        'People',       'Add and edit staff, departments and staff documents', 201, 'HOSPITAL'),
 ('hospital.attendance.self',     'Attendance',   'Clock in and out and see own attendance', 210, 'HOSPITAL'),
 ('hospital.attendance.view',     'Attendance',   'View attendance of staff', 211, 'HOSPITAL'),
 ('hospital.attendance.approve',  'Attendance',   'Approve attendance corrections', 212, 'HOSPITAL'),
 ('hospital.attendance.manage',   'Attendance',   'Set attendance locations and rules', 213, 'HOSPITAL'),
 ('hospital.shifts.manage',       'Shifts',       'Set up shifts and publish rosters', 220, 'HOSPITAL'),
 ('hospital.leave.self',          'Leave',        'Request leave and see own balances', 230, 'HOSPITAL'),
 ('hospital.leave.approve',       'Leave',        'Approve or reject leave', 231, 'HOSPITAL'),
 ('hospital.leave.manage',        'Leave',        'Set leave types and balances', 232, 'HOSPITAL'),
 ('hospital.patients.view',       'Dispensing',   'View the patient register', 240, 'HOSPITAL'),
 ('hospital.patients.manage',     'Dispensing',   'Register and edit patients', 241, 'HOSPITAL'),
 ('hospital.dispensing.view',     'Dispensing',   'View what was dispensed, to whom and by whom', 242, 'HOSPITAL'),
 ('hospital.dispensing.create',   'Dispensing',   'Dispense drugs and consumables to patients', 243, 'HOSPITAL'),
 ('hospital.dispensing.early',    'Dispensing',   'Dispense before the refill date (a reason is always recorded)', 244, 'HOSPITAL'),
 ('hospital.stock.issue',         'Stores',       'Issue stock to departments', 250, 'HOSPITAL'),
 ('hospital.stock.manage',        'Stores',       'Enter opening stock, adjust, count and transfer stock between stores', 251, 'HOSPITAL'),
 ('hospital.quotations.manage',   'Procurement',  'Record and compare supplier quotations', 260, 'HOSPITAL'),
 ('hospital.procurement.view_all','Procurement',  'View requisitions of every department', 261, 'HOSPITAL'),
 ('hospital.workflows.manage',    'Approvals',    'Configure approval workflows', 270, 'HOSPITAL'),
 ('hospital.expenses.request',    'Expenses',     'Submit expense and petty cash requests', 280, 'HOSPITAL'),
 ('hospital.expenses.pay',        'Expenses',     'Pay approved expense requests', 281, 'HOSPITAL'),
 ('hospital.reports.view',        'Reports',      'View and export hospital reports', 290, 'HOSPITAL');

-- Modules a platform administrator switched on or off for one tenant, on top of what its plan includes.
CREATE TABLE tenant_modules (
  tenant_id   BIGINT       NOT NULL,
  module_key  VARCHAR(50)  NOT NULL,
  enabled     BOOLEAN      NOT NULL,
  reason      VARCHAR(255) NULL,
  updated_by  BIGINT       NULL,
  updated_at  TIMESTAMP(6) NOT NULL,
  PRIMARY KEY (tenant_id, module_key),
  CONSTRAINT fk_tenant_modules_tenant FOREIGN KEY (tenant_id) REFERENCES tenants (id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT fk_tenant_modules_admin FOREIGN KEY (updated_by) REFERENCES platform_admins (id) DEFERRABLE INITIALLY IMMEDIATE
);

-- ================================================================ branding (either product)
CREATE TABLE tenant_branding (
  tenant_id         BIGINT       NOT NULL PRIMARY KEY,
  slug              VARCHAR(60)  NOT NULL,
  display_name      VARCHAR(160) NULL,
  logo_file_id      BIGINT       NULL,
  favicon_file_id   BIGINT       NULL,
  primary_colour    VARCHAR(7)   NOT NULL DEFAULT '#0B2A4A',
  secondary_colour  VARCHAR(7)   NOT NULL DEFAULT '#0E7C86',
  accent_colour     VARCHAR(7)   NOT NULL DEFAULT '#2BA8A2',
  sidebar_style     VARCHAR(10)  NOT NULL DEFAULT 'DARK',
  login_heading     VARCHAR(120) NULL,
  login_message     VARCHAR(400) NULL,
  header_text       VARCHAR(160) NULL,
  footer_text       VARCHAR(300) NULL,
  contact_line      VARCHAR(300) NULL,
  updated_at        TIMESTAMP(6) NOT NULL,
  CONSTRAINT uk_branding_slug UNIQUE (slug),
  CONSTRAINT fk_branding_tenant FOREIGN KEY (tenant_id) REFERENCES tenants (id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT fk_branding_logo FOREIGN KEY (tenant_id, logo_file_id) REFERENCES stored_files (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT fk_branding_favicon FOREIGN KEY (tenant_id, favicon_file_id) REFERENCES stored_files (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT ck_branding_slug CHECK (slug ~ '^[a-z0-9][a-z0-9-]{1,58}[a-z0-9]$'),
  CONSTRAINT ck_branding_colours CHECK (primary_colour ~ '^#[0-9A-Fa-f]{6}$' AND secondary_colour ~ '^#[0-9A-Fa-f]{6}$' AND accent_colour ~ '^#[0-9A-Fa-f]{6}$'),
  CONSTRAINT ck_branding_sidebar CHECK (sidebar_style IN ('DARK', 'LIGHT', 'BRAND'))
);

-- ================================================================ hospital profile and rules
CREATE TABLE hospital_profiles (
  tenant_id                 BIGINT       NOT NULL PRIMARY KEY,
  hospital_type             VARCHAR(30)  NOT NULL DEFAULT 'GENERAL',
  contact_person            VARCHAR(120) NULL,
  website                   VARCHAR(200) NULL,
  late_grace_minutes        INT          NOT NULL DEFAULT 10,
  early_grace_minutes       INT          NOT NULL DEFAULT 10,
  clock_in_early_minutes    INT          NOT NULL DEFAULT 60,
  missing_out_after_minutes INT          NOT NULL DEFAULT 240,
  max_accuracy_m            INT          NOT NULL DEFAULT 100,
  allow_unscheduled         BOOLEAN      NOT NULL DEFAULT TRUE,
  refill_tolerance_days     INT          NOT NULL DEFAULT 0,
  updated_at                TIMESTAMP(6) NOT NULL,
  CONSTRAINT fk_hospital_tenant FOREIGN KEY (tenant_id) REFERENCES tenants (id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT ck_hospital_type CHECK (hospital_type IN ('GENERAL','SPECIALIST','TEACHING','CLINIC','MATERNITY','DIAGNOSTIC','PRIMARY_CARE','OTHER')),
  CONSTRAINT ck_hospital_rules CHECK (late_grace_minutes BETWEEN 0 AND 240 AND early_grace_minutes BETWEEN 0 AND 240 AND clock_in_early_minutes BETWEEN 0 AND 720
    AND missing_out_after_minutes BETWEEN 15 AND 1440 AND max_accuracy_m BETWEEN 5 AND 1000 AND refill_tolerance_days BETWEEN 0 AND 30)
);

-- ================================================================ people
CREATE TABLE departments (
  id                BIGINT       NOT NULL GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
  tenant_id         BIGINT       NOT NULL,
  code              VARCHAR(20)  NOT NULL,
  name              VARCHAR(120) NOT NULL,
  head_employee_id  BIGINT       NULL,
  status            VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE',
  created_by        BIGINT       NULL,
  created_at        TIMESTAMP(6) NOT NULL,
  updated_at        TIMESTAMP(6) NOT NULL,
  CONSTRAINT uk_departments_tenant UNIQUE (tenant_id, id),
  CONSTRAINT uk_departments_code UNIQUE (tenant_id, code),
  CONSTRAINT fk_departments_tenant FOREIGN KEY (tenant_id) REFERENCES tenants (id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT fk_departments_head FOREIGN KEY (tenant_id, head_employee_id) REFERENCES employees (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT ck_departments_status CHECK (status IN ('ACTIVE','INACTIVE'))
);

ALTER TABLE employees
  ADD COLUMN department_id BIGINT NULL,
  ADD COLUMN manager_id BIGINT NULL,
  ADD COLUMN employment_type VARCHAR(20) NULL,
  ADD COLUMN gender VARCHAR(20) NULL,
  ADD COLUMN date_of_birth DATE NULL,
  ADD COLUMN address_line VARCHAR(255) NULL,
  ADD COLUMN licence_no VARCHAR(60) NULL,
  ADD COLUMN emergency_name VARCHAR(120) NULL,
  ADD COLUMN emergency_phone VARCHAR(40) NULL,
  ADD COLUMN emergency_relationship VARCHAR(60) NULL,
  ADD COLUMN photo_file_id BIGINT NULL,
  ADD CONSTRAINT fk_employees_department FOREIGN KEY (tenant_id, department_id) REFERENCES departments (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  ADD CONSTRAINT fk_employees_manager FOREIGN KEY (tenant_id, manager_id) REFERENCES employees (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  ADD CONSTRAINT fk_employees_photo FOREIGN KEY (tenant_id, photo_file_id) REFERENCES stored_files (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE;
CREATE INDEX ix_employees_department ON employees (tenant_id, department_id, status);
CREATE INDEX ix_employees_user ON employees (tenant_id, user_id);

CREATE TABLE employee_status_history (
  id            BIGINT       NOT NULL GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
  tenant_id     BIGINT       NOT NULL,
  employee_id   BIGINT       NOT NULL,
  from_status   VARCHAR(20)  NULL,
  to_status     VARCHAR(20)  NOT NULL,
  effective_on  DATE         NOT NULL,
  reason        VARCHAR(255) NULL,
  changed_by    BIGINT       NULL,
  created_at    TIMESTAMP(6) NOT NULL,
  CONSTRAINT fk_emp_history_employee FOREIGN KEY (tenant_id, employee_id) REFERENCES employees (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT fk_emp_history_user FOREIGN KEY (tenant_id, changed_by) REFERENCES users (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE
);
CREATE INDEX ix_emp_history ON employee_status_history (tenant_id, employee_id, id);

-- Files attached to staff, suppliers, requisitions, leave and expenses.
CREATE TABLE hospital_documents (
  id           BIGINT       NOT NULL GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
  tenant_id    BIGINT       NOT NULL,
  entity_type  VARCHAR(30)  NOT NULL,
  entity_id    BIGINT       NOT NULL,
  file_id      BIGINT       NOT NULL,
  title        VARCHAR(160) NOT NULL,
  expires_on   DATE         NULL,
  removed_at   TIMESTAMP(6) NULL,
  removed_by   BIGINT       NULL,
  created_by   BIGINT       NULL,
  created_at   TIMESTAMP(6) NOT NULL,
  updated_at   TIMESTAMP(6) NOT NULL,
  CONSTRAINT uk_hospital_documents_tenant UNIQUE (tenant_id, id),
  CONSTRAINT fk_hospital_documents_file FOREIGN KEY (tenant_id, file_id) REFERENCES stored_files (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT ck_hospital_documents_type CHECK (entity_type IN ('EMPLOYEE','SUPPLIER','REQUISITION','LEAVE','EXPENSE_REQUEST'))
);
CREATE INDEX ix_hospital_documents ON hospital_documents (tenant_id, entity_type, entity_id);

-- ================================================================ shifts
CREATE TABLE shifts (
  id             BIGINT       NOT NULL GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
  tenant_id      BIGINT       NOT NULL,
  name           VARCHAR(80)  NOT NULL,
  kind           VARCHAR(20)  NOT NULL,
  start_time     TIME         NOT NULL,
  end_time       TIME         NOT NULL,
  break_minutes  INT          NOT NULL DEFAULT 0,
  min_staff      INT          NOT NULL DEFAULT 0,
  colour         VARCHAR(7)   NOT NULL DEFAULT '#0E7C86',
  status         VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE',
  created_by     BIGINT       NULL,
  created_at     TIMESTAMP(6) NOT NULL,
  updated_at     TIMESTAMP(6) NOT NULL,
  CONSTRAINT uk_shifts_tenant UNIQUE (tenant_id, id),
  CONSTRAINT uk_shifts_name UNIQUE (tenant_id, name),
  CONSTRAINT fk_shifts_tenant FOREIGN KEY (tenant_id) REFERENCES tenants (id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT ck_shifts_kind CHECK (kind IN ('MORNING','AFTERNOON','NIGHT','ROTATIONAL','WEEKEND','CUSTOM')),
  CONSTRAINT ck_shifts_times CHECK (start_time <> end_time AND break_minutes BETWEEN 0 AND 480 AND min_staff BETWEEN 0 AND 1000),
  CONSTRAINT ck_shifts_status CHECK (status IN ('ACTIVE','INACTIVE'))
);

-- starts_at and ends_at are the UTC instants worked out when the roster is published, so later edits to a shift do not
-- change what somebody was asked to work.
CREATE TABLE shift_assignments (
  id             BIGINT       NOT NULL GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
  tenant_id      BIGINT       NOT NULL,
  employee_id    BIGINT       NOT NULL,
  shift_id       BIGINT       NOT NULL,
  department_id  BIGINT       NULL,
  work_date      DATE         NOT NULL,
  starts_at      TIMESTAMP(6) NOT NULL,
  ends_at        TIMESTAMP(6) NOT NULL,
  status         VARCHAR(20)  NOT NULL DEFAULT 'SCHEDULED',
  notes          VARCHAR(255) NULL,
  created_by     BIGINT       NULL,
  created_at     TIMESTAMP(6) NOT NULL,
  updated_at     TIMESTAMP(6) NOT NULL,
  CONSTRAINT uk_assignments_tenant UNIQUE (tenant_id, id),
  CONSTRAINT fk_assignments_employee FOREIGN KEY (tenant_id, employee_id) REFERENCES employees (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT fk_assignments_shift FOREIGN KEY (tenant_id, shift_id) REFERENCES shifts (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT fk_assignments_department FOREIGN KEY (tenant_id, department_id) REFERENCES departments (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT ck_assignments_range CHECK (ends_at > starts_at),
  CONSTRAINT ck_assignments_status CHECK (status IN ('SCHEDULED','CANCELLED'))
);
CREATE UNIQUE INDEX uk_assignments_once ON shift_assignments (tenant_id, employee_id, shift_id, work_date) WHERE status = 'SCHEDULED';
CREATE INDEX ix_assignments_date ON shift_assignments (tenant_id, work_date, status);
CREATE INDEX ix_assignments_employee ON shift_assignments (tenant_id, employee_id, starts_at);

-- ================================================================ attendance
CREATE TABLE attendance_locations (
  id          BIGINT           NOT NULL GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
  tenant_id   BIGINT           NOT NULL,
  branch_id   BIGINT           NOT NULL,
  name        VARCHAR(120)     NOT NULL,
  building    VARCHAR(120)     NULL,
  latitude    DOUBLE PRECISION NOT NULL,
  longitude   DOUBLE PRECISION NOT NULL,
  radius_m    INT              NOT NULL,
  status      VARCHAR(20)      NOT NULL DEFAULT 'ACTIVE',
  created_by  BIGINT           NULL,
  created_at  TIMESTAMP(6)     NOT NULL,
  updated_at  TIMESTAMP(6)     NOT NULL,
  CONSTRAINT uk_att_locations_tenant UNIQUE (tenant_id, id),
  CONSTRAINT uk_att_locations_name UNIQUE (tenant_id, name),
  CONSTRAINT fk_att_locations_branch FOREIGN KEY (tenant_id, branch_id) REFERENCES branches (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT ck_att_locations_point CHECK (latitude BETWEEN -90 AND 90 AND longitude BETWEEN -180 AND 180 AND radius_m BETWEEN 10 AND 5000),
  CONSTRAINT ck_att_locations_status CHECK (status IN ('ACTIVE','INACTIVE'))
);

CREATE TABLE attendance_records (
  id                BIGINT       NOT NULL GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
  tenant_id         BIGINT       NOT NULL,
  employee_id       BIGINT       NOT NULL,
  assignment_id     BIGINT       NULL,
  work_date         DATE         NOT NULL,
  clock_in_at       TIMESTAMP(6) NOT NULL,
  clock_in_location_id  BIGINT   NULL,
  clock_out_at      TIMESTAMP(6) NULL,
  clock_out_location_id BIGINT   NULL,
  minutes_late      INT          NOT NULL DEFAULT 0,
  minutes_early     INT          NOT NULL DEFAULT 0,
  minutes_worked    INT          NULL,
  status            VARCHAR(20)  NOT NULL DEFAULT 'OPEN',
  corrected         BOOLEAN      NOT NULL DEFAULT FALSE,
  created_at        TIMESTAMP(6) NOT NULL,
  updated_at        TIMESTAMP(6) NOT NULL,
  CONSTRAINT uk_attendance_tenant UNIQUE (tenant_id, id),
  CONSTRAINT fk_attendance_employee FOREIGN KEY (tenant_id, employee_id) REFERENCES employees (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT fk_attendance_assignment FOREIGN KEY (tenant_id, assignment_id) REFERENCES shift_assignments (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT fk_attendance_in_loc FOREIGN KEY (tenant_id, clock_in_location_id) REFERENCES attendance_locations (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT fk_attendance_out_loc FOREIGN KEY (tenant_id, clock_out_location_id) REFERENCES attendance_locations (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT ck_attendance_order CHECK (clock_out_at IS NULL OR clock_out_at > clock_in_at),
  CONSTRAINT ck_attendance_status CHECK (status IN ('OPEN','COMPLETE','MISSING_OUT'))
);
CREATE UNIQUE INDEX uk_attendance_one_open ON attendance_records (tenant_id, employee_id) WHERE status = 'OPEN';
CREATE UNIQUE INDEX uk_attendance_shift ON attendance_records (tenant_id, assignment_id) WHERE assignment_id IS NOT NULL;
CREATE INDEX ix_attendance_date ON attendance_records (tenant_id, work_date, employee_id);

-- Every attempt to clock in or out, accepted or refused, exactly as the server saw it.
CREATE TABLE attendance_events (
  id            BIGINT           NOT NULL GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
  tenant_id     BIGINT           NOT NULL,
  employee_id   BIGINT           NOT NULL,
  record_id     BIGINT           NULL,
  event_type    VARCHAR(20)      NOT NULL,
  accepted      BOOLEAN          NOT NULL,
  reason_code   VARCHAR(40)      NULL,
  latitude      DOUBLE PRECISION NULL,
  longitude     DOUBLE PRECISION NULL,
  accuracy_m    DOUBLE PRECISION NULL,
  distance_m    DOUBLE PRECISION NULL,
  location_id   BIGINT           NULL,
  details       VARCHAR(500)     NULL,
  user_id       BIGINT           NULL,
  ip_address    VARCHAR(60)      NULL,
  user_agent    VARCHAR(255)     NULL,
  created_at    TIMESTAMP(6)     NOT NULL,
  CONSTRAINT fk_att_events_employee FOREIGN KEY (tenant_id, employee_id) REFERENCES employees (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT fk_att_events_record FOREIGN KEY (tenant_id, record_id) REFERENCES attendance_records (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT ck_att_events_type CHECK (event_type IN ('CLOCK_IN','CLOCK_OUT','CORRECTION','MISSING_OUT'))
);
CREATE INDEX ix_att_events ON attendance_events (tenant_id, employee_id, id);

CREATE TABLE attendance_corrections (
  id             BIGINT       NOT NULL GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
  tenant_id      BIGINT       NOT NULL,
  employee_id    BIGINT       NOT NULL,
  record_id      BIGINT       NULL,
  assignment_id  BIGINT       NULL,
  work_date      DATE         NOT NULL,
  requested_in   TIMESTAMP(6) NOT NULL,
  requested_out  TIMESTAMP(6) NULL,
  reason         VARCHAR(500) NOT NULL,
  status         VARCHAR(20)  NOT NULL DEFAULT 'PENDING',
  decided_by     BIGINT       NULL,
  decided_at     TIMESTAMP(6) NULL,
  decision_note  VARCHAR(500) NULL,
  before_values  JSONB        NULL,
  created_by     BIGINT       NULL,
  created_at     TIMESTAMP(6) NOT NULL,
  updated_at     TIMESTAMP(6) NOT NULL,
  CONSTRAINT uk_att_corrections_tenant UNIQUE (tenant_id, id),
  CONSTRAINT fk_att_corrections_employee FOREIGN KEY (tenant_id, employee_id) REFERENCES employees (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT fk_att_corrections_record FOREIGN KEY (tenant_id, record_id) REFERENCES attendance_records (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT fk_att_corrections_assignment FOREIGN KEY (tenant_id, assignment_id) REFERENCES shift_assignments (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT fk_att_corrections_user FOREIGN KEY (tenant_id, decided_by) REFERENCES users (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT ck_att_corrections_order CHECK (requested_out IS NULL OR requested_out > requested_in),
  CONSTRAINT ck_att_corrections_status CHECK (status IN ('PENDING','APPROVED','REJECTED'))
);
CREATE INDEX ix_att_corrections ON attendance_corrections (tenant_id, status, id);

-- ================================================================ leave
CREATE TABLE leave_types (
  id                   BIGINT       NOT NULL GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
  tenant_id            BIGINT       NOT NULL,
  code                 VARCHAR(30)  NOT NULL,
  name                 VARCHAR(80)  NOT NULL,
  days_per_year        INT          NULL,
  paid                 BOOLEAN      NOT NULL DEFAULT TRUE,
  requires_attachment  BOOLEAN      NOT NULL DEFAULT FALSE,
  status               VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE',
  created_by           BIGINT       NULL,
  created_at           TIMESTAMP(6) NOT NULL,
  updated_at           TIMESTAMP(6) NOT NULL,
  CONSTRAINT uk_leave_types_tenant UNIQUE (tenant_id, id),
  CONSTRAINT uk_leave_types_code UNIQUE (tenant_id, code),
  CONSTRAINT fk_leave_types_tenant FOREIGN KEY (tenant_id) REFERENCES tenants (id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT ck_leave_types_days CHECK (days_per_year IS NULL OR days_per_year BETWEEN 0 AND 366),
  CONSTRAINT ck_leave_types_status CHECK (status IN ('ACTIVE','INACTIVE'))
);

-- Days added to or taken from the yearly allowance of one person (carry-over, corrections). What was used is counted from requests.
CREATE TABLE leave_adjustments (
  id             BIGINT       NOT NULL GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
  tenant_id      BIGINT       NOT NULL,
  employee_id    BIGINT       NOT NULL,
  leave_type_id  BIGINT       NOT NULL,
  year           INT          NOT NULL,
  days           INT          NOT NULL,
  reason         VARCHAR(255) NOT NULL,
  created_by     BIGINT       NULL,
  created_at     TIMESTAMP(6) NOT NULL,
  updated_at     TIMESTAMP(6) NOT NULL,
  CONSTRAINT fk_leave_adj_employee FOREIGN KEY (tenant_id, employee_id) REFERENCES employees (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT fk_leave_adj_type FOREIGN KEY (tenant_id, leave_type_id) REFERENCES leave_types (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT ck_leave_adj_days CHECK (days <> 0 AND days BETWEEN -366 AND 366)
);
CREATE INDEX ix_leave_adj ON leave_adjustments (tenant_id, employee_id, year);

CREATE TABLE leave_requests (
  id              BIGINT       NOT NULL GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
  tenant_id       BIGINT       NOT NULL,
  request_no      VARCHAR(30)  NOT NULL,
  employee_id     BIGINT       NOT NULL,
  leave_type_id   BIGINT       NOT NULL,
  from_date       DATE         NOT NULL,
  to_date         DATE         NOT NULL,
  days            INT          NOT NULL,
  reason          VARCHAR(500) NULL,
  status          VARCHAR(20)  NOT NULL DEFAULT 'PENDING',
  decided_by      BIGINT       NULL,
  decided_at      TIMESTAMP(6) NULL,
  decision_note   VARCHAR(500) NULL,
  cancelled_by    BIGINT       NULL,
  cancelled_at    TIMESTAMP(6) NULL,
  created_by      BIGINT       NULL,
  created_at      TIMESTAMP(6) NOT NULL,
  updated_at      TIMESTAMP(6) NOT NULL,
  CONSTRAINT uk_leave_requests_tenant UNIQUE (tenant_id, id),
  CONSTRAINT uk_leave_requests_no UNIQUE (tenant_id, request_no),
  CONSTRAINT fk_leave_requests_employee FOREIGN KEY (tenant_id, employee_id) REFERENCES employees (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT fk_leave_requests_type FOREIGN KEY (tenant_id, leave_type_id) REFERENCES leave_types (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT fk_leave_requests_decider FOREIGN KEY (tenant_id, decided_by) REFERENCES users (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT ck_leave_requests_dates CHECK (to_date >= from_date AND days > 0),
  CONSTRAINT ck_leave_requests_status CHECK (status IN ('PENDING','APPROVED','REJECTED','CANCELLED'))
);
CREATE INDEX ix_leave_requests_employee ON leave_requests (tenant_id, employee_id, status, from_date);
CREATE INDEX ix_leave_requests_dates ON leave_requests (tenant_id, status, from_date, to_date);

-- ================================================================ patients and dispensing
CREATE TABLE patients (
  id                 BIGINT       NOT NULL GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
  tenant_id          BIGINT       NOT NULL,
  patient_no         VARCHAR(40)  NOT NULL,
  full_name          VARCHAR(160) NOT NULL,
  sex                VARCHAR(10)  NULL,
  date_of_birth      DATE         NULL,
  phone              VARCHAR(40)  NULL,
  address_line       VARCHAR(255) NULL,
  next_of_kin        VARCHAR(160) NULL,
  next_of_kin_phone  VARCHAR(40)  NULL,
  allergies          VARCHAR(500) NULL,
  status             VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE',
  created_by         BIGINT       NULL,
  created_at         TIMESTAMP(6) NOT NULL,
  updated_at         TIMESTAMP(6) NOT NULL,
  CONSTRAINT uk_patients_tenant UNIQUE (tenant_id, id),
  CONSTRAINT fk_patients_tenant FOREIGN KEY (tenant_id) REFERENCES tenants (id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT ck_patients_status CHECK (status IN ('ACTIVE','INACTIVE'))
);
CREATE UNIQUE INDEX uk_patients_no ON patients (tenant_id, upper(patient_no));
CREATE INDEX ix_patients_name ON patients (tenant_id, lower(full_name));

-- One hand-over of drugs or consumables: to a patient, to a department, or back into the store (RETURN, which points at
-- the original). Who gave it and who took it are written as names as well as links, so the record reads the same for ever.
CREATE TABLE dispensings (
  id                      BIGINT        NOT NULL GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
  tenant_id               BIGINT        NOT NULL,
  dispense_no             VARCHAR(30)   NOT NULL,
  kind                    VARCHAR(12)   NOT NULL,
  original_id             BIGINT        NULL,
  patient_id              BIGINT        NULL,
  patient_no              VARCHAR(40)   NULL,
  patient_name            VARCHAR(160)  NULL,
  department_id           BIGINT        NULL,
  department_name         VARCHAR(120)  NULL,
  warehouse_id            BIGINT        NOT NULL,
  branch_id               BIGINT        NOT NULL,
  prescriber              VARCHAR(160)  NULL,
  given_by_user_id        BIGINT        NULL,
  given_by_name           VARCHAR(160)  NOT NULL,
  received_by_name        VARCHAR(160)  NOT NULL,
  received_by_relation    VARCHAR(60)   NOT NULL,
  received_by_phone       VARCHAR(40)   NULL,
  received_by_employee_id BIGINT        NULL,
  notes                   VARCHAR(500)  NULL,
  total_value             DECIMAL(19,2) NOT NULL,
  early_refill            BOOLEAN       NOT NULL DEFAULT FALSE,
  dispensed_on            DATE          NOT NULL,
  ip_address              VARCHAR(60)   NULL,
  created_at              TIMESTAMP(6)  NOT NULL,
  CONSTRAINT uk_dispensings_tenant UNIQUE (tenant_id, id),
  CONSTRAINT uk_dispensings_no UNIQUE (tenant_id, dispense_no),
  CONSTRAINT fk_dispensings_original FOREIGN KEY (tenant_id, original_id) REFERENCES dispensings (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT fk_dispensings_patient FOREIGN KEY (tenant_id, patient_id) REFERENCES patients (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT fk_dispensings_department FOREIGN KEY (tenant_id, department_id) REFERENCES departments (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT fk_dispensings_wh FOREIGN KEY (tenant_id, warehouse_id) REFERENCES warehouses (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT fk_dispensings_branch FOREIGN KEY (tenant_id, branch_id) REFERENCES branches (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT fk_dispensings_user FOREIGN KEY (tenant_id, given_by_user_id) REFERENCES users (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT fk_dispensings_receiver FOREIGN KEY (tenant_id, received_by_employee_id) REFERENCES employees (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT ck_dispensings_kind CHECK ((kind = 'PATIENT' AND patient_id IS NOT NULL AND patient_no IS NOT NULL AND patient_name IS NOT NULL AND original_id IS NULL)
    OR (kind = 'DEPARTMENT' AND department_id IS NOT NULL AND patient_id IS NULL AND original_id IS NULL)
    OR (kind = 'RETURN' AND original_id IS NOT NULL)),
  CONSTRAINT ck_dispensings_people CHECK (length(trim(given_by_name)) > 0 AND length(trim(received_by_name)) > 0)
);
CREATE INDEX ix_dispensings_patient ON dispensings (tenant_id, patient_id, id);
CREATE INDEX ix_dispensings_date ON dispensings (tenant_id, dispensed_on, id);
CREATE INDEX ix_dispensings_user ON dispensings (tenant_id, given_by_user_id, id);
CREATE INDEX ix_dispensings_original ON dispensings (tenant_id, original_id);

-- A line given before its refill date cannot be stored without the reason and the date it broke.
CREATE TABLE dispensing_lines (
  id                    BIGINT        NOT NULL GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
  tenant_id             BIGINT        NOT NULL,
  dispensing_id         BIGINT        NOT NULL,
  line_no               INT           NOT NULL,
  original_line_id      BIGINT        NULL,
  patient_id            BIGINT        NULL,
  product_id            BIGINT        NOT NULL,
  product_name          VARCHAR(180)  NOT NULL,
  unit_code             VARCHAR(20)   NOT NULL,
  batch_no              VARCHAR(60)   NULL,
  quantity              DECIMAL(19,4) NOT NULL,
  value                 DECIMAL(19,2) NOT NULL,
  directions            VARCHAR(300)  NULL,
  days_supply           INT           NULL,
  next_refill_date      DATE          NULL,
  early_refill          BOOLEAN       NOT NULL DEFAULT FALSE,
  previous_line_id      BIGINT        NULL,
  previous_refill_date  DATE          NULL,
  early_reason          VARCHAR(500)  NULL,
  CONSTRAINT uk_dispensing_lines_tenant UNIQUE (tenant_id, id),
  CONSTRAINT fk_dispensing_lines_doc FOREIGN KEY (tenant_id, dispensing_id) REFERENCES dispensings (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT fk_dispensing_lines_original FOREIGN KEY (tenant_id, original_line_id) REFERENCES dispensing_lines (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT fk_dispensing_lines_previous FOREIGN KEY (tenant_id, previous_line_id) REFERENCES dispensing_lines (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT fk_dispensing_lines_patient FOREIGN KEY (tenant_id, patient_id) REFERENCES patients (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT fk_dispensing_lines_product FOREIGN KEY (tenant_id, product_id) REFERENCES products (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT ck_dispensing_lines_qty CHECK (quantity > 0),
  CONSTRAINT ck_dispensing_lines_supply CHECK (days_supply IS NULL OR days_supply BETWEEN 1 AND 730),
  CONSTRAINT ck_dispensing_lines_early CHECK (NOT early_refill OR (previous_line_id IS NOT NULL AND previous_refill_date IS NOT NULL AND length(trim(early_reason)) >= 5))
);
CREATE INDEX ix_dispensing_lines_doc ON dispensing_lines (tenant_id, dispensing_id, line_no);
CREATE INDEX ix_dispensing_lines_refill ON dispensing_lines (tenant_id, patient_id, product_id, id);
CREATE INDEX ix_dispensing_lines_original ON dispensing_lines (tenant_id, original_line_id);

ALTER TABLE stock_movements DROP CONSTRAINT ck_stock_mov_type;
ALTER TABLE stock_movements ADD CONSTRAINT ck_stock_mov_type CHECK (movement_type IN
    ('OPENING','PURCHASE_RECEIPT','PURCHASE_RETURN','SALE','SALE_RETURN','SALE_CANCEL',
     'TRANSFER_OUT','TRANSFER_IN','ADJUSTMENT_IN','ADJUSTMENT_OUT','DAMAGE','STOCKTAKE','DISPENSE','DEPARTMENT_ISSUE','DISPENSE_RETURN'));

-- What kind of hospital supply a category holds, and what a supplier can supply.
ALTER TABLE product_categories ADD COLUMN supply_type VARCHAR(30) NULL;
ALTER TABLE suppliers ADD COLUMN supplied_categories VARCHAR(500) NULL;

-- ================================================================ approval workflows
-- A workflow covers one kind of document and some procurement categories (NULL: every category no other active workflow
-- names). Its stages live in versions. A version is edited only while it is a draft; activating it freezes it for good.
CREATE TABLE approval_workflows (
  id             BIGINT       NOT NULL GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
  tenant_id      BIGINT       NOT NULL,
  name           VARCHAR(120) NOT NULL,
  document_type  VARCHAR(20)  NOT NULL,
  categories     VARCHAR(400) NULL,
  status         VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE',
  created_by     BIGINT       NULL,
  created_at     TIMESTAMP(6) NOT NULL,
  updated_at     TIMESTAMP(6) NOT NULL,
  CONSTRAINT uk_workflows_tenant UNIQUE (tenant_id, id),
  CONSTRAINT uk_workflows_name UNIQUE (tenant_id, name),
  CONSTRAINT fk_workflows_tenant FOREIGN KEY (tenant_id) REFERENCES tenants (id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT ck_workflows_document CHECK (document_type IN ('REQUISITION','EXPENSE')),
  CONSTRAINT ck_workflows_status CHECK (status IN ('ACTIVE','INACTIVE'))
);

CREATE TABLE approval_workflow_versions (
  id                   BIGINT       NOT NULL GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
  tenant_id            BIGINT       NOT NULL,
  workflow_id          BIGINT       NOT NULL,
  version_no           INT          NOT NULL,
  status               VARCHAR(20)  NOT NULL DEFAULT 'DRAFT',
  distinct_approvers   BOOLEAN      NOT NULL DEFAULT TRUE,
  notes                VARCHAR(500) NULL,
  activated_by         BIGINT       NULL,
  activated_by_name    VARCHAR(160) NULL,
  activated_at         TIMESTAMP(6) NULL,
  retired_at           TIMESTAMP(6) NULL,
  created_by           BIGINT       NULL,
  created_at           TIMESTAMP(6) NOT NULL,
  updated_at           TIMESTAMP(6) NOT NULL,
  CONSTRAINT uk_workflow_versions_tenant UNIQUE (tenant_id, id),
  CONSTRAINT uk_workflow_versions_no UNIQUE (tenant_id, workflow_id, version_no),
  CONSTRAINT fk_workflow_versions_workflow FOREIGN KEY (tenant_id, workflow_id) REFERENCES approval_workflows (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT ck_workflow_versions_status CHECK (status IN ('DRAFT','ACTIVE','RETIRED'))
);
CREATE UNIQUE INDEX uk_workflow_one_active ON approval_workflow_versions (tenant_id, workflow_id) WHERE status = 'ACTIVE';
CREATE UNIQUE INDEX uk_workflow_one_draft ON approval_workflow_versions (tenant_id, workflow_id) WHERE status = 'DRAFT';

-- A stage applies to amounts strictly above above_amount (NULL: from zero) and up to and including up_to_amount (NULL: no
-- upper end). Two stages that share a boundary therefore meet exactly, with no gap and no overlap.
CREATE TABLE approval_workflow_stages (
  id                     BIGINT        NOT NULL GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
  tenant_id              BIGINT        NOT NULL,
  version_id             BIGINT        NOT NULL,
  sequence_no            INT           NOT NULL,
  name                   VARCHAR(120)  NOT NULL,
  assignee_type          VARCHAR(20)   NOT NULL,
  role_id                BIGINT        NULL,
  user_id                BIGINT        NULL,
  same_department        BOOLEAN       NOT NULL DEFAULT FALSE,
  department_id          BIGINT        NULL,
  above_amount           DECIMAL(19,2) NULL,
  up_to_amount           DECIMAL(19,2) NULL,
  mandatory              BOOLEAN       NOT NULL DEFAULT TRUE,
  approvals_required     INT           NOT NULL DEFAULT 1,
  on_reject              VARCHAR(20)   NOT NULL DEFAULT 'REJECT',
  escalate_after_hours   INT           NULL,
  escalate_role_id       BIGINT        NULL,
  escalate_user_id       BIGINT        NULL,
  allow_delegation       BOOLEAN       NOT NULL DEFAULT TRUE,
  active                 BOOLEAN       NOT NULL DEFAULT TRUE,
  CONSTRAINT uk_workflow_stages_tenant UNIQUE (tenant_id, id),
  CONSTRAINT uk_workflow_stages_seq UNIQUE (tenant_id, version_id, sequence_no) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT fk_workflow_stages_version FOREIGN KEY (tenant_id, version_id) REFERENCES approval_workflow_versions (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT fk_workflow_stages_role FOREIGN KEY (tenant_id, role_id) REFERENCES roles (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT fk_workflow_stages_user FOREIGN KEY (tenant_id, user_id) REFERENCES users (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT fk_workflow_stages_department FOREIGN KEY (tenant_id, department_id) REFERENCES departments (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT fk_workflow_stages_esc_role FOREIGN KEY (tenant_id, escalate_role_id) REFERENCES roles (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT fk_workflow_stages_esc_user FOREIGN KEY (tenant_id, escalate_user_id) REFERENCES users (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT ck_workflow_stages_assignee CHECK ((assignee_type = 'ROLE' AND role_id IS NOT NULL AND user_id IS NULL)
    OR (assignee_type = 'USER' AND user_id IS NOT NULL AND role_id IS NULL) OR (assignee_type = 'DEPARTMENT_HEAD' AND role_id IS NULL AND user_id IS NULL)),
  CONSTRAINT ck_workflow_stages_amounts CHECK ((above_amount IS NULL OR above_amount >= 0) AND (up_to_amount IS NULL OR up_to_amount > COALESCE(above_amount, 0))),
  CONSTRAINT ck_workflow_stages_counts CHECK (approvals_required BETWEEN 1 AND 10 AND sequence_no >= 1 AND (escalate_after_hours IS NULL OR escalate_after_hours BETWEEN 1 AND 2160)),
  CONSTRAINT ck_workflow_stages_reject CHECK (on_reject IN ('REJECT','RETURN','PREVIOUS_STAGE'))
);

-- The approval of one document. It keeps the version it started with, and its own copy of the stages that apply to it.
CREATE TABLE approval_requests (
  id                BIGINT        NOT NULL GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
  tenant_id         BIGINT        NOT NULL,
  version_id        BIGINT        NOT NULL,
  document_type     VARCHAR(20)   NOT NULL,
  document_id       BIGINT        NOT NULL,
  document_no       VARCHAR(30)   NOT NULL,
  title             VARCHAR(255)  NOT NULL,
  category          VARCHAR(30)   NULL,
  amount            DECIMAL(19,2) NOT NULL,
  department_id     BIGINT        NULL,
  branch_id         BIGINT        NOT NULL,
  requester_id      BIGINT        NOT NULL,
  requester_name    VARCHAR(160)  NOT NULL,
  round_no          INT           NOT NULL DEFAULT 1,
  status            VARCHAR(20)   NOT NULL DEFAULT 'PENDING',
  submitted_at      TIMESTAMP(6)  NOT NULL,
  completed_at      TIMESTAMP(6)  NULL,
  created_at        TIMESTAMP(6)  NOT NULL,
  updated_at        TIMESTAMP(6)  NOT NULL,
  CONSTRAINT uk_approval_requests_tenant UNIQUE (tenant_id, id),
  CONSTRAINT uk_approval_requests_doc UNIQUE (tenant_id, document_type, document_id),
  CONSTRAINT fk_approval_requests_version FOREIGN KEY (tenant_id, version_id) REFERENCES approval_workflow_versions (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT fk_approval_requests_department FOREIGN KEY (tenant_id, department_id) REFERENCES departments (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT fk_approval_requests_branch FOREIGN KEY (tenant_id, branch_id) REFERENCES branches (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT fk_approval_requests_requester FOREIGN KEY (tenant_id, requester_id) REFERENCES users (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT ck_approval_requests_status CHECK (status IN ('PENDING','INFO_REQUESTED','RETURNED','APPROVED','REJECTED','CANCELLED'))
);
CREATE INDEX ix_approval_requests_status ON approval_requests (tenant_id, status, id);

CREATE TABLE approval_request_stages (
  id                   BIGINT       NOT NULL GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
  tenant_id            BIGINT       NOT NULL,
  request_id           BIGINT       NOT NULL,
  stage_id             BIGINT       NOT NULL,
  round_no             INT          NOT NULL,
  sequence_no          INT          NOT NULL,
  name                 VARCHAR(120) NOT NULL,
  mandatory            BOOLEAN      NOT NULL,
  approvals_required   INT          NOT NULL,
  status               VARCHAR(20)  NOT NULL DEFAULT 'WAITING',
  activated_at         TIMESTAMP(6) NULL,
  due_at               TIMESTAMP(6) NULL,
  escalated_at         TIMESTAMP(6) NULL,
  decided_at           TIMESTAMP(6) NULL,
  CONSTRAINT uk_request_stages_tenant UNIQUE (tenant_id, id),
  CONSTRAINT uk_request_stages_seq UNIQUE (tenant_id, request_id, round_no, sequence_no),
  CONSTRAINT fk_request_stages_request FOREIGN KEY (tenant_id, request_id) REFERENCES approval_requests (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT fk_request_stages_stage FOREIGN KEY (tenant_id, stage_id) REFERENCES approval_workflow_stages (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT ck_request_stages_status CHECK (status IN ('WAITING','ACTIVE','APPROVED','REJECTED','RETURNED','SKIPPED','SUPERSEDED'))
);
CREATE UNIQUE INDEX uk_request_one_active ON approval_request_stages (tenant_id, request_id) WHERE status = 'ACTIVE';
CREATE INDEX ix_request_stages_due ON approval_request_stages (tenant_id, status, due_at);

-- Everything anybody did to a request. Never changed, never removed.
CREATE TABLE approval_actions (
  id                BIGINT        NOT NULL GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
  tenant_id         BIGINT        NOT NULL,
  request_id        BIGINT        NOT NULL,
  request_stage_id  BIGINT        NULL,
  stage_name        VARCHAR(120)  NULL,
  round_no          INT           NOT NULL,
  action            VARCHAR(20)   NOT NULL,
  user_id           BIGINT        NULL,
  user_name         VARCHAR(160)  NOT NULL,
  on_behalf_of      BIGINT        NULL,
  on_behalf_of_name VARCHAR(160)  NULL,
  comment           VARCHAR(1000) NULL,
  created_at        TIMESTAMP(6)  NOT NULL,
  CONSTRAINT fk_approval_actions_request FOREIGN KEY (tenant_id, request_id) REFERENCES approval_requests (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT fk_approval_actions_stage FOREIGN KEY (tenant_id, request_stage_id) REFERENCES approval_request_stages (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT fk_approval_actions_user FOREIGN KEY (tenant_id, user_id) REFERENCES users (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT ck_approval_actions CHECK (action IN ('SUBMITTED','RESUBMITTED','APPROVED','REJECTED','RETURNED','INFO_REQUESTED','INFO_PROVIDED','DELEGATED','ESCALATED','SKIPPED','CANCELLED','MIGRATED','COMPLETED'))
);
CREATE INDEX ix_approval_actions ON approval_actions (tenant_id, request_id, id);

-- One stage of one request handed to somebody else by its approver.
CREATE TABLE approval_delegations (
  id                BIGINT       NOT NULL GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
  tenant_id         BIGINT       NOT NULL,
  request_stage_id  BIGINT       NOT NULL,
  from_user_id      BIGINT       NOT NULL,
  to_user_id        BIGINT       NOT NULL,
  reason            VARCHAR(500) NOT NULL,
  created_at        TIMESTAMP(6) NOT NULL,
  CONSTRAINT uk_approval_delegations UNIQUE (tenant_id, request_stage_id, from_user_id, to_user_id),
  CONSTRAINT fk_approval_delegations_stage FOREIGN KEY (tenant_id, request_stage_id) REFERENCES approval_request_stages (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT fk_approval_delegations_from FOREIGN KEY (tenant_id, from_user_id) REFERENCES users (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT fk_approval_delegations_to FOREIGN KEY (tenant_id, to_user_id) REFERENCES users (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT ck_approval_delegations_self CHECK (from_user_id <> to_user_id)
);

-- ================================================================ procurement
ALTER TABLE purchase_requisitions
  ADD COLUMN department_id BIGINT NULL,
  ADD COLUMN warehouse_id BIGINT NULL,
  ADD COLUMN category VARCHAR(30) NULL,
  ADD COLUMN title VARCHAR(200) NULL,
  ADD COLUMN estimated_total DECIMAL(19,2) NULL,
  ADD COLUMN supplier_id BIGINT NULL,
  ADD COLUMN quotation_id BIGINT NULL,
  ADD COLUMN quotation_reason VARCHAR(500) NULL,
  ADD CONSTRAINT fk_requisitions_department FOREIGN KEY (tenant_id, department_id) REFERENCES departments (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  ADD CONSTRAINT fk_requisitions_warehouse FOREIGN KEY (tenant_id, warehouse_id) REFERENCES warehouses (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  ADD CONSTRAINT fk_requisitions_supplier FOREIGN KEY (tenant_id, supplier_id) REFERENCES suppliers (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  ADD CONSTRAINT ck_requisitions_category CHECK (category IS NULL OR category IN ('ROUTINE','EMERGENCY','MEDICAL_SUPPLIES','PHARMACEUTICALS','EQUIPMENT','CAPITAL')),
  DROP CONSTRAINT ck_requisitions_status,
  ADD CONSTRAINT ck_requisitions_status CHECK (status IN ('DRAFT','SUBMITTED','RETURNED','APPROVED','REJECTED','ORDERED','CANCELLED'));
CREATE INDEX ix_requisitions_department ON purchase_requisitions (tenant_id, department_id, status);

ALTER TABLE purchase_requisition_lines ADD COLUMN estimated_price DECIMAL(19,2) NULL;

CREATE TABLE supplier_quotations (
  id              BIGINT        NOT NULL GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
  tenant_id       BIGINT        NOT NULL,
  requisition_id  BIGINT        NOT NULL,
  supplier_id     BIGINT        NOT NULL,
  reference       VARCHAR(80)   NULL,
  quoted_on       DATE          NOT NULL,
  valid_until     DATE          NULL,
  delivery_days   INT           NULL,
  payment_terms   VARCHAR(200)  NULL,
  total           DECIMAL(19,2) NOT NULL,
  notes           VARCHAR(500)  NULL,
  created_by      BIGINT        NULL,
  created_at      TIMESTAMP(6)  NOT NULL,
  updated_at      TIMESTAMP(6)  NOT NULL,
  CONSTRAINT uk_supplier_quotations_tenant UNIQUE (tenant_id, id),
  CONSTRAINT uk_supplier_quotations_supplier UNIQUE (tenant_id, requisition_id, supplier_id),
  CONSTRAINT fk_supplier_quotations_requisition FOREIGN KEY (tenant_id, requisition_id) REFERENCES purchase_requisitions (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT fk_supplier_quotations_supplier FOREIGN KEY (tenant_id, supplier_id) REFERENCES suppliers (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT ck_supplier_quotations_delivery CHECK (delivery_days IS NULL OR delivery_days BETWEEN 0 AND 730)
);
ALTER TABLE purchase_requisitions
  ADD CONSTRAINT fk_requisitions_quotation FOREIGN KEY (tenant_id, quotation_id) REFERENCES supplier_quotations (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE;

CREATE TABLE supplier_quotation_lines (
  id                   BIGINT        NOT NULL GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
  tenant_id            BIGINT        NOT NULL,
  quotation_id         BIGINT        NOT NULL,
  requisition_line_id  BIGINT        NOT NULL,
  unit_price           DECIMAL(19,2) NOT NULL,
  CONSTRAINT uk_supplier_quotation_lines UNIQUE (tenant_id, quotation_id, requisition_line_id),
  CONSTRAINT fk_supplier_quotation_lines_doc FOREIGN KEY (tenant_id, quotation_id) REFERENCES supplier_quotations (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT fk_supplier_quotation_lines_line FOREIGN KEY (tenant_id, requisition_line_id) REFERENCES purchase_requisition_lines (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT ck_supplier_quotation_lines_price CHECK (unit_price >= 0)
);

-- ================================================================ expense requests
CREATE TABLE expense_requests (
  id                  BIGINT        NOT NULL GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
  tenant_id           BIGINT        NOT NULL,
  request_no          VARCHAR(30)   NOT NULL,
  kind                VARCHAR(20)   NOT NULL,
  branch_id           BIGINT        NOT NULL,
  department_id       BIGINT        NULL,
  expense_account_id  BIGINT        NOT NULL,
  description         VARCHAR(500)  NOT NULL,
  payee               VARCHAR(160)  NULL,
  amount              DECIMAL(19,2) NOT NULL,
  needed_on           DATE          NULL,
  status              VARCHAR(20)   NOT NULL,
  expense_id          BIGINT        NULL,
  paid_by             BIGINT        NULL,
  paid_at             TIMESTAMP(6)  NULL,
  created_by          BIGINT        NULL,
  created_at          TIMESTAMP(6)  NOT NULL,
  updated_at          TIMESTAMP(6)  NOT NULL,
  CONSTRAINT uk_expense_requests_tenant UNIQUE (tenant_id, id),
  CONSTRAINT uk_expense_requests_no UNIQUE (tenant_id, request_no),
  CONSTRAINT fk_expense_requests_branch FOREIGN KEY (tenant_id, branch_id) REFERENCES branches (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT fk_expense_requests_department FOREIGN KEY (tenant_id, department_id) REFERENCES departments (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT fk_expense_requests_account FOREIGN KEY (tenant_id, expense_account_id) REFERENCES accounts (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT fk_expense_requests_expense FOREIGN KEY (tenant_id, expense_id) REFERENCES expenses (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT ck_expense_requests_kind CHECK (kind IN ('EXPENSE','PETTY_CASH')),
  CONSTRAINT ck_expense_requests_amount CHECK (amount > 0),
  CONSTRAINT ck_expense_requests_status CHECK (status IN ('SUBMITTED','RETURNED','APPROVED','REJECTED','PAID','CANCELLED'))
);
CREATE INDEX ix_expense_requests ON expense_requests (tenant_id, status, id);

-- ================================================================ platform: demo requests from the website
CREATE TABLE demo_requests (
  id             BIGINT        NOT NULL GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
  full_name      VARCHAR(120)  NOT NULL,
  organisation   VARCHAR(160)  NOT NULL,
  email          VARCHAR(190)  NOT NULL,
  phone          VARCHAR(40)   NULL,
  staff_count    VARCHAR(20)   NULL,
  message        VARCHAR(1000) NULL,
  status         VARCHAR(20)   NOT NULL DEFAULT 'NEW',
  ip_address     VARCHAR(60)   NULL,
  handled_by     BIGINT        NULL,
  created_at     TIMESTAMP(6)  NOT NULL,
  updated_at     TIMESTAMP(6)  NOT NULL,
  CONSTRAINT fk_demo_requests_admin FOREIGN KEY (handled_by) REFERENCES platform_admins (id),
  CONSTRAINT ck_demo_requests_status CHECK (status IN ('NEW','CONTACTED','CLOSED'))
);
CREATE INDEX ix_demo_requests ON demo_requests (status, id);

-- ================================================================ receipts and the daily report
-- A second person's word that goods arrived: from a supplier, from another store, or from the store to a department. What was
-- short is kept item by item. The person who recorded the hand-over cannot confirm it (enforced by the API).
CREATE TABLE receipt_confirmations (
  id                    BIGINT       NOT NULL GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
  tenant_id             BIGINT       NOT NULL,
  document_type         VARCHAR(20)  NOT NULL,
  document_id           BIGINT       NOT NULL,
  document_no           VARCHAR(30)  NOT NULL,
  complete              BOOLEAN      NOT NULL,
  shortages             JSONB        NULL,
  notes                 VARCHAR(500) NULL,
  confirmed_by_user_id  BIGINT       NOT NULL,
  confirmed_by_name     VARCHAR(160) NOT NULL,
  confirmed_at          TIMESTAMP(6) NOT NULL,
  CONSTRAINT uk_receipt_confirmations UNIQUE (tenant_id, document_type, document_id),
  CONSTRAINT fk_receipt_confirmations_user FOREIGN KEY (tenant_id, confirmed_by_user_id) REFERENCES users (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT ck_receipt_confirmations_type CHECK (document_type IN ('SUPPLIER', 'TRANSFER', 'DEPARTMENT')),
  CONSTRAINT ck_receipt_confirmations_short CHECK (complete = (shortages IS NULL))
);

-- When the daily report goes out. Without a row: hospitals at 18:00, businesses not at all until they turn it on.
CREATE TABLE daily_report_settings (
  tenant_id   BIGINT       NOT NULL PRIMARY KEY,
  enabled     BOOLEAN      NOT NULL,
  send_hour   INT          NOT NULL,
  updated_at  TIMESTAMP(6) NOT NULL,
  CONSTRAINT fk_daily_report_settings_tenant FOREIGN KEY (tenant_id) REFERENCES tenants (id) DEFERRABLE INITIALLY IMMEDIATE,
  CONSTRAINT ck_daily_report_settings_hour CHECK (send_hour IN (7, 18, 21))
);
CREATE TABLE daily_report_sends (
  id           BIGINT       NOT NULL GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
  tenant_id    BIGINT       NOT NULL,
  report_date  DATE         NOT NULL,
  scheduled    BOOLEAN      NOT NULL,
  sent_by_name VARCHAR(160) NULL,
  recipients   INT          NOT NULL,
  created_at   TIMESTAMP(6) NOT NULL,
  CONSTRAINT fk_daily_report_sends_tenant FOREIGN KEY (tenant_id) REFERENCES tenants (id) DEFERRABLE INITIALLY IMMEDIATE
);
-- One scheduled report a day, however many copies of the API are running.
CREATE UNIQUE INDEX uk_daily_report_sends_scheduled ON daily_report_sends (tenant_id, report_date) WHERE scheduled;
CREATE INDEX ix_daily_report_sends ON daily_report_sends (tenant_id, id);

-- ================================================================ records that can never be changed or removed
DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['dispensings', 'dispensing_lines', 'approval_actions', 'approval_delegations', 'attendance_events', 'employee_status_history', 'receipt_confirmations'] LOOP
    EXECUTE format('CREATE TRIGGER trg_%s_no_update BEFORE UPDATE ON %I FOR EACH ROW EXECUTE FUNCTION trg_reject_change(%L)', t, t, 'This record is permanent and cannot be changed');
    EXECUTE format('CREATE TRIGGER trg_%s_no_delete BEFORE DELETE ON %I FOR EACH ROW EXECUTE FUNCTION trg_reject_change(%L)', t, t, 'This record is permanent and cannot be deleted');
  END LOOP;
END
$$;
-- A patient with a dispensing history keeps their record; they are made inactive instead.
CREATE TRIGGER trg_patients_no_delete BEFORE DELETE ON patients FOR EACH ROW EXECUTE FUNCTION trg_reject_change('Patients cannot be deleted; make them inactive');

-- The stages of a version are fixed once it leaves DRAFT.
CREATE FUNCTION trg_workflow_stage_draft_only() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE r approval_workflow_stages%ROWTYPE; s text;
BEGIN
  IF TG_OP = 'DELETE' THEN r := OLD; ELSE r := NEW; END IF;
  IF TG_OP = 'DELETE' AND r.tenant_id::text = COALESCE(current_setting('inventrypro.erase_tenant', true), '') THEN RETURN OLD; END IF;
  SELECT status INTO s FROM approval_workflow_versions WHERE tenant_id = r.tenant_id AND id = r.version_id;
  IF s IS DISTINCT FROM 'DRAFT' THEN
    RAISE EXCEPTION USING ERRCODE = '45000', MESSAGE = 'An activated workflow version cannot be changed; create a new version';
  END IF;
  RETURN r;
END
$$;
CREATE TRIGGER trg_workflow_stages_frozen BEFORE INSERT OR UPDATE OR DELETE ON approval_workflow_stages
  FOR EACH ROW EXECUTE FUNCTION trg_workflow_stage_draft_only();

-- ================================================================ row-level security
-- The API is the only client of this schema and connects as the owner of these tables, so its own tenant checks (TenantDb,
-- @Can) decide what a person sees. These policies are the second wall: any other database role, including Supabase's anon
-- and authenticated, sees nothing unless it has been granted the table AND the session names the tenant.
DO $$
DECLARE t text;
BEGIN
  -- Every table that belongs to a tenant, in both products. The owner is not affected, so Business OS works as before.
  FOR t IN SELECT c.table_name FROM information_schema.columns c JOIN information_schema.tables b ON b.table_schema = c.table_schema AND b.table_name = c.table_name AND b.table_type = 'BASE TABLE'
            WHERE c.table_schema = current_schema() AND c.column_name = 'tenant_id' LOOP
    EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
    EXECUTE format($p$CREATE POLICY tenant_isolation ON %I USING (tenant_id = NULLIF(current_setting('inventrypro.tenant_id', true), '')::bigint)
      WITH CHECK (tenant_id = NULLIF(current_setting('inventrypro.tenant_id', true), '')::bigint)$p$, t);
  END LOOP;
END
$$;
-- No policy: only the owner can read enquiries.
ALTER TABLE demo_requests ENABLE ROW LEVEL SECURITY;

-- ================================================================ Hospital OS plans
-- Starting prices, edited by platform administrators under Plans. -1 means unlimited.
INSERT INTO subscription_plans (code, name, description, product, billing_type, monthly_price, annual_price, currency, trial_days, is_public, status, sort_order, created_at, updated_at) VALUES
 ('HOSPITAL_STARTER', 'Hospital Starter', 'Staff, GPS attendance, shifts, leave, stores and drug dispensing for a single-site hospital or clinic.', 'HOSPITAL', 'RECURRING', 75000, 750000, 'NGN', 14, TRUE, 'ACTIVE', 110, (now() AT TIME ZONE 'UTC'), (now() AT TIME ZONE 'UTC')),
 ('HOSPITAL_PROFESSIONAL', 'Hospital Professional', 'Adds procurement, configurable approval chains, expenses, advanced reports and hospital branding.', 'HOSPITAL', 'RECURRING', 180000, 1800000, 'NGN', 14, TRUE, 'ACTIVE', 120, (now() AT TIME ZONE 'UTC'), (now() AT TIME ZONE 'UTC')),
 ('HOSPITAL_ENTERPRISE', 'Hospital Enterprise', 'Every module for hospital groups, with unlimited staff accounts and sites.', 'HOSPITAL', 'RECURRING', 400000, 4000000, 'NGN', 30, TRUE, 'ACTIVE', 130, (now() AT TIME ZONE 'UTC'), (now() AT TIME ZONE 'UTC')),
 -- Never for sale: only a Super Admin gives it, and it allows what Enterprise allows.
 ('HOSPITAL_LIFETIME', 'Hospital Lifetime', 'Granted by InventryPro. No subscription payment is ever due.', 'HOSPITAL', 'LIFETIME', 0, 0, 'NGN', 0, FALSE, 'ACTIVE', 140, (now() AT TIME ZONE 'UTC'), (now() AT TIME ZONE 'UTC'));

INSERT INTO plan_entitlements (plan_id, entitlement_key, enabled, limit_value)
SELECT p.id, e.k, CASE p.code WHEN 'HOSPITAL_STARTER' THEN e.starter WHEN 'HOSPITAL_PROFESSIONAL' THEN e.pro ELSE TRUE END, NULL
  FROM subscription_plans p
  CROSS JOIN (VALUES ('HOSPITAL_STAFF', TRUE, TRUE), ('HOSPITAL_ATTENDANCE', TRUE, TRUE), ('HOSPITAL_SHIFTS', TRUE, TRUE), ('HOSPITAL_LEAVE', TRUE, TRUE),
                     ('HOSPITAL_STORES', TRUE, TRUE), ('HOSPITAL_DISPENSING', TRUE, TRUE), ('HOSPITAL_PROCUREMENT', FALSE, TRUE),
                     ('HOSPITAL_EXPENSES', FALSE, TRUE), ('HOSPITAL_REPORTS', FALSE, TRUE), ('HOSPITAL_BRANDING', FALSE, TRUE),
                     ('ADVANCED_CONTROLS', FALSE, TRUE), ('ACCOUNTING', FALSE, FALSE)) AS e (k, starter, pro)
 WHERE p.product = 'HOSPITAL';
INSERT INTO plan_entitlements (plan_id, entitlement_key, enabled, limit_value)
SELECT p.id, l.k, TRUE, CASE p.code WHEN 'HOSPITAL_STARTER' THEN l.starter WHEN 'HOSPITAL_PROFESSIONAL' THEN l.pro ELSE l.ent END
  FROM subscription_plans p
  CROSS JOIN (VALUES ('MAX_USERS', 40, 200, -1), ('MAX_BRANCHES', 1, 5, -1), ('MAX_STORAGE_MB', 1024, 10240, -1)) AS l (k, starter, pro, ent)
 WHERE p.product = 'HOSPITAL';
