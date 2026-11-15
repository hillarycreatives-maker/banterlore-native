#!/usr/bin/env node
/**
 * Optional Cloudflare R2 Mirror Script for BanterLore Live Emojis & Live GIFs.
 *
 * The Android app already bundles all 133 animated Live Emojis (.webp) and
 * 56 animated Live GIFs (.webp) offline under:
 *   app/src/main/assets/web/media/live-emojis/
 *   app/src/main/assets/web/media/live-gifs/
 *
 * If you also want an identical copy mirrored on Cloudflare R2 (for web browser
 * clients sharing the same bucket), run this script with a valid authenticated
 * Supabase user JWT (the r2-storage Edge Function requires a valid logged-in JWT):
 *
 *   SUPABASE_URL="https://<project-ref>.supabase.co" \
 *   SUPABASE_ANON_KEY="<anon-key>" \
 *   SUPABASE_USER_JWT="<logged-in-user-access-token>" \
 *   node scripts/sync_live_media_to_r2.mjs
 */

import fs from "node:fs";
import path from "node:path";

const SUPABASE_URL = process.env.SUPABASE_URL || "https://zeykgyomkqhzsbrqhfsu.supabase.co";
const SUPABASE_ANON_KEY = process.env.SUPABASE_ANON_KEY || "";
const SUPABASE_USER_JWT = process.env.SUPABASE_USER_JWT || "";

if (!SUPABASE_ANON_KEY || !SUPABASE_USER_JWT) {
  console.error("Missing SUPABASE_ANON_KEY or SUPABASE_USER_JWT.");
  console.error("Usage: SUPABASE_ANON_KEY=... SUPABASE_USER_JWT=... node scripts/sync_live_media_to_r2.mjs");
  process.exit(1);
}

const dirs = [
  { local: "app/src/main/assets/web/media/live-emojis", remotePrefix: "live-media/live-emojis" },
  { local: "app/src/main/assets/web/media/live-gifs", remotePrefix: "live-media/live-gifs" },
];

async function presign(key, contentType) {
  const res = await fetch(`${SUPABASE_URL}/functions/v1/r2-storage`, {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      apikey: SUPABASE_ANON_KEY,
      Authorization: `Bearer ${SUPABASE_USER_JWT}`,
    },
    body: JSON.stringify({
      action: "presign-upload",
      key,
      contentType,
      cacheControl: "public, max-age=31536000, immutable",
    }),
  });
  if (!res.ok) {
    const errText = await res.text();
    throw new Error(`presign failed (${res.status}): ${errText}`);
  }
  return res.json();
}

async function main() {
  let uploaded = 0;
  for (const { local, remotePrefix } of dirs) {
    const absDir = path.resolve(local);
    if (!fs.existsSync(absDir)) continue;
    const files = fs.readdirSync(absDir).filter((f) => f.endsWith(".webp")).sort();
    for (const file of files) {
      const key = `${remotePrefix}/${file}`;
      const buf = fs.readFileSync(path.join(absDir, file));
      const { uploadUrl, publicUrl } = await presign(key, "image/webp");
      const putRes = await fetch(uploadUrl, {
        method: "PUT",
        headers: {
          "Content-Type": "image/webp",
          "Cache-Control": "public, max-age=31536000, immutable",
        },
        body: buf,
      });
      if (!putRes.ok) {
        throw new Error(`PUT ${key} failed: ${putRes.status}`);
      }
      uploaded += 1;
      if (uploaded % 20 === 0) console.log(`Uploaded ${uploaded} files... last=${publicUrl}`);
    }
  }
  console.log(`Done. Mirrored ${uploaded} live media files to R2.`);
}

main().catch((err) => {
  console.error(err);
  process.exit(1);
});
