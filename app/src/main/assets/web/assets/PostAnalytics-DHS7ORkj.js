import{b6 as K,E as H,M as J,u as X,j as e,B as y,ag as Q,s as r,N as P}from"./index-BlZXKlh4.js";
import{r as a,L as W,A as Y,J as j,o as Z,bn as ee,N as B,K as S,ag as M,m as se,aX as te,al as ne,bJ as calIcon,aQ as clkIcon,ar as refIcon}from"./vendor-lucide-DK1Ma6XY.js";
import{B as D}from"./badge-CNmUghp-.js";
import{a as RC,A as AC,b as Ar,B as BC,d as Br,C as CG,X as XA,Y as YA,T as TT}from"./vendor-recharts-DYZCVu2z.js";
import{P as ie}from"./progress-2FvTwVO-.js";
import"./vendor-framer-DK7bNqiV.js";
import"./vendor-supabase-f4bNl52y.js";
import"./vendor-firebase-CGblQaaN.js";

const fmtNum = (t) => {
  const n = Number(t) || 0;
  if (n >= 1e6) return `${(n / 1e6).toFixed(1)}M`;
  if (n >= 1e3) return `${(n / 1e3).toFixed(1)}K`;
  return Math.round(n).toString();
};

const toDateInput = (d) => {
  const dt = new Date(d);
  const y = dt.getFullYear();
  const m = String(dt.getMonth() + 1).padStart(2, "0");
  const day = String(dt.getDate()).padStart(2, "0");
  return `${y}-${m}-${day}`;
};

const getBounds = (period, customFrom, customTo) => {
  const now = new Date();
  const end = new Date(now);
  end.setHours(23, 59, 59, 999);
  if (period === "today") {
    const start = new Date(now);
    start.setHours(0, 0, 0, 0);
    return { start, end, hourly: true };
  }
  if (period === "7d") {
    const start = new Date(now);
    start.setDate(start.getDate() - 6);
    start.setHours(0, 0, 0, 0);
    return { start, end, hourly: false };
  }
  if (period === "1y") {
    const start = new Date(now);
    start.setFullYear(start.getFullYear() - 1);
    start.setHours(0, 0, 0, 0);
    return { start, end, hourly: false, monthly: true };
  }
  if (period === "custom" && customFrom && customTo) {
    const s = new Date(`${customFrom}T00:00:00`);
    const en = new Date(`${customTo}T23:59:59.999`);
    if (!Number.isNaN(s.getTime()) && !Number.isNaN(en.getTime()) && s <= en) {
      const diffDays = (en - s) / 86400000;
      return { start: s, end: en, hourly: diffDays < 1.5, monthly: diffDays > 90 };
    }
  }
  const start = new Date(now.getFullYear(), now.getMonth(), 1, 0, 0, 0, 0);
  return { start, end, hourly: false };
};

