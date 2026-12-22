-- InventryPro — V8: permission catalogue, initial subscription plans and platform settings.
-- Plans and settings are starting values only; platform administrators edit them in the admin portal.

INSERT INTO permissions (code, module, description, sort_order) VALUES
 ('dashboard.view',            'Dashboard',   'View the sales and stock dashboard', 10),
 ('dashboard.financial',       'Dashboard',   'View profit, cash, receivable and payable figures', 11),
 ('products.view',             'Inventory',   'View the product catalogue', 20),
 ('products.view_cost',        'Inventory',   'View purchase costs and stock values', 21),
 ('products.manage',           'Inventory',   'Create and edit products, categories, units and prices', 22),
 ('inventory.view',            'Inventory',   'View stock availability', 23),
 ('inventory.movements',       'Inventory',   'View stock movement history', 24),
 ('inventory.adjust',          'Inventory',   'Post stock adjustments and damage write-offs', 25),
 ('inventory.transfer',        'Inventory',   'Dispatch and receive stock transfers', 26),
 ('inventory.stocktake',       'Inventory',   'Run and submit stocktakes', 27),
 ('inventory.stocktake_approve','Inventory',  'Approve stocktakes and post variances', 28),
 ('inventory.import',          'Inventory',   'Upload opening stock and balance files', 29),
 ('inventory.import_approve',  'Inventory',   'Approve opening stock and balance imports', 30),
 ('sales.create',              'Sales',       'Create sales, invoices and receipts', 40),
 ('sales.view_own',            'Sales',       'View own sales history', 41),
 ('sales.view_all',            'Sales',       'View all sales in permitted branches', 42),
 ('sales.credit',              'Sales',       'Sell on credit within the customer limit', 43),
 ('sales.discount_override',   'Sales',       'Give discounts above the business limit', 44),
 ('sales.price_override',      'Sales',       'Change unit prices on a sale', 45),
 ('sales.backdate',            'Sales',       'Record sales with an earlier date', 46),
 ('sales.cancel',              'Sales',       'Cancel completed sales', 47),
 ('quotations.manage',         'Sales',       'Create and convert quotations', 48),
 ('returns.create',            'Sales',       'Request sales returns and refunds', 49),
 ('returns.approve',           'Sales',       'Approve sales returns and refunds', 50),
 ('customers.view',            'Customers',   'View customers', 60),
 ('customers.manage',          'Customers',   'Register and edit customers', 61),
 ('customers.credit_manage',   'Customers',   'Set customer credit limits and terms', 62),
 ('customers.balances',        'Customers',   'View customer balances and statements', 63),
 ('receipts.create',           'Customers',   'Record customer payments', 64),
 ('suppliers.view',            'Procurement', 'View suppliers, balances and statements', 70),
 ('suppliers.manage',          'Procurement', 'Create and edit suppliers', 71),
 ('requisitions.create',       'Procurement', 'Create purchase requisitions', 72),
 ('requisitions.approve',      'Procurement', 'Approve purchase requisitions', 73),
 ('purchases.view',            'Procurement', 'View purchase orders, receipts and supplier invoices', 74),
 ('purchases.create',          'Procurement', 'Create purchase orders', 75),
 ('purchases.approve',         'Procurement', 'Approve purchase orders', 76),
 ('purchases.receive',         'Procurement', 'Receive goods', 77),
 ('purchases.invoice',         'Procurement', 'Record supplier invoices', 78),
 ('purchases.return',          'Procurement', 'Return goods to suppliers', 79),
 ('supplier_payments.create',  'Procurement', 'Pay suppliers', 80),
 ('accounting.view',           'Accounting',  'View the ledger, journals and financial statements', 90),
 ('accounting.accounts',       'Accounting',  'Manage the chart of accounts', 91),
 ('accounting.journal',        'Accounting',  'Post manual journals', 92),
 ('accounting.reverse',        'Accounting',  'Reverse posted journals', 93),
 ('accounting.periods',        'Accounting',  'Close and reopen accounting periods', 94),
 ('accounting.opening',        'Accounting',  'Post opening balances', 95),
 ('notes.create',              'Accounting',  'Issue credit and debit notes', 96),
 ('tax.view',                  'Tax',         'View tax reports', 100),
 ('tax.manage',                'Tax',         'Manage tax codes, rates, adjustments and returns', 101),
 ('banking.view',              'Banking',     'View cash and bank accounts', 110),
 ('banking.manage',            'Banking',     'Manage accounts, deposits, withdrawals and transfers', 111),
 ('banking.reconcile',         'Banking',     'Reconcile bank accounts', 112),
 ('expenses.view',             'Banking',     'View expenses', 113),
 ('expenses.create',           'Banking',     'Record expenses', 114),
 ('reports.sales',             'Reports',     'Run sales reports', 120),
 ('reports.inventory',         'Reports',     'Run inventory reports', 121),
 ('reports.procurement',       'Reports',     'Run procurement reports', 122),
 ('reports.accounting',        'Reports',     'Run accounting and tax reports', 123),
 ('org.manage',                'Settings',    'Edit business settings', 130),
 ('branches.manage',           'Settings',    'Manage branches and warehouses', 131),
 ('users.manage',              'Settings',    'Manage users, roles and employees', 132),
 ('billing.manage',            'Settings',    'Manage the InventryPro subscription', 133),
 ('audit.view',                'Settings',    'View the audit trail', 134),
 ('support.manage',            'Settings',    'Contact support and approve support access', 135);

