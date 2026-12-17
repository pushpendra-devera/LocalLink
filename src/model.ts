/** Pure view logic over native snapshots. No React Native imports, so it is unit tested. */
import type { NativeSnapshot } from './native/NativeLocalLink';

export type Screen =
  | 'home'
  | 'join'
  | 'host'
  | 'client'
  | 'incoming'
  | 'outgoing'
  | 'call';

export const emptySnapshot: NativeSnapshot = {
  role: 'NONE',
  conn: 'IDLE',
  call: 'IDLE',
  roomId: '',
  address: '',
  port: 0,
  network: '',
  advertised: false,
  discovering: false,
  services: [],
  muted: false,
  cameraOn: true,
  frontCamera: true,
  remoteMuted: false,
  remoteCameraOn: true,
  remotePaused: false,
  interrupted: false,
  ice: 'NONE',
  remoteMedia: false,
  activeForMs: 0,
  reconnectAttempt: 0,
  notice: '',
  error: '',
  canRedial: false,
  diagnostics: {
    localCandidate: '',
    remoteCandidate: '',
    audioIn: 0,
    videoIn: 0,
    audioOut: 0,
    videoOut: 0,
  },
};

/** The call state always wins over navigation, so an invitation cannot be hidden. */
export function screenFor(s: NativeSnapshot, joinOpen: boolean): Screen {
  switch (s.call) {
    case 'INCOMING':
      return 'incoming';
    case 'OUTGOING':
      return 'outgoing';
    case 'CONNECTING':
    case 'ACTIVE':
    case 'RECOVERING':
      return 'call';
  }
  if (s.role === 'HOST') {
    return 'host';
  }
  if (s.role === 'CLIENT') {
    return 'client';
  }
  return joinOpen ? 'join' : 'home';
}

export function connectionLabel(s: NativeSnapshot): string {
  switch (s.conn) {
    case 'STARTING':
      return 'Starting server…';
    case 'LISTENING':
      return 'Waiting for the other phone';
    case 'CONNECTING':
      return 'Connecting…';
    case 'JOINING':
      return 'Joining room…';
    case 'JOINED':
      return s.role === 'HOST' ? 'Other phone connected' : 'Joined room';
    case 'RECONNECTING':
      return `Reconnecting (attempt ${s.reconnectAttempt} of 5)…`;
    case 'FAILED':
      return 'Not connected';
    default:
      return 'Idle';
  }
}

export function callLabel(s: NativeSnapshot): string {
  if (s.call === 'CONNECTING') {
    return 'Connecting media…';
  }
  if (s.call === 'RECOVERING') {
    return 'Recovering media…';
  }
  if (s.interrupted) {
    return 'Audio paused by another app';
  }
  if (s.remotePaused) {
    return 'The other phone is in the background';
  }
  return s.remoteMedia ? 'Live' : 'Live, waiting for media';
}

export function formatDuration(ms: number): string {
  const total = Math.max(0, Math.floor(ms / 1000));
  const two = (n: number) => String(n).padStart(2, '0');
  const hours = Math.floor(total / 3600);
  const tail = `${two(Math.floor(total / 60) % 60)}:${two(total % 60)}`;
  return hours > 0 ? `${hours}:${tail}` : tail;
}

export type JoinForm = { host: string; port: string; room: string };

/** Friendly pre-check. Kotlin validates again and remains authoritative. */
export function joinFormError(form: JoinForm): string | null {
  const parts = form.host.trim().split('.');
  if (
    parts.length !== 4 ||
    !parts.every(p => /^\d{1,3}$/.test(p) && Number(p) <= 255)
  ) {
    return 'Enter the address as four numbers, like 192.168.1.5.';
  }
  const port = Number(form.port);
  if (!/^\d+$/.test(form.port) || port < 1 || port > 65535) {
    return 'Port must be between 1 and 65535.';
  }
  if (!/^[A-Za-z0-9]{6}$/.test(form.room.trim())) {
    return 'Room ID is 6 letters or digits.';
  }
  return null;
}
