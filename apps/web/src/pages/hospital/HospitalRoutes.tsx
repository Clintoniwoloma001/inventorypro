import { Navigate, Route, Routes } from "react-router-dom";
import { ForgotPassword } from "../public/Auth";
import { Accounting } from "../app/Accounting";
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
import { Accountability } from "./clinical/Accountability";
import { Analytics } from "./clinical/Analytics";
import { Appointments } from "./clinical/Appointments";
import { Chart } from "./clinical/Chart";
import { ClinicalSettings } from "./clinical/ClinicalSettings";
import { FrontDesk } from "./clinical/FrontDesk";
import { ResultsInbox } from "./clinical/Inbox";
import { Lab } from "./clinical/Lab";
import { Pharmacy } from "./clinical/Pharmacy";
import { Queue } from "./clinical/Queue";
import { Services, Theatre } from "./clinical/Services";
import { Usage } from "./clinical/Usage";
import { Visit } from "./clinical/Visit";
import { Handover, Ward } from "./clinical/Ward";
import { Bills } from "./Bills";
import { Dispensing, DispenseToPatient, IssueToDepartment } from "./Dispensing";
import { ExpenseDetail, Expenses } from "./Expenses";
import { HospitalLanding } from "./HospitalLanding";
import { HospitalLayout } from "./HospitalLayout";
import { HospitalLogin } from "./HospitalLogin";
import { HospitalReports } from "./HospitalReports";
import { GeofencePage, HospitalSettings } from "./HospitalSettings";
import { HospitalSuppliers } from "./HospitalSuppliers";
import { HospitalInventory } from "./Inventory";
import { Leave } from "./Leave";
import { Duplicates, PatientDetail, Patients } from "./Patients";
import { Procurement, RequisitionDetail, RequisitionForm } from "./Procurement";
import { ItemImport } from "./OldSystem";
import { PatientImport } from "./PatientImport";
import { StaffAccounts } from "./StaffAccounts";
import { StaffImport } from "./StaffImport";
import { Receipts } from "./Receipts";
import { Shifts } from "./Shifts";
import { Staff, StaffDetail } from "./StaffPages";
import { ProcurementApprovals } from "./Workflows";
import { Blood } from "./care/Blood";
import { HmoPage } from "./care/Hmo";
import { Immunisation } from "./care/Immunisation";
import { Kitchen } from "./care/Kitchen";
import { Assets } from "./management/Assets";
import { Library } from "./management/Library";
import { MyPay, Payroll } from "./management/Payroll";
import { Tasks } from "./management/Tasks";
import { Fertility, FertilityPage } from "./specialty/Fertility";
import { Maternity, PregnancyPage } from "./specialty/Maternity";
import { Recruitment } from "./recruitment/Recruitment";
import { Papers } from "./Papers";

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
        <Route path="staff/import" element={<StaffImport />} />
        <Route path="staff/accounts" element={<StaffAccounts />} />
        <Route path="recruitment" element={<Recruitment />} />
        <Route path="staff/:id" element={<StaffDetail />} />
        <Route path="patients" element={<Patients />} />
        <Route path="patients/duplicates" element={<Duplicates />} />
        <Route path="patients/import" element={<PatientImport />} />
        <Route path="patients/:id" element={<PatientDetail />} />
        <Route path="bills" element={<Bills />} />
        <Route path="bills/new" element={<DispenseToPatient key="bill" bill />} />
        <Route path="front-desk" element={<FrontDesk />} />
        <Route path="clinical/queue" element={<Queue />} />
        <Route path="clinical/visit/:id" element={<Visit />} />
        <Route path="clinical/patients/:id" element={<Chart />} />
        <Route path="clinical/results" element={<ResultsInbox />} />
        <Route path="clinical/ward" element={<Ward />} />
        <Route path="clinical/handover" element={<Handover />} />
        <Route path="clinical/services" element={<Services />} />
        <Route path="clinical/theatre" element={<Theatre />} />
        <Route path="clinical/access" element={<Navigate to="/hospital/clinical/settings?tab=access" replace />} />
        <Route path="clinical/settings" element={<ClinicalSettings />} />
        <Route path="ward" element={<Navigate to="/hospital/clinical/ward" replace />} />
        <Route path="pharmacy" element={<Pharmacy />} />
        <Route path="lab" element={<Lab />} />
        <Route path="laboratory" element={<Navigate to="/hospital/lab" replace />} />
        <Route path="appointments" element={<Appointments />} />
        <Route path="usage" element={<Usage />} />
        <Route path="accountability" element={<Accountability />} />
        <Route path="analytics" element={<Analytics />} />
        <Route path="dispensing" element={<Dispensing />} />
        <Route path="dispensing/new" element={<DispenseToPatient />} />
        <Route path="dispensing/department" element={<IssueToDepartment />} />
        <Route path="inventory/import" element={<ItemImport />} />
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
        <Route path="accounting" element={<Accounting hospital />} />
        <Route path="payroll" element={<Payroll />} />
        <Route path="my-pay" element={<MyPay />} />
        <Route path="assets" element={<Assets />} />
        <Route path="library" element={<Library />} />
        <Route path="tasks" element={<Tasks />} />
        <Route path="blood" element={<Blood />} />
        <Route path="immunisation" element={<Immunisation />} />
        <Route path="maternity" element={<Maternity />} />
        <Route path="maternity/:id" element={<PregnancyPage />} />
        <Route path="fertility" element={<Fertility />} />
        <Route path="fertility/:id" element={<FertilityPage />} />
        <Route path="kitchen" element={<Kitchen />} />
        <Route path="hmo" element={<HmoPage />} />
        <Route path="send" element={<Papers />} />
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
