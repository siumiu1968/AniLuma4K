// Estimate available processing budget after sustained GPU pressure. The renderer
// maps this budget to lighter filters; it must never shrink the source frame.
export function createAnime4KBudget({ reserveCompositor = false } = {}) {
  const overloadThreshold = reserveCompositor ? 0.62 : 0.9;
  const targetLoad = reserveCompositor ? 0.52 : 0.72;
  let scale = 1;
  let averageMs = 0;
  let samples = 0;
  let elapsedMs = 0;
  let headroomMs = 0;
  let overloadMs = 0;
  let severeMs = 0;
  let recoveryMs = 8000;
  let probing = false;
  return {
    get scale() { return scale; },
    get averageMs() { return averageMs; },
    record(costMs, frameMs) {
      if (!Number.isFinite(costMs) || costMs <= 0 || !Number.isFinite(frameMs) || frameMs <= 0) return;
      // A late browser callback (e.g. a decoder restart) is not sustained GPU
      // pressure. Bound its effect on both the moving average and pacing.
      const measured = Math.min(costMs, frameMs * 3.5);
      averageMs = averageMs ? averageMs * 0.9 + measured * 0.1 : measured;
      samples += 1;
      // Over-budget frames represent more elapsed time than the source cadence;
      // otherwise a 6fps overloaded renderer takes far too long to adapt.
      const sampleMs = Math.min(Math.max(costMs, frameMs), 100);
      elapsedMs += sampleMs;
      const load = averageMs / frameMs;
      headroomMs = load < 0.48 ? headroomMs + sampleMs : Math.max(0, headroomMs - 2 * sampleMs);
      const late = costMs > frameMs * overloadThreshold;
      overloadMs = late && load > overloadThreshold ? overloadMs + sampleMs : Math.max(0, overloadMs - sampleMs);
      severeMs = costMs >= 1.5 * frameMs ? severeMs + sampleMs : 0;
      let next = scale;
      if (samples >= 8 && elapsedMs >= 600 && (overloadMs >= (reserveCompositor ? 500 : 1300) || severeMs >= 600)) {
        // Move towards the measured budget promptly so the renderer can choose
        // fewer passes instead of spending several seconds dropping frames.
        next = Math.max(0.5, scale * Math.min(0.85, Math.sqrt(frameMs * targetLoad / averageMs)));
      }
      // Only promote one filter tier after sustained headroom. Back off if a
      // heavier filter quickly overloads the device again, avoiding a loop.
      else if (scale < 1 && headroomMs >= recoveryMs) next = scale < 0.7 ? 0.85 : 1;
      if (probing && elapsedMs >= 8000) {
        probing = false;
        recoveryMs = 8000;
      }
      if (next !== scale) {
        if (probing && next < scale) recoveryMs = Math.min(120000, recoveryMs * 4);
        probing = next > scale;
        scale = next;
        averageMs = 0;
        samples = 0;
        elapsedMs = 0;
        headroomMs = 0;
        overloadMs = 0;
        severeMs = 0;
      }
    },
  };
}

