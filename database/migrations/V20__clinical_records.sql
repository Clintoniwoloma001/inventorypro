-- InventryPro — V20: the clinical side of Hospital OS.
--
-- Adds only. Patients, staff, departments, items, stores and the stock ledger stay where they are; the tables below refer to
-- them. Physical stock is still changed by stock_movements alone: a clinical record that uses stock points at the dispensing
-- or usage document that moved it, and no table here holds a balance.
--
-- Foreign keys, the (tenant_id, id) key and row-level security are added by the loops at the end, so that no table is missed.

-- ================================================================ permissions
INSERT INTO permissions (code, module, description, sort_order, product) VALUES
 ('clinical.queue',            'Clinical',        'See the patient queue, check patients in and record admissions and bed moves', 300, 'HOSPITAL'),
 ('clinical.chart',            'Clinical',        'Open the clinical chart of patients under their care', 301, 'HOSPITAL'),
 ('clinical.consult',          'Clinical',        'Consult: write and sign notes, record diagnoses, place orders, discharge', 302, 'HOSPITAL'),
 ('clinical.prescribe',        'Clinical',        'Prescribe medicines', 303, 'HOSPITAL'),
 ('clinical.nursing',          'Clinical',        'Record observations, give medicines, write nursing notes and hand over', 304, 'HOSPITAL'),
 ('clinical.theatre',          'Clinical',        'Schedule and record theatre procedures', 305, 'HOSPITAL'),
 ('clinical.reports',          'Clinical',        'Report on imaging, procedures and other ordered services', 306, 'HOSPITAL'),
 ('clinical.settings',         'Clinical',        'Set up wards, note templates, medicines, tests and clinical rules', 307, 'HOSPITAL'),
 ('clinical.access_review',    'Clinical',        'Review emergency access to patient charts', 308, 'HOSPITAL'),
 ('clinical.analytics',        'Clinical',        'See clinical activity figures, without patient names', 309, 'HOSPITAL'),
 ('clinical.returns',          'Pharmacy',        'Inspect returned medicines and decide whether they can be used again', 310, 'HOSPITAL'),
 ('lab.work',                  'Laboratory',      'Receive specimens and enter results', 320, 'HOSPITAL'),
 ('lab.verify',                'Laboratory',      'Verify and release laboratory results', 321, 'HOSPITAL'),
 ('hospital.stock.use',        'Stores',          'Record items used in a ward, theatre, laboratory or department', 252, 'HOSPITAL'),
 ('appointments.view',         'Appointments',    'See appointments', 330, 'HOSPITAL'),
 ('appointments.manage',       'Appointments',    'Book, move, cancel and check in appointments', 331, 'HOSPITAL'),
 ('appointments.exceptions',   'Appointments',    'Book beyond a doctor''s daily limit, with a reason', 332, 'HOSPITAL'),
 ('appointments.settings',     'Appointments',    'Set doctor schedules, specialties and public booking links', 333, 'HOSPITAL'),
 ('accountability.report',     'Accountability',  'Complete the end-of-day stock report of a department', 340, 'HOSPITAL'),
 ('accountability.review',     'Accountability',  'Review reports and variances and ask for written explanations', 341, 'HOSPITAL'),
 ('accountability.override',   'Accountability',  'Let somebody clock out without their end-of-day report', 342, 'HOSPITAL'),
 ('accountability.settings',   'Accountability',  'Decide who must file end-of-day reports', 343, 'HOSPITAL');

-- ================================================================ patients (existing table, more about them)
ALTER TABLE patients
  ADD COLUMN email VARCHAR(190) NULL,
  ADD COLUMN state VARCHAR(80) NULL,
  ADD COLUMN country VARCHAR(80) NULL,
  ADD COLUMN emergency_name VARCHAR(160) NULL,
  ADD COLUMN emergency_phone VARCHAR(40) NULL,
  ADD COLUMN emergency_relationship VARCHAR(60) NULL,
  ADD COLUMN next_of_kin_relationship VARCHAR(60) NULL,
  ADD COLUMN blood_group VARCHAR(5) NULL,
  ADD COLUMN insurance_provider VARCHAR(160) NULL,
  ADD COLUMN insurance_no VARCHAR(80) NULL,
  ADD COLUMN preferred_contact VARCHAR(12) NULL,
  ADD COLUMN photo_file_id BIGINT NULL,
  ADD COLUMN registered_on DATE NULL,
  ADD COLUMN merged_into_id BIGINT NULL,
  DROP CONSTRAINT ck_patients_status,
  ADD CONSTRAINT ck_patients_status CHECK (status IN ('ACTIVE','INACTIVE','DECEASED','DUPLICATE')),
  ADD CONSTRAINT ck_patients_merged CHECK ((status = 'DUPLICATE') = (merged_into_id IS NOT NULL) AND merged_into_id IS DISTINCT FROM id),
  ADD CONSTRAINT ck_patients_blood CHECK (blood_group IS NULL OR blood_group IN ('A+','A-','B+','B-','AB+','AB-','O+','O-')),
  ADD CONSTRAINT ck_patients_contact CHECK (preferred_contact IS NULL OR preferred_contact IN ('PHONE','SMS','WHATSAPP','EMAIL'));
UPDATE patients SET registered_on = CAST(created_at AS date);
CREATE INDEX ix_patients_merged ON patients (tenant_id, merged_into_id) WHERE merged_into_id IS NOT NULL;

ALTER TABLE hospital_profiles
  ADD COLUMN restrict_charts BOOLEAN NOT NULL DEFAULT TRUE,
  ADD COLUMN identifier_fields VARCHAR(200) NOT NULL DEFAULT 'NIN,NHIA,HOSPITAL_NO,OTHER',
  ADD COLUMN administration_checks VARCHAR(500) NOT NULL DEFAULT 'Right patient,Right medicine,Right dose,Right route,Right time',
  ADD COLUMN overdue_dose_minutes INT NOT NULL DEFAULT 60,
  ADD COLUMN missed_dose_minutes INT NOT NULL DEFAULT 240,
  ADD COLUMN high_variance_value DECIMAL(19,2) NOT NULL DEFAULT 50000,
  ADD COLUMN waitlist_enabled BOOLEAN NOT NULL DEFAULT TRUE,
  ADD COLUMN booking_window_days INT NOT NULL DEFAULT 60,
  ADD COLUMN booking_notice_minutes INT NOT NULL DEFAULT 120,
  ADD CONSTRAINT ck_hospital_clinical CHECK (overdue_dose_minutes BETWEEN 5 AND 720 AND missed_dose_minutes BETWEEN 30 AND 1440 AND booking_window_days BETWEEN 1 AND 365 AND booking_notice_minutes BETWEEN 0 AND 10080);

CREATE TABLE patient_identifiers (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  patient_id BIGINT NOT NULL, kind VARCHAR(20) NOT NULL, value VARCHAR(80) NOT NULL,
  created_by BIGINT NULL, created_at TIMESTAMP(6) NOT NULL, updated_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT ck_patient_identifiers CHECK (kind IN ('NIN','NHIA','HOSPITAL_NO','PASSPORT','OTHER') AND length(trim(value)) > 0)
);
CREATE UNIQUE INDEX uk_patient_identifiers ON patient_identifiers (tenant_id, kind, upper(value));
CREATE INDEX ix_patient_identifiers ON patient_identifiers (tenant_id, patient_id);

CREATE TABLE patient_allergies (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  patient_id BIGINT NOT NULL, substance VARCHAR(160) NOT NULL, reaction VARCHAR(255) NULL, severity VARCHAR(12) NOT NULL DEFAULT 'UNKNOWN',
  status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE', noted_on DATE NULL, recorded_by_name VARCHAR(160) NOT NULL,
  created_by BIGINT NULL, created_at TIMESTAMP(6) NOT NULL, updated_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT ck_patient_allergies CHECK (severity IN ('MILD','MODERATE','SEVERE','UNKNOWN') AND status IN ('ACTIVE','RESOLVED','ENTERED_IN_ERROR'))
);
CREATE INDEX ix_patient_allergies ON patient_allergies (tenant_id, patient_id, status);

-- Medical, surgical, family and social history, and long-standing conditions as told by the patient.
CREATE TABLE patient_histories (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  patient_id BIGINT NOT NULL, kind VARCHAR(12) NOT NULL, details VARCHAR(1000) NOT NULL, since VARCHAR(60) NULL, status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE', recorded_by_name VARCHAR(160) NOT NULL,
  created_by BIGINT NULL, created_at TIMESTAMP(6) NOT NULL, updated_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT ck_patient_histories CHECK (kind IN ('MEDICAL','SURGICAL','FAMILY','SOCIAL','CONDITION') AND status IN ('ACTIVE','RESOLVED','ENTERED_IN_ERROR'))
);
CREATE INDEX ix_patient_histories ON patient_histories (tenant_id, patient_id, kind);

CREATE TABLE patient_consents (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  patient_id BIGINT NOT NULL, kind VARCHAR(20) NOT NULL, given BOOLEAN NOT NULL, given_by_name VARCHAR(160) NOT NULL, relationship VARCHAR(60) NULL, notes VARCHAR(500) NULL,
  recorded_by BIGINT NULL, recorded_by_name VARCHAR(160) NOT NULL, created_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT ck_patient_consents CHECK (kind IN ('TREATMENT','DATA_PROCESSING','PHOTOGRAPH','PROCEDURE','INFORMATION_SHARING','MESSAGES'))
);
CREATE INDEX ix_patient_consents ON patient_consents (tenant_id, patient_id, id);

-- Two records that may be one person. Nothing is merged by itself, and joining them moves nothing: the duplicate points at the
-- record to use, and the chart of that record shows both.
CREATE TABLE patient_duplicates (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  patient_id BIGINT NOT NULL, other_id BIGINT NOT NULL, reasons VARCHAR(255) NOT NULL, status VARCHAR(12) NOT NULL DEFAULT 'OPEN',
  decided_by BIGINT NULL, decided_by_name VARCHAR(160) NULL, decided_at TIMESTAMP(6) NULL, decision_note VARCHAR(500) NULL,
  created_by BIGINT NULL, created_at TIMESTAMP(6) NOT NULL, updated_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT ck_patient_duplicates CHECK (patient_id < other_id AND status IN ('OPEN','SAME','DIFFERENT'))
);
CREATE UNIQUE INDEX uk_patient_duplicates ON patient_duplicates (tenant_id, patient_id, other_id);

-- Who opened a chart, and why they were allowed to.
CREATE TABLE patient_access_log (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  patient_id BIGINT NOT NULL, user_id BIGINT NULL, user_name VARCHAR(160) NOT NULL, basis VARCHAR(20) NOT NULL, ip_address VARCHAR(60) NULL, created_at TIMESTAMP(6) NOT NULL
);
CREATE INDEX ix_patient_access_log ON patient_access_log (tenant_id, patient_id, id);

-- Emergency ("break glass") access: a reason is always given, it runs out, and somebody reviews it.
CREATE TABLE patient_access_grants (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  patient_id BIGINT NOT NULL, user_id BIGINT NOT NULL, user_name VARCHAR(160) NOT NULL, reason VARCHAR(500) NOT NULL, expires_at TIMESTAMP(6) NOT NULL,
  review VARCHAR(20) NOT NULL DEFAULT 'PENDING', reviewed_by BIGINT NULL, reviewed_by_name VARCHAR(160) NULL, reviewed_at TIMESTAMP(6) NULL, review_note VARCHAR(500) NULL, created_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT ck_patient_access_grants CHECK (review IN ('PENDING','JUSTIFIED','NOT_JUSTIFIED') AND length(trim(reason)) >= 10)
);
CREATE INDEX ix_patient_access_grants ON patient_access_grants (tenant_id, user_id, patient_id, expires_at);

-- What happened to any clinical or accountability record, in order. Never changed.
CREATE TABLE record_events (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  entity_type VARCHAR(20) NOT NULL, entity_id BIGINT NOT NULL, action VARCHAR(40) NOT NULL, from_status VARCHAR(30) NULL, to_status VARCHAR(30) NULL, note VARCHAR(1000) NULL,
  user_id BIGINT NULL, user_name VARCHAR(160) NOT NULL, created_at TIMESTAMP(6) NOT NULL
);
CREATE INDEX ix_record_events ON record_events (tenant_id, entity_type, entity_id, id);

-- ================================================================ wards, stores and people
ALTER TABLE warehouses ADD COLUMN department_id BIGINT NULL;

CREATE TABLE wards (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  name VARCHAR(120) NOT NULL, kind VARCHAR(12) NOT NULL DEFAULT 'WARD', department_id BIGINT NULL, warehouse_id BIGINT NULL, status VARCHAR(12) NOT NULL DEFAULT 'ACTIVE',
  created_by BIGINT NULL, created_at TIMESTAMP(6) NOT NULL, updated_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT uk_wards_name UNIQUE (tenant_id, name),
  CONSTRAINT ck_wards CHECK (kind IN ('WARD','ICU','MATERNITY','EMERGENCY','THEATRE') AND status IN ('ACTIVE','INACTIVE'))
);
CREATE TABLE beds (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  ward_id BIGINT NOT NULL, label VARCHAR(30) NOT NULL, status VARCHAR(12) NOT NULL DEFAULT 'ACTIVE',
  created_by BIGINT NULL, created_at TIMESTAMP(6) NOT NULL, updated_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT uk_beds_label UNIQUE (tenant_id, ward_id, label), CONSTRAINT ck_beds CHECK (status IN ('ACTIVE','INACTIVE'))
);
CREATE TABLE ward_assignments (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  ward_id BIGINT NOT NULL, employee_id BIGINT NOT NULL, from_date DATE NOT NULL, to_date DATE NULL,
  created_by BIGINT NULL, created_at TIMESTAMP(6) NOT NULL, updated_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT ck_ward_assignments CHECK (to_date IS NULL OR to_date >= from_date)
);
CREATE INDEX ix_ward_assignments ON ward_assignments (tenant_id, employee_id, from_date);

