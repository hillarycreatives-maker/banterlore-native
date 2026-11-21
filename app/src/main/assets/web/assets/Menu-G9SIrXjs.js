import{E as I,u as O,bY as _,s as V,bZ as U,b_ as G,b$ as R,j as e,c0 as $,c1 as F,M as W,c2 as q,R as t,c3 as H,c4 as K,H as c,c5 as Q,P as _e,bd as Xe}from"./index-BlZXKlh4.js";import{r as l,U as w,C as T,L as M,ap as X,A as Y,X as Z,m as k,G as A,o as S,a6 as J,ch as ee,aT as ne,cm as re,bh as te,bm as ie,bn as ue,b8 as ce,cp as se,cq as oe,cr as le,v as ae,ad as me,w as de,x as he}from"./vendor-lucide-DK1Ma6XY.js";import{A as C,a as z,b as B}from"./avatar-CoSVujt0.js";import{A as pe,m as be}from"./vendor-framer-DK7bNqiV.js";import"./vendor-recharts-DYZCVu2z.js";import"./vendor-supabase-f4bNl52y.js";import"./vendor-firebase-CGblQaaN.js";const fe=()=>{var j;const{user:n,session:d}=I(),{toast:g}=O(),[m,h]=l.useState([]),[N,p]=l.useState(!1),[s,i]=l.useState(null),a=l.useCallback(()=>h(_()),[]);l.useEffect(()=>{const r=()=>{i(null)};window.addEventListener("banterlore:oauth-cancelled",r);return()=>window.removeEventListener("banterlore:oauth-cancelled",r)},[]);l.useEffect(()=>{a()},[a,n==null?void 0:n.id]);const o=l.useCallback(async()=>{if(!(!n||!d))try{const{data:r}=await V.from("profiles").select("display_name, avatar_url").eq("user_id",n.id).maybeSingle(),b=U(d,{displayName:(r==null?void 0:r.display_name)??null,avatarUrl:(r==null?void 0:r.avatar_url)??null,securityQuestion:null});b&&(G(n.id),R(b),a())}catch{}},[n,d,a]);l.useEffect(()=>{o()},[o]);const u=l.useMemo(()=>n?m.find(r=>r.userId===n.id)??null:null,[m,n==null?void 0:n.id]),D=l.useMemo(()=>n?m.filter(r=>r.userId!==n.id):[],[m,n==null?void 0:n.id]),y=async r=>{if(typeof window<"u"&&window.__banterLoreIsUploadActive?.()){g({title:"Upload in progress",description:"Please wait for your current post to finish uploading before switching accounts.",variant:"destructive"});return}if(s)return;i(r||"add-account");try{await o();if(typeof window<"u")window.__banterLorePendingNativeCameraResult=null;try{window.google?.accounts?.id?.disableAutoSelect?.()}catch{}try{window.__banterLoreMarkOAuthStart?.(r||"")}catch{}const L=typeof window<"u"&&!!window.AndroidBridge?"banterlore://auth-callback":`${window.location.origin}/`,E={prompt:"select_account consent"};r&&(E.login_hint=r);const{data:x,error:v}=await V.auth.signInWithOAuth({provider:"google",options:{redirectTo:L,queryParams:E,skipBrowserRedirect:!0}});if(v){try{window.__banterLoreClearAuthPending?.()}catch{}console.error("[AccountSwitcherDropdown] Google OAuth error:",v.message),g({title:"Sign in notice",description:v.message,variant:"destructive"}),i(null);return}x!=null&&x.url?(window.AndroidBridge&&window.AndroidBridge.openExternalBrowser?(window.AndroidBridge.openExternalBrowser(x.url),setTimeout(()=>i(null),3000)):window.location.assign(x.url)):(window.__banterLoreClearAuthPending?.(),i(null))}catch(f){try{window.__banterLoreClearAuthPending?.()}catch{}console.error("[AccountSwitcherDropdown] Google OAuth exception:",f),g({title:"Sign in error",description:(f==null?void 0:f.message)||"Could not connect to Google sign in.",variant:"destructive"}),i(null)}};if(!n)return null;const P=(u==null?void 0:u.displayName)||((j=n.email)==null?void 0:j.split("@")[0])||"Account";return e.jsxDEV("div",{className:"w-full",children:[e.jsxDEV("button",{type:"button",onClick:()=>p(r=>!r),className:"w-full flex items-center gap-3 px-3 py-2.5 rounded-xl border border-border bg-muted/40 hover:bg-muted transition-colors",children:[e.jsxDEV(C,{className:"h-8 w-8",children:[u!=null&&u.avatarUrl?e.jsxDEV(z,{src:u.avatarUrl},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:139,columnNumber:33},void 0):null,e.jsxDEV(B,{className:"bg-primary/10 text-primary",children:e.jsxDEV(w,{size:14},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:141,columnNumber:13},void 0)},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:140,columnNumber:11},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:138,columnNumber:9},void 0),e.jsxDEV("span",{className:"flex-1 min-w-0 text-left font-heading text-sm tracking-wider uppercase text-foreground truncate",children:P},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:144,columnNumber:9},void 0),e.jsxDEV(T,{size:16,className:`text-muted-foreground transition-transform ${N?"rotate-180":""}`},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:147,columnNumber:9},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:133,columnNumber:7},void 0),e.jsxDEV(pe,{initial:!1,children:N&&e.jsxDEV(be.div,{initial:{height:0,opacity:0},animate:{height:"auto",opacity:1},exit:{height:0,opacity:0},transition:{duration:.2},className:"overflow-hidden",children:e.jsxDEV("div",{className:"mt-2 rounded-xl border border-border bg-card/60 divide-y divide-border",children:[D.map(r=>{const b=s===r.email;return e.jsxDEV("button",{onClick:()=>void y(r.email),disabled:!!s,className:"w-full flex items-center gap-3 px-3 py-2.5 hover:bg-muted/60 disabled:opacity-50 text-left transition-colors cursor-pointer",children:[e.jsxDEV(C,{className:"h-8 w-8",children:[r.avatarUrl?e.jsxDEV(z,{src:r.avatarUrl},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:175,columnNumber:44},void 0):null,e.jsxDEV(B,{className:"bg-muted text-muted-foreground",children:e.jsxDEV(w,{size:14},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:177,columnNumber:25},void 0)},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:176,columnNumber:23},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:174,columnNumber:21},void 0),e.jsxDEV("div",{className:"flex-1 min-w-0",children:[e.jsxDEV("p",{className:"text-sm font-medium text-foreground truncate",children:r.displayName||r.email.split("@")[0]},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:181,columnNumber:23},void 0),e.jsxDEV("p",{className:"text-[11px] text-muted-foreground truncate",children:r.email},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:184,columnNumber:23},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:180,columnNumber:21},void 0),b&&e.jsxDEV(M,{size:16,className:"animate-spin text-primary shrink-0 ml-1"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:187,columnNumber:23},void 0)]},r.userId,!0,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:168,columnNumber:19},void 0)}),D.length===0&&e.jsxDEV("p",{className:"px-3 py-3 text-xs text-muted-foreground",children:"No other accounts saved on this device."},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:194,columnNumber:17},void 0),e.jsxDEV("button",{type:"button",onClick:()=>void y(),disabled:!!s,className:"w-full flex items-center gap-3 px-3 py-2.5 hover:bg-muted/60 disabled:opacity-50 text-primary transition-colors cursor-pointer",children:[e.jsxDEV("div",{className:"h-8 w-8 rounded-full border-2 border-dashed border-primary/40 flex items-center justify-center",children:s==="add-account"?e.jsxDEV(M,{size:14,className:"animate-spin text-primary"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:208,columnNumber:21},void 0):e.jsxDEV(X,{size:14},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:210,columnNumber:21},void 0)},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:206,columnNumber:17},void 0),e.jsxDEV("span",{className:"text-sm font-medium",children:s==="add-account"?"Connecting to Google...":"+ Add Account"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:213,columnNumber:17},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:200,columnNumber:15},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:164,columnNumber:13},void 0)},"acct-list",!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:156,columnNumber:11},void 0)},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:154,columnNumber:7},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:131,columnNumber:5},void 0)};
const MenuInviteProgressCard = ({ userId, userEmail, isVerified, isFromMenu = false }) => {
  const nav = W();
  const [status, setStatus] = l.useState({ valid_invites_count: 0, pending_invites_count: 0, target_invites: 10, can_claim_badge: false, is_verified: isVerified || false });
  const [copied, setCopied] = l.useState(false);
  const [paying, setPaying] = l.useState(false);
  const [dropdownOpen, setDropdownOpen] = l.useState(() => {
    try { return typeof window !== "undefined" && (window.location.search.includes("invite=open") || window.location.hash.includes("invite")); } catch (_) { return false; }
  });
  const [dismissed, setDismissed] = l.useState(() => {
    try { return localStorage.getItem("banterlore_invite_profile_dismissed") === "true"; } catch (_) { return false; }
  });
  const [systemStopped, setSystemStopped] = l.useState(() => {
    try { return localStorage.getItem("banterlore_invites_system_stopped") === "true"; } catch (_) { return false; }
  });
  const [legalNameInput, setLegalNameInput] = l.useState("");
  const [payCountry, setPayCountry] = l.useState("GLOBAL");
  l.useEffect(() => {
    const handleStop = (ev) => {
      setSystemStopped(Boolean(ev?.detail?.stopped ?? (localStorage.getItem("banterlore_invites_system_stopped") === "true")));
    };
    window.addEventListener("banterlore:invites_system_stopped", handleStop);
    return () => window.removeEventListener("banterlore:invites_system_stopped", handleStop);
  }, []);
  l.useEffect(() => {
    if (!isFromMenu && typeof window !== "undefined") {
      const onVis = () => {
        try { setDismissed(localStorage.getItem("banterlore_invite_profile_dismissed") === "true"); } catch (_) {}
      };
      window.addEventListener("banterlore:invite_profile_restored", onVis);
      return () => window.removeEventListener("banterlore:invite_profile_restored", onVis);
    }
  }, [isFromMenu]);
  l.useEffect(() => {
    if (!userId) return;
    try {
      const cached = localStorage.getItem(`banterlore_invite_status_${userId}`);
      if (cached) setStatus(JSON.parse(cached));
    } catch (_) {}
    const fetchStatus = async () => {
      try {
        let { data, error } = await V.rpc("get_invite_status", { p_user_id: userId });
        if (error) {
          const alt = await V.rpc("get_user_invite_progress", { p_user_id: userId });
          if (!alt.error) { data = alt.data; error = null; }
        }
        if (!error && data) {
          const s = {
            valid_invites_count: Number(data.valid_invites_count || 0),
            pending_invites_count: Number(data.pending_invites_count || 0),
            target_invites: Number(data.target_invites || 10),
            can_claim_badge: Boolean(data.can_claim_badge),
            is_verified: Boolean(data.is_verified || isVerified)
          };
          setStatus(s);
          try { localStorage.setItem(`banterlore_invite_status_${userId}`, JSON.stringify(s)); } catch (_) {}
          if (s.is_verified && s.valid_invites_count >= s.target_invites) {
            try { localStorage.setItem("banterlore_invite_completed", "true"); } catch (_) {}
          }
        }
      } catch (_) {}
    };
    fetchStatus();
    const ch = V.channel(`inv_menu_${userId}`).on("postgres_changes",{event:"*",schema:"public",table:"invites",filter:`inviter_id=eq.${userId}`},()=>fetchStatus()).subscribe();
    return () => { try { V.removeChannel(ch); } catch (_) {} };
  }, [userId, isVerified]);
  if (systemStopped) return null;
  try {
    if (localStorage.getItem("banterlore_invite_completed") === "true" || (status.is_verified && status.valid_invites_count >= 10)) {
      return null;
    }
  } catch (_) {}
  if (!isFromMenu && dismissed) return null;

  const myId = userId || "me";
  const inviteUrl = `https://banterlore.app/join?ref=${myId}`;
  const valid = status.valid_invites_count || 0;
  const pending = status.pending_invites_count || 0;
  const target = status.target_invites || 10;
  const progressPercent = Math.min(100, Math.round((valid / target) * 100));

  const handleCopy = () => {
    try {
      if (window.AndroidBridge && window.AndroidBridge.copyToClipboard) {
        window.AndroidBridge.copyToClipboard(inviteUrl);
      } else if (navigator.clipboard && navigator.clipboard.writeText) {
        navigator.clipboard.writeText(inviteUrl);
      } else {
        const el = document.createElement("textarea");
        el.value = inviteUrl;
        document.body.appendChild(el);
        el.select();
        document.execCommand("copy");
        document.body.removeChild(el);
      }
      setCopied(true);
      setTimeout(() => setCopied(false), 2000);
    } catch (_) {
      setCopied(true);
      setTimeout(() => setCopied(false), 2000);
    }
  };

  const handleDismiss = (ev) => {
    if (ev) ev.stopPropagation();
    try { localStorage.setItem("banterlore_invite_profile_dismissed", "true"); } catch (_) {}
    setDismissed(true);
  };

  const handleRestore = (ev) => {
    if (ev) ev.stopPropagation();
    try { localStorage.removeItem("banterlore_invite_profile_dismissed"); } catch (_) {}
    setDismissed(false);
    try { window.dispatchEvent(new CustomEvent("banterlore:invite_profile_restored")); } catch (_) {}
  };

  const loadPs = () => new Promise((res, rej) => {
    if (window.PaystackPop) return res(window.PaystackPop);
    const ex = document.querySelector('script[src*="js.paystack.co/v1/inline.js"]');
    if (ex) { ex.addEventListener("load", () => res(window.PaystackPop)); ex.addEventListener("error", () => rej(new Error("Paystack load failed"))); return; }
    const sc = document.createElement("script");
    sc.src = "https://js.paystack.co/v1/inline.js";
    sc.async = true;
    sc.onload = () => res(window.PaystackPop);
    sc.onerror = () => rej(new Error("Paystack checkout unavailable"));
    document.head.appendChild(sc);
  });
  const C_MAP = { GLOBAL: { c: "KES", a: 100 }, KE: { c: "KES", a: 100 }, NG: { c: "NGN", a: 1300 }, GH: { c: "GHS", a: 12 }, ZA: { c: "ZAR", a: 14 } };
  const handleClaim = async () => {
    if (paying) return;
    setPaying(true);
    try {
      const PaystackPop = await loadPs();
      const cfg = C_MAP[payCountry] || C_MAP.GLOBAL;
      const email = userEmail || `${myId}@banterlore.app`;
      const handler = PaystackPop.setup({
        key: "pk_live_f89823f669e46a78ea330a113f3807530666060c",
        email,
        amount: cfg.a,
        currency: cfg.c,
        channels: ["card", "mobile_money", "bank", "ussd", "qr", "bank_transfer", "eft"],
        metadata: { user_id: myId, type: "badge_verification", source: "invite_progress_bar", legal_name: legalNameInput.trim() || undefined, expected_ksh: 1 },
        callback: async (response) => {
          try {
            const vRes = await V.functions.invoke("paystack-badge-webhook", { body: { action: "verify_reference", reference: response.reference, user_id: myId, full_name: legalNameInput.trim() || undefined } });
            const vName = vRes?.data?.verified_name || legalNameInput.trim();
            if (!vRes?.data?.success) { throw new Error(vRes?.data?.error || "Badge payment verification failed"); }
            window.dispatchEvent(new CustomEvent("banterlore-profile-cache-updated", { detail: { profile: { user_id: myId, is_verified: true, ...(vName ? { display_name: vName } : {}) } } }));
            fetchStatus();
          } catch (_) {} finally { setPaying(false); }
        },
        onClose: () => setPaying(false)
      });
      handler.openIframe();
    } catch (_) {
      setPaying(false);
    }
  };

  if (isFromMenu) {
    return e.jsxDEV("div", {
      style: { width: "100%", marginTop: "8px", marginBottom: "8px", background: "linear-gradient(135deg, #1C1C22 0%, #121216 100%)", border: "1px solid #2D2D35", borderRadius: "14px", color: "#FFFFFF", overflow: "hidden", boxShadow: "0 6px 18px rgba(0,0,0,0.3)" },
      children: [
        e.jsxDEV("button", {
          type: "button",
          onClick: () => setDropdownOpen(v => !v),
          style: { width: "100%", padding: "12px 14px", background: "transparent", border: "none", display: "flex", alignItems: "center", justifyContent: "space-between", gap: "8px", color: "#FFFFFF", cursor: "pointer", textAlign: "left" },
          children: [
            e.jsxDEV("div", {
              style: { display: "flex", alignItems: "center", gap: "8px", minWidth: 0 },
              children: [
                e.jsxDEV("span", { style: { fontSize: "16px" }, children: "🎁" }, void 0, false),
                e.jsxDEV("span", { style: { fontWeight: 700, fontSize: "13px", color: "#FFFFFF" }, children: "Invite Friends & Win" }, void 0, false)
              ]
            }, void 0, true),
            e.jsxDEV("div", {
              style: { display: "flex", alignItems: "center", gap: "8px", flexShrink: 0 },
              children: [
                e.jsxDEV("span", { style: { fontSize: "11px", fontWeight: 700, color: "#6BD6B0", background: "rgba(107,214,176,0.14)", border: "1px solid rgba(107,214,176,0.35)", borderRadius: "999px", padding: "2px 8px" }, children: `${valid} / ${target}` }, void 0, false),
                e.jsxDEV("span", { style: { fontSize: "11px", color: "#A1A1AA" }, children: dropdownOpen ? "▲" : "▼" }, void 0, false)
              ]
            }, void 0, true)
          ]
        }, void 0, true),
        dropdownOpen && e.jsxDEV("div", {
          style: { padding: "10px 14px 14px 14px", borderTop: "1px solid #2D2D35", textAlign: "left" },
          children: [
            e.jsxDEV("div", {
              style: { width: "100%", height: "9px", background: "#25252A", borderRadius: "999px", overflow: "hidden", border: "1px solid #33333A" },
              children: e.jsxDEV("div", {
                style: { width: `${Math.max(4, progressPercent)}%`, height: "100%", background: "linear-gradient(90deg, #EF3154, #F4AE53, #6BD6B0)", borderRadius: "999px", transition: "width 0.4s ease" }
              }, void 0, false)
            }, void 0, false),
            pending > 0 && e.jsxDEV("p", {
              style: { marginTop: "6px", fontSize: "11px", color: "#F4AE53", fontWeight: 500 },
              children: `⏳ ${pending} friend(s) joined — awaiting their first post.`
            }, void 0, false),
            e.jsxDEV("div", {
              style: { marginTop: "10px", padding: "8px", background: "#121214", border: "1px solid #2D2D35", borderRadius: "10px", display: "flex", alignItems: "center", justifyContent: "space-between", gap: "8px" },
              children: [
                e.jsxDEV("div", {
                  style: { minWidth: 0, flex: 1 },
                  children: [
                    e.jsxDEV("p", { style: { margin: 0, fontSize: "9px", textTransform: "uppercase", fontWeight: 700, color: "#A1A1AA" }, children: "Your Invite Link" }, void 0, false),
                    e.jsxDEV("p", { style: { margin: "2px 0 0 0", fontSize: "11px", color: "#FFFFFF", overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "nowrap", fontFamily: "monospace" }, children: inviteUrl }, void 0, false)
                  ]
                }, void 0, true),
                e.jsxDEV("button", {
                  type: "button",
                  onClick: handleCopy,
                  style: { padding: "6px 10px", background: "#25252A", border: "1px solid #3A3A42", color: "#FFFFFF", fontSize: "11px", fontWeight: 600, borderRadius: "8px", cursor: "pointer", flexShrink: 0 },
                  children: copied ? "Copied!" : "Copy Link"
                }, void 0, false)
              ]
            }, void 0, true),
            e.jsxDEV("div", {
              style: { marginTop: "10px", padding: "10px", background: "#16161B", border: "1px solid #2D2D35", borderRadius: "10px", fontSize: "11px", color: "#D1D1D6", lineHeight: 1.5 },
              children: [
                e.jsxDEV("p", { style: { margin: 0, color: "#E4E4E7", fontWeight: 500 }, children: "Copy the invite link, invite 10 people and earn a verification badge with 10 BanterLore coins to use and test BanterLore to see how it works." }, void 0, false)
              ]
            }, void 0, true),
            status.can_claim_badge && !status.is_verified && e.jsxDEV("div", {
              style: { marginTop: "10px", display: "flex", flexDirection: "column", gap: "6px" },
              children: [
                e.jsxDEV("input", { type: "text", value: legalNameInput, onChange: ev => setLegalNameInput(ev.target.value), placeholder: "Legal Full Name (for Verification Badge)", style: { width: "100%", padding: "7px 10px", background: "#141418", border: "1px solid #3A3A42", color: "#FFFFFF", fontSize: "11px", borderRadius: "8px" } }, void 0, false),
                e.jsxDEV("select", { value: payCountry, onChange: ev => setPayCountry(ev.target.value), style: { width: "100%", padding: "7px 10px", background: "#141418", border: "1px solid #3A3A42", color: "#FFFFFF", fontSize: "11px", borderRadius: "8px" }, children: [
                  e.jsxDEV("option", { value: "GLOBAL", children: "All Countries — Global Card (≈ KSh 1)" }, void 0, false),
                  e.jsxDEV("option", { value: "KE", children: "Kenya — M-Pesa / Card (KSh 1)" }, void 0, false),
                  e.jsxDEV("option", { value: "NG", children: "Nigeria — NGN (≈ ₦13 / KSh 1)" }, void 0, false),
                  e.jsxDEV("option", { value: "GH", children: "Ghana — GHS (≈ GH₵0.12 / KSh 1)" }, void 0, false),
                  e.jsxDEV("option", { value: "ZA", children: "South Africa — ZAR (≈ R0.14 / KSh 1)" }, void 0, false)
                ] }, void 0, true),
                e.jsxDEV("button", { type: "button", onClick: handleClaim, disabled: paying, style: { width: "100%", padding: "8px 12px", background: "linear-gradient(90deg, #EF3154, #F4AE53)", border: "none", color: "#FFFFFF", fontWeight: 700, fontSize: "12px", borderRadius: "10px", cursor: "pointer" }, children: paying ? "Connecting Paystack..." : "Claim Verification Badge (KSh 1 Worldwide)" }, void 0, false)
              ]
            }, void 0, true),
            dismissed && e.jsxDEV("button", {
              type: "button",
              onClick: handleRestore,
              style: { marginTop: "8px", width: "100%", padding: "6px 10px", background: "#25252A", border: "1px solid #3A3A42", color: "#E4E4E7", fontSize: "11px", fontWeight: 600, borderRadius: "8px", cursor: "pointer" },
              children: "Restore Progress Bar on Profile"
            }, void 0, false)
          ]
        }, void 0, true)
      ]
    }, void 0, true);
  }

  return e.jsxDEV("div", {
    style: { width: "100%", maxWidth: "340px", margin: "10px auto 0 auto", padding: "10px 12px", background: "linear-gradient(135deg, #1C1C22 0%, #121216 100%)", border: "1px solid #2D2D35", borderRadius: "14px", color: "#FFFFFF", textAlign: "left", boxShadow: "0 6px 18px rgba(0,0,0,0.3)" },
    children: [
      e.jsxDEV("div", {
        style: { display: "flex", alignItems: "center", justifyContent: "space-between", gap: "8px" },
        children: [
          e.jsxDEV("div", {
            style: { display: "flex", alignItems: "center", gap: "6px", minWidth: 0 },
            children: [
              e.jsxDEV("span", { style: { fontSize: "14px" }, children: "🎁" }, void 0, false),
              e.jsxDEV("span", { style: { fontWeight: 700, fontSize: "12px", color: "#FFFFFF" }, children: "Invite Progress" }, void 0, false),
              e.jsxDEV("span", { style: { fontSize: "11px", fontWeight: 700, color: "#6BD6B0", background: "rgba(107,214,176,0.14)", border: "1px solid rgba(107,214,176,0.35)", borderRadius: "999px", padding: "1px 7px" }, children: `${valid}/${target}` }, void 0, false)
            ]
          }, void 0, true),
          e.jsxDEV("div", {
            style: { display: "flex", alignItems: "center", gap: "6px", flexShrink: 0 },
            children: [
              e.jsxDEV("button", {
                type: "button",
                onClick: () => nav("/menu?invite=open"),
                style: { padding: "3px 8px", borderRadius: "8px", background: "rgba(239,49,84,0.16)", border: "1px solid rgba(239,49,84,0.38)", color: "#FF6B86", fontSize: "10px", fontWeight: 700, cursor: "pointer" },
                children: "More ➔"
              }, void 0, false),
              e.jsxDEV("button", {
                type: "button",
                onClick: handleDismiss,
                "aria-label": "Hide invite progress",
                style: { width: "22px", height: "22px", borderRadius: "999px", background: "#25252A", border: "1px solid #3A3A42", color: "#D4D4D8", fontSize: "11px", fontWeight: 700, cursor: "pointer", display: "flex", alignItems: "center", justifyContent: "center" },
                children: "✕"
              }, void 0, false)
            ]
          }, void 0, true)
        ]
      }, void 0, true),
      e.jsxDEV("div", {
        style: { marginTop: "7px", width: "100%", height: "7px", background: "#25252A", borderRadius: "999px", overflow: "hidden", border: "1px solid #33333A" },
        children: e.jsxDEV("div", {
          style: { width: `${Math.max(4, progressPercent)}%`, height: "100%", background: "linear-gradient(90deg, #EF3154, #F4AE53, #6BD6B0)", borderRadius: "999px", transition: "width 0.4s ease" }
        }, void 0, false)
      }, void 0, false),
      e.jsxDEV("div", {
        style: { marginTop: "7px", padding: "5px 8px", background: "#141418", border: "1px solid #2D2D35", borderRadius: "9px", display: "flex", alignItems: "center", justifyContent: "space-between", gap: "8px" },
        children: [
          e.jsxDEV("span", { style: { fontSize: "10px", color: "#E4E4E7", overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "nowrap", fontFamily: "monospace" }, children: inviteUrl }, void 0, false),
          e.jsxDEV("button", {
            type: "button",
            onClick: handleCopy,
            style: { padding: "3px 9px", background: "#25252A", border: "1px solid #3A3A42", color: "#FFFFFF", fontSize: "10px", fontWeight: 600, borderRadius: "7px", cursor: "pointer", flexShrink: 0 },
            children: copied ? "Copied!" : "Copy Link"
          }, void 0, false)
        ]
      }, void 0, true),
      e.jsxDEV("button", {
        type: "button",
        onClick: () => setDropdownOpen(v => !v),
        style: { marginTop: "6px", width: "100%", padding: "5px 8px", background: "#17171C", border: "1px solid #2D2D35", borderRadius: "9px", display: "flex", alignItems: "center", justifyContent: "space-between", color: "#F4AE53", fontSize: "10px", fontWeight: 600, cursor: "pointer" },
        children: [
          e.jsxDEV("span", { children: "🪙 About coins & verified invites" }, void 0, false),
          e.jsxDEV("span", { style: { color: "#A1A1AA" }, children: dropdownOpen ? "▲" : "▼" }, void 0, false)
        ]
      }, void 0, true),
      dropdownOpen && e.jsxDEV("div", {
        style: { marginTop: "5px", padding: "8px 10px", background: "#141418", border: "1px solid #2D2D35", borderRadius: "9px", fontSize: "10px", color: "#D1D1D6", lineHeight: 1.45 },
        children: [
          e.jsxDEV("p", { style: { margin: "0 0 3px 0", color: "#F4AE53", fontWeight: 700 }, children: "2 Coins = 1 KSh • 10 Free Coins = 5 KSh" }, void 0, false),
          e.jsxDEV("p", { style: { margin: "0 0 3px 0" }, children: "Unlock 10 songs (1 coin / KSh 0.50 each), video songs, and gifts." }, void 0, false),
          e.jsxDEV("p", { style: { margin: 0, color: "#FF6B86", fontWeight: 600 }, children: "Invited friends must publish at least 1 post to count." }, void 0, false),
          status.can_claim_badge && !status.is_verified && e.jsxDEV("button", {
            type: "button",
            onClick: handleClaim,
            disabled: paying,
            style: { marginTop: "6px", width: "100%", padding: "6px 10px", background: "linear-gradient(90deg, #EF3154, #F4AE53)", border: "none", color: "#FFFFFF", fontWeight: 700, fontSize: "11px", borderRadius: "8px", cursor: "pointer" },
            children: paying ? "Connecting..." : "Claim Verified Badge ➔"
          }, void 0, false)
        ]
      }, void 0, true)
    ]
  }, void 0, true);
};
const je=()=>{const{user:n,isAdmin:d,isSubAdmin:g,signOut:m}=I(),{theme:h,toggleTheme:N}=$(),{mode:p,setMode:s}=F(),i=W(),[bBiz,setBBiz]=l.useState(!1),a=()=>{try{const h=window.__banterLoreRouteHistory;if(Array.isArray(h)&&h.length>1){const prev=h[h.length-2]||"/";if(prev.startsWith("/user/")&&n!=null&&n.id&&prev!==`/user/${n.id}`){window.__banterLoreRouteHistory=["/"];window.__banterLorePoppingRoute=!0;i("/",{replace:!0});return}}}catch{}_e(i,n!=null&&n.id?`/user/${n.id}?owner=1`:"/profile")};l.useEffect(()=>{if(!bBiz)return;const ev=u=>{u.preventDefault(),setBBiz(!1)};return window.addEventListener(Xe,ev),()=>window.removeEventListener(Xe,ev)},[bBiz]);const o=u=>{if(!n){if(typeof window<"u"&&window.__banterLoreIsUploadActive?.()){window.__banterLoreToast?.({title:"Upload in progress",description:"Please wait for your current post to finish uploading before signing in."});return}t("/menu"),i("/auth");return}u()};if(bBiz)return e.jsxDEV("div",{className:"min-h-screen bg-background flex flex-col text-foreground select-none",children:[e.jsxDEV("div",{className:"relative flex items-center justify-between h-16 px-4 border-b border-border bg-nav shrink-0",children:[e.jsxDEV("button",{onClick:()=>setBBiz(!1),"aria-label":"Back to Menu",className:"w-9 h-9 rounded-full bg-muted/40 hover:bg-muted active:scale-95 flex items-center justify-center text-foreground transition-all cursor-pointer",children:e.jsxDEV(Y,{size:18},void 0,!1)},void 0,!1),e.jsxDEV("span",{className:"font-heading text-lg tracking-wider uppercase text-foreground",children:"BanterLore Business"},void 0,!1),e.jsxDEV("div",{className:"w-9 h-9"},void 0,!1)]},void 0,!0),e.jsxDEV("div",{className:"flex-1 flex flex-col items-center justify-center px-6 text-center",children:[e.jsxDEV("div",{className:"w-20 h-20 rounded-2xl bg-primary/10 border border-primary/20 flex items-center justify-center mb-6 text-primary shadow-lg",children:e.jsxDEV(ae,{size:36},void 0,!1)},void 0,!1),e.jsxDEV("h1",{className:"font-heading text-2xl sm:text-3xl font-bold tracking-wider uppercase mb-3",children:"Banterlore business is coming soon"},void 0,!1),e.jsxDEV("p",{className:"text-muted-foreground text-sm max-w-sm leading-relaxed mb-8",children:"We are building dedicated tools for brands, creators, and entertainment partners to scale on BanterLore."},void 0,!1),e.jsxDEV("button",{onClick:()=>setBBiz(!1),className:"px-6 py-2.5 rounded-xl bg-muted hover:bg-muted/80 text-foreground font-heading uppercase tracking-wider text-sm transition-all",children:"Back to Menu"},void 0,!1)]},void 0,!0)]},void 0,!0);return e.jsxDEV("div",{className:"min-h-screen bg-background flex flex-col",children:[e.jsxDEV("div",{className:"relative flex items-center justify-between h-16 px-4 border-b border-border bg-nav shrink-0",children:[e.jsxDEV("button",{onClick:a,"aria-label":"Back to Profile",className:"w-9 h-9 rounded-full bg-muted/40 hover:bg-muted active:scale-95 flex items-center justify-center text-foreground transition-all cursor-pointer",children:e.jsxDEV(Y,{size:18},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:49,columnNumber:11},void 0)},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:44,columnNumber:9},void 0),e.jsxDEV("span",{className:"font-heading text-lg tracking-wider uppercase text-foreground",children:"Menu"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:51,columnNumber:9},void 0),e.jsxDEV("button",{onClick:a,"aria-label":"Close menu and return to profile",className:"w-9 h-9 rounded-full bg-muted/40 hover:bg-muted active:scale-95 flex items-center justify-center text-muted-foreground hover:text-foreground transition-all cursor-pointer",children:e.jsxDEV(Z,{size:18},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:57,columnNumber:11},void 0)},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:52,columnNumber:9},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:43,columnNumber:7},void 0),e.jsxDEV("div",{className:"flex-1 overflow-y-auto px-5 py-6",children:[e.jsxDEV("div",{className:"flex flex-col items-center gap-3 pb-5 mb-4 border-b border-border",children:[e.jsxDEV(q,{size:"lg"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:65,columnNumber:11},void 0),e.jsxDEV("div",{className:"w-full max-w-[280px]",children:n?e.jsxDEV(fe,{},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:68,columnNumber:15},void 0):e.jsxDEV("button",{type:"button",onClick:()=>{if(typeof window<"u"&&window.__banterLoreIsUploadActive?.()){window.__banterLoreToast?.({title:"Upload in progress",description:"Please wait for your current post to finish uploading before signing in."});return}t("/menu"),i("/auth")},className:"w-full flex items-center gap-3 px-3 py-2.5 rounded-xl border border-border bg-muted/40 hover:bg-muted transition-colors",children:[e.jsxDEV("div",{className:"h-8 w-8 rounded-full bg-primary/10 text-primary flex items-center justify-center shrink-0",children:e.jsxDEV(w,{size:14},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:79,columnNumber:19},void 0)},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:78,columnNumber:17},void 0),e.jsxDEV("span",{className:"flex-1 min-w-0 text-left font-heading text-sm tracking-wider uppercase text-foreground truncate",children:"Log In"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:81,columnNumber:17},void 0),e.jsxDEV(T,{size:16,className:"text-muted-foreground"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:84,columnNumber:17},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:70,columnNumber:15},void 0)},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:66,columnNumber:11},void 0),e.jsxDEV(MenuInviteProgressCard,{userId:n==null?void 0:n.id,userEmail:n==null?void 0:n.email,isVerified:n==null?void 0:n.is_verified,isFromMenu:!0},void 0,!1)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:64,columnNumber:9},void 0),e.jsxDEV("div",{className:"flex flex-col gap-1",children:[e.jsxDEV("button",{type:"button",onClick:()=>o(()=>{t("/menu"),i("/transactions")}),className:"flex items-center gap-3 font-heading text-lg tracking-wider uppercase text-foreground/80 hover:text-primary transition-colors text-left py-2 px-3 rounded-lg hover:bg-muted/60 w-full",children:[e.jsxDEV(k,{size:18},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:100,columnNumber:13},void 0)," Transactions"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:92,columnNumber:11},void 0),e.jsxDEV("button",{type:"button",onClick:()=>o(()=>{t("/menu"),i("/profile")}),className:"flex items-center gap-3 font-heading text-lg tracking-wider uppercase text-foreground/80 hover:text-primary transition-colors text-left py-2 px-3 rounded-lg hover:bg-muted/60 w-full",children:[e.jsxDEV(A,{size:18,className:"text-primary"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:109,columnNumber:13},void 0)," Recovery Phone (Edit)"]}),e.jsxDEV("button",{type:"button",onClick:()=>o(()=>{t("/menu"),i("/artist-profile")}),className:"flex items-center gap-3 font-heading text-lg tracking-wider uppercase text-foreground/80 hover:text-primary transition-colors text-left py-2 px-3 rounded-lg hover:bg-muted/60 w-full",children:[e.jsxDEV(S,{size:18,className:"text-primary"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:122,columnNumber:13},void 0)," Artist Profile"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:114,columnNumber:11},void 0),e.jsxDEV("button",{type:"button",onClick:()=>setBBiz(!0),className:"flex items-center gap-3 font-heading text-lg tracking-wider uppercase text-foreground/80 hover:text-primary transition-colors text-left py-2 px-3 rounded-lg hover:bg-muted/60 w-full",children:[e.jsxDEV(ae,{size:18,className:"text-primary"},void 0,!1)," BanterLore Business"]},void 0,!0),e.jsxDEV("button",{type:"button",onClick:()=>o(()=>{t("/menu"),i("/blocked-users")}),className:"flex items-center gap-3 font-heading text-lg tracking-wider uppercase text-foreground/80 hover:text-primary transition-colors text-left py-2 px-3 rounded-lg hover:bg-muted/60 w-full",children:[e.jsxDEV(J,{size:18},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:134,columnNumber:13},void 0)," Blocked Users"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:126,columnNumber:11},void 0),e.jsxDEV("button",{type:"button",onClick:()=>o(()=>{t("/menu"),i("/history")}),className:"flex items-center gap-3 font-heading text-lg tracking-wider uppercase text-foreground/80 hover:text-primary transition-colors text-left py-2 px-3 rounded-lg hover:bg-muted/60 w-full",children:[e.jsxDEV(ee,{size:18},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:147,columnNumber:13},void 0)," History"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:139,columnNumber:11},void 0),!H()&&e.jsxDEV("button",{type:"button",onClick:()=>K(),className:"flex items-center justify-between font-heading text-base tracking-wider uppercase text-primary bg-primary/10 hover:bg-primary/20 transition-colors text-left py-2.5 px-3 rounded-xl border border-primary/20 w-full my-1",children:[e.jsxDEV("div",{className:"flex items-center gap-2.5",children:[e.jsxDEV(ne,{size:18,className:"text-primary shrink-0"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:158,columnNumber:17},void 0),e.jsxDEV("span",{children:"Open in BanterLore App"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:159,columnNumber:17},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:157,columnNumber:15},void 0),e.jsxDEV("span",{className:"text-[10px] bg-primary text-primary-foreground font-bold px-2 py-0.5 rounded-full",children:"Google Play"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:161,columnNumber:15},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:152,columnNumber:13},void 0),e.jsxDEV("div",{className:"border-t border-border pt-3 mt-2",children:[e.jsxDEV("p",{className:"px-3 text-[10px] font-heading tracking-widest uppercase text-muted-foreground mb-2",children:"Help & Info"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:169,columnNumber:13},void 0),e.jsxDEV("div",{className:"flex flex-col gap-1",children:[e.jsxDEV(c,{to:"/learn",onClick:()=>t("/menu"),className:"flex items-center gap-3 font-heading text-base tracking-wider uppercase text-foreground/80 hover:text-primary transition-colors py-2 px-3 rounded-lg hover:bg-muted/60",children:[e.jsxDEV(re,{size:18},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:174,columnNumber:17},void 0)," Learn"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:171,columnNumber:15},void 0),e.jsxDEV(c,{to:"/support",onClick:()=>t("/menu"),className:"flex items-center gap-3 font-heading text-base tracking-wider uppercase text-foreground/80 hover:text-primary transition-colors py-2 px-3 rounded-lg hover:bg-muted/60",children:[e.jsxDEV(te,{size:18},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:179,columnNumber:17},void 0)," Support"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:176,columnNumber:15},void 0),e.jsxDEV(c,{to:"/about",onClick:()=>t("/menu"),className:"flex items-center gap-3 font-heading text-base tracking-wider uppercase text-foreground/80 hover:text-primary transition-colors py-2 px-3 rounded-lg hover:bg-muted/60",children:[e.jsxDEV(ie,{size:18},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:184,columnNumber:17},void 0)," About"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:181,columnNumber:15},void 0),e.jsxDEV(c,{to:"/terms",onClick:()=>t("/menu"),className:"flex items-center gap-3 font-heading text-base tracking-wider uppercase text-foreground/80 hover:text-primary transition-colors py-2 px-3 rounded-lg hover:bg-muted/60",children:[e.jsxDEV(ue,{size:18},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:189,columnNumber:17},void 0)," Terms of Use"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:186,columnNumber:15},void 0),e.jsxDEV(c,{to:"/terms#revenue-streams",onClick:()=>t("/menu"),className:"flex items-center gap-3 font-heading text-base tracking-wider uppercase text-foreground/80 hover:text-primary transition-colors py-2 px-3 rounded-lg hover:bg-muted/60",children:[e.jsxDEV(k,{size:18},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:194,columnNumber:17},void 0)," Revenue Streams & Terms"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:191,columnNumber:15},void 0),e.jsxDEV(c,{to:"/music-terms",onClick:()=>t("/menu"),className:"flex items-center gap-3 font-heading text-base tracking-wider uppercase text-foreground/80 hover:text-primary transition-colors py-2 px-3 rounded-lg hover:bg-muted/60",children:[e.jsxDEV(S,{size:18},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:199,columnNumber:17},void 0)," Music Terms & Conditions"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:196,columnNumber:15},void 0),e.jsxDEV(c,{to:"/privacy",onClick:()=>t("/menu"),className:"flex items-center gap-3 font-heading text-base tracking-wider uppercase text-foreground/80 hover:text-primary transition-colors py-2 px-3 rounded-lg hover:bg-muted/60",children:[e.jsxDEV(A,{size:18},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:204,columnNumber:17},void 0)," Privacy Policy"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:201,columnNumber:15},void 0),e.jsxDEV(c,{to:"/child-safety",onClick:()=>t("/menu"),className:"flex items-center gap-3 font-heading text-base tracking-wider uppercase text-foreground/80 hover:text-primary transition-colors py-2 px-3 rounded-lg hover:bg-muted/60",children:[e.jsxDEV(ce,{size:18},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:209,columnNumber:17},void 0)," Child Safety"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:206,columnNumber:15},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:170,columnNumber:13},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:168,columnNumber:11},void 0),e.jsxDEV("div",{className:"border-t border-border pt-3 mt-2",children:[e.jsxDEV("p",{className:"font-heading text-xs tracking-wider uppercase text-muted-foreground px-3 mb-2",children:"Navigation Mode"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:216,columnNumber:13},void 0),e.jsxDEV("div",{className:"px-3",children:[e.jsxDEV("div",{className:"grid grid-cols-2 gap-2 p-1 bg-muted/60 rounded-xl border border-border",children:[e.jsxDEV("button",{type:"button",onClick:()=>s("scroll"),className:`flex items-center justify-center gap-2 py-2 px-3 rounded-lg text-xs font-heading uppercase tracking-wider transition-all ${p==="scroll"?"bg-primary text-primary-foreground font-bold shadow-sm":"text-muted-foreground hover:text-foreground hover:bg-muted/40"}`,children:[e.jsxDEV(se,{size:15},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:228,columnNumber:19},void 0),e.jsxDEV("span",{children:"Scroll"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:229,columnNumber:19},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:219,columnNumber:17},void 0),e.jsxDEV("button",{type:"button",onClick:()=>s("swipe"),className:`flex items-center justify-center gap-2 py-2 px-3 rounded-lg text-xs font-heading uppercase tracking-wider transition-all ${p==="swipe"?"bg-primary text-primary-foreground font-bold shadow-sm":"text-muted-foreground hover:text-foreground hover:bg-muted/40"}`,children:[e.jsxDEV(oe,{size:15},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:240,columnNumber:19},void 0),e.jsxDEV("span",{children:"Swipe"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:241,columnNumber:19},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:231,columnNumber:17},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:218,columnNumber:15},void 0),e.jsxDEV("p",{className:"text-[11px] text-muted-foreground mt-2 px-1",children:p==="scroll"?"Horizontal scroll with 3D cube rotation between posts (like WhatsApp status).":"Swipe gestures in all directions."},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:244,columnNumber:15},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:217,columnNumber:13},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:215,columnNumber:11},void 0),e.jsxDEV("div",{className:"border-t border-border pt-3 mt-2",children:[e.jsxDEV("p",{className:"font-heading text-xs tracking-wider uppercase text-muted-foreground px-3 mb-2",children:"Appearance"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:254,columnNumber:13},void 0),e.jsxDEV("button",{onClick:N,role:"switch","aria-checked":h==="dark","aria-label":"Dark mode toggle",className:"w-full flex items-center justify-between py-2.5 px-3 rounded-xl hover:bg-muted/60 transition-colors group",children:[e.jsxDEV("div",{className:"flex items-center gap-3",children:[e.jsxDEV("div",{className:"w-9 h-9 rounded-full bg-muted flex items-center justify-center shrink-0 text-foreground transition-colors",children:e.jsxDEV(le,{size:18},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:264,columnNumber:19},void 0)},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:263,columnNumber:17},void 0),e.jsxDEV("div",{className:"text-left",children:[e.jsxDEV("p",{className:"font-heading text-base font-semibold tracking-wide text-foreground",children:"Dark mode"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:267,columnNumber:19},void 0),e.jsxDEV("p",{className:"text-xs text-muted-foreground font-sans",children:h==="dark"?"On":"Off"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:268,columnNumber:19},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:266,columnNumber:17},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:262,columnNumber:15},void 0),e.jsxDEV("div",{className:`w-12 h-7 rounded-full p-0.5 transition-colors duration-200 ease-in-out shrink-0 flex items-center ${h==="dark"?"bg-primary justify-end":"bg-muted-foreground/30 justify-start"}`,children:e.jsxDEV("div",{className:"w-6 h-6 rounded-full bg-white shadow-sm transition-transform"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:280,columnNumber:17},void 0)},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:275,columnNumber:15},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:255,columnNumber:13},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:253,columnNumber:11},void 0),d&&e.jsxDEV("div",{className:"border-t border-border pt-3 mt-2",children:e.jsxDEV(c,{to:"/cesium-7",className:"font-heading text-lg tracking-wider uppercase text-secondary hover:text-secondary/80 transition-colors flex items-center gap-3 py-2 px-3 bg-muted/60 rounded-lg w-full",children:[e.jsxDEV(ae,{size:18},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:292,columnNumber:17},void 0)," Cesium-7"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:288,columnNumber:15},void 0)},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:287,columnNumber:13},void 0),e.jsxDEV("div",{className:"border-t border-border pt-3 mt-2",children:n?e.jsxDEV(e.Fragment,{children:[e.jsxDEV(c,{to:"/delete-account",onClick:()=>t("/menu"),className:"font-heading text-lg tracking-wider uppercase text-destructive/90 hover:text-destructive transition-colors text-left flex items-center gap-3 py-2 px-3 rounded-lg hover:bg-muted/60 mb-2",children:[e.jsxDEV(me,{size:18},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:306,columnNumber:17},void 0)," Delete Account"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:301,columnNumber:15},void 0),e.jsxDEV("button",{onClick:async()=>{if(typeof window<"u"&&window.__banterLoreIsUploadActive?.()){window.__banterLoreToast?.({title:"Upload in progress",description:"Please wait for your current post to finish uploading before signing out."});return}sessionStorage.removeItem("banterlore_security_verified"),await m(),(typeof window<"u"&&window.__banterLoreResetForAccountSwitch&&window.__banterLoreResetForAccountSwitch(null,!1)),i("/auth",{replace:!0})},className:"font-heading text-lg tracking-wider uppercase text-muted-foreground hover:text-primary transition-colors text-left flex items-center gap-3 py-2 px-3 bg-muted/60 rounded-lg w-full",children:[e.jsxDEV(de,{size:18},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:316,columnNumber:17},void 0)," Sign Out"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:308,columnNumber:15},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:300,columnNumber:15},void 0):e.jsxDEV("button",{onClick:()=>{if(typeof window<"u"&&window.__banterLoreIsUploadActive?.()){window.__banterLoreToast?.({title:"Upload in progress",description:"Please wait for your current post to finish uploading before signing in."});return}t("/menu"),i("/auth")},className:"font-heading text-lg tracking-wider uppercase text-primary transition-colors text-left flex items-center gap-3 py-2 px-3 bg-muted/60 rounded-lg w-full",children:[e.jsxDEV(he,{size:18},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:327,columnNumber:17},void 0)," Sign In"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:320,columnNumber:15},void 0)},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:298,columnNumber:11},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:90,columnNumber:9},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:62,columnNumber:7},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:41,columnNumber:5},void 0)};export{je as default};
