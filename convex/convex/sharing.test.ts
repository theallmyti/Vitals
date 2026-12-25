/// <reference types="vite/client" />
import { convexTest } from "convex-test";
import { afterEach, beforeEach, expect, test, vi } from "vitest";
import { api, internal } from "./_generated/api";
import schema from "./schema";
import { Id } from "./_generated/dataModel";

const modules = import.meta.glob("./**/*.ts");
const HASH = "c".repeat(64);

beforeEach(() => {
  vi.useFakeTimers();
  vi.setSystemTime(new Date("2026-12-20T10:00:00Z"));
});
afterEach(() => vi.useRealTimers());

async function setup() {
  const t = convexTest(schema, modules);
  const signUp = async (email: string) =>
    (await t.action(api.auth.signUp, { turnstileToken: "test-token", email, password: "password one" })).token;
  const owner = await signUp("owner@example.com");
  const viewer = await signUp("viewer@example.com");
  const { code } = await t.mutation(api.pairing.start, { secretHash: HASH, name: "Gaming PC", os: "windows" });
  const { deviceId } = (await t.mutation(api.dashboard.confirmPairing, { token: owner, code }))!;
  return { t, owner, viewer, deviceId: deviceId as Id<"devices"> };
}

const HOT = { cpuUtilAvg: 50, cpuUtilMax: 80, ramPctAvg: 40, ramPctMax: 45, cpuTempAvg: 80, cpuTempMax: 82 };

test("share code: owner makes it, another account redeems it once, then sees the computer", async () => {
  const { t, owner, viewer, deviceId } = await setup();
  await expect(t.mutation(api.sharing.createShareCode, { token: viewer, deviceId })).rejects.toThrow(/owner/);

  const { code, expiresAt } = await t.mutation(api.sharing.createShareCode, { token: owner, deviceId });
  expect(code).toMatch(/^[2-9A-HJ-NP-Z]{8}$/);
  expect(Math.abs(expiresAt - Date.now() - 24 * 60 * 60 * 1000)).toBeLessThan(1000);

  // The owner's own code is refused; typing it with spaces and lower case works for the viewer.
  expect(await t.mutation(api.sharing.redeemShareCode, { token: owner, code })).toMatchObject({ ok: false, error: /already yours/ });
  const spaced = `${code.slice(0, 4).toLowerCase()} ${code.slice(4)}`;
  expect(await t.mutation(api.sharing.redeemShareCode, { token: viewer, code: spaced })).toMatchObject({
    ok: true, deviceId, name: "Gaming PC", alreadyShared: false,
  });
  const seen = await t.query(api.dashboard.overview, { token: viewer });
  expect(seen.devices).toEqual([expect.objectContaining({ id: deviceId, shared: true })]);
  expect(await t.query(api.devices.getDeviceShares, { token: owner, deviceId })).toHaveLength(1);

  // Single use.
  const third = (await t.action(api.auth.signUp, { turnstileToken: "test-token", email: "third@example.com", password: "password one" })).token;
  expect(await t.mutation(api.sharing.redeemShareCode, { token: third, code })).toMatchObject({ ok: false });
});

test("share code: expires after 24 h, a new code replaces the old one, wrong guesses are limited", async () => {
  const { t, owner, viewer, deviceId } = await setup();
  const first = await t.mutation(api.sharing.createShareCode, { token: owner, deviceId });
  const second = await t.mutation(api.sharing.createShareCode, { token: owner, deviceId });
  expect(await t.mutation(api.sharing.redeemShareCode, { token: viewer, code: first.code })).toMatchObject({ ok: false });
  vi.advanceTimersByTime(24 * 60 * 60 * 1000 + 1);
  expect(await t.mutation(api.sharing.redeemShareCode, { token: viewer, code: second.code })).toMatchObject({ ok: false });

  // Wrong codes are counted even though they don't throw (one so far in this 10-minute window):
  // after 10, every try is refused.
  let refusedAt = 0;
  for (let i = 1; i <= 12 && !refusedAt; i++) {
    try {
      await t.mutation(api.sharing.redeemShareCode, { token: viewer, code: "ZZZZZZZZ" });
    } catch (e) {
      expect(String(e)).toMatch(/Too many/);
      refusedAt = i;
    }
  }
  expect(refusedAt).toBe(10);

  // Expired codes are removed by the daily cleanup.
  await t.mutation(internal.cleanup.deleteExpired, {});
  expect(await t.run((ctx) => ctx.db.query("shareInvites").collect())).toHaveLength(0);
});