-- ================================================================ encounters, admissions, theatre
CREATE TABLE encounters (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  encounter_no VARCHAR(30) NOT NULL, patient_id BIGINT NOT NULL, kind VARCHAR(20) NOT NULL, department_id BIGINT NULL, clinician_id BIGINT NULL, branch_id BIGINT NOT NULL,
  arrival VARCHAR(12) NOT NULL, referred_from VARCHAR(200) NULL, referral_reason VARCHAR(500) NULL, triage VARCHAR(12) NULL, complaint VARCHAR(1000) NULL,
  admission_id BIGINT NULL, appointment_id BIGINT NULL, status VARCHAR(24) NOT NULL, stage VARCHAR(12) NOT NULL DEFAULT 'FRONT_DESK', stage_at TIMESTAMP(6) NOT NULL, draft JSONB NULL, draft_at TIMESTAMP(6) NULL, disposition VARCHAR(12) NULL, follow_up VARCHAR(1000) NULL, follow_up_on DATE NULL,
  -- stage is where the patient is waiting now; draft is the unfinished consultation, saved as it is typed.
  arrived_at TIMESTAMP(6) NULL, started_at TIMESTAMP(6) NULL, completed_at TIMESTAMP(6) NULL,
  created_by BIGINT NULL, created_at TIMESTAMP(6) NOT NULL, updated_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT uk_encounters_no UNIQUE (tenant_id, encounter_no),
  CONSTRAINT ck_encounters_kind CHECK (kind IN ('OUTPATIENT','EMERGENCY','INPATIENT_REVIEW','SPECIALIST','FOLLOW_UP','PROCEDURE','TELECONSULTATION')),
  CONSTRAINT ck_encounters_arrival CHECK (arrival IN ('WALK_IN','APPOINTMENT','REFERRED','EMERGENCY','INPATIENT') AND (arrival <> 'REFERRED' OR length(trim(referred_from)) > 0)),
  CONSTRAINT ck_encounters_triage CHECK (triage IS NULL OR triage IN ('RED','ORANGE','YELLOW','GREEN')),
  CONSTRAINT ck_encounters_stage CHECK (stage IN ('FRONT_DESK','VITALS','DOCTOR','WITH_DOCTOR','TESTS','DONE') AND (disposition IS NULL OR disposition IN ('OUTPATIENT','ADMIT','REFER'))),
  CONSTRAINT ck_encounters_status CHECK (status IN ('SCHEDULED','ARRIVED','IN_PROGRESS','AWAITING_INVESTIGATION','AWAITING_REVIEW','COMPLETED','CANCELLED'))
);
CREATE INDEX ix_encounters_patient ON encounters (tenant_id, patient_id, id);
CREATE INDEX ix_encounters_status ON encounters (tenant_id, status, id);
CREATE INDEX ix_encounters_clinician ON encounters (tenant_id, clinician_id, id);

CREATE TABLE admissions (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  admission_no VARCHAR(30) NOT NULL, patient_id BIGINT NOT NULL, encounter_id BIGINT NULL, ward_id BIGINT NOT NULL, bed_id BIGINT NULL, clinician_id BIGINT NULL, branch_id BIGINT NOT NULL,
  source VARCHAR(12) NOT NULL, referred_from VARCHAR(200) NULL, reason VARCHAR(1000) NOT NULL, status VARCHAR(12) NOT NULL DEFAULT 'ADMITTED', admitted_at TIMESTAMP(6) NOT NULL,
  discharged_at TIMESTAMP(6) NULL, outcome VARCHAR(20) NULL, discharge_note_id BIGINT NULL, discharged_by_name VARCHAR(160) NULL,
  created_by BIGINT NULL, created_at TIMESTAMP(6) NOT NULL, updated_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT uk_admissions_no UNIQUE (tenant_id, admission_no),
  CONSTRAINT ck_admissions_source CHECK (source IN ('OUTPATIENT','EMERGENCY','REFERRED','THEATRE','DIRECT') AND (source <> 'REFERRED' OR length(trim(referred_from)) > 0)),
  CONSTRAINT ck_admissions_status CHECK (status IN ('ADMITTED','DISCHARGED') AND (status = 'DISCHARGED') = (discharged_at IS NOT NULL AND outcome IS NOT NULL)),
  CONSTRAINT ck_admissions_outcome CHECK (outcome IS NULL OR outcome IN ('HOME','REFERRED_OUT','AGAINST_ADVICE','DIED','ABSCONDED'))
);
-- One open admission for a patient, one patient in a bed.
CREATE UNIQUE INDEX uk_admissions_open ON admissions (tenant_id, patient_id) WHERE status = 'ADMITTED';
CREATE UNIQUE INDEX uk_admissions_bed ON admissions (tenant_id, bed_id) WHERE status = 'ADMITTED' AND bed_id IS NOT NULL;
CREATE INDEX ix_admissions_ward ON admissions (tenant_id, ward_id, status);

CREATE TABLE admission_moves (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  admission_id BIGINT NOT NULL, from_ward_id BIGINT NULL, to_ward_id BIGINT NOT NULL, to_bed_id BIGINT NULL, reason VARCHAR(500) NULL, moved_by BIGINT NULL, moved_by_name VARCHAR(160) NOT NULL, created_at TIMESTAMP(6) NOT NULL
);
CREATE INDEX ix_admission_moves ON admission_moves (tenant_id, admission_id, id);

CREATE TABLE procedures (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  procedure_no VARCHAR(30) NOT NULL, patient_id BIGINT NOT NULL, encounter_id BIGINT NULL, admission_id BIGINT NULL, order_id BIGINT NULL, theatre_id BIGINT NULL, name VARCHAR(200) NOT NULL,
  surgeon_id BIGINT NULL, anaesthetist VARCHAR(160) NULL, team VARCHAR(500) NULL, anaesthesia VARCHAR(60) NULL, scheduled_at TIMESTAMP(6) NULL, started_at TIMESTAMP(6) NULL, ended_at TIMESTAMP(6) NULL,
  status VARCHAR(12) NOT NULL DEFAULT 'SCHEDULED', findings VARCHAR(4000) NULL, post_op_plan VARCHAR(4000) NULL, complications VARCHAR(2000) NULL,
  created_by BIGINT NULL, created_at TIMESTAMP(6) NOT NULL, updated_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT uk_procedures_no UNIQUE (tenant_id, procedure_no),
  CONSTRAINT ck_procedures CHECK (status IN ('SCHEDULED','IN_THEATRE','RECOVERY','COMPLETED','CANCELLED') AND (ended_at IS NULL OR ended_at >= started_at))
);
CREATE INDEX ix_procedures_patient ON procedures (tenant_id, patient_id, id);
CREATE INDEX ix_procedures_status ON procedures (tenant_id, status, scheduled_at);

-- ================================================================ notes, observations, diagnoses
CREATE TABLE note_templates (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  name VARCHAR(120) NOT NULL, kind VARCHAR(12) NOT NULL, sections JSONB NOT NULL, status VARCHAR(12) NOT NULL DEFAULT 'ACTIVE',
  created_by BIGINT NULL, created_at TIMESTAMP(6) NOT NULL, updated_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT uk_note_templates UNIQUE (tenant_id, name),
  CONSTRAINT ck_note_templates CHECK (kind IN ('CONSULTATION','PROGRESS','NURSING','DISCHARGE','THEATRE') AND status IN ('ACTIVE','INACTIVE') AND jsonb_typeof(sections) = 'array')
);
CREATE TABLE clinical_notes (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  patient_id BIGINT NOT NULL, encounter_id BIGINT NULL, admission_id BIGINT NULL, procedure_id BIGINT NULL, template_id BIGINT NULL, kind VARCHAR(12) NOT NULL, title VARCHAR(160) NOT NULL,
  content JSONB NOT NULL, status VARCHAR(12) NOT NULL DEFAULT 'DRAFT', version_no INT NOT NULL DEFAULT 0, author_id BIGINT NULL, author_name VARCHAR(160) NOT NULL, signed_at TIMESTAMP(6) NULL,
  created_by BIGINT NULL, created_at TIMESTAMP(6) NOT NULL, updated_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT ck_clinical_notes CHECK (kind IN ('CONSULTATION','PROGRESS','NURSING','DISCHARGE','THEATRE') AND status IN ('DRAFT','SIGNED','AMENDED') AND (status = 'DRAFT') = (version_no = 0))
);
CREATE INDEX ix_clinical_notes ON clinical_notes (tenant_id, patient_id, id);
CREATE INDEX ix_clinical_notes_encounter ON clinical_notes (tenant_id, encounter_id);
CREATE TABLE clinical_note_versions (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  note_id BIGINT NOT NULL, version_no INT NOT NULL, content JSONB NOT NULL, reason VARCHAR(500) NULL, author_id BIGINT NULL, author_name VARCHAR(160) NOT NULL, created_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT uk_clinical_note_versions UNIQUE (tenant_id, note_id, version_no),
  CONSTRAINT ck_clinical_note_versions CHECK (version_no = 1 OR length(trim(reason)) >= 5)
);

-- min and max only catch typing mistakes. ref_low and ref_high are the hospital's own, and empty until it sets them.
CREATE TABLE observation_types (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  code VARCHAR(20) NOT NULL, label VARCHAR(80) NOT NULL, unit VARCHAR(20) NULL, min_value DECIMAL(12,3) NULL, max_value DECIMAL(12,3) NULL, ref_low DECIMAL(12,3) NULL, ref_high DECIMAL(12,3) NULL,
  ref_source VARCHAR(200) NULL, sort_order INT NOT NULL DEFAULT 0, status VARCHAR(12) NOT NULL DEFAULT 'ACTIVE',
  created_by BIGINT NULL, created_at TIMESTAMP(6) NOT NULL, updated_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT uk_observation_types UNIQUE (tenant_id, code),
  CONSTRAINT ck_observation_types CHECK (status IN ('ACTIVE','INACTIVE') AND ((ref_low IS NULL AND ref_high IS NULL) OR length(trim(ref_source)) > 0))
);
CREATE TABLE observations (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  patient_id BIGINT NOT NULL, encounter_id BIGINT NULL, admission_id BIGINT NULL, set_no BIGINT NOT NULL, code VARCHAR(20) NOT NULL, label VARCHAR(80) NOT NULL, value DECIMAL(12,3) NOT NULL, unit VARCHAR(20) NULL,
  out_of_range BOOLEAN NOT NULL DEFAULT FALSE, context VARCHAR(255) NULL, taken_at TIMESTAMP(6) NOT NULL, corrects_id BIGINT NULL, correction_reason VARCHAR(255) NULL,
  recorded_by BIGINT NULL, recorded_by_name VARCHAR(160) NOT NULL, created_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT ck_observations CHECK (corrects_id IS NULL OR length(trim(correction_reason)) >= 5)
);
CREATE INDEX ix_observations ON observations (tenant_id, patient_id, code, taken_at);
CREATE UNIQUE INDEX uk_observations_corrects ON observations (tenant_id, corrects_id) WHERE corrects_id IS NOT NULL;

-- tenant_id is empty for the codes every hospital has, and set for the ones a hospital adds.
CREATE TABLE clinical_codes (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NULL,
  system VARCHAR(10) NOT NULL DEFAULT 'ICD10', code VARCHAR(20) NOT NULL, title VARCHAR(255) NOT NULL, created_at TIMESTAMP(6) NOT NULL DEFAULT (now() AT TIME ZONE 'UTC'),
  CONSTRAINT ck_clinical_codes CHECK (system IN ('ICD10','ICD11','LOCAL'))
);
CREATE UNIQUE INDEX uk_clinical_codes ON clinical_codes (COALESCE(tenant_id, 0), system, code);

CREATE TABLE diagnoses (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  patient_id BIGINT NOT NULL, encounter_id BIGINT NULL, admission_id BIGINT NULL, code_system VARCHAR(10) NULL, code VARCHAR(20) NULL, title VARCHAR(255) NOT NULL,
  rank VARCHAR(12) NOT NULL, certainty VARCHAR(12) NOT NULL, status VARCHAR(12) NOT NULL DEFAULT 'ACTIVE', diagnosed_on DATE NOT NULL, clinician_id BIGINT NULL, clinician_name VARCHAR(160) NOT NULL, notes VARCHAR(1000) NULL,
  created_by BIGINT NULL, created_at TIMESTAMP(6) NOT NULL, updated_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT ck_diagnoses CHECK (rank IN ('PRIMARY','SECONDARY','DIFFERENTIAL') AND certainty IN ('PROVISIONAL','CONFIRMED') AND status IN ('ACTIVE','CHRONIC','RESOLVED','HISTORICAL','RULED_OUT') AND (code IS NULL) = (code_system IS NULL))
);
CREATE INDEX ix_diagnoses ON diagnoses (tenant_id, patient_id, id);
CREATE INDEX ix_diagnoses_code ON diagnoses (tenant_id, code, diagnosed_on);

-- ================================================================ orders
CREATE TABLE clinical_orders (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  order_no VARCHAR(30) NOT NULL, kind VARCHAR(12) NOT NULL, patient_id BIGINT NOT NULL, encounter_id BIGINT NULL, admission_id BIGINT NULL, department_id BIGINT NULL, warehouse_id BIGINT NULL, branch_id BIGINT NOT NULL,
  clinician_id BIGINT NULL, clinician_user_id BIGINT NULL, clinician_name VARCHAR(160) NOT NULL, priority VARCHAR(10) NOT NULL DEFAULT 'ROUTINE', title VARCHAR(255) NOT NULL, indication VARCHAR(500) NULL, instructions VARCHAR(1000) NULL,
  details JSONB NULL, inpatient BOOLEAN NOT NULL DEFAULT FALSE, status VARCHAR(20) NOT NULL, status_note VARCHAR(500) NULL, ordered_at TIMESTAMP(6) NOT NULL, completed_at TIMESTAMP(6) NULL, reviewed_at TIMESTAMP(6) NULL, reviewed_by_name VARCHAR(160) NULL,
  created_by BIGINT NULL, created_at TIMESTAMP(6) NOT NULL, updated_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT uk_clinical_orders_no UNIQUE (tenant_id, order_no),
  CONSTRAINT ck_clinical_orders CHECK (kind IN ('MEDICATION','LAB','IMAGING','PROCEDURE','REFERRAL','OTHER') AND priority IN ('ROUTINE','URGENT','STAT')
    AND status IN ('DRAFT','SUBMITTED','PENDING','ACCEPTED','IN_PROGRESS','COMPLETED','CANCELLED','REJECTED','RESULT_AVAILABLE'))
);
CREATE INDEX ix_clinical_orders_patient ON clinical_orders (tenant_id, patient_id, id);
CREATE INDEX ix_clinical_orders_queue ON clinical_orders (tenant_id, kind, status, id);
-- What was found: an imaging report, a procedure outcome, a referral reply. A change is a new version.
CREATE TABLE order_reports (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  order_id BIGINT NOT NULL, version_no INT NOT NULL, findings VARCHAR(8000) NOT NULL, conclusion VARCHAR(2000) NULL, reason VARCHAR(500) NULL, author_id BIGINT NULL, author_name VARCHAR(160) NOT NULL, created_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT uk_order_reports UNIQUE (tenant_id, order_id, version_no), CONSTRAINT ck_order_reports CHECK (version_no = 1 OR length(trim(reason)) >= 5)
);

