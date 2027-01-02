import React, { useCallback, useEffect, useMemo, useState } from "react";
import { Gift, Copy, Check, ShieldCheck, Trophy, Clock, BadgeCheck, Upload, ExternalLink } from "lucide-react";
import { supabase } from "@/integrations/supabase/client";
import { useToast } from "@/hooks/use-toast";

const REWARDS = [
  { rank: 1, amount: 18000 },
  { rank: 2, amount: 13000 },
  { rank: 3, amount: 9000 },
  { rank: 4, amount: 5000 },
  { rank: 5, amount: 5000 },
];

const money = (value) => "KSh " + Number(value || 0).toLocaleString("en-KE");

export default function InviteStatusCard({ userId, userEmail, isVerified: propIsVerified }) {
  const { toast } = useToast();
  const [dashboard, setDashboard] = useState(null);
  const [pricing, setPricing] = useState(null);
  const [profile, setProfile] = useState({});
  const [identity, setIdentity] = useState(null);
  const [order, setOrder] = useState(null);
  const [subscription, setSubscription] = useState(null);
  const [subscriptionPayments, setSubscriptionPayments] = useState([]);
  const [onboarding, setOnboarding] = useState(null);
  const [handleRequest, setHandleRequest] = useState(null);
  const [originalContent, setOriginalContent] = useState(false);
  const [watermarkFree, setWatermarkFree] = useState(false);
  const [aiGenerated, setAiGenerated] = useState(false);
  const [aiDetails, setAiDetails] = useState("");
  const [requestedHandle, setRequestedHandle] = useState("");
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState(false);
  const [copied, setCopied] = useState(false);
  const [showTop100, setShowTop100] = useState(false);
  const [phone, setPhone] = useState("");
  const [legalName, setLegalName] = useState("");
  const [dateOfBirth, setDateOfBirth] = useState("");
  const [documentType, setDocumentType] = useState("national_id");
  const [documentFile, setDocumentFile] = useState(null);
  const [message, setMessage] = useState("");

  const inviteUrl = useMemo(() => "https://banterlore.app/join?ref=" + encodeURIComponent(userId || ""), [userId]);

  const refresh = useCallback(async () => {
    if (!userId) { setLoading(false); return; }
    try {
      const { data: auth } = await supabase.auth.getUser();
      if (!auth?.user || auth.user.id !== userId) { setLoading(false); return; }
      const [d, p, pr, ia, ord, sub, badge, onb, handleReq, payments] = await Promise.all([
        supabase.rpc("invite_win_get_dashboard"),
        supabase.rpc("get_own_private_profile"),
        supabase.from("badge_pricing_settings").select("permanent_price_kes,monthly_price_kes,monthly_enabled").eq("id", true).maybeSingle(),
        supabase.from("badge_identity_applications").select("status,payment_name_match,submitted_at,reviewer_notes").eq("user_id", userId).order("submitted_at", { ascending: false }).limit(1),
        supabase.from("badge_purchase_orders").select("plan,status,amount_kes,created_at").eq("user_id", userId).order("created_at", { ascending: false }).limit(1),
        supabase.from("badge_subscriptions").select("status,current_period_end,renewal_channel,cancel_at_period_end").eq("user_id", userId).order("created_at", { ascending: false }).limit(1),
        supabase.from("verification_badges").select("entitlement_type,expires_at").eq("user_id", userId).limit(1).maybeSingle(),
        supabase.from("creator_onboarding_reviews").select("id,status,ends_at,original_content_declared,watermark_free_declared,ai_generated_content_declared,ai_content_details,reviewer_notes").eq("user_id",userId).order("created_at",{ascending:false}).limit(1),
        supabase.from("badge_handle_change_requests").select("status,current_handle,requested_handle,reviewer_notes,created_at").eq("user_id",userId).order("created_at",{ascending:false}).limit(1),
        supabase.from("badge_subscription_payments").select("amount_kes,currency,status,paid_at,paystack_reference").eq("user_id",userId).order("paid_at",{ascending:false}).limit(5),
      ]);
      if (d.data) setDashboard(d.data);
      if (p.data) { setProfile({ ...p.data, active_badge: badge.data || null }); setDateOfBirth(p.data.date_of_birth || ""); }
      if (pr.data) setPricing(pr.data);
      setIdentity(ia.data?.[0] || null);
      setOrder(ord.data?.[0] || null);
      setSubscription(sub.data?.[0] || null);
      setOnboarding(onb.data?.[0] || null);
      setHandleRequest(handleReq.data?.[0] || null);
      setSubscriptionPayments(payments.data || []);
      if (onb.data?.[0]) {
        setOriginalContent(!!onb.data[0].original_content_declared);
        setWatermarkFree(!!onb.data[0].watermark_free_declared);
        setAiGenerated(!!onb.data[0].ai_generated_content_declared);
        setAiDetails(onb.data[0].ai_content_details || "");
      }
    } catch (error) {
      console.error("Invite & Win refresh failed", error);
    } finally {
      setLoading(false);
    }
  }, [userId]);

  useEffect(() => {
    refresh();
    const timer = window.setInterval(refresh, 30000);
    const channel = supabase.channel("invite-win-leaderboard-" + userId)
      .on("postgres_changes", { event: "INSERT", schema: "public", table: "invite_win_leaderboard_events" }, () => refresh())
      .subscribe();
    return () => { window.clearInterval(timer); supabase.removeChannel(channel); };
  }, [refresh]);

  const copyInvite = async () => {
    if (dashboard?.campaign?.status !== "published") {
      setMessage("Invite links are available while this month's leaderboard is active.");
      return;
    }
    try {
      if (window.AndroidBridge?.copyToClipboard) window.AndroidBridge.copyToClipboard(inviteUrl);
      else await navigator.clipboard.writeText(inviteUrl);
      setCopied(true);
      toast({ title: "Invite link copied", description: "Share it with someone who has never had a BanterLore account." });
      window.setTimeout(() => setCopied(false), 1800);
    } catch {
      setMessage("Could not copy the invite link.");
    }
  };

  const checkout = async (plan, renewalChannel) => {
    if (busy) return;
    if (renewalChannel === "mpesa_manual" && !phone.trim()) {
      setMessage("Enter the Kenyan M-Pesa phone number for the STK prompt.");
      return;
    }
    if (!dateOfBirth) {
      setMessage("Enter your date of birth before starting verification checkout. Purchases are restricted to people aged 18 or older.");
      return;
    }
    const birth = new Date(dateOfBirth);
    const today = new Date();
    let age = today.getFullYear() - birth.getFullYear();
    if (today.getMonth() < birth.getMonth() || (today.getMonth() === birth.getMonth() && today.getDate() < birth.getDate())) age--;
    if (!Number.isFinite(birth.getTime()) || age < 18) {
      setMessage("Verification badge purchases are available only to people aged 18 or older.");
      return;
    }
    setBusy(true);
    setMessage("");
    try {
      const { data: dobResult, error: dobError } = await supabase.rpc("badge_update_own_date_of_birth", { p_date_of_birth: dateOfBirth });
      if (dobError) throw new Error(dobError.message || "Could not save your date of birth.");
      if (!dobResult?.success) throw new Error(dobResult?.error || "Could not save your date of birth.");
      const { data, error } = await supabase.functions.invoke("badge-checkout", {
        body: { plan, renewal_channel: renewalChannel, phone: phone.trim() },
      });
      if (error) throw error;
      if (!data?.success) throw new Error(data?.error || "Could not start checkout.");
      if (data.requires_action) {
        setMessage(data.display_text || "Check your phone and approve the M-Pesa STK prompt. Your badge updates after Paystack confirms payment.");
        window.setTimeout(refresh, 15000);
      } else if (data.authorization_url) {
        if (window.AndroidBridge?.openExternalBrowser) window.AndroidBridge.openExternalBrowser(data.authorization_url);
        else window.location.assign(data.authorization_url);
      } else {
        throw new Error("Paystack did not return a checkout instruction.");
      }
    } catch (error) {
      setMessage(error.message || "Checkout could not be started.");
    } finally {
      setBusy(false);
    }
  };

  const cancelAutoRenew = async () => {
    if (busy) return;
    setBusy(true);
    setMessage("");
    try {
      const { data, error } = await supabase.functions.invoke("badge-subscription-manage", { body: { action: "cancel" } });
      if (error) throw error;
      if (!data?.success) throw new Error(data?.error || "Could not cancel automatic renewal.");
      setMessage(data.message);
      await refresh();
    } catch (error) {
      setMessage(error.message || "Subscription cancellation failed.");
    } finally {
      setBusy(false);
    }
  };

  const submitOnboarding = async () => {
    if (busy) return;
    setBusy(true); setMessage("");
    try {
      const { data, error } = await supabase.rpc("creator_onboarding_update_progress", {
        p_original_content_declared: originalContent,
        p_watermark_free_declared: watermarkFree,
        p_ai_generated_content_declared: aiGenerated,
        p_ai_content_details: aiDetails,
        p_portfolio_post_ids: [],
        p_submit: true,
      });
      if (error) throw error;
      if (!data?.success) throw new Error(data?.error || "Onboarding update failed");
      setMessage("Creator Onboarding application submitted. The 30-day assessment period must finish before an administrator can complete the review.");
      await refresh();
    } catch (error) { setMessage(error.message || "Onboarding update failed."); }
    finally { setBusy(false); }
  };

  const requestHandleChange = async () => {
    if (busy) return;
    if (!requestedHandle.trim()) { setMessage("Enter the new handle you want reviewed."); return; }
    setBusy(true); setMessage("");
    try {
      const { data, error } = await supabase.rpc("badge_request_handle_change", { p_requested_handle: requestedHandle.trim() });
      if (error) throw error;
      if (!data?.success) throw new Error(data?.error || "Handle-change request failed");
      setMessage("Your supervised handle-change request has been submitted.");
      setRequestedHandle("");
      await refresh();
    } catch (error) { setMessage(error.message || "Handle-change request failed."); }
    finally { setBusy(false); }
  };

  const submitIdentity = async () => {
    if (busy) return;
    if (order?.status !== "paid_pending_identity") {
      setMessage("Complete a badge payment first, then submit your identity documents after payment confirmation.");
      return;
    }
    if (!legalName.trim() || !dateOfBirth || !documentFile) {
      setMessage("Enter your legal name and date of birth, then select an identity document.");
      return;
    }
    const birth = new Date(dateOfBirth);
    const today = new Date();
    let age = today.getFullYear() - birth.getFullYear();
    if (today.getMonth() < birth.getMonth() || (today.getMonth() === birth.getMonth() && today.getDate() < birth.getDate())) age--;
    if (age < 18) { setMessage("Verification is available only to people aged 18 or older."); return; }
    if (documentFile.size > 10 * 1024 * 1024) { setMessage("Identity document must be 10 MB or smaller."); return; }

    setBusy(true);
    setMessage("");
    try {
      const { data: dobResult, error: dobError } = await supabase.rpc("badge_update_own_date_of_birth", { p_date_of_birth: dateOfBirth });
      if (dobError) throw new Error(dobError.message || "Could not save your date of birth.");
      if (!dobResult?.success) throw new Error(dobResult?.error || "Could not save your date of birth.");

      const { data: signed, error: signError } = await supabase.functions.invoke("badge-identity-storage", {
        body: { action: "sign-upload", content_type: documentFile.type, size_bytes: documentFile.size },
      });
      if (signError) throw signError;
      if (!signed?.upload_url || !signed?.object_key) throw new Error("Could not prepare secure identity upload.");

      const upload = await fetch(signed.upload_url, {
        method: "PUT",
        headers: { "Content-Type": documentFile.type, "x-amz-meta-owner": userId },
        body: documentFile,
      });
      if (!upload.ok) throw new Error("Identity document upload failed.");

      const { data: submitted, error: submitError } = await supabase.functions.invoke("badge-identity-storage", {
        body: {
          action: "submit-application",
          object_key: signed.object_key,
          legal_name: legalName.trim(),
          date_of_birth: dateOfBirth,
          handle: profile.username || "",
          document_type: documentType,
        },
      });
      if (submitError) throw submitError;
      if (!submitted?.success) throw new Error(submitted?.error || "Identity application could not be submitted.");
      setMessage(submitted.payment_name_match
        ? "Identity application submitted. Your legal name matches your payment identity and is awaiting review."
        : "Identity application submitted. The review team will compare your document with your payment identity.");
      setDocumentFile(null);
      await refresh();
    } catch (error) {
      setMessage(error.message || "Identity application could not be submitted.");
    } finally {
      setBusy(false);
    }
  };

  if (loading) return <div className="rounded-2xl border border-border bg-card p-4 animate-pulse"><div className="h-4 w-1/2 rounded bg-muted mb-3" /><div className="h-8 w-full rounded bg-muted" /></div>;
  if (!dashboard && !profile.username) return null;

  const campaign = dashboard?.campaign;
  const referrals = Number(dashboard?.referral_count || 0);
  const leaderboard = Array.isArray(dashboard?.leaderboard) ? dashboard.leaderboard : [];
  const rewardRecipients = Array.isArray(dashboard?.reward_recipients) ? dashboard.reward_recipients : (Array.isArray(dashboard?.winners) ? dashboard.winners : []);
  const badge = profile.active_badge;
  const badgeIsActive = badge?.entitlement_type === "permanent" ||
    (badge?.entitlement_type === "monthly" && Number.isFinite(new Date(badge.expires_at).getTime()) && new Date(badge.expires_at).getTime() > Date.now());
  const subscriptionEndMs = subscription?.current_period_end ? new Date(subscription.current_period_end).getTime() : 0;
  const monthlyBlocksPermanent = badgeIsActive && badge?.entitlement_type === "monthly" ||
    ["pending", "past_due"].includes(subscription?.status) ||
    (["active", "cancelled"].includes(subscription?.status) && subscriptionEndMs > Date.now());
  const qualified = referrals >= 5;
  const daysLeft = campaign?.ends_at ? Math.max(0, Math.ceil((new Date(campaign.ends_at).getTime() - Date.now()) / 86400000)) : null;

  return (
    <div className="rounded-2xl border border-border bg-card p-4 shadow-sm space-y-4">
      <section className="space-y-3">
        <div className="flex items-center justify-between gap-2">
          <div className="flex items-center gap-2"><Gift className="h-5 w-5 text-primary" /><div><h3 className="font-bold text-sm">Invite & Win</h3><p className="text-xs text-muted-foreground">Monthly Top 5 referral-rewards leaderboard</p></div></div>
          <span className="rounded-full bg-primary/10 px-3 py-1 text-xs font-bold text-primary">{referrals}/5 referrals</span>
        </div>
        <div className="grid grid-cols-2 gap-2">
          <div className="rounded-xl bg-muted/50 p-3"><p className="text-[10px] text-muted-foreground">TOTAL MONTHLY REWARDS</p><p className="text-xl font-bold text-amber-500">KSh 50,000</p></div>
          <div className="rounded-xl bg-muted/50 p-3"><p className="text-[10px] text-muted-foreground">YOUR POSITION</p><p className="text-xl font-bold">{dashboard?.rank ? "#" + dashboard.rank : "—"}</p></div>
        </div>
        <div className="h-2.5 overflow-hidden rounded-full bg-muted"><div className="h-full rounded-full bg-gradient-to-r from-primary to-amber-500" style={{ width: Math.min(100, referrals / 5 * 100) + "%" }} /></div>
        <p className="text-xs text-muted-foreground">{!campaign || campaign.status === "draft" ? "This month's leaderboard opens when BanterLore publishes it." : campaign.status === "paused" ? "Monthly leaderboard paused by BanterLore" : (campaign.status === "completed" || daysLeft === 0 ? "This month has ended" : daysLeft + " days remaining this month")}</p>
        <p className="text-xs">{!campaign || campaign.status === "draft" ? "At least 5 counted invites will be required to qualify once this month's leaderboard opens." : qualified ? "You have met the 5 counted-invite minimum and qualified for the monthly leaderboard. The Top 5 by counted invites earn referral rewards." : (5 - referrals) + " more counted invites needed to reach the 5-invite minimum."}</p>
        <div className="flex items-center gap-2 rounded-xl border border-border bg-muted/30 p-2">
          <span className="min-w-0 flex-1 truncate font-mono text-[10px] text-muted-foreground">{inviteUrl}</span>
          <button onClick={copyInvite} disabled={campaign?.status !== "published"} className="inline-flex items-center gap-1 rounded-lg border border-border bg-background px-3 py-2 text-xs font-semibold disabled:opacity-40">{copied ? <Check className="h-3.5 w-3.5" /> : <Copy className="h-3.5 w-3.5" />}{copied ? "Copied" : "Copy"}</button>
        </div>
        <details className="rounded-xl border border-border p-3">
          <summary className="cursor-pointer text-xs font-semibold">Monthly Top 5 referral rewards and leaderboard</summary>
          <div className="mt-3 grid grid-cols-5 gap-1">
            {REWARDS.map((p) => <div key={p.rank} className="rounded-lg bg-muted p-2 text-center"><p className="text-[10px] text-muted-foreground">{p.rank}{p.rank===1?"st":p.rank===2?"nd":p.rank===3?"rd":"th"}</p><p className="text-[10px] font-bold">{money(p.amount)}</p></div>)}
          </div>
          <p className="my-3 text-[11px] leading-relaxed text-muted-foreground">A referral counts only after a first-time Play Store install passes Play Integrity and the new user registers on that same eligible device. Reinstalls, existing accounts, duplicate devices and self-referrals do not count. No first post is required. Creators qualify with at least 5 counted invites and are ranked only by counted invites. The Top 5 earn KSh 18,000, 13,000, 9,000, 5,000 and 5,000 by rank, credited to their monetization balance. If creators tie on counted invites, whoever reached that total first ranks higher, so exactly the Top 5 earn rewards.</p>
          <div className="mb-2 flex items-center justify-between"><h4 className="text-xs font-bold">Monthly leaderboard</h4><button onClick={() => setShowTop100((v) => !v)} className="text-xs text-primary">{showTop100 ? "Top 10" : "Top 100"}</button></div>
          <div className="space-y-2">{(showTop100 ? leaderboard : leaderboard.slice(0, 10)).map((entry, index) => <div key={entry.user_id || index} className="flex justify-between gap-2 border-b border-border pb-1 text-xs"><span className="truncate">{entry.rank || index + 1}. {entry.display_name || entry.username || "Creator"}</span><strong>{entry.referrals} referrals</strong></div>)}</div>
          {rewardRecipients.length > 0 && <div className="mt-3 space-y-1"><h4 className="text-xs font-bold">Top 5 referral rewards credited</h4>{rewardRecipients.map((recipient) => <p key={recipient.user_id} className="text-xs">#{recipient.rank} · {money(recipient.reward_kes ?? recipient.prize_kes)} · {recipient.payout_status}</p>)}</div>}
        </details>
      </section>

      <section className="space-y-3 border-t border-border pt-4">
        <div className="flex items-center justify-between gap-2"><div className="flex items-center gap-2"><BadgeCheck className="h-5 w-5 text-blue-500" /><div><h3 className="text-sm font-bold">Verification badge</h3><p className="text-xs text-muted-foreground">One identical badge for both plans</p></div></div><span className="text-[10px] font-bold">{badgeIsActive ? "VERIFIED" : "NOT VERIFIED"}</span></div>
        <p className="text-xs text-muted-foreground">{badgeIsActive && badge?.entitlement_type === "permanent" ? "Permanent verification active." : badgeIsActive && badge?.entitlement_type === "monthly" ? "Monthly verification active until " + new Date(badge.expires_at).toLocaleDateString() : "No active paid verification badge."}</p>
        {subscription?.renewal_channel === "card" && ["active","past_due"].includes(subscription?.status) && !subscription?.cancel_at_period_end && <button onClick={cancelAutoRenew} disabled={busy} className="w-full rounded-xl border border-border px-3 py-2 text-xs font-semibold">Cancel automatic monthly renewal</button>}
        {subscription?.cancel_at_period_end && <p className="text-xs text-muted-foreground">Automatic renewal is cancelled. Your badge remains active until the paid period ends.</p>}
        {subscription?.renewal_channel === "mpesa_manual" && subscription?.status === "active" && <p className="text-xs text-muted-foreground">M-Pesa renewal is manual; no automatic charge will be made.</p>}
        {badge?.entitlement_type === "monthly" && subscription?.status === "active" && subscription?.renewal_channel === "mpesa_manual" && subscription?.current_period_end && new Date(subscription.current_period_end).getTime() - Date.now() < 5 * 86400000 && <div className="space-y-2 rounded-xl border border-border p-3">
          <input value={phone} onChange={(e) => setPhone(e.target.value)} placeholder="M-Pesa phone (e.g. 0712345678)" inputMode="tel" className="w-full rounded-xl border border-border bg-background px-3 py-2 text-xs" />
          <button onClick={() => checkout("monthly", "mpesa_manual")} disabled={busy} className="w-full rounded-xl border border-border px-3 py-2 text-xs font-bold">Renew monthly badge with M-Pesa</button>
        </div>}
        {subscriptionPayments.length > 0 && <details className="rounded-xl border border-border p-3">
          <summary className="cursor-pointer text-xs font-semibold">Monthly payment history</summary>
          <div className="mt-2 space-y-2">{subscriptionPayments.map((payment) => <div key={payment.paystack_reference} className="flex justify-between text-xs"><span className="text-muted-foreground">{new Date(payment.paid_at).toLocaleDateString()}</span><strong>{money(payment.amount_kes)}</strong></div>)}</div>
        </details>}
        {identity && <p className="rounded-lg bg-muted/50 p-2 text-xs">Identity application: {identity.status.replaceAll("_", " ")} · {identity.payment_name_match ? "payment name matched" : "payment name review required"}</p>}
        {badge?.entitlement_type === "permanent" && onboarding && <div className="space-y-2 rounded-xl bg-muted/40 p-3">
          <div className="text-xs font-bold">30-day Creator Onboarding</div>
          <p className="text-[10px] text-muted-foreground">Status: {onboarding.status.replaceAll("_"," ")} · Ends {onboarding.ends_at ? new Date(onboarding.ends_at).toLocaleDateString() : "—"}</p>
          {["not_started","in_progress"].includes(onboarding.status) && <>
            <label className="flex items-center gap-2 text-xs"><input type="checkbox" checked={originalContent} onChange={(e)=>setOriginalContent(e.target.checked)} /> I confirm my submitted content is original.</label>
            <label className="flex items-center gap-2 text-xs"><input type="checkbox" checked={watermarkFree} onChange={(e)=>setWatermarkFree(e.target.checked)} /> I confirm submitted content is free of third-party watermarks.</label>
            <label className="flex items-center gap-2 text-xs"><input type="checkbox" checked={aiGenerated} onChange={(e)=>setAiGenerated(e.target.checked)} /> My submission includes AI-generated content (cannot be submitted for assessment).</label>
            {aiGenerated && <textarea value={aiDetails} onChange={(e)=>setAiDetails(e.target.value)} placeholder="Describe AI tools and content used" className="w-full rounded-xl border border-border bg-background p-2 text-xs" />}
            <button onClick={submitOnboarding} disabled={busy || aiGenerated || !originalContent || !watermarkFree} className="w-full rounded-xl border border-border px-3 py-2 text-xs font-bold">Submit Creator Onboarding for assessment</button>
          </>}
          {onboarding.status === "submitted" && <p className="text-xs text-muted-foreground">Submitted. Your administrator can complete the assessment after the 30-day onboarding period ends.</p>}
          {onboarding.reviewer_notes && <p className="text-[10px] text-muted-foreground">Reviewer notes: {onboarding.reviewer_notes}</p>}
        </div>}
        {badge?.entitlement_type === "permanent" && <div className="space-y-2 rounded-xl bg-muted/40 p-3">
          <div className="text-xs font-bold">Supervised handle change</div>
          {handleRequest?.status === "pending" ? <p className="text-xs text-amber-500">Request pending: @{handleRequest.requested_handle}</p> : <div className="flex gap-2"><input value={requestedHandle} onChange={(e)=>setRequestedHandle(e.target.value)} placeholder="New handle" className="min-w-0 flex-1 rounded-xl border border-border bg-background px-3 py-2 text-xs" /><button onClick={requestHandleChange} disabled={busy} className="rounded-xl border border-border px-3 py-2 text-xs font-bold">Request</button></div>}
          {handleRequest?.reviewer_notes && <p className="text-[10px] text-muted-foreground">Review notes: {handleRequest.reviewer_notes}</p>}
        </div>}
        {badge?.entitlement_type === "monthly" && <p className="text-[10px] text-muted-foreground">Your handle is locked while this monthly subscription remains active.</p>}

        {order?.status === "paid_pending_identity" && <p className="text-xs font-medium text-amber-500">Payment received. Submit your identity document to complete verification.</p>}
        {!badgeIsActive && <>
          <input value={phone} onChange={(e) => setPhone(e.target.value)} placeholder="M-Pesa phone (e.g. 0712345678)" inputMode="tel" className="w-full rounded-xl border border-border bg-background px-3 py-2 text-xs" />
          {monthlyBlocksPermanent && <p className="col-span-2 text-[10px] text-muted-foreground">Your monthly verification is still active or needs payment attention. Cancel card auto-renewal if applicable and wait until the paid period ends before buying permanent verification.</p>}
          <div className="grid grid-cols-2 gap-2">
            <button onClick={() => checkout("permanent", "card")} disabled={busy || monthlyBlocksPermanent} className="rounded-xl bg-primary px-3 py-2.5 text-xs font-bold text-primary-foreground">Permanent · Card · {money(pricing?.permanent_price_kes || 500)}</button>
            <button onClick={() => checkout("permanent", "mpesa_manual")} disabled={busy || monthlyBlocksPermanent} className="rounded-xl border border-border px-3 py-2.5 text-xs font-bold">Permanent · M-Pesa</button>
            <p className="col-span-2 text-[10px] text-muted-foreground">Only 500 permanent badges are available. Permanent purchase includes 30 days of Creator Onboarding.</p>
            {pricing?.monthly_enabled && pricing?.monthly_price_kes ? <>
              <button onClick={() => checkout("monthly", "card")} disabled={busy} className="rounded-xl border border-border px-3 py-2.5 text-xs font-bold">Monthly · {money(pricing.monthly_price_kes)} (auto-renew)</button>
              <button onClick={() => checkout("monthly", "mpesa_manual")} disabled={busy} className="rounded-xl border border-border px-3 py-2.5 text-xs font-bold">Monthly · M-Pesa manual</button>
            </> : <p className="col-span-2 text-[10px] text-muted-foreground">Monthly price will appear when configured.</p>}
          </div>
        </>}
        {!badgeIsActive && <div className="space-y-2 rounded-xl bg-muted/40 p-3">
          <h4 className="text-xs font-bold">Identity verification · 18+</h4>
          <p className="text-[11px] leading-relaxed text-muted-foreground">Upload a government-issued ID using private Cloudflare R2 storage. The legal name must match the payment identity. The badge activates only after an administrator reviews and approves the application.</p>
          <input value={legalName} onChange={(e) => setLegalName(e.target.value)} placeholder="Full legal name as shown on ID" className="w-full rounded-xl border border-border bg-background px-3 py-2 text-xs" />
          <label className="block text-[11px] text-muted-foreground">Date of birth</label>
          <input type="date" value={dateOfBirth} onChange={(e) => setDateOfBirth(e.target.value)} className="w-full rounded-xl border border-border bg-background px-3 py-2 text-xs" />
          <select value={documentType} onChange={(e) => setDocumentType(e.target.value)} className="w-full rounded-xl border border-border bg-background px-3 py-2 text-xs"><option value="national_id">National ID</option><option value="passport">Passport</option><option value="drivers_license">Driver’s licence</option></select>
          <input type="file" accept="image/jpeg,image/png,application/pdf" onChange={(e) => setDocumentFile(e.target.files?.[0] || null)} className="w-full text-xs" />
          {!order || order.status !== "paid_pending_identity" ? <p className="text-[11px] text-muted-foreground">Complete a badge payment and wait for Paystack confirmation before submitting identity documents.</p> : null}
          <button onClick={submitIdentity} disabled={busy || order?.status !== "paid_pending_identity"} className="w-full rounded-xl border border-border px-3 py-2 text-xs font-bold">{busy ? "Submitting securely…" : "Submit identity for review"}</button>
        </div>}
        {message && <p className="text-xs leading-relaxed text-amber-500">{message}</p>}
        <p className="text-[10px] leading-relaxed text-muted-foreground">Monthly subscribers have their handle locked while the subscription is active. Permanent badge holders use supervised handle-change assistance. Permanent purchase includes 30 days of Creator Onboarding with originality, watermark and AI-content declarations.</p>
      </section>
    </div>
  );
}
