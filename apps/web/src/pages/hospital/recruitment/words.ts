export const EMPLOYMENT: Record<string, string> = { FULL_TIME: "Full time", PART_TIME: "Part time", CONTRACT: "Contract", LOCUM: "Locum", INTERN: "Internship", VOLUNTEER: "Volunteer" };
export const KINDS = [["SKILL", "Skill or experience"], ["QUALIFICATION", "Qualification"], ["LICENCE", "Licence or registration"]] as const;
export type Stage = "NEW" | "SHORTLISTED" | "INTERVIEW" | "OFFERED" | "HIRED" | "REJECTED" | "WITHDRAWN";
export const STAGES: [Stage, string, "green" | "gold" | "red" | "navy" | "slate"][] = [["NEW", "New", "gold"], ["SHORTLISTED", "Shortlisted", "navy"], ["INTERVIEW", "Interview", "navy"], ["OFFERED", "Offered", "green"], ["HIRED", "Hired", "green"], ["REJECTED", "Not successful", "slate"], ["WITHDRAWN", "Withdrew", "slate"]];

/** A starting point for the jobs hospitals advertise most. The hospital changes it to fit. */
export const STARTERS: { title: string; needs: [string, "SKILL" | "QUALIFICATION" | "LICENCE", boolean, string?][] }[] = [
  { title: "Registered nurse", needs: [["Registered nurse", "LICENCE", true, "RN, NMCN, Nursing and Midwifery Council"], ["BNSc", "QUALIFICATION", false], ["Patient care", "SKILL", true, "nursing care, ward nursing"], ["Basic life support", "SKILL", false, "BLS, CPR"]] },
  { title: "Midwife", needs: [["Registered midwife", "LICENCE", true, "RM, NMCN, Nursing and Midwifery Council"], ["Antenatal care", "SKILL", true, "ANC"], ["Delivery", "SKILL", true, "labour ward, labour room, childbirth"]] },
  { title: "Medical officer", needs: [["MBBS", "QUALIFICATION", true], ["MDCN licence", "LICENCE", true, "MDCN, Medical and Dental Council"], ["Emergency care", "SKILL", false, "accident and emergency, A&E"]] },
  { title: "Pharmacist", needs: [["BPharm", "QUALIFICATION", true, "PharmD"], ["Licensed pharmacist", "LICENCE", true, "PCN, Pharmacy Council, Pharmacists Council"], ["Dispensing", "SKILL", true]] },
  { title: "Medical laboratory scientist", needs: [["BMLS", "QUALIFICATION", true, "Medical Laboratory Science"], ["MLSCN licence", "LICENCE", true, "MLSCN, Medical Laboratory Science Council"], ["Haematology", "SKILL", false], ["Microbiology", "SKILL", false]] },
  { title: "Front desk officer", needs: [["Customer service", "SKILL", true, "customer care, receptionist, front desk"], ["Microsoft Office", "SKILL", false, "MS Word, Excel"]] },
  { title: "Accountant", needs: [["Accounting degree", "QUALIFICATION", true, "BSc Accounting, HND Accounting, Accountancy"], ["ICAN", "LICENCE", false, "ACA, ACCA, Chartered Accountant"], ["Excel", "SKILL", true]] },
  { title: "Embryologist", needs: [["Embryology", "QUALIFICATION", true, "clinical embryology, reproductive biology"], ["ICSI", "SKILL", true], ["Vitrification", "SKILL", false, "cryopreservation"]] },
];