-- ================================================================ medicines
-- What a clinician needs to know about an item the hospital already stocks.
CREATE TABLE medicine_details (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  product_id BIGINT NOT NULL, generic_name VARCHAR(160) NOT NULL, brand_name VARCHAR(160) NULL, active_ingredients VARCHAR(300) NULL, strength VARCHAR(60) NULL, form VARCHAR(40) NULL, route VARCHAR(30) NULL,
  pack_size VARCHAR(60) NULL, manufacturer VARCHAR(160) NULL, registration_no VARCHAR(60) NULL, drug_class VARCHAR(160) NULL, formulary VARCHAR(20) NOT NULL DEFAULT 'FORMULARY', controlled_class VARCHAR(40) NULL, storage VARCHAR(160) NULL, synonyms VARCHAR(300) NULL,
  created_by BIGINT NULL, created_at TIMESTAMP(6) NOT NULL, updated_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT uk_medicine_details UNIQUE (tenant_id, product_id), CONSTRAINT ck_medicine_details CHECK (formulary IN ('FORMULARY','RESTRICTED','NON_FORMULARY'))
);
-- Interaction, dose and precaution rules a hospital brings from a source it is licensed to use. Empty until it does.
CREATE TABLE medicine_rules (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  kind VARCHAR(20) NOT NULL, ingredient VARCHAR(160) NOT NULL, other_ingredient VARCHAR(160) NULL, max_daily_dose DECIMAL(12,3) NULL, dose_unit VARCHAR(20) NULL, level VARCHAR(10) NOT NULL, message VARCHAR(500) NOT NULL,
  source VARCHAR(255) NOT NULL, status VARCHAR(12) NOT NULL DEFAULT 'ACTIVE', created_by BIGINT NULL, created_at TIMESTAMP(6) NOT NULL, updated_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT ck_medicine_rules CHECK (kind IN ('INTERACTION','DOSE','PRECAUTION') AND level IN ('INFO','REVIEW','HARD_STOP') AND status IN ('ACTIVE','INACTIVE') AND length(trim(source)) > 0
    AND (kind <> 'INTERACTION' OR other_ingredient IS NOT NULL) AND (kind <> 'DOSE' OR (max_daily_dose > 0 AND dose_unit IS NOT NULL)))
);

-- One medicine on a prescription (a MEDICATION order). quantity is in the item's stock unit; units_per_dose says how many of
-- those one dose uses. Writing a prescription touches no stock. product_id is empty when the doctor typed a medicine that is
-- not in the stock list; the pharmacist then says which item it is (matched_product_id) before anything can be given out.
CREATE TABLE medication_lines (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  order_id BIGINT NOT NULL, line_no INT NOT NULL, patient_id BIGINT NOT NULL, product_id BIGINT NULL, matched_product_id BIGINT NULL, medicine_name VARCHAR(180) NOT NULL, strength VARCHAR(60) NULL, form VARCHAR(40) NULL, unit_code VARCHAR(20) NOT NULL,
  dose DECIMAL(12,3) NOT NULL, dose_unit VARCHAR(20) NOT NULL, units_per_dose DECIMAL(19,4) NOT NULL, route VARCHAR(30) NOT NULL, frequency VARCHAR(20) NOT NULL, times VARCHAR(120) NULL, as_needed BOOLEAN NOT NULL DEFAULT FALSE, rate VARCHAR(80) NULL,
  duration_days INT NOT NULL, quantity DECIMAL(19,4) NOT NULL, refills INT NOT NULL DEFAULT 0, start_date DATE NOT NULL, stop_date DATE NOT NULL, instructions VARCHAR(500) NULL, dispensing_note VARCHAR(500) NULL,
  status VARCHAR(20) NOT NULL DEFAULT 'PENDING', status_note VARCHAR(500) NULL, stopped_at TIMESTAMP(6) NULL, stopped_by_name VARCHAR(160) NULL, replaces_id BIGINT NULL,
  created_at TIMESTAMP(6) NOT NULL, updated_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT uk_medication_lines UNIQUE (tenant_id, order_id, line_no),
  CONSTRAINT ck_medication_lines CHECK (dose > 0 AND units_per_dose > 0 AND quantity > 0 AND duration_days BETWEEN 1 AND 365 AND refills BETWEEN 0 AND 12 AND stop_date >= start_date
    AND status IN ('PENDING','ACCEPTED','CLARIFICATION','UNAVAILABLE','PARTIAL','DISPENSED','CLOSED_SHORT','REJECTED','STOPPED','CANCELLED'))
);
CREATE INDEX ix_medication_lines_patient ON medication_lines (tenant_id, patient_id, status);
CREATE INDEX ix_medication_lines_product ON medication_lines (tenant_id, product_id);

-- What doctors type for themselves, offered in the lists from then on.
CREATE TABLE typed_choices (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  kind VARCHAR(12) NOT NULL, label VARCHAR(180) NOT NULL, form VARCHAR(40) NULL, product_id BIGINT NULL, uses INT NOT NULL DEFAULT 1, added_by_name VARCHAR(160) NOT NULL, status VARCHAR(12) NOT NULL DEFAULT 'ACTIVE',
  created_by BIGINT NULL, created_at TIMESTAMP(6) NOT NULL, updated_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT ck_typed_choices CHECK (kind IN ('MEDICINE','IMAGING','PROCEDURE','REFERRAL','OTHER','COMPLAINT') AND status IN ('ACTIVE','INACTIVE'))
);
CREATE UNIQUE INDEX uk_typed_choices ON typed_choices (tenant_id, kind, lower(label));

CREATE TABLE medication_alerts (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  line_id BIGINT NOT NULL, kind VARCHAR(20) NOT NULL, level VARCHAR(10) NOT NULL, message VARCHAR(500) NOT NULL, source VARCHAR(255) NOT NULL, override_reason VARCHAR(500) NULL, override_by BIGINT NULL, override_by_name VARCHAR(160) NULL, created_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT ck_medication_alerts CHECK (level IN ('INFO','REVIEW','HARD_STOP') AND (level <> 'HARD_STOP' OR length(trim(override_reason)) >= 5))
);
CREATE INDEX ix_medication_alerts ON medication_alerts (tenant_id, line_id);

-- A dispensing made for a prescription says which line, and whether a nurse gave it straight from ward stock. Those that take
-- patient stock off the shelf stay the only medicine deduction there is.
ALTER TABLE dispensings ADD COLUMN order_id BIGINT NULL, ADD COLUMN admission_id BIGINT NULL, ADD COLUMN from_ward_stock BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE dispensing_lines ADD COLUMN medication_line_id BIGINT NULL, ADD COLUMN expiry_date DATE NULL;
CREATE INDEX ix_dispensings_order ON dispensings (tenant_id, order_id) WHERE order_id IS NOT NULL;
CREATE INDEX ix_dispensing_lines_medication ON dispensing_lines (tenant_id, medication_line_id) WHERE medication_line_id IS NOT NULL;

-- The timetable of an inpatient medicine. Each dose has one outcome.
CREATE TABLE medication_doses (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  line_id BIGINT NOT NULL, patient_id BIGINT NOT NULL, due_at TIMESTAMP(6) NOT NULL, status VARCHAR(16) NOT NULL DEFAULT 'DUE', updated_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT uk_medication_doses UNIQUE (tenant_id, line_id, due_at),
  CONSTRAINT ck_medication_doses CHECK (status IN ('DUE','GIVEN','PARTIAL','WITHHELD','REFUSED','MISSED','NOT_AVAILABLE','CANCELLED'))
);
CREATE INDEX ix_medication_doses_due ON medication_doses (tenant_id, status, due_at);

CREATE TABLE medication_administrations (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  line_id BIGINT NOT NULL, dose_id BIGINT NULL, patient_id BIGINT NOT NULL, admission_id BIGINT NULL, ward_id BIGINT NULL, outcome VARCHAR(16) NOT NULL, dose DECIMAL(12,3) NOT NULL DEFAULT 0, dose_unit VARCHAR(20) NOT NULL,
  quantity DECIMAL(19,4) NOT NULL DEFAULT 0, route VARCHAR(30) NULL, site VARCHAR(80) NULL, given_at TIMESTAMP(6) NOT NULL, identity_check VARCHAR(20) NULL, checks VARCHAR(500) NULL,
  response VARCHAR(500) NULL, reason VARCHAR(500) NULL, adverse_reaction VARCHAR(1000) NULL, witness_name VARCHAR(160) NULL, nurse_id BIGINT NULL, nurse_user_id BIGINT NULL, nurse_name VARCHAR(160) NOT NULL, created_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT ck_medication_administrations CHECK (outcome IN ('GIVEN','PARTIAL','WITHHELD','REFUSED','MISSED','NOT_AVAILABLE')
    AND ((outcome IN ('GIVEN','PARTIAL') AND quantity > 0 AND dose > 0 AND identity_check IS NOT NULL) OR (outcome NOT IN ('GIVEN','PARTIAL') AND quantity = 0 AND length(trim(reason)) >= 3)))
);
-- The same dose cannot be recorded twice, whatever two phones do at once.
CREATE UNIQUE INDEX uk_medication_administrations_dose ON medication_administrations (tenant_id, dose_id) WHERE dose_id IS NOT NULL;
CREATE INDEX ix_medication_administrations ON medication_administrations (tenant_id, patient_id, id);
CREATE INDEX ix_medication_administrations_line ON medication_administrations (tenant_id, line_id);

-- Every unit a nurse gives, a patient returns or somebody spills is taken from a dispensing line. Together they can never pass
-- what that line dispensed (trg_medication_uses), which is what makes one unit leave stock once and be used once.
CREATE TABLE medication_uses (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  dispensing_line_id BIGINT NOT NULL, administration_id BIGINT NULL, loss_id BIGINT NULL, quantity DECIMAL(19,4) NOT NULL, created_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT ck_medication_uses CHECK (quantity > 0 AND (administration_id IS NULL) <> (loss_id IS NULL))
);
CREATE INDEX ix_medication_uses_line ON medication_uses (tenant_id, dispensing_line_id);
CREATE INDEX ix_medication_uses_administration ON medication_uses (tenant_id, administration_id);

-- Dispensed medicine that was not given. A RETURN waits for inspection; only then can it go back on the shelf.
CREATE TABLE medication_losses (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  loss_no VARCHAR(30) NOT NULL, kind VARCHAR(12) NOT NULL, dispensing_line_id BIGINT NOT NULL, medication_line_id BIGINT NULL, patient_id BIGINT NOT NULL, department_id BIGINT NULL, product_id BIGINT NOT NULL, batch_no VARCHAR(60) NULL,
  quantity DECIMAL(19,4) NOT NULL, value DECIMAL(19,2) NOT NULL, opened BOOLEAN NOT NULL DEFAULT FALSE, reason VARCHAR(500) NOT NULL, status VARCHAR(20) NOT NULL, reported_by BIGINT NULL, reported_by_name VARCHAR(160) NOT NULL,
  decided_by BIGINT NULL, decided_by_name VARCHAR(160) NULL, decided_at TIMESTAMP(6) NULL, decision_note VARCHAR(500) NULL, return_dispensing_id BIGINT NULL, created_at TIMESTAMP(6) NOT NULL, updated_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT uk_medication_losses_no UNIQUE (tenant_id, loss_no),
  CONSTRAINT ck_medication_losses CHECK (quantity > 0 AND kind IN ('RETURN','WASTAGE','DAMAGED','EXPIRED','SPILLAGE','PART_USED') AND status IN ('AWAITING_INSPECTION','RESTOCKED','DESTROYED','RECORDED')
    AND (status = 'RESTOCKED') = (return_dispensing_id IS NOT NULL) AND NOT (opened AND status = 'RESTOCKED'))
);
CREATE INDEX ix_medication_losses ON medication_losses (tenant_id, status, id);

-- ================================================================ items used in wards, theatres, laboratories and departments
-- Gauze, gloves, reagents: taken from the store of the place that used them, for a patient, procedure, test or the department.
CREATE TABLE stock_usages (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  usage_no VARCHAR(30) NOT NULL, warehouse_id BIGINT NOT NULL, branch_id BIGINT NOT NULL, department_id BIGINT NULL, ward_id BIGINT NULL, purpose VARCHAR(16) NOT NULL, patient_id BIGINT NULL, encounter_id BIGINT NULL, admission_id BIGINT NULL, procedure_id BIGINT NULL, lab_item_id BIGINT NULL,
  notes VARCHAR(500) NULL, total_value DECIMAL(19,2) NOT NULL, used_on DATE NOT NULL, used_by BIGINT NULL, used_by_name VARCHAR(160) NOT NULL, created_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT uk_stock_usages_no UNIQUE (tenant_id, usage_no),
  CONSTRAINT ck_stock_usages CHECK (purpose IN ('PATIENT_CARE','PROCEDURE','LAB_TEST','REPEAT_TEST','FAILED_TEST','QUALITY_CONTROL','DEPARTMENT','WASTAGE','SPILLAGE','DAMAGED','EXPIRED')
    AND (purpose <> 'PATIENT_CARE' OR patient_id IS NOT NULL) AND (purpose <> 'PROCEDURE' OR procedure_id IS NOT NULL) AND (purpose NOT IN ('WASTAGE','SPILLAGE','DAMAGED','EXPIRED') OR length(trim(notes)) >= 3))
);
CREATE INDEX ix_stock_usages_date ON stock_usages (tenant_id, used_on, warehouse_id);
CREATE INDEX ix_stock_usages_patient ON stock_usages (tenant_id, patient_id);
CREATE TABLE stock_usage_lines (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  usage_id BIGINT NOT NULL, line_no INT NOT NULL, product_id BIGINT NOT NULL, product_name VARCHAR(180) NOT NULL, unit_code VARCHAR(20) NOT NULL, batch_no VARCHAR(60) NULL, quantity DECIMAL(19,4) NOT NULL, expected_quantity DECIMAL(19,4) NULL, value DECIMAL(19,2) NOT NULL,
  CONSTRAINT ck_stock_usage_lines CHECK (quantity > 0)
);
CREATE INDEX ix_stock_usage_lines ON stock_usage_lines (tenant_id, usage_id, line_no);
CREATE INDEX ix_stock_usage_lines_product ON stock_usage_lines (tenant_id, product_id);
-- What a test or a named procedure is expected to use. A suggestion to confirm, never a deduction.
CREATE TABLE usage_profiles (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  kind VARCHAR(12) NOT NULL, lab_test_id BIGINT NULL, procedure_name VARCHAR(200) NULL, product_id BIGINT NOT NULL, quantity DECIMAL(19,4) NOT NULL,
  created_by BIGINT NULL, created_at TIMESTAMP(6) NOT NULL, updated_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT ck_usage_profiles CHECK (quantity > 0 AND ((kind = 'LAB_TEST' AND lab_test_id IS NOT NULL) OR (kind = 'PROCEDURE' AND procedure_name IS NOT NULL)))
);
CREATE INDEX ix_usage_profiles ON usage_profiles (tenant_id, lab_test_id);

