import { QueryClient, QueryClientProvider, useQueryClient } from "@tanstack/react-query";
import { Fragment, lazy, Suspense, useState, type ReactNode } from "react";
import { BrowserRouter, Navigate, Route, Routes } from "react-router-dom";
import { ApiError } from "./lib/api";
import { AdminSessionProvider, UserSessionProvider, useAdminSession, useUserSession } from "./lib/session";
import { ConnectionStatus } from "./pwa/ConnectionStatus";
import { UpdatePrompt } from "./pwa/UpdatePrompt";
import { useAppIdentity } from "./pwa/identity";
import { AdminLogin } from "./pages/admin/AdminAuth";
import { AdminDashboard } from "./pages/admin/AdminDashboard";
import { AdminLayout } from "./pages/admin/AdminLayout";
import { AdminSettings } from "./pages/admin/AdminSettings";
import { Admins } from "./pages/admin/Admins";
import { AuditLog } from "./pages/admin/AuditLog";
import { BrandingHome } from "./pages/admin/BrandingHome";
import { Demo } from "./pages/admin/Demo";
import { People } from "./pages/admin/People";
import { Owners } from "./pages/admin/Owners";
import { Payments } from "./pages/admin/Payments";
import { Plans } from "./pages/admin/Plans";
import { TenantDetail, Tenants } from "./pages/admin/Tenants";
import { AppLayout } from "./pages/app/AppLayout";
import { Billing } from "./pages/app/Billing";
import { BillingReturn } from "./pages/app/BillingReturn";
import { Accounting } from "./pages/app/Accounting";
import { Home } from "./pages/app/Home";
import { Inventory } from "./pages/app/Inventory";
import { OnlineOrders, PaymentAccountSettings } from "./pages/app/OnlineOrders";
import { Notifications } from "./pages/app/Notifications";
import { Customers, Suppliers } from "./pages/app/Parties";
import { Pos } from "./pages/app/Pos";
import { PurchaseOrderDetail, Purchasing } from "./pages/app/Purchasing";
import { SaleDetail, Sales } from "./pages/app/Sales";
import { Stock } from "./pages/app/Stock";
import { StockSheet } from "./pages/app/StockSheet";
import { DailyReport } from "./pages/app/DailyReport";
import { Activity } from "./pages/app/Activity";
import { Reports } from "./pages/app/Reports";
import { Team } from "./pages/app/Team";
import { Warehouse } from "./pages/app/Warehouse";
import { WhatsApp } from "./pages/app/WhatsApp";
import { Settings, SettingsHome } from "./pages/app/Settings";
import { NotForLifetime } from "./pages/app/AppLayout";
import { ForgotPassword, Login, Register, ResetPassword, VerifyEmail } from "./pages/public/Auth";
import { Landing } from "./pages/public/Landing";
import { CustomerOrder, Shop } from "./pages/public/Shop";
import { SandboxCheckout } from "./pages/public/SandboxCheckout";

import { Spinner } from "./components/ui";

const HospitalWizard = lazy(() => import("./pages/admin/HospitalWizard"));
const FenceOverview = lazy(() => import("./pages/admin/FenceOverview"));
const CareersPage = lazy(() => import("./pages/public/Jobs").then((m) => ({ default: m.CareersPage })));
const JobPage = lazy(() => import("./pages/public/Jobs").then((m) => ({ default: m.JobPage })));
const BookingPage = lazy(() => import("./pages/public/Booking").then((m) => ({ default: m.BookingPage })));
const AppointmentPage = lazy(() => import("./pages/public/Booking").then((m) => ({ default: m.AppointmentPage })));
const PatientDocument = lazy(() => import("./pages/public/PatientDocument"));
const Hospital = lazy(() => import("./pages/hospital/HospitalRoutes"));

export function makeQueryClient() {
  return new QueryClient({
    defaultOptions: {
      queries: {
        staleTime: 15_000,
        refetchOnWindowFocus: true,
        retry: (count, e) => !(e instanceof ApiError && e.status >= 400 && e.status < 500) && count < 2,
      },
      mutations: { retry: false },
    },
  });
}

const queryClient = makeQueryClient();

