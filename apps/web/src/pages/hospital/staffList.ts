import { readDate } from "./PatientImport";

export const STAFF_FIELDS: [string, string, string[]][] = [
  ["employeeNo", "Staff number", ["staffnumber", "staffno", "staffid", "employeenumber", "employeeno", "employeeid", "id", "payrollnumber"]], ["fullName", "Full name", ["fullname", "name", "names", "staffname", "employeename", "nameofstaff", "nameofemployee"]],
  ["firstName", "First name", ["firstname", "forename", "givenname"]], ["middleName", "Middle name", ["middlename", "othernames", "othername"]], ["lastName", "Last name", ["lastname", "surname", "familyname"]],
  ["jobTitle", "Job title", ["jobtitle", "job", "designation", "position", "role", "title", "rank", "occupation", "cadre"]], ["department", "Department", ["department", "dept", "unit", "section", "ward"]], ["site", "Site", ["site", "branch", "location", "facility"]],
  ["employmentType", "Employment", ["employment", "employmenttype", "employmentstatus", "contracttype", "typeofemployment"]], ["hiredOn", "Started on", ["startedon", "startdate", "datehired", "hiredate", "hiredon", "dateofemployment", "employmentdate", "dateemployed", "dateofresumption", "resumptiondate", "datejoined"]],
  ["phone", "Phone", ["phone", "phonenumber", "phoneno", "mobile", "mobilenumber", "telephone", "contact", "gsm", "contactnumber"]], ["email", "Email", ["email", "emailaddress", "mail"]], ["gender", "Sex", ["sex", "gender"]], ["dateOfBirth", "Date of birth", ["dateofbirth", "dob", "birthdate", "birthday"]],
  ["addressLine", "Address", ["address", "homeaddress", "residentialaddress", "contactaddress"]], ["licenceNo", "Professional licence", ["licence", "license", "licenceno", "licenseno", "licencenumber", "licensenumber", "professionallicence", "mdcn", "mdcnnumber", "nmcn", "registrationnumber"]],
  ["emergencyName", "Emergency contact", ["emergencycontact", "emergencycontactname", "nextofkin", "nextofkinname", "nok"]], ["emergencyPhone", "Emergency contact's phone", ["emergencyphone", "emergencycontactphone", "nextofkinphone", "nextofkinphonenumber", "nokphone"]], ["emergencyRelationship", "Relationship", ["relationship", "emergencyrelationship", "nextofkinrelationship"]],
];

export type Person = Record<"employeeNo" | "fullName" | "jobTitle" | "department" | "site" | "employmentType" | "hiredOn" | "phone" | "email" | "gender" | "dateOfBirth" | "addressLine" | "licenceNo" | "emergencyName" | "emergencyPhone" | "emergencyRelationship", string | null>;
const plain = (s: string) => s.toLowerCase().replace(/[^a-z0-9]/g, "");

export function guessColumns(head: string[]) {
  const used = new Set<string>();
  return head.map((h) => { const f = STAFF_FIELDS.find(([k, , names]) => !used.has(k) && names.includes(plain(h))); if (f) used.add(f[0]); return f?.[0] ?? ""; });
}

/** Lists often start with the hospital's name or a title. The headings are the first row with the most columns we know. */
export function fromHeadings(rows: string[][]) {
  let best = 0, most = 0;
  rows.slice(0, 10).forEach((r, i) => { const n = guessColumns(r).filter(Boolean).length; if (n > most) { most = n; best = i; } });
  return rows.slice(best);
}

const EMPLOYMENT: [RegExp, string][] = [[/part/, "PART_TIME"], [/locum/, "LOCUM"], [/intern|nysc|corp|houseman|student/, "INTERN"], [/volunt/, "VOLUNTEER"], [/contract|temp|casual/, "CONTRACT"], [/full|permanent|regular|confirmed|staff/, "FULL_TIME"]];

/** What cannot be read for certain is left empty and said, never guessed. */
export function toPeople(rows: string[][], map: string[]) {
  const people: Person[] = [], unsure: string[] = [];
  let nameless = 0;
  for (const row of rows.slice(1)) {
    const v: Record<string, string> = {};
    map.forEach((k, i) => { const c = (row[i] ?? "").trim(); if (k && c) v[k] = v[k] ? `${v[k]} ${c}` : c; });
    const name = v.fullName || [v.firstName, v.middleName, v.lastName].filter(Boolean).join(" ");
    if (!name) { nameless++; continue; }
    const day = (k: string, what: string) => { if (!v[k]) return null; const d = readDate(v[k]); if (!d) unsure.push(`${name}: ${what} "${v[k]}"`); return d; };
    const sex = (v.gender ?? "").toLowerCase(), kind = (v.employmentType ?? "").toLowerCase();
    const gender = /^f|^w/.test(sex) ? "FEMALE" : /^m/.test(sex) ? "MALE" : null, employmentType = kind ? EMPLOYMENT.find(([r]) => r.test(kind))?.[1] ?? null : null;
    if (sex && !gender) unsure.push(`${name}: sex "${v.gender}"`);
    if (kind && !employmentType) unsure.push(`${name}: employment "${v.employmentType}"`);
    const get = (k: string) => v[k] ?? null;
    people.push({ employeeNo: get("employeeNo"), fullName: name, jobTitle: get("jobTitle"), department: get("department"), site: get("site"), employmentType, hiredOn: day("hiredOn", "start date"), phone: get("phone"), email: get("email"), gender, dateOfBirth: day("dateOfBirth", "date of birth"),
      addressLine: get("addressLine"), licenceNo: get("licenceNo"), emergencyName: get("emergencyName"), emergencyPhone: get("emergencyPhone"), emergencyRelationship: get("emergencyRelationship") });
  }
  return { people, unsure, nameless };
}

const ROLES: [RegExp, string][] = [
  // Helpers come first: a ward assistant is not a nurse, and must not be offered a nurse's access.
  [/assistant|attendant|\baide\b|maid|porter|clean|driver|secur|gardener|laundry|student/, "HOSPITAL_EMPLOYEE"],
  [/midwi/, "MIDWIFE"], [/embryolog/, "EMBRYOLOGIST"], [/pharmac/, "PHARMACIST"], [/radiograph|sonograph|radiolog|imaging|x-?ray|physio/, "IMAGING_OFFICER"], [/nurs|matron/, "NURSE"],
  [/lab.*(head|super|manag|chief)|(head|chief).*lab/, "LAB_SUPERVISOR"], [/\blab|scientist|phleb/, "LAB_SCIENTIST"],
  [/doctor|\bdr\b|medical officer|medical director|consultant|surgeon|physician|gyna?ecolog|obstet|registrar|house officer|anaesth|pa?ediatric/, "DOCTOR"],
  [/front ?desk|reception|health records?|medical records?/, "FRONT_DESK"], [/cashier|billing/, "HOSPITAL_CASHIER"], [/account|financ/, "ACCOUNTS_OFFICER"], [/procure|purchas/, "PROCUREMENT_OFFICER"], [/store/, "HOSPITAL_STOREKEEPER"],
  [/\bhr\b|human resource/, "HR_OFFICER"], [/kitchen|cook|chef|cater/, "KITCHEN_STAFF"], [/\bhmo\b|insurance/, "HMO_OFFICER"], [/audit/, "HOSPITAL_AUDITOR"],
];

/** A first choice for whoever gives the access to check. Administrators and owners are never suggested. */
export const suggestRole = (job: string | null | undefined) => ROLES.find(([r]) => r.test((job ?? "").toLowerCase()))?.[1] ?? "HOSPITAL_EMPLOYEE";