ALTER TABLE stock_movements DROP CONSTRAINT ck_stock_mov_type;
ALTER TABLE stock_movements ADD CONSTRAINT ck_stock_mov_type CHECK (movement_type IN
    ('OPENING','PURCHASE_RECEIPT','PURCHASE_RETURN','SALE','SALE_RETURN','SALE_CANCEL',
     'TRANSFER_OUT','TRANSFER_IN','ADJUSTMENT_IN','ADJUSTMENT_OUT','DAMAGE','STOCKTAKE','DISPENSE','DEPARTMENT_ISSUE','DISPENSE_RETURN','PATIENT_USE','DEPARTMENT_USE','WASTAGE'));

-- ================================================================ laboratory
-- parameters: [{key, label, type NUMBER|TEXT|CHOICE, unit, low, high, choices}]. Ranges are the laboratory's own.
CREATE TABLE lab_tests (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  code VARCHAR(20) NOT NULL, name VARCHAR(160) NOT NULL, category VARCHAR(20) NOT NULL, specimen VARCHAR(80) NOT NULL, container VARCHAR(80) NULL, instructions VARCHAR(500) NULL, department_id BIGINT NULL, turnaround_hours INT NULL, price DECIMAL(19,2) NULL,
  parameters JSONB NOT NULL, needs_setup BOOLEAN NOT NULL DEFAULT FALSE, uses INT NOT NULL DEFAULT 0, status VARCHAR(12) NOT NULL DEFAULT 'ACTIVE', created_by BIGINT NULL, created_at TIMESTAMP(6) NOT NULL, updated_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT uk_lab_tests_code UNIQUE (tenant_id, code),
  CONSTRAINT ck_lab_tests CHECK (category IN ('HAEMATOLOGY','CHEMISTRY','MICROBIOLOGY','SEROLOGY','PARASITOLOGY','URINALYSIS','ENDOCRINOLOGY','HISTOPATHOLOGY','OTHER') AND status IN ('ACTIVE','INACTIVE') AND jsonb_typeof(parameters) = 'array')
);
CREATE TABLE lab_specimens (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  specimen_no VARCHAR(30) NOT NULL, order_id BIGINT NOT NULL, patient_id BIGINT NOT NULL, specimen VARCHAR(80) NOT NULL, status VARCHAR(12) NOT NULL DEFAULT 'COLLECTED', collected_by BIGINT NULL, collected_by_name VARCHAR(160) NOT NULL, collected_at TIMESTAMP(6) NOT NULL,
  received_by_name VARCHAR(160) NULL, received_at TIMESTAMP(6) NULL, reject_reason VARCHAR(500) NULL, updated_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT uk_lab_specimens_no UNIQUE (tenant_id, specimen_no), CONSTRAINT ck_lab_specimens CHECK (status IN ('COLLECTED','RECEIVED','REJECTED') AND (status <> 'REJECTED' OR length(trim(reject_reason)) >= 3))
);
CREATE INDEX ix_lab_specimens ON lab_specimens (tenant_id, order_id);
CREATE TABLE lab_items (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  order_id BIGINT NOT NULL, patient_id BIGINT NOT NULL, test_id BIGINT NOT NULL, test_name VARCHAR(160) NOT NULL, specimen_id BIGINT NULL, status VARCHAR(24) NOT NULL DEFAULT 'AWAITING_COLLECTION', status_note VARCHAR(500) NULL, released_at TIMESTAMP(6) NULL,
  created_at TIMESTAMP(6) NOT NULL, updated_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT ck_lab_items CHECK (status IN ('ORDERED','AWAITING_COLLECTION','COLLECTED','RECEIVED','PROCESSING','AWAITING_VERIFICATION','VERIFIED','RELEASED','CANCELLED','REJECTED_SPECIMEN'))
);
CREATE INDEX ix_lab_items_order ON lab_items (tenant_id, order_id);
CREATE INDEX ix_lab_items_status ON lab_items (tenant_id, status, id);
CREATE INDEX ix_lab_items_patient ON lab_items (tenant_id, patient_id, id);
CREATE TABLE lab_results (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  item_id BIGINT NOT NULL, version_no INT NOT NULL, results JSONB NOT NULL, abnormal BOOLEAN NOT NULL DEFAULT FALSE, comments VARCHAR(1000) NULL, interpretation VARCHAR(2000) NULL, amend_reason VARCHAR(500) NULL,
  entered_by BIGINT NULL, entered_by_name VARCHAR(160) NOT NULL, entered_at TIMESTAMP(6) NOT NULL, verified_by BIGINT NULL, verified_by_name VARCHAR(160) NULL, verified_at TIMESTAMP(6) NULL,
  CONSTRAINT uk_lab_results UNIQUE (tenant_id, item_id, version_no), CONSTRAINT ck_lab_results CHECK ((version_no = 1 OR length(trim(amend_reason)) >= 5) AND (verified_at IS NULL) = (verified_by_name IS NULL))
);
CREATE TABLE lab_controls (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  test_id BIGINT NOT NULL, lot_no VARCHAR(60) NOT NULL, level VARCHAR(40) NULL, expected VARCHAR(120) NOT NULL, measured VARCHAR(120) NOT NULL, passed BOOLEAN NOT NULL, action_taken VARCHAR(500) NULL, run_by BIGINT NULL, run_by_name VARCHAR(160) NOT NULL, created_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT ck_lab_controls CHECK (passed OR length(trim(action_taken)) >= 3)
);
CREATE INDEX ix_lab_controls ON lab_controls (tenant_id, test_id, id);

-- ================================================================ nursing
CREATE TABLE care_plans (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  patient_id BIGINT NOT NULL, encounter_id BIGINT NULL, admission_id BIGINT NULL, kind VARCHAR(12) NOT NULL DEFAULT 'NURSING', problem VARCHAR(500) NOT NULL, goal VARCHAR(500) NULL, actions VARCHAR(2000) NOT NULL, response VARCHAR(1000) NULL, review_on DATE NULL, status VARCHAR(12) NOT NULL DEFAULT 'ACTIVE', author_name VARCHAR(160) NOT NULL,
  created_by BIGINT NULL, created_at TIMESTAMP(6) NOT NULL, updated_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT ck_care_plans CHECK (kind IN ('NURSING','TREATMENT') AND status IN ('ACTIVE','MET','STOPPED'))
);
CREATE INDEX ix_care_plans ON care_plans (tenant_id, patient_id, status);
CREATE TABLE escalations (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  patient_id BIGINT NOT NULL, admission_id BIGINT NULL, level VARCHAR(10) NOT NULL, concern VARCHAR(1000) NOT NULL, status VARCHAR(12) NOT NULL DEFAULT 'OPEN', raised_by BIGINT NULL, raised_by_name VARCHAR(160) NOT NULL, answered_by_name VARCHAR(160) NULL, answered_at TIMESTAMP(6) NULL, answer VARCHAR(1000) NULL, created_at TIMESTAMP(6) NOT NULL, updated_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT ck_escalations CHECK (level IN ('CONCERN','URGENT','EMERGENCY') AND status IN ('OPEN','ANSWERED'))
);
CREATE INDEX ix_escalations ON escalations (tenant_id, status, id);
CREATE TABLE handovers (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  handover_no VARCHAR(30) NOT NULL, ward_id BIGINT NOT NULL, shift_id BIGINT NULL, handover_on DATE NOT NULL, from_employee_id BIGINT NOT NULL, from_name VARCHAR(160) NOT NULL, to_employee_id BIGINT NOT NULL, to_name VARCHAR(160) NOT NULL,
  snapshot JSONB NOT NULL, observations VARCHAR(4000) NULL, unresolved VARCHAR(4000) NULL, follow_up VARCHAR(4000) NULL, stock_issues VARCHAR(2000) NULL, status VARCHAR(12) NOT NULL DEFAULT 'SUBMITTED', acknowledged_at TIMESTAMP(6) NULL, acknowledge_note VARCHAR(1000) NULL, created_at TIMESTAMP(6) NOT NULL, updated_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT uk_handovers_no UNIQUE (tenant_id, handover_no),
  CONSTRAINT ck_handovers CHECK (from_employee_id <> to_employee_id AND status IN ('SUBMITTED','ACKNOWLEDGED') AND (status = 'ACKNOWLEDGED') = (acknowledged_at IS NOT NULL))
);
CREATE INDEX ix_handovers ON handovers (tenant_id, ward_id, id);

-- ================================================================ end-of-day accountability
-- Who must file. Every field that is set must match the member of staff; an empty one matches anybody.
CREATE TABLE accountability_rules (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  warehouse_id BIGINT NOT NULL, department_id BIGINT NULL, role_id BIGINT NULL, job_title VARCHAR(120) NULL, shift_id BIGINT NULL, employee_id BIGINT NULL, status VARCHAR(12) NOT NULL DEFAULT 'ACTIVE',
  created_by BIGINT NULL, created_at TIMESTAMP(6) NOT NULL, updated_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT ck_accountability_rules CHECK (status IN ('ACTIVE','INACTIVE') AND num_nonnulls(department_id, role_id, job_title, shift_id, employee_id) > 0)
);
-- One report for a store and a day (and a shift, if the hospital closes by shift). It covers the ledger entries after
-- opening_movement_id up to closing_movement_id, so the opening of one report is always the closing of the one before.
CREATE TABLE day_reports (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  report_no VARCHAR(30) NOT NULL, warehouse_id BIGINT NOT NULL, department_id BIGINT NULL, report_date DATE NOT NULL, shift_id BIGINT NULL, status VARCHAR(12) NOT NULL DEFAULT 'DRAFT', opening_movement_id BIGINT NOT NULL, closing_movement_id BIGINT NULL, opened_at TIMESTAMP(6) NOT NULL,
  opening_checked_by_name VARCHAR(160) NULL, opening_checked_at TIMESTAMP(6) NULL, opening_note VARCHAR(500) NULL, issues VARCHAR(2000) NULL, comments VARCHAR(2000) NULL, submitted_by BIGINT NULL, submitted_by_name VARCHAR(160) NULL, submitted_at TIMESTAMP(6) NULL,
  reviewed_by_name VARCHAR(160) NULL, reviewed_at TIMESTAMP(6) NULL, review_note VARCHAR(1000) NULL, created_by BIGINT NULL, created_at TIMESTAMP(6) NOT NULL, updated_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT uk_day_reports_no UNIQUE (tenant_id, report_no),
  CONSTRAINT ck_day_reports CHECK (status IN ('DRAFT','SUBMITTED','APPROVED') AND (status = 'DRAFT') = (submitted_at IS NULL) AND (status = 'DRAFT' OR closing_movement_id IS NOT NULL))
);
CREATE UNIQUE INDEX uk_day_reports_once ON day_reports (tenant_id, warehouse_id, report_date, COALESCE(shift_id, 0));
CREATE INDEX ix_day_reports_date ON day_reports (tenant_id, report_date, status);
CREATE TABLE day_report_lines (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  report_id BIGINT NOT NULL, product_id BIGINT NOT NULL, product_name VARCHAR(180) NOT NULL, unit_code VARCHAR(20) NOT NULL, batch_no VARCHAR(60) NULL,
  opening DECIMAL(19,4) NOT NULL, receipts DECIMAL(19,4) NOT NULL, transfers_in DECIMAL(19,4) NOT NULL, returns DECIMAL(19,4) NOT NULL, transfers_out DECIMAL(19,4) NOT NULL, patient_use DECIMAL(19,4) NOT NULL, department_use DECIMAL(19,4) NOT NULL, wastage DECIMAL(19,4) NOT NULL, corrections DECIMAL(19,4) NOT NULL,
  expected DECIMAL(19,4) NOT NULL, counted DECIMAL(19,4) NOT NULL, variance DECIMAL(19,4) NOT NULL, carried DECIMAL(19,4) NOT NULL DEFAULT 0, unit_cost DECIMAL(19,6) NOT NULL, variance_value DECIMAL(19,2) NOT NULL, note VARCHAR(500) NULL,
  -- The sum the report shows is the sum that is stored.
  CONSTRAINT ck_day_report_lines_expected CHECK (expected = opening + receipts + transfers_in + returns - transfers_out - patient_use - department_use - wastage + corrections),
  CONSTRAINT ck_day_report_lines_variance CHECK (variance = counted - expected AND counted >= 0)
);
CREATE UNIQUE INDEX uk_day_report_lines ON day_report_lines (tenant_id, report_id, product_id, COALESCE(batch_no, ''));

