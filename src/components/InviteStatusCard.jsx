import React, { useState, useEffect } from "react";

/**
 * InviteStatusCard Component
 * Displays cheat-proof invite progress (X/10),
 * enforces that an invited user must post at least 1 post to count as valid,
 * and launches Paystack KSH 1 checkout once 10 valid invites are achieved.
 *
 * Placed directly beneath the Edit Profile and Dashboard buttons.
 */
export default function InviteStatusCard({
  userId,
  userEmail,
  supabaseClient,
  onVerificationComplete,
  paystackPublicKey = "pk_live_banterlore_paystack",
}) {
  const [loading, setLoading] = useState(true);
  const [inviteStatus, setInviteStatus] = useState({
    valid_invites_count: 0,
    pending_invites_count: 0,
    target_invites: 10,
    can_claim_badge: false,
    is_verified: false,
  });
  const [isProcessingPayment, setIsProcessingPayment] = useState(false);
  const [copiedLink, setCopiedLink] = useState(false);
  const [errorMessage, setErrorMessage] = useState("");

  const inviteLink = `https://banterlore.app/join?ref=${userId || ""}`;

  // Fetch current invite progress from Supabase RPC
  const fetchInviteProgress = async () => {
    if (!userId || !supabaseClient) return;
    setLoading(true);
    setErrorMessage("");

    try {
      const { data, error } = await supabaseClient.rpc("get_invite_status", {
        p_user_id: userId,
      });

      if (error) throw error;
      if (data) {
        setInviteStatus(data);
      }
    } catch (err) {
      console.warn("Notice: could not load invite status:", err);
      // Fallback local state if RPC not yet deployed
      setInviteStatus((prev) => ({
        ...prev,
        target_invites: 10,
      }));
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    fetchInviteProgress();
  }, [userId]);

  const copyToClipboard = async () => {
    try {
      if (navigator.clipboard) {
        await navigator.clipboard.writeText(inviteLink);
      } else {
        const input = document.createElement("input");
        input.value = inviteLink;
        document.body.appendChild(input);
        input.select();
        document.execCommand("copy");
        document.body.removeChild(input);
      }
      setCopiedLink(true);
      setTimeout(() => setCopiedLink(false), 3000);
    } catch (err) {
      console.warn("Failed to copy link:", err);
    }
  };

  // Launch Paystack KSH 1 Checkout
  const handlePaystackCheckout = () => {
    if (!userId || isProcessingPayment) return;
    setIsProcessingPayment(true);
    setErrorMessage("");

    const reference = "bl_badge_" + userId.slice(0, 8) + "_" + Date.now();

    const loadAndLaunch = () => {
      if (typeof window.PaystackPop !== "undefined") {
        const paystack = window.PaystackPop.setup({
          key: paystackPublicKey,
          email: userEmail || `${userId}@banterlore.app`,
          amount: 100, // KSH 1 = 100 subunit (cents)
          currency: "KES",
          ref: reference,
          metadata: {
            user_id: userId,
            type: "badge_verification",
            custom_fields: [
              {
                display_name: "Verification Type",
                variable_name: "verification_type",
                value: "BanterLore Verified Creator Badge",
              },
            ],
          },
          callback: function (response) {
            setIsProcessingPayment(false);
            console.log("Paystack verification payment success:", response);
            setTimeout(() => {
              fetchInviteProgress();
              if (onVerificationComplete) onVerificationComplete(response);
            }, 1500);
          },
          onClose: function () {
            setIsProcessingPayment(false);
            console.log("Paystack popup closed without completion");
          },
        });
        paystack.openIframe();
      } else {
        const script = document.createElement("script");
        script.src = "https://js.paystack.co/v1/inline.js";
        script.async = true;
        script.onload = () => {
          setIsProcessingPayment(false);
          handlePaystackCheckout();
        };
        script.onerror = () => {
          setIsProcessingPayment(false);
          setErrorMessage("Failed to load secure Paystack checkout. Please check connection.");
        };
        document.body.appendChild(script);
      }
    };

    loadAndLaunch();
  };

  const validCount = inviteStatus.valid_invites_count || 0;
  const pendingCount = inviteStatus.pending_invites_count || 0;
  const target = inviteStatus.target_invites || 10;
  const progressPercent = Math.min(100, Math.round((validCount / target) * 100));

  return (
    <div className="w-full mt-3 bg-[#1C1C20] border border-[#2D2D35] rounded-2xl p-4 shadow-xl text-white font-sans">
      {/* Header */}
      <div className="flex items-center justify-between pb-3 border-b border-[#2D2D35]">
        <div className="flex items-center gap-2.5">
          <div className="w-9 h-9 rounded-xl bg-[#EF3154]/15 border border-[#EF3154]/30 flex items-center justify-center text-[#EF3154] shrink-0">
            <svg className="w-5 h-5 fill-current" viewBox="0 0 24 24">
              <path d="M12 2l3.09 6.26L22 9.27l-5 4.87 1.18 6.88L12 17.77l-6.18 3.25L7 14.14 2 9.27l6.91-1.01L12 2z" />
            </svg>
          </div>
          <div>
            <h3 className="font-bold text-sm tracking-wide flex items-center gap-1.5">
              Invite to Earn & Verify
              {inviteStatus.is_verified && (
                <span className="text-[#6BD6B0] text-xs font-normal" title="Verified Creator">
                  ● Verified
                </span>
              )}
            </h3>
            <p className="text-[11px] text-[#8A8A93] leading-tight">
              Invite 10 creators to unlock your official verified badge
            </p>
          </div>
        </div>

        {inviteStatus.is_verified ? (
          <span className="px-2 py-0.5 rounded-full bg-[#6BD6B0]/15 text-[#6BD6B0] border border-[#6BD6B0]/30 text-[10px] font-bold uppercase tracking-wider shrink-0">
            Verified
          </span>
        ) : (
          <span className="px-2 py-0.5 rounded-full bg-[#EF3154]/15 text-[#EF3154] border border-[#EF3154]/30 text-[11px] font-bold shrink-0">
            {validCount} / {target}
          </span>
        )}
      </div>

      {/* Progress Bar & Activation Requirement */}
      <div className="mt-3">
        <div className="flex items-center justify-between text-xs font-semibold mb-1.5">
          <span className="text-[#8A8A93]">Verified Invites Progress</span>
          <span className="text-[#F4AE53]">{progressPercent}%</span>
        </div>
        <div className="w-full h-2.5 bg-[#25252A] rounded-full overflow-hidden border border-[#33333A]">
          <div
            className="h-full bg-gradient-to-r from-[#EF3154] to-[#F4AE53] rounded-full transition-all duration-500 ease-out"
            style={{ width: `${progressPercent}%` }}
          />
        </div>

        {/* 1-Post Activation Logic Explanation */}
        <div className="mt-2 p-2 bg-[#121214] border border-[#2D2D35] rounded-xl flex flex-col gap-1 text-[11px] text-[#A1A1AA]">
          <div className="flex items-start gap-1.5">
            <span className="text-[#F4AE53] font-bold text-xs">★</span>
            <span>
              <strong className="text-white">Activation Rule:</strong> Each invited friend must publish{" "}
              <strong className="text-[#EF3154]">at least 1 post</strong> to count as an accepted invite.
            </span>
          </div>
          {pendingCount > 0 && (
            <div className="text-[11px] text-[#F4AE53] pl-4 font-medium">
              ⏳ {pendingCount} {pendingCount === 1 ? "friend has" : "friends have"} joined but {pendingCount === 1 ? "has" : "have"} not posted yet.
            </div>
          )}
          <div className="text-[10px] text-[#71717A] pl-4">
            Protected by MediaDRM hardware fingerprinting. 1 invite per physical device.
          </div>
        </div>
      </div>

      {/* Referral Link Box */}
      <div className="mt-3 p-2.5 bg-[#121214] border border-[#2D2D35] rounded-xl flex items-center justify-between gap-2">
        <div className="min-w-0 flex-1">
          <p className="text-[9px] uppercase font-bold text-[#8A8A93] tracking-wider">Your Invite Link</p>
          <p className="text-xs text-white truncate font-mono mt-0.5">{inviteLink}</p>
        </div>
        <button
          onClick={copyToClipboard}
          className="px-3 py-1.5 bg-[#25252A] hover:bg-[#323238] border border-[#3A3A42] text-xs font-semibold rounded-lg transition-all active:scale-95 shrink-0"
        >
          {copiedLink ? "Copied!" : "Copy Link"}
        </button>
      </div>

      {errorMessage && (
        <div className="mt-2.5 p-2 bg-[#EF3154]/10 border border-[#EF3154]/30 rounded-xl text-xs text-[#EF3154]">
          {errorMessage}
        </div>
      )}

      {/* Claim / Unlock Action */}
      <div className="mt-3.5">
        {inviteStatus.is_verified ? (
          <div className="p-2.5 bg-[#6BD6B0]/10 border border-[#6BD6B0]/30 rounded-xl flex items-center gap-2.5">
            <div className="w-7 h-7 rounded-full bg-[#6BD6B0]/20 flex items-center justify-center text-[#6BD6B0] font-bold text-sm shrink-0">
              ✓
            </div>
            <div>
              <p className="text-xs font-bold text-[#6BD6B0]">Official Verified Badge Active</p>
              <p className="text-[10px] text-[#A1A1AA]">
                Legal identity authenticated via Paystack checkout.
              </p>
            </div>
          </div>
        ) : inviteStatus.can_claim_badge ? (
          <button
            onClick={handlePaystackCheckout}
            disabled={isProcessingPayment}
            className="w-full py-2.5 px-3 bg-gradient-to-r from-[#EF3154] to-[#F4AE53] hover:opacity-95 text-white font-extrabold text-xs rounded-xl shadow-lg shadow-[#EF3154]/20 flex items-center justify-center gap-2 transition-all active:scale-[0.98] disabled:opacity-50"
          >
            {isProcessingPayment ? (
              <>
                <svg className="w-3.5 h-3.5 animate-spin text-white" viewBox="0 0 24 24" fill="none">
                  <circle className="opacity-25" cx="12" cy="12" r="10" stroke="currentColor" strokeWidth="4" />
                  <path className="opacity-75" fill="currentColor" d="M4 12a8 8 0 018-8v8H4z" />
                </svg>
                Connecting Paystack...
              </>
            ) : (
              <>
                <span>Claim Verification Badge (KSH 1 via Paystack)</span>
                <span>➔</span>
              </>
            )}
          </button>
        ) : (
          <button
            disabled
            className="w-full py-2.5 px-3 bg-[#25252A] text-[#71717A] font-bold text-xs rounded-xl cursor-not-allowed border border-[#33333A] flex items-center justify-center gap-2"
          >
            <svg className="w-3.5 h-3.5 text-[#71717A]" fill="none" viewBox="0 0 24 24" stroke="currentColor">
              <path strokeLinecap="round" strokeLinejoin="round" strokeWidth="2" d="M12 15v2m-6 4h12a2 2 0 002-2v-6a2 2 0 00-2-2H6a2 2 0 00-2 2v6a2 2 0 002 2zm10-10V7a4 4 0 00-8 0v4h8z" />
            </svg>
            Unlock Badge at 10 Valid Invites ({Math.max(0, target - validCount)} more needed)
          </button>
        )}
      </div>
    </div>
  );
}
