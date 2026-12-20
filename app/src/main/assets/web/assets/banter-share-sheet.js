import { r as React } from "./vendor-lucide-DK1Ma6XY.js";
import { r as ReactDOM } from "./vendor-recharts-DYZCVu2z.js";

const h = React.createElement;
const COOLDOWN_PREFIX = "banterlore_share_cooldown_v1_";
const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const FAKE_ID_PREFIX_RE = /^(creator-|demo-|fake-|seed-|bot-|mock-|test-|system-)/i;
const FAKE_DISPLAY_NAMES = new Set([
  "user",
  "users",
  "@user",
  "@users",
  "alex rivers",
  "samantha rae",
  "david kim",
  "banterlore member",
  "test user",
  "demo user",
  "fake user",
  "seed user",
  "sample user",
  "anonymous",
  "guest"
]);
const FAKE_HANDLES = new Set([
  "user",
  "users",
  "banteruser",
  "alexrivers",
  "samantharae",
  "davidkim",
  "testuser",
  "demouser",
  "fakeuser",
  "seeduser",
  "sampleuser"
]);
const FUNNY_COOLDOWN_MESSAGES = [
  "Cool down mate, not yet",
  "Ooh! You don't want to cool down",
  "Whoa there speedster! Take a breather, cool down first",
  "Ooh, unstoppable energy! Still cooling down mate — hold on",
  "Easy on that Banter button! Give it a brief rest",
  "Your fingers are too fast for us! Patience mate, almost ready"
];

function isRealProfile(p, myIdSet, burnedSet, isHiddenUser) {
  if (!p || !p.user_id) return false;
  const uid = String(p.user_id).trim();
  if (!uid || !UUID_RE.test(uid) || FAKE_ID_PREFIX_RE.test(uid)) return false;
  if (myIdSet && myIdSet.has(uid)) return false;
  if (burnedSet && burnedSet.has(uid)) return false;
  if (p.is_public === false || p.is_synthetic === true || p.is_fake === true || p.is_bot === true) return false;
  if (typeof isHiddenUser === "function" && isHiddenUser(uid, p.email, p.username)) return false;
  const rawUn = p.username ? String(p.username).trim().replace(/^@+/, "") : "";
  if (!rawUn) return false;
  const unLower = rawUn.toLowerCase();
  if (FAKE_HANDLES.has(unLower)) return false;
  const rawDn = p.display_name ? String(p.display_name).trim() : "";
  const dnLower = rawDn.toLowerCase();
  if (rawDn && FAKE_DISPLAY_NAMES.has(dnLower) && !["user", "users", "@user", "@users", "anonymous", "banterlore member"].includes(dnLower)) return false;
  return true;
}

function stopAllPlayingMedia(onSilenceAll) {
  try {
    if (typeof onSilenceAll === "function") onSilenceAll();
  } catch {}
  try {
    document.querySelectorAll("video, audio").forEach((el) => {
      try {
        el.pause();
      } catch {}
    });
  } catch {}
  try {
    window.dispatchEvent(new CustomEvent("banterlore-pause-all"));
    window.dispatchEvent(new CustomEvent("banterlore-pause-all-media"));
    window.dispatchEvent(new CustomEvent("banterlore-stop-all-media"));
    window.dispatchEvent(new CustomEvent("banterlore-pause-media"));
  } catch {}
}

function isUserOnline(presence) {
  if (!presence || presence.show_online === false || !presence.last_seen_at) return false;
  const ts = Date.parse(presence.last_seen_at);
  return Number.isFinite(ts) && (Date.now() - ts) < 90000;
}

function normalizeHandle(p) {
  const raw = (p && p.username) ? String(p.username).trim().replace(/^@+/, "") : "";
  return raw ? "@" + raw : "";
}

function getAppGlyph(key) {
  switch (key) {
    case "wa-status": return "Status";
    case "whatsapp": return "WA";
    case "fb-feed": return "f";
    case "fb-story": return "fS";
    case "fb-msg": return "M";
    case "ig-feed": return "IG";
    case "ig-dm": return "DM";
    case "ig-story": return "iS";
    case "tiktok": return "TT";
    case "tiktok-msg": return "TM";
    case "x": return "X";
    case "snap": return "S";
    case "telegram": return "T";
    default: return "•";
  }
}

function readCooldownState(uid) {
  if (!uid) return { recentTs: [], cooldownUntil: 0, streak: 0, cdTaps: 0, lastCooldownAt: 0 };
  try {
    const raw = localStorage.getItem(COOLDOWN_PREFIX + uid);
    if (!raw) return { recentTs: [], cooldownUntil: 0, streak: 0, cdTaps: 0, lastCooldownAt: 0 };
    const parsed = JSON.parse(raw);
    return {
      recentTs: Array.isArray(parsed.recentTs) ? parsed.recentTs : [],
      cooldownUntil: Number(parsed.cooldownUntil) || 0,
      streak: Number(parsed.streak) || 0,
      cdTaps: Number(parsed.cdTaps) || 0,
      lastCooldownAt: Number(parsed.lastCooldownAt) || 0
    };
  } catch {
    return { recentTs: [], cooldownUntil: 0, streak: 0, cdTaps: 0, lastCooldownAt: 0 };
  }
}

function saveCooldownState(uid, state) {
  if (!uid) return;
  try {
    localStorage.setItem(COOLDOWN_PREFIX + uid, JSON.stringify(state));
  } catch {}
}

async function sendDmRowSafe(sb, raw) {
  const baseMsg = raw.message || "";
  const tryInsertPair = async (sId, rId) => {
    const payload = {
      sender_id: sId,
      receiver_id: rId,
      recipient_id: rId,
      message: baseMsg
    };
    let r = await sb.from("direct_messages").insert(payload).select().single();
    if (r.error) {
      const m = String(r.error.message || "").toLowerCase();
      if (m.includes("recipient_id") && (m.includes("column") || r.error.code === "PGRST204")) {
        const noRecip = { sender_id: sId, receiver_id: rId, message: baseMsg };
        r = await sb.from("direct_messages").insert(noRecip).select().single();
      }
    }
    if (r.error) {
      const m = String(r.error.message || "").toLowerCase();
      if (m.includes("row-level security") || r.error.code === "42501" || r.error.code === "PGRST116") {
        const plain = await sb.from("direct_messages").insert({
          sender_id: sId,
          receiver_id: rId,
          recipient_id: rId,
          message: baseMsg
        });
        if (!plain.error) {
          return { data: { id: "sent-" + Date.now(), sender_id: sId, receiver_id: rId, message: baseMsg }, error: null };
        }
      }
    }
    return r;
  };

  let res = await tryInsertPair(raw.sender_id, raw.receiver_id);
  if (!res.error) return res;

  const senderCandidates = new Set([raw.sender_id].filter(Boolean));
  const recvCandidates = new Set([raw.receiver_id].filter(Boolean));

  try {
    const { data: sp } = await sb
      .from("profiles")
      .select("id, user_id")
      .or("user_id.eq." + raw.sender_id + ",id.eq." + raw.sender_id)
      .maybeSingle();
    if (sp) {
      if (sp.id) senderCandidates.add(sp.id);
      if (sp.user_id) senderCandidates.add(sp.user_id);
    }
  } catch {}

  try {
    if (typeof window !== "undefined" && typeof window.__banterLoreResolveProfileId === "function") {
      const sPid = await window.__banterLoreResolveProfileId(raw.sender_id);
      if (sPid) senderCandidates.add(sPid);
    }
  } catch {}

  try {
    const { data: rp } = await sb
      .from("profiles")
      .select("id, user_id")
      .or("user_id.eq." + raw.receiver_id + ",id.eq." + raw.receiver_id)
      .maybeSingle();
    if (rp) {
      if (rp.id) recvCandidates.add(rp.id);
      if (rp.user_id) recvCandidates.add(rp.user_id);
    }
  } catch {}

  try {
    if (typeof window !== "undefined" && typeof window.__banterLoreResolveProfileId === "function") {
      const rPid = await window.__banterLoreResolveProfileId(raw.receiver_id);
      if (rPid) recvCandidates.add(rPid);
    }
  } catch {}

  for (const sId of senderCandidates) {
    for (const rId of recvCandidates) {
      if (sId === raw.sender_id && rId === raw.receiver_id) continue;
      res = await tryInsertPair(sId, rId);
      if (!res.error) return res;
    }
  }
  return res;
}

function SvgArrowLeft() {
  return h(
    "svg",
    { width: 20, height: 20, viewBox: "0 0 24 24", fill: "none", stroke: "currentColor", strokeWidth: 2.3, strokeLinecap: "round", strokeLinejoin: "round" },
    h("path", { d: "M19 12H5" }),
    h("path", { d: "M12 19l-7-7 7-7" })
  );
}