CREATE TABLE stock_variances (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  variance_no VARCHAR(30) NOT NULL, report_line_id BIGINT NOT NULL, report_id BIGINT NOT NULL, warehouse_id BIGINT NOT NULL, department_id BIGINT NULL, product_id BIGINT NOT NULL, batch_no VARCHAR(60) NULL, quantity DECIMAL(19,4) NOT NULL, value DECIMAL(19,2) NOT NULL,
  status VARCHAR(30) NOT NULL DEFAULT 'OPEN', determination VARCHAR(20) NULL, determination_note VARCHAR(2000) NULL, corrective_action VARCHAR(1000) NULL, determined_by_name VARCHAR(160) NULL, determined_at TIMESTAMP(6) NULL, adjustment_id BIGINT NULL,
  created_at TIMESTAMP(6) NOT NULL, updated_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT uk_stock_variances_no UNIQUE (tenant_id, variance_no), CONSTRAINT uk_stock_variances_line UNIQUE (tenant_id, report_line_id),
  CONSTRAINT ck_stock_variances CHECK (quantity <> 0 AND status IN ('OPEN','EXPLANATION_REQUESTED','UNDER_INVESTIGATION','ESCALATED','RESOLVED')
    AND (determination IS NULL OR determination IN ('RECORDING_ERROR','COUNT_ERROR','UNRECORDED_USE','DAMAGE','LOSS','THEFT','UNEXPLAINED')) AND (status = 'RESOLVED') = (determination IS NOT NULL))
);
CREATE INDEX ix_stock_variances ON stock_variances (tenant_id, status, id);
CREATE INDEX ix_stock_variances_item ON stock_variances (tenant_id, warehouse_id, product_id, id);
CREATE TABLE variance_explanations (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  variance_id BIGINT NOT NULL, employee_id BIGINT NOT NULL, custody_from TIMESTAMP(6) NULL, custody_to TIMESTAMP(6) NULL, transaction_ref VARCHAR(80) NULL, question VARCHAR(1000) NOT NULL, due_at TIMESTAMP(6) NOT NULL, requested_by BIGINT NULL, requested_by_name VARCHAR(160) NOT NULL, status VARCHAR(20) NOT NULL DEFAULT 'REQUESTED',
  explanation VARCHAR(4000) NULL, happened VARCHAR(2000) NULL, happened_when VARCHAR(255) NULL, people VARCHAR(500) NULL, response_ref VARCHAR(80) NULL, facts VARCHAR(2000) NULL, corrective_action VARCHAR(1000) NULL, preventive_action VARCHAR(1000) NULL, witnesses VARCHAR(500) NULL, exculpatory VARCHAR(4000) NULL, submitted_at TIMESTAMP(6) NULL,
  reviewed_by_name VARCHAR(160) NULL, reviewed_at TIMESTAMP(6) NULL, review_note VARCHAR(1000) NULL, created_at TIMESTAMP(6) NOT NULL, updated_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT ck_variance_explanations CHECK (status IN ('REQUESTED','SUBMITTED','AWAITING_REVIEW','UNDER_INVESTIGATION','ACCEPTED','PARTIALLY_ACCEPTED','REJECTED','ESCALATED','CLOSED') AND (status = 'REQUESTED') = (submitted_at IS NULL))
);
CREATE INDEX ix_variance_explanations ON variance_explanations (tenant_id, variance_id);
CREATE INDEX ix_variance_explanations_employee ON variance_explanations (tenant_id, employee_id, status);
-- Leaving without the report. EMERGENCY is taken by the person themselves and approved afterwards; SUPERVISOR is given first.
CREATE TABLE clock_out_exceptions (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  employee_id BIGINT NOT NULL, attendance_id BIGINT NOT NULL, kind VARCHAR(12) NOT NULL, reason VARCHAR(500) NOT NULL, stores VARCHAR(500) NOT NULL, reconcile_by DATE NOT NULL, status VARCHAR(12) NOT NULL DEFAULT 'OPEN', approver_id BIGINT NULL, approver_name VARCHAR(160) NULL, approved_at TIMESTAMP(6) NULL, approval_note VARCHAR(500) NULL, created_by BIGINT NULL, created_at TIMESTAMP(6) NOT NULL, updated_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT ck_clock_out_exceptions CHECK (kind IN ('SUPERVISOR','EMERGENCY') AND status IN ('OPEN','RECONCILED') AND length(trim(reason)) >= 5 AND (kind = 'EMERGENCY' OR approver_id IS NOT NULL))
);
CREATE UNIQUE INDEX uk_clock_out_exceptions ON clock_out_exceptions (tenant_id, attendance_id);

-- ================================================================ appointments and public booking
CREATE TABLE specialties (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  name VARCHAR(120) NOT NULL, description VARCHAR(500) NULL, department_id BIGINT NULL, status VARCHAR(12) NOT NULL DEFAULT 'ACTIVE', created_by BIGINT NULL, created_at TIMESTAMP(6) NOT NULL, updated_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT uk_specialties UNIQUE (tenant_id, name), CONSTRAINT ck_specialties CHECK (status IN ('ACTIVE','INACTIVE'))
);
CREATE TABLE appointment_types (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  name VARCHAR(120) NOT NULL, encounter_kind VARCHAR(20) NOT NULL DEFAULT 'OUTPATIENT', public_booking BOOLEAN NOT NULL DEFAULT TRUE, status VARCHAR(12) NOT NULL DEFAULT 'ACTIVE', created_by BIGINT NULL, created_at TIMESTAMP(6) NOT NULL, updated_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT uk_appointment_types UNIQUE (tenant_id, name), CONSTRAINT ck_appointment_types CHECK (status IN ('ACTIVE','INACTIVE') AND encounter_kind IN ('OUTPATIENT','SPECIALIST','FOLLOW_UP','TELECONSULTATION'))
);
CREATE TABLE doctor_profiles (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  employee_id BIGINT NOT NULL, specialty_id BIGINT NOT NULL, display_name VARCHAR(160) NOT NULL, designation VARCHAR(120) NULL, bio VARCHAR(1000) NULL, public_booking BOOLEAN NOT NULL DEFAULT TRUE, slot_minutes INT NOT NULL DEFAULT 20, max_per_day INT NOT NULL DEFAULT 12, follow_roster BOOLEAN NOT NULL DEFAULT FALSE, type_ids VARCHAR(200) NULL,
  created_by BIGINT NULL, created_at TIMESTAMP(6) NOT NULL, updated_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT uk_doctor_profiles UNIQUE (tenant_id, employee_id), CONSTRAINT ck_doctor_profiles CHECK (slot_minutes BETWEEN 5 AND 240 AND max_per_day BETWEEN 1 AND 200)
);
CREATE TABLE doctor_sessions (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  doctor_id BIGINT NOT NULL, weekday INT NOT NULL, start_time TIME NOT NULL, end_time TIME NOT NULL, break_start TIME NULL, break_end TIME NULL, max_patients INT NULL,
  CONSTRAINT ck_doctor_sessions CHECK (weekday BETWEEN 1 AND 7 AND end_time > start_time AND (break_start IS NULL) = (break_end IS NULL) AND (break_start IS NULL OR (break_end > break_start AND break_start >= start_time AND break_end <= end_time)) AND (max_patients IS NULL OR max_patients > 0))
);
CREATE INDEX ix_doctor_sessions ON doctor_sessions (tenant_id, doctor_id, weekday);
-- doctor_id empty: the whole hospital. BLOCKED closes the hours (or the day), EXTRA opens a session, LIMIT changes the day's maximum.
CREATE TABLE schedule_exceptions (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  doctor_id BIGINT NULL, kind VARCHAR(10) NOT NULL, from_date DATE NOT NULL, to_date DATE NOT NULL, start_time TIME NULL, end_time TIME NULL, max_patients INT NULL, reason VARCHAR(255) NOT NULL, created_by BIGINT NULL, created_at TIMESTAMP(6) NOT NULL, updated_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT ck_schedule_exceptions CHECK (kind IN ('BLOCKED','EXTRA','LIMIT','HOLIDAY') AND to_date >= from_date AND (start_time IS NULL) = (end_time IS NULL) AND (start_time IS NULL OR end_time > start_time)
    AND (kind <> 'EXTRA' OR (doctor_id IS NOT NULL AND start_time IS NOT NULL)) AND (kind <> 'LIMIT' OR (doctor_id IS NOT NULL AND max_patients > 0)))
);
CREATE INDEX ix_schedule_exceptions ON schedule_exceptions (tenant_id, to_date, from_date);
CREATE TABLE booking_links (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  slug VARCHAR(80) NOT NULL, name VARCHAR(120) NOT NULL, specialty_id BIGINT NULL, doctor_id BIGINT NULL, heading VARCHAR(160) NULL, message VARCHAR(500) NULL, status VARCHAR(12) NOT NULL DEFAULT 'ACTIVE', expires_on DATE NULL, created_by BIGINT NULL, created_at TIMESTAMP(6) NOT NULL, updated_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT uk_booking_links_slug UNIQUE (slug), CONSTRAINT ck_booking_links CHECK (status IN ('ACTIVE','INACTIVE') AND slug ~ '^[a-z0-9][a-z0-9-]{5,78}[a-z0-9]$')
);
CREATE TABLE appointments (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  booking_ref VARCHAR(20) NOT NULL, token VARCHAR(64) NOT NULL, patient_id BIGINT NULL, full_name VARCHAR(160) NOT NULL, phone VARCHAR(40) NOT NULL, email VARCHAR(190) NULL, date_of_birth DATE NULL, sex VARCHAR(10) NULL, claimed_mrn VARCHAR(40) NULL, returning_patient BOOLEAN NOT NULL DEFAULT FALSE, complaint VARCHAR(500) NULL,
  doctor_id BIGINT NOT NULL, specialty_id BIGINT NOT NULL, type_id BIGINT NOT NULL, link_id BIGINT NULL, branch_id BIGINT NOT NULL, appointment_date DATE NOT NULL, starts_at TIMESTAMP(6) NOT NULL, ends_at TIMESTAMP(6) NOT NULL, status VARCHAR(20) NOT NULL DEFAULT 'CONFIRMED', source VARCHAR(10) NOT NULL, urgent BOOLEAN NOT NULL DEFAULT FALSE,
  exception_reason VARCHAR(500) NULL, exception_by_name VARCHAR(160) NULL, capacity_before INT NULL, capacity_after INT NULL, moved_from_id BIGINT NULL, status_reason VARCHAR(500) NULL, encounter_id BIGINT NULL, arrived_at TIMESTAMP(6) NULL, reminded_at TIMESTAMP(6) NULL,
  created_by BIGINT NULL, created_at TIMESTAMP(6) NOT NULL, updated_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT uk_appointments_ref UNIQUE (tenant_id, booking_ref), CONSTRAINT uk_appointments_token UNIQUE (token),
  CONSTRAINT ck_appointments CHECK (ends_at > starts_at AND source IN ('PUBLIC','STAFF') AND status IN ('PENDING','CONFIRMED','NEEDS_NEW_TIME','ARRIVED','IN_PROGRESS','COMPLETED','CANCELLED','NO_SHOW','RESCHEDULED'))
);
-- The last word on double booking: one live ordinary appointment for a doctor at a time of day.
CREATE UNIQUE INDEX uk_appointments_slot ON appointments (tenant_id, doctor_id, starts_at) WHERE status IN ('PENDING','CONFIRMED','ARRIVED','IN_PROGRESS','COMPLETED') AND exception_reason IS NULL;
CREATE INDEX ix_appointments_date ON appointments (tenant_id, appointment_date, status);
CREATE INDEX ix_appointments_doctor ON appointments (tenant_id, doctor_id, appointment_date);
CREATE INDEX ix_appointments_patient ON appointments (tenant_id, patient_id);
CREATE TABLE appointment_waitlist (
  id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, tenant_id BIGINT NOT NULL,
  doctor_id BIGINT NOT NULL, type_id BIGINT NOT NULL, wanted_date DATE NOT NULL, full_name VARCHAR(160) NOT NULL, phone VARCHAR(40) NOT NULL, email VARCHAR(190) NULL, status VARCHAR(12) NOT NULL DEFAULT 'WAITING', created_at TIMESTAMP(6) NOT NULL, updated_at TIMESTAMP(6) NOT NULL,
  CONSTRAINT ck_appointment_waitlist CHECK (status IN ('WAITING','CONTACTED','BOOKED','CLOSED'))
);
CREATE INDEX ix_appointment_waitlist ON appointment_waitlist (tenant_id, doctor_id, wanted_date);

-- ================================================================ files on the new records
ALTER TABLE hospital_documents DROP CONSTRAINT ck_hospital_documents_type;
ALTER TABLE hospital_documents ADD CONSTRAINT ck_hospital_documents_type CHECK (entity_type IN ('EMPLOYEE','SUPPLIER','REQUISITION','LEAVE','EXPENSE_REQUEST','PATIENT','ORDER','DAY_REPORT','EXPLANATION'));

