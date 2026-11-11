import{E as I,u as O,bY as _,s as V,bZ as U,b_ as G,b$ as R,j as e,c0 as $,c1 as F,M as W,c2 as q,R as t,c3 as H,c4 as K,H as c,c5 as Q}from"./index-BlZXKlh4.js";import{r as l,U as w,C as T,L as M,ap as X,A as Y,X as Z,m as k,G as A,o as S,a6 as J,ch as ee,aT as ne,cm as re,bh as te,bm as ie,bn as ue,b8 as ce,cp as se,cq as oe,cr as le,v as ae,ad as me,w as de,x as he}from"./vendor-lucide-DK1Ma6XY.js";import{A as C,a as z,b as B}from"./avatar-CoSVujt0.js";import{A as pe,m as be}from"./vendor-framer-DK7bNqiV.js";import"./vendor-recharts-DYZCVu2z.js";import"./vendor-supabase-f4bNl52y.js";import"./vendor-firebase-CGblQaaN.js";const fe=()=>{var j;const{user:n,session:d}=I(),{toast:g}=O(),[m,h]=l.useState([]),[N,p]=l.useState(!1),[s,i]=l.useState(null),a=l.useCallback(()=>h(_()),[]);l.useEffect(()=>{a()},[a,n==null?void 0:n.id]);const o=l.useCallback(async()=>{if(!(!n||!d))try{const{data:r}=await V.from("profiles").select("display_name, avatar_url").eq("user_id",n.id).maybeSingle(),b=U(d,{displayName:(r==null?void 0:r.display_name)??null,avatarUrl:(r==null?void 0:r.avatar_url)??null,securityQuestion:null});b&&(G(n.id),R(b),a())}catch{}},[n,d,a]);l.useEffect(()=>{o()},[o]);const u=l.useMemo(()=>n?m.find(r=>r.userId===n.id)??null:null,[m,n==null?void 0:n.id]),D=l.useMemo(()=>n?m.filter(r=>r.userId!==n.id):[],[m,n==null?void 0:n.id]),y=async r=>{if(s)return;i(r||"add-account");try{await o();const L=typeof window<"u"&&!!window.AndroidBridge?"banterlore://auth-callback":`${window.location.origin}/`,E={prompt:"select_account"};r&&(E.login_hint=r);const{data:x,error:v}=await V.auth.signInWithOAuth({provider:"google",options:{redirectTo:L,queryParams:E,skipBrowserRedirect:!0}});if(v){console.error("[AccountSwitcherDropdown] Google OAuth error:",v.message),g({title:"Sign in notice",description:v.message,variant:"destructive"}),i(null);return}x!=null&&x.url&&(window.AndroidBridge&&window.AndroidBridge.openExternalBrowser?window.AndroidBridge.openExternalBrowser(x.url):window.location.assign(x.url))}catch(f){console.error("[AccountSwitcherDropdown] Google OAuth exception:",f),g({title:"Sign in error",description:(f==null?void 0:f.message)||"Could not connect to Google sign in.",variant:"destructive"}),i(null)}};if(!n)return null;const P=(u==null?void 0:u.displayName)||((j=n.email)==null?void 0:j.split("@")[0])||"Account";return e.jsxDEV("div",{className:"w-full",children:[e.jsxDEV("button",{type:"button",onClick:()=>p(r=>!r),className:"w-full flex items-center gap-3 px-3 py-2.5 rounded-xl border border-border bg-muted/40 hover:bg-muted transition-colors",children:[e.jsxDEV(C,{className:"h-8 w-8",children:[u!=null&&u.avatarUrl?e.jsxDEV(z,{src:u.avatarUrl},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:139,columnNumber:33},void 0):null,e.jsxDEV(B,{className:"bg-primary/10 text-primary",children:e.jsxDEV(w,{size:14},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:141,columnNumber:13},void 0)},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:140,columnNumber:11},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:138,columnNumber:9},void 0),e.jsxDEV("span",{className:"flex-1 min-w-0 text-left font-heading text-sm tracking-wider uppercase text-foreground truncate",children:P},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:144,columnNumber:9},void 0),e.jsxDEV(T,{size:16,className:`text-muted-foreground transition-transform ${N?"rotate-180":""}`},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:147,columnNumber:9},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:133,columnNumber:7},void 0),e.jsxDEV(pe,{initial:!1,children:N&&e.jsxDEV(be.div,{initial:{height:0,opacity:0},animate:{height:"auto",opacity:1},exit:{height:0,opacity:0},transition:{duration:.2},className:"overflow-hidden",children:e.jsxDEV("div",{className:"mt-2 rounded-xl border border-border bg-card/60 divide-y divide-border",children:[D.map(r=>{const b=s===r.email;return e.jsxDEV("button",{onClick:()=>void y(r.email),disabled:!!s,className:"w-full flex items-center gap-3 px-3 py-2.5 hover:bg-muted/60 disabled:opacity-50 text-left transition-colors cursor-pointer",children:[e.jsxDEV(C,{className:"h-8 w-8",children:[r.avatarUrl?e.jsxDEV(z,{src:r.avatarUrl},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:175,columnNumber:44},void 0):null,e.jsxDEV(B,{className:"bg-muted text-muted-foreground",children:e.jsxDEV(w,{size:14},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:177,columnNumber:25},void 0)},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:176,columnNumber:23},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:174,columnNumber:21},void 0),e.jsxDEV("div",{className:"flex-1 min-w-0",children:[e.jsxDEV("p",{className:"text-sm font-medium text-foreground truncate",children:r.displayName||r.email.split("@")[0]},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:181,columnNumber:23},void 0),e.jsxDEV("p",{className:"text-[11px] text-muted-foreground truncate",children:r.email},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:184,columnNumber:23},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:180,columnNumber:21},void 0),b&&e.jsxDEV(M,{size:16,className:"animate-spin text-primary shrink-0 ml-1"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:187,columnNumber:23},void 0)]},r.userId,!0,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:168,columnNumber:19},void 0)}),D.length===0&&e.jsxDEV("p",{className:"px-3 py-3 text-xs text-muted-foreground",children:"No other accounts saved on this device."},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:194,columnNumber:17},void 0),e.jsxDEV("button",{type:"button",onClick:()=>void y(),disabled:!!s,className:"w-full flex items-center gap-3 px-3 py-2.5 hover:bg-muted/60 disabled:opacity-50 text-primary transition-colors cursor-pointer",children:[e.jsxDEV("div",{className:"h-8 w-8 rounded-full border-2 border-dashed border-primary/40 flex items-center justify-center",children:s==="add-account"?e.jsxDEV(M,{size:14,className:"animate-spin text-primary"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:208,columnNumber:21},void 0):e.jsxDEV(X,{size:14},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:210,columnNumber:21},void 0)},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:206,columnNumber:17},void 0),e.jsxDEV("span",{className:"text-sm font-medium",children:s==="add-account"?"Connecting to Google...":"+ Add Account"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:213,columnNumber:17},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:200,columnNumber:15},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:164,columnNumber:13},void 0)},"acct-list",!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:156,columnNumber:11},void 0)},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:154,columnNumber:7},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/components/AccountSwitcherDropdown.tsx",lineNumber:131,columnNumber:5},void 0)};
const MenuInviteProgressCard = ({ userId, userEmail, isVerified }) => {
  if (typeof window !== "undefined" && window.InviteProgressBarCard) {
    return e.jsxDEV(window.InviteProgressBarCard, { isFromMenu: true, userId, userEmail, isVerified }, void 0, false);
  }
  const [status, setStatus] = l.useState({ valid_invites_count: 0, pending_invites_count: 0, target_invites: 10, can_claim_badge: false, is_verified: isVerified || false });
  const [copied, setCopied] = l.useState(false);
  const [paying, setPaying] = l.useState(false);
  const [showModal, setShowModal] = l.useState(false);
  const [systemStopped, setSystemStopped] = l.useState(() => {
    try { return localStorage.getItem("banterlore_invites_system_stopped") === "true"; } catch (_) { return false; }
  });
  l.useEffect(() => {
    const handleStop = (ev) => {
      setSystemStopped(Boolean(ev?.detail?.stopped ?? (localStorage.getItem("banterlore_invites_system_stopped") === "true")));
    };
    window.addEventListener("banterlore:invites_system_stopped", handleStop);
    return () => window.removeEventListener("banterlore:invites_system_stopped", handleStop);
  }, []);
  l.useEffect(() => {
    if (!userId) return;
    try {
      const cached = localStorage.getItem(`banterlore_invite_status_${userId}`);
      if (cached) setStatus(JSON.parse(cached));
    } catch (_) {}
    const fetchStatus = async () => {
      try {
        const { data, error } = await V.rpc("get_user_invite_progress", { p_user_id: userId });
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
          if (s.is_verified) {
            try { localStorage.setItem("banterlore_invite_completed", "true"); } catch (_) {}
          }
        }
      } catch (_) {}
    };
    fetchStatus();
  }, [userId, isVerified]);

  if (systemStopped) return null;
  try {
    if (localStorage.getItem("banterlore_invite_completed") === "true" || (status.is_verified && status.valid_invites_count >= 10)) {
      return null;
    }
  } catch (_) {}

  const myId = userId || "me";
  const inviteUrl = `https://banterlore.app/join?ref=${myId}`;
  const valid = status.valid_invites_count || 0;
  const pending = status.pending_invites_count || 0;
  const target = status.target_invites || 10;
  const progressPercent = Math.min(100, Math.round((valid / target) * 100));

  const handleCopy = () => {
    try {
      if (navigator.clipboard && navigator.clipboard.writeText) {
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

  const handleClaim = async () => {
    if (paying) return;
    setPaying(true);
    try {
      const email = userEmail || `${myId}@banterlore.app`;
      const res = await fetch("https://api.paystack.co/transaction/initialize", {
        method: "POST",
        headers: {
          Authorization: "Bearer pk_live_f89823f669e46a78ea330a113f3807530666060c",
          "Content-Type": "application/json"
        },
        body: JSON.stringify({
          email,
          amount: 100,
          currency: "KES",
          metadata: { userId: myId, type: "verification_badge", source: "invite_progress_bar" }
        })
      });
      const data = await res.json();
      if (data && data.status && data.data && data.data.authorization_url) {
        if (window.AndroidBridge && window.AndroidBridge.openExternalBrowser) {
          window.AndroidBridge.openExternalBrowser(data.data.authorization_url);
        } else {
          window.location.href = data.data.authorization_url;
        }
      }
    } catch (_) {} finally {
      setPaying(false);
    }
  };

  return e.jsxDEV("div", {
    className: "w-full max-w-[320px] mx-auto mt-3 p-3 bg-gradient-to-br from-[#1C1C22] to-[#121216] border border-[#2D2D35] rounded-2xl shadow-lg text-white font-sans text-left relative",
    children: [
      e.jsxDEV("div", {
        className: "flex items-center justify-between gap-2",
        children: [
          e.jsxDEV("div", {
            className: "flex items-center gap-1.5",
            children: [
              e.jsxDEV("span", { className: "text-base", children: "🎁" }, void 0, false),
              e.jsxDEV("h4", { className: "font-bold text-xs uppercase tracking-wider text-white", children: "Invite Friends & Win" }, void 0, false)
            ]
          }, void 0, true),
          e.jsxDEV("span", {
            className: "text-[11px] font-mono font-bold text-[#6BD6B0] bg-[#6BD6B0]/15 px-2 py-0.5 rounded-full border border-[#6BD6B0]/30",
            children: `${valid} / ${target} Verified`
          }, void 0, false)
        ]
      }, void 0, true),
      e.jsxDEV("div", {
        className: "mt-2 w-full bg-[#25252A] rounded-full h-2.5 overflow-hidden border border-[#33333A]",
        children: e.jsxDEV("div", {
          className: "bg-gradient-to-r from-[#EF3154] via-[#F4AE53] to-[#6BD6B0] h-full rounded-full transition-all duration-500",
          style: { width: `${progressPercent}%` }
        }, void 0, false)
      }, void 0, false),
      e.jsxDEV("div", {
        className: "mt-2.5 flex items-center justify-between gap-2 p-2 bg-[#17171C] border border-[#2D2D35] rounded-xl hover:border-[#3E3E47] transition-all cursor-pointer group",
        onClick: () => setShowModal(true),
        children: [
          e.jsxDEV("div", {
            className: "flex items-center gap-2 min-w-0",
            children: [
              e.jsxDEV("span", { className: "text-base shrink-0", children: "🪙" }, void 0, false),
              e.jsxDEV("div", {
                className: "min-w-0",
                children: [
                  e.jsxDEV("p", { className: "font-bold text-white text-[11px]", children: "How Coins & Verified Invites Work" }, void 0, false),
                  e.jsxDEV("p", { className: "text-[10px] text-[#F4AE53]", children: "2 Coins = 1 KSh • 10 Free Song Unlocks & Gifts" }, void 0, false)
                ]
              }, void 0, true)
            ]
          }, void 0, true),
          e.jsxDEV("span", {
            className: "px-2 py-0.5 bg-[#EF3154]/15 border border-[#EF3154]/30 text-[#EF3154] text-[10px] font-bold rounded-lg group-hover:bg-[#EF3154] group-hover:text-white transition-all shrink-0",
            children: "Read More ➔"
          }, void 0, false)
        ]
      }, void 0, true),
      pending > 0 && e.jsxDEV("p", {
        className: "mt-1.5 text-[10px] text-[#F4AE53] pl-1 font-medium",
        children: `⏳ ${pending} friend(s) joined — awaiting their first post.`
      }, void 0, false),
      e.jsxDEV("div", {
        className: "mt-2 p-2 bg-[#121214] border border-[#2D2D35] rounded-xl flex items-center justify-between gap-2",
        children: [
          e.jsxDEV("div", {
            className: "min-w-0 flex-1",
            children: [
              e.jsxDEV("p", { className: "text-[9px] uppercase font-bold text-[#8A8A93]", children: "Your Unique Invite Link" }, void 0, false),
              e.jsxDEV("p", { className: "text-[11px] text-white truncate font-mono mt-0.5", children: inviteUrl }, void 0, false)
            ]
          }, void 0, true),
          e.jsxDEV("button", {
            type: "button",
            onClick: handleCopy,
            className: "px-2.5 py-1 bg-[#25252A] hover:bg-[#323238] border border-[#3A3A42] text-[11px] font-semibold rounded-lg shrink-0 cursor-pointer text-white",
            children: copied ? "Copied!" : "Copy Link"
          }, void 0, false)
        ]
      }, void 0, true),
      e.jsxDEV("div", {
        className: "mt-2.5",
        children: status.is_verified
          ? e.jsxDEV("div", {
              className: "p-2 bg-[#6BD6B0]/10 border border-[#6BD6B0]/30 rounded-xl text-center text-xs font-bold text-[#6BD6B0]",
              children: "✓ Official Verified Badge Active"
            }, void 0, false)
          : status.can_claim_badge
            ? e.jsxDEV("button", {
                type: "button",
                onClick: handleClaim,
                disabled: paying,
                className: "w-full py-2 px-3 bg-gradient-to-r from-[#EF3154] to-[#F4AE53] text-white font-bold text-xs rounded-xl shadow-lg transition-all active:scale-98 cursor-pointer",
                children: paying ? "Connecting Paystack..." : "Claim Verification Badge (KSH 1 via Paystack) ➔"
              }, void 0, false)
            : e.jsxDEV("button", {
                type: "button",
                disabled: true,
                className: "w-full py-2 px-3 bg-[#25252A] text-[#71717A] font-bold text-xs rounded-xl cursor-not-allowed border border-[#33333A]",
                children: `Unlock Badge at 10 Valid Invites (${Math.max(0, target - valid)} more needed)`
              }, void 0, false)
      }, void 0, false),
      showModal && e.jsxDEV("div", {
        className: "fixed inset-0 z-50 bg-black/80 backdrop-blur-sm flex items-center justify-center p-4 animate-in fade-in",
        onClick: () => setShowModal(false),
        children: e.jsxDEV("div", {
          className: "bg-[#18181D] border border-[#2D2D35] rounded-2xl w-full max-w-sm p-5 shadow-2xl text-white font-sans max-h-[85vh] overflow-y-auto",
          onClick: ev => ev.stopPropagation(),
          children: [
            e.jsxDEV("div", {
              className: "flex items-center justify-between pb-3 border-b border-[#2D2D35]",
              children: [
                e.jsxDEV("div", {
                  className: "flex items-center gap-2",
                  children: [
                    e.jsxDEV("span", { className: "text-xl", children: "🪙" }, void 0, false),
                    e.jsxDEV("h3", { className: "font-bold text-sm text-white", children: "Coins & Invitation Rewards" }, void 0, false)
                  ]
                }, void 0, true),
                e.jsxDEV("button", {
                  type: "button",
                  onClick: () => setShowModal(false),
                  className: "w-7 h-7 rounded-full bg-[#25252A] hover:bg-[#323238] flex items-center justify-center text-xs text-[#8A8A93] hover:text-white transition-colors cursor-pointer",
                  children: "✕"
                }, void 0, false)
              ]
            }, void 0, true),
            e.jsxDEV("div", {
              className: "py-3 space-y-3 text-xs text-[#D1D1D6]",
              children: [
                e.jsxDEV("div", {
                  className: "p-3 bg-[#121214] border border-[#2D2D35] rounded-xl space-y-1.5",
                  children: [
                    e.jsxDEV("p", { className: "font-bold text-[#F4AE53] text-xs flex items-center gap-1.5", children: ["💰 Coin Valuation: ", e.jsxDEV("span", { className: "text-white", children: "2 Coins = 1 KSh" }, void 0, false)] }, void 0, true),
                    e.jsxDEV("p", { className: "text-[11px] leading-relaxed text-[#A1A1AA]", children: "Your 10 Free Coins equal 5 KSh in actual platform currency, credited to your wallet upon reaching 10 verified invites." }, void 0, false)
                  ]
                }, void 0, true),
                e.jsxDEV("div", {
                  className: "p-3 bg-[#121214] border border-[#2D2D35] rounded-xl space-y-1.5",
                  children: [
                    e.jsxDEV("p", { className: "font-bold text-white text-xs", children: "🎵 How You Can Use Your Coins:" }, void 0, false),
                    e.jsxDEV("ul", {
                      className: "list-disc pl-4 space-y-1 text-[11px] text-[#A1A1AA]",
                      children: [
                        e.jsxDEV("li", { children: [e.jsxDEV("strong", { className: "text-white", children: "10 Free Song Unlocks: " }, void 0, false), "Every song costs only 1 coin (0.50 KSh each) — unlock 10 full tracks for free!"] }, void 0, true),
                        e.jsxDEV("li", { children: [e.jsxDEV("strong", { className: "text-white", children: "Unlock Video Songs: " }, void 0, false), "Stream full high-definition video songs."] }, void 0, true),
                        e.jsxDEV("li", { children: [e.jsxDEV("strong", { className: "text-white", children: "Send Virtual Gifts: " }, void 0, false), "Tip creators and artists during streams and on posts."] }, void 0, true)
                      ]
                    }, void 0, false)
                  ]
                }, void 0, true),
                e.jsxDEV("div", {
                  className: "p-3 bg-[#EF3154]/10 border border-[#EF3154]/30 rounded-xl space-y-1.5",
                  children: [
                    e.jsxDEV("p", { className: "font-bold text-[#EF3154] text-xs", children: "⚡ Mandatory Activation Rule:" }, void 0, false),
                    e.jsxDEV("p", { className: "text-[11px] leading-relaxed text-[#D1D1D6]", children: [
                      "The invited person must join and publish ",
                      e.jsxDEV("strong", { className: "text-white font-bold", children: "at least 1 post" }, void 0, false),
                      " for it to count as a verified invite."
                    ] }, void 0, true)
                  ]
                }, void 0, true),
                e.jsxDEV("p", {
                  className: "text-[10px] text-[#71717A] text-center pt-1",
                  children: "🔒 Protected by MediaDRM hardware fingerprinting. 1 invite per physical Android device."
                }, void 0, false)
              ]
            }, void 0, true),
            e.jsxDEV("button", {
              type: "button",
              onClick: () => setShowModal(false),
              className: "mt-1 w-full py-2 bg-[#25252A] hover:bg-[#323238] border border-[#3A3A42] text-white font-bold text-xs rounded-xl transition-colors cursor-pointer",
              children: "Got It"
            }, void 0, false)
          ]
        }, void 0, true)
      }, void 0, false)
    ]
  }, void 0, true);
};

const je=()=>{const{user:n,isAdmin:d,isSubAdmin:g,signOut:m}=I(),{theme:h,toggleTheme:N}=$(),{mode:p,setMode:s}=F(),i=W(),[bBiz,setBBiz]=l.useState(!1),a=()=>{const u=n!=null&&n.id?`/user/${n.id}`:"/profile";i(u)},o=u=>{if(!n){t("/menu"),i("/auth");return}u()};if(bBiz)return e.jsxDEV("div",{className:"min-h-screen bg-background flex flex-col text-foreground select-none",children:[e.jsxDEV("div",{className:"relative flex items-center justify-between h-16 px-4 border-b border-border bg-nav shrink-0",children:[e.jsxDEV("button",{onClick:()=>setBBiz(!1),"aria-label":"Back to Menu",className:"w-9 h-9 rounded-full bg-muted/40 hover:bg-muted active:scale-95 flex items-center justify-center text-foreground transition-all cursor-pointer",children:e.jsxDEV(Y,{size:18},void 0,!1)},void 0,!1),e.jsxDEV("span",{className:"font-heading text-lg tracking-wider uppercase text-foreground",children:"BanterLore Business"},void 0,!1),e.jsxDEV("div",{className:"w-9 h-9"},void 0,!1)]},void 0,!0),e.jsxDEV("div",{className:"flex-1 flex flex-col items-center justify-center px-6 text-center",children:[e.jsxDEV("div",{className:"w-20 h-20 rounded-2xl bg-primary/10 border border-primary/20 flex items-center justify-center mb-6 text-primary shadow-lg",children:e.jsxDEV(ae,{size:36},void 0,!1)},void 0,!1),e.jsxDEV("h1",{className:"font-heading text-2xl sm:text-3xl font-bold tracking-wider uppercase mb-3",children:"Banterlore business is coming soon"},void 0,!1),e.jsxDEV("p",{className:"text-muted-foreground text-sm max-w-sm leading-relaxed mb-8",children:"We are building dedicated tools for brands, creators, and entertainment partners to scale on BanterLore."},void 0,!1),e.jsxDEV("button",{onClick:()=>setBBiz(!1),className:"px-6 py-2.5 rounded-xl bg-muted hover:bg-muted/80 text-foreground font-heading uppercase tracking-wider text-sm transition-all",children:"Back to Menu"},void 0,!1)]},void 0,!0)]},void 0,!0);return e.jsxDEV("div",{className:"min-h-screen bg-background flex flex-col",children:[e.jsxDEV("div",{className:"relative flex items-center justify-between h-16 px-4 border-b border-border bg-nav shrink-0",children:[e.jsxDEV("button",{onClick:a,"aria-label":"Back to Profile",className:"w-9 h-9 rounded-full bg-muted/40 hover:bg-muted active:scale-95 flex items-center justify-center text-foreground transition-all cursor-pointer",children:e.jsxDEV(Y,{size:18},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:49,columnNumber:11},void 0)},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:44,columnNumber:9},void 0),e.jsxDEV("span",{className:"font-heading text-lg tracking-wider uppercase text-foreground",children:"Menu"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:51,columnNumber:9},void 0),e.jsxDEV("button",{onClick:a,"aria-label":"Close menu and return to profile",className:"w-9 h-9 rounded-full bg-muted/40 hover:bg-muted active:scale-95 flex items-center justify-center text-muted-foreground hover:text-foreground transition-all cursor-pointer",children:e.jsxDEV(Z,{size:18},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:57,columnNumber:11},void 0)},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:52,columnNumber:9},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:43,columnNumber:7},void 0),e.jsxDEV("div",{className:"flex-1 overflow-y-auto px-5 py-6",children:[e.jsxDEV("div",{className:"flex flex-col items-center gap-3 pb-5 mb-4 border-b border-border",children:[e.jsxDEV(q,{size:"lg"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:65,columnNumber:11},void 0),e.jsxDEV("div",{className:"w-full max-w-[280px]",children:n?e.jsxDEV(fe,{},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:68,columnNumber:15},void 0):e.jsxDEV("button",{type:"button",onClick:()=>{t("/menu"),i("/auth")},className:"w-full flex items-center gap-3 px-3 py-2.5 rounded-xl border border-border bg-muted/40 hover:bg-muted transition-colors",children:[e.jsxDEV("div",{className:"h-8 w-8 rounded-full bg-primary/10 text-primary flex items-center justify-center shrink-0",children:e.jsxDEV(w,{size:14},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:79,columnNumber:19},void 0)},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:78,columnNumber:17},void 0),e.jsxDEV("span",{className:"flex-1 min-w-0 text-left font-heading text-sm tracking-wider uppercase text-foreground truncate",children:"Log In"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:81,columnNumber:17},void 0),e.jsxDEV(T,{size:16,className:"text-muted-foreground"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:84,columnNumber:17},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:70,columnNumber:15},void 0)},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:66,columnNumber:11},void 0),e.jsxDEV(MenuInviteProgressCard,{userId:n==null?void 0:n.id,userEmail:n==null?void 0:n.email,isVerified:n==null?void 0:n.is_verified},void 0,!1)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:64,columnNumber:9},void 0),e.jsxDEV("div",{className:"flex flex-col gap-1",children:[e.jsxDEV("button",{type:"button",onClick:()=>o(()=>{t("/menu"),i("/transactions")}),className:"flex items-center gap-3 font-heading text-lg tracking-wider uppercase text-foreground/80 hover:text-primary transition-colors text-left py-2 px-3 rounded-lg hover:bg-muted/60 w-full",children:[e.jsxDEV(k,{size:18},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:100,columnNumber:13},void 0)," Transactions"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:92,columnNumber:11},void 0),e.jsxDEV("button",{type:"button",onClick:()=>o(()=>Q()),className:"flex items-center gap-3 font-heading text-lg tracking-wider uppercase text-foreground/80 hover:text-primary transition-colors text-left py-2 px-3 rounded-lg hover:bg-muted/60 w-full",children:[e.jsxDEV(A,{size:18,className:"text-primary"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:109,columnNumber:13},void 0)," Account Recovery Phone"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:104,columnNumber:11},void 0),e.jsxDEV("button",{type:"button",onClick:()=>o(()=>{t("/menu"),i("/artist-profile")}),className:"flex items-center gap-3 font-heading text-lg tracking-wider uppercase text-foreground/80 hover:text-primary transition-colors text-left py-2 px-3 rounded-lg hover:bg-muted/60 w-full",children:[e.jsxDEV(S,{size:18,className:"text-primary"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:122,columnNumber:13},void 0)," Artist Profile"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:114,columnNumber:11},void 0),e.jsxDEV("button",{type:"button",onClick:()=>setBBiz(!0),className:"flex items-center gap-3 font-heading text-lg tracking-wider uppercase text-foreground/80 hover:text-primary transition-colors text-left py-2 px-3 rounded-lg hover:bg-muted/60 w-full",children:[e.jsxDEV(ae,{size:18,className:"text-primary"},void 0,!1)," BanterLore Business"]},void 0,!0),e.jsxDEV("button",{type:"button",onClick:()=>o(()=>{t("/menu"),i("/blocked-users")}),className:"flex items-center gap-3 font-heading text-lg tracking-wider uppercase text-foreground/80 hover:text-primary transition-colors text-left py-2 px-3 rounded-lg hover:bg-muted/60 w-full",children:[e.jsxDEV(J,{size:18},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:134,columnNumber:13},void 0)," Blocked Users"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:126,columnNumber:11},void 0),e.jsxDEV("button",{type:"button",onClick:()=>o(()=>{t("/menu"),i("/history")}),className:"flex items-center gap-3 font-heading text-lg tracking-wider uppercase text-foreground/80 hover:text-primary transition-colors text-left py-2 px-3 rounded-lg hover:bg-muted/60 w-full",children:[e.jsxDEV(ee,{size:18},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:147,columnNumber:13},void 0)," History"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:139,columnNumber:11},void 0),!H()&&e.jsxDEV("button",{type:"button",onClick:()=>K(),className:"flex items-center justify-between font-heading text-base tracking-wider uppercase text-primary bg-primary/10 hover:bg-primary/20 transition-colors text-left py-2.5 px-3 rounded-xl border border-primary/20 w-full my-1",children:[e.jsxDEV("div",{className:"flex items-center gap-2.5",children:[e.jsxDEV(ne,{size:18,className:"text-primary shrink-0"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:158,columnNumber:17},void 0),e.jsxDEV("span",{children:"Open in BanterLore App"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:159,columnNumber:17},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:157,columnNumber:15},void 0),e.jsxDEV("span",{className:"text-[10px] bg-primary text-primary-foreground font-bold px-2 py-0.5 rounded-full",children:"Google Play"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:161,columnNumber:15},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:152,columnNumber:13},void 0),e.jsxDEV("div",{className:"border-t border-border pt-3 mt-2",children:[e.jsxDEV("p",{className:"px-3 text-[10px] font-heading tracking-widest uppercase text-muted-foreground mb-2",children:"Help & Info"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:169,columnNumber:13},void 0),e.jsxDEV("div",{className:"flex flex-col gap-1",children:[e.jsxDEV(c,{to:"/learn",onClick:()=>t("/menu"),className:"flex items-center gap-3 font-heading text-base tracking-wider uppercase text-foreground/80 hover:text-primary transition-colors py-2 px-3 rounded-lg hover:bg-muted/60",children:[e.jsxDEV(re,{size:18},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:174,columnNumber:17},void 0)," Learn"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:171,columnNumber:15},void 0),e.jsxDEV(c,{to:"/support",onClick:()=>t("/menu"),className:"flex items-center gap-3 font-heading text-base tracking-wider uppercase text-foreground/80 hover:text-primary transition-colors py-2 px-3 rounded-lg hover:bg-muted/60",children:[e.jsxDEV(te,{size:18},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:179,columnNumber:17},void 0)," Support"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:176,columnNumber:15},void 0),e.jsxDEV(c,{to:"/about",onClick:()=>t("/menu"),className:"flex items-center gap-3 font-heading text-base tracking-wider uppercase text-foreground/80 hover:text-primary transition-colors py-2 px-3 rounded-lg hover:bg-muted/60",children:[e.jsxDEV(ie,{size:18},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:184,columnNumber:17},void 0)," About"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:181,columnNumber:15},void 0),e.jsxDEV(c,{to:"/terms",onClick:()=>t("/menu"),className:"flex items-center gap-3 font-heading text-base tracking-wider uppercase text-foreground/80 hover:text-primary transition-colors py-2 px-3 rounded-lg hover:bg-muted/60",children:[e.jsxDEV(ue,{size:18},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:189,columnNumber:17},void 0)," Terms of Use"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:186,columnNumber:15},void 0),e.jsxDEV(c,{to:"/terms#revenue-streams",onClick:()=>t("/menu"),className:"flex items-center gap-3 font-heading text-base tracking-wider uppercase text-foreground/80 hover:text-primary transition-colors py-2 px-3 rounded-lg hover:bg-muted/60",children:[e.jsxDEV(k,{size:18},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:194,columnNumber:17},void 0)," Revenue Streams & Terms"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:191,columnNumber:15},void 0),e.jsxDEV(c,{to:"/music-terms",onClick:()=>t("/menu"),className:"flex items-center gap-3 font-heading text-base tracking-wider uppercase text-foreground/80 hover:text-primary transition-colors py-2 px-3 rounded-lg hover:bg-muted/60",children:[e.jsxDEV(S,{size:18},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:199,columnNumber:17},void 0)," Music Terms & Conditions"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:196,columnNumber:15},void 0),e.jsxDEV(c,{to:"/privacy",onClick:()=>t("/menu"),className:"flex items-center gap-3 font-heading text-base tracking-wider uppercase text-foreground/80 hover:text-primary transition-colors py-2 px-3 rounded-lg hover:bg-muted/60",children:[e.jsxDEV(A,{size:18},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:204,columnNumber:17},void 0)," Privacy Policy"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:201,columnNumber:15},void 0),e.jsxDEV(c,{to:"/child-safety",onClick:()=>t("/menu"),className:"flex items-center gap-3 font-heading text-base tracking-wider uppercase text-foreground/80 hover:text-primary transition-colors py-2 px-3 rounded-lg hover:bg-muted/60",children:[e.jsxDEV(ce,{size:18},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:209,columnNumber:17},void 0)," Child Safety"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:206,columnNumber:15},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:170,columnNumber:13},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:168,columnNumber:11},void 0),e.jsxDEV("div",{className:"border-t border-border pt-3 mt-2",children:[e.jsxDEV("p",{className:"font-heading text-xs tracking-wider uppercase text-muted-foreground px-3 mb-2",children:"Navigation Mode"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:216,columnNumber:13},void 0),e.jsxDEV("div",{className:"px-3",children:[e.jsxDEV("div",{className:"grid grid-cols-2 gap-2 p-1 bg-muted/60 rounded-xl border border-border",children:[e.jsxDEV("button",{type:"button",onClick:()=>s("scroll"),className:`flex items-center justify-center gap-2 py-2 px-3 rounded-lg text-xs font-heading uppercase tracking-wider transition-all ${p==="scroll"?"bg-primary text-primary-foreground font-bold shadow-sm":"text-muted-foreground hover:text-foreground hover:bg-muted/40"}`,children:[e.jsxDEV(se,{size:15},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:228,columnNumber:19},void 0),e.jsxDEV("span",{children:"Scroll"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:229,columnNumber:19},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:219,columnNumber:17},void 0),e.jsxDEV("button",{type:"button",onClick:()=>s("swipe"),className:`flex items-center justify-center gap-2 py-2 px-3 rounded-lg text-xs font-heading uppercase tracking-wider transition-all ${p==="swipe"?"bg-primary text-primary-foreground font-bold shadow-sm":"text-muted-foreground hover:text-foreground hover:bg-muted/40"}`,children:[e.jsxDEV(oe,{size:15},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:240,columnNumber:19},void 0),e.jsxDEV("span",{children:"Swipe"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:241,columnNumber:19},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:231,columnNumber:17},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:218,columnNumber:15},void 0),e.jsxDEV("p",{className:"text-[11px] text-muted-foreground mt-2 px-1",children:p==="scroll"?"Horizontal scroll with 3D cube rotation between posts (like WhatsApp status).":"Swipe gestures in all directions."},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:244,columnNumber:15},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:217,columnNumber:13},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:215,columnNumber:11},void 0),e.jsxDEV("div",{className:"border-t border-border pt-3 mt-2",children:[e.jsxDEV("p",{className:"font-heading text-xs tracking-wider uppercase text-muted-foreground px-3 mb-2",children:"Appearance"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:254,columnNumber:13},void 0),e.jsxDEV("button",{onClick:N,role:"switch","aria-checked":h==="dark","aria-label":"Dark mode toggle",className:"w-full flex items-center justify-between py-2.5 px-3 rounded-xl hover:bg-muted/60 transition-colors group",children:[e.jsxDEV("div",{className:"flex items-center gap-3",children:[e.jsxDEV("div",{className:"w-9 h-9 rounded-full bg-muted flex items-center justify-center shrink-0 text-foreground transition-colors",children:e.jsxDEV(le,{size:18},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:264,columnNumber:19},void 0)},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:263,columnNumber:17},void 0),e.jsxDEV("div",{className:"text-left",children:[e.jsxDEV("p",{className:"font-heading text-base font-semibold tracking-wide text-foreground",children:"Dark mode"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:267,columnNumber:19},void 0),e.jsxDEV("p",{className:"text-xs text-muted-foreground font-sans",children:h==="dark"?"On":"Off"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:268,columnNumber:19},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:266,columnNumber:17},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:262,columnNumber:15},void 0),e.jsxDEV("div",{className:`w-12 h-7 rounded-full p-0.5 transition-colors duration-200 ease-in-out shrink-0 flex items-center ${h==="dark"?"bg-primary justify-end":"bg-muted-foreground/30 justify-start"}`,children:e.jsxDEV("div",{className:"w-6 h-6 rounded-full bg-white shadow-sm transition-transform"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:280,columnNumber:17},void 0)},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:275,columnNumber:15},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:255,columnNumber:13},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:253,columnNumber:11},void 0),d&&e.jsxDEV("div",{className:"border-t border-border pt-3 mt-2",children:e.jsxDEV(c,{to:"/cesium-7",className:"font-heading text-lg tracking-wider uppercase text-secondary hover:text-secondary/80 transition-colors flex items-center gap-3 py-2 px-3 bg-muted/60 rounded-lg w-full",children:[e.jsxDEV(ae,{size:18},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:292,columnNumber:17},void 0)," Cesium-7"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:288,columnNumber:15},void 0)},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:287,columnNumber:13},void 0),e.jsxDEV("div",{className:"border-t border-border pt-3 mt-2",children:n?e.jsxDEV(e.Fragment,{children:[e.jsxDEV(c,{to:"/delete-account",onClick:()=>t("/menu"),className:"font-heading text-lg tracking-wider uppercase text-destructive/90 hover:text-destructive transition-colors text-left flex items-center gap-3 py-2 px-3 rounded-lg hover:bg-muted/60 mb-2",children:[e.jsxDEV(me,{size:18},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:306,columnNumber:17},void 0)," Delete Account"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:301,columnNumber:15},void 0),e.jsxDEV("button",{onClick:async()=>{sessionStorage.removeItem("banterlore_security_verified"),await m(),i("/auth")},className:"font-heading text-lg tracking-wider uppercase text-muted-foreground hover:text-primary transition-colors text-left flex items-center gap-3 py-2 px-3 bg-muted/60 rounded-lg w-full",children:[e.jsxDEV(de,{size:18},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:316,columnNumber:17},void 0)," Sign Out"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:308,columnNumber:15},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:300,columnNumber:15},void 0):e.jsxDEV("button",{onClick:()=>{t("/menu"),i("/auth")},className:"font-heading text-lg tracking-wider uppercase text-primary transition-colors text-left flex items-center gap-3 py-2 px-3 bg-muted/60 rounded-lg w-full",children:[e.jsxDEV(he,{size:18},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:327,columnNumber:17},void 0)," Sign In"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:320,columnNumber:15},void 0)},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:298,columnNumber:11},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:90,columnNumber:9},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:62,columnNumber:7},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Menu.tsx",lineNumber:41,columnNumber:5},void 0)};export{je as default};
