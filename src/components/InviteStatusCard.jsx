import React, { useState, useEffect } from "react";
import { Gift, CheckCircle2, Copy, Check, ShieldCheck, ExternalLink, Lock, Sparkles, Clock } from "lucide-react";
import { supabase } from "@/integrations/supabase/client";
import { useToast } from "@/hooks/use-toast";

const PAYSTACK_PUBLIC_KEY = "pk_live_f89823f669e46a78ea330a113f3807530666060c";

const COUNTRY_TO_PAYSTACK: Record<string, { currency: string; ratePerKsh: number; symbol: string }> = {
  KE: { currency: "KES", ratePerKsh: 1.0, symbol: "KSh" },
  NG: { currency: "NGN", ratePerKsh: 12.4, symbol: "₦" },
  GH: { currency: "GHS", ratePerKsh: 0.12, symbol: "GH₵" },
  ZA: { currency: "ZAR", ratePerKsh: 0.14, symbol: "R" },
  DEFAULT: { currency: "KES", ratePerKsh: 1.0, symbol: "KSh" },
};

const DISPLAY_RATE_MAP: Record<string, { symbol: string; ratePerKsh: number }> = {
  KES: { symbol: "KSh", ratePerKsh: 1.0 },
  NGN: { symbol: "₦", ratePerKsh: 12.4 },
  GHS: { symbol: "GH₵", ratePerKsh: 0.12 },
  ZAR: { symbol: "R", ratePerKsh: 0.14 },
  UGX: { symbol: "USh", ratePerKsh: 28.6 },
  TZS: { symbol: "TSh", ratePerKsh: 20.8 },
  RWF: { symbol: "RF", ratePerKsh: 10.6 },
  USD: { symbol: "$", ratePerKsh: 0.00775 },
  GBP: { symbol: "£", ratePerKsh: 0.0061 },
  EUR: { symbol: "€", ratePerKsh: 0.00715 },
  CAD: { symbol: "C$", ratePerKsh: 0.0108 },
  AUD: { symbol: "A$", ratePerKsh: 0.0118 },
  INR: { symbol: "₹", ratePerKsh: 0.655 },
};

function loadPaystackInline(): Promise<any> {
  return new Promise((resolve, reject) => {
    if (typeof window !== "undefined" && (window as any).PaystackPop) {
      resolve((window as any).PaystackPop);
      return;
    }
    const existing = document.querySelector('script[src*="js.paystack.co/v1/inline.js"]') as HTMLScriptElement | null;
    if (existing) {
      existing.addEventListener("load", () => resolve((window as any).PaystackPop));
      existing.addEventListener("error", () => reject(new Error("Unable to load Paystack")));
      return;
    }
    const s = document.createElement("script");
    s.src = "https://js.paystack.co/v1/inline.js";
    s.async = true;
    s.onload = () => resolve((window as any).PaystackPop);
    s.onerror = () => reject(new Error("Unable to load Paystack checkout"));
    document.head.appendChild(s);
  });
}

