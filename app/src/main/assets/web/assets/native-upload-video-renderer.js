(function () {
  "use strict";

  if (window.__banterLoreRenderVideoOverlays) return;

  function roundedRect(ctx, x, y, width, height, radius) {
    const r = Math.max(0, Math.min(radius, height / 2, width / 2));
    ctx.beginPath();
    ctx.moveTo(x + r, y);
    ctx.arcTo(x + width, y, x + width, y + height, r);
    ctx.arcTo(x + width, y + height, x, y + height, r);
    ctx.arcTo(x, y + height, x, y, r);
    ctx.arcTo(x, y, x + width, y, r);
    ctx.closePath();
  }

  function backgroundFor(ctx, style, x, y, width, height) {
    if (style === "primary") return "#e30613";
    if (style === "light") return "rgba(255,255,255,.94)";
    if (style === "gradient" || style === "neon" || style === "midnight") {
      const g = ctx.createLinearGradient(x, y, x + width, y);
      if (style === "gradient") {
        g.addColorStop(0, "#9333ea");
        g.addColorStop(.5, "#db2777");
        g.addColorStop(1, "#e11d48");
      } else if (style === "neon") {
        g.addColorStop(0, "#06b6d4");
        g.addColorStop(.5, "#10b981");
        g.addColorStop(1, "#84cc16");
      } else {
        g.addColorStop(0, "#020617");
        g.addColorStop(.5, "#1e1b4b");
        g.addColorStop(1, "#1e3a8a");
      }
      return g;
    }
    if (style === "outline") return "rgba(0,0,0,.9)";
    if (style === "transparent") return null;
    return "rgba(0,0,0,.78)";
  }

  function drawText(ctx, item, width, height) {
    const text = String(item.text || "").trim();
    if (!text) return;
    const x = (Number(item.leftPercent ?? 50) / 100) * width;
    const y = (Number(item.topPercent ?? 50) / 100) * height;
    const scale = item.size === "lg" ? .055 : item.size === "sm" ? .035 : .045;
    const fontSize = Math.max(18, Math.round(width * scale));
    const padX = fontSize * .7;
    const padY = fontSize * .45;
    const lineHeight = fontSize * 1.2;
    const maxTextWidth = width * .82;
    ctx.save();
    ctx.font = "700 " + fontSize + "px sans-serif";
    ctx.textAlign = "center";
    ctx.textBaseline = "middle";

    const lines = [];
    String(text).split(/\n/).forEach(paragraph => {
      const words = paragraph.split(/\s+/).filter(Boolean);
      let line = "";
      words.forEach(word => {
        const candidate = line ? line + " " + word : word;
        if (line && ctx.measureText(candidate).width > maxTextWidth) {
          lines.push(line);
          line = word;
        } else {
          line = candidate;
        }
      });
      if (line) lines.push(line);
    });
    if (!lines.length) { ctx.restore(); return; }

    const visibleLines = lines.slice(0, 8);
    if (lines.length > 8) visibleLines[7] = visibleLines[7].replace(/[.…]*$/, "…");
    const widestLine = Math.min(maxTextWidth, Math.max(...visibleLines.map(line => ctx.measureText(line).width)));
    const boxWidth = widestLine + padX * 2;
    const boxHeight = lineHeight * visibleLines.length + padY * 2;
    const left = x - boxWidth / 2;
    const top = y - boxHeight / 2;
    const fill = backgroundFor(ctx, item.bgStyle || "dark", left, top, boxWidth, boxHeight);
    if (fill) {
      ctx.fillStyle = fill;
      roundedRect(ctx, left, top, boxWidth, boxHeight, Math.min(16, boxHeight / 3));
      ctx.fill();
    }
    if (item.bgStyle === "outline") {
      ctx.strokeStyle = "#fff";
      ctx.lineWidth = Math.max(2, fontSize * .08);
      roundedRect(ctx, left, top, boxWidth, boxHeight, Math.min(16, boxHeight / 3));
      ctx.stroke();
    }
    ctx.fillStyle = item.bgStyle === "light" && item.color === "#ffffff"
      ? "#000000" : (item.color || "#ffffff");
    if (item.bgStyle === "transparent") {
      ctx.shadowColor = "rgba(0,0,0,.95)";
      ctx.shadowBlur = 8;
    }
    visibleLines.forEach((line, index) => {
      ctx.fillText(line, x, y + (index - (visibleLines.length - 1) / 2) * lineHeight, maxTextWidth);
    });
    ctx.restore();
  }
  function drawSticker(ctx, item, width, height) {
    const label = String(item.label || item.iconName || "★").trim();
    if (!label) return;
    const x = (Number(item.leftPercent ?? 50) / 100) * width;
    const y = (Number(item.topPercent ?? 50) / 100) * height;
    const fontSize = Math.max(24, Math.round(width * .065));
    ctx.save();
    ctx.font = "700 " + fontSize + "px sans-serif";
    ctx.textAlign = "center";
    ctx.textBaseline = "middle";
    const boxWidth = ctx.measureText(label).width + fontSize * .9;
    const boxHeight = fontSize * 1.55;
    ctx.fillStyle = "rgba(0,0,0,.68)";
    roundedRect(ctx, x - boxWidth / 2, y - boxHeight / 2, boxWidth, boxHeight, boxHeight / 3);
    ctx.fill();
    ctx.fillStyle = "#fff";
    ctx.shadowColor = "rgba(0,0,0,.8)";
    ctx.shadowBlur = 6;
    ctx.fillText(label, x, y);
    ctx.restore();
  }

  function supportedRecorderType() {
    if (typeof MediaRecorder === "undefined") return "";
    if (typeof MediaRecorder.isTypeSupported !== "function") return "video/webm";
    const types = [
      "video/mp4;codecs=avc1.42E01E,mp4a.40.2",
      "video/mp4",
      "video/webm;codecs=vp8,opus",
      "video/webm;codecs=vp9,opus",
      "video/webm"
    ];
    for (const type of types) {
      try {
        if (MediaRecorder.isTypeSupported(type)) return type;
      } catch (_) {}
    }
    return "";
  }

  window.__banterLoreRenderVideoOverlays = async function (options) {
    const file = options && options.file;
    const textOverlays = Array.isArray(options && options.textOverlays) ? options.textOverlays : [];
    const stickerOverlays = Array.isArray(options && options.stickerOverlays) ? options.stickerOverlays : [];
    const musicUrl = typeof (options && options.musicUrl) === "string" ? options.musicUrl.trim() : "";
    const musicStartSeconds = Math.max(0, Number(options && options.musicStartSeconds) || 0);
    const musicEndSeconds = Math.max(0, Number(options && options.musicEndSeconds) || 30);
    const videoStartSeconds = Math.max(0, Number(options && options.videoStartSeconds) || 0);
    const videoEndSeconds = Math.max(0, Number(options && options.videoEndSeconds) || 0);
    if (!(file instanceof Blob)) throw new Error("The selected video could not be prepared for editing.");
    if (musicUrl && (musicEndSeconds <= musicStartSeconds || musicEndSeconds - musicStartSeconds > 30)) {
      throw new Error("The selected soundtrack must use its approved clip of 30 seconds or less.");
    }
    if (!textOverlays.length && !stickerOverlays.length && !musicUrl) return file;

    const mimeType = supportedRecorderType();
    if (!mimeType || !HTMLCanvasElement.prototype.captureStream) {
      throw new Error("This device cannot render the edited video. Please update Android System WebView and try again.");
    }

    const sourceUrl = URL.createObjectURL(file);
    const video = document.createElement("video");
    video.preload = "auto";
    video.playsInline = true;
    video.muted = false;
    video.volume = 1;
    video.loop = false;
    video.src = sourceUrl;

    let audioContext = null;
    let audioContextResumePromise = null;
    let musicAudio = null;
    let musicLoopHandler = null;
    let originalAudioGain = null;
    let renderStream = null;
    let animationFrame = 0;
    let recorder = null;

    // Prime Web Audio synchronously while the publish button's user activation is
    // still available. Waiting for video/music metadata first can leave Android
    // WebView's AudioContext suspended and cause an otherwise valid render to fail.
    const AudioContextCtor = window.AudioContext || window.webkitAudioContext;
    if (AudioContextCtor) {
      try {
        audioContext = new AudioContextCtor();
        audioContextResumePromise = audioContext.resume();
      } catch (_) {
        audioContext = null;
        audioContextResumePromise = null;
      }
    }

    try {
      await new Promise((resolve, reject) => {
        video.onloadeddata = resolve;
        video.onerror = () => reject(new Error("The selected video could not be decoded for editing."));
        video.load();
      });

      const sourceDuration = Number.isFinite(video.duration) && video.duration > 0 ? video.duration : 0;
      if (sourceDuration > 0 && videoStartSeconds >= sourceDuration) throw new Error("The selected video trim range is invalid.");
      if (videoEndSeconds > 0 && videoEndSeconds <= videoStartSeconds) throw new Error("The selected video trim range is invalid.");
      const clipStart = Math.max(0, Math.min(videoStartSeconds, sourceDuration > 0 ? Math.max(0, sourceDuration - 0.1) : videoStartSeconds));
      const requestedVideoEnd = videoEndSeconds > 0 ? videoEndSeconds : sourceDuration;
      const clipEnd = sourceDuration > 0 ? Math.min(sourceDuration, requestedVideoEnd || sourceDuration) : requestedVideoEnd;
      if (clipEnd > 0 && clipEnd <= clipStart) throw new Error("The selected video trim range is invalid.");
      if (clipStart > 0) {
        await new Promise((resolve, reject) => {
          const onSeeked = () => { video.removeEventListener("error", onSeekError); resolve(); };
          const onSeekError = () => { video.removeEventListener("seeked", onSeeked); reject(new Error("The selected video trim position could not be loaded.")); };
          video.addEventListener("seeked", onSeeked, { once: true });
          video.addEventListener("error", onSeekError, { once: true });
          video.currentTime = clipStart;
        });
      }

      const sourceWidth = video.videoWidth || 720;
      const sourceHeight = video.videoHeight || 1280;
      const scale = Math.min(1, 1280 / Math.max(sourceWidth, sourceHeight));
      const canvas = document.createElement("canvas");
      canvas.width = Math.max(2, Math.round(sourceWidth * scale));
      canvas.height = Math.max(2, Math.round(sourceHeight * scale));
      const ctx = canvas.getContext("2d", { alpha: false });
      if (!ctx) throw new Error("Could not prepare the video editing surface.");

      renderStream = canvas.captureStream(30);
      if (audioContext) {
        try {
          if (audioContext.state !== "running") {
            await (audioContextResumePromise || audioContext.resume());
          }
          const destination = audioContext.createMediaStreamDestination();
          const mixCompressor = audioContext.createDynamicsCompressor();
          mixCompressor.threshold.value = -8;
          mixCompressor.knee.value = 8;
          mixCompressor.ratio.value = 4;
          mixCompressor.attack.value = 0.003;
          mixCompressor.release.value = 0.25;
          mixCompressor.connect(destination);
          const source = audioContext.createMediaElementSource(video);
          const originalGain = audioContext.createGain();
          originalAudioGain = originalGain;
          originalGain.gain.value = musicUrl ? 0.72 : 1;
          source.connect(originalGain);
          originalGain.connect(mixCompressor);

          if (musicUrl) {
            musicAudio = document.createElement("audio");
            musicAudio.preload = "auto";
            musicAudio.crossOrigin = "anonymous";
            musicAudio.loop = false;
            musicAudio.src = musicUrl;
            await new Promise((resolve, reject) => {
              musicAudio.oncanplay = resolve;
              musicAudio.onerror = () => reject(new Error("The selected music track could not be loaded for the video."));
              musicAudio.load();
            });
            const trackDuration = Number.isFinite(musicAudio.duration) ? musicAudio.duration : musicEndSeconds;
            const clipStart = Math.max(0, Math.min(musicStartSeconds, Math.max(0, trackDuration - 0.1)));
            const requestedEnd = musicEndSeconds > clipStart ? musicEndSeconds : Math.min(trackDuration, clipStart + 30);
            const clipEnd = Math.min(trackDuration, requestedEnd);
            if (clipEnd <= clipStart) throw new Error("The approved music clip range is invalid.");
            musicAudio.currentTime = clipStart;
            const restoreOriginalAudio = () => {
              if (originalAudioGain && audioContext && audioContext.state !== "closed") {
                originalAudioGain.gain.setTargetAtTime(1, audioContext.currentTime, 0.18);
              }
            };
            musicLoopHandler = () => {
              if (musicAudio && musicAudio.currentTime >= clipEnd - 0.04) {
                musicAudio.pause();
                restoreOriginalAudio();
              }
            };
            musicAudio.addEventListener("timeupdate", musicLoopHandler);
            musicAudio.addEventListener("ended", restoreOriginalAudio, { once: true });
            const musicSource = audioContext.createMediaElementSource(musicAudio);
            const musicGain = audioContext.createGain();
            musicGain.gain.value = 0.32;
            musicSource.connect(musicGain);
            musicGain.connect(mixCompressor);
          }

          destination.stream.getAudioTracks().forEach(track => renderStream.addTrack(track));
        } catch (audioError) {
          try { audioContext && await audioContext.close(); } catch (_) {}
          audioContext = null;
          if (musicUrl) throw audioError;
          if (typeof video.captureStream === "function") {
            try {
              video.captureStream().getAudioTracks().forEach(track => renderStream.addTrack(track));
            } catch (_) {}
          }
        }
      } else if (musicUrl) {
        throw new Error("This device cannot mix music into the edited video. Please update Android System WebView and try again.");
      } else if (typeof video.captureStream === "function") {
        try {
          video.captureStream().getAudioTracks().forEach(track => renderStream.addTrack(track));
        } catch (_) {}
      }

      let finishPlayback = null;
      const drawFrame = () => {
        if (video.readyState >= 2) {
          ctx.drawImage(video, 0, 0, canvas.width, canvas.height);
          textOverlays.forEach(item => drawText(ctx, item, canvas.width, canvas.height));
          stickerOverlays.forEach(item => drawSticker(ctx, item, canvas.width, canvas.height));
        }
        if (clipEnd > 0 && video.currentTime >= clipEnd) {
          try { video.pause(); } catch (_) {}
          if (finishPlayback) finishPlayback();
          return;
        }
        if (!video.ended && !video.paused) animationFrame = requestAnimationFrame(drawFrame);
      };

      const chunks = [];
      recorder = new MediaRecorder(renderStream, {
        mimeType,
        videoBitsPerSecond: 2500000,
        audioBitsPerSecond: 128000
      });
      const recordingFinished = new Promise((resolve, reject) => {
        recorder.ondataavailable = event => {
          if (event.data && event.data.size > 0) chunks.push(event.data);
        };
        recorder.onerror = event => reject((event.error && event.error.message)
          ? new Error(event.error.message) : new Error("Video overlay rendering failed."));
        recorder.onstop = resolve;
      });

      ctx.drawImage(video, 0, 0, canvas.width, canvas.height);
      textOverlays.forEach(item => drawText(ctx, item, canvas.width, canvas.height));
      stickerOverlays.forEach(item => drawSticker(ctx, item, canvas.width, canvas.height));
      recorder.start(1000);
      animationFrame = requestAnimationFrame(drawFrame);
      const playbackFinished = new Promise((resolve, reject) => {
        let settled = false;
        finishPlayback = () => {
          if (settled) return;
          settled = true;
          resolve();
        };
        video.onended = finishPlayback;
        video.onerror = () => {
          if (!settled) reject(new Error("Video playback stopped while rendering the edited video."));
        };
      });
      const playRequests = [video.play()];
      if (musicAudio) playRequests.push(musicAudio.play());
      await Promise.all(playRequests);
      await playbackFinished;
      if (recorder.state !== "inactive") recorder.stop();
      await recordingFinished;

      const outputMimeType = recorder.mimeType || mimeType;
      const blob = new Blob(chunks, { type: outputMimeType });
      if (!blob.size) throw new Error("The edited video could not be rendered.");
      const baseName = String(file.name || "banterlore-video").replace(/\.[^.]+$/, "");
      const outputExtension = outputMimeType.toLowerCase().includes("mp4") ? "mp4" : "webm";
      return new File([blob], baseName + "-edited." + outputExtension, {
        type: outputMimeType,
        lastModified: Date.now()
      });
    } catch (error) {
      try { if (recorder && recorder.state !== "inactive") recorder.stop(); } catch (_) {}
      throw error;
    } finally {
      if (animationFrame) cancelAnimationFrame(animationFrame);
      try { video.pause(); } catch (_) {}
      try { if (musicAudio) { musicAudio.pause(); if (musicLoopHandler) musicAudio.removeEventListener("timeupdate", musicLoopHandler); musicAudio.removeAttribute("src"); musicAudio.load(); } } catch (_) {}
      try { video.removeAttribute("src"); video.load(); } catch (_) {}
      if (renderStream) renderStream.getTracks().forEach(track => { try { track.stop(); } catch (_) {} });
      if (audioContext) { try { await audioContext.close(); } catch (_) {} }
      URL.revokeObjectURL(sourceUrl);
    }
  };
})();