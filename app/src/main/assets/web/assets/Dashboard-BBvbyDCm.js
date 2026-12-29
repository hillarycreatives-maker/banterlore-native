import{E as ke,u as Me,j as e,B as T,L as R,I as me,T as Xe,s as a,M as sr,U as Pr,D as Qr,i as Zr,k as es,l as rs,v as ss,w as ns,x as os,y as is,z as Te,A as ur,a as dr,b as mr,d as hr,e as br,f as fr,g as pr,h as Nr,af as cs,N as xr,ag as ts,V as vr,ah as as}from"./index-BlZXKlh4.js";
import{r as o,L as te,bB as rr,a9 as Mr,I as ms,b3 as _r,aQ as kr,K as ye,N as Fe,O as Sr,o as be,bn as Ae,J as Re,ap as gr,a1 as Dr,a0 as Er,X as bs,m as Ve,U as fs,bI as Be,aP as ps,ac as Ce,i as Ns,E as xs,al as ze,aK as vs,aT as gs,v as jr,aM as _e,aX as Oe,a3 as Ye,ag as je,aI as Ds,bl as Es,aq as js,bp as Vr,bJ as Vs,A as BL_ArrowLeft,av as BL_EyeOff,ar as BL_Refresh,co as BL_ArrowUpRight,n as er,F as BL_Film}from"./vendor-lucide-DK1Ma6XY.js";
import{B as oe}from"./badge-CNmUghp-.js";
import{P as nr}from"./progress-2FvTwVO-.js";
import{S as ys}from"./switch-CqkYwdKP.js";
import{a as RC,A as AC,b as Ar,B as BC,d as Br,C as CG,X as XA,Y as YA,T as TT}from"./vendor-recharts-DYZCVu2z.js";
import{m as Je,A as ws}from"./vendor-framer-DK7bNqiV.js";
import"./vendor-supabase-f4bNl52y.js";
import"./vendor-firebase-CGblQaaN.js";

const fmtNum = (n) => {
  const v = Number(n) || 0;
  if (v >= 1e6) return `${(v / 1e6).toFixed(1)}M`;
  if (v >= 1e3) return `${(v / 1e3).toFixed(1)}K`;
  return Math.round(v).toString();
};

const toDateInput = (d) => {
  const dt = new Date(d);
  return `${dt.getFullYear()}-${String(dt.getMonth() + 1).padStart(2, "0")}-${String(dt.getDate()).padStart(2, "0")}`;
};

const relTime = (s) => {
  if (!s) return "";
  const E = Date.now() - new Date(s).getTime();
  const m = Math.floor(E / 6e4);
  if (m < 1) return "Just now";
  if (m < 60) return `${m}m ago`;
  const h = Math.floor(m / 60);
  if (h < 24) return `${h}h ago`;
  const d = Math.floor(h / 24);
  return d < 30 ? `${d}d ago` : new Date(s).toLocaleDateString();
};

const getCreatorIds = (user, profile) => {
  const list = [
    user?.id,
    profile?.user_id,
    profile?.id,
    ...(typeof window < "u" && typeof window.__banterLoreGetMyIds === "function"
      ? window.__banterLoreGetMyIds(user?.id, profile?.id)
      : [])
  ].filter(Boolean);
  return Array.from(new Set(list.map(String)));
};

const isPurchaseTx = (tx) => {
  if (!tx) return false;
  const st = String(tx.status || "").toLowerCase();
  if (st === "failed" || st === "cancelled" || st === "rejected") return false;
  const amt = Number(tx.amount) || 0;
  if (amt <= 0) return false;
  const t = String(tx.transaction_type || "").toLowerCase();
  const desc = String(tx.description || "").toLowerCase();
  if (
    t.includes("gift") ||
    t.includes("unlock") ||
    t.includes("reward") ||
    t.includes("invite") ||
    t.includes("referral") ||
    t.includes("bonus") ||
    t.includes("boost") ||
    t.includes("refund") ||
    t.includes("earning")
  ) return false;
  if (
    t === "purchase" ||
    t === "coin_purchase" ||
    t === "paystack_purchase" ||
    t === "topup" ||
    t === "buy_coins" ||
    t === "wallet_topup" ||
    t.includes("purchase")
  ) return true;
  return (desc.includes("coin purchase") || desc.includes("purchased coins") || desc.includes("paystack")) &&
    !desc.includes("gift") && !desc.includes("unlock") && !desc.includes("reward");
};

const isUnlockEarningTx = (tx) => {
  if (!tx) return false;
  const amt = Number(tx.amount) || 0;
  if (amt <= 0) return false;
  const t = String(tx.transaction_type || "").toLowerCase();
  return (
    t === "song_unlock_earning" ||
    t === "video_unlock_earning" ||
    t === "video_song_unlock_earning" ||
    t === "music_unlock_earning" ||
    t.includes("unlock_earning")
  );
};

const isVideoSongRecord = (s) => {
  if (!s) return false;
  if (s.video_url) return true;
  const mt = String(s.media_type || s.post_type || "").toLowerCase();
  if (mt === "video" || mt === "music_video") return true;
  const tags = Array.isArray(s.specialization_tags) ? s.specialization_tags.join(" ") : String(s.specialization_tags || "");
  if (tags.toLowerCase().includes("official_music_video")) return true;
  return String(s.media_url || "").includes("/music_videos/");
};

const getWindowBounds = (period, customFrom, customTo) => {
  const now = new Date();
  const end = new Date(now);
  end.setHours(23, 59, 59, 999);

  if (period === "today") {
    const start = new Date(now);
    start.setHours(0, 0, 0, 0);
    return { start, end, granularity: "hour" };
  }
  if (period === "1w" || period === "7d") {
    const start = new Date(now);
    start.setDate(start.getDate() - 6);
    start.setHours(0, 0, 0, 0);
    return { start, end, granularity: "day" };
  }
  if (period === "1m" || period === "28d") {
    const start = new Date(now);
    start.setDate(start.getDate() - (period === "28d" ? 27 : 29));
    start.setHours(0, 0, 0, 0);
    return { start, end, granularity: "day" };
  }
  if (period === "2m") {
    const start = new Date(now);
    start.setDate(start.getDate() - 59);
    start.setHours(0, 0, 0, 0);
    return { start, end, granularity: "day" };
  }
  if (period === "90d") {
    const start = new Date(now);
    start.setDate(start.getDate() - 89);
    start.setHours(0, 0, 0, 0);
    return { start, end, granularity: "day" };
  }
  if (period === "6m") {
    const start = new Date(now);
    start.setMonth(start.getMonth() - 5, 1);
    start.setHours(0, 0, 0, 0);
    return { start, end, granularity: "month" };
  }
  if (period === "1y") {
    const start = new Date(now);
    start.setFullYear(start.getFullYear() - 1);
    start.setHours(0, 0, 0, 0);
    return { start, end, granularity: "month" };
  }
  if (period === "custom" && customFrom && customTo) {
    const s = new Date(`${customFrom}T00:00:00`);
    const en = new Date(`${customTo}T23:59:59.999`);
    if (!Number.isNaN(s.getTime()) && !Number.isNaN(en.getTime()) && s <= en) {
      const days = (en - s) / 86400000;
      return {
        start: s,
        end: en,
        granularity: days < 1.5 ? "hour" : days > 120 ? "month" : "day"
      };
    }
  }
  const start = new Date(now);
  start.setHours(0, 0, 0, 0);
  return { start, end, granularity: "hour" };
};

const buildTimeSeries = (start, end, granularity, events, mapper) => {
  const buckets = new Map();
  const keyFor = (dt) => {
    if (granularity === "hour") return `${String(dt.getHours()).padStart(2, "0")}:00`;
    if (granularity === "month") return `${dt.getFullYear()}-${String(dt.getMonth() + 1).padStart(2, "0")}`;
    return toDateInput(dt);
  };
  const labelFor = (dt) => {
    if (granularity === "hour") return `${String(dt.getHours()).padStart(2, "0")}:00`;
    if (granularity === "month") return dt.toLocaleDateString("en-US", { month: "short", year: "2-digit" });
    return dt.toLocaleDateString("en-US", { month: "short", day: "numeric" });
  };

  const cur = new Date(start);
  const maxSteps = granularity === "hour" ? 24 : granularity === "month" ? 15 : 130;
  let guard = 0;
  while (cur <= end && guard < maxSteps) {
    const k = keyFor(cur);
    if (!buckets.has(k)) {
      buckets.set(k, {
        key: k,
        label: labelFor(cur),
        value: 0,
        organic: 0,
        boosted: 0,
        gifts: 0,
        unlocks: 0,
        visits: 0
      });
    }
    if (granularity === "hour") cur.setHours(cur.getHours() + 1);
    else if (granularity === "month") cur.setMonth(cur.getMonth() + 1, 1);
    else cur.setDate(cur.getDate() + 1);
    guard++;
  }

  events.forEach((ev) => {
    const iso = ev.created_at || ev.ts;
    if (!iso) return;
    const ms = new Date(iso).getTime();
    if (ms < start.getTime() || ms > end.getTime()) return;
    const b = buckets.get(keyFor(new Date(ms)));
    if (b) mapper(b, ev);
  });

  return Array.from(buckets.values());
};

const We = { followers: 1e3, subscribers: 10, views: 5e3, watchHours: 100 };

const ks = ({ open: i, onOpenChange: p, walletBalance: H, creatorIds: propCids, statsOverride }) => {
  const { user: J } = ke();
  const { toast: w } = Me();
  const { formatLocal: re, currency: se, country: wdCountry } = Pr();
  const [r, K] = o.useState(true);
  const [I, X] = o.useState(false);
  const [D, M] = o.useState({ followers: 0, subscribers: 0, organicWatchSeconds: 0, organicViews: 0 });
  const [B, Q] = o.useState(We);
  const [C, U] = o.useState({ coinToKsh: 0.5, flatFee: 0, basePct: 0, mpesaPct: 0, bankPct: 0, paypalPct: 0 });
  const [m, N] = o.useState("");
  const [x, P] = o.useState("mpesa");
  const [c, d] = o.useState("");

  o.useEffect(() => {
    if (!i || !J) return;
    K(true);
    (async () => {
      const _sw = async (pr, fb) => {
        try {
          const rs2 = await pr;
          return rs2 && !rs2.error ? rs2 : fb;
        } catch {
          return fb;
        }
      };
      const cids = propCids && propCids.length ? propCids : [J.id];
      const [{ count: b }, { count: F }, { data: Z }, { data: G }] = await Promise.all([
        _sw(a.from("follows").select("id", { count: "exact", head: true }).in("following_id", cids), { count: 0 }),
        _sw(a.from("subscriptions").select("id", { count: "exact", head: true }).in("subscribed_to_id", cids), { count: 0 }),
        _sw(a.from("monetization_criteria").select("*").limit(1).maybeSingle(), { data: null }),
        _sw(a.from("platform_economy_settings").select("*").limit(1).maybeSingle(), { data: null })
      ]);
      if (Z) {
        Q({
          followers: Number(Z.min_followers) || We.followers,
          subscribers: Number(Z.min_subscribers) || We.subscribers,
          views: Number(Z.min_views) || We.views,
          watchHours: Number(Z.min_watch_hours) || We.watchHours
        });
      }
      if (G) {
        U({
          coinToKsh: Number(G.coin_to_ksh) || 0.5,
          flatFee: Number(G.withdrawal_fee_flat_ksh) || 0,
          basePct: Number(G.withdrawal_fee_percent) || 0,
          mpesaPct: Number(G.withdrawal_mpesa_fee_percent) || 0,
          bankPct: Number(G.withdrawal_bank_fee_percent) || 0,
          paypalPct: Number(G.withdrawal_paypal_fee_percent) || 0
        });
      }
      M({
        followers: statsOverride?.followers ?? (b || 0),
        subscribers: statsOverride?.subscribers ?? (F || 0),
        organicWatchSeconds: Math.round((statsOverride?.organicWatchHours || 0) * 3600),
        organicViews: statsOverride?.organicViews ?? 0
      });
      K(false);
    })();
  }, [i, J, propCids, statsOverride]);

  const n = D.organicWatchSeconds / 3600;
  const h = D.followers >= B.followers && D.subscribers >= B.subscribers && n >= B.watchHours && D.organicViews >= B.views;
  const v = [
    { label: "Followers", current: D.followers, required: B.followers, suffix: "" },
    { label: "Subscribers", current: D.subscribers, required: B.subscribers, suffix: "" },
    { label: "Organic Watch Hours", current: Math.round(n * 10) / 10, required: B.watchHours, suffix: "h" },
    { label: "Organic Views", current: D.organicViews, required: B.views, suffix: "" }
  ];

  const z = async () => {
    const b = parseFloat(m);
    if (!b || b <= 0) {
      w({ title: "Enter a valid amount", variant: "destructive" });
      return;
    }
    if (b > H) {
      w({ title: "Amount exceeds balance", variant: "destructive" });
      return;
    }
    if (!c.trim()) {
      w({ title: "Add payout details", description: "e.g. M-Pesa number, bank account, PayPal email", variant: "destructive" });
      return;
    }
    X(true);
    try {
      const { data: F, error: q } = await a.functions.invoke("request-withdrawal", {
        body: { amount_coins: b, payout_method: x, payout_details: { destination: c.trim() } }
      });
      if (q) throw q;
      if (F?.error) throw new Error(F.error);
      w({ title: "Withdrawal requested!", description: "Admin will review and process your payout." });
      p(false);
      N("");
      d("");
      window.dispatchEvent(new Event("wallet-updated"));
    } catch (F) {
      w({ title: "Error", description: F.message || "Failed to request withdrawal", variant: "destructive" });
    } finally {
      X(false);
    }
  };

  const _ = parseFloat(m || "0") * C.coinToKsh;
  const $ = x === "mpesa" ? C.mpesaPct : x === "bank" ? C.bankPct : x === "paypal" ? C.paypalPct : 0;
  const W = C.basePct + $;
  const g = C.flatFee + _ * W / 100;
  const ie = Math.max(0, _ - g);

  const regionUnlocked = (() => {
    const raw = typeof localStorage < "u" ? localStorage.getItem("banterlore_withdrawal_control") : null;
    let ok = false;
    try {
      if (raw) {
        const ctrl = JSON.parse(raw);
        if (ctrl && ctrl.enabled) {
          if (!ctrl.countries || ctrl.countries.includes("ALL")) ok = true;
          else {
            const uC = (wdCountry || (typeof localStorage < "u" ? localStorage.getItem("banterlore_selected_country") : "") || "").toUpperCase();
            ok = !!uC && ctrl.countries.some((k) => k.toUpperCase() === uC);
          }
        }
      }
    } catch {}
    return ok;
  })();

  return e.jsxDEV(Qr, {
    open: i,
    onOpenChange: p,
    children: e.jsxDEV(Zr, {
      className: "max-w-md",
      children: [
        e.jsxDEV(es, {
          children: e.jsxDEV(rs, {
            className: "font-display text-lg tracking-wider flex items-center gap-2",
            children: [e.jsxDEV(rr, { size: 18, className: "text-primary" }, void 0, !1), " Request Withdrawal"]
          }, void 0, !0)
        }, void 0, !1),
        r
          ? e.jsxDEV("div", {
              className: "flex items-center justify-center py-8 text-muted-foreground",
              children: [e.jsxDEV(te, { className: "animate-spin mr-2", size: 16 }, void 0, !1), " Checking eligibility..."]
            }, void 0, !0)
          : !regionUnlocked
            ? e.jsxDEV("div", {
                className: "p-4 bg-card border border-[#EF3154]/30 rounded-2xl space-y-3 text-center my-2",
                children: [
                  e.jsxDEV("div", { className: "w-12 h-12 rounded-full bg-[#EF3154]/15 text-[#EF3154] flex items-center justify-center mx-auto", children: e.jsxDEV(Mr, { size: 24 }, void 0, !1) }, void 0, !1),
                  e.jsxDEV("h4", { className: "font-bold text-sm text-foreground", children: "Withdrawal is not yet active now" }, void 0, !1),
                  e.jsxDEV("p", { className: "text-xs text-muted-foreground leading-relaxed max-w-sm mx-auto", children: "Continue earning on BanterLore! Platform withdrawals are currently locked while reserves accumulate. The moment withdrawal unlocks for your country, you will be notified." }, void 0, !1)
                ]
              }, void 0, !0)
            : h
              ? e.jsxDEV("div", {
                  className: "space-y-3",
                  children: [
                    e.jsxDEV("div", {
                      className: "bg-emerald-500/10 border border-emerald-500/30 rounded-lg p-3",
                      children: [
                        e.jsxDEV("p", { className: "text-xs text-emerald-500 font-medium", children: "Eligible to withdraw" }, void 0, !1),
                        e.jsxDEV("p", { className: "text-[11px] text-muted-foreground mt-0.5", children: ["Wallet balance: ", H.toFixed(2), " coins"] }, void 0, !0)
                      ]
                    }, void 0, !0),
                    e.jsxDEV("div", {
                      children: [
                        e.jsxDEV(R, { className: "text-xs", children: "Amount (coins)" }, void 0, !1),
                        e.jsxDEV(me, { type: "number", min: 0, max: H, value: m, onChange: (b) => N(b.target.value), placeholder: "e.g. 500" }, void 0, !1),
                        m && e.jsxDEV("div", {
                          className: "text-[10px] text-muted-foreground mt-1 space-y-0.5",
                          children: [
                            e.jsxDEV("p", { children: ["Gross: KSh ", _.toFixed(2)] }, void 0, !0),
                            g > 0 && e.jsxDEV("p", { className: "text-amber-500", children: ["Fee: -KSh ", g.toFixed(2), " (", W, "% + KSh ", C.flatFee, ")"] }, void 0, !0),
                            e.jsxDEV("p", { className: "text-foreground font-medium", children: ["You receive: KSh ", ie.toFixed(2), se !== "KES" && e.jsxDEV(e.Fragment, { children: [" · ", re(ie)] }, void 0, !0)] }, void 0, !0)
                          ]
                        }, void 0, !0)
                      ]
                    }, void 0, !0),
                    e.jsxDEV("div", {
                      children: [
                        e.jsxDEV(R, { className: "text-xs", children: "Payout method" }, void 0, !1),
                        e.jsxDEV(ss, {
                          value: x,
                          onValueChange: P,
                          children: [
                            e.jsxDEV(ns, { children: e.jsxDEV(os, {}, void 0, !1) }, void 0, !1),
                            e.jsxDEV(is, {
                              children: [
                                e.jsxDEV(Te, { value: "mpesa", children: "M-Pesa" }, void 0, !1),
                                e.jsxDEV(Te, { value: "bank", children: "Bank Transfer" }, void 0, !1),
                                e.jsxDEV(Te, { value: "paypal", children: "PayPal" }, void 0, !1),
                                e.jsxDEV(Te, { value: "other", children: "Other" }, void 0, !1)
                              ]
                            }, void 0, !0)
                          ]
                        }, void 0, !0)
                      ]
                    }, void 0, !0),
                    e.jsxDEV("div", {
                      children: [
                        e.jsxDEV(R, { className: "text-xs", children: "Payout details" }, void 0, !1),
                        e.jsxDEV(Xe, { value: c, onChange: (b) => d(b.target.value), rows: 2, placeholder: "Phone number / account number / email" }, void 0, !1)
                      ]
                    }, void 0, !0),
                    e.jsxDEV("p", { className: "text-[10px] text-muted-foreground", children: "Manual review by admin. Coins are held the moment you submit." }, void 0, !1),
                    e.jsxDEV(T, {
                      onClick: z,
                      disabled: I,
                      className: "w-full",
                      children: [I ? e.jsxDEV(te, { className: "animate-spin mr-2", size: 14 }, void 0, !1) : null, "Request Withdrawal"]
                    }, void 0, !0)
                  ]
                }, void 0, !0)
              : e.jsxDEV("div", {
                  className: "space-y-4",
                  children: [
                    e.jsxDEV("div", {
                      className: "bg-muted/50 border border-border rounded-lg p-3 flex items-start gap-2",
                      children: [
                        e.jsxDEV(Mr, { size: 14, className: "text-amber-500 mt-0.5 shrink-0" }, void 0, !1),
                        e.jsxDEV("div", {
                          children: [
                            e.jsxDEV("p", { className: "text-xs font-medium text-foreground", children: "Withdrawals are locked" }, void 0, !1),
                            e.jsxDEV("p", { className: "text-[11px] text-muted-foreground mt-0.5", children: "Reach all 4 organic milestones to unlock payouts." }, void 0, !1)
                          ]
                        }, void 0, !0)
                      ]
                    }, void 0, !0),
                    e.jsxDEV("div", {
                      className: "space-y-2.5",
                      children: v.map((b) => {
                        const F = b.current >= b.required;
                        const q = Math.min(100, b.current / Math.max(1, b.required) * 100);
                        return e.jsxDEV("div", {
                          className: "space-y-1",
                          children: [
                            e.jsxDEV("div", {
                              className: "flex items-center justify-between text-xs",
                              children: [
                                e.jsxDEV("span", {
                                  className: "flex items-center gap-1.5",
                                  children: [F ? e.jsxDEV(ms, { size: 12, className: "text-emerald-500" }, void 0, !1) : e.jsxDEV(_r, { size: 12, className: "text-muted-foreground" }, void 0, !1), b.label]
                                }, void 0, !0),
                                e.jsxDEV("span", {
                                  className: F ? "text-emerald-500 font-semibold" : "text-muted-foreground",
                                  children: [b.current.toLocaleString(), b.suffix, " / ", b.required.toLocaleString(), b.suffix]
                                }, void 0, !0)
                              ]
                            }, void 0, !0),
                            e.jsxDEV(nr, { value: q, className: "h-1.5" }, void 0, !1)
                          ]
                        }, b.label, !0);
                      })
                    }, void 0, !1)
                  ]
                }, void 0, !0)
      ]
    }, void 0, !0)
  }, void 0, !1);
};

