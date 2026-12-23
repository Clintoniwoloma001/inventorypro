import { Navigate, Route, Routes } from "react-router-dom";
import { ForgotPassword } from "../public/Auth";
import { Activity } from "../app/Activity";
import { NotForLifetime } from "../app/AppLayout";
import { Billing } from "../app/Billing";
import { BillingReturn } from "../app/BillingReturn";
import { DailyReport } from "../app/DailyReport";
import { Notifications } from "../app/Notifications";
import { PurchaseOrderDetail } from "../app/Purchasing";
import { Team } from "../app/Team";
import { ApprovalDetail, Approvals } from "./ApprovalPages";
import { Attendance } from "./Attendance";
import { HospitalDashboard } from "./Dashboard";
import { Dispensing, DispenseToPatient, IssueToDepartment, PatientDetail, Patients } from "./Dispensing";
import { ExpenseDetail, Expenses } from "./Expenses";
import { HospitalLanding } from "./HospitalLanding";
import { HospitalLayout } from "./HospitalLayout";
import { HospitalLogin } from "./HospitalLogin";
import { HospitalReports } from "./HospitalReports";
import { GeofencePage, HospitalSettings } from "./HospitalSettings";
import { HospitalSuppliers } from "./HospitalSuppliers";
import { HospitalInventory } from "./Inventory";
import { Leave } from "./Leave";
import { Procurement, RequisitionDetail, RequisitionForm } from "./Procurement";
import { Receipts } from "./Receipts";
import { Shifts } from "./Shifts";
import { Staff, StaffDetail } from "./StaffPages";
import { ProcurementApprovals } from "./Workflows";

/** Everything under /hospital. Loaded only when somebody goes there, so Business OS stays as light as it was. */
export default function HospitalRoutes() {
  return (
    <Routes>
      <Route index element={<HospitalLanding />} />
      <Route path="login/:slug?" element={<HospitalLogin />} />
      <Route path="forgot-password" element={<ForgotPassword product="HOSPITAL" />} />
      <Route element={<HospitalLayout />}>
        <Route path="dashboard" element={<HospitalDashboard />} />
        <Route path="attendance" element={<Attendance />} />
        <Route path="geofence" element={<GeofencePage />} />
        <Route path="shifts" element={<Shifts />} />
        <Route path="leave" element={<Leave />} />
        <Route path="staff" element={<Staff />} />
        <Route path="staff/:id" element={<StaffDetail />} />
        <Route path="patients" element={<Patients />} />
        <Route path="patients/:id" element={<PatientDetail />} />
        <Route path="dispensing" element={<Dispensing />} />
        <Route path="dispensing/new" element={<DispenseToPatient />} />
        <Route path="dispensing/department" element={<IssueToDepartment />} />
        <Route path="inventory" element={<HospitalInventory />} />
        <Route path="stores" element={<Navigate to="/hospital/inventory" replace />} />
        <Route path="receipts" element={<Receipts />} />
        <Route path="daily-report" element={<DailyReport />} />
        <Route path="procurement" element={<Procurement />} />
        <Route path="procurement/new" element={<RequisitionForm />} />
        <Route path="procurement/orders/:id" element={<PurchaseOrderDetail />} />
        <Route path="procurement/:id" element={<RequisitionDetail />} />
        <Route path="procurement/:id/edit" element={<RequisitionForm />} />
        <Route path="approvals" element={<Approvals />} />
        <Route path="approvals/:id" element={<ApprovalDetail />} />
        <Route path="suppliers" element={<HospitalSuppliers />} />
        <Route path="expenses" element={<Expenses />} />
        <Route path="expenses/:id" element={<ExpenseDetail />} />
        <Route path="reports" element={<HospitalReports />} />
        <Route path="audit" element={<Activity />} />
        <Route path="team" element={<Team />} />
        <Route path="notifications" element={<Notifications />} />
        <Route path="settings" element={<HospitalSettings />} />
        <Route path="settings/procurement-approvals" element={<ProcurementApprovals />} />
        <Route path="billing" element={<NotForLifetime><Billing /></NotForLifetime>} />
        <Route path="billing/return" element={<NotForLifetime><BillingReturn /></NotForLifetime>} />
        <Route path="*" element={<Navigate to="/hospital/dashboard" replace />} />
      </Route>
    </Routes>
  );
}