export function createAnime4KFrameLoop({ video, renderFrame, onError, ownerDocument = document, clock = globalThis, reserveCompositor = false, overloadMessage }) {
  const budget = createAnime4KBudget({ reserveCompositor });
  const utilization = reserveCompositor ? 0.62 : 0.9;
  let active = true;
  let busy = false;
  let dirty = false;
  let force = false;
  let frameId = null;
  let timer = null;
  let lastStart = -Infinity;
  let lastCompletion = -Infinity;
  let lastMediaTime = null;
  let presentedMediaTime = null;
  let previousMetadata = null;
  let frameMs = 1000 / 30;
  let callbacks = 0;
  let missedFrames = 0;
  let renderedFrames = 0;
  let coalescedFrames = 0;
  let warmupFrames = 2;
  let sustainedOverloadMs = 0;
  let resolveFirstFrame;
  const firstFrame = new Promise((resolve) => { resolveFirstFrame = resolve; });
  const now = () => clock.performance.now();
  const canRender = () => !ownerDocument.hidden && !video.seeking
    && video.readyState >= (reserveCompositor && !video.paused && !video.ended ? 3 : 2);

  function cancelScheduled() {
    if (frameId !== null) video.cancelVideoFrameCallback(frameId);
    if (timer !== null) clock.clearTimeout(timer);
    frameId = null;
    timer = null;
  }

  function pump() {
    if (!active || busy || !dirty || !canRender()) return;
    // currentTime keeps moving between decoded frames. Use the presented frame's
    // timestamp so a delayed GPU completion does not filter the same image twice.
    const mediaTime = presentedMediaTime ?? video.currentTime;
    if (!force && mediaTime === lastMediaTime) { dirty = false; return; }
    // Leave a little room for video decode, browser composition and controls.
    const nextStart = lastStart + budget.averageMs / utilization;
    // Safari's compositor shares the GPU process with the video copy and CNN
    // passes. Keep a gap even after slow frames, including the warm-up frames.
    const delay = (reserveCompositor ? Math.max(nextStart, lastCompletion + 8) : nextStart) - now();
    if (!force && delay > 1) {
      if (timer === null) timer = clock.setTimeout(() => { timer = null; pump(); }, delay);
      return;
    }
    dirty = false;
    force = false;
    busy = true;
    lastMediaTime = mediaTime;
    lastStart = now();
    const startedAt = lastStart;
    Promise.resolve().then(() => {
      if (!active || !canRender()) return { skipped: true };
      return renderFrame(budget.scale);
    }).then((result) => {
      if (!active) return;
      if (result?.skipped) { dirty = true; lastMediaTime = null; return; }
      if (result?.waitForFrame) {
        // Playing video will supply its next frame callback. A paused seek may
        // have no further callbacks, so use the same cancellable timer as pump.
        lastMediaTime = null;
        if ((video.paused || video.ended) && timer === null && canRender()) {
          timer = clock.setTimeout(() => { timer = null; refresh(); }, 80);
        }
        return;
      }
      if (reserveCompositor) lastCompletion = now();
      renderedFrames += 1;
      if (result?.rebuilt) warmupFrames = 2;
      if (warmupFrames > 0) warmupFrames -= 1;
      else if (!video.paused && canRender()) {
        const cost = now() - startedAt;
        if (overloadMessage && budget.scale === 0.5 && cost > Math.max(55, frameMs * 1.5)) {
          sustainedOverloadMs += Math.min(cost, 100);
          if (sustainedOverloadMs >= 1200) throw new Error(overloadMessage);
        } else {
          sustainedOverloadMs = 0;
        }
        budget.record(cost, frameMs);
      }
      resolveFirstFrame(true);
    }).catch((reason) => {
      if (!active) return;
      stop();
      onError?.(reason);
    }).finally(() => {
      busy = false;
      if (active) pump();
    });
  }

  function schedule() {
    if (!active || frameId !== null || video.paused || ownerDocument.hidden) return;
    frameId = video.requestVideoFrameCallback((_now, metadata) => {
      frameId = null;
      if (!active) return;
      callbacks += 1;
      presentedMediaTime = metadata.mediaTime;
      if (previousMetadata) {
        const frames = metadata.presentedFrames - previousMetadata.presentedFrames;
        const mediaDelta = metadata.mediaTime - previousMetadata.mediaTime;
        if (frames > 0 && mediaDelta > 0 && mediaDelta < 1) {
          frameMs = Math.max(1000 / 120, Math.min(100, mediaDelta * 1000 / frames / (video.playbackRate || 1)));
          missedFrames += Math.max(0, frames - 1);
        }
      }
      previousMetadata = metadata;
      if (busy || dirty) coalescedFrames += 1;
      dirty = true;
      pump();
      schedule();
    });
  }

  function refresh() { dirty = true; force = true; pump(); }
  function resume() { dirty = true; pump(); schedule(); }
  function hold() { sustainedOverloadMs = 0; cancelScheduled(); dirty = true; pump(); }
  function waiting() { sustainedOverloadMs = 0; }
  function seeking() { sustainedOverloadMs = 0; cancelScheduled(); previousMetadata = null; presentedMediaTime = null; }
  function seeked() { previousMetadata = null; presentedMediaTime = null; refresh(); schedule(); }
  function visibility() {
    sustainedOverloadMs = 0;
    cancelScheduled();
    previousMetadata = null;
    presentedMediaTime = null;
    if (!ownerDocument.hidden) { refresh(); schedule(); }
  }
  const events = { playing: resume, pause: hold, ended: hold, seeking, seeked, loadeddata: refresh };
  if (overloadMessage) events.waiting = waiting;
  Object.entries(events).forEach(([name, handler]) => video.addEventListener(name, handler));
  ownerDocument.addEventListener("visibilitychange", visibility);

  function stop() {
    if (!active) return;
    active = false;
    cancelScheduled();
    Object.entries(events).forEach(([name, handler]) => video.removeEventListener(name, handler));
    ownerDocument.removeEventListener("visibilitychange", visibility);
    resolveFirstFrame(false);
  }

  refresh();
  schedule();
  return {
    firstFrame, refresh, stop,
    getPerformanceSnapshot() {
      const total = callbacks + missedFrames;
      const snapshot = {
        callbackCount: callbacks, renderedFrames, coalescedFrames,
        missedFrameRatio: total ? missedFrames / total : 0,
        renderScale: budget.scale, renderTimeMs: budget.averageMs,
        sourceFrameMs: frameMs,
      };
      callbacks = 0; missedFrames = 0; renderedFrames = 0; coalescedFrames = 0;
      return snapshot;
    },
  };
}
