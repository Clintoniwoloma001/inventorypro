import { createContext, useCallback, useContext, useEffect, useMemo, useState, type ReactNode } from "react";
import type { Branding } from "./branding";
import { api, onSessionEnded, refresh, setToken, type Realm } from "./api";

export interface UserMe {
  user: { id: number; name: string; email: string; owner: boolean; mustChangePassword: boolean; allBranches?: boolean; defaultBranchId?: number | null };
  product?: "BUSINESS" | "HOSPITAL";
  /** A sample account, marked as such on every screen. */
  demo?: boolean;
  branding?: Branding | null;
  employee?: { id: number; employeeNo: string; fullName: string; departmentId: number | null; departmentName: string | null } | null;
  permissions: string[];
  tenantStatus: string;
  organisation: {
    name: string;
    email: string;
    phone: string;
    city?: string;
    state?: string;
    timezone?: string;
    vatRegistered?: boolean;
    pricesIncludeTax?: boolean;
    maxDiscountPercent?: number;
    defaultCreditDays?: number;
  } | null;
  branches: { id: number; name: string; headOffice: boolean }[];
  warehouses?: { id: number; branchId: number; code: string; name: string; defaultWarehouse: boolean }[];
  /** True when the business keeps a warehouse that shops can ask for stock. */
  hasWarehouse?: boolean;
  /** The warehouses themselves: the owner only. */
  storageWarehouses?: { id: number; branchId: number; code: string; name: string }[];
  subscription: {
    status: string;
    billingCycle: string;
    planName: string;
    planCode: string;
    trialEndsAt?: string;
    currentPeriodEnd?: string;
    graceEndsAt?: string;
  } | null;
  entitlements: { features: Record<string, boolean>; limits: Record<string, { max: number; used: number }> };
}

export interface AdminMe {
  id: number;
  name: string;
  email: string;
  role: "SUPER_ADMIN" | "BILLING" | "SUPPORT";
  mustChangePassword: boolean;
}

interface Session<T> {
  me: T | null;
  loading: boolean;
  login: (email: string, password: string) => Promise<T>;
  adopt: (accessToken: string) => Promise<T>;
  logout: () => Promise<void>;
  reload: () => Promise<T | null>;
}

function createSession<T>(realm: Realm, mePath: string) {
  const Ctx = createContext<Session<T> | null>(null);
  const base = realm === "admin" ? "/api/platform/auth" : "/api/auth";

  function Provider({ children }: { children: ReactNode }) {
    const [me, setMe] = useState<T | null>(null);
    const [loading, setLoading] = useState(true);

    const reload = useCallback(async () => {
      try {
        const m = await api<T>("GET", mePath, { realm });
        setMe(m);
        return m;
      } catch {
        setMe(null);
        return null;
      }
    }, []);

    useEffect(() => {
      let live = true;
      refresh(realm)
        .then((ok) => (ok ? reload() : null))
        .finally(() => live && setLoading(false));
      const off = onSessionEnded((r) => r === realm && setMe(null));
      return () => {
        live = false;
        off();
      };
    }, [reload]);

    const adopt = useCallback(async (accessToken: string) => {
      setToken(realm, accessToken);
      const m = await api<T>("GET", mePath, { realm });
      setMe(m);
      return m;
    }, []);

    const login = useCallback(
      async (email: string, password: string) => {
        const r = await api<{ accessToken: string }>("POST", `${base}/login`, { realm, body: { email, password } });
        return adopt(r.accessToken);
      },
      [adopt],
    );

    const logout = useCallback(async () => {
      try {
        await api("POST", `${base}/logout`, { realm });
      } finally {
        setToken(realm, null);
        setMe(null);
      }
    }, []);

    const value = useMemo(() => ({ me, loading, login, adopt, logout, reload }), [me, loading, login, adopt, logout, reload]);
    return <Ctx.Provider value={value}>{children}</Ctx.Provider>;
  }

  function useSession() {
    const s = useContext(Ctx);
    if (!s) throw new Error("Session provider missing");
    return s;
  }

  return { Provider, useSession };
}

const user = createSession<UserMe>("user", "/api/auth/me");
const admin = createSession<AdminMe>("admin", "/api/platform/auth/me");

export const UserSessionProvider = user.Provider;
export const useUserSession = user.useSession;
export const AdminSessionProvider = admin.Provider;
export const useAdminSession = admin.useSession;

/** Where each product's people land. */
export const homeFor = (me: Pick<UserMe, "product">) => (me.product === "HOSPITAL" ? "/hospital/dashboard" : "/app");
