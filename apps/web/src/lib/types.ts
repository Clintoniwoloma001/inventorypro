/** Shapes returned by the business API. Amounts arrive as JSON numbers; they are displayed, never recalculated for posting. */
import type { Shelf } from "../components/kit";


export interface Page<T> {
  items: T[];
  total: number;
  page: number;
  size: number;
}

export interface DocRef {
  id: number;
  number: string;
}

export interface Product {
  id: number;
  sku: string;
  barcode: string | null;
  name: string;
  description: string | null;
  brand: string | null;
  categoryId: number | null;
  categoryName: string | null;
  baseUnitId: number;
  unitCode: string;
  allowsFraction: boolean;
  purchasePrice?: number;
  /** 0 means not set yet: the price is typed at each sale. */
  sellingPrice: number;
  needsCost?: boolean;
  wholesalePrice: number | null;
  /** The lowest price staff may agree with a customer (bargaining). */
  minPrice?: number | null;
  reorderLevel: number;
  reorderQuantity: number;
  /** Owner only. */
  warehouseReorderLevel?: number | null;
  warehouseReorderQuantity?: number | null;
  taxCodeId: number | null;
  taxCodeName: string | null;
  preferredSupplierId: number | null;
  preferredSupplierName: string | null;
  stocked: boolean;
  status: string;
  onHand: number;
  stockValue?: number;
  available: number;
}

export interface StockRow extends Shelf {
  productId: number;
  sku: string;
  barcode: string | null;
  name: string;
  categoryName: string | null;
  unitCode: string;
  reorderLevel: number;
  reorderQuantity: number;
  sellingPrice: number;
  purchasePrice?: number;
  warehouseId: number;
  warehouseName: string;
  quantity: number;
  reserved: number;
  available: number;
  value?: number;
  averageCost?: number;
  stockStatus: "OK" | "LOW" | "OUT";
  onOrder: number;
}

export interface ReorderRow {
  /** At or below its re-order level, or finished. */
  due: boolean;
  productId: number;
  sku: string;
  name: string;
  unitCode: string;
  reorderLevel: number;
  reorderQuantity: number;
  purchasePrice: number;
  taxCodeId: number | null;
  quantity: number;
  onOrder: number;
  /** Already requested from, or on its way from, the warehouse. */
  incoming?: number;
  /** In the warehouse (owner only). */
  inWarehouse?: number | null;
  supplierId: number | null;
  supplierName: string | null;
  lastPrice: number | null;
  suggestedQuantity: number;
  unitPrice: number;
}

export interface Organisation {
  name: string;
  legalName?: string | null;
  email?: string | null;
  phone?: string | null;
  addressLine?: string | null;
  city?: string | null;
  state?: string | null;
  taxIdentificationNumber?: string | null;
  vatRegistered?: boolean;
  vatRegistrationNumber?: string | null;
  pricesIncludeTax?: boolean;
  invoiceTerms?: string | null;
  receiptFooter?: string | null;
  bankDetails?: string | null;
  currency?: string;
}

export interface SaleLine {
  id: number;
  lineNo: number;
  productId: number;
  productName: string;
  sku: string;
  barcode: string | null;
  unitCode: string;
  quantity: number;
  unitPrice: number;
  discountAmount: number;
  taxRate: number;
  taxTreatment: string;
  taxInclusive: boolean;
  netAmount: number;
  taxAmount: number;
  grossAmount: number;
}

export interface PaymentRow {
  id: number;
  paymentNo: string;
  kind: string;
  method: string;
  amount: number;
  paymentDate: string;
  reference: string | null;
  status: string;
  accountName: string | null;
}

export interface Sale {
  id: number;
  invoiceNo: string;
  receiptNo: string | null;
  channel: "POS" | "INVOICE";
  customerId: number | null;
  saleDate: string;
  dueDate: string | null;
  status: string;
  subtotal: number;
  discountTotal: number;
  netTotal: number;
  taxTotal: number;
  total: number;
  paidAtSale: number;
  creditAmount: number;
  amountTendered: number;
  changeGiven: number;
  notes: string | null;
  cancelReason: string | null;
  cancelledAt: string | null;
  cancelledByName: string | null;
  createdAt: string;
  paymentStatus: string;
  balance: number;
  customerName: string | null;
  customerCode: string | null;
  customerPhone: string | null;
  customerEmail: string | null;
  customerAddress: string | null;
  customerCity: string | null;
  customerState: string | null;
  customerTin: string | null;
  branchName: string;
  branchAddress: string | null;
  branchPhone: string | null;
  warehouseName: string;
  cashierName: string | null;
  lines: SaleLine[];
  payments: PaymentRow[];
  grossProfit?: number;
  organisation: Organisation;
}

