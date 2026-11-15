import { assertEquals } from "https://deno.land/std@0.177.0/testing/asserts.ts";
import { createClient } from "https://esm.sh/@supabase/supabase-js@2.45.4";

const SUPABASE_URL = Deno.env.get("SUPABASE_URL") || "";
const SUPABASE_ANON_KEY = Deno.env.get("SUPABASE_ANON_KEY") || "";
const SUPABASE_SERVICE_ROLE_KEY = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") || "";

const USER_A_TOKEN = Deno.env.get("TEST_USER_A_JWT") || "";
const USER_A_ID = Deno.env.get("TEST_USER_A_ID") || "";
const USER_B_ID = Deno.env.get("TEST_USER_B_ID") || "";
const USER_C_TOKEN = Deno.env.get("TEST_USER_C_JWT") || ""; // Non-participant / non-admin
const MOD_TOKEN = Deno.env.get("TEST_MODERATOR_JWT") || "";
const ADMIN_TOKEN = Deno.env.get("TEST_ADMIN_JWT") || "";

const HAVE_ENV = Boolean(
  SUPABASE_URL &&
    SUPABASE_ANON_KEY &&
    SUPABASE_SERVICE_ROLE_KEY &&
    USER_A_TOKEN &&
    USER_A_ID &&
    USER_B_ID &&
    USER_C_TOKEN
);

async function callFunction(name: string, token: string | null, body: Record<string, unknown>) {
  const headers: Record<string, string> = {
    "Content-Type": "application/json",
    apikey: SUPABASE_ANON_KEY,
  };
  if (token) headers.Authorization = `Bearer ${token}`;

  const res = await fetch(`${SUPABASE_URL}/functions/v1/${name}`, {
    method: "POST",
    headers,
    body: JSON.stringify(body),
  });
  const json = await res.json().catch(() => ({}));
  return { status: res.status, json };
}

Deno.test({
  name: "send-notification rejects unauthenticated and arbitrary spoofed notifications",
  ignore: !HAVE_ENV,
  fn: async () => {
    const unauth = await callFunction("send-notification", null, {
      title: "Fake",
      message: "Unauthorized",
      eventType: "direct_message",
      targetUserIds: [USER_B_ID],
    });
    assertEquals(unauth.status, 401);

    // Ordinary user trying to send without an eventType
    const noEvent = await callFunction("send-notification", USER_A_TOKEN, {
      title: "Arbitrary",
      message: "Spoof",
      targetUserIds: [USER_B_ID],
    });
    assertEquals(noEvent.status, 400);

    // Ordinary user trying to claim a DM notification without a backing direct_messages row
    const fakeDm = await callFunction("send-notification", USER_C_TOKEN, {
      title: "Fake DM",
      message: "Never happened",
      eventType: "direct_message",
      eventId: crypto.randomUUID(),
      targetUserIds: [USER_B_ID],
      actionUrl: `/messages/${USER_A_ID}`,
    });
    assertEquals(fakeDm.status, 403);

    // Ordinary user trying to use external or javascript: actionUrl
    const badUrl = await callFunction("send-notification", USER_A_TOKEN, {
      title: "Phishing",
      message: "Click",
      eventType: "direct_message",
      targetUserIds: [USER_B_ID],
      actionUrl: "https://evil.example.com/steal",
    });
    assertEquals(badUrl.status, 400);
  },
});

Deno.test({
  name: "send-notification blocks ordinary users & moderators from platform broadcasts",
  ignore: !HAVE_ENV,
  fn: async () => {
    const userBroadcast = await callFunction("send-notification", USER_A_TOKEN, {
      title: "User Broadcast",
      message: "Spam everyone",
      targetType: "all",
      eventType: "admin_broadcast",
      actionUrl: "/notifications",
    });
    assertEquals(userBroadcast.status, 403);

    if (MOD_TOKEN) {
      const modBroadcast = await callFunction("send-notification", MOD_TOKEN, {
        title: "Moderator Broadcast",
        message: "Should be blocked",
        targetType: "all",
        eventType: "admin_broadcast",
        actionUrl: "/notifications",
      });
      assertEquals(modBroadcast.status, 403);
    }

    if (ADMIN_TOKEN) {
      const adminOk = await callFunction("send-notification", ADMIN_TOKEN, {
        title: "Maintenance Notice",
        message: "Scheduled maintenance tonight",
        targetType: "specific",
        eventType: "admin_announcement",
        targetUserIds: [USER_B_ID],
        actionUrl: "/notifications",
        dedupeKey: `test-admin-${Date.now()}`,
      });
      assertEquals(adminOk.status, 200);
      assertEquals(adminOk.json.success, true);
    }
  },
});

Deno.test({
  name: "chat-attachment-url enforces path validation and exact participant ownership",
  ignore: !HAVE_ENV,
  fn: async () => {
    const admin = createClient(SUPABASE_URL, SUPABASE_SERVICE_ROLE_KEY);
    const testPath = `voice/${USER_A_ID}/security-test-${Date.now()}.webm`;

    // Upload private file + create canonical attachment & DM record
    await admin.storage.from("chat-attachments").upload(testPath, new Blob(["audio-bytes"]), {
      contentType: "audio/webm",
      upsert: true,
    });
    const { data: dmRow } = await admin
      .from("direct_messages")
      .insert({
        sender_id: USER_A_ID,
        receiver_id: USER_B_ID,
        message: "",
        attachment_path: testPath,
        media_url: `chat-attachment://${testPath}`,
        media_type: "voice_note",
      })
      .select("id")
      .single();

    await admin.from("chat_attachments").upsert({
      bucket_id: "chat-attachments",
      object_path: testPath,
      message_id: dmRow?.id,
      uploader_id: USER_A_ID,
      sender_id: USER_A_ID,
      receiver_id: USER_B_ID,
      media_type: "voice_note",
    });

    try {
      // Path traversal must fail
      const traversal = await callFunction("chat-attachment-url", USER_A_TOKEN, {
        path: "../other-user/secret.png",
      });
      assertEquals(traversal.status, 400);

      // Excessive TTL must fail
      const longTtl = await callFunction("chat-attachment-url", USER_A_TOKEN, {
        path: testPath,
        expiresIn: 86400,
      });
      assertEquals(longTtl.status, 400);

      // Outsider User C (even knowing exact path) MUST get 403
      const outsider = await callFunction("chat-attachment-url", USER_C_TOKEN, {
        path: testPath,
        expiresIn: 120,
      });
      assertEquals(outsider.status, 403);

      // Sender User A MUST receive short-lived signed URL
      const participant = await callFunction("chat-attachment-url", USER_A_TOKEN, {
        path: testPath,
        expiresIn: 120,
      });
      assertEquals(participant.status, 200);
      assertEquals(typeof participant.json.signedUrl, "string");
    } finally {
      if (dmRow?.id) await admin.from("direct_messages").delete().eq("id", dmRow.id);
      await admin.from("chat_attachments").delete().eq("object_path", testPath);
      await admin.storage.from("chat-attachments").remove([testPath]);
    }
  },
});
