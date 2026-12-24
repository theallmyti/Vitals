import { expect, test } from "vitest";
import { sendTestPush, testPushToAll } from "./fcm";

// testPushToAll sends to every user's phones, so clients must never be able to call it.
test("testPushToAll is internal; sendTestPush (own phones, session-gated) stays public", () => {
  expect((testPushToAll as any).isInternal).toBe(true);
  expect((testPushToAll as any).isPublic).toBeFalsy();
  expect((sendTestPush as any).isPublic).toBe(true);
});
