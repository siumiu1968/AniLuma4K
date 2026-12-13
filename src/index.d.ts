export type Mode = 'off' | 'fast' | 'balanced' | 'quality';
export type Status = Readonly<{ mode: Mode; hdr: boolean }>;
export interface Options {
  /** Max requested filter tier. Defaults to quality. */
  mode?: Mode;
  /** 0 disables HDR conversion. 100 is full strength. Defaults to 0. */
  hdrStrength?: number;
  /** Optional current video-range metadata, e.g. from an HLS player. */
  getStreamRange?: () => 'SDR' | 'HLG' | 'PQ' | undefined;
  onChange?: (active: Status) => void;
  onError?: (error: Error & { code?: string | number }, feature: 'hdr' | 'upscale') => void;
}
export interface Enhancer {
  readonly status: Status;
  setMode(mode: Mode): void;
  setHdrStrength(percent: number): void;
  retry(): void;
  destroy(): void;
}
/** Capability hints only. Canvas setup and the decoded frame must also pass runtime checks. */
export declare function getCapabilities(): { upscale: boolean; hdr: boolean };
export declare function createEnhancer(video: HTMLVideoElement, options?: Options): Enhancer;