const qe = {
  followers: { icon: Sr, label: "Followers Package", color: "text-emerald-400", bg: "bg-emerald-500/10", border: "border-emerald-500/30" },
  views: { icon: Fe, label: "Views Package", color: "text-sky-400", bg: "bg-sky-500/10", border: "border-sky-500/30" },
  engagement: { icon: ye, label: "Engagement Package", color: "text-rose-400", bg: "bg-rose-500/10", border: "border-rose-500/30" }
};

const wr = {
  active: { label: "Active", cls: "bg-emerald-500/15 text-emerald-500" },
  paused: { label: "Paused", cls: "bg-amber-500/15 text-amber-500" },
  completed: { label: "Completed", cls: "bg-sky-500/15 text-sky-500" },
  expired: { label: "Expired", cls: "bg-muted text-muted-foreground" },
  cancelled: { label: "Cancelled", cls: "bg-destructive/15 text-destructive" }
};

const Ms = ({ creatorIds: propCids }) => {
  const { user: i } = ke();
  const { toast: p } = Me();
  const [H, J] = o.useState([]);
  const [w, re] = o.useState(true);
  const [se, r] = o.useState("all");
  const [K, I] = o.useState(null);
  const [X, D] = o.useState("50");
  const [M, B] = o.useState(false);
  const [Q, C] = o.useState(null);
  const [U, m] = o.useState(0);

  const cids = propCids && propCids.length ? propCids : (i ? [i.id] : []);

  const N = o.useCallback(async () => {
    if (!i || cids.length === 0) return;
    re(true);
    try {
      const [{ data: n }, { data: h }] = await Promise.all([
        a.from("post_boosts").select("*").in("user_id", cids).order("created_at", { ascending: false }),
        a.from("wallets").select("balance").in("user_id", cids).limit(1).maybeSingle()
      ]);
      m(h?.balance || 0);
      const v = n || [];
      const z = [...new Set(v.map((_) => _.post_id).filter(Boolean))];
      if (z.length) {
        const [{ data: _ }, { data: $ }] = await Promise.all([
          a.from("user_posts").select("id, caption, media_url, thumbnail_url, post_type").in("id", z),
          a.from("posted_songs").select("id, title, image_url").in("id", z)
        ]);
        const W = new Map();
        (_ || []).forEach((g) => W.set(g.id, { ...g, media_url: g.thumbnail_url || (g.post_type === "video" ? null : g.media_url) }));
        ($ || []).forEach((g) => W.set(g.id, { caption: g.title, media_url: g.image_url, post_type: "song" }));
        v.forEach((g) => { g.post = W.get(g.post_id); });
      }
      J(v);
    } catch (n) {
      p({ title: "Couldn't load boosts", description: n.message, variant: "destructive" });
    } finally {
      re(false);
    }
  }, [i, cids.join(","), p]);

  o.useEffect(() => { N(); }, [N]);

  o.useEffect(() => {
    if (!i) return;
    const n = a.channel("dashboard-boosts")
      .on("postgres_changes", { event: "*", schema: "public", table: "post_boosts", filter: `user_id=eq.${i.id}` }, () => N())
      .subscribe();
    return () => { a.removeChannel(n); };
  }, [i, N]);

  const x = async (n, h) => {
    B(true);
    try {
      const { error: v } = await a.from("post_boosts").update({
        status: h,
        ...(h === "cancelled" || h === "completed" ? { completed_at: new Date().toISOString() } : {})
      }).eq("id", n.id);
      if (v) throw v;
      p({ title: h === "active" ? "Boost resumed" : h === "paused" ? "Boost paused" : "Boost cancelled" });
      N();
    } catch (v) {
      p({ title: "Action failed", description: v.message, variant: "destructive" });
    } finally {
      B(false);
      C(null);
    }
  };

  const P = async () => {
    if (!K || !i) return;
    const n = Number(X);
    if (!Number.isFinite(n) || n <= 0) {
      p({ title: "Enter a valid amount", variant: "destructive" });
      return;
    }
    if (n > U) {
      p({ title: "Not enough coins", description: `You have ${U} coins. Top up your wallet first.`, variant: "destructive" });
      return;
    }
    B(true);
    try {
      const { error: h } = await a.rpc("topup_post_boost", { _boost_id: K.id, _amt: n });
      if (h) throw h;
      p({ title: "Funds added", description: `${n} coins added to this boost.` });
      I(null);
      D("50");
      N();
    } catch (h) {
      p({ title: "Top-up failed", description: h.message, variant: "destructive" });
    } finally {
      B(false);
    }
  };

  const c = H.filter((n) => (se === "all" ? true : n.status === se));
  const d = H.find((n) => n.status === "active") || H.find((n) => n.status === "paused") || (H.length > 0 ? H[0] : null);

  if (w) {
    return e.jsxDEV("div", {
      className: "flex items-center justify-center py-16 text-muted-foreground gap-2",
      children: [e.jsxDEV(te, { size: 16, className: "animate-spin text-primary" }, void 0, !1), e.jsxDEV("span", { className: "text-xs", children: "Loading boost analytics..." }, void 0, !1)]
    }, void 0, !0);
  }

  return e.jsxDEV("div", {
    className: "space-y-4",
    children: [
      d
        ? (() => {
            const n = qe[d.goal] || qe.views;
            const h = wr[d.status] || wr.active;
            const v = d.budget_coins > 0 ? Math.min(100, Number(d.spent_coins) / Number(d.budget_coins) * 100) : 0;
            const z = d.post?.post_type === "song" ? be : d.post?.post_type === "video" ? Ns : Ae;
            return e.jsxDEV("div", {
              className: `bg-card border ${n.border} rounded-2xl p-5 space-y-4 shadow-sm`,
              children: [
                e.jsxDEV("div", {
                  className: "flex items-center justify-between",
                  children: [
                    e.jsxDEV("div", {
                      className: "flex items-center gap-2",
                      children: [
                        e.jsxDEV("div", { className: `w-8 h-8 rounded-lg ${n.bg} flex items-center justify-center`, children: e.jsxDEV(Re, { size: 16, className: "text-primary" }, void 0, !1) }, void 0, !1),
                        e.jsxDEV("div", {
                          children: [
                            e.jsxDEV("span", { className: "text-[10px] text-muted-foreground uppercase tracking-widest font-semibold block", children: "Current Boosted Post" }, void 0, !1),
                            e.jsxDEV("h3", {
                              className: "font-heading text-sm text-foreground flex items-center gap-1.5",
                              children: [n.label, e.jsxDEV("span", { className: `text-[9px] font-medium tracking-wider uppercase px-2 py-0.5 rounded-full ${h.cls}`, children: h.label }, void 0, !1)]
                            }, void 0, !0)
                          ]
                        }, void 0, !0)
                      ]
                    }, void 0, !0),
                    d.niche && e.jsxDEV(oe, { variant: "outline", className: "text-[10px] capitalize", children: d.niche }, void 0, !1)
                  ]
                }, void 0, !0),
                e.jsxDEV("div", {
                  className: "flex items-center gap-3 bg-muted/30 rounded-xl p-3 border border-border",
                  children: [
                    e.jsxDEV("div", {
                      className: "w-12 h-12 rounded-lg bg-muted overflow-hidden shrink-0 flex items-center justify-center",
                      children: d.post?.media_url
                        ? e.jsxDEV("img", { src: xr(d.post.media_url), alt: "", className: "w-full h-full object-cover" }, void 0, !1)
                        : e.jsxDEV(z, { size: 18, className: "text-muted-foreground" }, void 0, !1)
                    }, void 0, !1),
                    e.jsxDEV("div", {
                      className: "flex-1 min-w-0",
                      children: [
                        e.jsxDEV("p", { className: "text-xs font-medium text-foreground truncate", children: d.post?.caption || "Boosted Content" }, void 0, !1),
                        e.jsxDEV("p", { className: "text-[10px] text-muted-foreground mt-0.5", children: ["Package target pacing: ", Math.round(v), "% delivered"] }, void 0, !0)
                      ]
                    }, void 0, !0)
                  ]
                }, void 0, !0),
                e.jsxDEV("div", {
                  children: [
                    e.jsxDEV("p", { className: "text-[11px] font-heading uppercase tracking-wider text-muted-foreground mb-2", children: "Post Performance On This Package" }, void 0, !1),
                    e.jsxDEV("div", {
                      className: "grid grid-cols-3 gap-2",
                      children: [
                        e.jsxDEV("div", { className: "bg-background/80 border border-border rounded-xl p-3 text-center", children: [e.jsxDEV(Sr, { size: 14, className: "text-emerald-400 mx-auto mb-1" }, void 0, !1), e.jsxDEV("p", { className: "font-heading text-lg text-foreground", children: fmtNum(d.followers_gained || 0) }, void 0, !1), e.jsxDEV("p", { className: "text-[9px] text-muted-foreground uppercase tracking-wider", children: "Followers" }, void 0, !1)] }, void 0, !0),
                        e.jsxDEV("div", { className: "bg-background/80 border border-border rounded-xl p-3 text-center", children: [e.jsxDEV(Fe, { size: 14, className: "text-sky-400 mx-auto mb-1" }, void 0, !1), e.jsxDEV("p", { className: "font-heading text-lg text-foreground", children: fmtNum(d.views_gained || 0) }, void 0, !1), e.jsxDEV("p", { className: "text-[9px] text-muted-foreground uppercase tracking-wider", children: "Views" }, void 0, !1)] }, void 0, !0),
                        e.jsxDEV("div", { className: "bg-background/80 border border-border rounded-xl p-3 text-center", children: [e.jsxDEV(ye, { size: 14, className: "text-rose-400 mx-auto mb-1" }, void 0, !1), e.jsxDEV("p", { className: "font-heading text-lg text-foreground", children: fmtNum(d.engagement_gained || 0) }, void 0, !1), e.jsxDEV("p", { className: "text-[9px] text-muted-foreground uppercase tracking-wider", children: "Engagement" }, void 0, !1)] }, void 0, !0)
                      ]
                    }, void 0, !0)
                  ]
                }, void 0, !0),
                e.jsxDEV("div", {
                  className: "space-y-1.5 pt-1",
                  children: [
                    e.jsxDEV("div", { className: "flex items-center justify-between text-[11px] text-muted-foreground", children: [e.jsxDEV("span", { children: "Package Delivery Progress" }, void 0, !1), e.jsxDEV("span", { className: "font-semibold text-foreground", children: [Math.round(v), "%"] }, void 0, !0)] }, void 0, !0),
                    e.jsxDEV(nr, { value: v, className: "h-2" }, void 0, !1)
                  ]
                }, void 0, !0),
                e.jsxDEV("div", {
                  className: "flex items-center gap-2 pt-1",
                  children: [
                    e.jsxDEV(T, { size: "sm", variant: "outline", className: "flex-1 text-[11px] gap-1 h-9", onClick: () => { I(d); D("50"); }, disabled: d.status === "cancelled" || M, children: [e.jsxDEV(gr, { size: 12 }, void 0, !1), " Add Budget"] }, void 0, !0),
                    d.status === "active" && e.jsxDEV(T, { size: "sm", variant: "outline", className: "flex-1 text-[11px] gap-1 h-9", onClick: () => x(d, "paused"), disabled: M, children: [e.jsxDEV(Dr, { size: 12 }, void 0, !1), " Pause"] }, void 0, !0),
                    d.status === "paused" && e.jsxDEV(T, { size: "sm", variant: "outline", className: "flex-1 text-[11px] gap-1 h-9", onClick: () => x(d, "active"), disabled: M, children: [e.jsxDEV(Er, { size: 12 }, void 0, !1), " Resume"] }, void 0, !0),
                    (d.status === "active" || d.status === "paused") && e.jsxDEV(T, { size: "sm", variant: "outline", className: "text-[11px] gap-1 h-9 text-destructive hover:text-destructive", onClick: () => C(d), disabled: M, "aria-label": "Cancel boost", children: e.jsxDEV(bs, { size: 12 }, void 0, !1) }, void 0, !1)
                  ]
                }, void 0, !0)
              ]
            }, void 0, !0);
          })()
        : e.jsxDEV("div", {
            className: "bg-card border border-border rounded-2xl p-6 text-center space-y-3",
            children: [
              e.jsxDEV("div", { className: "w-12 h-12 rounded-full bg-primary/10 flex items-center justify-center mx-auto text-primary", children: e.jsxDEV(Re, { size: 22 }, void 0, !1) }, void 0, !1),
              e.jsxDEV("div", {
                children: [
                  e.jsxDEV("h3", { className: "text-sm font-semibold text-foreground", children: "No Active Boost" }, void 0, !1),
                  e.jsxDEV("p", { className: "text-xs text-muted-foreground max-w-sm mx-auto mt-1", children: "Tap any post or song in your Content tab and pick Boost to launch a growth package." }, void 0, !1)
                ]
              }, void 0, !0)
            ]
          }, void 0, !0),

      e.jsxDEV("div", {
        className: "flex items-center justify-between pt-2",
        children: [
          e.jsxDEV("h3", { className: "text-xs font-semibold text-foreground uppercase tracking-wider", children: "Boost History" }, void 0, !1),
          e.jsxDEV("div", {
            className: "flex items-center gap-1",
            children: ["all", "active", "paused", "completed"].map((n) => {
              const h = se === n;
              return e.jsxDEV("button", {
                onClick: () => r(n),
                className: `px-2.5 py-1 rounded-full text-[10px] font-heading tracking-wider uppercase transition-colors ${h ? "bg-primary text-primary-foreground" : "bg-muted/40 text-muted-foreground hover:text-foreground"}`,
                children: n
              }, n, !1);
            })
          }, void 0, !1)
        ]
      }, void 0, !0),

      c.length === 0
        ? e.jsxDEV("div", { className: "bg-card border border-border rounded-xl p-6 text-center", children: e.jsxDEV("p", { className: "text-xs text-muted-foreground", children: "No boosts found for this filter." }, void 0, !1) }, void 0, !1)
        : e.jsxDEV("div", {
            className: "space-y-2.5",
            children: c.map((n) => {
              const h = qe[n.goal] || qe.views;
              const v = h.icon;
              const z = wr[n.status] || wr.active;
              const _ = n.budget_coins > 0 ? Math.min(100, Number(n.spent_coins) / Number(n.budget_coins) * 100) : 0;
              return e.jsxDEV("div", {
                className: "bg-card border border-border rounded-xl p-3 space-y-2.5",
                children: [
                  e.jsxDEV("div", {
                    className: "flex items-center gap-3",
                    children: [
                      e.jsxDEV("div", { className: `w-9 h-9 rounded-lg ${h.bg} flex items-center justify-center shrink-0`, children: e.jsxDEV(v, { size: 14, className: h.color }, void 0, !1) }, void 0, !1),
                      e.jsxDEV("div", {
                        className: "flex-1 min-w-0",
                        children: [
                          e.jsxDEV("p", { className: "text-xs font-medium text-foreground truncate", children: n.post?.caption || "Boosted Content" }, void 0, !1),
                          e.jsxDEV("p", { className: "text-[10px] text-muted-foreground", children: [h.label, " · ", n.niche || "General"] }, void 0, !0)
                        ]
                      }, void 0, !0),
                      e.jsxDEV("span", { className: `text-[9px] font-heading uppercase px-2 py-0.5 rounded-full ${z.cls}`, children: z.label }, void 0, !1)
                    ]
                  }, void 0, !0),
                  e.jsxDEV("div", {
                    className: "grid grid-cols-3 gap-2 text-center text-[10px] bg-muted/20 rounded-lg p-2",
                    children: [
                      e.jsxDEV("div", { children: [e.jsxDEV("span", { className: "text-muted-foreground block text-[9px] uppercase", children: "Followers" }, void 0, !1), e.jsxDEV("span", { className: "font-semibold text-foreground", children: ["+", fmtNum(n.followers_gained || 0)] }, void 0, !0)] }, void 0, !0),
                      e.jsxDEV("div", { children: [e.jsxDEV("span", { className: "text-muted-foreground block text-[9px] uppercase", children: "Views" }, void 0, !1), e.jsxDEV("span", { className: "font-semibold text-foreground", children: ["+", fmtNum(n.views_gained || 0)] }, void 0, !0)] }, void 0, !0),
                      e.jsxDEV("div", { children: [e.jsxDEV("span", { className: "text-muted-foreground block text-[9px] uppercase", children: "Engage" }, void 0, !1), e.jsxDEV("span", { className: "font-semibold text-foreground", children: ["+", fmtNum(n.engagement_gained || 0)] }, void 0, !0)] }, void 0, !0)
                    ]
                  }, void 0, !0),
                  e.jsxDEV("div", {
                    className: "flex items-center justify-between pt-1",
                    children: [
                      e.jsxDEV("span", { className: "text-[10px] text-muted-foreground", children: ["Progress: ", Math.round(_), "%"] }, void 0, !0),
                      e.jsxDEV("div", {
                        className: "flex items-center gap-1.5",
                        children: [
                          n.status === "active" && e.jsxDEV(T, { size: "sm", variant: "ghost", className: "h-7 text-[10px] px-2", onClick: () => x(n, "paused"), disabled: M, children: [e.jsxDEV(Dr, { size: 10, className: "mr-1" }, void 0, !1), " Pause"] }, void 0, !0),
                          n.status === "paused" && e.jsxDEV(T, { size: "sm", variant: "ghost", className: "h-7 text-[10px] px-2", onClick: () => x(n, "active"), disabled: M, children: [e.jsxDEV(Er, { size: 10, className: "mr-1" }, void 0, !1), " Resume"] }, void 0, !0),
                          e.jsxDEV(T, { size: "sm", variant: "outline", className: "h-7 text-[10px] px-2", onClick: () => { I(n); D("50"); }, children: [e.jsxDEV(gr, { size: 10, className: "mr-1" }, void 0, !1), " Add Funds"] }, void 0, !0)
                        ]
                      }, void 0, !0)
                    ]
                  }, void 0, !0)
                ]
              }, n.id, !0);
            })
          }, void 0, !1),

      e.jsxDEV(ur, {
        open: !!K,
        onOpenChange: (n) => !n && I(null),
        children: e.jsxDEV(dr, {
          children: [
            e.jsxDEV(mr, {
              children: [
                e.jsxDEV(hr, { children: "Add funds to boost" }, void 0, !1),
                e.jsxDEV(br, { children: ["Top up budget for this boost package. Wallet balance: ", fmtNum(U), " coins."] }, void 0, !0)
              ]
            }, void 0, !0),
            e.jsxDEV("div", {
              className: "space-y-2",
              children: [
                e.jsxDEV("label", { className: "text-[11px] text-muted-foreground uppercase tracking-wider", children: "Amount (coins)" }, void 0, !1),
                e.jsxDEV(me, { type: "number", min: 1, value: X, onChange: (n) => D(n.target.value) }, void 0, !1),
                e.jsxDEV("div", {
                  className: "flex flex-wrap gap-1.5 pt-1",
                  children: [50, 100, 250, 500].map((n) => e.jsxDEV("button", { type: "button", onClick: () => D(String(n)), className: "text-[10px] px-2.5 py-1 rounded-full bg-muted hover:bg-muted/80 text-foreground", children: ["+", n] }, n, !0))
                }, void 0, !1)
              ]
            }, void 0, !0),
            e.jsxDEV(fr, {
              children: [
                e.jsxDEV(pr, { disabled: M, children: "Cancel" }, void 0, !1),
                e.jsxDEV(Nr, { onClick: (n) => { n.preventDefault(); P(); }, disabled: M, children: [M ? e.jsxDEV(te, { size: 12, className: "mr-1 animate-spin" }, void 0, !1) : e.jsxDEV(Ve, { size: 12, className: "mr-1" }, void 0, !1), "Add Funds"] }, void 0, !0)
              ]
            }, void 0, !0)
          ]
        }, void 0, !0)
      }, void 0, !1),

      e.jsxDEV(ur, {
        open: !!Q,
        onOpenChange: (n) => !n && C(null),
        children: e.jsxDEV(dr, {
          children: [
            e.jsxDEV(mr, { children: [e.jsxDEV(hr, { children: "Cancel this boost?" }, void 0, !1), e.jsxDEV(br, { children: "The boost package will stop immediately." }, void 0, !1)] }, void 0, !0),
            e.jsxDEV(fr, {
              children: [
                e.jsxDEV(pr, { disabled: M, children: "Keep Running" }, void 0, !1),
                e.jsxDEV(Nr, { className: "bg-destructive text-destructive-foreground hover:bg-destructive/90", onClick: (n) => { n.preventDefault(); Q && x(Q, "cancelled"); }, disabled: M, children: "Cancel Boost" }, void 0, !1)
              ]
            }, void 0, !0)
          ]
        }, void 0, !0)
      }, void 0, !1)
    ]
  }, void 0, !0);
};