function SvgDownload() {
  return h(
    "svg",
    { width: 20, height: 20, viewBox: "0 0 24 24", fill: "none", stroke: "currentColor", strokeWidth: 2.2, strokeLinecap: "round", strokeLinejoin: "round" },
    h("path", { d: "M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4" }),
    h("polyline", { points: "7 10 12 15 17 10" }),
    h("line", { x1: 12, y1: 15, x2: 12, y2: 3 })
  );
}

function SvgLink() {
  return h(
    "svg",
    { width: 19, height: 19, viewBox: "0 0 24 24", fill: "none", stroke: "currentColor", strokeWidth: 2.2, strokeLinecap: "round", strokeLinejoin: "round" },
    h("path", { d: "M10 13a5 5 0 0 0 7.54.54l3-3a5 5 0 0 0-7.07-7.07l-1.72 1.71" }),
    h("path", { d: "M14 11a5 5 0 0 0-7.54-.54l-3 3a5 5 0 0 0 7.07 7.07l1.71-1.71" })
  );
}

function SvgCheck() {
  return h(
    "svg",
    { width: 19, height: 19, viewBox: "0 0 24 24", fill: "none", stroke: "currentColor", strokeWidth: 2.5, strokeLinecap: "round", strokeLinejoin: "round" },
    h("polyline", { points: "20 6 9 17 4 12" })
  );
}


function SvgSearch() {
  return h(
    "svg",
    { width: 16, height: 16, viewBox: "0 0 24 24", fill: "none", stroke: "currentColor", strokeWidth: 2.2, strokeLinecap: "round", strokeLinejoin: "round" },
    h("circle", { cx: 11, cy: 11, r: 8 }),
    h("line", { x1: 21, y1: 21, x2: 16.65, y2: 16.65 })
  );
}

function SvgClose() {
  return h(
    "svg",
    { width: 15, height: 15, viewBox: "0 0 24 24", fill: "none", stroke: "currentColor", strokeWidth: 2.4, strokeLinecap: "round", strokeLinejoin: "round" },
    h("line", { x1: 18, y1: 6, x2: 6, y2: 18 }),
    h("line", { x1: 6, y1: 6, x2: 18, y2: 18 })
  );
}

function SvgSpinner({ size = 16, className = "" }) {
  return h(
    "svg",
    {
      width: size,
      height: size,
      viewBox: "0 0 24 24",
      fill: "none",
      stroke: "currentColor",
      strokeWidth: 2.5,
      strokeLinecap: "round",
      className: "animate-spin " + className
    },
    h("path", { d: "M21 12a9 9 0 1 1-6.219-8.56" })
  );
}

function SvgLock() {
  return h(
    "svg",
    { width: 18, height: 18, viewBox: "0 0 24 24", fill: "none", stroke: "currentColor", strokeWidth: 2.2, strokeLinecap: "round", strokeLinejoin: "round" },
    h("rect", { x: 3, y: 11, width: 18, height: 11, rx: 2, ry: 2 }),
    h("path", { d: "M7 11V7a5 5 0 0 1 10 0v4" })
  );
}

function SvgStoryIcon() {
  return h(
    "svg",
    { width: 20, height: 20, viewBox: "0 0 24 24", fill: "none", stroke: "currentColor", strokeWidth: 2.2, strokeLinecap: "round", strokeLinejoin: "round" },
    h("circle", { cx: 12, cy: 12, r: 9, strokeDasharray: "4 3" }),
    h("circle", { cx: 12, cy: 12, r: 4.5 })
  );
}

function SvgMessageIcon() {
  return h(
    "svg",
    { width: 20, height: 20, viewBox: "0 0 24 24", fill: "none", stroke: "currentColor", strokeWidth: 2.2, strokeLinecap: "round", strokeLinejoin: "round" },
    h("path", { d: "M21 15a2 2 0 0 1-2 2H7l-4 4V5a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2z" })
  );
}

function SvgPostIcon() {
  return h(
    "svg",
    { width: 20, height: 20, viewBox: "0 0 24 24", fill: "none", stroke: "currentColor", strokeWidth: 2.2, strokeLinecap: "round", strokeLinejoin: "round" },
    h("rect", { x: 3, y: 3, width: 18, height: 18, rx: 3 }),
    h("path", { d: "M7 8h10" }),
    h("path", { d: "M7 12h10" }),
    h("path", { d: "M7 16h6" })
  );
}

function SvgChevronRight() {
  return h(
    "svg",
    { width: 18, height: 18, viewBox: "0 0 24 24", fill: "none", stroke: "currentColor", strokeWidth: 2.3, strokeLinecap: "round", strokeLinejoin: "round" },
    h("polyline", { points: "9 18 15 12 9 6" })
  );
}

function groupFallbackExternalApps(rawApps) {
  const byKey = new Map();
  for (const a of Array.isArray(rawApps) ? rawApps : []) {
    if (a && a.key) byKey.set(a.key, a);
  }
  const groups = [];
  const pushGroup = (id, name, color, glyph, specs) => {
    const targets = [];
    for (const sp of specs) {
      const found = byKey.get(sp.legacyKey);
      if (found) {
        targets.push({
          id: sp.legacyKey,
          label: sp.label,
          subtitle: sp.subtitle,
          category: sp.category,
          order: sp.order,
          packageName: "",
          activityName: "",
          action: "",
          legacyKey: sp.legacyKey,
          fallbackOnClick: found.onClick
        });
      }
    }
    if (targets.length > 0) {
      targets.sort((a, b) => a.order - b.order);
      groups.push({ packageName: id, name, icon: "", color, glyph, targets });
    }
  };
  pushGroup("whatsapp", "WhatsApp", "#25D366", "WA", [
    { legacyKey: "wa-status", label: "Stories", subtitle: "Share to WhatsApp Status", category: "stories", order: 1 },
    { legacyKey: "whatsapp", label: "Messages", subtitle: "Send to a WhatsApp Chat", category: "messages", order: 2 }
  ]);
  pushGroup("facebook", "Facebook", "#1877F2", "f", [
    { legacyKey: "fb-story", label: "Stories", subtitle: "Share to your Facebook Story", category: "stories", order: 1 },
    { legacyKey: "fb-msg", label: "Messages", subtitle: "Send via Facebook Messenger", category: "messages", order: 2 },
    { legacyKey: "fb-feed", label: "Posts", subtitle: "Share as a Facebook Post", category: "posts", order: 3 }
  ]);
  pushGroup("instagram", "Instagram", "#E1306C", "IG", [
    { legacyKey: "ig-story", label: "Stories", subtitle: "Share to your Instagram Story", category: "stories", order: 1 },
    { legacyKey: "ig-dm", label: "Messages", subtitle: "Send in Instagram Messages", category: "messages", order: 2 },
    { legacyKey: "ig-feed", label: "Posts", subtitle: "Share as an Instagram Post", category: "posts", order: 3 }
  ]);
  pushGroup("tiktok", "TikTok", "#010101", "TT", [
    { legacyKey: "tiktok-msg", label: "Messages", subtitle: "Send in TikTok Messages", category: "messages", order: 2 },
    { legacyKey: "tiktok", label: "Posts", subtitle: "Share as a TikTok Post", category: "posts", order: 3 }
  ]);
  pushGroup("telegram", "Telegram", "#26A5E4", "TG", [
    { legacyKey: "telegram", label: "Messages", subtitle: "Send via Telegram", category: "messages", order: 2 }
  ]);
  pushGroup("x", "X", "#0f1419", "X", [
    { legacyKey: "x", label: "Posts", subtitle: "Share as a Post on X", category: "posts", order: 3 }
  ]);
  pushGroup("snapchat", "Snapchat", "#FFFC00", "SC", [
    { legacyKey: "snap", label: "Stories", subtitle: "Share via Snapchat", category: "stories", order: 1 }
  ]);
  return groups;
}

function restoreBodyInteractionCleanly() {
  try {
    const clean = () => {
      try {
        const hasOpenDialog = document.querySelector('[role="dialog"][data-state="open"], [data-share-page="true"], [data-profile-more-page="true"], [data-report-page="true"], [data-song-upload-page="true"], [data-mv-upload-page="true"]');
        if (!hasOpenDialog) {
          if (document.body.style.pointerEvents === "none") {
            document.body.style.pointerEvents = "";
          }
          document.body.removeAttribute("data-scroll-locked");
          const rootEl = document.getElementById("root");
          if (rootEl) {
            if (rootEl.getAttribute("aria-hidden") === "true") rootEl.removeAttribute("aria-hidden");
            if (rootEl.hasAttribute("data-aria-hidden")) rootEl.removeAttribute("data-aria-hidden");
            if (rootEl.hasAttribute("inert")) rootEl.removeAttribute("inert");
            if (rootEl.style && rootEl.style.pointerEvents === "none") rootEl.style.pointerEvents = "";
          }
        }
      } catch {}
    };
    requestAnimationFrame(clean);
    window.setTimeout(clean, 120);
    window.setTimeout(clean, 360);
  } catch {}
}

