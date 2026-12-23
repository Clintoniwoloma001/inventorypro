/** Links inside shared screens and older notifications point at Business OS; the same record opens in Hospital OS. */
const MOVED: [RegExp, string][] = [
  [/^\/app\/purchasing\/(\d+)/, "/hospital/procurement/orders/$1"], [/^\/app\/purchasing/, "/hospital/procurement?tab=orders"], [/^\/app\/suppliers/, "/hospital/suppliers"], [/^\/app\/daily-report/, "/hospital/daily-report"], [/^\/app\/activity/, "/hospital/audit"], [/^\/app\/team/, "/hospital/team"],
  [/^\/app\/notifications/, "/hospital/notifications"], [/^\/app\/billing\/return/, "/hospital/billing/return"], [/^\/app\/billing/, "/hospital/billing"], [/^\/app\/(stock|inventory|warehouse)/, "/hospital/inventory"], [/^\/app\/reports/, "/hospital/reports"],
  [/^\/app\/settings/, "/hospital/settings"],
];

export function hospitalPath(pathname: string, search: string) {
  for (const [from, to] of MOVED) {
    const m = from.exec(pathname);
    if (m) return to.replace("$1", m[1] ?? "") + (to.includes("?") ? "" : search);
  }
  return "/hospital/dashboard";
}
