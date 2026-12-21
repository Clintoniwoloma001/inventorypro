import * as alarm from "./alarm";

describe("alarm", () => {
  beforeEach(() => {
    localStorage.clear();
    alarm.resetAlarms();
  });

  it("keeps critical and warning alerts ringing until acknowledged; others ring once", () => {
    alarm.raise([
      { id: 1, severity: "INFO", title: "Sale" },
      { id: 2, severity: "WARNING", title: "Low stock" },
      { id: 3, severity: "CRITICAL", title: "Out of stock" },
    ]);
    expect(alarm.alarmSnapshot().items.map((i) => i.id)).toEqual([3, 2]);
    alarm.acknowledge([3]);
    expect(alarm.alarmSnapshot().items.map((i) => i.id)).toEqual([2]);
    alarm.acknowledge();
    expect(alarm.alarmSnapshot().items).toEqual([]);
  });

  it("does not raise the same alert twice unless the server sends a reminder", () => {
    alarm.raise([{ id: 5, severity: "CRITICAL", title: "Out of stock" }]);
    alarm.acknowledge([5]);
    alarm.raise([{ id: 5, severity: "CRITICAL", title: "Out of stock" }]);
    expect(alarm.alarmSnapshot().items).toEqual([]);
    alarm.raise([{ id: 5, severity: "CRITICAL", title: "Out of stock" }], true);
    expect(alarm.alarmSnapshot().items.map((i) => i.id)).toEqual([5]);
  });

  it("respects the device settings", () => {
    alarm.saveAlarmSettings({ ...alarm.loadAlarmSettings(), level: "critical" });
    alarm.raise([{ id: 7, severity: "WARNING", title: "Low stock" }]);
    expect(alarm.alarmSnapshot().items).toEqual([]);
    alarm.saveAlarmSettings({ ...alarm.loadAlarmSettings(), level: "all", repeat: false });
    alarm.raise([{ id: 8, severity: "CRITICAL", title: "Out of stock" }]);
    expect(alarm.alarmSnapshot().items).toEqual([]);
  });

  it("snoozing keeps the alert on screen", () => {
    alarm.raise([{ id: 9, severity: "CRITICAL", title: "Out of stock" }]);
    alarm.snooze(5);
    const s = alarm.alarmSnapshot();
    expect(s.items.map((i) => i.id)).toEqual([9]);
    expect(s.snoozedUntil).toBeGreaterThan(Date.now());
  });
});