const Ss = { followers: 1e3, subscribers: 10, views: 5e3, watchHours: 100 };

const $s = () => {
  const { user: i } = ke();
  const p = sr();
  const [H, J] = cs();
  const { toast: w } = Me();
  const { formatLocal: re, currency: se } = Pr();

  const [r, K] = o.useState(null);
  const [liveContent, setLiveContent] = o.useState([]);
  const [allHistoricalContent, setAllHistoricalContent] = o.useState([]);
  const [eventsStore, setEventsStore] = o.useState({
    views: [],
    watch: [],
    followers: [],
    subscribers: [],
    reactions: [],
    comments: [],
    gifts: [],
    unlocks: [],
    visits: [],
    purchases: []
  });
  const [creatorIds, setCreatorIds] = o.useState([]);
  const [B, Q] = o.useState(true);
  const [C, U] = o.useState(false);

  const initialTab = (() => {
    const s = H.get("tab") || (typeof sessionStorage < "u" ? sessionStorage.getItem("banter_creator_tab") : null) || "account";
    return s === "overview" || s === "home" ? "account" : ["account", "content", "insights", "money", "boosts"].includes(s) ? s : "account";
  })();
  const [N, x] = o.useState(initialTab);
  const P = (s) => {
    x(s);
    try { sessionStorage.setItem("banter_creator_tab", s); } catch {}
    J({ tab: s }, { replace: true });
  };

  const [c, d] = o.useState(null);
  const [n, h] = o.useState("summary");
  const [v, z] = o.useState("performance");
  const [_, $] = o.useState("today");
  const [anCustomFrom, setAnCustomFrom] = o.useState(() => toDateInput(new Date(Date.now() - 29 * 86400000)));
  const [anCustomTo, setAnCustomTo] = o.useState(() => toDateInput(new Date()));

  const [metricDetail, setMetricDetail] = o.useState(null);
  const [metricRange, setMetricRange] = o.useState("1y");
  const [metricFrom, setMetricFrom] = o.useState(() => toDateInput(new Date(Date.now() - 364 * 86400000)));
  const [metricTo, setMetricTo] = o.useState(() => toDateInput(new Date()));

  const [actionItem, setActionItem] = o.useState(null);
  const [W, g] = o.useState(null);
  const [ie, b] = o.useState(false);
  const [F, q] = o.useState(false);
  const [Z, G] = o.useState("50");
  const [ue, fe] = o.useState(false);
  const [ae, Se] = o.useState(false);
  const [O, Ie] = o.useState(Ss);

  o.useEffect(() => {
    if (!metricDetail) return;
    const onPop = () => setMetricDetail(null);
    window.addEventListener("popstate", onPop);
    return () => window.removeEventListener("popstate", onPop);
  }, [metricDetail]);

  const openMetricDetail = (key) => {
    try { window.history.pushState({ metric: key }, "", window.location.href); } catch {}
    setMetricRange("1y");
    setMetricFrom(toDateInput(new Date(Date.now() - 364 * 86400000)));
    setMetricTo(toDateInput(new Date()));
    setMetricDetail(key);
  };

  const closeMetricDetail = () => {
    setMetricDetail(null);
  };

  o.useEffect(() => {
    (async () => {
      try {
        const { data: s, error: _mcErr } = await a.from("monetization_criteria").select("*").limit(1).maybeSingle();
        if (!_mcErr && s) {
          Ie({
            followers: Number(s.min_followers) || Ss.followers,
            subscribers: Number(s.min_subscribers) || Ss.subscribers,
            views: Number(s.min_views) || Ss.views,
            watchHours: Number(s.min_watch_hours) || Ss.watchHours
          });
        }
      } catch {}
    })();
  }, []);

  const De = o.useCallback(async (silent = false) => {
    if (!i) return;
    if (!silent) Q(true);
    try {
      const safe = async (prom, fallback) => {
        try {
          const res = await prom;
          if (res && res.error) return fallback;
          return res || fallback;
        } catch {
          return fallback;
        }
      };

      const ov = (typeof window < "u" && window.__banterLoreModOverrides?.get) ? window.__banterLoreModOverrides.get() : {};
      const delPosts = ov.deletedPosts || {};
      const delSongs = ov.deletedSongs || {};

      // Fetch creator profile first so we know both user_id and profile.id
      const profileRes = await (async () => {
        const _fc = "id, user_id, username, display_name, avatar_url, cover_photo_url, bio, gender, country, country_code, currency_code, is_public, is_verified, niche, primary_domain, selected_domains, specializations, subscription_price_ksh, subscribers_free_all_content, show_subscribers_list, created_at, updated_at";
        const _cc = "id, user_id, username, display_name, avatar_url, cover_photo_url, bio, gender, country, is_public, is_verified, niche, primary_domain, selected_domains, specializations, created_at";
        const _mc = "id, user_id, username, display_name, avatar_url, cover_photo_url, bio, country, is_public, niche, created_at";
        for (const cols of [_fc, _cc, _mc]) {
          const r1 = await safe(a.from("profiles").select(cols).eq("user_id", i.id).maybeSingle(), null);
          if (r1?.data) return r1;
        }
        try {
          const rr = await a.rpc("get_public_profile", { _user_id: i.id });
          const row = Array.isArray(rr?.data) ? rr.data[0] : rr?.data;
          if (row) return { data: row };
        } catch {}
        return { data: null };
      })();

      const ne = profileRes?.data || null;
      d(ne);
      if (ne) {
        G(String(ne.subscription_price_ksh ?? 50));
        fe(!!ne.subscribers_free_all_content);
      }

      const cids = getCreatorIds(i, ne);
      setCreatorIds(cids);

      const since1YrIso = new Date(Date.now() - 370 * 86400000).toISOString();

      const [
        followersListRes,
        subsListRes,
        giftsRes,
        coinTxRes,
        verifBadgeRes,
        verifReqRes,
        postsListRes,
        songsListRes,
        walletRes,
        campaignsRes,
        boostsAllRes,
        visitsRes,
        watchAllRes
      ] = await Promise.all([
        safe(a.from("follows").select("id, follower_id, created_at").in("following_id", cids).order("created_at", { ascending: false }).limit(10000), { data: [] }),
        safe(a.from("subscriptions").select("id, subscriber_id, created_at").in("subscribed_to_id", cids).order("created_at", { ascending: false }).limit(10000), { data: [] }),
        safe(a.from("gift_transactions").select("id, receiver_share, sender_id, post_id, created_at").in("receiver_id", cids).order("created_at", { ascending: false }).limit(10000), { data: [] }),
        safe(a.from("coin_transactions").select("id, amount, transaction_type, description, created_at").in("user_id", cids).order("created_at", { ascending: false }).limit(10000), { data: [] }),
        safe(a.from("verification_badges").select("id, user_id, badge_type").in("user_id", cids).limit(1).maybeSingle(), { data: null }),
        safe(a.from("verification_requests").select("id, status").in("user_id", cids).eq("status", "pending").limit(1).maybeSingle(), { data: null }),
        safe(a.from("user_posts").select("*").in("user_id", cids).order("created_at", { ascending: false }).limit(400), { data: [] }),
        safe(a.from("posted_songs").select("*").in("user_id", cids).order("created_at", { ascending: false }).limit(400), { data: [] }),
        safe(a.from("wallets").select("balance").in("user_id", cids).limit(1).maybeSingle(), { data: null }),
        safe(a.from("shop_campaigns").select("video_post_id, status").in("user_id", cids), { data: [] }),
        safe(a.from("post_boosts").select("id, post_id, created_at, completed_at, views_gained, status").in("user_id", cids), { data: [] }),
        safe(a.from("profile_views").select("id, viewer_id, created_at").in("profile_user_id", cids).gte("created_at", since1YrIso).order("created_at", { ascending: false }).limit(10000), { data: [] }),
        (async () => {
          const t1 = await safe(a.from("video_view_events").select("id, content_id, watch_seconds, is_boosted, created_at").in("owner_id", cids).gte("created_at", since1YrIso).limit(10000), null);
          if (t1) return t1;
          return await safe(a.from("video_view_events").select("id, content_id, watch_seconds, created_at").in("owner_id", cids).gte("created_at", since1YrIso).limit(10000), { data: [] });
        })()
      ]);

      const pickThumb = (u) => {
        if (u.thumbnail_url) return xr(u.thumbnail_url);
        if (u.cover_url) return xr(u.cover_url);
        if (u.image_url) return xr(u.image_url);
        const isVid = String(u.post_type || u.media_type || "").toLowerCase() === "video" || /\.(mp4|webm|mov|m3u8)(\?|$)/i.test(String(u.media_url || ""));
        if (!isVid && u.media_url) return xr(u.media_url);
        if (Array.isArray(u.media_urls) && u.media_urls.length > 0) {
          const imgUrl = u.media_urls.find((m) => typeof m === "string" && !/\.(mp4|webm|mov|m3u8)(\?|$)/i.test(m));
          if (imgUrl) return xr(imgUrl);
        }
        return null;
      };

      const activeShopIds = new Set((campaignsRes.data || []).filter((u) => ["active", "finished"].includes(String(u.status || "").toLowerCase())).map((u) => u.video_post_id).filter(Boolean));
      const rawPostsAll = (postsListRes.data || []).filter((u) => u && u.id && !activeShopIds.has(u.id));
      const rawSongsAll = (songsListRes.data || []).filter((u) => u && u.id);

      const mapPost = (u) => {
        const isDel = u.moderation_status === "deleted" || u.caption === "[deleted]" || !!delPosts[String(u.id)];
        const isPriv = !isDel && (u.moderation_status === "private" || u.is_public === false);
        const tags = Array.isArray(u.specialization_tags) ? u.specialization_tags.join(" ") : String(u.specialization_tags || "");
        const isMusicVid = tags.toLowerCase().includes("official_music_video") || String(u.media_url || "").includes("/music_videos/");
        return {
          id: u.id,
          type: isMusicVid ? "video_song" : (u.post_type || "post"),
          displayType: isMusicVid ? "Music Video" : "Post",
          title: isDel ? (u.caption && u.caption !== "[deleted]" ? u.caption : "Deleted post") : (u.caption || (u.post_type === "video" ? "Video post" : u.post_type === "photo" ? "Photo post" : "Text post")),
          created_at: u.created_at,
          media_url: pickThumb(u),
          views: Math.max(0, Number(u.views_count) || 0),
          reactions: Math.max(0, Number(u.likes_count) || 0),
          comments: Math.max(0, Number(u.comments_count) || 0),
          is_muted: !!u.is_muted,
          mute_reason: u.mute_reason ?? null,
          isDeleted: isDel,
          isPrivate: isPriv
        };
      };

      const mapSong = (u) => {
        const isDel = u.moderation_status === "deleted" || u.status === "deleted" || !!delSongs[String(u.id)];
        const isPriv = !isDel && (u.moderation_status === "private" || u.is_public === false);
        const isVid = isVideoSongRecord(u);
        return {
          id: u.id,
          type: isVid ? "video_song" : "song",
          displayType: isVid ? "Video Song" : "Song",
          title: u.title || "Untitled song",
          created_at: u.created_at,
          media_url: xr(u.image_url || u.cover_url || null),
          views: Math.max(0, Number(u.play_count) || 0),
          reactions: Math.max(0, Number(u.likes_count) || 0),
          comments: Math.max(0, Number(u.comments_count) || 0),
          unlock_count: Number(u.unlock_count) || 0,
          isVideoSong: isVid,
          isDeleted: isDel,
          isPrivate: isPriv
        };
      };

      const allMapped = [...rawPostsAll.map(mapPost), ...rawSongsAll.map(mapSong)]
        .sort((a1, b1) => new Date(b1.created_at || 0).getTime() - new Date(a1.created_at || 0).getTime());

      const allIds = allMapped.map((u) => u.id);
      const songIds = rawSongsAll.map((u) => u.id);
      const videoSongIdSet = new Set(allMapped.filter((x2) => x2.isVideoSong || x2.type === "video_song").map((x2) => x2.id));
      const boostsList = boostsAllRes.data || [];

      const matchBoost = (postId, createdAt) => {
        const ts = new Date(createdAt).getTime();
        return boostsList.some((pb) => {
          if (String(pb.post_id) !== String(postId)) return false;
          const s = new Date(pb.created_at).getTime();
          const en = pb.completed_at ? new Date(pb.completed_at).getTime() : Date.now();
          return ts >= s && ts <= en;
        });
      };

      // Fetch post_views, reactions, comments across ALL creator content IDs + owner-tagged deleted post_views
      let pvRows = [];
      let rxRows = [];
      let cmRows = [];
      let songUnlocksRows = [];

      const chunkSlice = allIds.slice(0, 200);
      const pvOwnerPromise = (async () => {
        const t1 = await safe(a.from("post_views").select("id, post_id, created_at, is_boosted, boost_id").in("owner_id", cids).gte("created_at", since1YrIso).limit(10000), null);
        return t1 ? (t1.data || []) : [];
      })();

      const pvIdPromise = chunkSlice.length
        ? (async () => {
            const t1 = await safe(a.from("post_views").select("id, post_id, created_at, is_boosted, boost_id").in("post_id", chunkSlice).limit(10000), null);
            if (t1) return t1.data || [];
            const t2 = await safe(a.from("post_views").select("id, post_id, created_at").in("post_id", chunkSlice).limit(10000), { data: [] });
            return t2.data || [];
          })()
        : Promise.resolve([]);

      const [pvByOwner, pvById, rxCRes, rxPRes, cmMRes, cmPRes, suRes] = await Promise.all([
        pvOwnerPromise,
        pvIdPromise,
        chunkSlice.length ? safe(a.from("reactions").select("id, content_id, reaction_type, created_at").in("content_id", chunkSlice).limit(10000), { data: [] }) : Promise.resolve({ data: [] }),
        chunkSlice.length ? safe(a.from("reactions").select("id, post_id, reaction_type, created_at").in("post_id", chunkSlice).limit(10000), { data: [] }) : Promise.resolve({ data: [] }),
        chunkSlice.length ? safe(a.from("comments").select("id, media_id, post_id, user_id, created_at").in("media_id", chunkSlice).limit(10000), { data: [] }) : Promise.resolve({ data: [] }),
        chunkSlice.length ? safe(a.from("comments").select("id, media_id, post_id, user_id, created_at").in("post_id", chunkSlice).limit(10000), { data: [] }) : Promise.resolve({ data: [] }),
        songIds.length ? safe(a.from("song_unlocks").select("id, song_id, coins_paid, created_at").in("song_id", songIds).limit(5000), { data: [] }) : Promise.resolve({ data: [] })
      ]);

      // Deduplicate post_views
      const seenPv = new Set();
      [...pvByOwner, ...pvById].forEach((row) => {
        if (!row) return;
        const k = row.id ? String(row.id) : `${row.post_id}-${row.created_at}-${pvRows.length}`;
        if (seenPv.has(k)) return;
        seenPv.add(k);
        pvRows.push({
          ...row,
          _boosted: typeof row.is_boosted === "boolean" ? row.is_boosted : matchBoost(row.post_id, row.created_at)
        });
      });

      // Deduplicate reactions
      const seenRx = new Set();
      [...(rxCRes.data || []), ...(rxPRes.data || [])].forEach((row) => {
        if (!row) return;
        const cid = row.content_id || row.post_id;
        const k = row.id ? String(row.id) : `${cid}-${rxRows.length}`;
        if (!cid || seenRx.has(k)) return;
        seenRx.add(k);
        rxRows.push({ ...row, _cid: cid });
      });

      // Deduplicate comments
      const seenCm = new Set();
      [...(cmMRes.data || []), ...(cmPRes.data || [])].forEach((row) => {
        if (!row) return;
        const cid = row.media_id || row.post_id;
        const k = row.id ? String(row.id) : `${cid}-${cmRows.length}`;
        if (!cid || seenCm.has(k)) return;
        seenCm.add(k);
        cmRows.push({ ...row, _cid: cid });
      });

      songUnlocksRows = suRes.data || [];

      // Update per-post lifetime counts cleanly from real tables
      const viewsPerItem = new Map();
      pvRows.forEach((pv) => {
        if (pv.post_id) viewsPerItem.set(pv.post_id, (viewsPerItem.get(pv.post_id) || 0) + 1);
      });
      const vePerItem = new Map();
      (watchAllRes.data || []).forEach((w2) => {
        if (w2 && w2.content_id) vePerItem.set(w2.content_id, (vePerItem.get(w2.content_id) || 0) + 1);
      });
      const songExactViews = new Map();
      if (songIds.length > 0) {
        await Promise.all(songIds.slice(0, 60).map(async (sid) => {
          const [pvr, vvr] = await Promise.all([
            safe(a.from("post_views").select("id", { count: "exact", head: true }).eq("post_id", sid), { count: 0 }),
            safe(a.from("video_view_events").select("id", { count: "exact", head: true }).eq("content_id", sid), { count: 0 })
          ]);
          const cnt = Math.max(Number((pvr && pvr.count) || 0), Number((vvr && vvr.count) || 0));
          if (cnt > 0) songExactViews.set(sid, cnt);
        }));
      }
      const rxPerItem = new Map();
      rxRows.forEach((rx) => {
        rxPerItem.set(rx._cid, (rxPerItem.get(rx._cid) || 0) + 1);
      });
      const cmPerItem = new Map();
      cmRows.forEach((cm) => {
        cmPerItem.set(cm._cid, (cmPerItem.get(cm._cid) || 0) + 1);
      });

      allMapped.forEach((item) => {
        item.views = Math.max(
          item.views,
          viewsPerItem.get(item.id) || 0,
          vePerItem.get(item.id) || 0,
          songExactViews.get(item.id) || 0
        );
        item.reactions = Math.max(item.reactions, rxPerItem.get(item.id) || 0);
        item.comments = Math.max(item.comments, cmPerItem.get(item.id) || 0);
      });

      // Ensure historical deleted posts referenced in post_views still appear in historical analytics if row was purged
      const knownIdSet = new Set(allMapped.map((x2) => String(x2.id)));
      const deletedViewOrphans = new Map();
      pvRows.forEach((pv) => {
        if (pv.post_id && !knownIdSet.has(String(pv.post_id))) {
          const prev = deletedViewOrphans.get(pv.post_id) || { count: 0, latest: pv.created_at };
          prev.count += 1;
          if (new Date(pv.created_at) > new Date(prev.latest)) prev.latest = pv.created_at;
          deletedViewOrphans.set(pv.post_id, prev);
        }
      });
      deletedViewOrphans.forEach((info, pid) => {
        allMapped.push({
          id: pid,
          type: "post",
          displayType: "Deleted Post",
          title: "Removed post (archived activity)",
          created_at: info.latest,
          media_url: null,
          views: info.count,
          reactions: 0,
          comments: 0,
          isDeleted: true,
          isPrivate: false
        });
      });

      const liveItems = allMapped.filter((x2) => !x2.isDeleted);
      setLiveContent(liveItems);
      setAllHistoricalContent(allMapped);

      // Process gifts filtering out burned senders
      const rawGifts = giftsRes.data || [];
      const senderIds = Array.from(new Set(rawGifts.map((u) => u.sender_id).filter(Boolean)));
      let burnedSet = new Set();
      if (senderIds.length > 0) {
        const bRes = await safe(a.from("burned_users").select("user_id").in("user_id", senderIds).eq("status", "burned"), { data: [] });
        burnedSet = new Set((bRes.data || []).map((s) => s.user_id));
      }
      const validGifts = rawGifts.filter((g2) => !burnedSet.has(g2.sender_id));

      // Coin transactions: Purchased coins ONLY vs Unlock earnings
      const coinTxs = coinTxRes.data || [];
      const purchaseTxs = coinTxs.filter(isPurchaseTx);
      const purchasedCoinsTotal = purchaseTxs.reduce((s, t2) => s + (Number(t2.amount) || 0), 0);

      // Unlock earnings (Audio songs: 1 coin => 0.7 creator; Video songs: 4 coins => 3 coins creator)
      const unlockTxs = coinTxs.filter(isUnlockEarningTx);
      let audioSongCoins = 0;
      let videoSongCoins = 0;
      let audioSongUnlocks = 0;
      let videoSongUnlocks = 0;

      if (songUnlocksRows.length > 0) {
        songUnlocksRows.forEach((su) => {
          const paid = Number(su.coins_paid) || 0;
          if (videoSongIdSet.has(su.song_id) || paid >= 4) {
            videoSongUnlocks += 1;
            videoSongCoins += 3; // Artist keeps 3 of 4 coins (1 coin KSh 0.50 fee)
          } else {
            audioSongUnlocks += 1;
            audioSongCoins += paid > 0 ? Math.round(paid * 0.7 * 100) / 100 : 0.7;
          }
        });
      }

      const txUnlockCoins = unlockTxs.reduce((s, t2) => s + (Number(t2.amount) || 0), 0);
      const totalSongCountUnlocks = rawSongsAll.reduce((s, sg) => s + (Number(sg.unlock_count) || 0), 0);
      if (songUnlocksRows.length === 0 && (txUnlockCoins > 0 || totalSongCountUnlocks > 0)) {
        rawSongsAll.forEach((sg) => {
          const uc = Number(sg.unlock_count) || 0;
          if (uc > 0) {
            if (isVideoSongRecord(sg)) {
              videoSongUnlocks += uc;
              videoSongCoins += uc * 3;
            } else {
              audioSongUnlocks += uc;
              audioSongCoins += Math.round(uc * 0.7 * 100) / 100;
            }
          }
        });
        if (audioSongCoins + videoSongCoins === 0 && txUnlockCoins > 0) {
          audioSongCoins = txUnlockCoins;
        }
      }

      const totalGiftCoins = validGifts.reduce((s, g2) => s + (Number(g2.receiver_share) || 0), 0);
      const totalUnlockCoins = Math.max(txUnlockCoins, audioSongCoins + videoSongCoins);

      // Watch hours (Organic vs Boosted)
      const watchRows = (watchAllRes.data || []).map((w2) => ({
        ...w2,
        _boosted: typeof w2.is_boosted === "boolean" ? w2.is_boosted : matchBoost(w2.content_id, w2.created_at)
      }));
      const organicWatchHours = watchRows.filter((w2) => !w2._boosted).reduce((s, w2) => s + (Number(w2.watch_seconds) || 0), 0) / 3600;
      const boostedWatchHours = watchRows.filter((w2) => w2._boosted).reduce((s, w2) => s + (Number(w2.watch_seconds) || 0), 0) / 3600;

      // Lifetime Views + Organic vs Boosted split
      const totalViewsFromPosts = allMapped.reduce((s, x2) => s + x2.views, 0);
      const totalViews = Math.max(totalViewsFromPosts, pvRows.length);
      const boostViewsRecorded = boostsList.reduce((s, pb) => s + (Number(pb.views_gained) || 0), 0);
      const pvBoostCount = pvRows.filter((pv) => pv._boosted).length;
      const lifetimeBoostedViews = Math.max(pvBoostCount, boostViewsRecorded);
      const lifetimeOrganicViews = Math.max(0, totalViews - lifetimeBoostedViews);

      const followersRows = followersListRes.data || [];
      const subsRows = subsListRes.data || [];
      const visitsRows = visitsRes.data || [];

      const unlockEventList = [
        ...unlockTxs.map((t2) => ({ created_at: t2.created_at, coins: Number(t2.amount) || 0, id: t2.id })),
        ...(unlockTxs.length === 0
          ? songUnlocksRows.map((su) => ({
              created_at: su.created_at,
              coins: (videoSongIdSet.has(su.song_id) || Number(su.coins_paid) >= 4) ? 3 : 0.7,
              id: su.id
            }))
          : [])
      ];

      setEventsStore({
        views: pvRows,
        watch: watchRows,
        followers: followersRows,
        subscribers: subsRows,
        reactions: rxRows,
        comments: cmRows,
        gifts: validGifts,
        unlocks: unlockEventList,
        visits: visitsRows,
        purchases: purchaseTxs
      });

      const livePostsCount = liveItems.filter((x2) => x2.type !== "song" && !x2.isVideoSong).length;
      const liveSongsCount = liveItems.filter((x2) => x2.type === "song" || x2.isVideoSong).length;
      const isVer = Boolean(verifBadgeRes.data || ne?.is_verified);

      K({
        totalPosts: livePostsCount,
        totalSongs: liveSongsCount,
        totalViews,
        organicViews: lifetimeOrganicViews,
        boostedViews: lifetimeBoostedViews,
        purchasedCoins: purchasedCoinsTotal,
        followers: followersRows.length,
        subscribers: subsRows.length,
        totalGiftEarnings: totalGiftCoins,
        totalComicEarnings: 0,
        totalSongEarnings: audioSongCoins,
        totalVideoSongEarnings: videoSongCoins,
        totalUnlockEarnings: totalUnlockCoins,
        totalMovieShareEarnings: 0,
        totalWatchHours: organicWatchHours + boostedWatchHours,
        organicWatchHours,
        boostedWatchHours,
        isVerified: isVer,
        hasPendingRequest: !!verifReqRes.data,
        totalReactions: allMapped.reduce((s, x2) => s + x2.reactions, 0),
        totalComments: allMapped.reduce((s, x2) => s + x2.comments, 0),
        walletBalance: Number(walletRes.data?.balance || 0),
        totalGiftsReceived: validGifts.length,
        joinDate: ne?.created_at || i.created_at || "",
        totalSongUnlocks: audioSongUnlocks,
        totalVideoSongUnlocks: videoSongUnlocks,
        totalAccountVisits: visitsRows.length
      });
    } catch (s) {
      if (!silent) {
        console.error("Dashboard fetch error:", s);
        w({ title: "Could not refresh some dashboard metrics", description: s?.message || "Please tap refresh to try again.", variant: "destructive" });
      }
    } finally {
      if (!silent) Q(false);
    }
  }, [i, w]);

  o.useEffect(() => { De(false); }, [De]);

  o.useEffect(() => {
    if (!i) return;
    let timer = null;
    const kick = () => {
      clearTimeout(timer);
      timer = setTimeout(() => De(true), 800);
    };
    const ch = a.channel(`dashboard-live-${i.id}`)
      .on("postgres_changes", { event: "INSERT", schema: "public", table: "user_notifications", filter: `user_id=eq.${i.id}` }, kick)
      .on("postgres_changes", { event: "*", schema: "public", table: "post_boosts", filter: `user_id=eq.${i.id}` }, kick)
      .on("postgres_changes", { event: "INSERT", schema: "public", table: "profile_views", filter: `profile_user_id=eq.${i.id}` }, kick)
      .on("postgres_changes", { event: "*", schema: "public", table: "follows", filter: `following_id=eq.${i.id}` }, kick)
      .on("postgres_changes", { event: "INSERT", schema: "public", table: "gift_transactions", filter: `receiver_id=eq.${i.id}` }, kick)
      .subscribe();
    const onWallet = () => kick();
    window.addEventListener("wallet-updated", onWallet);
    return () => {
      clearTimeout(timer);
      a.removeChannel(ch);
      window.removeEventListener("wallet-updated", onWallet);
    };
  }, [i, De]);

  // Content Monetization Gate: Followers, Subscribers, Organic Watch Hours, Organic Views (boosted excluded!)
  const t = r
    ? r.followers >= O.followers &&
      r.subscribers >= O.subscribers &&
      r.organicWatchHours >= O.watchHours &&
      r.organicViews >= O.views
    : false;

  const Ue = r
    ? Math.round(
        (
          Math.min(r.followers, O.followers) / Math.max(1, O.followers) +
          Math.min(r.subscribers, O.subscribers) / Math.max(1, O.subscribers) +
          Math.min(r.organicWatchHours, O.watchHours) / Math.max(1, O.watchHours) +
          Math.min(r.organicViews, O.views) / Math.max(1, O.views)
        ) / 4 * 100
      )
    : 0;

  const V = async () => {
    if (!i || !r) return;
    U(true);
    try {
      const { error: s } = await a.from("verification_requests").insert({
        user_id: i.id,
        follower_count: r.followers,
        subscriber_count: r.subscribers,
        view_count: r.organicViews
      });
      if (s) throw s;
      w({ title: "Verification requested!", description: "Your account will be reviewed." });
      De(true);
    } catch (s) {
      w({ title: "Error", description: s.message, variant: "destructive" });
    } finally {
      U(false);
    }
  };

  // Current Calendar Month stats for the 6 square cards on Account tab
  const monthlyAccountMetrics = o.useMemo(() => {
    const now = new Date();
    const mStartMs = new Date(now.getFullYear(), now.getMonth(), 1, 0, 0, 0, 0).getTime();
    const inMonth = (iso) => iso && new Date(iso).getTime() >= mStartMs;

    const viewsCount = eventsStore.views.filter((v2) => inMonth(v2.created_at)).length;
    const followersCount = eventsStore.followers.filter((f2) => inMonth(f2.created_at)).length;
    const reactionsCount = eventsStore.reactions.filter((r2) => inMonth(r2.created_at)).length;
    const commentsCount = eventsStore.comments.filter((c2) => inMonth(c2.created_at)).length;
    const monthGifts = eventsStore.gifts.filter((g2) => inMonth(g2.created_at));
    const monthUnlocks = eventsStore.unlocks.filter((u2) => inMonth(u2.created_at));

    const giftCoins = monthGifts.reduce((s, g2) => s + (Number(g2.receiver_share) || 0), 0);
    const unlockCoins = monthUnlocks.reduce((s, u2) => s + (Number(u2.coins) || 0), 0);

    return {
      views: viewsCount,
      followers: followersCount,
      reactions: reactionsCount,
      comments: commentsCount,
      gifts: monthGifts.length,
      earnings: Math.round((giftCoins + unlockCoins) * 100) / 100
    };
  }, [eventsStore]);

  // 1-Year Metric Detail View State & Chart Data
  const metricConfigMap = {
    views: { label: "Views", color: "#38bdf8", subtitle: "Monthly & 1-year account post views (Organic vs Boosted)" },
    followers: { label: "Followers", color: "#10b981", subtitle: "New followers gained over time (up to 1 year)" },
    reactions: { label: "Reactions", color: "#f43f5e", subtitle: "Likes & reactions received across your content" },
    comments: { label: "Comments", color: "#a855f7", subtitle: "Comments received across your content" },
    gifts: { label: "Gifts Received", color: "#ec4899", subtitle: "Virtual gifts sent to you by supporters" },
    earnings: { label: "Earnings (Coins)", color: "#f59e0b", subtitle: "Coins earned from gifts & song/video unlocks" }
  };

  const metricChartData = o.useMemo(() => {
    if (!metricDetail) return null;
    const { start, end, granularity } = getWindowBounds(metricRange, metricFrom, metricTo);
    const inWin = (iso) => {
      if (!iso) return false;
      const ms = new Date(iso).getTime();
      return ms >= start.getTime() && ms <= end.getTime();
    };

    let sourceEvents = [];
    if (metricDetail === "views") {
      sourceEvents = eventsStore.views.map((x2) => ({ ...x2, _val: 1 }));
    } else if (metricDetail === "followers") {
      sourceEvents = eventsStore.followers.map((x2) => ({ ...x2, _val: 1 }));
    } else if (metricDetail === "reactions") {
      sourceEvents = eventsStore.reactions.map((x2) => ({ ...x2, _val: 1 }));
    } else if (metricDetail === "comments") {
      sourceEvents = eventsStore.comments.map((x2) => ({ ...x2, _val: 1 }));
    } else if (metricDetail === "gifts") {
      sourceEvents = eventsStore.gifts.map((x2) => ({ ...x2, _val: 1 }));
    } else if (metricDetail === "earnings") {
      sourceEvents = [
        ...eventsStore.gifts.map((g2) => ({ created_at: g2.created_at, _val: Number(g2.receiver_share) || 0, _kind: "gifts" })),
        ...eventsStore.unlocks.map((u2) => ({ created_at: u2.created_at, _val: Number(u2.coins) || 0, _kind: "unlocks" }))
      ];
    }

    const filtered = sourceEvents.filter((ev) => inWin(ev.created_at));
    const series = buildTimeSeries(start, end, granularity, filtered, (b, ev) => {
      b.value += ev._val;
      if (metricDetail === "views") {
        if (ev._boosted) b.boosted += 1;
        else b.organic += 1;
      }
      if (metricDetail === "earnings") {
        if (ev._kind === "gifts") b.gifts += ev._val;
        else b.unlocks += ev._val;
      }
    });

    const total = Math.round(filtered.reduce((s, x2) => s + x2._val, 0) * 100) / 100;
    const peak = series.reduce((mx, pt) => Math.max(mx, pt.value), 0);
    const avg = series.length > 0 ? Math.round((total / series.length) * 10) / 10 : 0;
    const orgTotal = filtered.filter((x2) => !x2._boosted).length;
    const boostTotal = filtered.filter((x2) => x2._boosted).length;
    const giftCoins = filtered.filter((x2) => x2._kind === "gifts").reduce((s, x2) => s + x2._val, 0);
    const unlockCoins = filtered.filter((x2) => x2._kind === "unlocks").reduce((s, x2) => s + x2._val, 0);

    return { series, total, peak, avg, orgTotal, boostTotal, giftCoins, unlockCoins, start, end };
  }, [metricDetail, metricRange, metricFrom, metricTo, eventsStore]);

  // Analytics Tab Data (Default Today, Real Visits, Organic vs Boosted, Deleted posts retained in monthly/period)
  const analyticsData = o.useMemo(() => {
    const { start, end, granularity } = getWindowBounds(_, anCustomFrom, anCustomTo);
    const inWin = (iso) => {
      if (!iso) return false;
      const ms = new Date(iso).getTime();
      return ms >= start.getTime() && ms <= end.getTime();
    };

    const pViews = eventsStore.views.filter((x2) => inWin(x2.created_at));
    const pWatch = eventsStore.watch.filter((x2) => inWin(x2.created_at));
    const pReacts = eventsStore.reactions.filter((x2) => inWin(x2.created_at));
    const pComms = eventsStore.comments.filter((x2) => inWin(x2.created_at));
    const pGifts = eventsStore.gifts.filter((x2) => inWin(x2.created_at));
    const pUnlocks = eventsStore.unlocks.filter((x2) => inWin(x2.created_at));
    const pFollowers = eventsStore.followers.filter((x2) => inWin(x2.created_at));
    const pSubs = eventsStore.subscribers.filter((x2) => inWin(x2.created_at));
    const pVisits = eventsStore.visits.filter((x2) => inWin(x2.created_at));

    const organicViews = pViews.filter((x2) => !x2._boosted).length;
    const boostedViews = pViews.filter((x2) => x2._boosted).length;
    const totalViews = pViews.length;

    const organicWatchHrs = pWatch.filter((x2) => !x2._boosted).reduce((s, x2) => s + (Number(x2.watch_seconds) || 0), 0) / 3600;
    const boostedWatchHrs = pWatch.filter((x2) => x2._boosted).reduce((s, x2) => s + (Number(x2.watch_seconds) || 0), 0) / 3600;

    const totalInteractions = pReacts.length + pComms.length + pGifts.length;
    const engRate = totalViews > 0 ? ((totalInteractions / totalViews) * 100).toFixed(1) : "0.0";

    const periodCoins = Math.round(
      (pGifts.reduce((s, g2) => s + (Number(g2.receiver_share) || 0), 0) +
       pUnlocks.reduce((s, u2) => s + (Number(u2.coins) || 0), 0)) * 100
    ) / 100;

    const growthSeries = buildTimeSeries(start, end, granularity, pViews, (b, ev) => {
      b.value += 1;
      if (ev._boosted) b.boosted += 1;
      else b.organic += 1;
    });

    const visitsSeries = buildTimeSeries(start, end, granularity, pVisits, (b) => {
      b.visits += 1;
    });

    const engagementChartData = [
      { name: "Reactions", count: pReacts.length },
      { name: "Comments", count: pComms.length },
      { name: "Gifts", count: pGifts.length },
      { name: "Unlocks", count: pUnlocks.length },
      { name: "Followers", count: pFollowers.length },
      { name: "Subs", count: pSubs.length }
    ];

    // Posts active in period (created in period OR received views/reactions/comments in period) — INCLUDES deleted posts!
    const viewsByPid = new Map();
    const orgViewsByPid = new Map();
    const boostViewsByPid = new Map();
    pViews.forEach((pv) => {
      if (!pv.post_id) return;
      viewsByPid.set(pv.post_id, (viewsByPid.get(pv.post_id) || 0) + 1);
      if (pv._boosted) boostViewsByPid.set(pv.post_id, (boostViewsByPid.get(pv.post_id) || 0) + 1);
      else orgViewsByPid.set(pv.post_id, (orgViewsByPid.get(pv.post_id) || 0) + 1);
    });
    const rxByPid = new Map();
    pReacts.forEach((rx) => rxByPid.set(rx._cid, (rxByPid.get(rx._cid) || 0) + 1));
    const cmByPid = new Map();
    pComms.forEach((cm) => cmByPid.set(cm._cid, (cmByPid.get(cm._cid) || 0) + 1));

    const periodItems = allHistoricalContent
      .map((item) => {
        const pvCount = viewsByPid.get(item.id) || 0;
        const rCount = rxByPid.get(item.id) || 0;
        const cCount = cmByPid.get(item.id) || 0;
        const createdInWin = inWin(item.created_at);
        return {
          ...item,
          periodViews: pvCount > 0 ? pvCount : (createdInWin ? item.views : 0),
          periodOrganic: orgViewsByPid.get(item.id) || (createdInWin ? item.views : 0),
          periodBoosted: boostViewsByPid.get(item.id) || 0,
          periodReactions: rCount > 0 ? rCount : (createdInWin ? item.reactions : 0),
          periodComments: cCount > 0 ? cCount : (createdInWin ? item.comments : 0),
          activeInWin: createdInWin || pvCount > 0 || rCount > 0 || cCount > 0
        };
      })
      .filter((x2) => x2.activeInWin)
      .sort((a1, b1) => (b1.periodViews + b1.periodReactions) - (a1.periodViews + a1.periodReactions));

    return {
      totalViews,
      organicViews,
      boostedViews,
      organicWatchHrs,
      boostedWatchHrs,
      reactions: pReacts.length,
      comments: pComms.length,
      gifts: pGifts.length,
      unlocks: pUnlocks.length,
      followers: pFollowers.length,
      subscribers: pSubs.length,
      visits: pVisits.length,
      engRate,
      periodCoins,
      growthSeries,
      visitsSeries,
      engagementChartData,
      periodItems
    };
  }, [_, anCustomFrom, anCustomTo, eventsStore, allHistoricalContent]);

  if (B) {
    return e.jsxDEV("div", {
      className: "h-screen flex flex-col bg-background",
      children: e.jsxDEV("div", {
        className: "flex-1 flex items-center justify-center",
        children: e.jsxDEV("div", {
          className: "text-center space-y-3",
          children: [
            e.jsxDEV(te, { size: 28, className: "animate-spin text-primary mx-auto" }, void 0, !1),
            e.jsxDEV("p", { className: "text-xs text-muted-foreground", children: "Loading your studio..." }, void 0, !1)
          ]
        }, void 0, !0)
      }, void 0, !1)
    }, void 0, !1);
  }

  const totalLifetimeEarnings = Math.round(
    (((r?.totalGiftEarnings) || 0) +
     ((r?.totalComicEarnings) || 0) +
     ((r?.totalUnlockEarnings) || 0) +
     ((r?.totalMovieShareEarnings) || 0)) * 100
  ) / 100;

  const Tr = [
    { key: "account", label: "Account", icon: fs },
    { key: "content", label: "Content", icon: Be },
    { key: "insights", label: "Analytics", icon: ps },
    { key: "money", label: "Monetization", icon: Ve },
    { key: "boosts", label: "Boosts", icon: Re }
  ];

  // Metric 1-Year Detail Screen
  const renderMetricDetailPage = () => {
    const cfg = metricConfigMap[metricDetail] || metricConfigMap.views;
    const dData = metricChartData || { series: [], total: 0, peak: 0, avg: 0, orgTotal: 0, boostTotal: 0, giftCoins: 0, unlockCoins: 0 };
    const monthNowName = new Date().toLocaleDateString("en-US", { month: "long", year: "numeric" });

    return e.jsxDEV("div", {
      className: "space-y-4",
      children: [
        e.jsxDEV("div", {
          className: "flex items-center justify-between gap-2",
          children: [
            e.jsxDEV("button", {
              type: "button",
              onClick: closeMetricDetail,
              className: "flex items-center gap-1.5 min-h-[40px] px-3 py-1.5 rounded-xl bg-muted/50 hover:bg-muted text-xs font-heading uppercase tracking-wider text-foreground",
              children: [e.jsxDEV(BL_ArrowLeft, { size: 15 }, void 0, !1), "Back"]
            }, void 0, !0),
            e.jsxDEV("span", {
              className: "text-[10px] font-heading uppercase tracking-wider text-muted-foreground",
              children: ["Current Month (", monthNowName, "): ", fmtNum(monthlyAccountMetrics[metricDetail] || 0)]
            }, void 0, !0)
          ]
        }, void 0, !0),

        e.jsxDEV("div", {
          className: "bg-card border border-border rounded-2xl p-4 space-y-2",
          children: [
            e.jsxDEV("div", {
              className: "flex items-center justify-between",
              children: [
                e.jsxDEV("div", {
                  children: [
                    e.jsxDEV("h2", { className: "font-heading text-base text-foreground", children: [cfg.label, " History"] }, void 0, !0),
                    e.jsxDEV("p", { className: "text-[11px] text-muted-foreground", children: cfg.subtitle }, void 0, !1)
                  ]
                }, void 0, !0),
                e.jsxDEV(oe, { variant: "secondary", className: "text-[10px]", children: "Up to 1 Year" }, void 0, !1)
              ]
            }, void 0, !0),

            e.jsxDEV("div", {
              className: "flex items-center gap-1 overflow-x-auto scrollbar-hide pt-2",
              children: [
                ["today", "Today"],
                ["1w", "1W"],
                ["1m", "1M"],
                ["2m", "2M"],
                ["6m", "6M"],
                ["1y", "1Y"],
                ["custom", "Custom"]
              ].map(([k, lbl]) => e.jsxDEV("button", {
                onClick: () => setMetricRange(k),
                className: `px-2.5 py-1.5 rounded-lg text-[10px] font-heading uppercase tracking-wider whitespace-nowrap transition-colors ${metricRange === k ? "bg-primary text-primary-foreground font-bold" : "bg-muted/40 text-muted-foreground hover:text-foreground"}`,
                children: lbl
              }, k, !1))
            }, void 0, !1),

            metricRange === "custom" && e.jsxDEV("div", {
              className: "grid grid-cols-2 gap-2 pt-2",
              children: [
                e.jsxDEV("div", {
                  children: [
                    e.jsxDEV("label", { className: "text-[10px] uppercase text-muted-foreground block mb-1", children: "Start Date" }, void 0, !1),
                    e.jsxDEV("input", {
                      type: "date",
                      value: metricFrom,
                      min: toDateInput(new Date(Date.now() - 365 * 86400000)),
                      max: metricTo,
                      onChange: (ev) => setMetricFrom(ev.target.value),
                      className: "w-full bg-muted border border-border rounded-lg px-2.5 py-1.5 text-xs text-foreground"
                    }, void 0, !1)
                  ]
                }, void 0, !0),
                e.jsxDEV("div", {
                  children: [
                    e.jsxDEV("label", { className: "text-[10px] uppercase text-muted-foreground block mb-1", children: "End Date" }, void 0, !1),
                    e.jsxDEV("input", {
                      type: "date",
                      value: metricTo,
                      min: metricFrom,
                      max: toDateInput(new Date()),
                      onChange: (ev) => setMetricTo(ev.target.value),
                      className: "w-full bg-muted border border-border rounded-lg px-2.5 py-1.5 text-xs text-foreground"
                    }, void 0, !1)
                  ]
                }, void 0, !0)
              ]
            }, void 0, !0)
          ]
        }, void 0, !0),

        e.jsxDEV("div", {
          className: "grid grid-cols-3 gap-2",
          children: [
            e.jsxDEV("div", {
              className: "bg-card border border-border rounded-xl p-3 text-center",
              children: [
                e.jsxDEV("p", { className: "text-[9px] uppercase text-muted-foreground tracking-wider", children: "Range Total" }, void 0, !1),
                e.jsxDEV("p", { className: "font-heading text-lg text-foreground mt-0.5", children: fmtNum(dData.total) }, void 0, !1)
              ]
            }, void 0, !0),
            e.jsxDEV("div", {
              className: "bg-card border border-border rounded-xl p-3 text-center",
              children: [
                e.jsxDEV("p", { className: "text-[9px] uppercase text-muted-foreground tracking-wider", children: metricRange === "today" ? "Peak Hour" : "Peak Bucket" }, void 0, !1),
                e.jsxDEV("p", { className: "font-heading text-lg text-primary mt-0.5", children: fmtNum(dData.peak) }, void 0, !1)
              ]
            }, void 0, !0),
            e.jsxDEV("div", {
              className: "bg-card border border-border rounded-xl p-3 text-center",
              children: [
                e.jsxDEV("p", { className: "text-[9px] uppercase text-muted-foreground tracking-wider", children: "Average" }, void 0, !1),
                e.jsxDEV("p", { className: "font-heading text-lg text-emerald-400 mt-0.5", children: dData.avg }, void 0, !1)
              ]
            }, void 0, !0)
          ]
        }, void 0, !0),

        e.jsxDEV("div", {
          className: "bg-card border border-border rounded-2xl p-4 space-y-3",
          children: [
            e.jsxDEV("div", {
              className: "flex items-center justify-between",
              children: [
                e.jsxDEV("span", { className: "text-xs font-semibold text-foreground", children: "Progression Chart" }, void 0, !1),
                e.jsxDEV("span", { className: "text-[10px] text-muted-foreground", children: [toDateInput(dData.start), " → ", toDateInput(dData.end)] }, void 0, !0)
              ]
            }, void 0, !0),
            e.jsxDEV("div", {
              className: "h-56 w-full",
              children: e.jsxDEV(RC, {
                width: "100%",
                height: "100%",
                children: e.jsxDEV(AC, {
                  data: dData.series,
                  children: [
                    e.jsxDEV("defs", {
                      children: e.jsxDEV("linearGradient", {
                        id: "metricGrad",
                        x1: "0", y1: "0", x2: "0", y2: "1",
                        children: [
                          e.jsxDEV("stop", { offset: "5%", stopColor: cfg.color, stopOpacity: 0.35 }, void 0, !1),
                          e.jsxDEV("stop", { offset: "95%", stopColor: cfg.color, stopOpacity: 0 }, void 0, !1)
                        ]
                      }, void 0, !0)
                    }, void 0, !1),
                    e.jsxDEV(CG, { strokeDasharray: "3 3", stroke: "hsl(25,10%,20%)" }, void 0, !1),
                    e.jsxDEV(XA, { dataKey: "label", tick: { fontSize: 10, fill: "hsl(25,10%,55%)" }, minTickGap: 18 }, void 0, !1),
                    e.jsxDEV(YA, { tick: { fontSize: 10, fill: "hsl(25,10%,55%)" }, width: 34, allowDecimals: metricDetail === "earnings" }, void 0, !1),
                    e.jsxDEV(TT, { contentStyle: { background: "hsl(20,10%,12%)", border: "1px solid hsl(25,10%,22%)", borderRadius: 10, fontSize: 11 } }, void 0, !1),
                    metricDetail === "views" && e.jsxDEV(Ar, { type: "monotone", dataKey: "organic", name: "Organic", stroke: "#10b981", fill: "url(#metricGrad)", strokeWidth: 2 }, "org", !1),
                    metricDetail === "views" && e.jsxDEV(Ar, { type: "monotone", dataKey: "boosted", name: "Boosted", stroke: "#f97316", fill: "transparent", strokeWidth: 2 }, "bst", !1),
                    metricDetail !== "views" && e.jsxDEV(Ar, { type: "monotone", dataKey: "value", name: cfg.label, stroke: cfg.color, fill: "url(#metricGrad)", strokeWidth: 2 }, "val", !1)
                  ]
                }, void 0, !0)
              }, void 0, !1)
            }, void 0, !1),

            metricDetail === "views" && e.jsxDEV("div", {
              className: "grid grid-cols-2 gap-2 pt-1",
              children: [
                e.jsxDEV("div", { className: "bg-muted/30 rounded-xl p-2.5 text-center", children: [e.jsxDEV("p", { className: "text-[10px] text-muted-foreground", children: "Organic in range" }, void 0, !1), e.jsxDEV("p", { className: "font-heading text-sm text-emerald-400", children: fmtNum(dData.orgTotal) }, void 0, !1)] }, void 0, !0),
                e.jsxDEV("div", { className: "bg-muted/30 rounded-xl p-2.5 text-center", children: [e.jsxDEV("p", { className: "text-[10px] text-muted-foreground", children: "Boosted in range" }, void 0, !1), e.jsxDEV("p", { className: "font-heading text-sm text-primary", children: fmtNum(dData.boostTotal) }, void 0, !1)] }, void 0, !0)
              ]
            }, void 0, !0),

            metricDetail === "earnings" && e.jsxDEV("div", {
              className: "grid grid-cols-2 gap-2 pt-1",
              children: [
                e.jsxDEV("div", { className: "bg-muted/30 rounded-xl p-2.5 text-center", children: [e.jsxDEV("p", { className: "text-[10px] text-muted-foreground", children: "From Gifts" }, void 0, !1), e.jsxDEV("p", { className: "font-heading text-sm text-pink-400", children: [dData.giftCoins.toFixed(1), " coins"] }, void 0, !0)] }, void 0, !0),
                e.jsxDEV("div", { className: "bg-muted/30 rounded-xl p-2.5 text-center", children: [e.jsxDEV("p", { className: "text-[10px] text-muted-foreground", children: "From Unlocks" }, void 0, !1), e.jsxDEV("p", { className: "font-heading text-sm text-amber-400", children: [dData.unlockCoins.toFixed(1), " coins"] }, void 0, !0)] }, void 0, !0)
              ]
            }, void 0, !0)
          ]
        }, void 0, !0)
      ]
    }, void 0, !0);
  };

  // 1. ACCOUNT TAB
  const Br = () => {
    if (metricDetail) return renderMetricDetailPage();
    const curMonthLabel = new Date().toLocaleDateString("en-US", { month: "short" });

    return e.jsxDEV("div", {
      className: "space-y-5",
      children: [
        e.jsxDEV("div", {
          className: "relative overflow-hidden rounded-2xl bg-gradient-to-br from-primary/15 via-accent/10 to-secondary/10 border border-border p-5",
          children: [
            e.jsxDEV("div", { className: "absolute top-0 right-0 w-32 h-32 bg-primary/5 rounded-full -translate-y-1/2 translate-x-1/2" }, void 0, !1),
            e.jsxDEV("div", {
              className: "flex items-center gap-4",
              children: [
                c?.avatar_url
                  ? e.jsxDEV("img", { src: xr(c.avatar_url), alt: "", className: "w-16 h-16 rounded-2xl object-cover border-2 border-primary/30" }, void 0, !1)
                  : e.jsxDEV("div", { className: "w-16 h-16 rounded-2xl bg-primary/20 flex items-center justify-center", children: e.jsxDEV(_e, { size: 24, className: "text-primary" }, void 0, !1) }, void 0, !1),
                e.jsxDEV("div", {
                  className: "flex-1 min-w-0",
                  children: [
                    e.jsxDEV("div", {
                      className: "flex items-center gap-1.5",
                      children: [
                        e.jsxDEV("h2", { className: "font-heading text-lg text-foreground truncate", children: c?.display_name || "BanterLore Member" }, void 0, !1),
                        r?.isVerified && e.jsxDEV(vr, { size: 16 }, void 0, !1)
                      ]
                    }, void 0, !0),
                    c?.username && e.jsxDEV("p", { className: "text-xs text-primary", children: ["@", c.username] }, void 0, !0),
                    e.jsxDEV("p", {
                      className: "text-[10px] text-muted-foreground mt-0.5",
                      children: [
                        c?.niche && e.jsxDEV("span", { className: "text-primary/70", children: [c.niche, " · "] }, void 0, !0),
                        fmtNum(r?.followers || 0), " followers · ", fmtNum(r?.subscribers || 0), " subs"
                      ]
                    }, void 0, !0)
                  ]
                }, void 0, !0)
              ]
            }, void 0, !0),

            e.jsxDEV("div", {
              className: "grid grid-cols-4 gap-2 mt-4",
              children: [
                { label: "Posts", value: r?.totalPosts || 0 },
                { label: "Songs", value: r?.totalSongs || 0 },
                { label: "Views", value: r?.totalViews || 0 },
                { label: "Coins", value: r?.purchasedCoins || 0, sub: "Purchased" }
              ].map((s) => e.jsxDEV("div", {
                className: "text-center",
                children: [
                  e.jsxDEV("p", { className: "font-heading text-base text-foreground", children: fmtNum(s.value) }, void 0, !1),
                  e.jsxDEV("p", { className: "text-[9px] text-muted-foreground uppercase tracking-wider", children: s.label }, void 0, !1)
                ]
              }, s.label, !0))
            }, void 0, !0),

            !t && e.jsxDEV("div", {
              className: "mt-4 space-y-1.5",
              children: [
                e.jsxDEV("div", {
                  className: "flex items-center justify-between",
                  children: [
                    e.jsxDEV("span", { className: "text-[10px] text-muted-foreground uppercase tracking-wider font-medium", children: "Organic Monetization progress" }, void 0, !1),
                    e.jsxDEV("span", { className: "text-xs font-semibold text-primary", children: [Ue, "%"] }, void 0, !0)
                  ]
                }, void 0, !0),
                e.jsxDEV(nr, { value: Ue, className: "h-1.5" }, void 0, !1)
              ]
            }, void 0, !0),

            t && e.jsxDEV("div", {
              className: "mt-3 flex items-center gap-2",
              children: [
                e.jsxDEV(Ds, { size: 14, className: "text-emerald-400" }, void 0, !1),
                e.jsxDEV("span", { className: "text-xs text-emerald-400 font-medium", children: r?.isVerified ? "Content Monetization active · Verified creator" : "Content Monetization unlocked" }, void 0, !1)
              ]
            }, void 0, !0)
          ]
        }, void 0, !0),

        e.jsxDEV("div", {
          className: "space-y-2",
          children: [
            e.jsxDEV("div", {
              className: "flex items-center justify-between",
              children: [
                e.jsxDEV("span", { className: "text-[10px] uppercase tracking-wider text-muted-foreground font-semibold", children: ["This Month (", curMonthLabel, ")"] }, void 0, !0),
                e.jsxDEV("span", { className: "text-[10px] text-primary", children: "Tap any card for 1-year chart" }, void 0, !1)
              ]
            }, void 0, !0),
            e.jsxDEV("div", {
              className: "grid grid-cols-3 gap-2",
              children: [
                { key: "views", label: "Views", value: monthlyAccountMetrics.views, icon: Fe, accent: "text-sky-400", bg: "bg-sky-500/10" },
                { key: "followers", label: "Followers", value: monthlyAccountMetrics.followers, icon: _e, accent: "text-emerald-400", bg: "bg-emerald-500/10" },
                { key: "reactions", label: "Reactions", value: monthlyAccountMetrics.reactions, icon: ye, accent: "text-rose-400", bg: "bg-rose-500/10" },
                { key: "comments", label: "Comments", value: monthlyAccountMetrics.comments, icon: je, accent: "text-violet-400", bg: "bg-violet-500/10" },
                { key: "gifts", label: "Gifts", value: monthlyAccountMetrics.gifts, icon: ze, accent: "text-pink-400", bg: "bg-pink-500/10" },
                { key: "earnings", label: "Earnings", value: monthlyAccountMetrics.earnings, icon: Ve, accent: "text-primary", bg: "bg-primary/10" }
              ].map((s) => e.jsxDEV("button", {
                type: "button",
                onClick: () => openMetricDetail(s.key),
                className: "bg-card border border-border hover:border-primary/50 rounded-xl p-3 text-left transition-colors relative group",
                children: [
                  e.jsxDEV("div", {
                    className: "flex items-center justify-between mb-1.5",
                    children: [
                      e.jsxDEV("div", { className: `w-7 h-7 rounded-lg ${s.bg} flex items-center justify-center`, children: e.jsxDEV(s.icon, { size: 14, className: s.accent }, void 0, !1) }, void 0, !1),
                      e.jsxDEV(BL_ArrowUpRight, { size: 13, className: "text-muted-foreground group-hover:text-primary transition-colors" }, void 0, !1)
                    ]
                  }, void 0, !0),
                  e.jsxDEV("p", { className: "font-heading text-lg text-foreground", children: fmtNum(s.value) }, void 0, !1),
                  e.jsxDEV("p", { className: "text-[9px] text-muted-foreground uppercase tracking-wider", children: s.label }, void 0, !1)
                ]
              }, s.key, !0))
            }, void 0, !1)
          ]
        }, void 0, !0),

        e.jsxDEV("div", {
          className: "space-y-2",
          children: [
            e.jsxDEV("h3", { className: "text-xs font-semibold uppercase tracking-wider text-muted-foreground flex items-center gap-2", children: [e.jsxDEV(Es, { size: 13, className: "text-primary" }, void 0, !1), " Account Details"] }, void 0, !0),
            e.jsxDEV("div", {
              className: "bg-card border border-border rounded-xl divide-y divide-border overflow-hidden",
              children: [
                { label: "Display Name", value: c?.display_name || "Not set", icon: js },
                { label: "Handle", value: c?.username ? `@${c.username}` : "Not set", icon: Vr },
                { label: "Niche", value: c?.niche || (Array.isArray(c?.specializations) && c.specializations[0]) || "Not set", icon: Ye },
                { label: "Country", value: c?.country || "Not set", icon: Vr },
                { label: "Gender", value: (() => {
                  const g2 = c?.gender ? String(c.gender).trim().toLowerCase() : "";
                  return g2 === "male" ? "Male" : g2 === "female" ? "Female" : g2 === "other" ? "Other" : g2 === "prefer_not_to_say" ? "Prefer not to say" : (c?.gender || "Not set");
                })(), icon: _e },
                { label: "Member Since", value: r?.joinDate ? new Date(r.joinDate).toLocaleDateString("en-US", { year: "numeric", month: "long" }) : "Unknown", icon: Vs },
                { label: "Account Status", value: r?.isVerified ? "Verified Creator" : "Standard Creator", icon: jr }
              ].map((s) => e.jsxDEV("div", {
                className: "flex items-center justify-between px-4 py-3",
                children: [
                  e.jsxDEV("span", { className: "flex items-center gap-2.5 text-xs text-muted-foreground", children: [e.jsxDEV(s.icon, { size: 14 }, void 0, !1), " ", s.label] }, void 0, !0),
                  e.jsxDEV("span", { className: "text-xs font-medium text-foreground", children: s.value }, void 0, !1)
                ]
              }, s.label, !0))
            }, void 0, !1)
          ]
        }, void 0, !0)
      ]
    }, void 0, !0);
  };

  // 2. CONTENT TAB (All live posts & songs including Private; tapping opens action sheet with See Matrix & Boost)
  const Cr = () => e.jsxDEV("div", {
    className: "space-y-4",
    children: [
      e.jsxDEV("div", {
        className: "flex items-center justify-between",
        children: [
          e.jsxDEV("div", {
            children: [
              e.jsxDEV("h2", { className: "text-sm font-semibold text-foreground", children: "Your Content" }, void 0, !1),
              e.jsxDEV("p", { className: "text-[10px] text-muted-foreground", children: "Tap any post or song to See Matrix or Boost" }, void 0, !1)
            ]
          }, void 0, !0),
          e.jsxDEV(oe, { variant: "secondary", className: "text-[10px]", children: [liveContent.length, " total"] }, void 0, !0)
        ]
      }, void 0, !0),

      liveContent.length === 0
        ? e.jsxDEV("div", {
            className: "bg-card border border-border rounded-2xl p-8 text-center",
            children: [
              e.jsxDEV(Be, { size: 32, className: "mx-auto text-muted-foreground mb-3" }, void 0, !1),
              e.jsxDEV("p", { className: "text-sm text-muted-foreground mb-3", children: "No posts or songs published yet" }, void 0, !1),
              e.jsxDEV(T, { size: "sm", onClick: () => p("/upload"), children: "Create your first post" }, void 0, !1)
            ]
          }, void 0, !0)
        : e.jsxDEV("div", {
            className: "space-y-2",
            children: liveContent.map((s) => e.jsxDEV("div", {
              onClick: () => setActionItem(s),
              className: "flex items-center gap-3 bg-card border border-border rounded-xl p-3 hover:bg-muted/20 hover:border-primary/40 transition-all cursor-pointer group",
              children: [
                e.jsxDEV("div", {
                  className: "relative w-16 h-16 rounded-lg bg-muted overflow-hidden flex-shrink-0",
                  children: [
                    s.media_url
                      ? e.jsxDEV("img", { src: s.media_url, alt: "", className: "w-full h-full object-cover" }, void 0, !1)
                      : e.jsxDEV("div", {
                          className: "w-full h-full flex items-center justify-center",
                          children: (s.type === "song" || s.type === "video_song") ? e.jsxDEV(be, { size: 16, className: "text-muted-foreground" }, void 0, !1) : e.jsxDEV(Ae, { size: 16, className: "text-muted-foreground" }, void 0, !1)
                        }, void 0, !1),
                    e.jsxDEV("div", {
                      className: "absolute top-1 left-1",
                      children: e.jsxDEV(oe, { variant: "secondary", className: "text-[8px] px-1 py-0 uppercase", children: s.displayType || (s.type === "song" ? "Song" : "Post") }, void 0, !1)
                    }, void 0, !1)
                  ]
                }, void 0, !0),
                e.jsxDEV("div", {
                  className: "flex-1 min-w-0",
                  children: [
                    e.jsxDEV("div", {
                      className: "flex items-center gap-1.5",
                      children: [
                        e.jsxDEV("p", { className: "text-xs font-medium text-foreground truncate group-hover:text-primary transition-colors", children: s.title }, void 0, !1),
                        s.isPrivate && e.jsxDEV("span", {
                          className: "inline-flex items-center gap-0.5 text-[9px] px-1.5 py-0.5 rounded bg-amber-500/15 text-amber-400 border border-amber-500/30 shrink-0",
                          children: [e.jsxDEV(BL_EyeOff, { size: 9 }, void 0, !1), " Private"]
                        }, void 0, !0)
                      ]
                    }, void 0, !0),
                    e.jsxDEV("p", { className: "text-[10px] text-muted-foreground mt-0.5", children: relTime(s.created_at) }, void 0, !1),
                    s.is_muted && s.mute_reason === "copyright" && e.jsxDEV("p", { className: "text-[10px] text-amber-400 mt-1 leading-tight", children: "Audio muted: song unlicensed." }, void 0, !1),
                    e.jsxDEV("div", {
                      className: "flex items-center gap-3 mt-1.5",
                      children: [
                        e.jsxDEV("span", { className: "flex items-center gap-1 text-[10px] text-muted-foreground", children: [e.jsxDEV(Fe, { size: 10, className: "text-sky-400" }, void 0, !1), " ", fmtNum(s.views)] }, void 0, !0),
                        e.jsxDEV("span", { className: "flex items-center gap-1 text-[10px] text-muted-foreground", children: [e.jsxDEV(ye, { size: 10, className: "text-rose-400" }, void 0, !1), " ", fmtNum(s.reactions)] }, void 0, !0),
                        e.jsxDEV("span", { className: "flex items-center gap-1 text-[10px] text-muted-foreground", children: [e.jsxDEV(je, { size: 10, className: "text-violet-400" }, void 0, !1), " ", fmtNum(s.comments)] }, void 0, !0)
                      ]
                    }, void 0, !0)
                  ]
                }, void 0, !0),
                e.jsxDEV("div", {
                  className: "flex items-center gap-1 shrink-0 text-muted-foreground",
                  children: e.jsxDEV(xs, { size: 16 }, void 0, !1)
                }, void 0, !1)
              ]
            }, s.id, !0))
          }, void 0, !1)
    ]
  }, void 0, !0);

  // 3. ANALYTICS TAB (Default Today, No Comments sub-tab, Growth Charts + Engagement + Account Visits + Organic vs Boosted + All monthly posts incl. deleted)
  const zr = [
    { key: "performance", label: "Growth", icon: Oe },
    { key: "engagement", label: "Engagement", icon: ye },
    { key: "visits", label: "Visits & Posts", icon: _e }
  ];

  const Wr = () => e.jsxDEV("div", {
    className: "space-y-4",
    children: [
      e.jsxDEV("div", {
        className: "space-y-2",
        children: [
          e.jsxDEV("div", {
            className: "flex items-center justify-between gap-2",
            children: [
              e.jsxDEV("h2", { className: "text-sm font-semibold text-foreground flex items-center gap-2", children: [e.jsxDEV(Oe, { size: 15, className: "text-primary" }, void 0, !1), " Studio Analytics"] }, void 0, !0),
              e.jsxDEV("div", {
                className: "flex items-center gap-1 bg-muted/40 p-1 rounded-xl border border-border overflow-x-auto",
                children: [
                  ["today", "Today"],
                  ["7d", "7D"],
                  ["28d", "28D"],
                  ["90d", "90D"],
                  ["1y", "1Y"],
                  ["custom", "Custom"]
                ].map(([l, lbl]) => e.jsxDEV("button", {
                  onClick: () => $(l),
                  className: `px-2 py-1 text-[10px] font-heading uppercase rounded-lg whitespace-nowrap transition-colors ${_ === l ? "bg-primary text-primary-foreground font-bold shadow-xs" : "text-muted-foreground hover:text-foreground"}`,
                  children: lbl
                }, l, !1))
              }, void 0, !1)
            ]
          }, void 0, !0),

          _ === "custom" && e.jsxDEV("div", {
            className: "grid grid-cols-2 gap-2 bg-card border border-border rounded-xl p-3",
            children: [
              e.jsxDEV("div", {
                children: [
                  e.jsxDEV("label", { className: "text-[10px] uppercase text-muted-foreground block mb-1", children: "From" }, void 0, !1),
                  e.jsxDEV("input", { type: "date", value: anCustomFrom, max: anCustomTo, onChange: (ev) => setAnCustomFrom(ev.target.value), className: "w-full bg-muted border border-border rounded-lg px-2.5 py-1.5 text-xs text-foreground" }, void 0, !1)
                ]
              }, void 0, !0),
              e.jsxDEV("div", {
                children: [
                  e.jsxDEV("label", { className: "text-[10px] uppercase text-muted-foreground block mb-1", children: "To" }, void 0, !1),
                  e.jsxDEV("input", { type: "date", value: anCustomTo, min: anCustomFrom, max: toDateInput(new Date()), onChange: (ev) => setAnCustomTo(ev.target.value), className: "w-full bg-muted border border-border rounded-lg px-2.5 py-1.5 text-xs text-foreground" }, void 0, !1)
                ]
              }, void 0, !0)
            ]
          }, void 0, !0)
        ]
      }, void 0, !0),

      e.jsxDEV("div", {
        className: "flex items-center gap-1.5 overflow-x-auto scrollbar-hide -mx-4 px-4 pb-1",
        style: { scrollbarWidth: "none" },
        children: zr.map((l) => {
          const A = v === l.key;
          const IconComp = l.icon;
          return e.jsxDEV("button", {
            onClick: () => z(l.key),
            className: `flex items-center gap-1.5 px-3 py-1.5 rounded-full text-[11px] font-heading tracking-wider uppercase whitespace-nowrap shrink-0 transition-colors ${A ? "bg-primary text-primary-foreground font-semibold" : "bg-muted/40 text-muted-foreground hover:text-foreground"}`,
            children: [e.jsxDEV(IconComp, { size: 12 }, void 0, !1), " ", l.label]
          }, l.key, !0);
        })
      }, void 0, !1),

      v === "performance" && e.jsxDEV("div", {
        className: "space-y-3",
        children: [
          e.jsxDEV("div", {
            className: "grid grid-cols-3 gap-2",
            children: [
              e.jsxDEV("div", {
                className: "bg-card border border-border rounded-xl p-3 space-y-1",
                children: [
                  e.jsxDEV("span", { className: "text-[9px] text-muted-foreground uppercase tracking-wider block", children: "Period Views" }, void 0, !1),
                  e.jsxDEV("p", { className: "font-heading text-xl text-foreground", children: fmtNum(analyticsData.totalViews) }, void 0, !1),
                  e.jsxDEV("p", { className: "text-[9px] text-emerald-400", children: [fmtNum(analyticsData.organicViews), " organic"] }, void 0, !0)
                ]
              }, void 0, !0),
              e.jsxDEV("div", {
                className: "bg-card border border-border rounded-xl p-3 space-y-1",
                children: [
                  e.jsxDEV("span", { className: "text-[9px] text-muted-foreground uppercase tracking-wider block", children: "Account Visits" }, void 0, !1),
                  e.jsxDEV("p", { className: "font-heading text-xl text-sky-400", children: fmtNum(analyticsData.visits) }, void 0, !1),
                  e.jsxDEV("p", { className: "text-[9px] text-muted-foreground", children: "Profile visits" }, void 0, !1)
                ]
              }, void 0, !0),
              e.jsxDEV("div", {
                className: "bg-card border border-border rounded-xl p-3 space-y-1",
                children: [
                  e.jsxDEV("span", { className: "text-[9px] text-muted-foreground uppercase tracking-wider block", children: "Engage Rate" }, void 0, !1),
                  e.jsxDEV("p", { className: "font-heading text-xl text-rose-400", children: [analyticsData.engRate, "%"] }, void 0, !0),
                  e.jsxDEV("p", { className: "text-[9px] text-muted-foreground", children: [fmtNum(analyticsData.periodCoins), " coins"] }, void 0, !0)
                ]
              }, void 0, !0)
            ]
          }, void 0, !0),

          e.jsxDEV("div", {
            className: "bg-card border border-border rounded-2xl p-4 space-y-3",
            children: [
              e.jsxDEV("div", {
                className: "flex items-center justify-between",
                children: [
                  e.jsxDEV("span", { className: "text-xs font-semibold text-foreground", children: "Views Growth (Organic vs Boosted)" }, void 0, !1),
                  e.jsxDEV("div", {
                    className: "flex items-center gap-3 text-[10px]",
                    children: [
                      e.jsxDEV("span", { className: "flex items-center gap-1 text-emerald-400", children: [e.jsxDEV("span", { className: "w-2 h-2 rounded-full bg-emerald-400" }, void 0, !1), "Organic"] }, void 0, !0),
                      e.jsxDEV("span", { className: "flex items-center gap-1 text-primary", children: [e.jsxDEV("span", { className: "w-2 h-2 rounded-full bg-primary" }, void 0, !1), "Boosted"] }, void 0, !0)
                    ]
                  }, void 0, !0)
                ]
              }, void 0, !0),
              e.jsxDEV("div", {
                className: "h-48 w-full",
                children: e.jsxDEV(RC, {
                  width: "100%",
                  height: "100%",
                  children: e.jsxDEV(AC, {
                    data: analyticsData.growthSeries,
                    children: [
                      e.jsxDEV("defs", {
                        children: [
                          e.jsxDEV("linearGradient", {
                            id: "anOrgGrad",
                            x1: "0", y1: "0", x2: "0", y2: "1",
                            children: [
                              e.jsxDEV("stop", { offset: "5%", stopColor: "#10b981", stopOpacity: 0.35 }, void 0, !1),
                              e.jsxDEV("stop", { offset: "95%", stopColor: "#10b981", stopOpacity: 0 }, void 0, !1)
                            ]
                          }, void 0, !0),
                          e.jsxDEV("linearGradient", {
                            id: "anBstGrad",
                            x1: "0", y1: "0", x2: "0", y2: "1",
                            children: [
                              e.jsxDEV("stop", { offset: "5%", stopColor: "#f97316", stopOpacity: 0.35 }, void 0, !1),
                              e.jsxDEV("stop", { offset: "95%", stopColor: "#f97316", stopOpacity: 0 }, void 0, !1)
                            ]
                          }, void 0, !0)
                        ]
                      }, void 0, !0),
                      e.jsxDEV(CG, { strokeDasharray: "3 3", stroke: "hsl(25,10%,20%)" }, void 0, !1),
                      e.jsxDEV(XA, { dataKey: "label", tick: { fontSize: 10, fill: "hsl(25,10%,55%)" }, minTickGap: 16 }, void 0, !1),
                      e.jsxDEV(YA, { tick: { fontSize: 10, fill: "hsl(25,10%,55%)" }, width: 30, allowDecimals: false }, void 0, !1),
                      e.jsxDEV(TT, { contentStyle: { background: "hsl(20,10%,12%)", border: "1px solid hsl(25,10%,22%)", borderRadius: 10, fontSize: 11 } }, void 0, !1),
                      e.jsxDEV(Ar, { type: "monotone", dataKey: "organic", name: "Organic", stroke: "#10b981", fill: "url(#anOrgGrad)", strokeWidth: 2 }, void 0, !1),
                      e.jsxDEV(Ar, { type: "monotone", dataKey: "boosted", name: "Boosted", stroke: "#f97316", fill: "url(#anBstGrad)", strokeWidth: 2 }, void 0, !1)
                    ]
                  }, void 0, !0)
                }, void 0, !1)
              }, void 0, !1)
            ]
          }, void 0, !0),

          e.jsxDEV("div", {
            className: "bg-card border border-border rounded-2xl p-4 space-y-3",
            children: [
              e.jsxDEV("div", {
                className: "flex items-center justify-between",
                children: [
                  e.jsxDEV("h3", { className: "text-xs font-semibold text-foreground uppercase tracking-wider", children: "Organic vs Boosted Work" }, void 0, !1),
                  e.jsxDEV(oe, { variant: "outline", className: "text-[9px] text-emerald-400 border-emerald-500/30", children: "Only organic qualifies" }, void 0, !1)
                ]
              }, void 0, !0),
              e.jsxDEV("div", {
                className: "grid grid-cols-2 gap-2",
                children: [
                  e.jsxDEV("div", {
                    className: "bg-emerald-500/10 border border-emerald-500/25 rounded-xl p-3 space-y-1",
                    children: [
                      e.jsxDEV("p", { className: "text-[10px] uppercase text-emerald-400 font-semibold", children: "Organic Work" }, void 0, !1),
                      e.jsxDEV("p", { className: "font-heading text-base text-foreground", children: [fmtNum(analyticsData.organicViews), " views"] }, void 0, !0),
                      e.jsxDEV("p", { className: "text-[10px] text-muted-foreground", children: [analyticsData.organicWatchHrs.toFixed(1), "h watch time"] }, void 0, !0)
                    ]
                  }, void 0, !0),
                  e.jsxDEV("div", {
                    className: "bg-primary/10 border border-primary/25 rounded-xl p-3 space-y-1",
                    children: [
                      e.jsxDEV("p", { className: "text-[10px] uppercase text-primary font-semibold", children: "Boosted Work" }, void 0, !1),
                      e.jsxDEV("p", { className: "font-heading text-base text-foreground", children: [fmtNum(analyticsData.boostedViews), " views"] }, void 0, !0),
                      e.jsxDEV("p", { className: "text-[10px] text-muted-foreground", children: [analyticsData.boostedWatchHrs.toFixed(1), "h watch time"] }, void 0, !0)
                    ]
                  }, void 0, !0)
                ]
              }, void 0, !0)
            ]
          }, void 0, !0)
        ]
      }, void 0, !0),

      v === "engagement" && e.jsxDEV("div", {
        className: "space-y-3",
        children: [
          e.jsxDEV("div", {
            className: "bg-card border border-border rounded-2xl p-4 space-y-3",
            children: [
              e.jsxDEV("div", {
                className: "flex items-center justify-between",
                children: [
                  e.jsxDEV("h3", { className: "text-xs font-semibold text-foreground uppercase tracking-wider", children: "Engagement Breakdown" }, void 0, !1),
                  e.jsxDEV(oe, { variant: "outline", className: "text-[10px] font-mono", children: [analyticsData.engRate, "% Rate"] }, void 0, !0)
                ]
              }, void 0, !0),
              e.jsxDEV("div", {
                className: "h-44 w-full",
                children: e.jsxDEV(RC, {
                  width: "100%",
                  height: "100%",
                  children: e.jsxDEV(BC, {
                    data: analyticsData.engagementChartData,
                    children: [
                      e.jsxDEV(CG, { strokeDasharray: "3 3", stroke: "hsl(25,10%,20%)" }, void 0, !1),
                      e.jsxDEV(XA, { dataKey: "name", tick: { fontSize: 10, fill: "hsl(25,10%,55%)" } }, void 0, !1),
                      e.jsxDEV(YA, { tick: { fontSize: 10, fill: "hsl(25,10%,55%)" }, width: 30, allowDecimals: false }, void 0, !1),
                      e.jsxDEV(TT, { contentStyle: { background: "hsl(20,10%,12%)", border: "1px solid hsl(25,10%,22%)", borderRadius: 10, fontSize: 11 } }, void 0, !1),
                      e.jsxDEV(Br, { dataKey: "count", name: "Count", fill: "#f97316", radius: [6, 6, 0, 0] }, void 0, !1)
                    ]
                  }, void 0, !0)
                }, void 0, !1)
              }, void 0, !1)
            ]
          }, void 0, !0),

          e.jsxDEV("div", {
            className: "bg-card border border-border rounded-xl p-4 space-y-2",
            children: [
              { label: "Reactions", value: analyticsData.reactions, color: "bg-rose-500" },
              { label: "Comments", value: analyticsData.comments, color: "bg-violet-500" },
              { label: "Gifts Received", value: analyticsData.gifts, color: "bg-pink-500" },
              { label: "Song & Video Unlocks", value: analyticsData.unlocks, color: "bg-amber-500" },
              { label: "New Followers", value: analyticsData.followers, color: "bg-emerald-500" },
              { label: "New Subscribers", value: analyticsData.subscribers, color: "bg-purple-500" },
              { label: "Account Visits", value: analyticsData.visits, color: "bg-sky-500" }
            ].map((l) => e.jsxDEV("div", {
              className: "flex items-center justify-between py-2 border-b border-border/50 last:border-0",
              children: [
                e.jsxDEV("span", { className: "flex items-center gap-2.5 text-xs text-muted-foreground", children: [e.jsxDEV("div", { className: `w-2 h-2 rounded-full ${l.color}` }, void 0, !1), l.label] }, void 0, !0),
                e.jsxDEV("span", { className: "text-xs font-semibold text-foreground", children: fmtNum(l.value) }, void 0, !1)
              ]
            }, l.label, !0))
          }, void 0, !1)
        ]
      }, void 0, !0),

      v === "visits" && e.jsxDEV("div", {
        className: "space-y-3",
        children: [
          e.jsxDEV("div", {
            className: "bg-card border border-border rounded-2xl p-4 space-y-3",
            children: [
              e.jsxDEV("div", {
                className: "flex items-center justify-between",
                children: [
                  e.jsxDEV("div", {
                    children: [
                      e.jsxDEV("h3", { className: "text-xs font-semibold text-foreground uppercase tracking-wider flex items-center gap-2", children: [e.jsxDEV(_e, { size: 13, className: "text-sky-400" }, void 0, !1), " Account Visits"] }, void 0, !0),
                      e.jsxDEV("p", { className: "text-[10px] text-muted-foreground", children: "Real profile visits recorded across BanterLore" }, void 0, !1)
                    ]
                  }, void 0, !0),
                  e.jsxDEV("span", { className: "font-heading text-lg text-sky-400", children: fmtNum(analyticsData.visits) }, void 0, !1)
                ]
              }, void 0, !0),
              e.jsxDEV("div", {
                className: "h-40 w-full",
                children: e.jsxDEV(RC, {
                  width: "100%",
                  height: "100%",
                  children: e.jsxDEV(AC, {
                    data: analyticsData.visitsSeries,
                    children: [
                      e.jsxDEV("defs", {
                        children: e.jsxDEV("linearGradient", {
                          id: "visitsGrad",
                          x1: "0", y1: "0", x2: "0", y2: "1",
                          children: [
                            e.jsxDEV("stop", { offset: "5%", stopColor: "#38bdf8", stopOpacity: 0.35 }, void 0, !1),
                            e.jsxDEV("stop", { offset: "95%", stopColor: "#38bdf8", stopOpacity: 0 }, void 0, !1)
                          ]
                        }, void 0, !0)
                      }, void 0, !1),
                      e.jsxDEV(CG, { strokeDasharray: "3 3", stroke: "hsl(25,10%,20%)" }, void 0, !1),
                      e.jsxDEV(XA, { dataKey: "label", tick: { fontSize: 10, fill: "hsl(25,10%,55%)" }, minTickGap: 16 }, void 0, !1),
                      e.jsxDEV(YA, { tick: { fontSize: 10, fill: "hsl(25,10%,55%)" }, width: 30, allowDecimals: false }, void 0, !1),
                      e.jsxDEV(TT, { contentStyle: { background: "hsl(20,10%,12%)", border: "1px solid hsl(25,10%,22%)", borderRadius: 10, fontSize: 11 } }, void 0, !1),
                      e.jsxDEV(Ar, { type: "monotone", dataKey: "visits", name: "Account Visits", stroke: "#38bdf8", fill: "url(#visitsGrad)", strokeWidth: 2 }, void 0, !1)
                    ]
                  }, void 0, !0)
                }, void 0, !1)
              }, void 0, !1)
            ]
          }, void 0, !0),

          e.jsxDEV("div", {
            className: "bg-card border border-border rounded-xl overflow-hidden",
            children: [
              e.jsxDEV("div", {
                className: "px-4 py-3 border-b border-border flex items-center justify-between",
                children: [
                  e.jsxDEV("h3", { className: "text-xs font-semibold text-foreground uppercase tracking-wider flex items-center gap-2", children: [e.jsxDEV(Ye, { size: 12, className: "text-primary" }, void 0, !1), " Period Activity (Incl. Deleted)"] }, void 0, !0),
                  e.jsxDEV("span", { className: "text-[10px] text-muted-foreground", children: [analyticsData.periodItems.length, " items"] }, void 0, !0)
                ]
              }, void 0, !0),
              analyticsData.periodItems.length === 0
                ? e.jsxDEV("p", { className: "p-4 text-xs text-muted-foreground text-center", children: "No activity recorded in this timeframe" }, void 0, !1)
                : e.jsxDEV("div", {
                    className: "divide-y divide-border",
                    children: analyticsData.periodItems.slice(0, 15).map((l, idx) => e.jsxDEV("div", {
                      onClick: () => !l.isDeleted && p(`/dashboard/post/${l.id}`),
                      className: `flex items-center gap-3 px-4 py-3 ${l.isDeleted ? "opacity-75" : "hover:bg-muted/30 cursor-pointer"} transition-colors`,
                      children: [
                        e.jsxDEV("span", { className: "text-xs font-bold text-muted-foreground w-4", children: idx + 1 }, void 0, !1),
                        e.jsxDEV("div", {
                          className: "w-10 h-10 rounded-lg bg-muted overflow-hidden flex-shrink-0 flex items-center justify-center",
                          children: l.media_url
                            ? e.jsxDEV("img", { src: l.media_url, alt: "", className: "w-full h-full object-cover" }, void 0, !1)
                            : (l.type === "song" || l.type === "video_song")
                              ? e.jsxDEV(be, { size: 14, className: "text-muted-foreground" }, void 0, !1)
                              : e.jsxDEV(Ae, { size: 14, className: "text-muted-foreground" }, void 0, !1)
                        }, void 0, !1),
                        e.jsxDEV("div", {
                          className: "flex-1 min-w-0",
                          children: [
                            e.jsxDEV("div", {
                              className: "flex items-center gap-1.5",
                              children: [
                                e.jsxDEV("p", { className: "text-xs text-foreground truncate", children: l.title }, void 0, !1),
                                l.isDeleted && e.jsxDEV(oe, { variant: "outline", className: "text-[8px] px-1 py-0 text-destructive border-destructive/40 shrink-0", children: "Deleted" }, void 0, !1)
                              ]
                            }, void 0, !0),
                            e.jsxDEV("p", { className: "text-[10px] text-muted-foreground", children: relTime(l.created_at) }, void 0, !1)
                          ]
                        }, void 0, !0),
                        e.jsxDEV("div", {
                          className: "text-right",
                          children: [
                            e.jsxDEV("span", { className: "text-xs font-semibold text-foreground block", children: [fmtNum(l.periodViews), " views"] }, void 0, !0),
                            e.jsxDEV("span", { className: "text-[10px] text-muted-foreground", children: [fmtNum(l.periodReactions), " rx · ", fmtNum(l.periodComments), " cm"] }, void 0, !0)
                          ]
                        }, void 0, !0)
                      ]
                    }, `${l.id}-${idx}`, !0))
                  }, void 0, !1)
            ]
          }, void 0, !0)
        ]
      }, void 0, !0)
    ]
  }, void 0, !0);

  // 4. MONETIZATION TAB (Renamed from Earn; Production & Movies Locked; 4 organic criteria auto-unlock; Video Songs Unlock added; Comics & Movie Share Locked)
  const qr = [
    { key: "summary", label: "Summary", icon: Ve, locked: false },
    { key: "pricing", label: "Pricing", icon: Ce, locked: false },
    { key: "production", label: "Production", icon: Mr, locked: true },
    { key: "movies", label: "Movies", icon: Mr, locked: true }
  ];

  const renderLockedPanel = (title, desc) => e.jsxDEV("div", {
    className: "bg-card border border-border rounded-2xl p-6 text-center space-y-3",
    children: [
      e.jsxDEV("div", { className: "w-12 h-12 rounded-full bg-amber-500/10 text-amber-400 flex items-center justify-center mx-auto", children: e.jsxDEV(Mr, { size: 22 }, void 0, !1) }, void 0, !1),
      e.jsxDEV("h3", { className: "font-heading text-sm text-foreground", children: [title, " is Locked"] }, void 0, !0),
      e.jsxDEV("p", { className: "text-xs text-muted-foreground max-w-sm mx-auto leading-relaxed", children: desc }, void 0, !1)
    ]
  }, void 0, !0);

  const ArMap = {
    account: Br,
    content: Cr,
    insights: Wr,
    money: () => e.jsxDEV("div", {
      className: "space-y-4",
      children: [
        e.jsxDEV("div", {
          className: "flex items-center gap-1.5 overflow-x-auto scrollbar-hide -mx-4 px-4 pb-1",
          style: { scrollbarWidth: "none" },
          children: qr.map((s) => {
            const E = n === s.key;
            const IconComp = s.icon;
            return e.jsxDEV("button", {
              onClick: () => h(s.key),
              className: `flex items-center gap-1.5 px-3 py-1.5 rounded-full text-[11px] font-heading tracking-wider uppercase whitespace-nowrap shrink-0 transition-colors ${E ? "bg-primary text-primary-foreground" : "bg-muted/40 text-muted-foreground hover:text-foreground"}`,
              children: [e.jsxDEV(IconComp, { size: 12 }, void 0, !1), " ", s.label]
            }, s.key, !0);
          })
        }, void 0, !1),

        n === "summary" && e.jsxDEV("div", {
          className: "space-y-5",
          children: [
            e.jsxDEV("div", {
              className: "bg-card border border-border rounded-2xl p-5 shadow-sm",
              children: [
                e.jsxDEV("div", {
                  className: "flex items-center justify-between mb-1",
                  children: [
                    e.jsxDEV("div", { className: "flex items-center gap-2", children: [e.jsxDEV(Ve, { size: 16, className: "text-primary" }, void 0, !1), e.jsxDEV("span", { className: "text-[10px] text-muted-foreground uppercase tracking-widest font-semibold", children: "Total Earnings" }, void 0, !1)] }, void 0, !0),
                    t
                      ? e.jsxDEV(oe, { className: "bg-emerald-500/15 text-emerald-400 text-[10px]", children: "Monetization Unlocked" }, void 0, !1)
                      : e.jsxDEV(oe, { variant: "secondary", className: "text-[10px] gap-1", children: [e.jsxDEV(Mr, { size: 10 }, void 0, !1), " Locked"] }, void 0, !0)
                  ]
                }, void 0, !0),
                e.jsxDEV("p", { className: "font-heading text-4xl text-foreground", children: fmtNum(totalLifetimeEarnings) }, void 0, !1),
                e.jsxDEV("p", {
                  className: "text-xs text-muted-foreground mt-1",
                  children: ["BanterLore Coins · KSh ", (totalLifetimeEarnings * 0.5).toFixed(2), se !== "KES" && e.jsxDEV(e.Fragment, { children: [" · ", re(totalLifetimeEarnings * 0.5)] }, void 0, !0)]
                }, void 0, !0),
                (() => {
                  const raw = typeof localStorage < "u" ? localStorage.getItem("banterlore_withdrawal_control") : null;
                  let ok = false;
                  try {
                    if (raw) {
                      const ctrl = JSON.parse(raw);
                      if (ctrl && ctrl.enabled) {
                        if (!ctrl.countries || ctrl.countries.includes("ALL")) ok = true;
                        else {
                          const uC = (c?.country_code || c?.country || "").toUpperCase();
                          ok = ctrl.countries.some((k) => k.toUpperCase() === uC || (c?.country && c.country.toLowerCase().includes(k.toLowerCase())));
                        }
                      }
                    }
                  } catch {}
                  return ok
                    ? e.jsxDEV(T, {
                        size: "sm",
                        onClick: () => b(true),
                        className: "mt-3 w-full font-heading text-xs tracking-wider uppercase bg-primary hover:bg-primary/90 text-primary-foreground font-semibold",
                        children: [e.jsxDEV(rr, { size: 12, className: "mr-1.5" }, void 0, !1), " Withdraw Earnings"]
                      }, void 0, !0)
                    : e.jsxDEV("div", {
                        className: "mt-3 space-y-2",
                        children: [
                          e.jsxDEV(T, {
                            size: "sm",
                            disabled: true,
                            className: "w-full font-heading text-xs tracking-wider uppercase bg-muted/80 text-muted-foreground border border-border cursor-not-allowed opacity-90 font-semibold flex items-center justify-center gap-1.5",
                            children: [e.jsxDEV(Mr, { size: 14, className: "text-[#EF3154]" }, void 0, !1), "Withdrawal Locked"]
                          }, void 0, !0),
                          e.jsxDEV("p", { className: "text-[11px] text-muted-foreground leading-relaxed", children: "Continue earning on BanterLore! Withdrawals unlock automatically once enabled for your region and organic milestones are met." }, void 0, !1)
                        ]
                      }, void 0, !0);
                })()
              ]
            }, void 0, !0),

            e.jsxDEV("div", {
              className: "bg-card border border-border rounded-xl p-4 flex items-center justify-between",
              children: [
                e.jsxDEV("div", {
                  className: "flex items-center gap-3",
                  children: [
                    e.jsxDEV("div", { className: "w-10 h-10 rounded-lg bg-primary/10 flex items-center justify-center", children: e.jsxDEV(rr, { size: 18, className: "text-primary" }, void 0, !1) }, void 0, !1),
                    e.jsxDEV("div", {
                      children: [
                        e.jsxDEV("p", { className: "text-xs text-muted-foreground", children: "Wallet Balance" }, void 0, !1),
                        e.jsxDEV("p", { className: "font-heading text-lg text-foreground", children: [fmtNum(r?.walletBalance || 0), " coins"] }, void 0, !0)
                      ]
                    }, void 0, !0)
                  ]
                }, void 0, !0),
                e.jsxDEV(T, { size: "sm", variant: "outline", onClick: () => q(true), className: "text-[10px]", children: "Buy Coins" }, void 0, !1)
              ]
            }, void 0, !0),

            e.jsxDEV("div", {
              className: "space-y-2",
              children: [
                e.jsxDEV("div", {
                  className: "flex items-center justify-between",
                  children: [
                    e.jsxDEV("h3", { className: "text-xs font-semibold text-foreground uppercase tracking-wider", children: "Revenue Streams" }, void 0, !1),
                    e.jsxDEV(T, { size: "sm", variant: "ghost", onClick: () => p("/dashboard/revenue"), className: "h-7 px-2 text-[10px] font-heading tracking-wider uppercase text-primary hover:text-primary", children: ["More ", e.jsxDEV(xs, { size: 12, className: "ml-0.5" }, void 0, !1)] }, void 0, !0)
                  ]
                }, void 0, !0),
                [
                  { label: "Virtual Gifts", value: r?.totalGiftEarnings || 0, icon: ze, desc: `${r?.totalGiftsReceived || 0} fan gifts`, rate: "90% creator split", locked: false },
                  { label: "Audio Song Unlocks", value: r?.totalSongEarnings || 0, icon: be, desc: `${r?.totalSongUnlocks || 0} unlocks · 1 coin (KSh 0.50)`, rate: "70% creator split", locked: false },
                  { label: "Video Songs Unlock", value: r?.totalVideoSongEarnings || 0, icon: Ns, desc: `${r?.totalVideoSongUnlocks || 0} unlocks · 4 coins (3 creator / 1 fee)`, rate: "75% (3 coins) split", locked: false },
                  { label: "Comics Earnings", value: r?.totalComicEarnings || 0, icon: er, desc: "Chapter unlocks by readers", rate: "Locked", locked: true },
                  { label: "Movie Share Earnings", value: r?.totalMovieShareEarnings || 0, icon: BL_Film, desc: "Character & movie share pool", rate: "Locked", locked: true }
                ].map((s) => e.jsxDEV("div", {
                  className: `flex items-center gap-3 bg-card border border-border rounded-xl p-3.5 ${s.locked ? "opacity-75" : ""}`,
                  children: [
                    e.jsxDEV("div", { className: "w-10 h-10 rounded-lg bg-muted flex items-center justify-center shrink-0", children: e.jsxDEV(s.icon, { size: 16, className: s.locked ? "text-muted-foreground" : "text-primary" }, void 0, !1) }, void 0, !1),
                    e.jsxDEV("div", {
                      className: "flex-1 min-w-0",
                      children: [
                        e.jsxDEV("div", {
                          className: "flex items-center gap-1.5",
                          children: [
                            e.jsxDEV("p", { className: "text-xs font-medium text-foreground", children: s.label }, void 0, !1),
                            s.locked && e.jsxDEV(oe, { variant: "secondary", className: "text-[9px] px-1.5 py-0 gap-0.5", children: [e.jsxDEV(Mr, { size: 9 }, void 0, !1), " Locked"] }, void 0, !0)
                          ]
                        }, void 0, !0),
                        e.jsxDEV("p", { className: "text-[10px] text-muted-foreground", children: s.desc }, void 0, !1)
                      ]
                    }, void 0, !0),
                    e.jsxDEV("div", {
                      className: "text-right",
                      children: [
                        e.jsxDEV("p", { className: "text-sm font-semibold text-foreground", children: s.locked ? "—" : fmtNum(s.value) }, void 0, !1),
                        e.jsxDEV("p", { className: "text-[9px] text-muted-foreground", children: s.rate }, void 0, !1)
                      ]
                    }, void 0, !0)
                  ]
                }, s.label, !0)),
                e.jsxDEV("div", {
                  className: "bg-muted/30 border border-border rounded-xl p-3.5 flex items-center justify-between mt-2",
                  children: [
                    e.jsxDEV("div", {
                      children: [
                        e.jsxDEV("p", { className: "text-xs font-semibold text-foreground", children: "Revenue Splits & Policy" }, void 0, !1),
                        e.jsxDEV("p", { className: "text-[10px] text-muted-foreground", children: "Detailed breakdown of platform revenue streams." }, void 0, !1)
                      ]
                    }, void 0, !0),
                    e.jsxDEV(T, { size: "sm", variant: "outline", onClick: () => p("/terms#revenue-streams"), className: "text-[10px] h-8 text-primary", children: "Read Terms →" }, void 0, !1)
                  ]
                }, void 0, !0)
              ]
            }, void 0, !0),

            e.jsxDEV("div", {
              className: "bg-card border border-border rounded-2xl p-4 space-y-4",
              children: [
                e.jsxDEV("div", {
                  className: "flex items-center justify-between",
                  children: [
                    e.jsxDEV("h3", { className: "text-xs font-semibold text-foreground uppercase tracking-wider flex items-center gap-2", children: [e.jsxDEV(jr, { size: 12, className: "text-primary" }, void 0, !1), " Content Monetization Criteria"] }, void 0, !0),
                    t
                      ? e.jsxDEV(oe, { className: "bg-emerald-500/15 text-emerald-500 text-[10px]", children: "Unlocked" }, void 0, !1)
                      : e.jsxDEV(oe, { variant: "secondary", className: "text-[10px]", children: [Ue, "%"] }, void 0, !0)
                  ]
                }, void 0, !0),
                e.jsxDEV("p", { className: "text-[10px] text-muted-foreground", children: "Auto-unlocks once all 4 organic milestones are met (boosted views and watch hours are excluded)." }, void 0, !1),
                [
                  { label: "Followers", current: r?.followers || 0, required: O.followers, icon: _e, suffix: "" },
                  { label: "Subscribers", current: r?.subscribers || 0, required: O.subscribers, icon: Ce, suffix: "" },
                  { label: "Organic Watch Hours (excl. boosts)", current: Math.round((r?.organicWatchHours || 0) * 10) / 10, required: O.watchHours, icon: kr, suffix: "h" },
                  { label: "Organic Views (excl. boosts)", current: r?.organicViews || 0, required: O.views, icon: Fe, suffix: "" }
                ].map((s) => {
                  const E = s.current >= s.required;
                  const ee = Math.min(100, s.current / Math.max(1, s.required) * 100);
                  return e.jsxDEV("div", {
                    className: "space-y-1.5",
                    children: [
                      e.jsxDEV("div", {
                        className: "flex items-center justify-between text-xs",
                        children: [
                          e.jsxDEV("span", { className: "flex items-center gap-2 text-foreground", children: [e.jsxDEV(s.icon, { size: 12, className: E ? "text-emerald-500" : "text-muted-foreground" }, void 0, !1), " ", s.label] }, void 0, !0),
                          e.jsxDEV("span", { className: E ? "text-emerald-500 font-semibold" : "text-muted-foreground", children: [fmtNum(s.current), s.suffix, " / ", fmtNum(s.required), s.suffix, E && " (Met)"] }, void 0, !0)
                        ]
                      }, void 0, !0),
                      e.jsxDEV("div", {
                        className: "h-2 bg-muted rounded-full overflow-hidden",
                        children: e.jsxDEV(Je.div, { className: `h-full rounded-full ${E ? "bg-emerald-500" : "bg-primary"}`, initial: { width: 0 }, animate: { width: `${ee}%` }, transition: { duration: 0.7 } }, void 0, !1)
                      }, void 0, !1)
                    ]
                  }, s.label, !0);
                }),
                t && !(r?.isVerified) && !(r?.hasPendingRequest) && e.jsxDEV(T, {
                  onClick: V,
                  disabled: C,
                  className: "w-full mt-2 gap-2",
                  children: [e.jsxDEV(vr, { size: 14 }, void 0, !1), C ? "Requesting..." : "Request Verification Badge"]
                }, void 0, !0),
                r?.hasPendingRequest && e.jsxDEV("div", { className: "bg-primary/10 border border-primary/20 rounded-lg p-3 text-center", children: e.jsxDEV("p", { className: "text-xs text-primary font-medium", children: "Verification request under review" }, void 0, !1) }, void 0, !1)
              ]
            }, void 0, !0)
          ]
        }, void 0, !0),

        n === "production" && renderLockedPanel("Production Monetization", "Creator movie budgets & character production shares are currently locked while this program rolls out."),
        n === "movies" && renderLockedPanel("Movies Monetization", "Movie publishing & film ticket share earnings are currently locked on BanterLore."),

        n === "pricing" && e.jsxDEV("div", {
          className: "bg-card border border-border rounded-xl p-5 space-y-4",
          children: [
            e.jsxDEV("div", { className: "flex items-center gap-2", children: [e.jsxDEV(Ce, { size: 16, className: "text-primary" }, void 0, !1), e.jsxDEV("h3", { className: "font-heading text-sm", children: "Subscription Pricing" }, void 0, !1)] }, void 0, !0),
            e.jsxDEV("p", { className: "text-xs text-muted-foreground", children: "Set what fans pay per month to subscribe, and decide if subscribers unlock all your paid items for free." }, void 0, !1),
            e.jsxDEV("div", {
              children: [
                e.jsxDEV(R, { className: "font-heading text-xs tracking-wider uppercase text-muted-foreground", children: "Subscription price (KSh / month)" }, void 0, !1),
                e.jsxDEV(me, { type: "number", min: 50, step: "0.01", value: Z, onChange: (s) => G(s.target.value), className: "bg-muted border-border mt-1" }, void 0, !1),
                e.jsxDEV("p", { className: "text-[10px] text-muted-foreground mt-1", children: ["Minimum KSh 50. Fans see this in their local currency", se !== "KES" && Number(Z) > 0 && e.jsxDEV(e.Fragment, { children: [" · ≈ ", re(Number(Z) || 0)] }, void 0, !0), "."] }, void 0, !0)
              ]
            }, void 0, !0),
            e.jsxDEV("div", {
              className: "flex items-center justify-between p-3 bg-muted/50 rounded-lg border border-border",
              children: [
                e.jsxDEV("div", {
                  className: "pr-3",
                  children: [
                    e.jsxDEV("p", { className: "text-sm font-medium text-foreground", children: "Free pass for all subscribers" }, void 0, !1),
                    e.jsxDEV("p", { className: "text-[10px] text-muted-foreground", children: "When ON, subscribers unlock every paid item you publish for free." }, void 0, !1)
                  ]
                }, void 0, !0),
                e.jsxDEV(ys, { checked: ue, onCheckedChange: fe }, void 0, !1)
              ]
            }, void 0, !0),
            e.jsxDEV(T, {
              disabled: ae,
              onClick: async () => {
                const s = Number(Z);
                if (!Number.isFinite(s) || s < 50) {
                  w({ title: "Invalid price", description: "Minimum is KSh 50", variant: "destructive" });
                  return;
                }
                Se(true);
                try {
                  let saved = false;
                  try {
                    const { error: E } = await a.functions.invoke("set-subscription-price", { body: { subscription_price_ksh: s, subscribers_free_all_content: ue } });
                    if (!E) saved = true;
                  } catch {}
                  if (!saved) {
                    const { error: E2 } = await a.from("profiles").update({ subscription_price_ksh: s, subscribers_free_all_content: ue }).eq("user_id", i.id);
                    if (E2) throw E2;
                  }
                  w({ title: "Pricing saved", description: "Subscription settings updated." });
                } catch (E) {
                  w({ title: "Error", description: E.message, variant: "destructive" });
                } finally {
                  Se(false);
                }
              },
              className: "w-full",
              children: [ae ? e.jsxDEV(te, { size: 14, className: "mr-2 animate-spin" }, void 0, !1) : null, "Save Pricing"]
            }, void 0, !0)
          ]
        }, void 0, !0),

        e.jsxDEV(ks, { open: ie, onOpenChange: b, walletBalance: r?.walletBalance || 0, creatorIds, statsOverride: r }, void 0, !1),
        e.jsxDEV(as, { open: F, onOpenChange: q, balance: r?.walletBalance || 0 }, void 0, !1)
      ]
    }, void 0, !0),
    boosts: () => e.jsxDEV(Ms, { creatorIds }, void 0, !1)
  };

  return e.jsxDEV("div", {
    className: "fixed inset-0 z-[70] bg-background flex flex-col",
    children: [
      o.createElement("div", { className: "bg-background/95 backdrop-blur border-b border-border/60 shrink-0" },
        o.createElement("div", { className: "max-w-2xl mx-auto px-4 py-2.5 flex items-center justify-between gap-2" },
          o.createElement("button", {
            type: "button",
            onClick: () => {
              if (metricDetail) closeMetricDetail();
              else p(i?.id ? `/user/${i.id}?owner=1` : "/");
            },
            className: "flex items-center gap-1.5 text-xs font-heading uppercase tracking-wider text-muted-foreground hover:text-primary transition-colors min-h-[40px] px-1"
          }, o.createElement(BL_ArrowLeft, { size: 16 }), "Return"),
          o.createElement("span", { className: "font-display text-sm tracking-wider uppercase text-primary font-bold" }, "Creator Dashboard"),
          o.createElement("div", { className: "flex items-center gap-1.5" },
            o.createElement(T, { size: "sm", variant: "ghost", onClick: () => p("/profile"), className: "h-9 px-2 text-[11px] font-heading uppercase" }, "Edit"),
            o.createElement(T, { size: "sm", variant: "outline", onClick: () => De(false), disabled: B, className: "h-9 px-2.5 text-[11px] font-heading uppercase", "aria-label": "Refresh dashboard" }, B ? "..." : o.createElement(BL_Refresh, { size: 13 }))
          )
        )
      ),

      e.jsxDEV("div", {
        className: "sticky top-0 z-30 bg-background/95 backdrop-blur border-b border-border shrink-0",
        children: e.jsxDEV("div", {
          className: "max-w-2xl mx-auto flex items-center overflow-x-auto scrollbar-hide",
          children: Tr.map((s) => {
            const IconComp = s.icon;
            const active = N === s.key;
            return e.jsxDEV("button", {
              onClick: () => {
                if (metricDetail) setMetricDetail(null);
                P(s.key);
              },
              className: `flex-1 min-w-0 flex items-center justify-center gap-1 py-3 text-[10px] sm:text-xs font-heading uppercase tracking-wider transition-colors relative whitespace-nowrap px-1.5 sm:px-2.5 ${active ? "text-primary font-bold" : "text-muted-foreground hover:text-foreground"}`,
              children: [
                e.jsxDEV(IconComp, { size: 13 }, void 0, !1),
                e.jsxDEV("span", { children: s.label }, void 0, !1),
                active && e.jsxDEV(Je.div, { layoutId: "dashboard-tab-indicator", className: "absolute bottom-0 left-1.5 right-1.5 h-0.5 bg-primary rounded-full" }, void 0, !1)
              ]
            }, s.key, !0);
          })
        }, void 0, !1)
      }, void 0, !1),

      e.jsxDEV("main", {
        className: "flex-1 overflow-y-auto pb-12",
        children: e.jsxDEV("div", {
          className: "max-w-2xl mx-auto px-4 py-5",
          children: e.jsxDEV(ws, {
            mode: "wait",
            children: e.jsxDEV(Je.div, {
              initial: { opacity: 0, y: 8 },
              animate: { opacity: 1, y: 0 },
              exit: { opacity: 0, y: -8 },
              transition: { duration: 0.15 },
              children: (ArMap[N] || ArMap.account)()
            }, `${N}-${metricDetail || "main"}`, !1)
          }, void 0, !1)
        }, void 0, !1)
      }, void 0, !1),

      // Content Tap Action Menu (See Matrix vs Boost)
      actionItem && e.jsxDEV(Qr, {
        open: !!actionItem,
        onOpenChange: (open) => { if (!open) setActionItem(null); },
        children: e.jsxDEV(Zr, {
          className: "max-w-sm",
          children: [
            e.jsxDEV(es, {
              children: e.jsxDEV(rs, { className: "font-heading text-sm truncate", children: actionItem.title }, void 0, !1)
            }, void 0, !1),
            e.jsxDEV("div", {
              className: "space-y-3 pt-1",
              children: [
                e.jsxDEV("div", {
                  className: "flex items-center gap-3 bg-muted/30 rounded-xl p-3 border border-border",
                  children: [
                    e.jsxDEV("div", {
                      className: "w-12 h-12 rounded-lg bg-muted overflow-hidden shrink-0 flex items-center justify-center",
                      children: actionItem.media_url
                        ? e.jsxDEV("img", { src: actionItem.media_url, alt: "", className: "w-full h-full object-cover" }, void 0, !1)
                        : (actionItem.type === "song" || actionItem.type === "video_song")
                          ? e.jsxDEV(be, { size: 18, className: "text-muted-foreground" }, void 0, !1)
                          : e.jsxDEV(Ae, { size: 18, className: "text-muted-foreground" }, void 0, !1)
                    }, void 0, !1),
                    e.jsxDEV("div", {
                      className: "text-[11px] text-muted-foreground space-y-0.5",
                      children: [
                        e.jsxDEV("p", { className: "text-foreground font-medium", children: [actionItem.displayType, actionItem.isPrivate ? " · Private" : ""] }, void 0, !0),
                        e.jsxDEV("p", { children: [fmtNum(actionItem.views), " views · ", fmtNum(actionItem.reactions), " reactions · ", fmtNum(actionItem.comments), " comments"] }, void 0, !0)
                      ]
                    }, void 0, !0)
                  ]
                }, void 0, !0),
                e.jsxDEV("div", {
                  className: "grid grid-cols-1 gap-2",
                  children: [
                    e.jsxDEV(T, {
                      onClick: () => {
                        const targetId = actionItem.id;
                        setActionItem(null);
                        p(`/dashboard/post/${targetId}`);
                      },
                      className: "w-full gap-2 justify-center",
                      children: [e.jsxDEV(ps, { size: 15 }, void 0, !1), " See Matrix"]
                    }, void 0, !0),
                    e.jsxDEV(T, {
                      variant: "outline",
                      onClick: () => {
                        const targetId = actionItem.id;
                        setActionItem(null);
                        g(targetId);
                      },
                      className: "w-full gap-2 justify-center border-primary/40 text-primary hover:bg-primary/10",
                      children: [e.jsxDEV(Re, { size: 15 }, void 0, !1), " Boost"]
                    }, void 0, !0)
                  ]
                }, void 0, !0)
              ]
            }, void 0, !0)
          ]
        }, void 0, !0)
      }, void 0, !1),

      W && e.jsxDEV(ts, {
        open: !!W,
        onOpenChange: (s) => {
          if (!s) {
            g(null);
            De(true);
          }
        },
        postId: W
      }, void 0, !1)
    ]
  }, void 0, !0);
};

export { $s as default };