INSERT INTO subscription_plans (code, name, description, monthly_price, annual_price, currency, trial_days, is_public, status, sort_order, created_at, updated_at) VALUES
 ('STARTER',      'Starter',      'For a single shop getting off paper.',                                     19900.00, 199000.00, 'NGN', 14, TRUE, 'ACTIVE', 10, (now() AT TIME ZONE 'UTC'), (now() AT TIME ZONE 'UTC')),
 ('PROFESSIONAL', 'Professional', 'For growing traders who need full books and more than one location.',      39900.00, 399000.00, 'NGN', 14, TRUE, 'ACTIVE', 20, (now() AT TIME ZONE 'UTC'), (now() AT TIME ZONE 'UTC')),
 ('BUSINESS',     'Business',     'For multi-branch businesses that need deeper reporting and control.',      79900.00, 799000.00, 'NGN', 14, TRUE, 'ACTIVE', 30, (now() AT TIME ZONE 'UTC'), (now() AT TIME ZONE 'UTC'));

INSERT INTO plan_entitlements (plan_id, entitlement_key, enabled, limit_value)
SELECT p.id, e.k, e.enabled, e.lim
  FROM subscription_plans p
  JOIN (
    SELECT 'STARTER' AS code, 'MAX_BRANCHES' AS k, TRUE AS enabled, 1 AS lim
    UNION ALL SELECT 'STARTER',      'MAX_USERS',         TRUE,  2
    UNION ALL SELECT 'STARTER',      'ACCOUNTING',        FALSE, NULL
    UNION ALL SELECT 'STARTER',      'ADVANCED_REPORTS',  FALSE, NULL
    UNION ALL SELECT 'STARTER',      'ADVANCED_CONTROLS', FALSE, NULL
    UNION ALL SELECT 'PROFESSIONAL', 'MAX_BRANCHES',      TRUE,  3
    UNION ALL SELECT 'PROFESSIONAL', 'MAX_USERS',         TRUE,  5
    UNION ALL SELECT 'PROFESSIONAL', 'ACCOUNTING',        TRUE,  NULL
    UNION ALL SELECT 'PROFESSIONAL', 'ADVANCED_REPORTS',  FALSE, NULL
    UNION ALL SELECT 'PROFESSIONAL', 'ADVANCED_CONTROLS', FALSE, NULL
    UNION ALL SELECT 'BUSINESS',     'MAX_BRANCHES',      TRUE,  10
    UNION ALL SELECT 'BUSINESS',     'MAX_USERS',         TRUE,  15
    UNION ALL SELECT 'BUSINESS',     'ACCOUNTING',        TRUE,  NULL
    UNION ALL SELECT 'BUSINESS',     'ADVANCED_REPORTS',  TRUE,  NULL
    UNION ALL SELECT 'BUSINESS',     'ADVANCED_CONTROLS', TRUE,  NULL
  ) e ON e.code = p.code;

INSERT INTO platform_settings (setting_key, setting_value, description, updated_at) VALUES
 ('billing.grace_days',            '7',   'Days a tenant keeps full access after a missed renewal', (now() AT TIME ZONE 'UTC')),
 ('billing.renewal_notice_days',   '7',   'Days before period end that the renewal invoice is issued', (now() AT TIME ZONE 'UTC')),
 ('billing.reminder_days',         '7,3,1', 'Days before expiry on which renewal reminders are sent', (now() AT TIME ZONE 'UTC')),
 ('brand.support_email',           'support@inventrypro.example', 'Support address shown to tenants', (now() AT TIME ZONE 'UTC')),
 ('brand.support_phone',           '',    'Support phone shown to tenants', (now() AT TIME ZONE 'UTC')),
 ('email.sender_name',             'InventryPro', 'Display name on outgoing email', (now() AT TIME ZONE 'UTC')),
 ('registration.enabled',          'true', 'Allow self-service business registration', (now() AT TIME ZONE 'UTC'));