function dedupUsers(list) {
  const seenIds = new Set();
  const seenHandles = new Set();
  const out = [];
  for (const item of list) {
    if (!item || !item.user_id) continue;
    if (seenIds.has(item.user_id)) continue;
    const uname = (item.username || "").trim().toLowerCase();
    if (uname && seenHandles.has(uname)) continue;
    seenIds.add(item.user_id);
    if (uname) seenHandles.add(uname);
    out.push(item);
  }
  return out;
}

export function BanterShareSheet(props) {
  const {
    open,
    onClose,
    sb,
    toast,
    apps = [],
    nativeShare,
    onCopyLink,
    linkCopied,
    onDownload,
    canDownload,
    isDownloading,
    downloadsLocked,
    shareUrl,
    shareText,
    contentId,
    contentType,
    user,
    caption,
    mediaUrl,
    displayName,
    onSilenceAll,
    onRequireAuth,
    isHiddenUser,
    allowGuestExternal = false
  } = props;

  const attributedShareUrl = React.useMemo(() => {
    const raw = shareUrl ? String(shareUrl).trim() : "";
    if (!raw || !/banterlore\.app\//i.test(raw)) return raw;
    if (/[?&]ref=/i.test(raw)) return raw;
    const uid = (user && user.id) ? String(user.id).trim() : "";
    if (!uid || !UUID_RE.test(uid)) return raw;
    return raw + (raw.includes("?") ? "&" : "?") + "ref=" + encodeURIComponent(uid);
  }, [shareUrl, user && user.id]);

  const [friendsList, setFriendsList] = React.useState([]);
  const [directoryList, setDirectoryList] = React.useState([]);
  const [presenceMap, setPresenceMap] = React.useState({});
  const [loadingUsers, setLoadingUsers] = React.useState(false);
  const [searchQuery, setSearchQuery] = React.useState("");
  const [remoteSearchList, setRemoteSearchList] = React.useState([]);
  const [searchingRemote, setSearchingRemote] = React.useState(false);

  // Per-recipient shared state for the current opened post
  const [banteredIds, setBanteredIds] = React.useState(() => new Set());
  // Animated notification banners stack for fast "Banter shared" notifications
  const [notifications, setNotifications] = React.useState([]);
  // Async background queue state
  const [inFlightCount, setInFlightCount] = React.useState(0);
  const [showFastSyncBanner, setShowFastSyncBanner] = React.useState(false);

  // Cooldown timer banner state
  const [cooldownUntil, setCooldownUntil] = React.useState(0);
  const [cooldownBannerMsg, setCooldownBannerMsg] = React.useState("");
  const [remainingSec, setRemainingSec] = React.useState(0);

  // Real installed external share apps & multi-area destination popup state
  const [nativeExternalApps, setNativeExternalApps] = React.useState(null);
  const [selectedShareApp, setSelectedShareApp] = React.useState(null);

  const queueRef = React.useRef([]);
  const workerActiveRef = React.useRef(false);
  const banterOwnerNotifiedRef = React.useRef(new Set());
  const syncDelayTimerRef = React.useRef(null);
  const lastPostIdRef = React.useRef(contentId);
  const burnedSetRef = React.useRef(new Set());
  const isAuthenticated = !!(user && user.id);

  // Load real installed external apps (real name + real icon + Stories -> Messages -> Posts targets)
  React.useEffect(() => {
    if (!open) {
      setSelectedShareApp(null);
      return;
    }
    try {
      if (typeof window !== "undefined" && window.AndroidBridge && typeof window.AndroidBridge.getInstalledShareApps === "function") {
        const raw = window.AndroidBridge.getInstalledShareApps();
        const parsed = typeof raw === "string" ? JSON.parse(raw) : raw;
        if (Array.isArray(parsed) && parsed.length > 0) {
          setNativeExternalApps(parsed);
          return;
        }
      }
    } catch (err) {
      console.warn("[BanterShareSheet] getInstalledShareApps error:", err);
    }
    setNativeExternalApps(null);
  }, [open]);

  const displayedExternalApps = React.useMemo(() => {
    if (Array.isArray(nativeExternalApps) && nativeExternalApps.length > 0) {
      return nativeExternalApps;
    }
    return groupFallbackExternalApps(apps);
  }, [nativeExternalApps, apps]);

  const legacyHandlerMap = React.useMemo(() => {
    const m = new Map();
    for (const a of Array.isArray(apps) ? apps : []) {
      if (a && a.key && typeof a.onClick === "function") m.set(a.key, a.onClick);
    }
    return m;
  }, [apps]);

  const launchShareTarget = React.useCallback((target) => {
    if (!target) return;
    setSelectedShareApp(null);
    onClose && onClose();
    restoreBodyInteractionCleanly();
    const lk = target.legacyKey ? String(target.legacyKey).trim() : "";
    // For branded 9:16 story/status cards (WhatsApp Status, FB Story, IG Story), prefer the in-app status card flow if provided
    if ((lk === "wa-status" || lk === "fb-story" || lk === "ig-story") && legacyHandlerMap.has(lk)) {
      const fn = legacyHandlerMap.get(lk);
      window.setTimeout(() => {
        try { fn && fn(); } catch {}
      }, 45);
      return;
    }
    if (typeof window !== "undefined" && window.AndroidBridge && typeof window.AndroidBridge.shareToInstalledApp === "function") {
      try {
        window.AndroidBridge.shareToInstalledApp(
          target.packageName || "",
          target.activityName || "",
          target.action || "android.intent.action.SEND",
          lk,
          shareText || "",
          attributedShareUrl || "",
          ""
        );
        return;
      } catch (err) {
        console.warn("[BanterShareSheet] shareToInstalledApp error:", err);
      }
    }
    if (typeof target.fallbackOnClick === "function") {
      try { target.fallbackOnClick(); return; } catch {}
    }
    if (lk && legacyHandlerMap.has(lk)) {
      try { legacyHandlerMap.get(lk)(); return; } catch {}
    }
    nativeShare && nativeShare();
  }, [onClose, legacyHandlerMap, shareText, attributedShareUrl, nativeShare]);

  // Reset per-post shared state only when switching to a different post
  React.useEffect(() => {
    if (lastPostIdRef.current !== contentId) {
      lastPostIdRef.current = contentId;
      setBanteredIds(new Set());
      setNotifications([]);
    }
  }, [contentId]);

  // Sync cooldown state from localStorage whenever modal opens
  React.useEffect(() => {
    if (!open) return;
    if (user && user.id) {
      const cd = readCooldownState(user.id);
      if (cd.cooldownUntil > Date.now()) {
        setCooldownUntil(cd.cooldownUntil);
        setRemainingSec(Math.ceil((cd.cooldownUntil - Date.now()) / 1000));
        if (!cooldownBannerMsg) {
          setCooldownBannerMsg("You are quite energetic, let's cool you down first, wait for a few minutes and try again");
        }
      } else {
        setCooldownUntil(0);
        setRemainingSec(0);
        setCooldownBannerMsg("");
      }
    }
  }, [open, user && user.id]);

  // Countdown tick while in cooldown
  React.useEffect(() => {
    if (!open || !cooldownUntil) return;
    const tick = () => {
      const diff = cooldownUntil - Date.now();
      if (diff <= 0) {
        setCooldownUntil(0);
        setRemainingSec(0);
        setCooldownBannerMsg("");
        if (user && user.id) {
          const cur = readCooldownState(user.id);
          saveCooldownState(user.id, { ...cur, cooldownUntil: 0, cdTaps: 0, recentTs: [] });
        }
      } else {
        setRemainingSec(Math.ceil(diff / 1000));
      }
    };
    tick();
    const id = window.setInterval(tick, 1000);
    return () => window.clearInterval(id);
  }, [open, cooldownUntil, user && user.id]);

  const canShowSheet = isAuthenticated || !!allowGuestExternal;

  // Auth-gate: close immediately and trigger login flow if opened while logged out (unless guest external share enabled)
  React.useEffect(() => {
    if (open && !canShowSheet) {
      onClose && onClose();
      onRequireAuth && onRequireAuth();
    }
  }, [open, canShowSheet, onClose, onRequireAuth]);

  // Stop all playing video/audio when opening and prevent background playback while open
  React.useEffect(() => {
    if (!open || !canShowSheet) return;
    stopAllPlayingMedia(onSilenceAll);
    const t1 = window.setTimeout(() => stopAllPlayingMedia(onSilenceAll), 60);
    const t2 = window.setTimeout(() => stopAllPlayingMedia(onSilenceAll), 220);
    const onAnyMediaPlay = (ev) => {
      const target = ev && ev.target;
      if (target && (target.tagName === "VIDEO" || target.tagName === "AUDIO")) {
        try {
          target.pause();
        } catch {}
      }
    };
    document.addEventListener("play", onAnyMediaPlay, true);
    return () => {
      window.clearTimeout(t1);
      window.clearTimeout(t2);
      document.removeEventListener("play", onAnyMediaPlay, true);
    };
  }, [open, canShowSheet, onSilenceAll]);

  // Dedicated full-page mode: hide top and bottom navbars & lock underlying scroll while Share page is open
  React.useEffect(() => {
    if (!open || !canShowSheet || typeof document === "undefined") return;
    const styleId = "banterlore-share-page-style";
    if (!document.getElementById(styleId)) {
      const styleEl = document.createElement("style");
      styleEl.id = styleId;
      styleEl.textContent =
        "body.banterlore-share-page-open [data-nav-locked='true'], body.banterlore-share-page-open nav { display: none !important; visibility: hidden !important; pointer-events: none !important; }";
      document.head.appendChild(styleEl);
    }
    const prevOverflow = document.body.style.overflow;
    document.body.classList.add("banterlore-share-page-open");
    document.body.style.overflow = "hidden";
    return () => {
      document.body.classList.remove("banterlore-share-page-open");
      if (!document.querySelector('[data-profile-more-page="true"], [data-report-page="true"], [data-song-upload-page="true"], [data-mv-upload-page="true"]')) {
        document.body.style.overflow = prevOverflow;
      }
      restoreBodyInteractionCleanly();
    };
  }, [open, canShowSheet]);

  // Android hardware back & Escape key close handler (capture phase so Share closes before underlying full pages like Profile Info)
  React.useEffect(() => {
    if (!open || !canShowSheet) return;
    const onHierBack = (ev) => {
      ev.preventDefault();
      if (typeof ev.stopImmediatePropagation === "function") ev.stopImmediatePropagation();
      if (typeof ev.stopPropagation === "function") ev.stopPropagation();
      if (selectedShareApp) {
        setSelectedShareApp(null);
        return;
      }
      onClose && onClose();
    };
    const onKeyDown = (ev) => {
      if (ev.key === "Escape") {
        ev.preventDefault();
        if (typeof ev.stopImmediatePropagation === "function") ev.stopImmediatePropagation();
        ev.stopPropagation();
        if (selectedShareApp) {
          setSelectedShareApp(null);
          return;
        }
        onClose && onClose();
      }
    };
    window.addEventListener("banterlore-hierarchical-back", onHierBack, true);
    window.addEventListener("keydown", onKeyDown, true);
    document.addEventListener("keydown", onKeyDown, true);
    return () => {
      window.removeEventListener("banterlore-hierarchical-back", onHierBack, true);
      window.removeEventListener("keydown", onKeyDown, true);
      document.removeEventListener("keydown", onKeyDown, true);
    };
  }, [open, canShowSheet, onClose, selectedShareApp]);

  // Load Real Friends, Past Friends, Directory Users & Online Presence (authenticated only)
  React.useEffect(() => {
    if (!open || !sb || !isAuthenticated) return;
    let cancelled = false;
    (async () => {
      setLoadingUsers(true);
      try {
        const myId = user && user.id ? user.id : null;
        const myIds = myId && typeof window !== "undefined" && typeof window.__banterLoreGetMyIds === "function"
          ? window.__banterLoreGetMyIds(myId)
          : (myId ? [myId] : []);
        const myIdSet = new Set(myIds.filter(Boolean));

        const queries = [
          sb
            .from("profiles")
            .select("user_id, display_name, username, avatar_url, is_public")
            .eq("is_public", true)
            .not("username", "is", null)
            .neq("username", "")
            .limit(300),
          sb.from("burned_users").select("user_id").eq("status", "burned"),
          sb.from("follows").select("follower_id, following_id").or("follower_id.eq." + myId + ",following_id.eq." + myId).limit(300),
          sb.from("direct_messages").select("sender_id, receiver_id, created_at").or("sender_id.eq." + myId + ",receiver_id.eq." + myId).order("created_at", { ascending: false }).limit(150)
        ];

        const results = await Promise.all(queries);
        if (cancelled) return;

        const allProfilesRaw = (results[0] && results[0].data) || [];
        const burnedSet = new Set(((results[1] && results[1].data) || []).map((b) => b.user_id).filter(Boolean));
        burnedSetRef.current = burnedSet;
        const followsRaw = (results[2] && results[2].data) || [];
        const dmsRaw = (results[3] && results[3].data) || [];

        const friendOrderMap = new Map(); // user_id -> { isFriend, isPastFriend, lastDmAt }
        for (const f of followsRaw) {
          const other = myIdSet.has(f.follower_id) ? f.following_id : f.follower_id;
          if (other && UUID_RE.test(String(other).trim()) && !myIdSet.has(other) && !burnedSet.has(other)) {
            const existing = friendOrderMap.get(other) || { isFriend: false, lastDmAt: 0 };
            existing.isFriend = true;
            friendOrderMap.set(other, existing);
          }
        }
        for (const dm of dmsRaw) {
          const other = myIdSet.has(dm.sender_id) ? dm.receiver_id : dm.sender_id;
          if (other && UUID_RE.test(String(other).trim()) && !myIdSet.has(other) && !burnedSet.has(other)) {
            const existing = friendOrderMap.get(other) || { isFriend: false, lastDmAt: 0 };
            const t = Date.parse(dm.created_at || "") || 0;
            if (t > existing.lastDmAt) existing.lastDmAt = t;
            existing.isPastFriend = true;
            friendOrderMap.set(other, existing);
          }
        }

        const profileMap = new Map();
        for (const prof of allProfilesRaw) {
          if (!isRealProfile(prof, myIdSet, burnedSet, isHiddenUser)) continue;
          profileMap.set(prof.user_id, prof);
        }

        // Fetch any friend / past friend profiles missing from the public batch (still strictly real profiles only)
        const missingIds = Array.from(friendOrderMap.keys()).filter((id) => !profileMap.has(id));
        if (missingIds.length > 0) {
          const { data: extraProfs } = await sb
            .from("profiles")
            .select("user_id, display_name, username, avatar_url, is_public")
            .eq("is_public", true)
            .not("username", "is", null)
            .neq("username", "")
            .in("user_id", missingIds.slice(0, 100));
          if (!cancelled && extraProfs) {
            for (const prof of extraProfs) {
              if (isRealProfile(prof, myIdSet, burnedSet, isHiddenUser)) {
                profileMap.set(prof.user_id, prof);
              }
            }
          }
        }

        const allUniqueIds = Array.from(profileMap.keys());
        const nextPresence = {};
        // Batch fetch online_presence in chunks of 100
        for (let idx = 0; idx < allUniqueIds.length; idx += 100) {
          const slice = allUniqueIds.slice(idx, idx + 100);
          if (slice.length === 0) break;
          const { data: pres } = await sb
            .from("online_presence")
            .select("user_id, last_seen_at, show_online")
            .in("user_id", slice);
          if (pres) {
            for (const row of pres) {
              if (row && row.user_id) nextPresence[row.user_id] = row;
            }
          }
        }
        if (cancelled) return;
        setPresenceMap(nextPresence);

        const friends = [];
        const others = [];
        for (const prof of profileMap.values()) {
          const rel = friendOrderMap.get(prof.user_id);
          if (rel) {
            friends.push({ ...prof, _rel: rel });
          } else {
            others.push(prof);
          }
        }

        // Sort friends: recent DMs / friends & online users first
        friends.sort((a, b) => {
          const aDm = a._rel.lastDmAt || 0;
          const bDm = b._rel.lastDmAt || 0;
          if (aDm !== bDm) return bDm - aDm;
          const aOn = isUserOnline(nextPresence[a.user_id]) ? 1 : 0;
          const bOn = isUserOnline(nextPresence[b.user_id]) ? 1 : 0;
          if (aOn !== bOn) return bOn - aOn;
          return String(a.display_name || a.username || "").localeCompare(String(b.display_name || b.username || ""));
        });

        others.sort((a, b) => {
          const aOn = isUserOnline(nextPresence[a.user_id]) ? 1 : 0;
          const bOn = isUserOnline(nextPresence[b.user_id]) ? 1 : 0;
          if (aOn !== bOn) return bOn - aOn;
          return String(a.display_name || a.username || "").localeCompare(String(b.display_name || b.username || ""));
        });

        setFriendsList(dedupUsers(friends));
        setDirectoryList(dedupUsers(others));
      } catch (err) {
        console.warn("[BanterShareSheet] Failed loading users:", err);
      } finally {
        if (!cancelled) setLoadingUsers(false);
      }
    })();
    return () => { cancelled = true; };
  }, [open, sb, user && user.id]);

  // Live Supabase search when user types in search bar for real BanterLore profiles
  React.useEffect(() => {
    if (!open || !sb || !isAuthenticated) return;
    const q = searchQuery.trim().replace(/^@+/, "");
    if (q.length < 2) {
      setRemoteSearchList([]);
      setSearchingRemote(false);
      return;
    }
    let cancelled = false;
    setSearchingRemote(true);
    const timer = window.setTimeout(async () => {
      try {
        const myId = user && user.id ? user.id : null;
        const myIds = myId && typeof window !== "undefined" && typeof window.__banterLoreGetMyIds === "function"
          ? window.__banterLoreGetMyIds(myId)
          : (myId ? [myId] : []);
        const myIdSet = new Set(myIds.filter(Boolean));
        const safeQ = q.replace(/[,%()]/g, " ").trim();
        if (!safeQ) {
          if (!cancelled) {
            setRemoteSearchList([]);
            setSearchingRemote(false);
          }
          return;
        }
        const { data } = await sb
          .from("profiles")
          .select("user_id, display_name, username, avatar_url, is_public")
          .eq("is_public", true)
          .not("username", "is", null)
          .neq("username", "")
          .or("display_name.ilike.%" + safeQ + "%,username.ilike.%" + safeQ + "%")
          .limit(60);
        if (cancelled) return;
        const filtered = (data || []).filter((p) =>
          isRealProfile(p, myIdSet, burnedSetRef.current, isHiddenUser)
        );
        const idsToFetch = filtered.map((p) => p.user_id).filter((id) => !presenceMap[id]);
        if (idsToFetch.length > 0) {
          const { data: pres } = await sb
            .from("online_presence")
            .select("user_id, last_seen_at, show_online")
            .in("user_id", idsToFetch);
          if (!cancelled && pres && pres.length > 0) {
            setPresenceMap((prev) => {
              const copy = { ...prev };
              for (const r of pres) copy[r.user_id] = r;
              return copy;
            });
          }
        }
        setRemoteSearchList(dedupUsers(filtered));
      } catch {
        if (!cancelled) setRemoteSearchList([]);
      } finally {
        if (!cancelled) setSearchingRemote(false);
      }
    }, 240);
    return () => {
      cancelled = true;
      window.clearTimeout(timer);
    };
  }, [open, sb, isAuthenticated, searchQuery, user && user.id]);

  // Helper to push a sleek floating notification banner
  const pushNotification = React.useCallback((notif) => {
    const id = Date.now() + "-" + Math.random().toString(36).slice(2, 7);
    setNotifications((prev) => [{ id, ...notif }, ...prev].slice(0, 3));
    window.setTimeout(() => {
      setNotifications((prev) => prev.filter((item) => item.id !== id));
    }, 2400);
  }, []);

  // Background queue worker: runs reliably until every queued Banter DM completes
  const runQueueWorker = React.useCallback(async () => {
    if (workerActiveRef.current || !sb) return;
    workerActiveRef.current = true;
    try {
      while (queueRef.current.length > 0) {
        const task = queueRef.current.shift();
        if (!task) continue;
        try {
          const { data: sentData, error } = await sendDmRowSafe(sb, {
            sender_id: task.senderId,
            receiver_id: task.receiverId,
            message: task.message
          });
          if (!error) {
            // Best-effort notification insert
            try {
              const senderLabel = (user && user.user_metadata && user.user_metadata.display_name) || "Someone";
              const dmEventId = sentData && sentData.id && !String(sentData.id).startsWith("sent-") ? sentData.id : undefined;
              await sb.functions.invoke("send-notification", {
                body: {
                  title: "Banter from " + senderLabel,
                  message: "Shared a post with you on BanterLore",
                  targetType: "specific",
                  targetUserIds: [task.receiverId],
                  actionUrl: "/messages/" + task.senderId,
                  eventType: "direct_message",
                  eventId: dmEventId
                }
              });
            } catch {}

            // Notify the post/song owner ONCE per post per sharer
            try {
              const cid = task.contentId ? String(task.contentId).trim() : "";
              const uid = user && user.id ? String(user.id) : "";
              const onceKey = uid + ":" + cid;
              const isUuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(cid);
              if (uid && isUuid && !banterOwnerNotifiedRef.current.has(onceKey)) {
                banterOwnerNotifiedRef.current.add(onceKey);
                let ownerId = null;
                let isSong = false;
                const { data: postRow } = await sb.from("user_posts").select("user_id").eq("id", cid).maybeSingle();
                if (postRow && postRow.user_id) {
                  ownerId = String(postRow.user_id);
                } else {
                  const { data: songRow } = await sb.from("posted_songs").select("user_id").eq("id", cid).maybeSingle();
                  if (songRow && songRow.user_id) {
                    ownerId = String(songRow.user_id);
                    isSong = true;
                  }
                }
                if (ownerId && ownerId !== uid) {
                  const sharerName = (user && user.user_metadata && (user.user_metadata.display_name || user.user_metadata.username)) || "Someone";
                  await sb.functions.invoke("send-notification", {
                    body: {
                      title: sharerName + " bantered your post",
                      message: sharerName + " bantered your post",
                      targetType: "specific",
                      targetUserIds: [ownerId],
                      actionUrl: isSong ? "/song/" + cid : "/post/" + cid,
                      eventType: "banter_share",
                      eventId: cid,
                      dedupeKey: "banter_share:" + uid + ":" + cid + ":" + ownerId
                    }
                  });
                }
              }
            } catch {}
          } else {
            console.warn("[BanterShareSheet] Background share DB warning:", error.message || error);
            setBanteredIds((prev) => {
              const next = new Set(prev);
              next.delete(task.receiverId);
              return next;
            });
            const errMsg = (error && error.message) || "Failed to send Banter";
            pushNotification({
              variant: "error",
              title: "Could not share with " + (task.targetName || "user"),
              subtitle: errMsg
            });
            try {
              toast && toast({ title: "Banter share failed", description: errMsg, variant: "destructive" });
            } catch {}
          }
        } catch (err) {
          console.warn("[BanterShareSheet] Background share error:", err);
          setBanteredIds((prev) => {
            const next = new Set(prev);
            next.delete(task.receiverId);
            return next;
          });
          const errMsg = (err && err.message) || "Network or database error";
          pushNotification({
            variant: "error",
            title: "Could not share with " + (task.targetName || "user"),
            subtitle: errMsg
          });
          try {
            toast && toast({ title: "Banter share failed", description: errMsg, variant: "destructive" });
          } catch {}
        } finally {
          setInFlightCount((c) => {
            const next = Math.max(0, c - 1);
            if (next === 0) {
              if (syncDelayTimerRef.current) {
                window.clearTimeout(syncDelayTimerRef.current);
                syncDelayTimerRef.current = null;
              }
              setShowFastSyncBanner(false);
            }
            return next;
          });
        }
      }
    } finally {
      workerActiveRef.current = false;
    }
  }, [sb, user, toast, pushNotification]);

  // Handle tapping "Banter" next to a user's name
  const handleBanterTap = React.useCallback((targetUser) => {
    if (!targetUser || !targetUser.user_id) return;
    if (banteredIds.has(targetUser.user_id)) return;
    if (!user || !user.id) {
      onClose && onClose();
      onRequireAuth && onRequireAuth();
      return;
    }

    const now = Date.now();
    const cd = readCooldownState(user.id);

    // 1. Check if currently in active cooldown
    if (cd.cooldownUntil > now) {
      const nextTaps = (cd.cdTaps || 0) + 1;
      saveCooldownState(user.id, { ...cd, cdTaps: nextTaps });
      const msg =
        nextTaps === 1
          ? FUNNY_COOLDOWN_MESSAGES[0]
          : nextTaps === 2
          ? FUNNY_COOLDOWN_MESSAGES[1]
          : FUNNY_COOLDOWN_MESSAGES[2 + ((nextTaps - 3) % (FUNNY_COOLDOWN_MESSAGES.length - 2))];
      setCooldownBannerMsg(msg);
      pushNotification({
        variant: "cooldown",
        title: msg,
        subtitle: "Cool down time active — please wait a bit"
      });
      return;
    }

    // 2. Check burst rate to see if user is sharing too fast / too many times
    const recent90s = (cd.recentTs || []).filter((ts) => now - ts < 90000);
    recent90s.push(now);
    const count15s = recent90s.filter((ts) => now - ts < 15000).length;
    const count60s = recent90s.filter((ts) => now - ts < 60000).length;

    const shouldCoolDown = count15s >= 6 || count60s >= 10;
    if (shouldCoolDown) {
      // Scale cooldown dynamically between 2 minutes (120s) and 5 minutes (300s) based on frequency & repeat streaks
      const streak = (now - (cd.lastCooldownAt || 0) < 30 * 60 * 1000) ? (cd.streak || 0) + 1 : 0;
      const intensity = Math.min(1, Math.max(0, (count15s - 5) * 0.25 + streak * 0.35));
      const cooldownMs = Math.round(120000 + intensity * 180000); // 120s .. 300s
      const until = now + cooldownMs;

      saveCooldownState(user.id, {
        recentTs: [],
        cooldownUntil: until,
        streak: streak,
        cdTaps: 0,
        lastCooldownAt: now
      });

      const triggerMsg = "You are quite energetic, let's cool you down first, wait for a few minutes and try again";
      setCooldownUntil(until);
      setRemainingSec(Math.ceil(cooldownMs / 1000));
      setCooldownBannerMsg(triggerMsg);
      pushNotification({
        variant: "cooldown",
        title: triggerMsg,
        subtitle: "Cooldown: " + Math.ceil(cooldownMs / 60000) + " min"
      });
      return;
    }

    // Record allowed tap timestamp
    saveCooldownState(user.id, { ...cd, recentTs: recent90s, cooldownUntil: 0, cdTaps: 0 });

    // 3. Immediately update UI to gray "Bantered" & permanently disable this row
    setBanteredIds((prev) => {
      const next = new Set(prev);
      next.add(targetUser.user_id);
      return next;
    });

    const rawTgtDn = targetUser.display_name ? String(targetUser.display_name).trim() : "";
    const targetName = (rawTgtDn && !FAKE_DISPLAY_NAMES.has(rawTgtDn.toLowerCase())) ? rawTgtDn : normalizeHandle(targetUser).replace(/^@/, "");

    // 4. Immediately show notification-style "Banter shared" banner without waiting for DB
    pushNotification({
      variant: "shared",
      title: "Banter shared",
      subtitle: "Shared with " + targetName
    });

    // 5. Enqueue background DM send
    const messageBody = (shareText ? shareText + "\n" : "") + (attributedShareUrl || "");
    queueRef.current.push({
      senderId: user.id,
      receiverId: targetUser.user_id,
      targetName: targetName,
      contentId: contentId,
      message: messageBody.trim()
    });

    setInFlightCount((prev) => {
      const next = prev + 1;
      if (next >= 2) {
        setShowFastSyncBanner(true);
      } else if (!syncDelayTimerRef.current) {
        syncDelayTimerRef.current = window.setTimeout(() => {
          syncDelayTimerRef.current = null;
          if (queueRef.current.length > 0 || workerActiveRef.current) {
            setShowFastSyncBanner(true);
          }
        }, 260);
      }
      return next;
    });

    runQueueWorker();
  }, [banteredIds, user, toast, shareText, attributedShareUrl, pushNotification, runQueueWorker]);

  // Filtered lists according to search bar
  const qNorm = searchQuery.trim().toLowerCase();
  const qBare = qNorm.replace(/^@+/, "");

  const matchesSearch = React.useCallback((p) => {
    if (!qBare) return true;
    const dn = String(p.display_name || "").toLowerCase();
    const un = String(p.username || "").toLowerCase();
    const hd = normalizeHandle(p).toLowerCase();
    return dn.includes(qBare) || un.includes(qBare) || hd.includes(qNorm);
  }, [qBare, qNorm]);

  const filteredFriends = React.useMemo(() => friendsList.filter(matchesSearch), [friendsList, matchesSearch]);

  const filteredDirectory = React.useMemo(() => {
    const base = directoryList.filter(matchesSearch);
    if (!qBare) return base;
    const friendIds = new Set(filteredFriends.map((f) => f.user_id));
    const combined = [...base, ...remoteSearchList.filter((r) => !friendIds.has(r.user_id))];
    return dedupUsers(combined);
  }, [directoryList, remoteSearchList, filteredFriends, matchesSearch, qBare]);

  if (!open || !canShowSheet) return null;

  const formatCountdown = (sec) => {
    const m = Math.floor(sec / 60);
    const s = sec % 60;
    return m + ":" + (s < 10 ? "0" + s : s);
  };

  const renderUserRow = (person, badgeLabel) => {
    const isSent = banteredIds.has(person.user_id);
    const online = isUserOnline(presenceMap[person.user_id]);
    const rawDn = person.display_name ? String(person.display_name).trim() : "";
    const name = (rawDn && !FAKE_DISPLAY_NAMES.has(rawDn.toLowerCase())) ? rawDn : normalizeHandle(person).replace(/^@/, "");
    const handle = normalizeHandle(person);

    return h(
      "div",
      {
        key: person.user_id,
        className: "flex items-center gap-3 px-4 py-2.5 hover:bg-neutral-50 dark:hover:bg-neutral-900/70 transition-colors"
      },
      // Avatar + Online Dot
      h(
        "div",
        { className: "relative w-12 h-12 shrink-0" },
        h(
          "div",
          { className: "w-12 h-12 rounded-full overflow-hidden bg-neutral-200 dark:bg-neutral-800 border border-neutral-200 dark:border-neutral-700 flex items-center justify-center" },
          person.avatar_url
            ? h("img", { src: person.avatar_url, alt: name, className: "w-full h-full object-cover" })
            : h("span", { className: "text-base font-bold text-neutral-700 dark:text-neutral-200" }, name.slice(0, 1).toUpperCase())
        ),
        online &&
          h("span", {
            title: "Online",
            "aria-label": "Online",
            className: "absolute bottom-0 right-0 w-3.5 h-3.5 rounded-full bg-emerald-500 ring-2 ring-white dark:ring-neutral-950 shadow-sm"
          })
      ),
      // Name + Online indicator + Visible Handle below name
      h(
        "div",
        { className: "flex-1 min-w-0" },
        h(
          "div",
          { className: "flex items-center gap-1.5 min-w-0" },
          h("span", { className: "text-sm font-bold text-neutral-900 dark:text-white truncate" }, name),
          online &&
            h("span", { className: "text-[10px] font-semibold text-emerald-600 dark:text-emerald-400 shrink-0" }, "• Online"),
          !online && badgeLabel &&
            h("span", { className: "text-[10px] font-medium px-1.5 py-0.2 rounded-full bg-neutral-100 dark:bg-neutral-800 text-neutral-500 dark:text-neutral-400 shrink-0" }, badgeLabel)
        ),
        h("p", { className: "text-xs text-neutral-500 dark:text-neutral-400 truncate mt-0.5 font-medium" }, handle)
      ),
      // Right Action Button: Banter -> gray Bantered (disabled)
      h(
        "button",
        {
          type: "button",
          disabled: isSent,
          onClick: () => handleBanterTap(person),
          className: isSent
            ? "px-4 py-1.5 rounded-full text-xs font-bold bg-neutral-200 dark:bg-neutral-800 text-neutral-500 dark:text-neutral-400 cursor-not-allowed shrink-0 transition-all"
            : "px-4 py-1.5 rounded-full text-xs font-bold bg-primary text-white hover:bg-primary/90 active:scale-95 shrink-0 shadow-sm transition-all cursor-pointer"
        },
        isSent ? "Bantered" : "Banter"
      )
    );
  };

  const pageNode = h(
    "div",
    {
      role: "dialog",
      "aria-modal": "true",
      "aria-label": "Share Banter",
      "data-share-page": "true",
      "data-no-swipe": "true",
      className: "fixed inset-0 w-screen bg-background text-foreground flex flex-col overflow-hidden",
      style: {
        position: "fixed",
        top: 0,
        right: 0,
        bottom: 0,
        left: 0,
        width: "100vw",
        height: "100dvh",
        zIndex: 99950,
        backgroundColor: "hsl(var(--background))",
        color: "hsl(var(--foreground))",
        isolation: "isolate"
      }
    },
    // Top Header Bar
    h(
      "div",
      {
        className: "flex items-center gap-3 px-3.5 py-3 border-b border-border bg-background shrink-0",
        style: { paddingTop: "calc(env(safe-area-inset-top, 0px) + 0.65rem)", backgroundColor: "hsl(var(--background))" }
      },
      h(
        "button",
        {
          type: "button",
          onClick: onClose,
          "aria-label": "Back",
          className: "w-10 h-10 rounded-full flex items-center justify-center hover:bg-neutral-100 dark:hover:bg-neutral-900 active:scale-90 transition-all cursor-pointer shrink-0"
        },
        h(SvgArrowLeft)
      ),
      h(
        "div",
        { className: "flex-1 min-w-0" },
        h("h2", { className: "text-base font-bold tracking-tight truncate" }, "Share Banter"),
        h(
          "p",
          { className: "text-[11px] text-neutral-500 dark:text-neutral-400 truncate" },
          displayName ? "By " + displayName + (caption ? " · " + caption : "") : (caption || "Send to friends or share anywhere")
        )
      ),
      mediaUrl &&
        h(
          "div",
          { className: "w-9 h-9 rounded-lg overflow-hidden bg-neutral-200 dark:bg-neutral-800 border border-neutral-200 dark:border-neutral-700 shrink-0" },
          h("img", { src: mediaUrl, alt: "", className: "w-full h-full object-cover" })
        )
    ),

    // Top Floating Stylized Notifications ("Banter shared" / Cooldown funny messages / "BanterLore shared" background sync)
    (notifications.length > 0 || (inFlightCount > 0 && showFastSyncBanner) || (cooldownUntil > Date.now())) &&
      h(
        "div",
        { className: "px-3 pt-2 space-y-1.5 shrink-0 bg-neutral-50/70 dark:bg-neutral-900/40 border-b border-neutral-200/70 dark:border-neutral-800/70 pb-2" },
        inFlightCount > 0 &&
          showFastSyncBanner &&
          h(
            "div",
            { className: "flex items-center gap-2 px-3.5 py-2 rounded-xl bg-primary/12 border border-primary/30 text-primary text-xs font-bold shadow-xs" },
            h(SvgSpinner, { size: 14, className: "text-primary shrink-0" }),
            h("span", null, "BanterLore shared"),
            h("span", { className: "ml-auto text-[10px] font-semibold opacity-80" }, "Sending " + inFlightCount + " in background...")
          ),
        notifications.map((n, idx) =>
          h(
            "div",
            {
              key: n.id,
              className:
                n.variant === "error"
                  ? "flex items-start gap-2.5 px-3.5 py-2.5 rounded-xl bg-red-500/15 dark:bg-red-500/20 border border-red-500/40 text-red-700 dark:text-red-200 shadow-sm animate-in fade-in slide-in-from-top-2 duration-200"
                  : n.variant === "cooldown"
                  ? "flex items-start gap-2.5 px-3.5 py-2.5 rounded-xl bg-amber-500/15 dark:bg-amber-500/20 border border-amber-500/40 text-amber-800 dark:text-amber-200 shadow-sm animate-in fade-in slide-in-from-top-2 duration-200"
                  : "flex items-center justify-between gap-2.5 px-3.5 py-2.5 rounded-xl bg-emerald-500/15 dark:bg-emerald-500/20 border border-emerald-500/40 text-emerald-800 dark:text-emerald-200 shadow-sm animate-in fade-in slide-in-from-top-2 duration-200",
              style: { opacity: idx === 0 ? 1 : 0.85 }
            },
            h(
              "div",
              { className: "flex items-center gap-2 min-w-0 flex-1" },
              n.variant === "shared" &&
                h("span", { className: "w-5 h-5 rounded-full bg-emerald-500 text-white flex items-center justify-center shrink-0" }, h(SvgCheck)),
              h(
                "div",
                { className: "min-w-0" },
                h("p", { className: "text-xs font-bold leading-snug" }, n.title),
                n.subtitle && h("p", { className: "text-[11px] opacity-80 truncate" }, n.subtitle)
              )
            ),
            h("span", { className: "text-[10px] font-semibold uppercase tracking-wider opacity-75 shrink-0" }, idx === 0 ? "Now" : "")
          )
        ),
        cooldownUntil > Date.now() &&
          notifications.every((n) => n.variant !== "cooldown") &&
          h(
            "div",
            { className: "flex items-center justify-between gap-2 px-3.5 py-2 rounded-xl bg-amber-500/12 border border-amber-500/35 text-amber-800 dark:text-amber-200 text-xs" },
            h("span", { className: "font-semibold truncate" }, cooldownBannerMsg || "You are quite energetic, let's cool you down first"),
            h("span", { className: "font-mono font-bold shrink-0 px-2 py-0.5 rounded-full bg-amber-500/20 text-[11px]" }, formatCountdown(remainingSec))
          )
      ),

    // Top Section: Horizontal Left <-> Right Scroller with Download + Other Apps
    h(
      "div",
      { className: "border-b border-border py-3 shrink-0 bg-background", style: { backgroundColor: "hsl(var(--background))" } },
      h(
        "div",
        {
          className: "flex items-start gap-3.5 overflow-x-auto px-4 scrollbar-none",
          style: { WebkitOverflowScrolling: "touch" }
        },
        // 1. Download button (hidden for text-only / profile shares)
        Boolean(canDownload && (onDownload || downloadsLocked)) && h(
          "button",
          {
            type: "button",
            disabled: isDownloading,
            onClick: () => {
              if (!isAuthenticated) {
                onClose && onClose();
                onRequireAuth && onRequireAuth();
                return;
              }
              onDownload && onDownload();
            },
            className: "flex flex-col items-center gap-1.5 min-w-[64px] shrink-0 active:scale-95 transition-transform disabled:opacity-60 cursor-pointer"
          },
          h(
            "span",
            {
              className:
                "w-12 h-12 rounded-full flex items-center justify-center shadow-sm border " +
                (downloadsLocked
                  ? "bg-amber-500/15 border-amber-500/40 text-amber-600 dark:text-amber-400"
                  : "bg-primary/15 border-primary/40 text-primary")
            },
            isDownloading ? h(SvgSpinner, { size: 20 }) : downloadsLocked ? h(SvgLock) : h(SvgDownload)
          ),
          h(
            "span",
            { className: "text-[11px] font-semibold text-neutral-800 dark:text-neutral-200 text-center leading-tight max-w-[68px] truncate" },
            isDownloading ? "Saving..." : downloadsLocked ? "Locked" : canDownload ? "Download" : "No Media"
          )
        ),
        // 2. Copy Link
        h(
          "button",
          {
            type: "button",
            onClick: () => {
              if (!isAuthenticated && !allowGuestExternal) {
                onClose && onClose();
                onRequireAuth && onRequireAuth();
                return;
              }
              onCopyLink && onCopyLink();
            },
            className: "flex flex-col items-center gap-1.5 min-w-[64px] shrink-0 active:scale-95 transition-transform cursor-pointer"
          },
          h(
            "span",
            {
              className:
                "w-12 h-12 rounded-full bg-neutral-100 dark:bg-neutral-900 border border-neutral-300 dark:border-neutral-700 flex items-center justify-center shadow-sm " +
                (linkCopied ? "text-emerald-500 border-emerald-500/50" : "text-neutral-800 dark:text-neutral-200")
            },
            linkCopied ? h(SvgCheck) : h(SvgLink)
          ),
          h(
            "span",
            { className: "text-[11px] font-semibold text-neutral-800 dark:text-neutral-200 text-center leading-tight max-w-[68px] truncate" },
            linkCopied ? "Copied!" : "Copy Link"
          )
        ),
        // 3. Real External Apps (one tile per real app, real name & real icon; popup shows Stories -> Messages -> Posts)
        displayedExternalApps.map((app) => {
          const targets = Array.isArray(app.targets) ? app.targets : [];
          return h(
            "button",
            {
              key: app.packageName || app.name,
              type: "button",
              onClick: () => {
                if (!isAuthenticated && !allowGuestExternal) {
                  onClose && onClose();
                  onRequireAuth && onRequireAuth();
                  return;
                }
                if (targets.length > 1) {
                  setSelectedShareApp(app);
                } else if (targets.length === 1) {
                  launchShareTarget(targets[0]);
                } else {
                  onClose && onClose();
                  nativeShare && nativeShare();
                }
              },
              className: "flex flex-col items-center gap-1.5 min-w-[66px] shrink-0 active:scale-95 transition-transform cursor-pointer"
            },
            app.icon
              ? h(
                  "span",
                  { className: "w-12 h-12 rounded-2xl overflow-hidden bg-neutral-100 dark:bg-neutral-900 border border-neutral-200 dark:border-neutral-800 flex items-center justify-center shadow-sm" },
                  h("img", { src: app.icon, alt: app.name, className: "w-full h-full object-cover" })
                )
              : h(
                  "span",
                  {
                    className: "w-12 h-12 rounded-2xl flex items-center justify-center font-bold text-xs shadow-sm",
                    style: {
                      backgroundColor: app.color || "#E11D48",
                      color: app.color === "#ffffff" || app.color === "#FFFC00" ? "#000" : "#fff"
                    }
                  },
                  app.glyph || (app.name ? app.name.slice(0, 2).toUpperCase() : "•")
                ),
            h(
              "span",
              { className: "text-[11px] font-semibold text-neutral-800 dark:text-neutral-200 text-center leading-tight max-w-[70px] truncate" },
              app.name
            )
          );
        })
      )
    ),

    // Search Bar for everybody on BanterLore
    h(
      "div",
      { className: "px-4 py-2.5 border-b border-border bg-background shrink-0", style: { backgroundColor: "hsl(var(--background))" } },
      h(
        "div",
        { className: "relative flex items-center" },
        h("span", { className: "absolute left-3.5 text-neutral-400 dark:text-neutral-500 pointer-events-none" }, h(SvgSearch)),
        h("input", {
          type: "search",
          value: searchQuery,
          onChange: (ev) => setSearchQuery(ev.target.value),
          onKeyDown: (ev) => {
            if (ev.key === "Enter" && ev.currentTarget) {
              ev.currentTarget.blur();
            }
          },
          placeholder: "Search anybody on BanterLore...",
          className:
            "w-full h-10 pl-10 pr-9 rounded-full bg-neutral-100 dark:bg-neutral-900 border border-neutral-200 dark:border-neutral-800 text-sm text-neutral-900 dark:text-white placeholder:text-neutral-400 dark:placeholder:text-neutral-500 focus:outline-none focus:ring-2 focus:ring-primary/50"
        }),
        searchQuery &&
          h(
            "button",
            {
              type: "button",
              onClick: () => setSearchQuery(""),
              "aria-label": "Clear search",
              className: "absolute right-2.5 w-6 h-6 rounded-full bg-neutral-200 dark:bg-neutral-800 flex items-center justify-center text-neutral-600 dark:text-neutral-300 cursor-pointer"
            },
            h(SvgClose)
          )
      )
    ),

    // Vertical List: Friends & Past Friends First -> Everybody on BanterLore
    h(
      "div",
      {
        className: "flex-1 overflow-y-auto pb-8",
        style: { paddingBottom: "calc(env(safe-area-inset-bottom, 0px) + 1.5rem)" }
      },
      !user &&
        h(
          "div",
          { className: "mx-4 mt-4 p-3.5 rounded-2xl bg-neutral-100 dark:bg-neutral-900 border border-neutral-200 dark:border-neutral-800 text-center" },
          h("p", { className: "text-xs font-semibold text-neutral-700 dark:text-neutral-300" }, "Sign in to Banter this post directly to friends on BanterLore.")
        ),

      loadingUsers
        ? h(
            "div",
            { className: "py-14 flex flex-col items-center justify-center gap-2 text-neutral-500 dark:text-neutral-400" },
            h(SvgSpinner, { size: 22 }),
            h("span", { className: "text-xs font-medium" }, "Loading friends and BanterLore users...")
          )
        : h(
            React.Fragment,
            null,
            // Friends & Past Friends Section
            filteredFriends.length > 0 &&
              h(
                "div",
                null,
                h(
                  "div",
                  { className: "px-4 pt-3 pb-1 text-[11px] font-extrabold uppercase tracking-wider text-neutral-500 dark:text-neutral-400" },
                  qBare ? "Matching Friends" : "Friends & Recent"
                ),
                h(
                  "div",
                  { className: "divide-y divide-neutral-100 dark:divide-neutral-900" },
                  filteredFriends.map((f) => renderUserRow(f, f._rel && f._rel.isFriend ? "Friend" : "Recent"))
                )
              ),

            // Everybody on BanterLore Section
            filteredDirectory.length > 0 &&
              h(
                "div",
                null,
                h(
                  "div",
                  { className: "px-4 pt-3.5 pb-1 text-[11px] font-extrabold uppercase tracking-wider text-neutral-500 dark:text-neutral-400 flex items-center justify-between" },
                  h("span", null, qBare ? "All Results on BanterLore" : "People on BanterLore"),
                  searchingRemote && h(SvgSpinner, { size: 12 })
                ),
                h(
                  "div",
                  { className: "divide-y divide-neutral-100 dark:divide-neutral-900" },
                  filteredDirectory.map((p) => renderUserRow(p, null))
                )
              ),

            filteredFriends.length === 0 &&
              filteredDirectory.length === 0 &&
              !searchingRemote &&
              h(
                "div",
                { className: "py-16 px-6 text-center text-neutral-500 dark:text-neutral-400" },
                h("p", { className: "text-sm font-semibold" }, qBare ? "No users found matching \"" + searchQuery.trim() + "\"" : "No users available right now")
              )
          )
    ),

    // Multi-area App Share Popup (Stories -> Messages -> Posts)
    selectedShareApp &&
      h(
        "div",
        {
          role: "dialog",
          "aria-modal": "true",
          "aria-label": "Choose where to share in " + selectedShareApp.name,
          onClick: (ev) => {
            if (ev.target === ev.currentTarget) setSelectedShareApp(null);
          },
          className: "fixed inset-0 bg-black/60 backdrop-blur-xs flex items-end sm:items-center justify-center p-4",
          style: { position: "fixed", top: 0, right: 0, bottom: 0, left: 0, zIndex: 99980 }
        },
        h(
          "div",
          {
            className: "w-full max-w-sm rounded-3xl bg-white dark:bg-neutral-950 border-2 border-neutral-900 dark:border-white/80 text-neutral-900 dark:text-white shadow-2xl overflow-hidden"
          },
          h(
            "div",
            { className: "flex items-center gap-3 px-4 py-3.5 border-b border-neutral-200 dark:border-neutral-800" },
            selectedShareApp.icon
              ? h("img", { src: selectedShareApp.icon, alt: selectedShareApp.name, className: "w-10 h-10 rounded-xl object-cover border border-neutral-200 dark:border-neutral-700 shrink-0" })
              : h(
                  "span",
                  {
                    className: "w-10 h-10 rounded-xl flex items-center justify-center font-bold text-xs shrink-0",
                    style: {
                      backgroundColor: selectedShareApp.color || "#E11D48",
                      color: selectedShareApp.color === "#ffffff" || selectedShareApp.color === "#FFFC00" ? "#000" : "#fff"
                    }
                  },
                  selectedShareApp.glyph || selectedShareApp.name.slice(0, 2).toUpperCase()
                ),
            h(
              "div",
              { className: "flex-1 min-w-0" },
              h("div", { className: "text-sm font-extrabold truncate" }, "Share to " + selectedShareApp.name),
              h("div", { className: "text-[11px] text-neutral-500 dark:text-neutral-400 truncate" }, "Choose where you want to share")
            ),
            h(
              "button",
              {
                type: "button",
                onClick: () => setSelectedShareApp(null),
                "aria-label": "Close",
                className: "w-9 h-9 rounded-full flex items-center justify-center bg-neutral-100 dark:bg-neutral-900 text-neutral-700 dark:text-neutral-200 active:scale-95 cursor-pointer shrink-0"
              },
              h(SvgClose)
            )
          ),
          h(
            "div",
            { className: "p-3 flex flex-col gap-2" },
            [...(selectedShareApp.targets || [])]
              .sort((a, b) => (Number(a.order) || 9) - (Number(b.order) || 9))
              .map((target) => {
                const cat = target.category || "other";
                const iconEl = cat === "stories" ? h(SvgStoryIcon) : cat === "messages" ? h(SvgMessageIcon) : h(SvgPostIcon);
                return h(
                  "button",
                  {
                    key: target.id || (target.label + "_" + target.order),
                    type: "button",
                    onClick: () => launchShareTarget(target),
                    className: "w-full flex items-center gap-3.5 px-3.5 py-3 rounded-2xl bg-neutral-50 hover:bg-neutral-100 dark:bg-neutral-900 dark:hover:bg-neutral-800 border border-neutral-300 dark:border-neutral-700 active:scale-[0.98] transition-all text-left cursor-pointer"
                  },
                  h(
                    "span",
                    { className: "w-10 h-10 rounded-full bg-red-600/10 dark:bg-red-500/20 border border-red-600/30 dark:border-red-500/40 text-red-600 dark:text-red-400 flex items-center justify-center shrink-0" },
                    iconEl
                  ),
                  h(
                    "div",
                    { className: "flex-1 min-w-0" },
                    h("div", { className: "text-sm font-bold text-neutral-900 dark:text-white truncate" }, target.label),
                    target.subtitle && h("div", { className: "text-xs text-neutral-500 dark:text-neutral-400 truncate" }, target.subtitle)
                  ),
                  h("span", { className: "text-red-600 dark:text-red-400 shrink-0" }, h(SvgChevronRight))
                );
              })
          )
        )
      )
  );
  return typeof document !== "undefined" && document.body
    ? ReactDOM.createPortal(pageNode, document.body)
    : pageNode;
}
export default BanterShareSheet;
