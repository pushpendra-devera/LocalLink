import { PermissionsAndroid } from 'react-native';

export type PermissionOutcome = 'granted' | 'denied' | 'blocked';

/** Asks for camera and microphone at the moment a call needs them. */
export async function requestCallPermissions(): Promise<PermissionOutcome> {
  const { CAMERA, RECORD_AUDIO } = PermissionsAndroid.PERMISSIONS;
  const result = await PermissionsAndroid.requestMultiple([
    CAMERA,
    RECORD_AUDIO,
  ]);
  const answers = [result[CAMERA], result[RECORD_AUDIO]];
  if (answers.every(a => a === PermissionsAndroid.RESULTS.GRANTED)) {
    return 'granted';
  }
  return answers.includes(PermissionsAndroid.RESULTS.NEVER_ASK_AGAIN)
    ? 'blocked'
    : 'denied';
}
