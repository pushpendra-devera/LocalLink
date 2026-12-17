/** Fabric spec for the native WebRTC video surface. */
import { codegenNativeComponent } from 'react-native';
import type { CodegenTypes, HostComponent, ViewProps } from 'react-native';

export interface NativeProps extends ViewProps {
  /** true shows this phone's camera, false the other phone's. */
  local?: CodegenTypes.WithDefault<boolean, false>;
  mirror?: CodegenTypes.WithDefault<boolean, false>;
}

export default codegenNativeComponent<NativeProps>(
  'LocalLinkVideo',
) as HostComponent<NativeProps>;
