/**
 * Codegen spec for the Kotlin module. Kotlin owns all connection and call state; JavaScript sends
 * user actions and renders the snapshots it receives.
 */
import { TurboModuleRegistry } from 'react-native';
import type { CodegenTypes, TurboModule } from 'react-native';

export type ServiceInfo = {
  name: string;
  room: string;
  host: string;
  port: CodegenTypes.Int32;
};

export type Diagnostics = {
  localCandidate: string;
  remoteCandidate: string;
  audioIn: CodegenTypes.Double;
  videoIn: CodegenTypes.Double;
  audioOut: CodegenTypes.Double;
  videoOut: CodegenTypes.Double;
};

export type NativeSnapshot = {
  /** NONE | HOST | CLIENT */
  role: string;
  /** IDLE | STARTING | LISTENING | CONNECTING | JOINING | JOINED | RECONNECTING | FAILED */
  conn: string;
  /** IDLE | OUTGOING | INCOMING | CONNECTING | ACTIVE | RECOVERING */
  call: string;
  roomId: string;
  address: string;
  port: CodegenTypes.Int32;
  network: string;
  advertised: boolean;
  discovering: boolean;
  services: ReadonlyArray<ServiceInfo>;
  muted: boolean;
  cameraOn: boolean;
  frontCamera: boolean;
  remoteMuted: boolean;
  remoteCameraOn: boolean;
  remotePaused: boolean;
  interrupted: boolean;
  /** NONE | CHECKING | CONNECTED | DISCONNECTED | FAILED */
  ice: string;
  remoteMedia: boolean;
  /** Milliseconds the call has been live; 0 when it is not. */
  activeForMs: CodegenTypes.Double;
  reconnectAttempt: CodegenTypes.Int32;
  notice: string;
  error: string;
  canRedial: boolean;
  diagnostics: Diagnostics;
};

export interface Spec extends TurboModule {
  readonly onSnapshot: CodegenTypes.EventEmitter<NativeSnapshot>;
  getSnapshot(): Promise<NativeSnapshot>;

  startHost(): void;
  stopHost(): void;
  startDiscovery(): void;
  stopDiscovery(): void;
  joinByAddress(host: string, port: CodegenTypes.Double, room: string): void;
  joinService(name: string): void;
  leave(): void;
  retry(): void;
  dismissNotice(): void;

  startCall(): void;
  cancelCall(): void;
  acceptCall(): void;
  rejectCall(): void;
  hangUp(): void;
  setMuted(muted: boolean): void;
  setCameraOn(on: boolean): void;
  switchCamera(): void;
}

export default TurboModuleRegistry.getEnforcing<Spec>('LocalLink');
