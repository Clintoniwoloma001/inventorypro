import { describe, expect, it } from "vitest";
import { fromHeadings, guessColumns, suggestRole, toPeople } from "./staffList";

describe("a list of staff", () => {
  it("finds the headings under a title and reads each person", () => {
    const rows = fromHeadings([["GENERAL HOSPITAL"], ["S/N", "Surname", "First Name", "Designation", "Sex", "Date of Employment", "Salary"], ["1", "Obi", "Ada", "Staff Nurse", "F", "03/02/2024", "1"], ["2", "Eze", "Ben", "Porter", "?", "2019", "1"], ["3", "", "", "Cook", "", "", ""]]);
    const map = guessColumns(rows[0]);
    expect(map).toEqual(["", "lastName", "firstName", "jobTitle", "gender", "hiredOn", ""]);
    const r = toPeople(rows, map);
    expect(r.people[0]).toMatchObject({ fullName: "Ada Obi", jobTitle: "Staff Nurse", gender: "FEMALE", hiredOn: "2024-02-03" });
    expect(r.people[1]).toMatchObject({ fullName: "Ben Eze", gender: null, hiredOn: null });
    expect(r.unsure).toHaveLength(2);
    expect(r.nameless).toBe(1);
  });

  it("suggests a role from the job, and never clinical access for helpers", () => {
    expect(["Senior Nursing Officer", "Medical Officer", "Nurse Assistant", "Lab Scientist", "Head of Laboratory", "Midwife", "Hospital Administrator", null].map(suggestRole)).toEqual(["NURSE", "DOCTOR", "HOSPITAL_EMPLOYEE", "LAB_SCIENTIST", "LAB_SUPERVISOR", "MIDWIFE", "HOSPITAL_EMPLOYEE", "HOSPITAL_EMPLOYEE"]);
  });
});