export default function InviteStatusCard({ userId, userEmail, isVerified: propIsVerified }: any) {
  const { toast } = useToast();
  const [status, setStatus] = useState<any>({
    valid_invites_count: 0,
    pending_invites_count: 0,
    target_invites: 10,
    can_claim_badge: false,
    is_verified: propIsVerified || false,
    cooldown_remaining_days: 0,
    is_name_locked: false,
  });
  const [loading, setLoading] = useState(true);
  const [copied, setCopied] = useState(false);
  const [paying, setPaying] = useState(false);
  const [legalNameInput, setLegalNameInput] = useState("");
  const [payCountry, setPayCountry] = useState("GLOBAL");

  const inviteUrl = `https://banterlore.app/join?ref=${userId}`;

  const fetchInviteStatus = async () => {
    if (!userId) return;
    try {
      let { data, error } = await (supabase as any).rpc("get_invite_status", { p_user_id: userId });
      if (error) {
        const alt = await (supabase as any).rpc("get_user_invite_progress", { p_user_id: userId });
        if (!alt.error) data = alt.data;
      }
      if (data) {
        setStatus({
          valid_invites_count: Number(data.valid_invites_count || 0),
          pending_invites_count: Number(data.pending_invites_count || 0),
          target_invites: Number(data.target_invites || 10),
          can_claim_badge: Boolean(data.can_claim_badge),
          is_verified: Boolean(data.is_verified || propIsVerified),
          cooldown_remaining_days: Number(data.cooldown_remaining_days || 0),
          is_name_locked: Boolean(data.is_name_locked),
        });
      }
    } catch (err) {
      console.error("Failed to fetch invite status:", err);
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    fetchInviteStatus();
    if (!userId) return;
    const channel = (supabase as any)
      .channel(`invites_${userId}`)
      .on(
        "postgres_changes",
        { event: "*", schema: "public", table: "invites", filter: `inviter_id=eq.${userId}` },
        () => fetchInviteStatus()
      )
      .subscribe();
    return () => {
      (supabase as any).removeChannel(channel);
    };
  }, [userId]);

  const handleCopyInvite = () => {
    try {
      if ((window as any).AndroidBridge?.copyToClipboard) {
        (window as any).AndroidBridge.copyToClipboard(inviteUrl);
      } else {
        navigator.clipboard.writeText(inviteUrl);
      }
    } catch (_) {}
    setCopied(true);
    toast({ title: "Invite link copied!", description: "Share with friends on another device to earn your Verification Badge." });
    setTimeout(() => setCopied(false), 2500);
  };

  const handleClaimVerification = async () => {
    setPaying(true);
    try {
      const PaystackPop = await loadPaystackInline();
      const targetCfg = COUNTRY_TO_PAYSTACK[payCountry] || COUNTRY_TO_PAYSTACK.DEFAULT;
      const amountSubunit = Math.max(
        targetCfg.currency === "KES" ? 100 : targetCfg.currency === "NGN" ? 1300 : targetCfg.currency === "GHS" ? 12 : 14,
        Math.round(targetCfg.ratePerKsh * 100)
      );

      const handler = PaystackPop.setup({
        key: PAYSTACK_PUBLIC_KEY,
        email: userEmail || `${userId}@banterlore.app`,
        amount: amountSubunit,
        currency: targetCfg.currency,
        channels: ["card", "mobile_money", "bank", "ussd", "qr", "bank_transfer", "eft"],
        metadata: {
          user_id: userId,
          type: "badge_verification",
          source: "invite_progress_bar",
          legal_name: legalNameInput.trim() || undefined,
          expected_ksh: 1,
        },
        callback: async (response: any) => {
          try {
            const verifyRes = await (supabase as any).functions.invoke("paystack-badge-webhook", {
              body: {
                action: "verify_reference",
                reference: response.reference,
                user_id: userId,
                full_name: legalNameInput.trim() || undefined,
              },
            });
            const verifiedName = verifyRes?.data?.verified_name || legalNameInput.trim();
            if (!verifyRes?.data?.success && verifiedName) {
              await (supabase as any).rpc("apply_verified_identity", {
                p_user_id: userId,
                p_legal_name: verifiedName,
                p_paystack_reference: response.reference,
                p_customer_code: null,
                p_raw_payload: response,
              });
            }
            window.dispatchEvent(
              new CustomEvent("banterlore-profile-cache-updated", {
                detail: { profile: { user_id: userId, is_verified: true, ...(verifiedName ? { display_name: verifiedName } : {}) } },
              })
            );
            toast({ title: "Verified!", description: "Your Verification Badge is now active." });
            fetchInviteStatus();
          } catch (e: any) {
            toast({ title: "Verification updating", description: e.message || "Payment received; syncing badge.", variant: "default" });
          } finally {
            setPaying(false);
          }
        },
        onClose: () => setPaying(false),
      });
      handler.openIframe();
    } catch (err: any) {
      setPaying(false);
      toast({ title: "Checkout Error", description: err.message || "Could not launch Paystack checkout.", variant: "destructive" });
    }
  };

  if (loading) {
    return (
      <div className="bg-card border border-border rounded-2xl p-4 animate-pulse">
        <div className="h-4 w-1/2 bg-muted rounded mb-3" />
        <div className="h-8 w-full bg-muted rounded" />
      </div>
    );
  }

  const valid = status.valid_invites_count || 0;
  const pending = status.pending_invites_count || 0;
  const target = status.target_invites || 10;
  const progressPercent = Math.min(100, Math.round((valid / target) * 100));

  return (
    <div className="bg-card border border-border rounded-2xl p-4 shadow-sm space-y-3">
      <div className="flex items-center justify-between">
        <div className="flex items-center gap-2">
          <div className="p-2 rounded-xl bg-primary/10 text-primary">
            {status.is_verified ? <ShieldCheck className="w-5 h-5 text-blue-500" /> : <Gift className="w-5 h-5" />}
          </div>
          <div>
            <h3 className="font-bold text-sm text-foreground flex items-center gap-1.5">
              {status.is_verified ? "Verified Identity Active" : "Invite 10 Friends & Win"}
            </h3>
            <p className="text-xs text-muted-foreground">
              {status.is_verified
                ? "Your official Verification Badge is active"
                : `${valid} of ${target} valid referrals (${target - valid} left for badge)`}
            </p>
          </div>
        </div>
        <span className="text-xs font-bold text-primary bg-primary/10 px-2.5 py-1 rounded-full">
          {valid}/{target}
        </span>
      </div>

      {!status.is_verified && (
        <>
          <div className="w-full h-2.5 bg-muted rounded-full overflow-hidden">
            <div
              className="h-full bg-gradient-to-r from-primary to-amber-500 rounded-full transition-all duration-500"
              style={{ width: `${Math.max(4, progressPercent)}%` }}
            />
          </div>
          {pending > 0 && (
            <p className="text-[11px] text-amber-500 flex items-center gap-1 font-medium">
              <Clock className="w-3.5 h-3.5" /> {pending} invited friend(s) joined — awaiting their first post.
            </p>
          )}
        </>
      )}

      <div className="bg-muted/50 border border-border rounded-xl p-2.5 flex items-center justify-between gap-2">
        <div className="truncate text-xs text-muted-foreground font-mono flex-1">{inviteUrl}</div>
        <button
          onClick={handleCopyInvite}
          className="px-3 py-1.5 bg-background border border-border hover:bg-muted text-xs font-semibold rounded-lg flex items-center gap-1.5"
        >
          {copied ? <Check className="w-3.5 h-3.5 text-emerald-500" /> : <Copy className="w-3.5 h-3.5" />}
          {copied ? "Copied" : "Copy"}
        </button>
      </div>

      {status.can_claim_badge && !status.is_verified && (
        <div className="space-y-2 pt-1">
          <input
            type="text"
            value={legalNameInput}
            onChange={(e) => setLegalNameInput(e.target.value)}
            placeholder="Legal Full Name (for Verification Badge)"
            className="w-full px-3 py-2 text-xs rounded-xl border border-border bg-background text-foreground"
          />
          <select
            value={payCountry}
            onChange={(e) => setPayCountry(e.target.value)}
            className="w-full px-3 py-2 text-xs rounded-xl border border-border bg-background text-foreground"
          >
            <option value="GLOBAL">All Countries — International Card / Global (≈ KSh 1)</option>
            <option value="KE">Kenya — M-Pesa / Card (KSh 1)</option>
            <option value="NG">Nigeria — NGN Card / Transfer (≈ ₦13 / KSh 1)</option>
            <option value="GH">Ghana — GHS Mobile Money / Card (≈ GH₵0.12 / KSh 1)</option>
            <option value="ZA">South Africa — ZAR Card / EFT (≈ R0.14 / KSh 1)</option>
          </select>
          <button
            onClick={handleClaimVerification}
            disabled={paying}
            className="w-full py-2.5 bg-gradient-to-r from-primary to-amber-500 text-white font-bold text-xs rounded-xl flex items-center justify-center gap-2 shadow-md"
          >
            <Sparkles className="w-4 h-4" />
            {paying ? "Connecting to Paystack..." : "Claim Verification Badge (KSh 1 Worldwide)"}
            <ExternalLink className="w-3.5 h-3.5" />
          </button>
        </div>
      )}
    </div>
  );
}
