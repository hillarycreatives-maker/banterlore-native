const MAX_MUSIC_CLIP_SECONDS = 30;

/**
 * Validate a requested music segment against both the catalog-approved range
 * and the underlying track duration. Inputs are seconds, as stored by sounds.
 */
export function isMusicClipWithinCatalogBounds(start, end, allowedStart, allowedEnd, trackDuration) {
  const values = [start, end, allowedStart, allowedEnd, trackDuration];
  if (!values.every(Number.isFinite)) return false;
  if (allowedStart < 0 || allowedEnd <= allowedStart || trackDuration <= 0) return false;
  if (allowedEnd > trackDuration) return false;
  if (start < allowedStart || end > allowedEnd) return false;
  return start >= 0 && end > start && end - start <= MAX_MUSIC_CLIP_SECONDS && end <= trackDuration;
}