-- ================================================================ keys
DO $$
DECLARE t text; k text; a text[];
BEGIN
  FOREACH t IN ARRAY ARRAY['patient_identifiers','patient_allergies','patient_histories','patient_consents','patient_duplicates','patient_access_log','patient_access_grants','record_events','wards','beds','ward_assignments','encounters','admissions',
      'admission_moves','procedures','note_templates','clinical_notes','clinical_note_versions','observation_types','observations','diagnoses','clinical_orders','order_reports','medicine_details','medicine_rules','medication_lines','typed_choices','medication_alerts','medication_doses',
      'medication_administrations','medication_uses','medication_losses','stock_usages','stock_usage_lines','usage_profiles','lab_tests','lab_specimens','lab_items','lab_results','lab_controls','care_plans','escalations','handovers','accountability_rules','day_reports',
      'day_report_lines','stock_variances','variance_explanations','clock_out_exceptions','specialties','appointment_types','doctor_profiles','doctor_sessions','schedule_exceptions','booking_links','appointments','appointment_waitlist'] LOOP
    EXECUTE format('ALTER TABLE %I ADD CONSTRAINT %I UNIQUE (tenant_id, id)', t, 'uk_' || t || '_tenant');
    EXECUTE format('ALTER TABLE %I ADD CONSTRAINT %I FOREIGN KEY (tenant_id) REFERENCES tenants (id) DEFERRABLE INITIALLY IMMEDIATE', t, 'fk_' || t || '_tenant');
  END LOOP;
  EXECUTE 'ALTER TABLE clinical_codes ADD CONSTRAINT fk_clinical_codes_tenant FOREIGN KEY (tenant_id) REFERENCES tenants (id) DEFERRABLE INITIALLY IMMEDIATE';

  -- child table, column, parent table: always together with the tenant, so nothing can point into another hospital.
  FOREACH k IN ARRAY ARRAY[
      'patients photo_file_id stored_files','patients merged_into_id patients','warehouses department_id departments','dispensings order_id clinical_orders','dispensings admission_id admissions','dispensing_lines medication_line_id medication_lines',
      'patient_identifiers patient_id patients','patient_allergies patient_id patients','patient_histories patient_id patients','patient_consents patient_id patients','patient_consents recorded_by users','patient_duplicates patient_id patients','patient_duplicates other_id patients',
      'patient_access_log patient_id patients','patient_access_grants patient_id patients','patient_access_grants user_id users','wards department_id departments','wards warehouse_id warehouses','beds ward_id wards','ward_assignments ward_id wards','ward_assignments employee_id employees',
      'encounters patient_id patients','encounters department_id departments','encounters clinician_id employees','encounters branch_id branches','encounters admission_id admissions','encounters appointment_id appointments',
      'admissions patient_id patients','admissions encounter_id encounters','admissions ward_id wards','admissions bed_id beds','admissions clinician_id employees','admissions branch_id branches','admissions discharge_note_id clinical_notes',
      'admission_moves admission_id admissions','admission_moves from_ward_id wards','admission_moves to_ward_id wards','admission_moves to_bed_id beds',
      'procedures patient_id patients','procedures encounter_id encounters','procedures admission_id admissions','procedures order_id clinical_orders','procedures theatre_id wards','procedures surgeon_id employees',
      'clinical_notes patient_id patients','clinical_notes encounter_id encounters','clinical_notes admission_id admissions','clinical_notes procedure_id procedures','clinical_notes template_id note_templates','clinical_notes author_id users','clinical_note_versions note_id clinical_notes','clinical_note_versions author_id users',
      'observations patient_id patients','observations encounter_id encounters','observations admission_id admissions','observations corrects_id observations','observations recorded_by users','diagnoses patient_id patients','diagnoses encounter_id encounters','diagnoses admission_id admissions','diagnoses clinician_id employees',
      'clinical_orders patient_id patients','clinical_orders encounter_id encounters','clinical_orders admission_id admissions','clinical_orders department_id departments','clinical_orders warehouse_id warehouses','clinical_orders branch_id branches','clinical_orders clinician_id employees','clinical_orders clinician_user_id users','order_reports order_id clinical_orders','order_reports author_id users',
      'medicine_details product_id products','medication_lines order_id clinical_orders','medication_lines patient_id patients','medication_lines product_id products','medication_lines matched_product_id products','typed_choices product_id products','medication_lines replaces_id medication_lines','medication_alerts line_id medication_lines','medication_alerts override_by users',
      'medication_doses line_id medication_lines','medication_doses patient_id patients','medication_administrations line_id medication_lines','medication_administrations dose_id medication_doses','medication_administrations patient_id patients','medication_administrations admission_id admissions','medication_administrations ward_id wards','medication_administrations nurse_id employees','medication_administrations nurse_user_id users',
      'medication_uses dispensing_line_id dispensing_lines','medication_uses administration_id medication_administrations','medication_uses loss_id medication_losses','medication_losses dispensing_line_id dispensing_lines','medication_losses medication_line_id medication_lines','medication_losses patient_id patients','medication_losses department_id departments','medication_losses product_id products','medication_losses return_dispensing_id dispensings','medication_losses reported_by users','medication_losses decided_by users',
      'stock_usages warehouse_id warehouses','stock_usages branch_id branches','stock_usages department_id departments','stock_usages ward_id wards','stock_usages patient_id patients','stock_usages encounter_id encounters','stock_usages admission_id admissions','stock_usages procedure_id procedures','stock_usages lab_item_id lab_items','stock_usages used_by users','stock_usage_lines usage_id stock_usages','stock_usage_lines product_id products',
      'usage_profiles lab_test_id lab_tests','usage_profiles product_id products','lab_tests department_id departments','lab_specimens order_id clinical_orders','lab_specimens patient_id patients','lab_specimens collected_by users','lab_items order_id clinical_orders','lab_items patient_id patients','lab_items test_id lab_tests','lab_items specimen_id lab_specimens','lab_results item_id lab_items','lab_results entered_by users','lab_results verified_by users','lab_controls test_id lab_tests','lab_controls run_by users',
      'care_plans patient_id patients','care_plans encounter_id encounters','care_plans admission_id admissions','escalations patient_id patients','escalations admission_id admissions','escalations raised_by users','handovers ward_id wards','handovers shift_id shifts','handovers from_employee_id employees','handovers to_employee_id employees',
      'accountability_rules warehouse_id warehouses','accountability_rules department_id departments','accountability_rules role_id roles','accountability_rules shift_id shifts','accountability_rules employee_id employees','day_reports warehouse_id warehouses','day_reports department_id departments','day_reports shift_id shifts','day_reports submitted_by users','day_report_lines report_id day_reports','day_report_lines product_id products',
      'stock_variances report_line_id day_report_lines','stock_variances report_id day_reports','stock_variances warehouse_id warehouses','stock_variances department_id departments','stock_variances product_id products','stock_variances adjustment_id stock_adjustments','variance_explanations variance_id stock_variances','variance_explanations employee_id employees','variance_explanations requested_by users',
      'clock_out_exceptions employee_id employees','clock_out_exceptions attendance_id attendance_records','clock_out_exceptions approver_id users','specialties department_id departments','doctor_profiles employee_id employees','doctor_profiles specialty_id specialties','doctor_sessions doctor_id doctor_profiles','schedule_exceptions doctor_id doctor_profiles',
      'booking_links specialty_id specialties','booking_links doctor_id doctor_profiles','appointments patient_id patients','appointments doctor_id doctor_profiles','appointments specialty_id specialties','appointments type_id appointment_types','appointments link_id booking_links','appointments branch_id branches','appointments moved_from_id appointments','appointments encounter_id encounters',
      'appointment_waitlist doctor_id doctor_profiles','appointment_waitlist type_id appointment_types'] LOOP
    a := string_to_array(k, ' ');
    EXECUTE format('ALTER TABLE %I ADD CONSTRAINT %I FOREIGN KEY (tenant_id, %I) REFERENCES %I (tenant_id, id) DEFERRABLE INITIALLY IMMEDIATE', a[1], 'fk_' || left(a[1] || '_' || a[2], 58), a[2], a[3]);
  END LOOP;
END
$$;

-- ================================================================ records that can never be changed or removed
DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['patient_consents','patient_access_log','record_events','admission_moves','clinical_note_versions','observations','order_reports','medication_alerts','medication_administrations','medication_uses','stock_usages','stock_usage_lines','lab_controls'] LOOP
    EXECUTE format('CREATE TRIGGER %I BEFORE UPDATE ON %I FOR EACH ROW EXECUTE FUNCTION trg_reject_change(%L)', 'trg_' || t || '_no_update', t, 'This record is permanent and cannot be changed');
  END LOOP;
  FOREACH t IN ARRAY ARRAY['patient_consents','patient_access_log','patient_access_grants','record_events','encounters','admissions','admission_moves','procedures','clinical_notes','clinical_note_versions','observations','diagnoses','clinical_orders','order_reports','medication_lines','medication_alerts',
      'medication_doses','medication_administrations','medication_uses','medication_losses','stock_usages','stock_usage_lines','lab_specimens','lab_items','lab_results','lab_controls','handovers','day_reports','day_report_lines','stock_variances','variance_explanations','clock_out_exceptions','appointments'] LOOP
    EXECUTE format('CREATE TRIGGER %I BEFORE DELETE ON %I FOR EACH ROW EXECUTE FUNCTION trg_reject_change(%L)', 'trg_' || t || '_no_delete', t, 'This record is permanent and cannot be deleted');
  END LOOP;
END
$$;

-- A signed note keeps its words. An amendment is written as a new version first, and the note then carries that version.
CREATE FUNCTION trg_clinical_note_signed() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF OLD.status <> 'DRAFT' AND (NEW.status = 'DRAFT' OR NEW.patient_id <> OLD.patient_id OR NEW.author_name <> OLD.author_name OR NEW.signed_at IS DISTINCT FROM OLD.signed_at
      OR (NEW.content <> OLD.content AND NEW.version_no <> OLD.version_no + 1)) THEN
    RAISE EXCEPTION USING ERRCODE = '45000', MESSAGE = 'A signed note cannot be changed; amend it instead';
  END IF;
  IF NEW.version_no > OLD.version_no AND NOT EXISTS (SELECT 1 FROM clinical_note_versions v WHERE v.tenant_id = NEW.tenant_id AND v.note_id = NEW.id AND v.version_no = NEW.version_no AND v.content = NEW.content) THEN
    RAISE EXCEPTION USING ERRCODE = '45000', MESSAGE = 'The version of the note must be kept first';
  END IF;
  RETURN NEW;
END
$$;
CREATE TRIGGER trg_clinical_notes_signed BEFORE UPDATE ON clinical_notes FOR EACH ROW EXECUTE FUNCTION trg_clinical_note_signed();

-- What the doctor signed for stays as written; only its progress changes. A change of mind is a new line.
CREATE FUNCTION trg_medication_line_fixed() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF (NEW.order_id, NEW.patient_id, NEW.product_id, NEW.medicine_name, NEW.dose, NEW.dose_unit, NEW.units_per_dose, NEW.route, NEW.frequency, NEW.duration_days, NEW.quantity, NEW.refills, NEW.start_date, NEW.stop_date, NEW.rate, NEW.times, NEW.instructions)
      IS DISTINCT FROM (OLD.order_id, OLD.patient_id, OLD.product_id, OLD.medicine_name, OLD.dose, OLD.dose_unit, OLD.units_per_dose, OLD.route, OLD.frequency, OLD.duration_days, OLD.quantity, OLD.refills, OLD.start_date, OLD.stop_date, OLD.rate, OLD.times, OLD.instructions)
     OR (OLD.matched_product_id IS NOT NULL AND NEW.matched_product_id IS DISTINCT FROM OLD.matched_product_id AND EXISTS (SELECT 1 FROM dispensing_lines d WHERE d.tenant_id = OLD.tenant_id AND d.medication_line_id = OLD.id)) THEN
    RAISE EXCEPTION USING ERRCODE = '45000', MESSAGE = 'A signed prescription cannot be changed; stop it and write a new one';
  END IF;
  RETURN NEW;
END
$$;
CREATE TRIGGER trg_medication_lines_fixed BEFORE UPDATE ON medication_lines FOR EACH ROW EXECUTE FUNCTION trg_medication_line_fixed();

-- A result can be corrected until it is verified. After that, a correction is a new version.
CREATE FUNCTION trg_lab_result_verified() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF OLD.verified_at IS NOT NULL THEN RAISE EXCEPTION USING ERRCODE = '45000', MESSAGE = 'A verified result cannot be changed; amend it instead'; END IF;
  RETURN NEW;
END
$$;
CREATE TRIGGER trg_lab_results_verified BEFORE UPDATE ON lab_results FOR EACH ROW EXECUTE FUNCTION trg_lab_result_verified();

-- A submitted end-of-day report is what was counted. Its lines are written once and never touched.
CREATE TRIGGER trg_day_report_lines_no_update BEFORE UPDATE ON day_report_lines FOR EACH ROW EXECUTE FUNCTION trg_reject_change('A submitted report cannot be changed');

-- given + wasted + returned can never be more than was dispensed. The dispensing line is locked, so two people cannot both
-- take the last tablet.
CREATE FUNCTION trg_medication_use_limit() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE given numeric; used numeric; back numeric;
BEGIN
  SELECT quantity INTO given FROM dispensing_lines WHERE tenant_id = NEW.tenant_id AND id = NEW.dispensing_line_id AND original_line_id IS NULL FOR UPDATE;
  SELECT COALESCE(SUM(quantity), 0) INTO used FROM medication_uses WHERE tenant_id = NEW.tenant_id AND dispensing_line_id = NEW.dispensing_line_id;
  -- Taken back at the counter, without an inspection record of its own.
  SELECT COALESCE(SUM(r.quantity), 0) INTO back FROM dispensing_lines r WHERE r.tenant_id = NEW.tenant_id AND r.original_line_id = NEW.dispensing_line_id
     AND NOT EXISTS (SELECT 1 FROM medication_losses l WHERE l.tenant_id = r.tenant_id AND l.return_dispensing_id = r.dispensing_id);
  IF given IS NULL OR used + back + NEW.quantity > given THEN
    RAISE EXCEPTION USING ERRCODE = '45000', MESSAGE = 'More medicine would be used than was dispensed';
  END IF;
  RETURN NEW;
END
$$;
CREATE TRIGGER trg_medication_uses BEFORE INSERT ON medication_uses FOR EACH ROW EXECUTE FUNCTION trg_medication_use_limit();

-- ================================================================ row-level security, as in V19
DO $$
DECLARE t text;
BEGIN
  FOR t IN SELECT c.table_name FROM information_schema.columns c JOIN information_schema.tables b ON b.table_schema = c.table_schema AND b.table_name = c.table_name AND b.table_type = 'BASE TABLE'
            WHERE c.table_schema = current_schema() AND c.column_name = 'tenant_id'
              AND NOT EXISTS (SELECT 1 FROM pg_policies p WHERE p.schemaname = current_schema() AND p.tablename = c.table_name AND p.policyname = 'tenant_isolation') LOOP
    EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
    EXECUTE format($p$CREATE POLICY tenant_isolation ON %I USING (tenant_id = NULLIF(current_setting('inventrypro.tenant_id', true), '')::bigint)
      WITH CHECK (tenant_id = NULLIF(current_setting('inventrypro.tenant_id', true), '')::bigint)$p$, t);
  END LOOP;
END
$$;

-- ================================================================ plans
INSERT INTO plan_entitlements (plan_id, entitlement_key, enabled, limit_value)
SELECT p.id, e.k, e.starter OR p.code <> 'HOSPITAL_STARTER', NULL FROM subscription_plans p CROSS JOIN (VALUES ('HOSPITAL_CLINICAL', FALSE), ('HOSPITAL_ACCOUNTABILITY', TRUE)) AS e (k, starter)
 WHERE p.product = 'HOSPITAL' AND NOT EXISTS (SELECT 1 FROM plan_entitlements x WHERE x.plan_id = p.id AND x.entitlement_key = e.k);

-- ================================================================ roles of hospitals that already exist
-- The same as RoleTemplate gives a new hospital.
INSERT INTO roles (tenant_id, code, name, description, is_system, created_at, updated_at)
SELECT t.id, r.code, r.name, r.description, TRUE, (now() AT TIME ZONE 'UTC'), (now() AT TIME ZONE 'UTC') FROM tenants t CROSS JOIN (VALUES
  ('DOCTOR', 'Doctor', 'Consults, prescribes, orders tests and discharges patients.'),
  ('NURSE', 'Nurse', 'Cares for patients on the ward: observations, medicines, notes and handover.'),
  ('LAB_SCIENTIST', 'Laboratory Scientist', 'Receives specimens and enters results.'),
  ('LAB_SUPERVISOR', 'Laboratory Supervisor', 'Verifies and releases results and runs the laboratory.'),
  ('IMAGING_OFFICER', 'Imaging and Services Officer', 'Carries out and reports on imaging and other ordered services.'),
  ('FRONT_DESK', 'Front Desk and Records', 'Registers patients, books appointments and runs the queue.')) AS r (code, name, description)
 WHERE t.product = 'HOSPITAL' AND NOT EXISTS (SELECT 1 FROM roles x WHERE x.tenant_id = t.id AND x.code = r.code);

