import{M as cr,j as e,P as _r,Q as Gr,B as G,R as zr,E as Lr,u as Ur,U as Ar,W as Tr,s as N,L as v,X as w,I as U,T as Rr,v as Ne,w as xe,x as ge,y as ve,z as A,Y as Ve,Z as ir,_ as Pe,$ as k,a0 as ye,a1 as Ir,a2 as nr,a3 as lr,a4 as Or,a5 as sr,a6 as Fr,J as ie,a7 as Br,a8 as Mr,a9 as $r,aa as qr,ab as Wr,ac as Yr,ad as Hr,F as Jr,G as Xr,ae as Zr}from"./index-BlZXKlh4.js";import{r as l,S as Kr,cl as _BlGrid,o as Qr,F as ei,p as ri,q as ii,A as ni,t as li,b1 as M,U as le,bl as si,bd as ti,aM as oi,aq as ci,ac as ur,M as ar,a9 as mr,x as ui,X as we,K as ai,v as mi,I as di,b3 as fi,e as tr,br as je,bp as hi,G as bi,B as pi,C as ChvDown,d as ChkIcon,by as PencilIcon}from"./vendor-lucide-DK1Ma6XY.js";import{I as xi}from"./ImageCropperModal-jkZapl-J.js";import"./vendor-recharts-DYZCVu2z.js";import"./vendor-supabase-f4bNl52y.js";import"./vendor-firebase-CGblQaaN.js";const InviteProgressBarGuestCard = ({ onClickAuth }) => {
  const nav = cr();
  const [copied, setCopied] = l.useState(false);
  const [dropdownOpen, setDropdownOpen] = l.useState(false);
  const [dismissed, setDismissed] = l.useState(() => {
    try { return localStorage.getItem("banterlore_invite_profile_dismissed") === "true"; } catch (_) { return false; }
  });
  const [systemStopped, setSystemStopped] = l.useState(() => {
    try { return localStorage.getItem("banterlore_invites_system_stopped") === "true"; } catch (_) { return false; }
  });
  l.useEffect(() => {
    const onStopped = () => setSystemStopped(true);
    window.addEventListener("banterlore:invites_system_stopped", onStopped);
    return () => window.removeEventListener("banterlore:invites_system_stopped", onStopped);
  }, []);
  if (systemStopped || dismissed) return null;
  const inviteUrl = "https://banterlore.app/join";
  const handleCopy = async () => { if (typeof onClickAuth === "function") { onClickAuth(); return; } nav("/auth"); return;
    try {
      if (window.AndroidBridge && window.AndroidBridge.copyToClipboard) {
        window.AndroidBridge.copyToClipboard(inviteUrl);
      } else if (navigator.clipboard && navigator.clipboard.writeText) {
        await navigator.clipboard.writeText(inviteUrl);
      } else {
        const el = document.createElement("input");
        el.value = inviteUrl;
        document.body.appendChild(el);
        el.select();
        document.execCommand("copy");
        document.body.removeChild(el);
      }
      setCopied(true);
      setTimeout(() => setCopied(false), 2500);
    } catch (_) {}
  };
  const handleDismiss = () => {
    try { localStorage.setItem("banterlore_invite_profile_dismissed", "true"); } catch (_) {}
    setDismissed(true);
  };
  return e.jsxDEV("div", {
    style: { background: "linear-gradient(135deg, #1C1C22 0%, #121216 100%)", border: "1px solid #2D2D35", color: "#FFFFFF", borderRadius: "16px", padding: "12px", marginTop: "12px", width: "100%", textAlign: "left", boxShadow: "0 8px 20px rgba(0,0,0,0.35)" },
    children: [
      e.jsxDEV("div", {
        style: { display: "flex", alignItems: "center", justifyContent: "space-between", gap: "8px" },
        children: [
          e.jsxDEV("div", {
            style: { display: "flex", alignItems: "center", gap: "6px", minWidth: 0 },
            children: [
              e.jsxDEV("span", { style: { fontSize: "14px" }, children: "🎁" }, void 0, false),
              e.jsxDEV("span", { style: { fontWeight: 700, fontSize: "12px", color: "#FFFFFF", letterSpacing: "0.02em" }, children: "Invite Friends" }, void 0, false),
              e.jsxDEV("span", { style: { fontSize: "11px", fontWeight: 700, color: "#6BD6B0", background: "rgba(107,214,176,0.14)", border: "1px solid rgba(107,214,176,0.35)", borderRadius: "999px", padding: "1px 8px" }, children: "0 / 10" }, void 0, false)
            ]
          }, void 0, true),
          e.jsxDEV("div", {
            style: { display: "flex", alignItems: "center", gap: "6px", flexShrink: 0 },
            children: [
              e.jsxDEV("button", {
                type: "button",
                onClick: () => nav("/menu?invite=open"),
                style: { padding: "3px 8px", borderRadius: "8px", background: "rgba(239,49,84,0.16)", border: "1px solid rgba(239,49,84,0.38)", color: "#FF6B86", fontSize: "11px", fontWeight: 700, cursor: "pointer" },
                children: "More ➔"
              }, void 0, false),
              e.jsxDEV("button", {
                type: "button",
                onClick: handleDismiss,
                "aria-label": "Hide invite progress",
                style: { width: "24px", height: "24px", borderRadius: "999px", background: "#25252A", border: "1px solid #3A3A42", color: "#D4D4D8", fontSize: "11px", fontWeight: 700, cursor: "pointer", display: "flex", alignItems: "center", justifyContent: "center" },
                children: "✕"
              }, void 0, false)
            ]
          }, void 0, true)
        ]
      }, void 0, true),
      e.jsxDEV("div", {
        style: { marginTop: "8px", width: "100%", height: "8px", background: "#25252A", borderRadius: "999px", overflow: "hidden", border: "1px solid #33333A" },
        children: e.jsxDEV("div", {
          style: { width: "4%", height: "100%", background: "linear-gradient(90deg, #EF3154, #F4AE53, #6BD6B0)", borderRadius: "999px" }
        }, void 0, false)
      }, void 0, false),

    ]
  }, void 0, true);
};const gi=()=>{const i=cr(),[D,T]=l.useState("created"),[o,R]=l.useState("recents"),c=()=>{zr("/profile"),i("/auth")},m=[{key:"recents",Icon:_BlGrid,title:"Recent Media",aria:"Recents"},{key:"music",Icon:Qr,title:"Songs",aria:"Songs"},{key:"movies",Icon:ei,title:"Movies",aria:"Movies"},{key:"shop",Icon:ri,title:"BanterLore Shop",aria:"Shop"},{key:"live",Icon:ii,title:"Live Streams",aria:"Live Streams"}],se=m.find(a=>a.key===o)??m[0];return e.jsxDEV("div",{className:"fixed inset-0 z-[70] bg-background text-foreground overflow-y-auto pb-24 selection:bg-primary/20",children:[e.jsxDEV("div",{className:"relative h-44 overflow-hidden",children:[e.jsxDEV("button",{onClick:()=>_r(i,"/"),"aria-label":"Back",className:"absolute top-4 left-4 z-20 w-10 h-10 rounded-full bg-background/80 hover:bg-background backdrop-blur-md flex items-center justify-center text-foreground shadow-md transition-all active:scale-95 border border-border/40",children:e.jsxDEV(ni,{size:18},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:42,columnNumber:11},void 0)},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:37,columnNumber:9},void 0),e.jsxDEV("div",{className:"w-full h-full bg-gradient-to-br from-primary/30 via-primary/10 to-background",children:e.jsxDEV("div",{className:"absolute inset-0 bg-[radial-gradient(ellipse_at_top,_var(--tw-gradient-stops))] from-primary/20 to-transparent"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:46,columnNumber:11},void 0)},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:45,columnNumber:9},void 0),e.jsxDEV("div",{className:"absolute inset-0 bg-gradient-to-b from-black/30 to-transparent"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:48,columnNumber:9},void 0),e.jsxDEV("button",{onClick:()=>{Gr("/profile"),i("/menu")},"aria-label":"Open menu",className:"absolute top-4 right-4 z-20 w-10 h-10 rounded-full bg-background/80 hover:bg-background backdrop-blur-md flex items-center justify-center text-foreground shadow-md transition-all active:scale-95 border border-border/40",children:e.jsxDEV(li,{size:18},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:58,columnNumber:11},void 0)},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:50,columnNumber:9},void 0),e.jsxDEV("button",{type:"button",onClick:c,"aria-label":"Change cover photo",className:"absolute bottom-3 right-3 z-30 w-10 h-10 rounded-full bg-primary text-primary-foreground border-2 border-card shadow-lg flex items-center justify-center hover:scale-105 active:scale-95 transition-transform",children:e.jsxDEV(M,{size:16},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:67,columnNumber:11},void 0)},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:61,columnNumber:9},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:36,columnNumber:7},void 0),e.jsxDEV("div",{className:"max-w-lg mx-auto px-4 -mt-16 relative z-10",children:[e.jsxDEV("div",{className:"bg-card border border-border rounded-2xl shadow-sm",children:e.jsxDEV("div",{className:"flex flex-col items-center pt-0 pb-4 px-4",children:[e.jsxDEV("div",{className:"relative",children:[e.jsxDEV("div",{onClick:c,className:"w-28 h-28 -mt-14 rounded-2xl border-4 border-card overflow-hidden bg-muted shadow-lg cursor-pointer transition-all hover:ring-2 hover:ring-primary/50 ring-2 ring-emerald-500 shadow-[0_0_18px_rgba(34,197,94,0.45)] flex items-center justify-center",children:e.jsxDEV("div",{className:"w-full h-full flex items-center justify-center bg-primary/10",children:e.jsxDEV(le,{size:38,className:"text-primary/70"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:82,columnNumber:19},void 0)},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:81,columnNumber:17},void 0)},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:77,columnNumber:15},void 0),e.jsxDEV("button",{type:"button",onClick:c,"aria-label":"Change avatar",className:"absolute -bottom-1 -left-1 w-8 h-8 rounded-full bg-primary text-primary-foreground border-2 border-card shadow-md flex items-center justify-center hover:scale-105 active:scale-95 transition-transform",children:e.jsxDEV(M,{size:14},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:92,columnNumber:17},void 0)},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:86,columnNumber:15},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:76,columnNumber:13},void 0),e.jsxDEV("button",{type:"button",onClick:c,className:"font-display text-xl font-bold text-foreground mt-3 tracking-wide hover:text-primary transition-colors",children:"Log In"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:97,columnNumber:13},void 0),e.jsxDEV("button",{type:"button",onClick:c,className:"text-sm mt-0.5 px-2 py-0.5 rounded-md text-muted-foreground hover:text-primary transition-colors font-sans",children:"@login"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:104,columnNumber:13},void 0),e.jsxDEV("div",{className:"grid grid-cols-2 gap-2 w-full mt-3",children:[e.jsxDEV(G,{size:"sm",variant:"outline",onClick:c,className:"gap-1.5",children:[e.jsxDEV(si,{size:14},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:120,columnNumber:17},void 0)," Edit"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:114,columnNumber:15},void 0),e.jsxDEV(G,{size:"sm",variant:"outline",onClick:c,className:"gap-1.5",children:[e.jsxDEV(ti,{size:14},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:128,columnNumber:17},void 0)," Dashboard"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:122,columnNumber:15},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:113,columnNumber:13},void 0), e.jsxDEV(InviteProgressBarGuestCard, { onClickAuth: c }, void 0, false, { fileName: "/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx", lineNumber: 130, columnNumber: 13 }, void 0),e.jsxDEV("div",{className:"flex items-center justify-around w-full mt-4 py-2 border-y border-border/40 text-center",children:[e.jsxDEV("button",{type:"button",onClick:c,className:"flex flex-col items-center hover:opacity-80 transition-opacity",children:[e.jsxDEV("span",{className:"font-display text-lg font-bold text-foreground",children:"0"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:149,columnNumber:17},void 0),e.jsxDEV("span",{className:"text-[10px] font-heading tracking-wider uppercase text-muted-foreground flex items-center gap-1",children:[e.jsxDEV(ci,{size:11},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:151,columnNumber:19},void 0)," Following"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:150,columnNumber:17},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:144,columnNumber:15},void 0),e.jsxDEV("button",{type:"button",onClick:c,className:"flex flex-col items-center hover:opacity-80 transition-opacity",children:[e.jsxDEV("span",{className:"font-display text-lg font-bold text-foreground",children:"0"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:139,columnNumber:17},void 0),e.jsxDEV("span",{className:"text-[10px] font-heading tracking-wider uppercase text-muted-foreground flex items-center gap-1",children:[e.jsxDEV(oi,{size:11},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:141,columnNumber:19},void 0)," Followers"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:140,columnNumber:17},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:134,columnNumber:15},void 0),e.jsxDEV("button",{type:"button",onClick:c,className:"flex flex-col items-center hover:opacity-80 transition-opacity",children:[e.jsxDEV("span",{className:"font-display text-lg font-bold text-foreground",children:"0"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:159,columnNumber:17},void 0),e.jsxDEV("span",{className:"text-[10px] font-heading tracking-wider uppercase text-muted-foreground flex items-center gap-1",children:[e.jsxDEV(ur,{size:11},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:161,columnNumber:19},void 0)," Subscribers"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:160,columnNumber:17},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:154,columnNumber:15},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:133,columnNumber:13},void 0),e.jsxDEV("div",{className:"flex flex-wrap items-center gap-2 mt-3 justify-center",children:[e.jsxDEV("button",{type:"button",onClick:c,className:"flex items-center gap-1.5 px-3 py-1.5 rounded-full bg-primary/10 text-primary text-xs font-medium hover:bg-primary/20 transition-colors",children:[e.jsxDEV(ar,{size:12},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:173,columnNumber:17},void 0)," Location"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:168,columnNumber:15},void 0),e.jsxDEV("button",{type:"button",onClick:c,className:"flex items-center gap-1.5 px-3 py-1.5 rounded-full bg-accent/50 text-accent-foreground text-xs font-medium hover:bg-accent transition-colors",children:[e.jsxDEV(le,{size:12},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:180,columnNumber:17},void 0)," Gender"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:175,columnNumber:15},void 0),e.jsxDEV("button",{type:"button",onClick:c,className:"flex items-center gap-1.5 px-3 py-1.5 rounded-full bg-muted text-muted-foreground text-xs font-medium hover:bg-muted/80 transition-colors",children:"••• More"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:182,columnNumber:15},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:167,columnNumber:13},void 0),e.jsxDEV("p",{className:"text-sm text-foreground/70 leading-relaxed text-center italic mt-3",children:'"Sign in to customize your profile"'},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:192,columnNumber:13},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:74,columnNumber:11},void 0)},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:73,columnNumber:9},void 0),e.jsxDEV("div",{className:"mt-6",children:[e.jsxDEV("div",{className:"grid grid-cols-2 p-1 mb-4 rounded-xl bg-muted/50 border border-border",children:["created","activity"].map(a=>e.jsxDEV("button",{type:"button",onClick:()=>T(a),className:`py-2 rounded-lg font-heading text-xs tracking-[0.18em] uppercase transition-all ${D===a?"bg-primary text-primary-foreground shadow":"text-muted-foreground hover:text-foreground"}`,children:a==="created"?"Created":"Activity"},a,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:202,columnNumber:15},void 0))},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:200,columnNumber:11},void 0),e.jsxDEV("div",{className:"grid grid-cols-5 w-full mb-4 px-1",children:m.map(({key:a,Icon:$,aria:I})=>{const E=o===a;return e.jsxDEV("button",{type:"button",onClick:()=>R(a),"aria-label":I,className:"flex items-center justify-center py-2 bg-transparent border-0 outline-none focus-visible:ring-2 focus-visible:ring-primary/60 rounded-md",children:e.jsxDEV($,{size:E?26:22,className:`transition-all duration-200 ${E?"text-primary scale-110":"text-muted-foreground/60 hover:text-foreground"}`,style:{filter:E?"drop-shadow(0 1px 2px rgba(0,0,0,0.85)) drop-shadow(0 0 6px hsl(var(--primary) / 0.55))":void 0}},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:229,columnNumber:19},void 0)},a,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:222,columnNumber:17},void 0)})},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:218,columnNumber:11},void 0),e.jsxDEV("div",{className:"mb-4",children:e.jsxDEV("h2",{className:"font-heading text-lg tracking-[0.2em] uppercase text-primary inline-block relative pb-1 border-b-2 border-primary",children:se.title},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:247,columnNumber:13},void 0)},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:246,columnNumber:11},void 0),e.jsxDEV("div",{className:"py-14 px-4 flex flex-col items-center justify-center text-center space-y-3 rounded-2xl border border-dashed border-border/80 bg-card/40 shadow-2xs",children:[e.jsxDEV("div",{className:"w-12 h-12 rounded-full bg-muted/60 flex items-center justify-center text-muted-foreground",children:e.jsxDEV(mr,{size:22,className:"opacity-70"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:255,columnNumber:15},void 0)},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:254,columnNumber:13},void 0),e.jsxDEV("p",{className:"font-heading text-sm uppercase tracking-wider text-muted-foreground",children:"Login to see content"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:257,columnNumber:13},void 0),e.jsxDEV(G,{size:"sm",onClick:c,className:"font-heading text-xs uppercase tracking-wider gap-1.5 mt-1",children:[e.jsxDEV(ui,{size:14},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:265,columnNumber:15},void 0)," Log In"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:260,columnNumber:13},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:253,columnNumber:11},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:199,columnNumber:9},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:72,columnNumber:7},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/components/profile/GuestProfileView.tsx",lineNumber:34,columnNumber:5},void 0)},or=[{label:"3-20 characters",test:i=>i.length>=3&&i.length<=20},{label:"Only letters, numbers, underscores, periods",test:i=>/^[a-zA-Z0-9_.]+$/.test(i)},{label:"Starts with a letter",test:i=>/^[a-zA-Z]/.test(i)},{label:"No consecutive periods/underscores",test:i=>!/[_.]{2,}/.test(i)}]
;
const _fmtTaxLabel = (s) => s ? String(s).replace(/_/g, " ").replace(/\b\w/g, c => c.toUpperCase()) : "";
const _fmtGenderLabel = (g) => {
  const v0 = String(g || "").trim().toLowerCase();
  return v0 === "male" ? "Male" : v0 === "female" ? "Female" : v0 === "other" ? "Other" : v0 === "prefer_not_to_say" ? "Prefer not to say" : "Not set";
};
const _navModeOptions = [
  { id: "vertical", title: "Vertical Scroll", badge: "Default", desc: "Swipe up and down between posts. Pull down at the top to refresh." },
  { id: "horizontal", title: "Horizontal Scroll", badge: null, desc: "Swipe left and right between posts. Pull finger up-to-down to refresh any feed." },
  { id: "swipe", title: "All-Around Swipe", badge: null, desc: "Swipe post cards in any direction to explore." }
];
const _genderOptions = [
  { value: "male", label: "Male" },
  { value: "female", label: "Female" },
  { value: "other", label: "Other" },
  { value: "prefer_not_to_say", label: "Prefer not to say" }
];

const AccordionDropdownRow = ({ id, openId, onToggle, title, subtitle, valueLabel, badgeTone = "muted", disabled = false, icon: IconComp, children, testTag }) => {
  const isOpen = !disabled && openId === id;
  const pillCls = badgeTone === "primary"
    ? "bg-primary/15 text-primary border-primary/30"
    : badgeTone === "yes"
      ? "bg-emerald-500/15 text-emerald-500 border-emerald-500/30"
      : badgeTone === "no"
        ? "bg-muted text-muted-foreground border-border"
        : "bg-muted/80 text-foreground border-border";
  return e.jsxDEV("div", {
    className: `rounded-xl border transition-colors ${isOpen ? "border-primary/50 bg-muted/40" : "border-border bg-muted/25"} ${disabled ? "opacity-75" : ""}`,
    children: [
      e.jsxDEV("button", {
        type: "button",
        disabled,
        onClick: () => { if (!disabled) onToggle(id); },
        "aria-expanded": isOpen,
        "data-testid": testTag || `accordion_${id}`,
        className: "w-full min-h-[52px] px-3.5 py-2.5 flex items-center justify-between gap-3 text-left cursor-pointer disabled:cursor-not-allowed",
        children: [
          e.jsxDEV("div", {
            className: "min-w-0 flex-1",
            children: [
              e.jsxDEV("p", {
                className: "text-sm font-medium text-foreground flex items-center gap-1.5",
                children: [IconComp ? e.jsxDEV(IconComp, { size: 14, className: "text-primary shrink-0" }, void 0, false) : null, e.jsxDEV("span", { className: "truncate", children: title }, void 0, false)]
              }, void 0, true),
              subtitle ? e.jsxDEV("p", { className: "text-[11px] text-muted-foreground mt-0.5 leading-snug", children: subtitle }, void 0, false) : null
            ]
          }, void 0, true),
          e.jsxDEV("div", {
            className: "flex items-center gap-2 shrink-0",
            children: [
              e.jsxDEV("span", { className: `text-[11px] font-semibold px-2.5 py-1 rounded-full border ${pillCls}`, children: valueLabel }, void 0, false),
              !disabled ? e.jsxDEV(ChvDown, { size: 16, className: `text-muted-foreground transition-transform duration-200 ${isOpen ? "rotate-180 text-primary" : ""}` }, void 0, false) : null
            ]
          }, void 0, true)
        ]
      }, void 0, true),
      isOpen ? e.jsxDEV("div", {
        className: "px-3.5 pb-3 pt-1 border-t border-border/60 space-y-1.5",
        children
      }, void 0, false) : null
    ]
  }, void 0, true);
};

const YesNoDropdownRow = ({ id, openId, onToggle, title, subtitle, value, onSelect, disabled = false, saving = false, icon, testTag }) => {
  return e.jsxDEV(AccordionDropdownRow, {
    id,
    openId,
    onToggle,
    title,
    subtitle,
    valueLabel: saving ? "Saving..." : (value ? "Yes" : "No"),
    badgeTone: value ? "yes" : "no",
    disabled: disabled || saving,
    icon,
    testTag,
    children: [
      { label: "Yes", val: true },
      { label: "No", val: false }
    ].map(opt => {
      const active = value === opt.val;
      return e.jsxDEV("button", {
        type: "button",
        onClick: () => { onToggle(null); onSelect(opt.val); },
        className: `w-full min-h-[48px] px-3 py-2 rounded-lg border text-left flex items-center justify-between text-xs font-semibold transition-colors cursor-pointer ${active ? "bg-primary/12 border-primary text-primary" : "bg-background/70 border-border text-foreground hover:bg-muted"}`,
        children: [
          e.jsxDEV("span", { children: opt.label }, void 0, false),
          active ? e.jsxDEV(ChkIcon, { size: 15, className: "text-primary" }, void 0, false) : null
        ]
      }, opt.label, true);
    })
  }, void 0, false);
};

const SummaryEditRow = ({ label, value, placeholder = "Not set", sublabel = null, onEdit, icon: IconComp, testTag }) => {
  return e.jsxDEV("div", {
    className: "rounded-xl border border-border bg-muted/25 px-3.5 py-2.5 flex items-center justify-between gap-3 min-h-[56px]",
    children: [
      e.jsxDEV("div", {
        className: "min-w-0 flex-1",
        children: [
          e.jsxDEV("p", {
            className: "font-heading text-[11px] tracking-wider uppercase text-muted-foreground flex items-center gap-1.5",
            children: [IconComp ? e.jsxDEV(IconComp, { size: 12, className: "text-primary shrink-0" }, void 0, false) : null, label]
          }, void 0, true),
          e.jsxDEV("p", {
            className: `text-sm mt-0.5 break-words ${value ? "text-foreground font-medium" : "text-muted-foreground italic"}`,
            children: value || placeholder
          }, void 0, false),
          sublabel ? e.jsxDEV("p", { className: "text-[11px] text-muted-foreground mt-0.5", children: sublabel }, void 0, false) : null
        ]
      }, void 0, true),
      e.jsxDEV("button", {
        type: "button",
        onClick: onEdit,
        "data-testid": testTag || "edit_field_button",
        className: "min-h-[48px] min-w-[68px] px-3.5 rounded-lg border border-border bg-background hover:bg-muted text-foreground text-xs font-heading uppercase tracking-wider font-semibold inline-flex items-center justify-center gap-1.5 shrink-0 cursor-pointer active:scale-95 transition-all",
        children: [e.jsxDEV(PencilIcon, { size: 13, className: "text-primary" }, void 0, false), "Edit"]
      }, void 0, true)
    ]
  }, void 0, true);
};

const _blSafeQuery = async (qOrPromise, fb = { data: null, error: null }) => {
  try {
    const res = await qOrPromise;
    return res || fb;
  } catch (err) {
    return { ...(fb || {}), data: fb && "data" in fb ? fb.data : null, error: err };
  }
};
const _blIsPhVal = (v) => {
  if (!v || typeof v !== "string") return true;
  const s = v.trim().replace(/^@+/, "").toLowerCase();
  return !s || !/[\p{L}\p{N}]/u.test(s) || [
    "user", "users", "anonymous", "someone", "null", "undefined",
    "banterlore member", "banterlore_member", "banterlore user", "banterlore_user",
    "banterlore creator", "banterlore_creator", "banterlore artist", "banterlore_artist",
    "live creator", "member", "creator", "guest", "unknown", "loading", "loading..."
  ].includes(s);
};
const _blNormMedia = (u0) => {
  if (!u0 || typeof u0 !== "string") return null;
  const s = u0.trim();
  if (!s) return null;
  if (s.startsWith("blob:") || s.startsWith("data:") || s.startsWith("http://") || s.startsWith("https://")) return s;
  try { return A(s) || s; } catch { return s; }
};
const _blNormDob = (v0) => {
  if (!v0 || typeof v0 !== "string") return "";
  const m = v0.trim().match(/^(\d{4}-\d{2}-\d{2})/);
  return m ? m[1] : v0.trim();
};
const _blNormGender = (v0) => {
  const s = String(v0 || "").trim().toLowerCase().replace(/\s+/g, "_");
  if (s === "male" || s === "female" || s === "other" || s === "prefer_not_to_say") return s;
  return "";
};
const _blSettingsCacheKey = (uid) => uid ? `banterlore_settings_cache_v1_${uid}` : "";
const _blReadSettingsCache = (uid) => {
  if (!uid) return {};
  try {
    const raw = localStorage.getItem(_blSettingsCacheKey(uid));
    if (raw) {
      const parsed = JSON.parse(raw);
      if (parsed && typeof parsed === "object") return parsed;
    }
  } catch {}
  return {};
};
const _blWriteSettingsCache = (uid, patch) => {
  if (!uid || !patch || typeof patch !== "object") return;
  try {
    const prev = _blReadSettingsCache(uid);
    const next = { ...prev, ...patch, _updatedAt: Date.now() };
    localStorage.setItem(_blSettingsCacheKey(uid), JSON.stringify(next));
  } catch {}
};

const Ai = () => {
  const { user: i, profile: _authProf, refreshAuthProfile: D } = Lr();
  const T = cr();
  const { toast: o } = Ur();
  const { refresh: R, currency: c } = Ar();

  const [_blBurnedRec, _setBlBurnedRec] = l.useState(null);
  const [_blAppealRow, _setBlAppealRow] = l.useState(null);
  const [_blAppealTxt, _setBlAppealTxt] = l.useState("");
  const [_blAppealBusy, _setBlAppealBusy] = l.useState(false);

  const _profLoadedRef = l.useRef(false);
  const _nicheSeqRef = l.useRef(0);
  const _intSeqRef = l.useRef(0);
  const [loadingProfile, setLoadingProfile] = l.useState(true);
  const [openDropdown, setOpenDropdown] = l.useState(null);
  const [editField, setEditField] = l.useState(null);
  const [taxonomyModal, setTaxonomyModal] = l.useState(null);

  const [draftValue, setDraftValue] = l.useState("");
  const [draftCountry, setDraftCountry] = l.useState(() => Tr());
  const [sheetSaving, setSheetSaving] = l.useState(false);
  const [usernameTakenErr, setUsernameTakenErr] = l.useState("");
  const [handleCheckStatus, setHandleCheckStatus] = l.useState("idle");
  const [isVerifiedAccount, setIsVerifiedAccount] = l.useState(false);

  const [q, De] = l.useState("");
  const [u, Ee] = l.useState("");
  const [te, Se] = l.useState("");
  const [X, Ge] = l.useState("");
  const [ze, Le] = l.useState("");
  const [Q, Be] = l.useState("");
  const [yr, ue] = l.useState("");
  const [wr, ae] = l.useState("");
  const [F, Z] = l.useState("");
  const [b, K] = l.useState(() => Tr());
  const [Y, dr] = l.useState([]);

  const [x, H] = l.useState(null);
  const [V, ke] = l.useState(null);
  const [h, O] = l.useState(null);
  const [p, oe] = l.useState(null);
  const [fr, _e] = l.useState(false);
  const [hr, br] = l.useState(null);
  const [pr, Nr] = l.useState("avatar");
  const [xr, ce] = l.useState(false);
  const [gr, J] = l.useState(false);
  const [mediaBusy, setMediaBusy] = l.useState(false);

  const [B, Qe] = l.useState(null);
  const [de, er] = l.useState([]);
  const [fe, rr] = l.useState([]);
  const [Di, Er] = l.useState([]);
  const [Ei, Sr] = l.useState([]);

  const [Ue, Ae] = l.useState(true);
  const [Oe, Fe] = l.useState(true);
  const [Te, Re] = l.useState(true);
  const [me, Ie] = l.useState(true);
  const [Me, $e] = l.useState(false);
  const [qe, We] = l.useState(true);
  const [Ye, He] = l.useState(true);
  const [Je, Xe] = l.useState(true);
  const [Ze, Ke] = l.useState(true);
  const [pushOn, setPushOn] = l.useState(false);
  const [pushBusy, setPushBusy] = l.useState(false);

  const [_blNavMode, _setBlNavMode] = l.useState(() => {
    try { return typeof window < "u" && window.__banterLoreGetNavMode ? window.__banterLoreGetNavMode() : "vertical"; } catch { return "vertical"; }
  });

  l.useEffect(() => {
    try { Promise.resolve(Jr()).then(v0 => setPushOn(!!v0)).catch(() => {}); } catch {}
  }, []);

  l.useEffect(() => {
    if (!i || !i.id) { _setBlBurnedRec(null); return; }
    let alive = true;
    (async () => {
      try {
        const [bRes, aRes] = await Promise.all([
          _blSafeQuery(N.from("burned_users").select("id, reason, burned_at, email, status").eq("user_id", i.id).eq("status", "burned").order("burned_at", { ascending: false }).limit(1).maybeSingle()),
          _blSafeQuery(N.from("burn_appeals").select("id, status, message, admin_response, created_at").eq("user_id", i.id).order("created_at", { ascending: false }).limit(1).maybeSingle())
        ]);
        if (!alive) return;
        _setBlBurnedRec(bRes.data || null);
        _setBlAppealRow(aRes.data || null);
      } catch {}
    })();
    return () => { alive = false; };
  }, [i && i.id]);

  l.useEffect(() => {
    const onKey = (ev) => {
      if (ev.key === "Escape") {
        if (editField) { setEditField(null); return; }
        if (taxonomyModal) { setTaxonomyModal(null); return; }
        if (xr) { ce(false); return; }
        if (gr) { J(false); return; }
        if (openDropdown) { setOpenDropdown(null); }
      }
    };
    window.addEventListener("keydown", onKey);
    document.addEventListener("keydown", onKey);
    return () => {
      window.removeEventListener("keydown", onKey);
      document.removeEventListener("keydown", onKey);
    };
  }, [editField, taxonomyModal, xr, gr, openDropdown]);

  const draftUsernameValid = editField === "username"
    ? (draftValue ? or.every(r => r.test(draftValue)) : false)
    : true;

  l.useEffect(() => {
    if (editField !== "username") {
      setUsernameTakenErr("");
      setHandleCheckStatus("idle");
      return;
    }
    const candidate = String(draftValue || "").trim().toLowerCase().replace(/^@+/, "");
    if (!candidate) {
      setUsernameTakenErr("");
      setHandleCheckStatus("idle");
      return;
    }
    if (!or.every(r => r.test(candidate))) {
      setUsernameTakenErr("");
      setHandleCheckStatus("invalid");
      return;
    }
    const currentClean = String(te || "").trim().toLowerCase().replace(/^@+/, "");
    if (currentClean && candidate === currentClean) {
      setUsernameTakenErr("");
      setHandleCheckStatus("current");
      return;
    }
    let cancelled = false;
    setUsernameTakenErr("");
    setHandleCheckStatus("checking");
    const timer = setTimeout(async () => {
      try {
        let res = await _blSafeQuery(N.from("profiles").select("id, user_id, username").ilike("username", candidate).limit(5));
        if (res.error || !Array.isArray(res.data)) {
          res = await _blSafeQuery(N.from("public_profiles").select("id, user_id, username").ilike("username", candidate).limit(5));
        }
        if (cancelled) return;
        const rows = Array.isArray(res.data) ? res.data : [];
        const myIds = new Set([i && i.id, _authProf && _authProf.id].filter(Boolean));
        const takenByOther = rows.some(r => r && !myIds.has(r.user_id) && !myIds.has(r.id));
        if (takenByOther) {
          setUsernameTakenErr("Handle already taken");
          setHandleCheckStatus("taken");
        } else {
          setUsernameTakenErr("");
          setHandleCheckStatus("available");
        }
      } catch {
        if (!cancelled) {
          setUsernameTakenErr("");
          setHandleCheckStatus("available");
        }
      }
    }, 300);
    return () => {
      cancelled = true;
      clearTimeout(timer);
    };
  }, [editField, draftValue, te, i && i.id, _authProf && _authProf.id]);

  const loadProfileData = l.useCallback(async () => {
    if (!i || !i.id) return;
    setLoadingProfile(true);
    try {
      const uid = i.id;
      const scache = _blReadSettingsCache(uid);
      let liteProf = null;
      try {
        const rawLite = localStorage.getItem("banterlore_profiles_lite_v1");
        if (rawLite) {
          const mapLite = JSON.parse(rawLite);
          if (mapLite && typeof mapLite === "object" && mapLite[uid]) liteProf = mapLite[uid];
        }
      } catch {}

      const coreCols = "id, user_id, username, display_name, avatar_url, cover_photo_url, bio, gender, country, country_code, currency_code, is_public, is_verified, niche, primary_domain, selected_domains, specializations";
      const minCols = "id, user_id, username, display_name, avatar_url, cover_photo_url, bio, country, is_public, niche";
      const optCols = "apple_music_artist_id, pinned_content_id, pinned_content_type, show_email, show_phone, show_subscribers_list, show_reposts, show_favorites, show_liked, show_tagged, subscription_price_ksh, subscribers_free_all_content";

      const [rCore, pubRpc, privRpc, phRpc, dobRpc, onlineRes, customNRes, prefNRes] = await Promise.all([
        _blSafeQuery(N.from("profiles").select(coreCols).or(`user_id.eq.${uid},id.eq.${uid}`).limit(1).maybeSingle()),
        _blSafeQuery(N.rpc("get_public_profile", { _user_id: uid })),
        _blSafeQuery(N.rpc("get_own_private_profile")),
        _blSafeQuery(N.rpc("get_own_phone_number")),
        _blSafeQuery(N.rpc("get_own_date_of_birth")),
        _blSafeQuery(N.from("online_presence").select("show_online").eq("user_id", uid).maybeSingle()),
        _blSafeQuery(N.from("custom_niches").select("name").eq("is_approved", true)),
        _blSafeQuery(N.from("user_content_preferences").select("niche_name").eq("user_id", uid))
      ]);

      let row = (!rCore.error && rCore.data) ? rCore.data : null;
      if (!row) {
        const rMin = await _blSafeQuery(N.from("profiles").select(minCols).or(`user_id.eq.${uid},id.eq.${uid}`).limit(1).maybeSingle());
        if (!rMin.error && rMin.data) row = rMin.data;
      }
      if (!row) {
        const rView = await _blSafeQuery(N.from("public_profiles").select(minCols).or(`user_id.eq.${uid},id.eq.${uid}`).limit(1).maybeSingle());
        if (!rView.error && rView.data) row = rView.data;
      }

      const pubRaw = pubRpc && pubRpc.data;
      const pubRow = Array.isArray(pubRaw) ? pubRaw[0] : (pubRaw && typeof pubRaw === "object" ? pubRaw : null);
      const privRow = (privRpc && privRpc.data && typeof privRpc.data === "object") ? privRpc.data : null;

      if (row) {
        let optLoaded = false;
        const ro = await _blSafeQuery(N.from("profiles").select(optCols).or(`user_id.eq.${uid},id.eq.${uid}`).limit(1).maybeSingle());
        if (!ro.error && ro.data) {
          row = { ...row, ...ro.data };
          optLoaded = true;
        }
        if (!optLoaded) {
          for (const col of ["show_email", "show_phone", "show_subscribers_list", "show_reposts", "show_favorites", "show_liked", "show_tagged", "gender", "selected_domains", "specializations", "primary_domain"]) {
            const rc = await _blSafeQuery(N.from("profiles").select(col).or(`user_id.eq.${uid},id.eq.${uid}`).limit(1).maybeSingle());
            if (!rc.error && rc.data && col in rc.data) row[col] = rc.data[col];
          }
        }
      }

      const mergedRow = { ...(pubRow || {}), ...(row || {}) };
      const hasRow = Boolean(row || pubRow);

      _profLoadedRef.current = true;
      const meta = (i && i.user_metadata) || {};
      setIsVerifiedAccount(Boolean(mergedRow.is_verified));

      const prefNiches = (prefNRes && Array.isArray(prefNRes.data)) ? prefNRes.data.map(d => d && d.niche_name).filter(Boolean) : [];
      if (customNRes && Array.isArray(customNRes.data)) Er(customNRes.data.map(d => d && d.name).filter(Boolean));
      Sr(prefNiches);

      const displayCandidates = [
        mergedRow.display_name,
        _authProf && _authProf.display_name,
        meta.display_name,
        meta.full_name,
        meta.name,
        liteProf && liteProf.display_name,
        scache && scache.display_name,
        k(uid, i.email) ? "Hillarycreatives" : ""
      ];
      const resolvedDisplay = (displayCandidates.find(v0 => typeof v0 === "string" && !_blIsPhVal(v0)) || "").trim();

      const handleCandidates = [
        mergedRow.username,
        _authProf && _authProf.username,
        meta.username,
        meta.handle,
        liteProf && liteProf.username,
        scache && scache.username,
        k(uid, i.email) ? "hillarycreatives" : ""
      ];
      const rawHandle = handleCandidates.find(v0 => typeof v0 === "string" && !_blIsPhVal(v0)) || "";
      const resolvedHandle = rawHandle.trim().replace(/^@+/, "");

      De(resolvedDisplay);
      Ee(resolvedHandle);
      Se(resolvedHandle);

      const avRaw = mergedRow.avatar_url || (_authProf && _authProf.avatar_url) || meta.avatar_url || meta.picture || (liteProf && liteProf.avatar_url) || (scache && scache.avatar_url) || null;
      const cvRaw = mergedRow.cover_photo_url || (scache && scache.cover_photo_url) || null;
      const av = _blNormMedia(avRaw);
      const cv = _blNormMedia(cvRaw);
      H(av);
      O(cv);
      try {
        const _pi = [av, cv].filter(Boolean);
        if (_pi.length) {
          window.AndroidBridge?.preCacheImages?.(JSON.stringify(_pi));
          _pi.forEach(u0 => { const im = new Image(); im.decoding = "sync"; im.fetchPriority = "high"; im.src = u0; });
        }
      } catch {}

      const resolvedBio = typeof mergedRow.bio === "string" ? mergedRow.bio : (typeof scache.bio === "string" ? scache.bio : "");
      Ge(resolvedBio);

      const resolvedGender = _blNormGender(mergedRow.gender || meta.gender || scache.gender || "");
      Le(resolvedGender);

      const resolvedCountryName = (mergedRow.country && String(mergedRow.country).trim()) || scache.country || "";
      const resolvedCountryCode = (mergedRow.country_code && String(mergedRow.country_code).trim()) || scache.country_code || "";
      ue(resolvedCountryName);
      ae(resolvedCountryCode);

      let lsPhone = "";
      try { lsPhone = localStorage.getItem("banterlore_onboarded_phone_" + uid) || ""; } catch {}
      const bridgePhone = (typeof window < "u" && (window.__banterLoreOnboardedPhone || (window.AndroidBridge && window.AndroidBridge.getOnboardedPhoneNumber && window.AndroidBridge.getOnboardedPhoneNumber()))) || "";
      const resolvedPhone = String(
        (privRow && privRow.phone_number) ||
        (phRpc && typeof phRpc.data === "string" ? phRpc.data : "") ||
        mergedRow.phone_number ||
        meta.phone_number ||
        meta.phone ||
        bridgePhone ||
        lsPhone ||
        scache.phone_number ||
        ""
      ).trim();
      Z(resolvedPhone);
      if (resolvedPhone && resolvedPhone.startsWith("+")) {
        const C0 = Or(resolvedPhone);
        if (C0) K(C0);
      } else if (resolvedCountryCode) {
        const C0 = sr(resolvedCountryCode);
        if (C0) K(C0);
      } else if (resolvedCountryName) {
        const C0 = Ve.find(c0 => c0.name.toLowerCase() === resolvedCountryName.toLowerCase());
        if (C0) K(C0);
      }

      const resolvedDob = _blNormDob(
        (privRow && privRow.date_of_birth) ||
        (dobRpc && typeof dobRpc.data === "string" ? dobRpc.data : "") ||
        mergedRow.date_of_birth ||
        meta.date_of_birth ||
        scache.date_of_birth ||
        ""
      );
      Be(resolvedDob);

      const isAdminStealth = Pe(uid, i.email) || k(uid, i.email);
      let pubVal = hasRow && typeof mergedRow.is_public === "boolean"
        ? mergedRow.is_public
        : (typeof scache.is_public === "boolean" ? scache.is_public : true);
      if (isAdminStealth && hasRow && mergedRow.is_public === false) {
        try { if (!localStorage.getItem("banterlore_public_unforce_v1_" + uid)) pubVal = true; } catch {}
      }
      Ae(pubVal);
      Re(hasRow && typeof mergedRow.show_email === "boolean" ? mergedRow.show_email : (typeof scache.show_email === "boolean" ? scache.show_email : true));
      Ie(hasRow && typeof mergedRow.show_phone === "boolean" ? mergedRow.show_phone : (typeof scache.show_phone === "boolean" ? scache.show_phone : true));
      $e(hasRow && typeof mergedRow.show_subscribers_list === "boolean" ? mergedRow.show_subscribers_list : Boolean(scache.show_subscribers_list));
      We(hasRow && typeof mergedRow.show_reposts === "boolean" ? mergedRow.show_reposts : (typeof scache.show_reposts === "boolean" ? scache.show_reposts : true));
      He(hasRow && typeof mergedRow.show_favorites === "boolean" ? mergedRow.show_favorites : (typeof scache.show_favorites === "boolean" ? scache.show_favorites : true));
      Xe(hasRow && typeof mergedRow.show_liked === "boolean" ? mergedRow.show_liked : (typeof scache.show_liked === "boolean" ? scache.show_liked : true));
      Ke(hasRow && typeof mergedRow.show_tagged === "boolean" ? mergedRow.show_tagged : (typeof scache.show_tagged === "boolean" ? scache.show_tagged : true));
      if (onlineRes && onlineRes.data && typeof onlineRes.data.show_online === "boolean") {
        Fe(onlineRes.data.show_online);
      } else if (typeof scache.show_online === "boolean") {
        Fe(scache.show_online);
      }

      const nicheTextArr = mergedRow.niche ? String(mergedRow.niche).split(",").map(s0 => s0.trim()).filter(Boolean) : [];
      dr(nicheTextArr);
      let lsPrimary = null;
      let lsInterests = [];
      try {
        lsPrimary = localStorage.getItem("banterlore_viewer_niche_v1") || localStorage.getItem("banterlore_primary_niche") || null;
        const rawInt = localStorage.getItem("banterlore_viewer_interests_v1") || localStorage.getItem("banterlore_viewer_interests");
        if (rawInt) { const parsed = JSON.parse(rawInt); if (Array.isArray(parsed)) lsInterests = parsed.filter(Boolean); }
      } catch {}

      const dbDomains = Array.isArray(mergedRow.selected_domains) ? mergedRow.selected_domains.filter(Boolean) : [];
      const cacheDomains = Array.isArray(scache.selected_domains) ? scache.selected_domains.filter(Boolean) : [];
      const mergedNiches = Array.from(new Set(
        dbDomains.length
          ? dbDomains
          : (nicheTextArr.length ? nicheTextArr : (cacheDomains.length ? cacheDomains : (prefNiches.length ? prefNiches : [])))
      ));
      const resolvedPrimary = mergedRow.primary_domain || mergedNiches[0] || scache.primary_domain || lsPrimary || null;
      if (resolvedPrimary && !mergedNiches.includes(resolvedPrimary)) mergedNiches.unshift(resolvedPrimary);
      er(mergedNiches);
      Qe(resolvedPrimary);

      const dbSpecs = Array.isArray(mergedRow.specializations) ? mergedRow.specializations.filter(Boolean) : [];
      const cacheSpecs = Array.isArray(scache.specializations) ? scache.specializations.filter(Boolean) : [];
      const resolvedSpecs = dbSpecs.length ? dbSpecs : (cacheSpecs.length ? cacheSpecs : lsInterests);
      rr(resolvedSpecs);

      _blWriteSettingsCache(uid, {
        ...(resolvedDisplay ? { display_name: resolvedDisplay } : {}),
        ...(resolvedHandle ? { username: resolvedHandle } : {}),
        ...(av ? { avatar_url: av } : {}),
        ...(cv ? { cover_photo_url: cv } : {}),
        ...(resolvedBio ? { bio: resolvedBio } : {}),
        ...(resolvedGender ? { gender: resolvedGender } : {}),
        ...(resolvedCountryName ? { country: resolvedCountryName } : {}),
        ...(resolvedCountryCode ? { country_code: resolvedCountryCode } : {}),
        ...(resolvedPhone ? { phone_number: resolvedPhone } : {}),
        ...(resolvedDob ? { date_of_birth: resolvedDob } : {}),
        ...(mergedNiches.length ? { selected_domains: mergedNiches } : {}),
        ...(resolvedPrimary ? { primary_domain: resolvedPrimary, niche: resolvedPrimary } : {}),
        ...(resolvedSpecs.length ? { specializations: resolvedSpecs } : {})
      });
    } catch (ldErr) {
      console.warn("[Settings] load error:", ldErr);
      _profLoadedRef.current = true;
      o({ title: "Could not load all profile details", description: (ldErr && ldErr.message) || "Showing available details.", variant: "destructive" });
    } finally {
      setLoadingProfile(false);
    }
  }, [i && i.id, i && i.email, _authProf && _authProf.display_name, _authProf && _authProf.username, _authProf && _authProf.avatar_url, o]);

  l.useEffect(() => {
    loadProfileData();
    const onCountryEv = n0 => {
      const t0 = n0 && n0.detail && n0.detail.country;
      if (t0) {
        ue(t0.name);
        ae(t0.code);
        K(t0);
        if (i && i.id) _blWriteSettingsCache(i.id, { country: t0.name, country_code: t0.code, currency_code: t0.currency });
      }
    };
    window.addEventListener("banterlore:country_changed", onCountryEv);
    return () => { window.removeEventListener("banterlore:country_changed", onCountryEv); };
  }, [loadProfileData, i && i.id]);

  const persistFields = l.useCallback(async (patch, opts = {}) => {
    if (!i || !i.id) return false;
    const uid = i.id;
    try {
      let curUpd = { ...patch };
      let updRow = null;
      let updErr = null;
      if (Object.keys(curUpd).length > 0) {
        let matchCol = "user_id";
        for (let st = 0; st < 10 && Object.keys(curUpd).length > 0; st++) {
          const r0 = await _blSafeQuery(N.from("profiles").update(curUpd).eq(matchCol, uid).select("user_id").maybeSingle());
          if (!r0.error) {
            if (r0.data) { updRow = r0.data; updErr = null; break; }
            if (matchCol === "user_id") { matchCol = "id"; continue; }
            updErr = null;
            break;
          }
          const msg = String(r0.error.message || "");
          const cm = msg.match(/'([a-zA-Z0-9_]+)'\s+column/) || msg.match(/column\s+"([a-zA-Z0-9_]+)"/) || msg.match(/'([a-zA-Z0-9_]+)'/) || msg.match(/"([a-zA-Z0-9_]+)"/);
          const missingCol = (cm && cm[1] && cm[1] in curUpd) ? cm[1] : Object.keys(curUpd).find(c0 => new RegExp("\\b" + c0 + "\\b").test(msg));
          if ((r0.error.code === "PGRST204" || r0.error.code === "42703") && missingCol && missingCol in curUpd) {
            delete curUpd[missingCol];
            continue;
          }
          updErr = r0.error;
          break;
        }
        if (updErr) {
          const eMsg = String(updErr.message || "");
          if (eMsg.includes("verified_legal_name")) {
            throw new Error("Database trigger error (verified_legal_name). Please run the Supabase profile fix SQL script.");
          }
          if (updErr.code === "23505" || eMsg.toLowerCase().includes("duplicate") || eMsg.toLowerCase().includes("unique")) {
            throw new Error("That @handle is already taken. Please choose another one.");
          }
          if (eMsg.includes("Verified accounts cannot change their @handle")) {
            throw new Error("Verified accounts cannot change their @handle.");
          }
          throw updErr;
        }
        if (!updRow && Object.keys(curUpd).length > 0) {
          const upRes = await _blSafeQuery(N.from("profiles").upsert({ user_id: uid, ...curUpd }, { onConflict: "user_id" }));
          if (upRes.error) {
            const uMsg = String(upRes.error.message || "");
            if (upRes.error.code === "23505" || uMsg.toLowerCase().includes("duplicate")) {
              throw new Error("That @handle is already taken. Please choose another one.");
            }
            throw upRes.error;
          }
        }
      }

      if (opts.piiPatch && Object.keys(opts.piiPatch).length > 0) {
        const piiClean = { ...opts.piiPatch };
        const pRes1 = await _blSafeQuery(N.from("profiles").update(piiClean).eq("user_id", uid));
        if (pRes1.error) {
          const pMsg = String(pRes1.error.message || "");
          if (pRes1.error.code !== "PGRST204" && pRes1.error.code !== "42703" && !pMsg.includes("column")) {
            throw pRes1.error;
          }
        }
      }

      if (typeof opts.onlineVal === "boolean") {
        const isStealth = Pe(uid, i.email) || k(uid, i.email);
        const targetOnline = isStealth ? false : opts.onlineVal;
        const onRes1 = await _blSafeQuery(N.from("online_presence").upsert({ user_id: uid, show_online: targetOnline, updated_at: new Date().toISOString() }, { onConflict: "user_id" }));
        if (onRes1.error) {
          const onRes2 = await _blSafeQuery(N.from("online_presence").upsert({ user_id: uid, show_online: targetOnline }, { onConflict: "user_id" }));
          if (onRes2.error) throw onRes2.error;
        }
      }

      if (opts.authMeta) {
        try { await N.auth.updateUser({ data: opts.authMeta }); } catch {}
      }

      const savedPatch = { user_id: uid, ...patch, ...(opts.piiPatch || {}) };
      if (typeof opts.onlineVal === "boolean") savedPatch.show_online = opts.onlineVal;
      _blWriteSettingsCache(uid, savedPatch);
      try { Wr(savedPatch); } catch {}
      if (savedPatch.avatar_url) { try { Yr(uid, savedPatch.avatar_url); } catch {} }
      if ("display_name" in savedPatch || "avatar_url" in savedPatch) {
        try { Hr(uid, savedPatch.display_name ?? q, savedPatch.avatar_url ?? x); } catch {}
      }
      try {
        window.dispatchEvent(new CustomEvent("profile-updated", { detail: { userId: uid, profile: savedPatch } }));
        window.dispatchEvent(new CustomEvent("banterlore-profile-cache-updated", { detail: { userId: uid, profile: savedPatch } }));
      } catch {}
      try { await D(); } catch {}
      if (opts.successTitle) {
        o({ title: opts.successTitle, description: opts.successDesc || undefined });
      }
      return true;
    } catch (err) {
      o({ title: opts.errorTitle || "Could not save change", description: (err && err.message) || "Please try again.", variant: "destructive" });
      return false;
    }
  }, [i && i.id, i && i.email, q, x, D, o]);

  const Pr = async (blobFile, previewUrl) => {
    ke(blobFile);
    H(previewUrl);
    if (!i || !blobFile) return;
    setMediaBusy(true);
    try {
      const oldAvatar = x;
      const ext = (blobFile.name && blobFile.name.split(".").pop()) || "webp";
      const filePath = `avatars/${i.id}-${Date.now()}.${ext}`;
      const { error: upErr } = await ie.from("media-uploads").upload(filePath, blobFile, { contentType: blobFile.type || "image/webp", cacheControl: "public, max-age=31536000, immutable" });
      if (upErr) throw upErr;
      const { data: urlData } = ie.from("media-uploads").getPublicUrl(filePath);
      const nextUrl = urlData.publicUrl;
      if (oldAvatar && oldAvatar !== nextUrl) { try { Br(oldAvatar); Mr(oldAvatar); } catch {} }
      const ok = await persistFields({ avatar_url: nextUrl }, { authMeta: { avatar_url: nextUrl }, successTitle: "Profile photo updated" });
      if (ok) {
        H(nextUrl);
        ke(null);
        try {
          const rawC = localStorage.getItem("banterlore_feed_cache_v2");
          if (rawC) {
            const arr = JSON.parse(rawC);
            if (Array.isArray(arr)) localStorage.setItem("banterlore_feed_cache_v2", JSON.stringify(arr.map(item => item.user_id === i.id ? { ...item, avatar_url: nextUrl } : item)));
          }
        } catch {}
      }
    } catch (err) {
      o({ title: "Avatar upload failed", description: (err && err.message) || "Please try again.", variant: "destructive" });
    } finally { setMediaBusy(false); }
  };

  const vr = r => {
    const f = r.target.files && r.target.files[0];
    if (!f) return;
    br(URL.createObjectURL(f));
    Nr("avatar");
    _e(true);
    r.target.value = "";
  };

  const Vr = async r => {
    const f = r.target.files && r.target.files[0];
    if (!f || !i) return;
    r.target.value = "";
    setMediaBusy(true);
    try {
      let processed = f;
      try { processed = await Fr(f, "cover", { maxWidth: 1200, quality: 0.8 }); } catch {}
      oe(processed);
      O(URL.createObjectURL(processed));
      const ext = (processed.name && processed.name.split(".").pop()) || "webp";
      const filePath = `covers/${i.id}-${Date.now()}.${ext}`;
      const { error: upErr } = await ie.from("media-uploads").upload(filePath, processed, { contentType: processed.type || "image/webp", cacheControl: "public, max-age=31536000, immutable" });
      if (upErr) throw upErr;
      const { data: urlData } = ie.from("media-uploads").getPublicUrl(filePath);
      const nextUrl = urlData.publicUrl;
      const ok = await persistFields({ cover_photo_url: nextUrl }, { successTitle: "Cover photo updated" });
      if (ok) { O(nextUrl); oe(null); }
    } catch (err) {
      o({ title: "Cover upload failed", description: (err && err.message) || "Please try again.", variant: "destructive" });
    } finally { setMediaBusy(false); }
  };

  const handleSelectNavMode = mode => {
    try { window.__banterLoreSetNavMode && window.__banterLoreSetNavMode(mode); } catch {}
    _setBlNavMode(mode);
    setOpenDropdown(null);
    const lbl = mode === "vertical" ? "Vertical Scroll" : mode === "horizontal" ? "Horizontal Scroll" : "All-Around Swipe";
    o({ title: "Scroll mode updated", description: `Now using ${lbl}.` });
  };

  const handleSelectGender = async val => {
    const prev = ze;
    Le(val);
    setOpenDropdown(null);
    const ok = await persistFields({ gender: val }, { authMeta: { gender: val }, successTitle: "Gender updated" });
    if (!ok) Le(prev);
  };

  const handleSelectCountry = async code => {
    const s = sr(code);
    setOpenDropdown(null);
    if (!s || !i) return;
    const prevCode = wr, prevName = yr;
    ae(code);
    ue(s.name);
    K(s);
    try {
      await ye(s, i.id);
      _blWriteSettingsCache(i.id, { country: s.name, country_code: s.code, currency_code: s.currency });
      try { Wr({ user_id: i.id, country: s.name, country_code: s.code, currency_code: s.currency }); } catch {}
      await R();
      o({ title: "Country updated", description: `Currency set to ${s.currency}.` });
    } catch (err) {
      ae(prevCode);
      ue(prevName);
      o({ title: "Error", description: err.message, variant: "destructive" });
    }
  };

  const handleDobChange = async val => {
    Be(val);
    if (!val || !/^\d{4}-\d{2}-\d{2}$/.test(val)) return;
    const d0 = new Date(val), now = new Date();
    const age = now.getFullYear() - d0.getFullYear() - (now < new Date(now.getFullYear(), d0.getMonth(), d0.getDate()) ? 1 : 0);
    if (!Number.isFinite(age) || age < 13) {
      o({ title: "Age requirement", description: "You must be at least 13 years old to use BanterLore.", variant: "destructive" });
      return;
    }
    await persistFields({}, { piiPatch: { date_of_birth: val }, authMeta: { date_of_birth: val }, successTitle: "Date of birth updated" });
  };

  const makeYesNoHandler = (col, getter, setter, label) => async nextVal => {
    const prev = getter;
    setter(nextVal);
    if (col === "show_online") {
      const ok = await persistFields({}, { onlineVal: nextVal, successTitle: `${label}: ${nextVal ? "Yes" : "No"}` });
      if (!ok) setter(prev);
      return;
    }
    const ok = await persistFields({ [col]: nextVal }, { successTitle: `${label}: ${nextVal ? "Yes" : "No"}` });
    if (!ok) setter(prev);
  };

  const handlePushToggle = async nextVal => {
    setPushBusy(true);
    try {
      if (nextVal) {
        const res = await Xr();
        setPushOn(!!res);
        o({ title: res ? "Push Notifications: Yes" : "Notifications permission needed" });
      } else {
        Zr();
        setPushOn(false);
        o({ title: "Push Notifications: No" });
      }
    } finally { setPushBusy(false); }
  };

  const handleNichesChange = async ({ selected, primary }) => {
    if (!i || !i.id) return;
    const seq = ++_nicheSeqRef.current;
    const nextSel = Array.isArray(selected) ? selected.filter(Boolean) : [];
    const nextPrimary = primary || nextSel[0] || null;
    er(nextSel);
    Qe(nextPrimary);
    const savedNicheStr = nextPrimary || (nextSel.length > 0 ? nextSel.join(", ") : null);
    dr(nextSel.length > 0 ? nextSel : (savedNicheStr ? [savedNicheStr] : []));
    try {
      if (nextPrimary) {
        localStorage.setItem("banterlore_viewer_niche_v1", nextPrimary);
        localStorage.setItem("banterlore_primary_niche", nextPrimary);
      } else {
        localStorage.removeItem("banterlore_viewer_niche_v1");
        localStorage.removeItem("banterlore_primary_niche");
      }
    } catch {}
    _blWriteSettingsCache(i.id, { niche: savedNicheStr, primary_domain: nextPrimary, selected_domains: nextSel });
    if (seq !== _nicheSeqRef.current) return;
    await persistFields({ niche: savedNicheStr, primary_domain: nextPrimary, selected_domains: nextSel });
  };

  const handleInterestsChange = async ({ selected }) => {
    if (!i || !i.id) return;
    const seq = ++_intSeqRef.current;
    const nextSel = Array.isArray(selected) ? selected.filter(Boolean) : [];
    rr(nextSel);
    try {
      localStorage.setItem("banterlore_viewer_interests_v1", JSON.stringify(nextSel));
      localStorage.setItem("banterlore_viewer_interests", JSON.stringify(nextSel));
    } catch {}
    _blWriteSettingsCache(i.id, { specializations: nextSel });
    if (seq !== _intSeqRef.current) return;
    await persistFields({ specializations: nextSel });
  };

  const openEditSheet = field => {
    setOpenDropdown(null);
    setUsernameTakenErr("");
    setHandleCheckStatus("idle");
    if (field === "display_name") setDraftValue(q || "");
    else if (field === "username") setDraftValue(u || "");
    else if (field === "bio") setDraftValue(X || "");
    else if (field === "phone") {
      setDraftValue(F || "");
      if (F && String(F).startsWith("+")) {
        const cMatch = Or(String(F));
        setDraftCountry(cMatch || b);
      } else {
        setDraftCountry(b);
      }
    }
    setEditField(field);
  };

  const saveEditSheet = async () => {
    if (!i || !editField) return;
    if (editField === "display_name") {
      const cleaned = draftValue.trim();
      if (!cleaned) { o({ title: "Display Name cannot be empty", variant: "destructive" }); return; }
      setSheetSaving(true);
      const ok = await persistFields({ display_name: cleaned }, {
        authMeta: { display_name: cleaned, full_name: cleaned, name: cleaned, onboarding_completed: true },
        successTitle: "Display Name saved"
      });
      setSheetSaving(false);
      if (ok) { De(cleaned); setEditField(null); }
      return;
    }
    if (editField === "username") {
      const cleaned = draftValue.toLowerCase().trim().replace(/^@+/, "");
      if (!or.every(r => r.test(cleaned))) { o({ title: "Invalid handle", description: "Check the handle requirements below.", variant: "destructive" }); return; }
      if (usernameTakenErr || handleCheckStatus === "taken") { o({ title: usernameTakenErr || "Handle already taken", variant: "destructive" }); return; }
      setSheetSaving(true);
      const currentClean = String(te || "").trim().toLowerCase().replace(/^@+/, "");
      if (!currentClean || cleaned !== currentClean) {
        let chkRes = await _blSafeQuery(N.from("profiles").select("id, user_id").ilike("username", cleaned).limit(5));
        if (chkRes.error || !Array.isArray(chkRes.data)) {
          chkRes = await _blSafeQuery(N.from("public_profiles").select("id, user_id").ilike("username", cleaned).limit(5));
        }
        const myIds = new Set([i.id, _authProf && _authProf.id].filter(Boolean));
        const takenByOther = Array.isArray(chkRes.data) && chkRes.data.some(r => r && !myIds.has(r.user_id) && !myIds.has(r.id));
        if (takenByOther) {
          setSheetSaving(false);
          setUsernameTakenErr("Handle already taken");
          setHandleCheckStatus("taken");
          o({ title: "Handle already taken", description: `@${cleaned} is already in use.`, variant: "destructive" });
          return;
        }
      }
      const ok = await persistFields({ username: cleaned }, {
        authMeta: { username: cleaned, handle: cleaned, onboarding_completed: true },
        successTitle: "Handle saved",
        successDesc: `@${cleaned}`
      });
      setSheetSaving(false);
      if (ok) { Ee(cleaned); Se(cleaned); setEditField(null); }
      return;
    }
    if (editField === "bio") {
      const cleaned = draftValue.slice(0, 300);
      setSheetSaving(true);
      const ok = await persistFields({ bio: cleaned }, { successTitle: "Bio saved" });
      setSheetSaving(false);
      if (ok) { Ge(cleaned); setEditField(null); }
      return;
    }
    if (editField === "phone") {
      const raw = draftValue.trim();
      if (!raw) { o({ title: "Please enter a phone number", variant: "destructive" }); return; }
      const formatted = Ir(raw, draftCountry);
      if (formatted.length < 8) { o({ title: "Invalid phone number length", variant: "destructive" }); return; }
      setSheetSaving(true);
      try {
        try { await ye(draftCountry, i.id); } catch {}
        const ok = await persistFields(
          { country: draftCountry.name, country_code: draftCountry.code, currency_code: draftCountry.currency },
          {
            piiPatch: { phone_number: formatted },
            authMeta: { phone_number: formatted },
            successTitle: "Phone number saved",
            successDesc: `Saved as ${formatted} (${draftCountry.name})`
          }
        );
        if (ok) {
          Z(formatted);
          K(draftCountry);
          ue(draftCountry.name);
          ae(draftCountry.code);
          try {
            localStorage.setItem("banterlore_onboarded_phone_" + i.id, formatted);
            window.__banterLoreOnboardedPhone = formatted;
            window.AndroidBridge?.setOnboardedPhoneNumber?.(formatted);
            window.dispatchEvent(new CustomEvent("banterlore:recovery_phone_updated", { detail: { phone: formatted } }));
          } catch {}
          setEditField(null);
        }
      } finally { setSheetSaving(false); }
    }
  };

  const _blSubmitOwnAppeal = async () => {
    if (!_blAppealTxt.trim() || _blAppealTxt.trim().length < 10) {
      o({ title: "Please explain your appeal", description: "Write at least 10 characters so our team can review your request.", variant: "destructive" });
      return;
    }
    _setBlAppealBusy(true);
    try {
      const em = (_blBurnedRec && _blBurnedRec.email) || (i && i.email) || "";
      let ok = false;
      try {
        const { data: res, error: err } = await N.functions.invoke("burn-user", { body: { action: "appeal", email: em, user_id: i && i.id, message: _blAppealTxt.trim() } });
        if (!err && !(res && res.error)) ok = true;
      } catch {}
      if (!ok) {
        await N.from("burn_appeals").insert({ user_id: i && i.id, email: em, message: _blAppealTxt.trim(), status: "pending" });
      }
      _setBlAppealRow({ status: "pending", message: _blAppealTxt.trim(), created_at: new Date().toISOString() });
      _setBlAppealTxt("");
      o({ title: "Appeal submitted", description: "Our team has received your appeal and will review it shortly." });
    } catch (er) {
      o({ title: "Could not submit appeal", description: (er && er.message) || "Please try again.", variant: "destructive" });
    } finally { _setBlAppealBusy(false); }
  };

  if (!i) return e.jsxDEV(gi, {}, void 0, false);

  if (_blBurnedRec) {
    return l.createElement("div", { className: "min-h-screen bg-background flex flex-col items-center justify-center p-5 pb-24" },
      l.createElement("div", { className: "w-full max-w-md bg-card border-2 border-red-500/40 rounded-2xl p-6 space-y-4 shadow-xl text-center" },
        l.createElement("div", { className: "w-14 h-14 rounded-full bg-red-500/15 text-red-500 flex items-center justify-center mx-auto font-black text-2xl" }, "!"),
        l.createElement("h2", { className: "font-display text-2xl font-bold text-red-500" }, "You have been burned"),
        l.createElement("p", { className: "text-xs text-muted-foreground leading-relaxed" }, "Your account has been burned from BanterLore by our team for violating Community Guidelines. Other users see your profile as unavailable."),
        _blBurnedRec.reason ? l.createElement("div", { className: "text-left bg-red-500/10 border border-red-500/25 rounded-xl p-3" },
          l.createElement("p", { className: "text-[10px] font-bold uppercase tracking-wider text-red-500 mb-1" }, "Reason"),
          l.createElement("p", { className: "text-xs text-foreground" }, _blBurnedRec.reason)
        ) : null,
        _blAppealRow ? l.createElement("div", { className: "text-left bg-muted/60 border border-border rounded-xl p-3 space-y-1" },
          l.createElement("p", { className: "text-[11px] font-bold text-foreground" }, "Appeal Status: " + String(_blAppealRow.status || "pending").toUpperCase()),
          _blAppealRow.message ? l.createElement("p", { className: "text-[11px] text-muted-foreground" }, _blAppealRow.message) : null,
          _blAppealRow.admin_response ? l.createElement("p", { className: "text-xs text-primary font-medium pt-1" }, "Response from our team: " + _blAppealRow.admin_response) : null
        ) : null,
        (!_blAppealRow || _blAppealRow.status === "denied") ? l.createElement("div", { className: "text-left space-y-2 pt-2" },
          l.createElement("label", { className: "text-xs font-semibold text-foreground block" }, "Submit an Appeal"),
          l.createElement("textarea", { value: _blAppealTxt, onChange: ev => _setBlAppealTxt(ev.target.value), rows: 4, maxLength: 600, placeholder: "Explain why our team should reconsider and restore your account...", className: "w-full rounded-xl bg-background border border-border p-3 text-xs text-foreground resize-none focus:outline-none focus:ring-1 focus:ring-red-500" }),
          l.createElement("button", { type: "button", disabled: _blAppealBusy, onClick: _blSubmitOwnAppeal, className: "w-full h-10 rounded-xl bg-red-600 hover:bg-red-500 text-white font-bold text-xs transition-all active:scale-98 disabled:opacity-60" }, _blAppealBusy ? "Submitting Appeal..." : "Submit Appeal")
        ) : null
      )
    );
  }

  const isStealth = Pe(i.id, i.email) || k(i.id, i.email);
  const currentCountryObj = sr(wr) || Ve.find(c0 => c0.name === yr) || b;
  const savedNichesDisplay = de.length > 0 ? de : (Y.length > 0 ? Y : (B ? [B] : []));
  const currentNavObj = _navModeOptions.find(opt => opt.id === _blNavMode) || _navModeOptions[0];

  return e.jsxDEV("div", {
    className: "fixed inset-0 z-[70] bg-background flex flex-col",
    children: [
      e.jsxDEV("div", {
        className: "bg-background/95 backdrop-blur-sm border-b border-border shrink-0",
        children: e.jsxDEV("div", {
          className: "px-4 py-3 flex items-center justify-between max-w-lg mx-auto",
          children: [
            e.jsxDEV("button", {
              type: "button",
              onClick: () => T(i && i.id ? `/user/${i.id}?owner=1` : "/"),
              className: "min-h-[48px] flex items-center gap-2 text-muted-foreground hover:text-primary transition-colors font-heading text-sm tracking-wider uppercase cursor-pointer",
              "aria-label": "Return",
              children: [e.jsxDEV(we, { size: 18 }, void 0, false), " Return"]
            }, void 0, true),
            e.jsxDEV("h1", { className: "font-display text-lg tracking-wider text-primary", children: "SETTINGS" }, void 0, false),
            e.jsxDEV("div", { className: "w-16 text-right text-[11px] font-mono text-muted-foreground", children: mediaBusy ? "Syncing..." : "" }, void 0, false)
          ]
        }, void 0, true)
      }, void 0, false),

      e.jsxDEV("div", {
        className: "flex-1 overflow-y-auto pb-16",
        children: e.jsxDEV("div", {
          className: "container mx-auto max-w-lg p-4 space-y-4",
          children: [
            loadingProfile ? e.jsxDEV("div", {
              className: "bg-card border border-border rounded-xl p-4 text-center text-xs text-muted-foreground animate-pulse",
              children: "Loading your saved profile details..."
            }, void 0, false) : null,

            e.jsxDEV("div", {
              className: "bg-card border border-border p-4 rounded-xl space-y-4",
              children: [
                e.jsxDEV("div", {
                  children: [
                    e.jsxDEV("div", {
                      className: "flex items-center justify-between mb-1.5",
                      children: [
                        e.jsxDEV(v, { className: "font-heading text-xs tracking-wider uppercase text-muted-foreground", children: "Cover Photo" }, void 0, false),
                        (p || (h && !w(h))) ? e.jsxDEV("button", {
                          type: "button",
                          onClick: () => J(true),
                          className: "min-h-[36px] px-2 text-xs text-primary font-medium hover:underline",
                          children: "View Full Cover"
                        }, void 0, false) : null
                      ]
                    }, void 0, true),
                    e.jsxDEV("div", {
                      className: "relative h-32 rounded-xl overflow-hidden bg-muted border border-border cursor-pointer",
                      onClick: () => { if (p || (h && !w(h))) J(true); },
                      children: [
                        p ? e.jsxDEV("img", { src: URL.createObjectURL(p), alt: "Cover", className: "w-full h-full object-cover" }, void 0, false)
                          : (h && !w(h)) ? e.jsxDEV("img", { src: h, alt: "Cover", loading: "eager", decoding: "sync", fetchpriority: "high", className: "w-full h-full object-cover", onError: () => O(null) }, void 0, false)
                            : e.jsxDEV("div", { className: "w-full h-full flex items-center justify-center text-muted-foreground", children: e.jsxDEV(M, { size: 22 }, void 0, false) }, void 0, false),
                        e.jsxDEV("div", { className: "absolute inset-0 bg-gradient-to-b from-black/20 via-transparent to-black/40 pointer-events-none" }, void 0, false),
                        e.jsxDEV("label", {
                          className: "absolute bottom-2.5 right-2.5 min-h-[40px] flex items-center gap-1.5 px-3 py-1.5 rounded-full bg-primary/95 text-primary-foreground text-xs font-semibold shadow-md hover:bg-primary cursor-pointer transition-all active:scale-95 z-10",
                          onClick: ev => ev.stopPropagation(),
                          children: [
                            e.jsxDEV(M, { size: 13 }, void 0, false),
                            " Change Cover",
                            e.jsxDEV("input", { type: "file", accept: "image/*", className: "hidden", onChange: Vr }, void 0, false)
                          ]
                        }, void 0, true)
                      ]
                    }, void 0, true)
                  ]
                }, void 0, true),

                e.jsxDEV("div", {
                  className: "flex items-center gap-4 pt-1",
                  children: [
                    e.jsxDEV("div", {
                      className: "relative shrink-0",
                      children: [
                        e.jsxDEV("div", {
                          className: "w-20 h-20 rounded-2xl border-2 border-border overflow-hidden bg-muted flex items-center justify-center cursor-pointer shadow-md",
                          onClick: () => { if (V || (x && !w(x))) ce(true); },
                          children: V ? e.jsxDEV("img", { src: URL.createObjectURL(V), alt: "Avatar", className: "w-full h-full object-cover" }, void 0, false)
                            : (x && !w(x)) ? e.jsxDEV("img", { src: x, alt: "Avatar", loading: "eager", decoding: "sync", fetchpriority: "high", className: "w-full h-full object-cover", onError: () => H(null) }, void 0, false)
                              : e.jsxDEV(le, { size: 32, className: "text-muted-foreground" }, void 0, false)
                        }, void 0, false),
                        e.jsxDEV("label", {
                          className: "absolute -bottom-1.5 -right-1.5 w-9 h-9 rounded-full bg-primary text-primary-foreground flex items-center justify-center cursor-pointer shadow-md hover:scale-105 active:scale-95 transition-transform",
                          title: "Change profile photo",
                          children: [
                            e.jsxDEV(M, { size: 14 }, void 0, false),
                            e.jsxDEV("input", { type: "file", accept: "image/*", className: "hidden", onChange: vr }, void 0, false)
                          ]
                        }, void 0, true)
                      ]
                    }, void 0, true),
                    e.jsxDEV("div", {
                      className: "min-w-0 flex-1",
                      children: [
                        e.jsxDEV("p", { className: "text-base font-heading font-bold text-foreground truncate", children: q || "BanterLore Member" }, void 0, false),
                        e.jsxDEV("p", { className: "text-xs text-primary font-mono truncate", children: u ? `@${u}` : "No handle set" }, void 0, false),
                        e.jsxDEV("p", { className: "text-[11px] text-muted-foreground mt-0.5 truncate", children: i.email || "" }, void 0, false)
                      ]
                    }, void 0, true)
                  ]
                }, void 0, true)
              ]
            }, void 0, true),

            e.jsxDEV("div", {
              className: "bg-card border border-border p-4 rounded-xl space-y-3",
              children: [
                e.jsxDEV("h2", { className: "font-heading text-xs tracking-widest uppercase text-primary font-bold pb-1", children: "Account & Profile Details" }, void 0, false),

                e.jsxDEV(SummaryEditRow, {
                  label: "Display Name",
                  value: q,
                  placeholder: "Add your display name",
                  icon: le,
                  onEdit: () => openEditSheet("display_name"),
                  testTag: "edit_display_name_btn"
                }, void 0, false),

                e.jsxDEV(SummaryEditRow, {
                  label: "Handle (Username)",
                  value: u ? `@${u}` : "",
                  placeholder: "Choose your @handle",
                  icon: mr,
                  onEdit: () => openEditSheet("username"),
                  testTag: "edit_handle_btn"
                }, void 0, false),

                e.jsxDEV(SummaryEditRow, {
                  label: "Bio",
                  value: X,
                  placeholder: "Tell people about yourself...",
                  icon: PencilIcon,
                  onEdit: () => openEditSheet("bio"),
                  testTag: "edit_bio_btn"
                }, void 0, false),

                e.jsxDEV("div", {
                  className: "rounded-xl border border-primary/20 bg-primary/5 p-3 space-y-2.5",
                  children: [
                    e.jsxDEV(SummaryEditRow, {
                      label: "Phone Number",
                      value: F,
                      placeholder: "Add your phone number",
                      sublabel: `${b.flag} ${b.name} (${b.dialCode}) · Used for account recovery & verification`,
                      icon: tr,
                      onEdit: () => openEditSheet("phone"),
                      testTag: "edit_phone_btn"
                    }, void 0, false),
                    e.jsxDEV(YesNoDropdownRow, {
                      id: "phone_public",
                      openId: openDropdown,
                      onToggle: setOpenDropdown,
                      title: "Show Phone Number on Profile",
                      subtitle: "Allow others to view your phone number",
                      value: me,
                      onSelect: makeYesNoHandler("show_phone", me, Ie, "Show Phone Number"),
                      icon: tr,
                      testTag: "dropdown_phone_public"
                    }, void 0, false)
                  ]
                }, void 0, true),

                e.jsxDEV(AccordionDropdownRow, {
                  id: "gender",
                  openId: openDropdown,
                  onToggle: setOpenDropdown,
                  title: "Gender",
                  subtitle: "Saved on your profile details",
                  valueLabel: _fmtGenderLabel(ze),
                  badgeTone: ze ? "primary" : "muted",
                  icon: le,
                  testTag: "dropdown_gender",
                  children: _genderOptions.map(opt => {
                    const active = ze === opt.value;
                    return e.jsxDEV("button", {
                      type: "button",
                      onClick: () => handleSelectGender(opt.value),
                      className: `w-full min-h-[48px] px-3 py-2 rounded-lg border text-left flex items-center justify-between text-xs font-semibold transition-colors cursor-pointer ${active ? "bg-primary/12 border-primary text-primary" : "bg-background/70 border-border text-foreground hover:bg-muted"}`,
                      children: [
                        e.jsxDEV("span", { children: opt.label }, void 0, false),
                        active ? e.jsxDEV(ChkIcon, { size: 15, className: "text-primary" }, void 0, false) : null
                      ]
                    }, opt.value, true);
                  })
                }, void 0, false),

                e.jsxDEV(AccordionDropdownRow, {
                  id: "country",
                  openId: openDropdown,
                  onToggle: setOpenDropdown,
                  title: "Country & Currency",
                  subtitle: c ? `Active currency: ${c}` : "Select your country",
                  valueLabel: currentCountryObj ? `${currentCountryObj.flag} ${currentCountryObj.name}` : (yr || "Select"),
                  badgeTone: yr ? "primary" : "muted",
                  icon: ar,
                  testTag: "dropdown_country",
                  children: e.jsxDEV("div", {
                    className: "max-h-60 overflow-y-auto space-y-1 pr-1",
                    children: Ve.map(cty => {
                      const active = wr ? wr === cty.code : yr === cty.name;
                      return e.jsxDEV("button", {
                        type: "button",
                        onClick: () => handleSelectCountry(cty.code),
                        className: `w-full min-h-[48px] px-3 py-2 rounded-lg border text-left flex items-center justify-between gap-2 text-xs font-medium transition-colors cursor-pointer ${active ? "bg-primary/12 border-primary text-primary font-semibold" : "bg-background/70 border-border text-foreground hover:bg-muted"}`,
                        children: [
                          e.jsxDEV("span", { className: "flex items-center gap-2 truncate", children: [e.jsxDEV("span", { children: cty.flag }, void 0, false), e.jsxDEV("span", { className: "truncate", children: cty.name }, void 0, false)] }, void 0, true),
                          e.jsxDEV("span", { className: "text-[11px] text-muted-foreground font-mono shrink-0", children: cty.currency }, void 0, false)
                        ]
                      }, cty.code, true);
                    })
                  }, void 0, false)
                }, void 0, false),

                e.jsxDEV("div", {
                  className: "rounded-xl border border-border bg-muted/25 px-3.5 py-3 space-y-1.5",
                  children: [
                    e.jsxDEV(v, { className: "font-heading text-[11px] tracking-wider uppercase text-muted-foreground", children: "Date of Birth" }, void 0, false),
                    e.jsxDEV(U, {
                      type: "date",
                      value: Q,
                      max: new Date(new Date().setFullYear(new Date().getFullYear() - 13)).toISOString().split("T")[0],
                      onChange: ev => handleDobChange(ev.target.value),
                      className: "bg-background border-border min-h-[48px]"
                    }, void 0, false),
                    e.jsxDEV("p", { className: "text-[10px] text-muted-foreground", children: "You must be 13+ to use BanterLore." }, void 0, false)
                  ]
                }, void 0, true),

                e.jsxDEV("div", {
                  className: "rounded-xl border border-border bg-muted/20 px-3.5 py-3 space-y-1",
                  children: [
                    e.jsxDEV(v, { className: "font-heading text-[11px] tracking-wider uppercase text-muted-foreground", children: "Account Email" }, void 0, false),
                    e.jsxDEV("p", { className: "text-sm text-foreground/80 font-mono break-all", children: (i && i.email) || "Not set" }, void 0, false)
                  ]
                }, void 0, true)
              ]
            }, void 0, true),

            e.jsxDEV("div", {
              className: "bg-card border border-border p-4 rounded-xl space-y-4",
              children: [
                e.jsxDEV("div", {
                  children: [
                    e.jsxDEV("h2", { className: "font-heading text-xs tracking-widest uppercase text-primary font-bold", children: "Niche & Interests" }, void 0, false),
                    e.jsxDEV("p", { className: "text-[11px] text-muted-foreground mt-0.5", children: "Your saved creator niches and discovery interests" }, void 0, false)
                  ]
                }, void 0, true),

                e.jsxDEV("div", {
                  className: "space-y-1.5",
                  children: [
                    e.jsxDEV("p", { className: "text-[11px] font-heading uppercase tracking-wider text-muted-foreground", children: `Saved Niches (${savedNichesDisplay.length})` }, void 0, false),
                    savedNichesDisplay.length > 0
                      ? e.jsxDEV("div", {
                          className: "flex flex-wrap gap-1.5",
                          children: savedNichesDisplay.map((nId, idx0) => {
                            const isPrimary = B === nId || (!B && idx0 === 0);
                            return e.jsxDEV("span", {
                              className: `inline-flex items-center gap-1 px-2.5 py-1 rounded-full text-xs font-medium border ${isPrimary ? "bg-primary/15 text-primary border-primary/40 font-semibold" : "bg-muted text-foreground border-border"}`,
                              children: [_fmtTaxLabel(nId), isPrimary ? e.jsxDEV("span", { className: "text-[10px] uppercase font-bold opacity-85", children: "Primary" }, void 0, false) : null]
                            }, nId, true);
                          })
                        }, void 0, false)
                      : e.jsxDEV("p", { className: "text-xs text-muted-foreground italic", children: "No niche chosen yet" }, void 0, false)
                  ]
                }, void 0, true),

                e.jsxDEV("div", {
                  className: "space-y-1.5",
                  children: [
                    e.jsxDEV("p", { className: "text-[11px] font-heading uppercase tracking-wider text-muted-foreground", children: `Saved Interests (${fe.length})` }, void 0, false),
                    fe.length > 0
                      ? e.jsxDEV("div", {
                          className: "flex flex-wrap gap-1.5",
                          children: fe.map(intId => e.jsxDEV("span", {
                            className: "inline-flex items-center px-2.5 py-1 rounded-full text-xs font-medium bg-muted text-foreground border border-border",
                            children: _fmtTaxLabel(intId)
                          }, intId, false))
                        }, void 0, false)
                      : e.jsxDEV("p", { className: "text-xs text-muted-foreground italic", children: "No interests chosen yet" }, void 0, false)
                  ]
                }, void 0, true),

                e.jsxDEV("div", {
                  className: "grid grid-cols-2 gap-3 pt-1",
                  children: [
                    e.jsxDEV("button", {
                      type: "button",
                      onClick: () => { setOpenDropdown(null); setTaxonomyModal("niches"); },
                      "data-testid": "open_niche_modal_btn",
                      className: "min-h-[48px] px-4 py-2.5 rounded-xl bg-primary text-primary-foreground font-heading text-xs uppercase tracking-wider font-bold flex items-center justify-center gap-2 shadow-sm hover:opacity-95 active:scale-98 cursor-pointer",
                      children: [e.jsxDEV(ai, { size: 15 }, void 0, false), `Niche (${savedNichesDisplay.length})`]
                    }, void 0, true),
                    e.jsxDEV("button", {
                      type: "button",
                      onClick: () => { setOpenDropdown(null); setTaxonomyModal("interests"); },
                      "data-testid": "open_interests_modal_btn",
                      className: "min-h-[48px] px-4 py-2.5 rounded-xl bg-muted hover:bg-muted/80 text-foreground border border-border font-heading text-xs uppercase tracking-wider font-bold flex items-center justify-center gap-2 active:scale-98 cursor-pointer",
                      children: [e.jsxDEV(je, { size: 15, className: "text-primary" }, void 0, false), `Interests (${fe.length})`]
                    }, void 0, true)
                  ]
                }, void 0, true)
              ]
            }, void 0, true),

            e.jsxDEV("div", {
              className: "bg-card border border-border p-4 rounded-xl space-y-2.5",
              children: [
                e.jsxDEV("h2", { className: "font-heading text-xs tracking-widest uppercase text-primary font-bold", children: "Feed Scroll & Movement" }, void 0, false),
                e.jsxDEV(AccordionDropdownRow, {
                  id: "feed_nav_mode",
                  openId: openDropdown,
                  onToggle: setOpenDropdown,
                  title: "Feed Navigation Mode",
                  subtitle: currentNavObj.desc,
                  valueLabel: currentNavObj.title,
                  badgeTone: "primary",
                  testTag: "dropdown_feed_nav_mode",
                  children: _navModeOptions.map(opt => {
                    const active = _blNavMode === opt.id;
                    return e.jsxDEV("button", {
                      type: "button",
                      onClick: () => handleSelectNavMode(opt.id),
                      className: `w-full min-h-[52px] p-3 rounded-xl border text-left flex items-start justify-between gap-3 transition-colors cursor-pointer ${active ? "bg-primary/12 border-primary" : "bg-background/70 border-border hover:bg-muted"}`,
                      children: [
                        e.jsxDEV("div", {
                          className: "min-w-0",
                          children: [
                            e.jsxDEV("div", {
                              className: "flex items-center gap-2",
                              children: [
                                e.jsxDEV("span", { className: `text-xs font-heading uppercase tracking-wider font-bold ${active ? "text-primary" : "text-foreground"}`, children: opt.title }, void 0, false),
                                opt.badge ? e.jsxDEV("span", { className: "text-[10px] px-1.5 py-0.5 rounded-full bg-primary/15 text-primary font-semibold", children: opt.badge }, void 0, false) : null
                              ]
                            }, void 0, true),
                            e.jsxDEV("p", { className: "text-[11px] text-muted-foreground mt-0.5 leading-snug", children: opt.desc }, void 0, false)
                          ]
                        }, void 0, true),
                        active ? e.jsxDEV(ChkIcon, { size: 16, className: "text-primary shrink-0 mt-0.5" }, void 0, false) : null
                      ]
                    }, opt.id, true);
                  })
                }, void 0, false)
              ]
            }, void 0, true),

            e.jsxDEV("div", {
              className: "bg-card border border-border p-4 rounded-xl space-y-2.5",
              children: [
                e.jsxDEV("h2", { className: "font-heading text-xs tracking-widest uppercase text-primary font-bold pb-1", children: "Privacy & Notifications" }, void 0, false),

                e.jsxDEV(YesNoDropdownRow, {
                  id: "is_public",
                  openId: openDropdown,
                  onToggle: setOpenDropdown,
                  title: "Public Profile",
                  subtitle: isStealth ? "Locked to private (Admin Stealth Mode active)" : "Allow others to view your profile",
                  value: isStealth ? false : Ue,
                  disabled: !!isStealth,
                  onSelect: isStealth ? () => {} : makeYesNoHandler("is_public", Ue, Ae, "Public Profile"),
                  icon: hi,
                  testTag: "dropdown_is_public"
                }, void 0, false),

                e.jsxDEV(YesNoDropdownRow, {
                  id: "show_online",
                  openId: openDropdown,
                  onToggle: setOpenDropdown,
                  title: "Show Online Status",
                  subtitle: isStealth ? "Disabled for administrative stealth account" : "Let others see when you're online",
                  value: isStealth ? false : Oe,
                  disabled: !!isStealth,
                  onSelect: isStealth ? () => {} : makeYesNoHandler("show_online", Oe, Fe, "Show Online Status"),
                  icon: mi,
                  testTag: "dropdown_show_online"
                }, void 0, false),

                e.jsxDEV(YesNoDropdownRow, {
                  id: "show_email",
                  openId: openDropdown,
                  onToggle: setOpenDropdown,
                  title: "Show Email",
                  subtitle: "Display email on your public profile",
                  value: Te,
                  onSelect: makeYesNoHandler("show_email", Te, Re, "Show Email"),
                  testTag: "dropdown_show_email"
                }, void 0, false),

                e.jsxDEV(YesNoDropdownRow, {
                  id: "show_subscribers_list",
                  openId: openDropdown,
                  onToggle: setOpenDropdown,
                  title: "Show Subscribers List",
                  subtitle: "Others see count even when set to No",
                  value: Me,
                  onSelect: makeYesNoHandler("show_subscribers_list", Me, $e, "Show Subscribers List"),
                  icon: ur,
                  testTag: "dropdown_show_subscribers_list"
                }, void 0, false),

                e.jsxDEV("p", { className: "font-heading text-[11px] tracking-wider uppercase text-muted-foreground pt-2", children: "Activity Tab Visibility" }, void 0, false),

                e.jsxDEV(YesNoDropdownRow, {
                  id: "show_reposts",
                  openId: openDropdown,
                  onToggle: setOpenDropdown,
                  title: "Reposts",
                  subtitle: qe ? "Visible to everyone" : "Only you can see this",
                  value: qe,
                  onSelect: makeYesNoHandler("show_reposts", qe, We, "Reposts Visibility")
                }, void 0, false),

                e.jsxDEV(YesNoDropdownRow, {
                  id: "show_favorites",
                  openId: openDropdown,
                  onToggle: setOpenDropdown,
                  title: "Favorites",
                  subtitle: Ye ? "Visible to everyone" : "Only you can see this",
                  value: Ye,
                  onSelect: makeYesNoHandler("show_favorites", Ye, He, "Favorites Visibility")
                }, void 0, false),

                e.jsxDEV(YesNoDropdownRow, {
                  id: "show_liked",
                  openId: openDropdown,
                  onToggle: setOpenDropdown,
                  title: "Liked Videos",
                  subtitle: Je ? "Visible to everyone" : "Only you can see this",
                  value: Je,
                  onSelect: makeYesNoHandler("show_liked", Je, Xe, "Liked Videos Visibility")
                }, void 0, false),

                e.jsxDEV(YesNoDropdownRow, {
                  id: "show_tagged",
                  openId: openDropdown,
                  onToggle: setOpenDropdown,
                  title: "Tagged Videos",
                  subtitle: Ze ? "Visible to everyone" : "Only you can see this",
                  value: Ze,
                  onSelect: makeYesNoHandler("show_tagged", Ze, Ke, "Tagged Videos Visibility")
                }, void 0, false),

                e.jsxDEV("p", { className: "text-[10px] text-muted-foreground px-1", children: "Watch History is always private." }, void 0, false),

                e.jsxDEV(YesNoDropdownRow, {
                  id: "push_notifications",
                  openId: openDropdown,
                  onToggle: setOpenDropdown,
                  title: "Push Notifications",
                  subtitle: "Get alerts even when BanterLore is closed",
                  value: pushOn,
                  saving: pushBusy,
                  onSelect: handlePushToggle,
                  icon: pi,
                  testTag: "dropdown_push_notifications"
                }, void 0, false)
              ]
            }, void 0, true)
          ]
        }, void 0, true)
      }, void 0, false),

      editField ? e.jsxDEV("div", {
        "data-banterlore-modal": "true",
        className: "fixed inset-0 z-[80] bg-black/60 backdrop-blur-xs flex items-end justify-center",
        onClick: () => { if (!sheetSaving) setEditField(null); },
        children: e.jsxDEV("div", {
          role: "dialog",
          "aria-modal": "true",
          onClick: ev => ev.stopPropagation(),
          className: "w-full max-w-lg rounded-t-3xl bg-card border-t border-border p-5 pb-7 shadow-2xl max-h-[68vh] overflow-y-auto space-y-4",
          children: [
            e.jsxDEV("div", { className: "w-10 h-1 rounded-full bg-muted-foreground/30 mx-auto" }, void 0, false),
            e.jsxDEV("div", {
              className: "flex items-center justify-between gap-2",
              children: [
                e.jsxDEV("h3", {
                  className: "font-heading text-base uppercase tracking-wider text-foreground font-bold",
                  children: editField === "display_name" ? "Edit Display Name"
                    : editField === "username" ? "Edit Handle"
                      : editField === "bio" ? "Edit Bio"
                        : "Edit Phone Number"
                }, void 0, false),
                e.jsxDEV("button", {
                  type: "button",
                  onClick: () => { if (!sheetSaving) setEditField(null); },
                  "aria-label": "Close edit sheet",
                  className: "w-12 h-12 rounded-full flex items-center justify-center text-muted-foreground hover:text-foreground hover:bg-muted cursor-pointer",
                  children: e.jsxDEV(we, { size: 20 }, void 0, false)
                }, void 0, false)
              ]
            }, void 0, true),

            editField === "display_name" ? e.jsxDEV("div", {
              className: "space-y-2",
              children: [
                e.jsxDEV(v, { className: "font-heading text-xs tracking-wider uppercase text-muted-foreground", children: "Display Name" }, void 0, false),
                e.jsxDEV(U, {
                  value: draftValue,
                  onChange: ev => setDraftValue(ev.target.value),
                  placeholder: "Enter display name",
                  autoFocus: true,
                  className: "bg-muted border-border min-h-[48px]"
                }, void 0, false)
              ]
            }, void 0, true) : null,

            editField === "username" ? e.jsxDEV("div", {
              className: "space-y-2.5",
              children: [
                e.jsxDEV(v, { className: "font-heading text-xs tracking-wider uppercase text-muted-foreground", children: "Handle (Username)" }, void 0, false),
                e.jsxDEV("div", {
                  className: "relative",
                  children: [
                    e.jsxDEV("span", { className: "absolute left-3.5 top-1/2 -translate-y-1/2 text-muted-foreground text-sm", children: "@" }, void 0, false),
                    e.jsxDEV(U, {
                      value: draftValue,
                      onChange: ev => setDraftValue(ev.target.value.toLowerCase().replace(/[^a-z0-9_.]/g, "")),
                      placeholder: "your_handle",
                      maxLength: 20,
                      autoFocus: true,
                      className: `bg-muted pl-8 pr-10 min-h-[48px] ${
                        (handleCheckStatus === "available" || handleCheckStatus === "current")
                          ? "border-emerald-500 focus-visible:ring-emerald-500"
                          : (handleCheckStatus === "taken" || (draftValue && handleCheckStatus === "invalid"))
                            ? "border-destructive focus-visible:ring-destructive"
                            : "border-border"
                      }`
                    }, void 0, false),
                    e.jsxDEV("div", {
                      className: "absolute right-3 top-1/2 -translate-y-1/2 flex items-center pointer-events-none",
                      children: handleCheckStatus === "checking"
                        ? e.jsxDEV("span", { className: "w-4 h-4 rounded-full border-2 border-primary border-t-transparent animate-spin" }, void 0, false)
                        : (handleCheckStatus === "available" || handleCheckStatus === "current")
                          ? e.jsxDEV(di, { size: 18, className: "text-emerald-500" }, void 0, false)
                          : (handleCheckStatus === "taken" || (draftValue && handleCheckStatus === "invalid"))
                            ? e.jsxDEV(fi, { size: 18, className: "text-destructive" }, void 0, false)
                            : null
                    }, void 0, false)
                  ]
                }, void 0, true),
                handleCheckStatus === "available" ? e.jsxDEV("div", {
                  "data-testid": "handle_available_badge",
                  className: "flex items-center gap-2 rounded-lg border border-emerald-500/35 bg-emerald-500/12 px-3 py-2 text-xs font-semibold text-emerald-500",
                  children: [e.jsxDEV(di, { size: 15, className: "text-emerald-500 shrink-0" }, void 0, false), `@${draftValue} is available`]
                }, void 0, true) : null,
                handleCheckStatus === "current" ? e.jsxDEV("div", {
                  className: "flex items-center gap-2 rounded-lg border border-emerald-500/30 bg-emerald-500/10 px-3 py-2 text-xs font-medium text-emerald-500",
                  children: [e.jsxDEV(di, { size: 15, className: "text-emerald-500 shrink-0" }, void 0, false), "This is your current handle"]
                }, void 0, true) : null,
                handleCheckStatus === "checking" ? e.jsxDEV("p", { className: "text-xs text-muted-foreground font-medium", children: "Checking handle availability..." }, void 0, false) : null,
                e.jsxDEV("div", {
                  className: "space-y-1",
                  children: or.map(rule => e.jsxDEV("div", {
                    className: "flex items-center gap-2 text-xs",
                    children: [
                      rule.test(draftValue) ? e.jsxDEV(di, { size: 14, className: "text-emerald-500" }, void 0, false) : e.jsxDEV(fi, { size: 14, className: "text-destructive" }, void 0, false),
                      e.jsxDEV("span", { className: rule.test(draftValue) ? "text-emerald-500" : "text-muted-foreground", children: rule.label }, void 0, false)
                    ]
                  }, rule.label, true))
                }, void 0, false),
                usernameTakenErr ? e.jsxDEV("div", {
                  className: "flex items-center gap-2 rounded-lg border border-destructive/35 bg-destructive/10 px-3 py-2 text-xs font-medium text-destructive",
                  children: [e.jsxDEV(fi, { size: 15, className: "shrink-0" }, void 0, false), usernameTakenErr]
                }, void 0, true) : null,
                (isVerifiedAccount && te && handleCheckStatus === "available") ? e.jsxDEV("p", {
                  className: "text-[11px] text-amber-500 leading-snug",
                  children: "Note: Verified accounts lock their @handle on the server unless updated by support."
                }, void 0, false) : null
              ]
            }, void 0, true) : null,

            editField === "bio" ? e.jsxDEV("div", {
              className: "space-y-2",
              children: [
                e.jsxDEV(v, { className: "font-heading text-xs tracking-wider uppercase text-muted-foreground", children: "Bio" }, void 0, false),
                e.jsxDEV(Rr, {
                  value: draftValue,
                  onChange: ev => setDraftValue(ev.target.value.slice(0, 300)),
                  placeholder: "Tell people about yourself...",
                  autoFocus: true,
                  className: "bg-muted border-border min-h-[110px]"
                }, void 0, false),
                e.jsxDEV("p", { className: "text-[11px] text-muted-foreground text-right", children: `${draftValue.length}/300` }, void 0, false)
              ]
            }, void 0, true) : null,

            editField === "phone" ? e.jsxDEV("div", {
              className: "space-y-3",
              children: [
                e.jsxDEV("p", { className: "text-xs text-muted-foreground leading-relaxed", children: "Used to recover your BanterLore account if you lose access to your email, and optionally displayed on your profile." }, void 0, false),
                e.jsxDEV("div", {
                  className: "flex gap-2 items-center",
                  children: [
                    e.jsxDEV("select", {
                      value: draftCountry.code,
                      onChange: ev => {
                        const found = Ve.find(c0 => c0.code === ev.target.value);
                        if (found) setDraftCountry(found);
                      },
                      "aria-label": "Country dial code",
                      className: "h-12 px-2.5 rounded-lg bg-muted border border-border text-foreground font-mono text-xs shrink-0 max-w-[140px]",
                      children: Ve.map(c0 => e.jsxDEV("option", { value: c0.code, children: `${c0.flag} ${c0.dialCode} ${c0.code}` }, c0.code, false))
                    }, void 0, false),
                    e.jsxDEV(U, {
                      type: "tel",
                      value: draftValue,
                      onChange: ev => setDraftValue(ev.target.value),
                      placeholder: "712 345678",
                      autoFocus: true,
                      className: "bg-muted border-border font-mono text-sm h-12 flex-1"
                    }, void 0, false)
                  ]
                }, void 0, true)
              ]
            }, void 0, true) : null,

            e.jsxDEV("div", {
              className: "flex gap-2.5 pt-2",
              children: [
                e.jsxDEV(G, {
                  type: "button",
                  variant: "outline",
                  disabled: sheetSaving,
                  onClick: () => setEditField(null),
                  className: "flex-1 h-12 font-heading uppercase tracking-wider text-xs",
                  children: "Cancel"
                }, void 0, false),
                e.jsxDEV(G, {
                  type: "button",
                  disabled: sheetSaving || (editField === "username" && (!draftUsernameValid || handleCheckStatus === "checking" || handleCheckStatus === "taken" || !!usernameTakenErr)),
                  onClick: saveEditSheet,
                  "data-testid": "sheet_save_button",
                  className: "flex-1 h-12 font-heading uppercase tracking-wider text-xs font-bold gap-1.5",
                  children: [e.jsxDEV(je, { size: 15 }, void 0, false), sheetSaving ? "Saving..." : "Save"]
                }, void 0, true)
              ]
            }, void 0, true)
          ]
        }, void 0, true)
      }, void 0, false) : null,

      taxonomyModal ? e.jsxDEV("div", {
        "data-banterlore-modal": "true",
        className: "fixed inset-0 z-[80] bg-black/65 backdrop-blur-xs flex items-center justify-center p-4",
        onClick: () => setTaxonomyModal(null),
        children: e.jsxDEV("div", {
          role: "dialog",
          "aria-modal": "true",
          onClick: ev => ev.stopPropagation(),
          className: "w-full max-w-lg rounded-2xl bg-card border border-border shadow-2xl flex flex-col max-h-[78vh] overflow-hidden",
          children: [
            e.jsxDEV("div", {
              className: "px-4 py-3 border-b border-border flex items-center justify-between gap-2 shrink-0",
              children: [
                e.jsxDEV("div", {
                  children: [
                    e.jsxDEV("h3", { className: "font-heading text-sm uppercase tracking-wider text-primary font-bold", children: taxonomyModal === "niches" ? "Select Your Niches" : "Select Your Interests" }, void 0, false),
                    e.jsxDEV("p", { className: "text-[11px] text-muted-foreground", children: taxonomyModal === "niches" ? "Choose 1–3 creator niches (auto-saved)" : "Choose 1–15 feed interests (auto-saved)" }, void 0, false)
                  ]
                }, void 0, true),
                e.jsxDEV(G, {
                  type: "button",
                  size: "sm",
                  onClick: () => setTaxonomyModal(null),
                  className: "min-h-[40px] px-4 font-heading text-xs uppercase tracking-wider",
                  children: "Done"
                }, void 0, false)
              ]
            }, void 0, true),
            e.jsxDEV("div", {
              className: "p-4 overflow-y-auto flex-1",
              children: taxonomyModal === "niches"
                ? e.jsxDEV(ir, { mode: "niches", selected: de, primary: B, onChange: handleNichesChange, minSelection: 1, maxSelection: 3 }, void 0, false)
                : e.jsxDEV(ir, { mode: "interests", selected: fe, onChange: handleInterestsChange, minSelection: 1, maxSelection: 15 }, void 0, false)
            }, void 0, false)
          ]
        }, void 0, true)
      }, void 0, false) : null,

      (xr && (V || (x && !w(x)))) ? e.jsxDEV("div", {
        className: "fixed inset-0 z-50 bg-black/85 backdrop-blur-md flex items-center justify-center p-4",
        onClick: () => ce(false),
        children: [
          e.jsxDEV("button", { type: "button", onClick: () => ce(false), "aria-label": "Close avatar view", className: "absolute top-4 right-4 w-12 h-12 rounded-full bg-white/10 backdrop-blur-sm flex items-center justify-center text-white hover:bg-white/20 z-10", children: e.jsxDEV(we, { size: 20 }, void 0, false) }, void 0, false),
          e.jsxDEV("div", {
            className: "relative flex flex-col items-center gap-3.5",
            onClick: ev => ev.stopPropagation(),
            children: [
              e.jsxDEV("img", { src: V ? URL.createObjectURL(V) : x, alt: q || "Profile avatar", className: "w-64 h-64 sm:w-72 sm:h-72 object-cover rounded-3xl shadow-2xl ring-4 ring-white/15 bg-zinc-900 select-none" }, void 0, false),
              e.jsxDEV("span", { className: "text-white text-xs font-semibold tracking-wide bg-black/60 px-4 py-1.5 rounded-full border border-white/10", children: "Cropped 200x200 Avatar" }, void 0, false)
            ]
          }, void 0, true)
        ]
      }, void 0, true) : null,

      (gr && (p || (h && !w(h)))) ? e.jsxDEV("div", {
        className: "fixed inset-0 z-50 bg-black/90 backdrop-blur-md flex items-center justify-center p-4",
        onClick: () => J(false),
        children: [
          e.jsxDEV("button", { type: "button", onClick: () => J(false), "aria-label": "Close cover view", className: "absolute top-4 right-4 w-12 h-12 rounded-full bg-white/10 backdrop-blur-sm flex items-center justify-center text-white hover:bg-white/20 z-10", children: e.jsxDEV(we, { size: 20 }, void 0, false) }, void 0, false),
          e.jsxDEV("div", {
            className: "relative flex flex-col items-center gap-3 max-w-full max-h-full",
            onClick: ev => ev.stopPropagation(),
            children: [
              e.jsxDEV("img", { src: p ? URL.createObjectURL(p) : h, alt: "Cover Banner", className: "max-w-[95vw] max-h-[85vh] object-contain rounded-2xl shadow-2xl border border-white/10 select-none" }, void 0, false),
              e.jsxDEV("span", { className: "text-white text-xs font-semibold tracking-wide bg-black/60 px-4 py-1.5 rounded-full border border-white/10", children: "Cover Banner" }, void 0, false)
            ]
          }, void 0, true)
        ]
      }, void 0, true) : null,

      e.jsxDEV(xi, { isOpen: fr, imageSrc: hr, cropType: pr, onClose: () => _e(false), onCropComplete: Pr }, void 0, false)
    ]
  }, void 0, true);
};
export { Ai as default };