export interface SaleListRow {
  id: number;
  invoiceNo: string;
  receiptNo: string | null;
  channel: string;
  saleDate: string;
  dueDate: string | null;
  status: string;
  total: number;
  paymentStatus: string;
  balance: number;
  customerName: string | null;
  customerId: number | null;
  branchName?: string;
  cashierName?: string;
  createdAt: string;
}

export interface Customer {
  id: number;
  code: string;
  name: string;
  categoryId: number | null;
  categoryName: string | null;
  priceTier: string | null;
  contactPerson: string | null;
  email: string | null;
  phone: string | null;
  addressLine: string | null;
  city: string | null;
  state: string | null;
  taxIdentificationNumber: string | null;
  creditLimit: number;
  paymentTermsDays: number | null;
  status: string;
  notes: string | null;
  balance: number;
  overdue?: number;
  lastSale?: string | null;
  birthMonth: number | null;
  birthDay: number | null;
  greetingsOptOut: boolean;
}

export interface Supplier {
  id: number;
  code: string;
  name: string;
  contactPerson: string | null;
  email: string | null;
  phone: string | null;
  addressLine: string | null;
  city: string | null;
  state: string | null;
  taxIdentificationNumber: string | null;
  vatRegistered: boolean;
  paymentTermsDays: number | null;
  bankName: string | null;
  bankAccountName: string | null;
  bankAccountNumber: string | null;
  status: string;
  notes: string | null;
  balance: number;
  dueSoon?: number;
  openOrders?: number;
}

export interface OpenItem {
  id: number;
  docType: string;
  docId: number;
  docNumber: string;
  docDate: string;
  dueDate: string;
  amount: number;
  openAmount: number;
  side: string;
  memo?: string | null;
}

export interface PurchaseLine {
  id: number;
  lineNo: number;
  productId: number;
  productName: string;
  sku: string;
  barcode: string | null;
  unitCode: string;
  allowsFraction: boolean;
  trackBatch: boolean;
  quantity: number;
  unitPrice: number;
  taxCodeId: number | null;
  taxRate: number;
  netAmount: number;
  taxAmount: number;
  receivedQuantity: number;
  invoicedQuantity: number;
}

export interface PurchaseOrder {
  id: number;
  orderNo: string;
  supplierId: number;
  warehouseId: number;
  orderDate: string;
  expectedDate: string | null;
  status: string;
  netTotal: number;
  taxTotal: number;
  total: number;
  notes: string | null;
  supplierName: string;
  supplierCode: string;
  supplierEmail: string | null;
  supplierPhone: string | null;
  supplierAddress: string | null;
  supplierCity: string | null;
  supplierState: string | null;
  paymentTermsDays: number | null;
  warehouseName: string;
  branchName: string;
  branchAddress: string | null;
  createdByName: string | null;
  approvedByName: string | null;
  approvedAt: string | null;
  lines: PurchaseLine[];
  receipts: { id: number; grnNo: string; receivedOn: string; deliveryNoteNo: string | null; totalCost: number; createdByName: string | null }[];
  bills: { id: number; billNo: string; supplierInvoiceNo: string; invoiceDate: string; dueDate: string; netTotal: number; taxTotal: number; total: number; varianceTotal: number; balance: number }[];
  organisation: Organisation;
}

export interface Account {
  id: number;
  code: string;
  name: string;
  type: string;
  normalBalance: string;
  parentId: number | null;
  postable: boolean;
  active: boolean;
  systemKey: string | null;
  description: string | null;
  debit: number;
  credit: number;
  balance: number;
}

export interface MoneyAccount {
  id: number;
  kind: string;
  name: string;
  bankName: string | null;
  accountNumber: string | null;
  branchId: number;
  branchName: string;
  glAccountId: number;
  glCode: string;
  defaultAccount: boolean;
  status: string;
  balance?: number;
}

export interface TaxCode {
  id: number;
  code: string;
  name: string;
  kind: string;
  treatment: string;
  defaultCode: boolean;
  rate: number;
}

export interface Unit {
  id: number;
  code: string;
  name: string;
  allowsFraction: boolean;
  active: boolean;
}

export interface Category {
  id: number;
  name: string;
  skuPrefix?: string | null;
  active?: boolean;
  products?: number;
}

export interface LiveAlert {
  key: string;
  severity: "CRITICAL" | "WARNING" | "INFO";
  title: string;
  body: string;
  link: string;
  count: number;
}

export interface Notification {
  id: number;
  eventType: string;
  severity: string;
  title: string;
  body: string;
  link: string | null;
  readAt: string | null;
  createdAt: string;
}