const PostAnalytics = () => {
  const { postId: t } = K();
  const { user: f } = H();
  const E = J();
  const { toast: T } = X();

  const [loading, setLoading] = a.useState(true);
  const [post, setPost] = a.useState(null);
  const [boosts, setBoosts] = a.useState([]);
  const [rawEvents, setRawEvents] = a.useState({
    views: [],
    watch: [],
    reactions: [],
    comments: [],
    gifts: []
  });
  const [period, setPeriod] = a.useState("month");
  const [customFrom, setCustomFrom] = a.useState(() => {
    const d = new Date();
    return toDateInput(new Date(d.getFullYear(), d.getMonth(), 1));
  });
  const [customTo, setCustomTo] = a.useState(() => toDateInput(new Date()));
  const [boostOpen, setBoostOpen] = a.useState(false);

  const loadData = a.useCallback(async (silent = false) => {
    if (!t || !f) return;
    if (!silent) setLoading(true);
    try {
      const safe = async (prom, fb) => {
        try {
          const res = await prom;
          return res && !res.error ? res : fb;
        } catch {
          return fb;
        }
      };

      let cids = [f.id];
      try {
        const pr = await safe(r.from("profiles").select("id, user_id").eq("user_id", f.id).maybeSingle(), { data: null });
        if (pr?.data) {
          cids = Array.from(new Set([f.id, pr.data.id, pr.data.user_id].filter(Boolean)));
        }
      } catch {}

      const sinceIso = new Date(Date.now() - 370 * 86400000).toISOString();

      const { data: postRow } = await safe(r.from("user_posts").select("*").eq("id", t).maybeSingle(), { data: null });
      let songRow = null;
      if (!postRow) {
        const sr = await safe(r.from("posted_songs").select("*").eq("id", t).maybeSingle(), { data: null });
        songRow = sr?.data || null;
      }
      const target = postRow || songRow;
      if (!target) {
        setPost(null);
        setLoading(false);
        return;
      }

      const isSong = !postRow;
      const pvRpc = await safe(
        r.rpc("get_owner_post_view_events", { p_post_id: t, p_since: sinceIso }),
        null
      );
      const pvRes = pvRpc && Array.isArray(pvRpc.data) ? pvRpc : await safe(
        r.from("post_views").select("id, created_at, is_boosted, boost_id").eq("post_id", t).gte("created_at", sinceIso).limit(10000),
        { data: [] }
      );

      const vvTry = await safe(
        r.from("video_view_events").select("id, created_at, watch_seconds, is_boosted").eq("content_id", t).gte("created_at", sinceIso).limit(10000),
        null
      );
      const vvRes = vvTry || await safe(
        r.from("video_view_events").select("id, created_at, watch_seconds").eq("content_id", t).gte("created_at", sinceIso).limit(10000),
        { data: [] }
      );

      const [rx1Res, rx2Res, cm1Res, cm2Res, boostRes, giftRes, pvTotalCount] = await Promise.all([
        safe(r.from("reactions").select("id, reaction_type, created_at").eq("content_id", t).limit(5000), { data: [] }),
        isSong ? Promise.resolve({ data: [] }) : safe(r.from("reactions").select("id, reaction_type, created_at").eq("post_id", t).limit(5000), { data: [] }),
        safe(r.from("comments").select("id, created_at").eq("media_id", t).limit(5000), { data: [] }),
        isSong ? Promise.resolve({ data: [] }) : safe(r.from("comments").select("id, created_at").eq("post_id", t).limit(5000), { data: [] }),
        safe(r.from("post_boosts").select("*").eq("post_id", t).order("created_at", { ascending: false }), { data: [] }),
        safe(r.from("gift_transactions").select("id, receiver_share, created_at").in("receiver_id", cids).eq("post_id", t).limit(2000), { data: [] }),
        safe(r.rpc("get_posts_view_counts", { p_post_ids: [t] }), { data: [] })
      ]);

      const boostList = boostRes.data || [];
      setBoosts(boostList);

      const seenRx = new Set();
      const rxList = [];
      [...(rx1Res.data || []), ...(rx2Res.data || [])].forEach((b) => {
        const key = b?.id ? String(b.id) : `r-${rxList.length}`;
        if (seenRx.has(key)) return;
        seenRx.add(key);
        rxList.push(b);
      });

      const seenCm = new Set();
      const cmList = [];
      [...(cm1Res.data || []), ...(cm2Res.data || [])].forEach((b) => {
        const key = b?.id ? String(b.id) : `c-${cmList.length}`;
        if (seenCm.has(key)) return;
        seenCm.add(key);
        cmList.push(b);
      });

      const matchBoost = (createdAt) => {
        const ts = new Date(createdAt).getTime();
        return boostList.some((pb) => {
          const s = new Date(pb.created_at).getTime();
          const en = pb.completed_at ? new Date(pb.completed_at).getTime() : Date.now();
          return ts >= s && ts <= en;
        });
      };

      const viewsRows = (pvRes.data || []).map((v) => ({
        ...v,
        _boosted: typeof v.is_boosted === "boolean" ? v.is_boosted : matchBoost(v.created_at)
      }));

      const watchRows = (vvRes.data || []).map((v) => ({
        ...v,
        _boosted: typeof v.is_boosted === "boolean" ? v.is_boosted : matchBoost(v.created_at)
      }));

      setRawEvents({
        views: viewsRows,
        watch: watchRows,
        reactions: rxList,
        comments: cmList,
        gifts: giftRes.data || []
      });

      const thumb = isSong
        ? P(target.image_url || target.cover_url)
        : (target.thumbnail_url ? P(target.thumbnail_url) : (String(target.post_type || "").toLowerCase() === "video" ? null : P(target.media_url)));

      const lifetimeViews = Math.max(Number(pvTotalCount.data?.[0]?.views_count) || 0, Number(isSong ? Math.max(Number(target.plays_count)||0, Number(target.view_count)||0) : target.views_count) || 0, viewsRows.length);
      const lifetimeReacts = Math.max(rxList.length, Number(target.likes_count) || 0);
      const lifetimeComms = Math.max(cmList.length, Number(target.comments_count) || 0);

      setPost({
        id: target.id,
        type: isSong ? "song" : (target.post_type || "post"),
        title: isSong ? (target.title || "Untitled Song") : (target.caption || "Untitled Post"),
        media_url: thumb,
        created_at: target.created_at,
        user_id: target.user_id,
        lifetimeViews,
        lifetimeReacts,
        lifetimeComms,
        unlock_count: Number(target.unlock_count) || 0,
        isDeleted: target.moderation_status === "deleted" || target.caption === "[deleted]",
        isPrivate: target.moderation_status === "private" || target.is_public === false
      });
    } catch (err) {
      if (!silent) {
        T({ title: "Failed to load post analytics", description: err?.message || "Please try again.", variant: "destructive" });
      }
    } finally {
      if (!silent) setLoading(false);
    }
  }, [t, f, T]);

  a.useEffect(() => { loadData(false); }, [loadData]);

  a.useEffect(() => {
    if (!t) return;
    let timer = null;
    const kick = () => {
      clearTimeout(timer);
      timer = setTimeout(() => loadData(true), 600);
    };
    const ch = r.channel(`post-analytics-${t}`)
      .on("postgres_changes", { event: "UPDATE", schema: "public", table: "user_posts", filter: `id=eq.${t}` }, kick)
      .on("postgres_changes", { event: "UPDATE", schema: "public", table: "posted_songs", filter: `id=eq.${t}` }, kick)
      .on("postgres_changes", { event: "*", schema: "public", table: "reactions", filter: `content_id=eq.${t}` }, kick)
      .on("postgres_changes", { event: "*", schema: "public", table: "comments", filter: `media_id=eq.${t}` }, kick)
      .on("postgres_changes", { event: "*", schema: "public", table: "post_boosts", filter: `post_id=eq.${t}` }, kick)
      .subscribe();
    return () => {
      clearTimeout(timer);
      r.removeChannel(ch);
    };
  }, [t, loadData]);

  const metrics = a.useMemo(() => {
    const { start, end, hourly, monthly } = getBounds(period, customFrom, customTo);
    const inWin = (iso) => {
      if (!iso) return false;
      const ms = new Date(iso).getTime();
      return ms >= start.getTime() && ms <= end.getTime();
    };

    const pViews = rawEvents.views.filter((x) => inWin(x.created_at));
    const pWatch = rawEvents.watch.filter((x) => inWin(x.created_at));
    const pReacts = rawEvents.reactions.filter((x) => inWin(x.created_at));
    const pComms = rawEvents.comments.filter((x) => inWin(x.created_at));
    const pGifts = rawEvents.gifts.filter((x) => inWin(x.created_at));

    const organicViews = pViews.filter((v) => !v._boosted).length;
    const boostedViews = pViews.filter((v) => v._boosted).length;
    const totalPeriodViews = pViews.length;

    const organicWatchHrs = pWatch.filter((v) => !v._boosted).reduce((s, v) => s + (Number(v.watch_seconds) || 0), 0) / 3600;
    const boostedWatchHrs = pWatch.filter((v) => v._boosted).reduce((s, v) => s + (Number(v.watch_seconds) || 0), 0) / 3600;

    const rxBreakdown = {};
    pReacts.forEach((b) => {
      const k = b?.reaction_type || "like";
      rxBreakdown[k] = (rxBreakdown[k] || 0) + 1;
    });

    const buckets = new Map();
    const keyOf = (dt) => {
      if (hourly) {
        return `${String(dt.getHours()).padStart(2, "0")}:00`;
      }
      if (monthly) {
        return `${dt.getFullYear()}-${String(dt.getMonth() + 1).padStart(2, "0")}`;
      }
      return toDateInput(dt);
    };
    const labelOf = (dt) => {
      if (hourly) return `${String(dt.getHours()).padStart(2, "0")}:00`;
      if (monthly) return dt.toLocaleDateString("en-US", { month: "short", year: "2-digit" });
      return dt.toLocaleDateString("en-US", { month: "short", day: "numeric" });
    };

    const cursor = new Date(start);
    const maxBuckets = hourly ? 24 : monthly ? 14 : 62;
    let safety = 0;
    while (cursor <= end && safety < maxBuckets) {
      const k = keyOf(cursor);
      if (!buckets.has(k)) {
        buckets.set(k, { key: k, label: labelOf(cursor), organic: 0, boosted: 0, comments: 0, reactions: 0, gifts: 0 });
      }
      if (hourly) cursor.setHours(cursor.getHours() + 1);
      else if (monthly) cursor.setMonth(cursor.getMonth() + 1, 1);
      else cursor.setDate(cursor.getDate() + 1);
      safety++;
    }

    const addBucket = (iso, field) => {
      const dt = new Date(iso);
      const k = keyOf(dt);
      const b = buckets.get(k);
      if (b) b[field] += 1;
    };

    pViews.forEach((v) => addBucket(v.created_at, v._boosted ? "boosted" : "organic"));
    pComms.forEach((c) => addBucket(c.created_at, "comments"));
    pReacts.forEach((rx) => addBucket(rx.created_at, "reactions"));
    pGifts.forEach((g) => addBucket(g.created_at, "gifts"));

    const series = Array.from(buckets.values());
    const periodInteractions = pReacts.length + pComms.length + pGifts.length;
    const engRate = totalPeriodViews > 0 ? ((periodInteractions / totalPeriodViews) * 100).toFixed(1) : "0.0";

    return {
      organicViews,
      boostedViews,
      totalPeriodViews,
      organicWatchHrs,
      boostedWatchHrs,
      reactions: pReacts.length,
      comments: pComms.length,
      gifts: pGifts.length,
      giftCoins: pGifts.reduce((s, g) => s + (Number(g.receiver_share) || 0), 0),
      engRate,
      rxBreakdown,
      series
    };
  }, [rawEvents, period, customFrom, customTo]);

  const activeBoost = boosts.find((b) => b.status === "active") || boosts[0] || null;

  if (loading) {
    return e.jsxDEV("div", {
      className: "min-h-screen bg-background flex flex-col items-center justify-center gap-3",
      children: [
        e.jsxDEV(W, { size: 24, className: "animate-spin text-primary" }, void 0, !1),
        e.jsxDEV("p", { className: "text-xs text-muted-foreground", children: "Loading post matrix..." }, void 0, !1)
      ]
    }, void 0, !0);
  }

  if (!post) {
    return e.jsxDEV("div", {
      className: "min-h-screen bg-background p-6 flex flex-col items-center justify-center text-center",
      children: [
        e.jsxDEV("p", { className: "text-sm text-muted-foreground mb-4", children: "Post not found or access restricted." }, void 0, !1),
        e.jsxDEV(y, { onClick: () => E("/dashboard?tab=content"), children: "Return to Content" }, void 0, !1)
      ]
    }, void 0, !0);
  }

  const boostTotalViews = boosts.reduce((s, b) => s + (Number(b.views_gained) || 0), 0);
  const lifetimeBoosted = Math.max(metrics.boostedViews, boostTotalViews);
  const lifetimeOrganic = Math.max(0, post.lifetimeViews - lifetimeBoosted);

  return e.jsxDEV("div", {
    className: "min-h-screen bg-background text-foreground pb-16",
    children: [
      e.jsxDEV("header", {
        className: "sticky top-0 z-30 bg-background/95 backdrop-blur border-b border-border",
        children: e.jsxDEV("div", {
          className: "max-w-2xl mx-auto px-4 py-3 flex items-center justify-between gap-2",
          children: [
            e.jsxDEV("div", {
              className: "flex items-center gap-2 min-w-0",
              children: [
                e.jsxDEV("button", {
                  onClick: () => E("/dashboard?tab=content"),
                  className: "w-10 h-10 rounded-full bg-muted/60 flex items-center justify-center text-foreground hover:text-primary transition-colors shrink-0",
                  "aria-label": "Back to content",
                  children: e.jsxDEV(Y, { size: 18 }, void 0, !1)
                }, void 0, !1),
                e.jsxDEV("div", {
                  className: "min-w-0",
                  children: [
                    e.jsxDEV("h1", { className: "font-heading text-sm text-foreground truncate", children: "Post Matrix" }, void 0, !1),
                    e.jsxDEV("p", {
                      className: "text-[10px] text-muted-foreground truncate",
                      children: ["Published ", new Date(post.created_at).toLocaleDateString("en-US", { month: "short", day: "numeric", year: "numeric" })]
                    }, void 0, !0)
                  ]
                }, void 0, !0)
              ]
            }, void 0, !0),
            e.jsxDEV("div", {
              className: "flex items-center gap-1.5 shrink-0",
              children: [
                e.jsxDEV(y, {
                  size: "sm",
                  variant: "outline",
                  onClick: () => loadData(false),
                  className: "h-9 px-2.5 text-xs",
                  "aria-label": "Refresh post matrix",
                  children: e.jsxDEV(refIcon, { size: 14 }, void 0, !1)
                }, void 0, !1),
                e.jsxDEV(y, {
                  size: "sm",
                  onClick: () => setBoostOpen(true),
                  className: "text-xs gap-1.5 h-9 bg-primary hover:bg-primary/90 text-primary-foreground",
                  children: [e.jsxDEV(j, { size: 13 }, void 0, !1), " Boost"]
                }, void 0, !1)
              ]
            }, void 0, !0)
          ]
        }, void 0, !0)
      }, void 0, !1),

      e.jsxDEV("main", {
        className: "max-w-2xl mx-auto px-4 py-4 space-y-4",
        children: [
          e.jsxDEV("div", {
            className: "bg-card border border-border rounded-2xl p-4 flex items-center gap-3",
            children: [
              e.jsxDEV("div", {
                className: "relative w-16 h-16 rounded-xl bg-muted overflow-hidden shrink-0 flex items-center justify-center",
                children: [
                  post.media_url
                    ? e.jsxDEV("img", { src: post.media_url, alt: "", className: "w-full h-full object-cover" }, void 0, !1)
                    : post.type === "song"
                      ? e.jsxDEV(Z, { size: 22, className: "text-muted-foreground" }, void 0, !1)
                      : e.jsxDEV(ee, { size: 22, className: "text-muted-foreground" }, void 0, !1),
                  e.jsxDEV("div", {
                    className: "absolute top-1 left-1",
                    children: e.jsxDEV(D, { variant: "secondary", className: "text-[8px] px-1 py-0 uppercase", children: post.type }, void 0, !1)
                  }, void 0, !1)
                ]
              }, void 0, !0),
              e.jsxDEV("div", {
                className: "flex-1 min-w-0",
                children: [
                  e.jsxDEV("div", {
                    className: "flex items-center gap-1.5",
                    children: [
                      e.jsxDEV("h2", { className: "text-sm font-semibold text-foreground truncate", children: post.title }, void 0, !1),
                      post.isPrivate && e.jsxDEV(D, { variant: "outline", className: "text-[9px] px-1.5 py-0 border-amber-500/40 text-amber-400 shrink-0", children: "Private" }, void 0, !1)
                    ]
                  }, void 0, !0),
                  e.jsxDEV("div", {
                    className: "flex flex-wrap items-center gap-3 mt-1.5 text-[11px] text-muted-foreground",
                    children: [
                      e.jsxDEV("span", { className: "flex items-center gap-1", children: [e.jsxDEV(B, { size: 12, className: "text-sky-400" }, void 0, !1), " ", fmtNum(post.lifetimeViews), " lifetime"] }, void 0, !0),
                      e.jsxDEV("span", { className: "flex items-center gap-1", children: [e.jsxDEV(S, { size: 12, className: "text-rose-400" }, void 0, !1), " ", fmtNum(post.lifetimeReacts)] }, void 0, !0),
                      e.jsxDEV("span", { className: "flex items-center gap-1", children: [e.jsxDEV(M, { size: 12, className: "text-violet-400" }, void 0, !1), " ", fmtNum(post.lifetimeComms)] }, void 0, !0),
                      post.type === "song" && e.jsxDEV("span", { className: "flex items-center gap-1", children: [e.jsxDEV(se, { size: 12, className: "text-amber-400" }, void 0, !1), " ", fmtNum(post.unlock_count), " unlocks"] }, void 0, !0)
                    ]
                  }, void 0, !0)
                ]
              }, void 0, !0)
            ]
          }, void 0, !0),

          e.jsxDEV("div", {
            className: "space-y-2",
            children: [
              e.jsxDEV("div", {
                className: "flex items-center justify-between gap-2",
                children: [
                  e.jsxDEV("span", { className: "text-[11px] font-heading uppercase tracking-wider text-muted-foreground flex items-center gap-1.5", children: [e.jsxDEV(calIcon, { size: 12, className: "text-primary" }, void 0, !1), " Matrix Period"] }, void 0, !0),
                  e.jsxDEV("div", {
                    className: "flex items-center gap-1 bg-muted/40 p-1 rounded-xl border border-border overflow-x-auto",
                    children: [
                      ["today", "Today"],
                      ["7d", "7D"],
                      ["month", "This Month"],
                      ["1y", "1Y"],
                      ["custom", "Custom"]
                    ].map(([k, lbl]) => e.jsxDEV("button", {
                      onClick: () => setPeriod(k),
                      className: `px-2.5 py-1 text-[10px] font-medium rounded-lg whitespace-nowrap transition-colors ${period === k ? "bg-primary text-primary-foreground font-semibold" : "text-muted-foreground hover:text-foreground"}`,
                      children: lbl
                    }, k, !1))
                  }, void 0, !1)
                ]
              }, void 0, !0),

              period === "custom" && e.jsxDEV("div", {
                className: "grid grid-cols-2 gap-2 bg-card border border-border rounded-xl p-3",
                children: [
                  e.jsxDEV("div", {
                    children: [
                      e.jsxDEV("label", { className: "text-[10px] uppercase text-muted-foreground block mb-1", children: "From" }, void 0, !1),
                      e.jsxDEV("input", {
                        type: "date",
                        value: customFrom,
                        max: customTo,
                        onChange: (ev) => setCustomFrom(ev.target.value),
                        className: "w-full bg-muted border border-border rounded-lg px-2.5 py-1.5 text-xs text-foreground"
                      }, void 0, !1)
                    ]
                  }, void 0, !0),
                  e.jsxDEV("div", {
                    children: [
                      e.jsxDEV("label", { className: "text-[10px] uppercase text-muted-foreground block mb-1", children: "To" }, void 0, !1),
                      e.jsxDEV("input", {
                        type: "date",
                        value: customTo,
                        min: customFrom,
                        max: toDateInput(new Date()),
                        onChange: (ev) => setCustomTo(ev.target.value),
                        className: "w-full bg-muted border border-border rounded-lg px-2.5 py-1.5 text-xs text-foreground"
                      }, void 0, !1)
                    ]
                  }, void 0, !0)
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
                  e.jsxDEV("div", {
                    className: "flex items-center gap-2",
                    children: [
                      e.jsxDEV(B, { size: 16, className: "text-sky-400" }, void 0, !1),
                      e.jsxDEV("h3", { className: "font-heading text-sm text-foreground", children: "Views Over Time (Organic vs Boosted)" }, void 0, !1)
                    ]
                  }, void 0, !0),
                  e.jsxDEV("span", { className: "font-heading text-sm text-foreground", children: [fmtNum(metrics.totalPeriodViews), " in period"] }, void 0, !0)
                ]
              }, void 0, !0),

              e.jsxDEV("div", {
                className: "h-48 w-full",
                children: e.jsxDEV(RC, {
                  width: "100%",
                  height: "100%",
                  children: e.jsxDEV(AC, {
                    data: metrics.series,
                    children: [
                      e.jsxDEV("defs", {
                        children: [
                          e.jsxDEV("linearGradient", {
                            id: "postOrgGrad",
                            x1: "0", y1: "0", x2: "0", y2: "1",
                            children: [
                              e.jsxDEV("stop", { offset: "5%", stopColor: "#10b981", stopOpacity: 0.35 }, void 0, !1),
                              e.jsxDEV("stop", { offset: "95%", stopColor: "#10b981", stopOpacity: 0 }, void 0, !1)
                            ]
                          }, void 0, !0),
                          e.jsxDEV("linearGradient", {
                            id: "postBoostGrad",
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
                      e.jsxDEV(YA, { tick: { fontSize: 10, fill: "hsl(25,10%,55%)" }, width: 32, allowDecimals: false }, void 0, !1),
                      e.jsxDEV(TT, { contentStyle: { background: "hsl(20,10%,12%)", border: "1px solid hsl(25,10%,22%)", borderRadius: 10, fontSize: 11 } }, void 0, !1),
                      e.jsxDEV(Ar, { type: "monotone", dataKey: "organic", name: "Organic Views", stroke: "#10b981", fill: "url(#postOrgGrad)", strokeWidth: 2 }, void 0, !1),
                      e.jsxDEV(Ar, { type: "monotone", dataKey: "boosted", name: "Boosted Views", stroke: "#f97316", fill: "url(#postBoostGrad)", strokeWidth: 2 }, void 0, !1)
                    ]
                  }, void 0, !0)
                }, void 0, !1)
              }, void 0, !1),

              e.jsxDEV("div", {
                className: "grid grid-cols-2 gap-2 pt-1",
                children: [
                  e.jsxDEV("div", {
                    className: "bg-muted/30 border border-border/80 rounded-xl p-3",
                    children: [
                      e.jsxDEV("span", { className: "text-[10px] text-muted-foreground uppercase tracking-wider block", children: "Natural (Organic)" }, void 0, !1),
                      e.jsxDEV("p", { className: "font-heading text-lg text-emerald-400 mt-0.5", children: fmtNum(metrics.organicViews) }, void 0, !1),
                      e.jsxDEV("p", { className: "text-[9px] text-muted-foreground mt-0.5", children: ["Lifetime organic: ", fmtNum(lifetimeOrganic), " · ", metrics.organicWatchHrs.toFixed(1), "h watch"] }, void 0, !0)
                    ]
                  }, void 0, !0),
                  e.jsxDEV("div", {
                    className: "bg-muted/30 border border-border/80 rounded-xl p-3",
                    children: [
                      e.jsxDEV("span", { className: "text-[10px] text-muted-foreground uppercase tracking-wider block", children: "Boosted Views" }, void 0, !1),
                      e.jsxDEV("p", { className: "font-heading text-lg text-primary mt-0.5", children: fmtNum(metrics.boostedViews) }, void 0, !1),
                      e.jsxDEV("p", { className: "text-[9px] text-muted-foreground mt-0.5", children: ["Lifetime boosted: ", fmtNum(lifetimeBoosted), " · ", metrics.boostedWatchHrs.toFixed(1), "h watch"] }, void 0, !0)
                    ]
                  }, void 0, !0)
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
                  e.jsxDEV("div", {
                    className: "flex items-center gap-2",
                    children: [
                      e.jsxDEV(te, { size: 16, className: "text-rose-400" }, void 0, !1),
                      e.jsxDEV("h3", { className: "font-heading text-sm text-foreground", children: "Comments & Engagement Graph" }, void 0, !1)
                    ]
                  }, void 0, !0),
                  e.jsxDEV(D, { variant: "outline", className: "text-[10px] font-semibold text-rose-400 border-rose-500/30", children: [metrics.engRate, "% Rate"] }, void 0, !0)
                ]
              }, void 0, !0),

              e.jsxDEV("div", {
                className: "h-44 w-full",
                children: e.jsxDEV(RC, {
                  width: "100%",
                  height: "100%",
                  children: e.jsxDEV(BC, {
                    data: metrics.series,
                    children: [
                      e.jsxDEV(CG, { strokeDasharray: "3 3", stroke: "hsl(25,10%,20%)" }, void 0, !1),
                      e.jsxDEV(XA, { dataKey: "label", tick: { fontSize: 10, fill: "hsl(25,10%,55%)" }, minTickGap: 16 }, void 0, !1),
                      e.jsxDEV(YA, { tick: { fontSize: 10, fill: "hsl(25,10%,55%)" }, width: 30, allowDecimals: false }, void 0, !1),
                      e.jsxDEV(TT, { contentStyle: { background: "hsl(20,10%,12%)", border: "1px solid hsl(25,10%,22%)", borderRadius: 10, fontSize: 11 } }, void 0, !1),
                      e.jsxDEV(Br, { dataKey: "reactions", name: "Reactions", fill: "#f43f5e", radius: [4, 4, 0, 0] }, void 0, !1),
                      e.jsxDEV(Br, { dataKey: "comments", name: "Comments", fill: "#8b5cf6", radius: [4, 4, 0, 0] }, void 0, !1),
                      e.jsxDEV(Br, { dataKey: "gifts", name: "Gifts", fill: "#ec4899", radius: [4, 4, 0, 0] }, void 0, !1)
                    ]
                  }, void 0, !0)
                }, void 0, !1)
              }, void 0, !1),

              e.jsxDEV("div", {
                className: "grid grid-cols-3 gap-2",
                children: [
                  e.jsxDEV("div", {
                    className: "bg-muted/30 border border-border/80 rounded-xl p-2.5 text-center",
                    children: [
                      e.jsxDEV(S, { size: 14, className: "text-rose-400 mx-auto mb-1" }, void 0, !1),
                      e.jsxDEV("p", { className: "font-heading text-base text-foreground", children: fmtNum(metrics.reactions) }, void 0, !1),
                      e.jsxDEV("p", { className: "text-[9px] text-muted-foreground uppercase", children: "Reactions" }, void 0, !1)
                    ]
                  }, void 0, !0),
                  e.jsxDEV("div", {
                    className: "bg-muted/30 border border-border/80 rounded-xl p-2.5 text-center",
                    children: [
                      e.jsxDEV(M, { size: 14, className: "text-violet-400 mx-auto mb-1" }, void 0, !1),
                      e.jsxDEV("p", { className: "font-heading text-base text-foreground", children: fmtNum(metrics.comments) }, void 0, !1),
                      e.jsxDEV("p", { className: "text-[9px] text-muted-foreground uppercase", children: "Comments" }, void 0, !1)
                    ]
                  }, void 0, !0),
                  e.jsxDEV("div", {
                    className: "bg-muted/30 border border-border/80 rounded-xl p-2.5 text-center",
                    children: [
                      e.jsxDEV(ne, { size: 14, className: "text-pink-400 mx-auto mb-1" }, void 0, !1),
                      e.jsxDEV("p", { className: "font-heading text-base text-foreground", children: fmtNum(metrics.gifts) }, void 0, !1),
                      e.jsxDEV("p", { className: "text-[9px] text-muted-foreground uppercase", children: "Gifts" }, void 0, !1)
                    ]
                  }, void 0, !0)
                ]
              }, void 0, !0),

              Object.keys(metrics.rxBreakdown).length > 0 && e.jsxDEV("div", {
                className: "pt-2 border-t border-border",
                children: [
                  e.jsxDEV("p", { className: "text-[10px] text-muted-foreground uppercase tracking-wider mb-2", children: "Reactions Breakdown" }, void 0, !1),
                  e.jsxDEV("div", {
                    className: "flex flex-wrap gap-2",
                    children: Object.entries(metrics.rxBreakdown).map(([k, count]) => e.jsxDEV("div", {
                      className: "flex items-center gap-1.5 px-2.5 py-1 rounded-lg bg-muted/40 border border-border text-xs",
                      children: [
                        e.jsxDEV("span", { className: "capitalize text-muted-foreground", children: [k, ":"] }, void 0, !0),
                        e.jsxDEV("span", { className: "font-semibold text-foreground", children: count }, void 0, !1)
                      ]
                    }, k, !0))
                  }, void 0, !1)
                ]
              }, void 0, !0)
            ]
          }, void 0, !0),

          activeBoost ? e.jsxDEV("div", {
            className: "bg-card border border-primary/30 rounded-2xl p-4 space-y-3",
            children: [
              e.jsxDEV("div", {
                className: "flex items-center justify-between",
                children: [
                  e.jsxDEV("div", {
                    className: "flex items-center gap-2",
                    children: [
                      e.jsxDEV(j, { size: 16, className: "text-primary" }, void 0, !1),
                      e.jsxDEV("h3", { className: "font-heading text-sm text-foreground", children: "Boost Package" }, void 0, !1)
                    ]
                  }, void 0, !0),
                  e.jsxDEV(D, { variant: "secondary", className: "text-[10px] uppercase", children: [activeBoost.goal, " goal · ", activeBoost.status] }, void 0, !0)
                ]
              }, void 0, !0),
              e.jsxDEV("div", {
                className: "grid grid-cols-3 gap-2 text-center",
                children: [
                  e.jsxDEV("div", { className: "bg-muted/30 rounded-xl p-2", children: [e.jsxDEV("p", { className: "text-[9px] text-muted-foreground uppercase", children: "Followers" }, void 0, !1), e.jsxDEV("p", { className: "font-heading text-sm text-foreground", children: ["+", fmtNum(activeBoost.followers_gained)] }, void 0, !0)] }, void 0, !0),
                  e.jsxDEV("div", { className: "bg-muted/30 rounded-xl p-2", children: [e.jsxDEV("p", { className: "text-[9px] text-muted-foreground uppercase", children: "Views" }, void 0, !1), e.jsxDEV("p", { className: "font-heading text-sm text-foreground", children: ["+", fmtNum(activeBoost.views_gained)] }, void 0, !0)] }, void 0, !0),
                  e.jsxDEV("div", { className: "bg-muted/30 rounded-xl p-2", children: [e.jsxDEV("p", { className: "text-[9px] text-muted-foreground uppercase", children: "Engage" }, void 0, !1), e.jsxDEV("p", { className: "font-heading text-sm text-foreground", children: ["+", fmtNum(activeBoost.engagement_gained)] }, void 0, !0)] }, void 0, !0)
                ]
              }, void 0, !0),
              e.jsxDEV("div", {
                className: "space-y-1",
                children: [
                  e.jsxDEV("div", {
                    className: "flex items-center justify-between text-[10px] text-muted-foreground",
                    children: [
                      e.jsxDEV("span", { children: "Budget Consumed" }, void 0, !1),
                      e.jsxDEV("span", { children: [fmtNum(activeBoost.spent_coins), " / ", fmtNum(activeBoost.budget_coins), " coins"] }, void 0, !0)
                    ]
                  }, void 0, !0),
                  e.jsxDEV(ie, { value: activeBoost.spent_coins / Math.max(1, activeBoost.budget_coins) * 100, className: "h-1.5" }, void 0, !1)
                ]
              }, void 0, !0)
            ]
          }, void 0, !0) : e.jsxDEV("div", {
            className: "bg-card border border-border rounded-2xl p-4 flex items-center justify-between",
            children: [
              e.jsxDEV("div", {
                children: [
                  e.jsxDEV("p", { className: "text-xs font-semibold text-foreground", children: "Boost this content" }, void 0, !1),
                  e.jsxDEV("p", { className: "text-[10px] text-muted-foreground", children: "Increase reach, followers, and engagement." }, void 0, !1)
                ]
              }, void 0, !0),
              e.jsxDEV(y, { size: "sm", onClick: () => setBoostOpen(true), className: "text-xs gap-1.5", children: [e.jsxDEV(j, { size: 12 }, void 0, !1), " Launch Boost"] }, void 0, !1)
            ]
          }, void 0, !0)
        ]
      }, void 0, !0),

      boostOpen && e.jsxDEV(Q, {
        open: boostOpen,
        onOpenChange: (o) => { setBoostOpen(o); if (!o) loadData(true); },
        postId: post.id
      }, void 0, !1)
    ]
  }, void 0, !0);
};

export { PostAnalytics as default };
