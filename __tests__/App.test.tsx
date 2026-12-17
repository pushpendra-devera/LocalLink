/** Renders the real App against a mocked native module. */
import ReactTestRenderer, { act } from 'react-test-renderer';
import { Text } from 'react-native';

import App from '../App';
import { emptySnapshot } from '../src/model';
import type { NativeSnapshot } from '../src/native/NativeLocalLink';

const mockNative = {
  emit: (_: NativeSnapshot) => {},
  startHost: jest.fn(),
  rejectCall: jest.fn(),
  hangUp: jest.fn(),
};

jest.mock('../src/native/NativeLocalLink', () => ({
  __esModule: true,
  default: {
    onSnapshot: (listener: (s: NativeSnapshot) => void) => {
      mockNative.emit = listener;
      return { remove: () => {} };
    },
    getSnapshot: () => new Promise(() => {}),
    startHost: () => mockNative.startHost(),
    rejectCall: () => mockNative.rejectCall(),
    hangUp: () => mockNative.hangUp(),
  },
}));
jest.mock(
  '../src/native/LocalLinkVideoNativeComponent',
  () => 'LocalLinkVideo',
);
jest.mock(
  'react-native-safe-area-context',
  () => require('react-native-safe-area-context/jest/mock').default,
);

const show = async (renderer: ReactTestRenderer.ReactTestRenderer) =>
  renderer.root
    .findAllByType(Text)
    .map(node => [node.props.children].flat().join(''))
    .join('\n');

const press = (renderer: ReactTestRenderer.ReactTestRenderer, label: string) =>
  act(() => {
    renderer.root
      .find(
        node => node.props.accessibilityLabel === label && !!node.props.onPress,
      )
      .props.onPress();
  });

test('follows native state from home to an incoming call and into the call', async () => {
  let renderer!: ReactTestRenderer.ReactTestRenderer;
  await act(() => {
    renderer = ReactTestRenderer.create(<App />);
  });
  await press(renderer, 'Host a room');
  expect(mockNative.startHost).toHaveBeenCalled();

  await act(() =>
    mockNative.emit({
      ...emptySnapshot,
      role: 'HOST',
      conn: 'JOINED',
      call: 'INCOMING',
      roomId: 'ROOM22',
    }),
  );
  expect(await show(renderer)).toContain('Incoming video call');
  await press(renderer, 'Reject');
  expect(mockNative.rejectCall).toHaveBeenCalled();

  await act(() =>
    mockNative.emit({
      ...emptySnapshot,
      role: 'HOST',
      conn: 'JOINED',
      call: 'ACTIVE',
      remoteMedia: true,
      remoteMuted: true,
      activeForMs: 61_000,
    }),
  );
  const text = await show(renderer);
  expect(text).toContain('01:01');
  expect(text).toContain('Other phone is muted');
  await press(renderer, 'Hang up');
  expect(mockNative.hangUp).toHaveBeenCalled();

  await act(() => renderer.unmount());
});
