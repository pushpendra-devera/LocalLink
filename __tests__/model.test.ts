import {
  callLabel,
  connectionLabel,
  emptySnapshot,
  formatDuration,
  joinFormError,
  screenFor,
} from '../src/model';

const snapshot = (over: Partial<typeof emptySnapshot>) => ({
  ...emptySnapshot,
  ...over,
});

test('the call state takes priority over navigation', () => {
  expect(screenFor(snapshot({ role: 'HOST', call: 'INCOMING' }), true)).toBe(
    'incoming',
  );
  expect(screenFor(snapshot({ role: 'CLIENT', call: 'OUTGOING' }), false)).toBe(
    'outgoing',
  );
  for (const call of ['CONNECTING', 'ACTIVE', 'RECOVERING']) {
    expect(screenFor(snapshot({ role: 'CLIENT', call }), false)).toBe('call');
  }
});

test('idle screens follow the role', () => {
  expect(screenFor(emptySnapshot, false)).toBe('home');
  expect(screenFor(emptySnapshot, true)).toBe('join');
  expect(screenFor(snapshot({ role: 'HOST' }), true)).toBe('host');
  expect(screenFor(snapshot({ role: 'CLIENT' }), false)).toBe('client');
});

test('a connected call without packets is not labelled simply live', () => {
  const active = snapshot({ call: 'ACTIVE', remoteMedia: false });
  expect(callLabel(active)).toContain('waiting');
  expect(callLabel({ ...active, remoteMedia: true })).toBe('Live');
  expect(callLabel(snapshot({ call: 'CONNECTING' }))).toContain('Connecting');
});

test('a joined room is described as joined, not as a call', () => {
  expect(connectionLabel(snapshot({ role: 'CLIENT', conn: 'JOINED' }))).toBe(
    'Joined room',
  );
});

test('formats call time', () => {
  expect(formatDuration(0)).toBe('00:00');
  expect(formatDuration(65_900)).toBe('01:05');
  expect(formatDuration(3_725_000)).toBe('1:02:05');
});

test('validates the manual join form', () => {
  const good = { host: '192.168.1.5', port: '47100', room: 'abc234' };
  expect(joinFormError(good)).toBeNull();
  expect(joinFormError({ ...good, host: '192.168.1' })).toMatch('address');
  expect(joinFormError({ ...good, host: '1.2.3.999' })).toMatch('address');
  expect(joinFormError({ ...good, port: '0' })).toMatch('Port');
  expect(joinFormError({ ...good, port: '4a' })).toMatch('Port');
  expect(joinFormError({ ...good, room: 'AB' })).toMatch('Room');
});
