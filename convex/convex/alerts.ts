// Threshold alerts (FR-40–43, FR-48; tasks/todo.md Tasks 9–10).
// Evaluated on every summary the agent sends (once a minute, always, not only while someone is
// watching), so an alert fires within about a minute of the threshold being crossed.
// Thresholds come from the app's settings (devices:updateThresholds): a device's own row, then the
// account-wide row (no deviceId), then the defaults below, field by field.
// Rows are written with `pushed: false`, and dispatched asynchronously via Google FCM v1.
import { internalMutation, internalQuery, type MutationCtx, type QueryCtx } from "./_generated/server";
import { internal } from "./_generated/api";
import { v } from "convex/values";
import type { Doc, Id } from "./_generated/dataModel";
import { deviceMemberIds, OFFLINE_AFTER_MS, requireUser } from "./model";

export const DEFAULT_THRESHOLDS = { cpuTempC: 90, gpuTempC: 85, ramPct: 90 };
// Alert when a drive has less than this % free (FR-42).
export const DEFAULT_DISK_FREE_PCT = 10;
export type Thresholds = typeof DEFAULT_THRESHOLDS;

// FR-48: at most one alert per device and type every 15 minutes.
export const ALERT_COOLDOWN_MS = 15 * 60 * 1000;
// Free disk space changes slowly: a drive under its limit stays there for days, so repeating the
// alert every 15 minutes was only noise. One alert per drive per day.
export const DISK_ALERT_COOLDOWN_MS = 24 * 60 * 60 * 1000;
export const ALERT_RETENTION_MS = 7 * 24 * 60 * 60 * 1000;

export type AlertType = "cpuTemp" | "gpuTemp" | "ram";
export type Breach = { type: AlertType; value: number; threshold: number };

// The per-minute fields a summary carries (agent.ts summaryFields).
export type SummaryReadings = {
  cpuUtilAvg: number;
  cpuUtilMax: number;
  ramPctAvg: number;
  ramPctMax: number;
  cpuTempAvg?: number;
  cpuTempMax?: number;
  gpuTempMax?: number;
  gpuUtilAvg?: number;
  disks?: { name: string; freeGB: number; freePct: number }[];
};

export async function thresholdsFor(
  ctx: Pick<QueryCtx, "db">,
  userId: Id<"users">,
  deviceId: Id<"devices">,
): Promise<Thresholds> {
  const own = await ctx.db
    .query("thresholds")
    .withIndex("by_user_device", (q) => q.eq("userId", userId).eq("deviceId", deviceId))
    .first();
  const account = await ctx.db
    .query("thresholds")
    .withIndex("by_user_device", (q) => q.eq("userId", userId).eq("deviceId", undefined))
    .first();
  return {
    cpuTempC: own?.cpuTempC ?? account?.cpuTempC ?? DEFAULT_THRESHOLDS.cpuTempC,
    gpuTempC: own?.gpuTempC ?? account?.gpuTempC ?? DEFAULT_THRESHOLDS.gpuTempC,
    ramPct: own?.ramPct ?? account?.ramPct ?? DEFAULT_THRESHOLDS.ramPct,
  };
}

// Drives below their free-space limit. Limit per drive: its own row (Per Drive Settings), then
// the device's disk default, then the account's, then DEFAULT_DISK_FREE_PCT.
export async function diskBreaches(
  ctx: Pick<QueryCtx, "db">,
  userId: Id<"users">,
  deviceId: Id<"devices">,
  disks: { name: string; freePct: number }[],
): Promise<{ drive: string; value: number; threshold: number }[]> {
  if (disks.length === 0) return [];
  const own = await ctx.db
    .query("thresholds")
    .withIndex("by_user_device", (q) => q.eq("userId", userId).eq("deviceId", deviceId))
    .first();
  const account = await ctx.db
    .query("thresholds")
    .withIndex("by_user_device", (q) => q.eq("userId", userId).eq("deviceId", undefined))
    .first();
  const fallback = own?.diskFreePct ?? account?.diskFreePct ?? DEFAULT_DISK_FREE_PCT;
  const perDrive = new Map(
    (
      await ctx.db
        .query("diskThresholds")
        .withIndex("by_device", (q) => q.eq("deviceId", deviceId))
        .collect()
    ).map((r) => [r.drive, r.minFreePct]),
  );
  const out: { drive: string; value: number; threshold: number }[] = [];
  for (const d of disks) {
    const threshold = perDrive.get(d.name) ?? fallback;
    if (d.freePct < threshold) out.push({ drive: d.name, value: d.freePct, threshold });
  }
  return out;
}

