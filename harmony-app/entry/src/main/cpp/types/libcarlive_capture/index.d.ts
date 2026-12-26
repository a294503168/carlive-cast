export interface CaptureStats {
  active: boolean;
  width: number;
  height: number;
  fps: number;
  frameId: number;
}

export interface CapturedFramePacket {
  frameId: number;
  width: number;
  height: number;
  timestampMs: number;
  data: ArrayBuffer;
}

export const startCapture: (maxSide: number, fps: number, quality: number) => boolean;
export const stopCapture: () => void;
export const updateConfig: (maxSide: number, fps: number, quality: number) => void;
export const updateViewportHint: (width: number, height: number) => void;
export const isCapturing: () => boolean;
export const getCaptureStats: () => CaptureStats;
export const getLatestFrame: (lastFrameId: number) => CapturedFramePacket | null;
