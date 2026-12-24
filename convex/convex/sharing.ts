// Device sharing by code (owner -> another account). The owner makes a code on the computer's
// page and sends it however they like; the other person types it in the app. Nothing is emailed,
// no account is looked up by email (so the server never says which emails have accounts), and
// the viewer agrees by typing the code. Viewers see live data and get alerts at the owner's
// limits; only the owner renames, unpairs or changes limits (devices.ts / dashboard.ts).
import { mutation } from "./_generated/server";
import { v, ConvexError } from "convex/values";
import { normalizeCode, requireUser, requireUserAndTouch, shareDevice } from "./model";
import { LIMITS, isLimited, recordEvent } from "./rateLimit";

// 8 symbols from 32 (no 0/O, 1/I): 2^40 codes, and wrong guesses are limited per account.
const ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ";
const CODE_LENGTH = 8;
export const SHARE_CODE_EXPIRES_MS = 24 * 60 * 60 * 1000;
export const MAX_SHARES_PER_DEVICE = 20;
const WRONG = "That code is wrong or has expired. Ask for a new one.";
const TOO_MANY_WRONG = "Too many wrong codes. Wait 10 minutes and try again.";

function newCode() {
  const bytes = new Uint8Array(CODE_LENGTH);
  crypto.getRandomValues(bytes);
  return Array.from(bytes, (b) => ALPHABET[b % ALPHABET.length]).join("");
}

/** Owner only: a new code for this computer (the previous open code stops working). */
export const createShareCode = mutation({
  args: { token: v.string(), deviceId: v.id("devices") },
  handler: async (ctx, args) => {
    const user = await requireUserAndTouch(ctx, args.token);
    const device = await ctx.db.get(args.deviceId);
    if (!device || device.userId !== user._id) {
      throw new ConvexError("Only the computer's owner can share it.");
    }
    for (const old of await ctx.db
      .query("shareInvites")
      .withIndex("by_device", (q) => q.eq("deviceId", device._id))
      .collect()) {
      await ctx.db.delete(old._id);
    }
    let code = newCode();
    // A clash with an open code is very unlikely; try again rather than share the wrong computer.
    while (await ctx.db.query("shareInvites").withIndex("by_code", (q) => q.eq("code", code)).first()) {
      code = newCode();
    }
    const expiresAt = Date.now() + SHARE_CODE_EXPIRES_MS;
    await ctx.db.insert("shareInvites", { deviceId: device._id, ownerId: user._id, code, expiresAt });
    return { code, expiresAt };
  },
});

/**
 * The other person types the code. Wrong or expired codes return { ok: false } instead of
 * throwing, so the wrong-code count is kept (a thrown error would roll it back).
 */
export const redeemShareCode = mutation({
  args: { token: v.string(), code: v.string() },
  handler: async (ctx, args) => {
    const user = await requireUser(ctx, args.token);
    const key = `wrongCode:${user._id}`;
    if (await isLimited(ctx, key, LIMITS.wrongCode)) {
      throw new ConvexError(TOO_MANY_WRONG);
    }
    const invite = await ctx.db
      .query("shareInvites")
      .withIndex("by_code", (q) => q.eq("code", normalizeCode(args.code)))
      .first();
    const device = invite && invite.expiresAt > Date.now() ? await ctx.db.get(invite.deviceId) : null;
    // The device must still belong to whoever made the code (not removed or re-paired since).
    if (!invite || !device || device.userId !== invite.ownerId) {
      await recordEvent(ctx, key);
      return { ok: false as const, error: WRONG };
    }
    if (device.userId === user._id) {
      return { ok: false as const, error: "This computer is already yours." };
    }
    const shares = await ctx.db
      .query("deviceShares")
      .withIndex("by_device", (q) => q.eq("deviceId", device._id))
      .take(MAX_SHARES_PER_DEVICE);
    const already = shares.some((s) => s.userId === user._id);
    if (!already && shares.length >= MAX_SHARES_PER_DEVICE) {
      return { ok: false as const, error: `This computer is already shared with ${MAX_SHARES_PER_DEVICE} people.` };
    }
    await shareDevice(ctx, device, user._id);
    await ctx.db.delete(invite._id); // single use
    const owner = await ctx.db.get(device.userId!);
    return { ok: true as const, deviceId: device._id, name: device.name, ownerName: owner?.name ?? null, alreadyShared: already };
  },
});
