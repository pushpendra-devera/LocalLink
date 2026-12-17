/** Home, Host, Join and joined-Client screens. */
import { useState } from 'react';
import { StyleSheet, Text, View } from 'react-native';

import { connectionLabel, joinFormError } from '../model';
import LocalLink, { type NativeSnapshot } from '../native/NativeLocalLink';
import { Body, Button, Card, colors, Detail, Field, Title } from '../ui';

export function Home({
  snapshot,
  onJoin,
}: {
  snapshot: NativeSnapshot;
  onJoin: () => void;
}) {
  return (
    <View style={styles.home}>
      <View style={styles.network}>
        <View style={[styles.dot, !snapshot.network && styles.offline]} />
        <Text style={styles.status}>
          {snapshot.network || 'No local network detected'}
        </Text>
      </View>
      <View style={styles.hero}>
        <View style={styles.ring} accessible={false}>
          <View style={styles.inner}>
            <View style={styles.camera}>
              <View style={styles.eye} />
              <View style={styles.eye} />
            </View>
            <View style={styles.lens} />
          </View>
        </View>
        <Text style={styles.brand} accessibilityRole="header">
          Local<Text style={styles.accent}>Link</Text>
        </Text>
        <Text style={styles.intro}>
          Connect both phones to the same Wi-Fi or hotspot. No internet needed.
        </Text>
      </View>
      <Button label="Host a room" onPress={() => LocalLink.startHost()} />
      <Button label="Join a room" tone="secondary" onPress={onJoin} />
    </View>
  );
}

export function Host({ snapshot }: { snapshot: NativeSnapshot }) {
  const failed = snapshot.conn === 'FAILED';
  return (
    <>
      <Title>Hosting</Title>
      <Card>
        <Body>Room ID</Body>
        <Text selectable style={styles.room}>
          {snapshot.roomId}
        </Text>
        <Detail
          label="Address"
          value={snapshot.address || 'No local network'}
        />
        <Detail
          label="Port"
          value={snapshot.port ? String(snapshot.port) : '—'}
        />
        <Detail
          label="Discovery"
          value={snapshot.advertised ? 'Visible to nearby phones' : 'Manual'}
        />
        <Detail label="Status" value={connectionLabel(snapshot)} />
      </Card>
      <Body>
        On the other phone choose “Join a room”. The call starts from that phone
        and rings here.
      </Body>
      {failed && <Button label="Retry" onPress={() => LocalLink.retry()} />}
      <Button
        label="Stop hosting"
        tone="danger"
        onPress={() => LocalLink.stopHost()}
      />
    </>
  );
}

export function Join({
  snapshot,
  onBack,
}: {
  snapshot: NativeSnapshot;
  onBack: () => void;
}) {
  const [host, setHost] = useState('');
  const [port, setPort] = useState('47100');
  const [room, setRoom] = useState('');
  const [problem, setProblem] = useState<string | null>(null);

  const connect = () => {
    const error = joinFormError({ host, port, room });
    setProblem(error);
    if (!error) {
      LocalLink.joinByAddress(host.trim(), Number(port), room.trim());
    }
  };

  return (
    <>
      <Title>Join a room</Title>
      <Card>
        <Body>
          {snapshot.services.length
            ? 'Hosts found on this network:'
            : snapshot.discovering
            ? 'Searching for hosts…'
            : 'Discovery is off.'}
        </Body>
        {snapshot.services.map(service => (
          <Button
            key={service.name}
            tone="success"
            label={`Join room ${service.room} at ${service.host}`}
            onPress={() => LocalLink.joinService(service.name)}
          />
        ))}
        <Button
          label="Refresh"
          tone="secondary"
          onPress={() => LocalLink.startDiscovery()}
        />
      </Card>
      <Card>
        <Body>Or enter the details shown on the host.</Body>
        <Field
          label="Address"
          value={host}
          onChangeText={setHost}
          keyboardType="default"
          placeholder="192.168.1.5"
        />
        <Field
          label="Port"
          value={port}
          onChangeText={setPort}
          keyboardType="number-pad"
        />
        <Field
          label="Room ID"
          value={room}
          onChangeText={text => setRoom(text.toUpperCase())}
          autoCapitalize="characters"
          maxLength={6}
        />
        {problem && <Body>{problem}</Body>}
        <Button label="Connect" onPress={connect} />
      </Card>
      <Button label="Back" tone="secondary" onPress={onBack} />
    </>
  );
}

const styles = StyleSheet.create({
  home: { flexGrow: 1, paddingVertical: 12, gap: 12 },
  network: {
    flexDirection: 'row',
    gap: 8,
    alignItems: 'center',
    alignSelf: 'center',
  },
  dot: {
    width: 8,
    height: 8,
    borderRadius: 4,
    backgroundColor: colors.primary,
  },
  offline: { backgroundColor: colors.warning },
  status: { color: colors.text, fontSize: 14, fontWeight: '500' },
  hero: {
    flexGrow: 1,
    alignItems: 'center',
    justifyContent: 'center',
    paddingVertical: 28,
  },
  ring: {
    width: 148,
    height: 148,
    borderRadius: 74,
    borderWidth: 1,
    borderColor: colors.border,
    alignItems: 'center',
    justifyContent: 'center',
    marginBottom: 20,
  },
  inner: {
    width: 114,
    height: 114,
    borderRadius: 57,
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'center',
    gap: 5,
    backgroundColor: colors.surface,
  },
  camera: {
    width: 41,
    height: 41,
    borderRadius: 11,
    backgroundColor: colors.primary,
    flexDirection: 'row',
    gap: 5,
    alignItems: 'center',
    justifyContent: 'center',
  },
  eye: {
    width: 9,
    height: 9,
    borderRadius: 5,
    backgroundColor: colors.background,
  },
  lens: {
    width: 0,
    height: 36,
    borderRightWidth: 16,
    borderRightColor: '#86A8FF',
    borderTopWidth: 9,
    borderBottomWidth: 9,
    borderTopColor: 'transparent',
    borderBottomColor: 'transparent',
  },
  brand: {
    fontSize: 40,
    color: colors.text,
    fontWeight: '800',
    letterSpacing: -1,
  },
  accent: { color: colors.primary },
  intro: {
    fontSize: 16,
    color: colors.muted,
    textAlign: 'center',
    lineHeight: 24,
    maxWidth: 310,
    marginTop: 10,
  },
  room: {
    color: colors.primary,
    fontWeight: 'bold',
    fontSize: 30,
    letterSpacing: 3,
  },
});

export function Client({
  snapshot,
  onCall,
}: {
  snapshot: NativeSnapshot;
  onCall: () => void;
}) {
  const joined = snapshot.conn === 'JOINED';
  const retryable =
    snapshot.conn === 'FAILED' || snapshot.conn === 'RECONNECTING';
  return (
    <>
      <Title>Room {snapshot.roomId}</Title>
      <Card>
        <Detail label="Status" value={connectionLabel(snapshot)} />
        <Detail
          label="Host"
          value={
            snapshot.address ? `${snapshot.address}:${snapshot.port}` : '—'
          }
        />
      </Card>
      <View>
        <Button
          label={snapshot.canRedial ? 'Call again' : 'Call'}
          tone="success"
          disabled={!joined}
          onPress={onCall}
        />
      </View>
      {retryable && (
        <Button label="Retry now" onPress={() => LocalLink.retry()} />
      )}
      <Button
        label="Leave room"
        tone="secondary"
        onPress={() => LocalLink.leave()}
      />
    </>
  );
}
