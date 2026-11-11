import React, { useState, useEffect } from "react";

/**
 * EditProfileModal Component
 * Includes:
 * - display_name and handle editing
 * - 30-day cooldown lock state with remaining days countdown and lock icon
 * - Verification Revocation Warning modal if verified user attempts to change name/handle
 * - Backend RPC update_user_identity execution
 */
export default function EditProfileModal({
  isOpen,
  onClose,
  currentUser,
  supabaseClient,
  onProfileUpdated,
}) {
  const [displayName, setDisplayName] = useState("");
  const [handle, setHandle] = useState("");
  const [isVerified, setIsVerified] = useState(false);
  const [cooldownDays, setCooldownDays] = useState(0);
  const [isNameLocked, setIsNameLocked] = useState(false);
  const [isSaving, setIsSaving] = useState(false);
  const [showWarningModal, setShowWarningModal] = useState(false);
  const [errorMessage, setErrorMessage] = useState("");

  useEffect(() => {
    if (currentUser) {
      setDisplayName(currentUser.display_name || "");
      setHandle((currentUser.username || "").replace("@", ""));
      setIsVerified(Boolean(currentUser.is_verified));

      // Check cooldown from user metadata or RPC
      if (currentUser.name_last_changed_at) {
        const lastChanged = new Date(currentUser.name_last_changed_at).getTime();
        const diffDays = Math.floor((Date.now() - lastChanged) / (1000 * 60 * 60 * 24));
        const remaining = Math.max(0, 30 - diffDays);
        setCooldownDays(remaining);
        setIsNameLocked(remaining > 0);
      } else {
        setCooldownDays(0);
        setIsNameLocked(false);
      }
    }
  }, [currentUser, isOpen]);

  if (!isOpen) return null;

  const hasNameOrHandleChanged = () => {
    const cleanOrigName = (currentUser?.display_name || "").trim();
    const cleanOrigHandle = (currentUser?.username || "").trim().toLowerCase().replace("@", "");
    const cleanNewName = displayName.trim();
    const cleanNewHandle = handle.trim().toLowerCase().replace("@", "");

    return cleanOrigName !== cleanNewName || cleanOrigHandle !== cleanNewHandle;
  };

  const handleSaveClick = (e) => {
    e.preventDefault();
    setErrorMessage("");

    if (!displayName.trim()) {
      setErrorMessage("Display name cannot be empty.");
      return;
    }
    if (!handle.trim()) {
      setErrorMessage("Handle cannot be empty.");
      return;
    }

    if (!hasNameOrHandleChanged()) {
      onClose();
      return;
    }

    // If user is currently verified, prompt revocation warning modal
    if (isVerified) {
      setShowWarningModal(true);
      return;
    }

    // Otherwise, perform direct update
    executeProfileUpdate();
  };

  const executeProfileUpdate = async () => {
    if (!supabaseClient || !currentUser?.id) return;
    setIsSaving(true);
    setErrorMessage("");

    try {
      const { data, error } = await supabaseClient.rpc("update_user_identity", {
        p_user_id: currentUser.id,
        p_new_display_name: displayName.trim(),
        p_new_handle: handle.trim().toLowerCase().replace("@", ""),
      });

      if (error) throw error;

      if (!data.success) {
        setErrorMessage(data.error || "Failed to update profile.");
        setIsSaving(false);
        setShowWarningModal(false);
        return;
      }

      setShowWarningModal(false);
      setIsSaving(false);

      if (onProfileUpdated) {
        onProfileUpdated(data);
      }
      onClose();
    } catch (err) {
      console.error("Profile update error:", err);
      setErrorMessage(err.message || "An unexpected error occurred.");
      setIsSaving(false);
      setShowWarningModal(false);
    }
  };

  return (
    <div className="fixed inset-0 z-50 flex items-center justify-center p-4 bg-black/80 backdrop-blur-sm animate-fade-in font-sans">
      <div className="bg-[#1C1C20] border border-[#2D2D35] w-full max-w-md rounded-2xl p-6 shadow-2xl text-white relative">
        {/* Header */}
        <div className="flex items-center justify-between pb-3 border-b border-[#2D2D35]">
          <div className="flex items-center gap-2">
            <h2 className="text-lg font-bold">Edit Profile</h2>
            {isVerified && (
              <span className="px-2 py-0.5 bg-[#F4AE53]/15 text-[#F4AE53] border border-[#F4AE53]/30 rounded-full text-[10px] font-extrabold flex items-center gap-1">
                <span>VERIFIED</span>
              </span>
            )}
          </div>
          <button
            onClick={onClose}
            className="w-8 h-8 rounded-full bg-[#25252A] text-[#8A8A93] hover:text-white flex items-center justify-center transition-all"
          >
            ✕
          </button>
        </div>

        {/* 30-Day Cooldown Notice if Locked */}
        {isNameLocked && (
          <div className="mt-4 p-3 bg-[#F4AE53]/10 border border-[#F4AE53]/30 rounded-xl flex items-start gap-2.5">
            <svg className="w-5 h-5 text-[#F4AE53] shrink-0 mt-0.5" fill="none" viewBox="0 0 24 24" stroke="currentColor">
              <path strokeLinecap="round" strokeLinejoin="round" strokeWidth="2" d="M12 15v2m-6 4h12a2 2 0 002-2v-6a2 2 0 00-2-2H6a2 2 0 00-2 2v6a2 2 0 002 2zm10-10V7a4 4 0 00-8 0v4h8z" />
            </svg>
            <div>
              <p className="text-xs font-bold text-[#F4AE53]">Name Edits Cooldown Active</p>
              <p className="text-[11px] text-[#A1A1AA] mt-0.5">
                You recently changed your name. Edits are locked for <strong className="text-white">{cooldownDays} remaining days</strong> to prevent impersonation.
              </p>
            </div>
          </div>
        )}

        {/* Form */}
        <form onSubmit={handleSaveClick} className="mt-4 space-y-4">
          {/* Display Name Input */}
          <div>
            <label className="block text-xs font-bold text-[#8A8A93] uppercase tracking-wider mb-1">
              Display Name
            </label>
            <div className="relative">
              <input
                type="text"
                value={displayName}
                onChange={(e) => setDisplayName(e.target.value)}
                disabled={isNameLocked || isSaving}
                placeholder="Your Creator Name"
                className="w-full bg-[#121214] border border-[#2D2D35] focus:border-[#EF3154] text-white rounded-xl px-3.5 py-2.5 text-sm outline-none transition-all disabled:opacity-50 disabled:cursor-not-allowed"
              />
              {isNameLocked && (
                <span className="absolute right-3 top-3 text-[#F4AE53] text-xs">🔒</span>
              )}
            </div>
          </div>

          {/* Handle Input */}
          <div>
            <label className="block text-xs font-bold text-[#8A8A93] uppercase tracking-wider mb-1">
              Handle / Username
            </label>
            <div className="relative flex items-center">
              <span className="absolute left-3.5 text-[#71717A] text-sm">@</span>
              <input
                type="text"
                value={handle}
                onChange={(e) => setHandle(e.target.value.toLowerCase().replace(/[^a-z0-9_.]/g, ""))}
                disabled={isNameLocked || isSaving}
                placeholder="username"
                className="w-full bg-[#121214] border border-[#2D2D35] focus:border-[#EF3154] text-white rounded-xl pl-8 pr-3.5 py-2.5 text-sm outline-none transition-all disabled:opacity-50 disabled:cursor-not-allowed font-mono"
              />
              {isNameLocked && (
                <span className="absolute right-3 top-3 text-[#F4AE53] text-xs">🔒</span>
              )}
            </div>
          </div>

          {/* Error Notice */}
          {errorMessage && (
            <div className="p-2.5 bg-[#EF3154]/10 border border-[#EF3154]/30 rounded-xl text-xs text-[#EF3154]">
              {errorMessage}
            </div>
          )}

          {/* Action Buttons */}
          <div className="flex gap-2.5 pt-2">
            <button
              type="button"
              onClick={onClose}
              disabled={isSaving}
              className="flex-1 py-2.5 px-4 bg-[#25252A] hover:bg-[#323238] text-xs font-bold rounded-xl transition-all"
            >
              Cancel
            </button>
            <button
              type="submit"
              disabled={isNameLocked || isSaving}
              className="flex-1 py-2.5 px-4 bg-[#EF3154] hover:bg-[#d62042] text-white text-xs font-extrabold rounded-xl shadow-lg shadow-[#EF3154]/20 transition-all disabled:opacity-50 disabled:cursor-not-allowed"
            >
              {isSaving ? "Saving..." : "Save Changes"}
            </button>
          </div>
        </form>

        {/* BADGE REVOCATION WARNING MODAL */}
        {showWarningModal && (
          <div className="fixed inset-0 z-60 flex items-center justify-center p-4 bg-black/90 backdrop-blur-md animate-fade-in">
            <div className="bg-[#18181B] border border-[#EF3154]/50 max-w-sm w-full rounded-2xl p-5 shadow-2xl text-white text-center">
              <div className="w-12 h-12 rounded-full bg-[#EF3154]/20 border border-[#EF3154]/40 flex items-center justify-center text-[#EF3154] text-xl font-bold mx-auto mb-3">
                ⚠️
              </div>

              <h3 className="font-extrabold text-base text-white">
                Revoke Verified Badge?
              </h3>

              <p className="text-xs text-[#A1A1AA] mt-2 leading-relaxed">
                Changing your Display Name or Handle will <strong className="text-[#EF3154]">permanently remove your Verified Badge</strong> and lock name edits for <strong className="text-white">30 days</strong>.
              </p>

              <div className="mt-3 p-2 bg-[#25252A] rounded-xl text-[11px] text-[#F4AE53]">
                Your legal identity was confirmed via Paystack. Modifying your identity invalidates the verification.
              </div>

              <div className="mt-5 flex gap-2">
                <button
                  type="button"
                  onClick={() => setShowWarningModal(false)}
                  disabled={isSaving}
                  className="flex-1 py-2.5 bg-[#27272A] hover:bg-[#323238] rounded-xl text-xs font-bold text-white transition-all"
                >
                  Keep Badge
                </button>
                <button
                  type="button"
                  onClick={executeProfileUpdate}
                  disabled={isSaving}
                  className="flex-1 py-2.5 bg-[#EF3154] hover:bg-[#d62042] rounded-xl text-xs font-extrabold text-white transition-all shadow-md shadow-[#EF3154]/20"
                >
                  {isSaving ? "Updating..." : "Yes, Change Name"}
                </button>
              </div>
            </div>
          </div>
        )}
      </div>
    </div>
  );
}