export function AppRoutes() {
  return (
    <Routes>
      <Route path="/" element={<Landing />} />
      <Route path="/login" element={<Login />} />
      <Route path="/register" element={<Register />} />
      <Route path="/forgot-password" element={<ForgotPassword />} />
      <Route path="/reset-password" element={<ResetPassword />} />
      <Route path="/verify-email" element={<VerifyEmail />} />
      <Route path="/sandbox-checkout" element={<SandboxCheckout />} />
      <Route path="/shop/:token" element={<Shop />} />
      <Route path="/shop/:token/:productId" element={<Shop />} />
      <Route path="/order/:token" element={<CustomerOrder />} />
      <Route path="/document/:token" element={<Suspense fallback={<Spinner />}><PatientDocument /></Suspense>} />
      <Route path="/careers/:slug" element={<Suspense fallback={<Spinner />}><CareersPage /></Suspense>} />
      <Route path="/jobs/:slug" element={<Suspense fallback={<Spinner />}><JobPage /></Suspense>} />
      <Route path="/book/:slug" element={<Suspense fallback={<Spinner />}><BookingPage /></Suspense>} />
      <Route path="/appointment/:token" element={<Suspense fallback={<Spinner />}><AppointmentPage /></Suspense>} />
      {/* Inside /app so that they stay within the installed app. */}
      <Route path="/app/login" element={<Login />} />
      <Route path="/app/forgot-password" element={<ForgotPassword />} />
      <Route path="/app" element={<AppLayout />}>
        <Route index element={<Home />} />
        <Route path="pos" element={<Pos />} />
        <Route path="sales" element={<Sales />} />
        <Route path="sales/:id" element={<SaleDetail />} />
        <Route path="customers" element={<Customers />} />
        <Route path="whatsapp" element={<WhatsApp />} />
        <Route path="orders" element={<OnlineOrders />} />
        <Route path="inventory" element={<Inventory />} />
        <Route path="stock" element={<Stock />} />
        <Route path="stock/sheet" element={<StockSheet />} />
        <Route path="warehouse" element={<Warehouse />} />
        <Route path="settings" element={<SettingsHome />} />
        <Route path="settings/documents" element={<Settings />} />
        <Route path="settings/orders" element={<PaymentAccountSettings />} />
        <Route path="purchasing" element={<Purchasing />} />
        <Route path="purchasing/:id" element={<PurchaseOrderDetail />} />
        <Route path="suppliers" element={<Suppliers />} />
        <Route path="accounting" element={<Accounting />} />
        <Route path="notifications" element={<Notifications />} />
        <Route path="team" element={<Team />} />
        <Route path="reports" element={<Reports />} />
        <Route path="daily-report" element={<DailyReport />} />
        <Route path="activity" element={<Activity />} />
        <Route path="billing" element={<NotForLifetime><Billing /></NotForLifetime>} />
        <Route path="billing/return" element={<NotForLifetime><BillingReturn /></NotForLifetime>} />
      </Route>
      <Route path="/hospital/*" element={<Suspense fallback={<Spinner />}><Hospital /></Suspense>} />
      <Route path="/admin/login" element={<AdminLogin />} />
      <Route path="/admin" element={<AdminLayout />}>
        <Route index element={<AdminDashboard />} />
        <Route path="tenants" element={<Tenants key="ALL" />} />
        <Route path="tenants/:id" element={<TenantDetail />} />
        <Route path="businesses" element={<Tenants key="BUSINESS" product="BUSINESS" />} />
        <Route path="hospitals" element={<Tenants key="HOSPITAL" product="HOSPITAL" />} />
        <Route path="hospitals/new" element={<Suspense fallback={<Spinner />}><HospitalWizard /></Suspense>} />
        <Route path="hospitals/areas" element={<Suspense fallback={<Spinner />}><FenceOverview /></Suspense>} />
        <Route path="hospitals/demo" element={<Demo />} />
        <Route path="hospital-owners" element={<Owners key="HOSPITAL" product="HOSPITAL" />} />
        <Route path="people" element={<People />} />
        <Route path="branding" element={<BrandingHome />} />
        <Route path="owners" element={<Owners key="BUSINESS" />} />
        <Route path="plans" element={<Plans />} />
        <Route path="payments" element={<Payments />} />
        <Route path="settings" element={<AdminSettings />} />
        <Route path="admins" element={<Admins />} />
        <Route path="audit" element={<AuditLog />} />
      </Route>
      <Route path="*" element={<Navigate to="/" replace />} />
    </Routes>
  );
}

/** Business OS and Hospital OS install as two separate apps; the address decides which one the browser offers. */
function AppIdentity() {
  useAppIdentity();
  return null;
}

/**
 * Everything the browser holds (cached lists, notifications, screen state) belongs to the person signed in. When that person
 * changes (sign-out, sign-in as someone else, another business), it is all thrown away before anything is drawn, so nothing
 * from one account or business can appear in another.
 */
function AccountScope({ children }: { children: ReactNode }) {
  const { me } = useUserSession();
  const { me: admin } = useAdminSession();
  const qc = useQueryClient();
  const key = `${me?.user.id ?? "-"}/${admin?.id ?? "-"}`;
  const [seen, setSeen] = useState(key);
  if (seen !== key) {
    qc.clear();
    setSeen(key);
  }
  return <Fragment key={key}>{children}</Fragment>;
}

export function App() {
  return (
    <QueryClientProvider client={queryClient}>
      <UserSessionProvider>
        <AdminSessionProvider>
          <BrowserRouter>
            <AppIdentity />
            <ConnectionStatus />
            <AccountScope>
              <AppRoutes />
            </AccountScope>
            <UpdatePrompt />
          </BrowserRouter>
        </AdminSessionProvider>
      </UserSessionProvider>
    </QueryClientProvider>
  );
}