// Which thresholds this minute crossed. A summary holds both the minute's average and its peak
// for most readings; which one counts decides how jumpy alerts are.
export function breaches(s: SummaryReadings, t: Thresholds): Breach[] {
  const out: Breach[] = [];
  // Temperatures use the minute's peak: heat damage happens fast, so a spike counts.
  // RAM uses the average: memory changes slowly, and a one-second peak is not worth an alert.
  if (s.cpuTempMax !== undefined && s.cpuTempMax >= t.cpuTempC) {
    out.push({ type: "cpuTemp", value: s.cpuTempMax, threshold: t.cpuTempC });
  }
  if (s.gpuTempMax !== undefined && s.gpuTempMax >= t.gpuTempC) {
    out.push({ type: "gpuTemp", value: s.gpuTempMax, threshold: t.gpuTempC });
  }
  if (s.ramPctAvg >= t.ramPct) {
    out.push({ type: "ram", value: s.ramPctAvg, threshold: t.ramPct });
  }
  return out;
}

// Store an alert for each breach, unless the same device + type alerted in the last 15 minutes.
export async function evaluateSummary(ctx: MutationCtx, device: Doc<"devices">, s: SummaryReadings) {
  if (!device.userId) return 0;
  // The owner's limits apply to everyone the computer is shared with (only the owner sets them);
  // each person keeps their own cooldown.
  const crossed = breaches(s, await thresholdsFor(ctx, device.userId, device._id));
  const drives = await diskBreaches(ctx, device.userId, device._id, s.disks ?? []);
  let raised = 0;
  for (const userId of await deviceMemberIds(ctx, device)) {
    raised += await evaluateFor(ctx, device, userId, crossed, drives);
  }
  return raised;
}

async function evaluateFor(
  ctx: MutationCtx,
  device: Doc<"devices">,
  userId: Id<"users">,
  crossed: Breach[],
  drives: { drive: string; value: number; threshold: number }[],
) {
  const now = Date.now();
  let raised = 0;
  for (const b of crossed) {
    const recent = await ctx.db
      .query("alerts")
      .withIndex("by_device_type_time", (q) =>
        q.eq("deviceId", device._id).eq("type", b.type).gt("createdAt", now - ALERT_COOLDOWN_MS),
      )
      .filter((q) => q.eq(q.field("userId"), userId))
      .first();
    if (recent) continue;
    const alertId = await ctx.db.insert("alerts", {
      userId,
      deviceId: device._id,
      type: b.type,
      value: b.value,
      threshold: b.threshold,
      createdAt: now,
      pushed: false,
    });
    await ctx.scheduler.runAfter(0, internal.fcm.dispatchAlertPush, { alertId });
    raised++;
  }

  // Disks: one alert per drive per day (DISK_ALERT_COOLDOWN_MS).
  for (const d of drives) {
    const recent = await ctx.db
      .query("alerts")
      .withIndex("by_device_type_time", (q) =>
        q.eq("deviceId", device._id).eq("type", "disk").gt("createdAt", now - DISK_ALERT_COOLDOWN_MS),
      )
      .filter((q) => q.eq(q.field("userId"), userId))
      .collect();
    if (recent.some((a) => a.drive === d.drive)) continue;
    const alertId = await ctx.db.insert("alerts", {
      userId,
      deviceId: device._id,
      type: "disk",
      value: d.value,
      threshold: d.threshold,
      drive: d.drive,
      createdAt: now,
      pushed: false,
    });
    await ctx.scheduler.runAfter(0, internal.fcm.dispatchAlertPush, { alertId });
    raised++;
  }
  return raised;
}