-- An owner's role holds everything; the rest get what RoleTemplate lists. Roles a hospital made for itself are left alone.
INSERT INTO role_permissions (tenant_id, role_id, permission_code)
SELECT r.tenant_id, r.id, p.code FROM roles r JOIN tenants t ON t.id = r.tenant_id AND t.product = 'HOSPITAL' JOIN permissions p ON p.sort_order BETWEEN 252 AND 343 AND p.product = 'HOSPITAL'
   AND (p.code LIKE 'clinical.%' OR p.code LIKE 'lab.%' OR p.code LIKE 'appointments.%' OR p.code LIKE 'accountability.%' OR p.code = 'hospital.stock.use')
 WHERE r.is_system AND r.code = 'BUSINESS_OWNER' ON CONFLICT DO NOTHING;
INSERT INTO role_permissions (tenant_id, role_id, permission_code)
SELECT r.tenant_id, r.id, x.permission FROM roles r JOIN tenants t ON t.id = r.tenant_id AND t.product = 'HOSPITAL' JOIN (VALUES
  ('DOCTOR', 'hospital.attendance.self'),
  ('DOCTOR', 'hospital.leave.self'),
  ('DOCTOR', 'requisitions.create'),
  ('DOCTOR', 'hospital.expenses.request'),
  ('DOCTOR', 'dashboard.view'),
  ('DOCTOR', 'hospital.patients.view'),
  ('DOCTOR', 'hospital.patients.manage'),
  ('DOCTOR', 'clinical.queue'),
  ('DOCTOR', 'clinical.chart'),
  ('DOCTOR', 'clinical.consult'),
  ('DOCTOR', 'clinical.prescribe'),
  ('DOCTOR', 'clinical.theatre'),
  ('DOCTOR', 'clinical.reports'),
  ('DOCTOR', 'appointments.view'),
  ('DOCTOR', 'appointments.manage'),
  ('DOCTOR', 'appointments.exceptions'),
  ('DOCTOR', 'products.view'),
  ('DOCTOR', 'hospital.stock.use'),
  ('NURSE', 'hospital.attendance.self'),
  ('NURSE', 'hospital.leave.self'),
  ('NURSE', 'requisitions.create'),
  ('NURSE', 'hospital.expenses.request'),
  ('NURSE', 'dashboard.view'),
  ('NURSE', 'hospital.patients.view'),
  ('NURSE', 'clinical.queue'),
  ('NURSE', 'clinical.chart'),
  ('NURSE', 'clinical.nursing'),
  ('NURSE', 'clinical.theatre'),
  ('NURSE', 'appointments.view'),
  ('NURSE', 'products.view'),
  ('NURSE', 'inventory.view'),
  ('NURSE', 'hospital.stock.use'),
  ('NURSE', 'accountability.report'),
  ('LAB_SCIENTIST', 'hospital.attendance.self'),
  ('LAB_SCIENTIST', 'hospital.leave.self'),
  ('LAB_SCIENTIST', 'requisitions.create'),
  ('LAB_SCIENTIST', 'hospital.expenses.request'),
  ('LAB_SCIENTIST', 'dashboard.view'),
  ('LAB_SCIENTIST', 'lab.work'),
  ('LAB_SCIENTIST', 'products.view'),
  ('LAB_SCIENTIST', 'inventory.view'),
  ('LAB_SCIENTIST', 'hospital.stock.use'),
  ('LAB_SCIENTIST', 'accountability.report'),
  ('LAB_SUPERVISOR', 'hospital.attendance.self'),
  ('LAB_SUPERVISOR', 'hospital.leave.self'),
  ('LAB_SUPERVISOR', 'requisitions.create'),
  ('LAB_SUPERVISOR', 'hospital.expenses.request'),
  ('LAB_SUPERVISOR', 'dashboard.view'),
  ('LAB_SUPERVISOR', 'lab.work'),
  ('LAB_SUPERVISOR', 'lab.verify'),
  ('LAB_SUPERVISOR', 'products.view'),
  ('LAB_SUPERVISOR', 'inventory.view'),
  ('LAB_SUPERVISOR', 'hospital.stock.use'),
  ('LAB_SUPERVISOR', 'accountability.report'),
  ('LAB_SUPERVISOR', 'accountability.review'),
  ('IMAGING_OFFICER', 'hospital.attendance.self'),
  ('IMAGING_OFFICER', 'hospital.leave.self'),
  ('IMAGING_OFFICER', 'requisitions.create'),
  ('IMAGING_OFFICER', 'hospital.expenses.request'),
  ('IMAGING_OFFICER', 'dashboard.view'),
  ('IMAGING_OFFICER', 'clinical.reports'),
  ('IMAGING_OFFICER', 'products.view'),
  ('IMAGING_OFFICER', 'hospital.stock.use'),
  ('FRONT_DESK', 'hospital.attendance.self'),
  ('FRONT_DESK', 'hospital.leave.self'),
  ('FRONT_DESK', 'requisitions.create'),
  ('FRONT_DESK', 'hospital.expenses.request'),
  ('FRONT_DESK', 'dashboard.view'),
  ('FRONT_DESK', 'hospital.patients.view'),
  ('FRONT_DESK', 'hospital.patients.manage'),
  ('FRONT_DESK', 'clinical.queue'),
  ('FRONT_DESK', 'appointments.view'),
  ('FRONT_DESK', 'appointments.manage'),
  ('HOSPITAL_ADMINISTRATOR', 'clinical.queue'),
  ('HOSPITAL_ADMINISTRATOR', 'clinical.settings'),
  ('HOSPITAL_ADMINISTRATOR', 'clinical.access_review'),
  ('HOSPITAL_ADMINISTRATOR', 'clinical.analytics'),
  ('HOSPITAL_ADMINISTRATOR', 'appointments.view'),
  ('HOSPITAL_ADMINISTRATOR', 'appointments.manage'),
  ('HOSPITAL_ADMINISTRATOR', 'appointments.exceptions'),
  ('HOSPITAL_ADMINISTRATOR', 'appointments.settings'),
  ('HOSPITAL_ADMINISTRATOR', 'accountability.report'),
  ('HOSPITAL_ADMINISTRATOR', 'accountability.review'),
  ('HOSPITAL_ADMINISTRATOR', 'accountability.override'),
  ('HOSPITAL_ADMINISTRATOR', 'accountability.settings'),
  ('HOSPITAL_ADMINISTRATOR', 'hospital.stock.use'),
  ('DEPARTMENT_HEAD', 'accountability.report'),
  ('DEPARTMENT_HEAD', 'accountability.review'),
  ('DEPARTMENT_HEAD', 'accountability.override'),
  ('DEPARTMENT_HEAD', 'hospital.stock.use'),
  ('PHARMACIST', 'clinical.returns'),
  ('PHARMACIST', 'accountability.report'),
  ('PHARMACIST', 'hospital.stock.use'),
  ('HOSPITAL_STOREKEEPER', 'accountability.report'),
  ('HOSPITAL_STOREKEEPER', 'hospital.stock.use'),
  ('HOSPITAL_AUDITOR', 'clinical.analytics')) AS x (role, permission) ON x.role = r.code
 WHERE r.is_system ON CONFLICT DO NOTHING;

-- ================================================================ diagnosis codes
-- A starting list of common ICD-10 (World Health Organization) categories. Hospitals add the codes they need; ICD-11 codes go
-- in the same table with system 'ICD11'.
INSERT INTO clinical_codes (code, title) VALUES
 ('A01.0','Typhoid fever'),('A06.9','Amoebiasis, unspecified'),('A09.9','Gastroenteritis and colitis of unspecified origin'),('A15.0','Tuberculosis of lung, confirmed by sputum microscopy'),('A16.2','Tuberculosis of lung, without bacteriological or histological confirmation'),('A33','Tetanus neonatorum'),('A35','Other tetanus'),('A39.0','Meningococcal meningitis'),('A41.9','Sepsis, unspecified'),('A53.9','Syphilis, unspecified'),('A54.9','Gonococcal infection, unspecified'),('A82.9','Rabies, unspecified'),('A96.2','Lassa fever'),
 ('B01.9','Varicella without complication'),('B02.9','Zoster without complication'),('B05.9','Measles without complication'),('B16.9','Acute hepatitis B without delta-agent and without hepatic coma'),('B18.1','Chronic viral hepatitis B without delta-agent'),('B18.2','Chronic viral hepatitis C'),('B20','Human immunodeficiency virus disease resulting in infectious and parasitic diseases'),('B24','Unspecified human immunodeficiency virus disease'),('B35.4','Tinea corporis'),('B37.3','Candidiasis of vulva and vagina'),('B50.0','Plasmodium falciparum malaria with cerebral complications'),('B50.9','Plasmodium falciparum malaria, unspecified'),('B54','Unspecified malaria'),('B65.9','Schistosomiasis, unspecified'),('B77.9','Ascariasis, unspecified'),('B86','Scabies'),
 ('C18.9','Malignant neoplasm of colon, unspecified'),('C50.9','Malignant neoplasm of breast, unspecified'),('C53.9','Malignant neoplasm of cervix uteri, unspecified'),('C61','Malignant neoplasm of prostate'),('D25.9','Leiomyoma of uterus, unspecified'),('D50.9','Iron deficiency anaemia, unspecified'),('D57.0','Sickle-cell anaemia with crisis'),('D57.1','Sickle-cell anaemia without crisis'),('D64.9','Anaemia, unspecified'),
 ('E03.9','Hypothyroidism, unspecified'),('E05.9','Thyrotoxicosis, unspecified'),('E10.9','Type 1 diabetes mellitus without complications'),('E11.9','Type 2 diabetes mellitus without complications'),('E11.6','Type 2 diabetes mellitus with other specified complications'),('E11.1','Type 2 diabetes mellitus with ketoacidosis'),('E16.2','Hypoglycaemia, unspecified'),('E43','Unspecified severe protein-energy malnutrition'),('E46','Unspecified protein-energy malnutrition'),('E66.9','Obesity, unspecified'),('E78.5','Hyperlipidaemia, unspecified'),('E86','Volume depletion'),('E87.6','Hypokalaemia'),
 ('F20.9','Schizophrenia, unspecified'),('F32.9','Depressive episode, unspecified'),('F41.9','Anxiety disorder, unspecified'),('G03.9','Meningitis, unspecified'),('G40.9','Epilepsy, unspecified'),('G43.9','Migraine, unspecified'),('G44.2','Tension-type headache'),('G45.9','Transient cerebral ischaemic attack, unspecified'),('H10.9','Conjunctivitis, unspecified'),('H25.9','Senile cataract, unspecified'),('H40.9','Glaucoma, unspecified'),('H66.9','Otitis media, unspecified'),
 ('I10','Essential (primary) hypertension'),('I11.9','Hypertensive heart disease without heart failure'),('I20.9','Angina pectoris, unspecified'),('I21.9','Acute myocardial infarction, unspecified'),('I48','Atrial fibrillation and flutter'),('I50.0','Congestive heart failure'),('I50.9','Heart failure, unspecified'),('I61.9','Intracerebral haemorrhage, unspecified'),('I63.9','Cerebral infarction, unspecified'),('I64','Stroke, not specified as haemorrhage or infarction'),('I80.2','Phlebitis and thrombophlebitis of other deep vessels of lower extremities'),('I84.9','Unspecified haemorrhoids without complication'),
 ('J00','Acute nasopharyngitis [common cold]'),('J02.9','Acute pharyngitis, unspecified'),('J03.9','Acute tonsillitis, unspecified'),('J06.9','Acute upper respiratory infection, unspecified'),('J11.1','Influenza with other respiratory manifestations, virus not identified'),('J18.0','Bronchopneumonia, unspecified'),('J18.9','Pneumonia, unspecified'),('J20.9','Acute bronchitis, unspecified'),('J21.9','Acute bronchiolitis, unspecified'),('J30.4','Allergic rhinitis, unspecified'),('J44.9','Chronic obstructive pulmonary disease, unspecified'),('J45.9','Asthma, unspecified'),('J46','Status asthmaticus'),
 ('K02.9','Dental caries, unspecified'),('K21.9','Gastro-oesophageal reflux disease without oesophagitis'),('K25.9','Gastric ulcer, unspecified as acute or chronic, without haemorrhage or perforation'),('K27.9','Peptic ulcer, site unspecified, unspecified as acute or chronic, without haemorrhage or perforation'),('K29.7','Gastritis, unspecified'),('K30','Dyspepsia'),('K35.8','Acute appendicitis, other and unspecified'),('K35.2','Acute appendicitis with generalized peritonitis'),('K40.9','Unilateral or unspecified inguinal hernia, without obstruction or gangrene'),('K56.6','Other and unspecified intestinal obstruction'),('K59.0','Constipation'),('K65.0','Acute peritonitis'),('K74.6','Other and unspecified cirrhosis of liver'),('K80.2','Calculus of gallbladder without cholecystitis'),('K85.9','Acute pancreatitis, unspecified'),('K92.2','Gastrointestinal haemorrhage, unspecified'),
 ('L02.9','Cutaneous abscess, furuncle and carbuncle, unspecified'),('L03.9','Cellulitis, unspecified'),('L20.9','Atopic dermatitis, unspecified'),('L30.9','Dermatitis, unspecified'),('L50.9','Urticaria, unspecified'),('L89.9','Decubitus ulcer and pressure area, unspecified'),('M06.9','Rheumatoid arthritis, unspecified'),('M10.9','Gout, unspecified'),('M17.9','Gonarthrosis, unspecified'),('M19.9','Arthrosis, unspecified'),('M54.5','Low back pain'),('M86.9','Osteomyelitis, unspecified'),
 ('N04.9','Nephrotic syndrome, unspecified'),('N17.9','Acute renal failure, unspecified'),('N18.9','Chronic kidney disease, unspecified'),('N20.0','Calculus of kidney'),('N30.9','Cystitis, unspecified'),('N39.0','Urinary tract infection, site not specified'),('N40','Hyperplasia of prostate'),('N73.9','Female pelvic inflammatory disease, unspecified'),('N76.0','Acute vaginitis'),('N92.0','Excessive and frequent menstruation with regular cycle'),('N97.9','Female infertility, unspecified'),
 ('O00.9','Ectopic pregnancy, unspecified'),('O03.9','Spontaneous abortion, complete or unspecified, without complication'),('O13','Gestational [pregnancy-induced] hypertension'),('O14.1','Severe pre-eclampsia'),('O14.9','Pre-eclampsia, unspecified'),('O15.9','Eclampsia, unspecified as to time period'),('O21.0','Mild hyperemesis gravidarum'),('O24.4','Diabetes mellitus arising in pregnancy'),('O44.1','Placenta praevia with haemorrhage'),('O72.1','Other immediate postpartum haemorrhage'),('O80.0','Spontaneous vertex delivery'),('O82.0','Delivery by elective caesarean section'),('O82.1','Delivery by emergency caesarean section'),('O85','Puerperal sepsis'),
 ('P07.3','Other preterm infants'),('P21.9','Birth asphyxia, unspecified'),('P36.9','Bacterial sepsis of newborn, unspecified'),('P59.9','Neonatal jaundice, unspecified'),('R05','Cough'),('R07.4','Chest pain, unspecified'),('R10.4','Other and unspecified abdominal pain'),('R11','Nausea and vomiting'),('R42','Dizziness and giddiness'),('R50.9','Fever, unspecified'),('R51','Headache'),('R55','Syncope and collapse'),('R56.0','Febrile convulsions'),
 ('S01.9','Open wound of head, part unspecified'),('S06.0','Concussion'),('S06.9','Intracranial injury, unspecified'),('S42.3','Fracture of shaft of humerus'),('S52.5','Fracture of lower end of radius'),('S61.9','Open wound of wrist and hand part, part unspecified'),('S72.0','Fracture of neck of femur'),('S72.3','Fracture of shaft of femur'),('S82.2','Fracture of shaft of tibia'),('S93.4','Sprain and strain of ankle'),('T14.1','Open wound of unspecified body region'),('T30.0','Burn of unspecified body region, unspecified degree'),('T63.0','Toxic effect of snake venom'),('T78.4','Allergy, unspecified'),('T88.7','Unspecified adverse effect of drug or medicament'),
 ('Z00.0','General medical examination'),('Z23.9','Need for immunization against unspecified single bacterial disease'),('Z30.0','General counselling and advice on contraception'),('Z34.9','Supervision of normal pregnancy, unspecified'),('Z48.0','Attention to surgical dressings and sutures'),('Z76.0','Issue of repeat prescription');

