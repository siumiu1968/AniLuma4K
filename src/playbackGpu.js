// A quality change replaces the frame textures, not the browser's GPU device.
// Share the in-flight request as well as the device with HDR-only playback.
const sessions = new WeakMap();
const lastRecovery = new WeakMap();

function disconnected(reason) {
  return reason?.code === "device-lost" || (reason?.name === "OperationError"
    && /external instance reference no longer exists|device (?:was |is )?lost/i.test(reason.message));
}

// Recreate the enhancement once after a process reset. If the decoder also
// stopped, let the player's normal source recovery restore the playback point.
export function recoverPlaybackGpu(video, reason, retryEnhancement, retrySource, clock = globalThis) {
  if (!disconnected(reason) || video.error || video.ended) return;
  const now = clock.performance.now();
  if (now - (lastRecovery.get(video) ?? -Infinity) < 30000) return;
  lastRecovery.set(video, now);
  const time = video.currentTime;
  const playing = !video.paused && !video.seeking;
  const timer = clock.setTimeout(() => {
    if (video.error || video.ended) return;
    if (playing && !video.paused && !video.seeking && video.readyState < 3
        && Math.abs(video.currentTime - time) < 0.05) retrySource();
    else retryEnhancement();
  }, 1200);
  return () => clock.clearTimeout(timer);
}

async function selectAdapter() {
  const gpu = navigator.gpu;
  const adapter = await gpu.requestAdapter({ powerPreference: "high-performance" }) ?? await gpu.requestAdapter();
  if (!adapter) throw new Error("No WebGPU adapter available");
  return adapter;
}

async function openDevice() {
  let adapter = await selectAdapter();
  // Choose by working features. Some drivers advertise optional f16 but
  // reject device creation with it. A request consumes the adapter.
  if (adapter.features?.has("shader-f16")) {
    try {
      const device = await adapter.requestDevice({ requiredFeatures: ["shader-f16"] });
      return { device, halfPrecision: true };
    } catch (reason) {
      if (disconnected(reason) || !["TypeError", "NotSupportedError", "OperationError"].includes(reason?.name)) throw reason;
      adapter = await selectAdapter();
    }
  }
  return { device: await adapter.requestDevice({ requiredFeatures: [] }), halfPrecision: false };
}

export async function acquirePlaybackGpu(video, onLost) {
  let session = sessions.get(video);
  if (!session) {
    session = { owners: new Set() };
    sessions.set(video, session);
    session.ready = openDevice().then(result => {
      result.device.lost.then(info => {
        clearTimeout(session.idle);
        if (sessions.get(video) === session) sessions.delete(video);
        session.loss = Object.assign(new Error(info.message || "WebGPU device lost"), { code: "device-lost" });
        for (const owner of session.owners) owner.onLost(session.loss);
        session.owners.clear();
      });
      return result;
    }).catch(reason => {
      if (sessions.get(video) === session) sessions.delete(video);
      throw reason;
    });
  }
  clearTimeout(session.idle);
  const { device, halfPrecision } = await session.ready;
  if (session.loss) throw session.loss;
  const owner = { onLost };
  session.owners.add(owner);
  return {
    device, halfPrecision,
    release(discard = false) {
      if (!session.owners.delete(owner) || session.owners.size || session.loss) return;
      const close = () => {
        if (sessions.get(video) !== session || session.owners.size) return;
        sessions.delete(video);
        device.destroy();
      };
      if (discard) close();
      else {
        session.idle = setTimeout(close, 2500);
        session.idle.unref?.();
      }
    },
  };
}