// --- Offline alerts (FR-44, T-31) ---------------------------------------------------------
// Every minute: computers still marked online whose last summary is older than OFFLINE_AFTER_MS
// are marked offline, and each member who has offline alerts on gets one alert + push. The next
// summary marks the computer online again (agent.ts), so there is one alert per outage.
const OFFLINE_BATCH = 100;
// Older outages are only marked offline, without an alert: on the first run after deploy, a
// computer that has been off for weeks should not wake anyone up.
const OFFLINE_ALERT_MAX_AGE_MS = 60 * 60 * 1000;

/** Offline alerts are on unless the account turned them off (Alert settings). */
export async function offlineAlertsOn(ctx: Pick<QueryCtx, "db">, userId: Id<"users">): Promise<boolean> {
  const account = await ctx.db
    .query("thresholds")
    .withIndex("by_user_device", (q) => q.eq("userId", userId).eq("deviceId", undefined))
    .first();
  return account?.offlineAlerts !== false;
}

export const checkOffline = internalMutation({
  args: {},
  handler: async (ctx) => {
    const now = Date.now();
    const stale = await ctx.db
      .query("devices")
      .withIndex("by_online_seen", (q) => q.eq("online", true).lt("lastSeenAt", now - OFFLINE_AFTER_MS))
      .take(OFFLINE_BATCH);
    let raised = 0;
    for (const device of stale) {
      await ctx.db.patch(device._id, { online: false });
      if (device.isFake || now - device.lastSeenAt > OFFLINE_ALERT_MAX_AGE_MS) continue;
      // An owner who turned them off (say, for a laptop that sleeps) turns them off for everyone
      // it's shared with too; each viewer can also turn them off for themselves.
      if (!device.userId || !(await offlineAlertsOn(ctx, device.userId))) continue;
      for (const userId of await deviceMemberIds(ctx, device)) {
        if (userId !== device.userId && !(await offlineAlertsOn(ctx, userId))) continue;
        const alertId = await ctx.db.insert("alerts", {
          userId,
          deviceId: device._id,
          type: "offline",
          // Minutes since the last summary, for the message.
          value: Math.round((now - device.lastSeenAt) / 60_000),
          createdAt: now,
          pushed: false,
        });
        await ctx.scheduler.runAfter(0, internal.fcm.dispatchAlertPush, { alertId });
        raised++;
      }
    }
    return { checked: stale.length, raised };
  },
});

export const getAlertPushDetails = internalQuery({
  args: { alertId: v.id("alerts") },
  handler: async (ctx, args) => {
    const alert = await ctx.db.get(args.alertId);
    if (!alert) return null;
    const device = await ctx.db.get(alert.deviceId);
    const tokens = await ctx.db
      .query("pushTokens")
      .withIndex("by_user", (q) => q.eq("userId", alert.userId))
      .collect();
    return {
      alert,
      deviceName: device?.name ?? "PC",
      // Shared with this person: the limits are the owner's, so the text can't say "your limit".
      shared: device?.userId !== undefined && device.userId !== alert.userId,
      tokens: tokens.map((t) => t.fcmToken),
    };
  },
});

export const getUserPushTokens = internalQuery({
  args: { sessionToken: v.string() },
  handler: async (ctx, args) => {
    const user = await requireUser(ctx, args.sessionToken);
    const tokens = await ctx.db
      .query("pushTokens")
      .withIndex("by_user", (q) => q.eq("userId", user._id))
      .collect();
    return {
      userId: user._id,
      tokens: tokens.map((t) => t.fcmToken),
    };
  },
});

export const getAllPushTokens = internalQuery({
  args: {},
  handler: async (ctx) => {
    const tokens = await ctx.db.query("pushTokens").collect();
    return tokens.map((t) => ({ userId: t.userId, fcmToken: t.fcmToken, phoneModel: t.phoneModel }));
  },
});

export const markAlertPushed = internalMutation({
  args: { alertId: v.id("alerts") },
  handler: async (ctx, args) => {
    await ctx.db.patch(args.alertId, { pushed: true });
  },
});

export const removeInvalidPushToken = internalMutation({
  args: { fcmToken: v.string() },
  handler: async (ctx, args) => {
    const row = await ctx.db
      .query("pushTokens")
      .withIndex("by_token", (q) => q.eq("fcmToken", args.fcmToken))
      .first();
    if (row) {
      await ctx.db.delete(row._id);
    }
  },
});