test("share code: removing the computer deletes its open codes; a code for a removed computer fails", async () => {
  const { t, owner, viewer, deviceId } = await setup();
  const { code } = await t.mutation(api.sharing.createShareCode, { token: owner, deviceId });
  await t.mutation(api.dashboard.removeDevice, { token: owner, deviceId });
  expect(await t.run((ctx) => ctx.db.query("shareInvites").collect())).toHaveLength(0);
  expect(await t.mutation(api.sharing.redeemShareCode, { token: viewer, code })).toMatchObject({ ok: false });
});

test("viewer: can't change limits, rename or unpair; sees the owner's limits; 'remove' only leaves", async () => {
  const { t, owner, viewer, deviceId } = await setup();
  const { code } = await t.mutation(api.sharing.createShareCode, { token: owner, deviceId });
  await t.mutation(api.sharing.redeemShareCode, { token: viewer, code });
  await t.mutation(api.devices.updateThresholds, { token: owner, deviceId, cpuTempC: 70, diskFreePct: 20 });
  await t.mutation(api.devices.setDiskThreshold, { token: owner, deviceId, drive: "C:\\", minFreePct: 25 });

  await expect(t.mutation(api.devices.updateThresholds, { token: viewer, deviceId, cpuTempC: 99 })).rejects.toThrow(/owner/);
  await expect(t.mutation(api.devices.resetDeviceThresholds, { token: viewer, deviceId })).rejects.toThrow(/owner/);
  await expect(t.mutation(api.devices.setDiskThreshold, { token: viewer, deviceId, drive: "C:\\", minFreePct: 30 })).rejects.toThrow();
  await expect(t.mutation(api.dashboard.renameDevice, { token: viewer, deviceId, name: "Mine now" })).rejects.toThrow();
  await expect(t.mutation(api.devices.updateDeviceName, { token: viewer, deviceId, name: "Mine now" })).rejects.toThrow();
  await expect(t.query(api.devices.getDeviceShares, { token: viewer, deviceId })).rejects.toThrow();
  await expect(t.mutation(api.sharing.createShareCode, { token: viewer, deviceId })).rejects.toThrow();
  // Per-drive limits belong to the computer, so the viewer sees the owner's.
  expect(await t.query(api.devices.getDiskThresholds, { token: viewer, deviceId })).toEqual([{ drive: "C:\\", minFreePct: 25 }]);
  // The viewer's account-wide limits are theirs to change.
  await t.mutation(api.devices.updateThresholds, { token: viewer, cpuTempC: 95 });

  expect(await t.query(api.devices.getThresholds, { token: viewer, deviceId })).toMatchObject({
    cpuTempC: 70, gpuTempC: 85, ramPct: 90, diskFreePct: 20, isCustom: true, readOnly: true,
  });

  await t.mutation(api.dashboard.removeDevice, { token: viewer, deviceId });
  expect((await t.query(api.dashboard.overview, { token: viewer })).devices).toHaveLength(0);
  expect((await t.query(api.dashboard.overview, { token: owner })).devices).toHaveLength(1);
});