-- ================================================================ what every hospital starts with
-- Editable lists only: no reference ranges, prices, doctors or patients are invented. Also called for new hospitals.
CREATE FUNCTION clinical_defaults(t BIGINT) RETURNS void LANGUAGE sql AS $f$
  INSERT INTO observation_types (tenant_id, code, label, unit, min_value, max_value, sort_order, created_at, updated_at)
  SELECT t, v.c, v.l, v.u, v.lo, v.hi, v.o, (now() AT TIME ZONE 'UTC'), (now() AT TIME ZONE 'UTC') FROM (VALUES
    ('SYSTOLIC','Blood pressure (upper)','mmHg',30,300,1),('DIASTOLIC','Blood pressure (lower)','mmHg',10,200,2),('PULSE','Pulse','/min',10,300,3),('RESP','Breathing rate','/min',2,120,4),('TEMP','Temperature','°C',25,45,5),
    ('SPO2','Oxygen level','%',20,100,6),('WEIGHT','Weight','kg',0.3,400,7),('HEIGHT','Height','cm',20,250,8),('BMI','Body mass index','kg/m²',5,120,9),('PAIN','Pain score','/10',0,10,10),('GLUCOSE','Blood glucose','mmol/L',0.5,60,11),
    ('INTAKE','Fluid taken in','ml',0,20000,12),('OUTPUT','Fluid passed out','ml',0,20000,13)) AS v (c, l, u, lo, hi, o) ON CONFLICT DO NOTHING;
  INSERT INTO note_templates (tenant_id, name, kind, sections, created_at, updated_at)
  SELECT t, v.n, v.k, CAST(v.s AS jsonb), (now() AT TIME ZONE 'UTC'), (now() AT TIME ZONE 'UTC') FROM (VALUES
    ('General outpatient consultation','CONSULTATION','[{"key":"complaint","label":"Main complaint"},{"key":"history","label":"History"},{"key":"examination","label":"Findings"},{"key":"assessment","label":"Assessment"},{"key":"plan","label":"Plan"}]'),
    ('SOAP note','PROGRESS','[{"key":"subjective","label":"Subjective"},{"key":"objective","label":"Objective"},{"key":"assessment","label":"Assessment"},{"key":"plan","label":"Plan"}]'),
    ('Paediatric consultation','CONSULTATION','[{"key":"complaint","label":"Main complaint"},{"key":"history","label":"History"},{"key":"birth","label":"Birth and development"},{"key":"immunisation","label":"Immunisation"},{"key":"examination","label":"Findings"},{"key":"assessment","label":"Assessment"},{"key":"plan","label":"Plan"}]'),
    ('Antenatal consultation','CONSULTATION','[{"key":"complaint","label":"Main complaint"},{"key":"pregnancy","label":"This pregnancy"},{"key":"obstetric","label":"Past pregnancies"},{"key":"examination","label":"Findings"},{"key":"assessment","label":"Assessment"},{"key":"plan","label":"Plan"}]'),
    ('Gynaecology consultation','CONSULTATION','[{"key":"complaint","label":"Main complaint"},{"key":"history","label":"History"},{"key":"menstrual","label":"Menstrual history"},{"key":"examination","label":"Findings"},{"key":"assessment","label":"Assessment"},{"key":"plan","label":"Plan"}]'),
    ('Medical review','PROGRESS','[{"key":"progress","label":"Progress since last review"},{"key":"examination","label":"Findings"},{"key":"assessment","label":"Assessment"},{"key":"plan","label":"Plan"}]'),
    ('Surgical review','PROGRESS','[{"key":"progress","label":"Progress"},{"key":"wound","label":"Wound"},{"key":"examination","label":"Findings"},{"key":"plan","label":"Plan"}]'),
    ('Emergency assessment','CONSULTATION','[{"key":"complaint","label":"What happened"},{"key":"airway","label":"Airway, breathing, circulation"},{"key":"history","label":"History"},{"key":"examination","label":"Findings"},{"key":"assessment","label":"Assessment"},{"key":"plan","label":"Immediate plan"}]'),
    ('Nursing assessment','NURSING','[{"key":"condition","label":"Condition"},{"key":"care","label":"Care given"},{"key":"response","label":"Response"}]'),
    ('Theatre note','THEATRE','[{"key":"findings","label":"Findings"},{"key":"procedure","label":"What was done"},{"key":"postop","label":"Care after the operation"}]'),
    ('Discharge summary','DISCHARGE','[{"key":"reason","label":"Reason for admission"},{"key":"course","label":"What was done"},{"key":"condition","label":"Condition on leaving"},{"key":"medicines","label":"Medicines to take home"},{"key":"advice","label":"Advice and follow-up"}]')) AS v (n, k, s) ON CONFLICT DO NOTHING;
  INSERT INTO lab_tests (tenant_id, code, name, category, specimen, parameters, created_at, updated_at)
  SELECT t, v.c, v.n, v.g, v.s, CAST(v.p AS jsonb), (now() AT TIME ZONE 'UTC'), (now() AT TIME ZONE 'UTC') FROM (VALUES
    ('FBC','Full blood count','HAEMATOLOGY','Blood','[{"key":"pcv","label":"PCV","type":"NUMBER","unit":"%"},{"key":"hb","label":"Haemoglobin","type":"NUMBER","unit":"g/dL"},{"key":"wbc","label":"White cells","type":"NUMBER","unit":"x10^9/L"},{"key":"plt","label":"Platelets","type":"NUMBER","unit":"x10^9/L"}]'),
    ('PCV','Packed cell volume','HAEMATOLOGY','Blood','[{"key":"pcv","label":"PCV","type":"NUMBER","unit":"%"}]'),
    ('ESR','Erythrocyte sedimentation rate','HAEMATOLOGY','Blood','[{"key":"esr","label":"ESR","type":"NUMBER","unit":"mm/hr"}]'),
    ('GENO','Haemoglobin genotype','HAEMATOLOGY','Blood','[{"key":"genotype","label":"Genotype","type":"CHOICE","choices":["AA","AS","AC","SS","SC"]}]'),
    ('BGRP','Blood group','HAEMATOLOGY','Blood','[{"key":"group","label":"Blood group","type":"CHOICE","choices":["A+","A-","B+","B-","AB+","AB-","O+","O-"]}]'),
    ('MP','Malaria parasite (film)','PARASITOLOGY','Blood','[{"key":"result","label":"Result","type":"CHOICE","choices":["Not seen","+","++","+++"]}]'),
    ('MRDT','Malaria rapid test','PARASITOLOGY','Blood','[{"key":"result","label":"Result","type":"CHOICE","choices":["Negative","Positive"]}]'),
    ('STOOL','Stool microscopy','PARASITOLOGY','Stool','[{"key":"result","label":"Result","type":"TEXT"}]'),
    ('URINE','Urinalysis','URINALYSIS','Urine','[{"key":"protein","label":"Protein","type":"CHOICE","choices":["Negative","Trace","+","++","+++"]},{"key":"glucose","label":"Glucose","type":"CHOICE","choices":["Negative","Trace","+","++","+++"]},{"key":"leucocytes","label":"Leucocytes","type":"CHOICE","choices":["Negative","Trace","+","++","+++"]},{"key":"other","label":"Other findings","type":"TEXT"}]'),
    ('FBS','Fasting blood sugar','CHEMISTRY','Blood','[{"key":"glucose","label":"Glucose","type":"NUMBER","unit":"mmol/L"}]'),
    ('RBS','Random blood sugar','CHEMISTRY','Blood','[{"key":"glucose","label":"Glucose","type":"NUMBER","unit":"mmol/L"}]'),
    ('HBA1C','HbA1c','CHEMISTRY','Blood','[{"key":"hba1c","label":"HbA1c","type":"NUMBER","unit":"%"}]'),
    ('EUCR','Electrolytes, urea and creatinine','CHEMISTRY','Blood','[{"key":"na","label":"Sodium","type":"NUMBER","unit":"mmol/L"},{"key":"k","label":"Potassium","type":"NUMBER","unit":"mmol/L"},{"key":"cl","label":"Chloride","type":"NUMBER","unit":"mmol/L"},{"key":"hco3","label":"Bicarbonate","type":"NUMBER","unit":"mmol/L"},{"key":"urea","label":"Urea","type":"NUMBER","unit":"mmol/L"},{"key":"creatinine","label":"Creatinine","type":"NUMBER","unit":"µmol/L"}]'),
    ('LFT','Liver function test','CHEMISTRY','Blood','[{"key":"alt","label":"ALT","type":"NUMBER","unit":"U/L"},{"key":"ast","label":"AST","type":"NUMBER","unit":"U/L"},{"key":"alp","label":"ALP","type":"NUMBER","unit":"U/L"},{"key":"bilirubin","label":"Total bilirubin","type":"NUMBER","unit":"µmol/L"},{"key":"albumin","label":"Albumin","type":"NUMBER","unit":"g/L"}]'),
    ('LIPID','Lipid profile','CHEMISTRY','Blood','[{"key":"total","label":"Total cholesterol","type":"NUMBER","unit":"mmol/L"},{"key":"hdl","label":"HDL","type":"NUMBER","unit":"mmol/L"},{"key":"ldl","label":"LDL","type":"NUMBER","unit":"mmol/L"},{"key":"tg","label":"Triglycerides","type":"NUMBER","unit":"mmol/L"}]'),
    ('HIV','HIV screening','SEROLOGY','Blood','[{"key":"result","label":"Result","type":"CHOICE","choices":["Non-reactive","Reactive"]}]'),
    ('HBSAG','Hepatitis B surface antigen','SEROLOGY','Blood','[{"key":"result","label":"Result","type":"CHOICE","choices":["Negative","Positive"]}]'),
    ('HCV','Hepatitis C antibody','SEROLOGY','Blood','[{"key":"result","label":"Result","type":"CHOICE","choices":["Negative","Positive"]}]'),
    ('VDRL','Syphilis screening (VDRL)','SEROLOGY','Blood','[{"key":"result","label":"Result","type":"CHOICE","choices":["Non-reactive","Reactive"]}]'),
    ('PT','Pregnancy test','SEROLOGY','Urine','[{"key":"result","label":"Result","type":"CHOICE","choices":["Negative","Positive"]}]'),
    ('UMCS','Urine culture and sensitivity','MICROBIOLOGY','Urine','[{"key":"growth","label":"Growth","type":"TEXT"},{"key":"sensitivity","label":"Sensitivity","type":"TEXT"}]'),
    ('BCULT','Blood culture','MICROBIOLOGY','Blood','[{"key":"growth","label":"Growth","type":"TEXT"},{"key":"sensitivity","label":"Sensitivity","type":"TEXT"}]'),
    ('TFT','Thyroid function test','ENDOCRINOLOGY','Blood','[{"key":"tsh","label":"TSH","type":"NUMBER","unit":"mIU/L"},{"key":"ft4","label":"Free T4","type":"NUMBER","unit":"pmol/L"},{"key":"ft3","label":"Free T3","type":"NUMBER","unit":"pmol/L"}]'),
    ('HISTO','Histology','HISTOPATHOLOGY','Tissue','[{"key":"report","label":"Report","type":"TEXT"}]')) AS v (c, n, g, s, p) ON CONFLICT DO NOTHING;
  INSERT INTO appointment_types (tenant_id, name, encounter_kind, created_at, updated_at)
  SELECT t, v.n, v.k, (now() AT TIME ZONE 'UTC'), (now() AT TIME ZONE 'UTC') FROM (VALUES ('New consultation','OUTPATIENT'),('Follow-up','FOLLOW_UP'),('Review','FOLLOW_UP')) AS v (n, k) ON CONFLICT DO NOTHING;
  INSERT INTO specialties (tenant_id, name, created_at, updated_at)
  SELECT t, v.n, (now() AT TIME ZONE 'UTC'), (now() AT TIME ZONE 'UTC') FROM (VALUES ('General Medicine'),('Paediatrics'),('Obstetrics and Gynaecology'),('Surgery')) AS v (n) ON CONFLICT DO NOTHING;
$f$;
SELECT clinical_defaults(id) FROM tenants WHERE product = 'HOSPITAL';
