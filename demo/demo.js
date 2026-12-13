import { createEnhancer, getCapabilities } from '../dist/index.js';

const get = id => document.getElementById(id);
const video = document.querySelector('video');
const file = get('file'), mode = get('mode'), hdr = get('hdr');
const play = get('play'), seek = get('seek'), status = get('status');
let url, controller, error = '', capabilities = getCapabilities();

function renderStatus() {
  const active = controller?.status;
  const text = [];
  if (error) text.push(error);
  else if (!url) text.push('Your video stays on this device.');
  else if (video.readyState < 2) text.push('Loading video…');
  else {
    const actual = active?.mode ?? 'off';
    text.push(actual === 'off' ? 'Original size' : actual[0].toUpperCase() + actual.slice(1));
    if (active?.hdr) text.push('HDR on');
  }
  if (!capabilities.upscale) text.push('WebGPU is unavailable. Using native playback.');
  else if (!capabilities.hdr) text.push('HDR is unavailable on this display or browser.');
  status.textContent = text.join(!url || error ? ' ' : ' · ');
}

function updateCapabilities() {
  capabilities = getCapabilities();
  mode.disabled = !capabilities.upscale;
  hdr.disabled = !capabilities.hdr;
  if (hdr.disabled) {
    hdr.value = '0';
    controller?.setHdrStrength(0);
  }
  get('percent').value = hdr.valueAsNumber ? hdr.value + '%' : 'Off';
  renderStatus();
}

function time(seconds) {
  const s = Math.max(0, Math.floor(seconds || 0));
  return Math.floor(s / 60) + ':' + String(s % 60).padStart(2, '0');
}
function updateTime() {
  const duration = Number.isFinite(video.duration) ? video.duration : 0;
  seek.disabled = !duration;
  seek.max = String(duration || 1);
  seek.value = String(video.currentTime || 0);
  seek.setAttribute('aria-valuetext', time(video.currentTime));
  get('clock').value = time(video.currentTime) + ' / ' + time(duration);
}
function updatePlay() {
  play.disabled = !url || Boolean(video.error);
  play.setAttribute('aria-label', video.paused ? 'Play' : 'Pause');
  play.querySelector('path').setAttribute('d', video.paused ? 'M6 3v18l15-9z' : 'M5 3h5v18H5zM14 3h5v18h-5z');
}
async function start() {
  try { await video.play(); } catch (reason) {
    if (reason.name !== 'AbortError' && !video.error) {
      error = 'Press Play to start.';
      renderStatus();
    }
  }
}

get('open').addEventListener('click', () => file.click());
file.addEventListener('change', () => {
  const selected = file.files[0];
  if (!selected) return;
  file.value = '';
  controller?.destroy();
  if (url) URL.revokeObjectURL(url);
  url = URL.createObjectURL(selected);
  error = '';
  get('empty').hidden = true;
  video.src = url;
  controller = createEnhancer(video, {
    mode: mode.disabled ? 'off' : mode.value,
    hdrStrength: hdr.valueAsNumber,
    onChange: renderStatus,
    onError(reason, feature) {
      if (video.error) return;
      if (reason.code === 'native-hdr') error = 'This video already contains HDR. Conversion is off.';
      else if (reason.code === 'unknown-range') error = 'HDR is off because the video’s color range is unknown.';
      else if (feature === 'hdr') error = 'HDR conversion stopped. Choose another strength to retry.';
      else error = 'Upscaling stopped. Using native playback.';
      renderStatus();
    },
  });
  updatePlay();
  renderStatus();
  void start();
});

mode.addEventListener('change', () => {
  error = '';
  controller?.setMode(mode.value);
  renderStatus();
});
hdr.addEventListener('input', () => {
  error = '';
  get('percent').value = hdr.valueAsNumber ? hdr.value + '%' : 'Off';
  controller?.setHdrStrength(hdr.valueAsNumber);
  renderStatus();
});
play.addEventListener('click', () => video.paused ? void start() : video.pause());
seek.addEventListener('input', () => { video.currentTime = seek.valueAsNumber; });
for (const event of ['loadedmetadata', 'durationchange', 'timeupdate']) video.addEventListener(event, updateTime);
for (const event of ['play', 'pause', 'ended']) video.addEventListener(event, updatePlay);
video.addEventListener('playing', () => {
  if (error === 'Press Play to start.') error = '';
  renderStatus();
});
video.addEventListener('loadeddata', renderStatus);
video.addEventListener('error', () => {
  error = 'This video could not be decoded. Try another local file.';
  updatePlay();
  renderStatus();
});
matchMedia('(dynamic-range: high)').addEventListener('change', updateCapabilities);
window.addEventListener('pagehide', event => {
  if (event.persisted) return;
  controller?.destroy();
  if (url) URL.revokeObjectURL(url);
});
updateCapabilities();