test("viewer gets alerts at the owner's limits (not their own), each with their own cooldown", async () => {
  const { t, owner, viewer, deviceId } = await setup();
  const { code } = await t.mutation(api.sharing.createShareCode, { token: owner, deviceId });
  await t.mutation(api.sharing.redeemShareCode, { token: viewer, code });
  await t.mutation(api.devices.updateThresholds, { token: owner, deviceId, cpuTempC: 75 });
  // A viewer's own limit (high, or a stale custom row from before) is ignored for this computer.
  await t.mutation(api.devices.updateThresholds, { token: viewer, cpuTempC: 99 });
  await t.run(async (ctx) => {
    const v = (await ctx.db.query("users").collect()).find((u) => u.email === "viewer@example.com")!;
    await ctx.db.insert("thresholds", { userId: v._id, deviceId, cpuTempC: 99 });
  });

  await t.mutation(api.agent.pushSummary, { secretHash: HASH, minuteTs: 0, ...HOT });
  for (const token of [owner, viewer]) {
    const alerts = await t.query(api.devices.getMyAlerts, { token });
    expect(alerts).toEqual([expect.objectContaining({ type: "cpuTemp", threshold: 75, value: 82 })]);
  }

  // Revoked: no more alerts for the viewer; the owner still gets them.
  const viewerId = (await t.query(api.devices.getDeviceShares, { token: owner, deviceId }))[0].userId;
  await t.mutation(api.devices.removeDeviceShare, { token: owner, deviceId, userId: viewerId });
  vi.advanceTimersByTime(16 * 60_000);
  await t.mutation(api.agent.pushSummary, { secretHash: HASH, minuteTs: 0, ...HOT });
  expect(await t.query(api.devices.getMyAlerts, { token: viewer })).toHaveLength(0);
  expect(await t.query(api.devices.getMyAlerts, { token: owner })).toHaveLength(2);
});

test("offline alerts on a shared computer: the owner's switch off silences everyone; a viewer can opt out alone", async () => {
  const { t, owner, viewer, deviceId } = await setup();
  const { code } = await t.mutation(api.sharing.createShareCode, { token: owner, deviceId });
  await t.mutation(api.sharing.redeemShareCode, { token: viewer, code });
  const offline = async (token: string) => (await t.query(api.devices.getMyAlerts, { token })).filter((a) => a.type === "offline").length;

  await t.mutation(api.agent.pushSummary, { secretHash: HASH, minuteTs: 0, ...HOT });
  await t.mutation(api.devices.updateThresholds, { token: viewer, offlineAlerts: false });
  vi.advanceTimersByTime(4 * 60_000);
  await t.mutation(internal.alerts.checkOffline, {});
  expect([await offline(owner), await offline(viewer)]).toEqual([1, 0]);

  await t.mutation(api.devices.updateThresholds, { token: viewer, offlineAlerts: true });
  await t.mutation(api.devices.updateThresholds, { token: owner, offlineAlerts: false });
  await t.mutation(api.agent.pushSummary, { secretHash: HASH, minuteTs: 0, ...HOT });
  vi.advanceTimersByTime(4 * 60_000);
  await t.mutation(internal.alerts.checkOffline, {});
  expect([await offline(owner), await offline(viewer)]).toEqual([1, 0]);
});

test("push text: 'your limit' for the owner, 'the limit' for someone it's shared with", async () => {
  const { t, owner, viewer, deviceId } = await setup();
  const { code } = await t.mutation(api.sharing.createShareCode, { token: owner, deviceId });
  await t.mutation(api.sharing.redeemShareCode, { token: viewer, code });
  await t.mutation(api.agent.pushSummary, { secretHash: HASH, minuteTs: 0, ...HOT, cpuTempMax: 95 });
  const alerts = await t.run((ctx) => ctx.db.query("alerts").collect());
  const details = await Promise.all(alerts.map((a) => t.query(internal.alerts.getAlertPushDetails, { alertId: a._id })));
  expect(details.map((d) => d!.shared).sort()).toEqual([false, true]);
});
