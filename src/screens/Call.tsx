/** Incoming, outgoing and in-call screens. */
import { useState } from 'react';
import { StyleSheet, Text, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

import { callLabel, formatDuration } from '../model';
import LocalLinkVideo from '../native/LocalLinkVideoNativeComponent';
import LocalLink, { type NativeSnapshot } from '../native/NativeLocalLink';
import { useElapsed } from '../useSnapshot';
import { Banner, Body, Button, colors, Title } from '../ui';

export function Incoming({
  snapshot,
  onAccept,
}: {
  snapshot: NativeSnapshot;
  onAccept: () => void;
}) {
  return (
    <>
      <Title>Incoming video call</Title>
      <Body>Someone in room {snapshot.roomId} is calling.</Body>
      <Button label="Accept" tone="success" onPress={onAccept} />
      <Button
        label="Reject"
        tone="danger"
        onPress={() => LocalLink.rejectCall()}
      />
    </>
  );
}

export function Outgoing() {
  return (
    <>
      <Title>Calling…</Title>
      <Body>Waiting for the host to answer.</Body>
      <Button
        label="Cancel call"
        tone="danger"
        onPress={() => LocalLink.cancelCall()}
      />
    </>
  );
}

export function ActiveCall({ snapshot }: { snapshot: NativeSnapshot }) {
  const insets = useSafeAreaInsets();
  const elapsed = useElapsed(snapshot.activeForMs);
  const [details, setDetails] = useState(false);
  const live = snapshot.activeForMs > 0;
  const remoteHidden = !snapshot.remoteCameraOn || snapshot.remotePaused;
  const d = snapshot.diagnostics;

  return (
    <View style={styles.screen}>
      <LocalLinkVideo style={StyleSheet.absoluteFill} />
      {(remoteHidden || !live) && (
        <View style={[StyleSheet.absoluteFill, styles.placeholder]}>
          <Text style={styles.placeholderText}>
            {!live
              ? callLabel(snapshot)
              : snapshot.remotePaused
              ? 'Other phone paused its video'
              : 'Other camera is off'}
          </Text>
        </View>
      )}

      <View style={[styles.header, { paddingTop: insets.top + 8 }]}>
        <View style={styles.headerText}>
          <Text accessibilityRole="header" style={styles.time}>
            {live ? formatDuration(elapsed) : '00:00'}
          </Text>
          <Text accessibilityLiveRegion="polite" style={styles.status}>
            {callLabel(snapshot)}
          </Text>
          {snapshot.remoteMuted && (
            <Text style={styles.status}>Other phone is muted</Text>
          )}
          <Text
            accessibilityRole="button"
            style={styles.link}
            onPress={() => setDetails(v => !v)}
          >
            {details ? 'Hide details' : 'Details'}
          </Text>
          {details && (
            <Text style={styles.status}>
              ICE {snapshot.ice} · {d.localCandidate || '?'} →{' '}
              {d.remoteCandidate || '?'}
              {'\n'}In: audio {d.audioIn}, video {d.videoIn}
              {'\n'}Out: audio {d.audioOut}, video {d.videoOut}
            </Text>
          )}
        </View>
        <View style={styles.preview}>
          {snapshot.cameraOn ? (
            <LocalLinkVideo
              local
              mirror={snapshot.frontCamera}
              style={styles.fill}
            />
          ) : (
            <View style={[styles.fill, styles.placeholder]}>
              <Text style={styles.status}>Camera off</Text>
            </View>
          )}
        </View>
      </View>

      <View style={[styles.controls, { paddingBottom: insets.bottom + 16 }]}>
        {!!snapshot.notice && <Banner tone="info" message={snapshot.notice} />}
        <View style={styles.row}>
          <Button
            grow
            tone="secondary"
            label={snapshot.muted ? 'Unmute' : 'Mute'}
            onPress={() => LocalLink.setMuted(!snapshot.muted)}
          />
          <Button
            grow
            tone="secondary"
            label={snapshot.cameraOn ? 'Camera off' : 'Camera on'}
            onPress={() => LocalLink.setCameraOn(!snapshot.cameraOn)}
          />
          <Button
            grow
            tone="secondary"
            label="Switch camera"
            disabled={!snapshot.cameraOn}
            onPress={() => LocalLink.switchCamera()}
          />
          <Button
            grow
            tone="danger"
            label="Hang up"
            onPress={() => LocalLink.hangUp()}
          />
        </View>
      </View>
    </View>
  );
}

const styles = StyleSheet.create({
  screen: { flex: 1, justifyContent: 'space-between' },
  placeholder: {
    backgroundColor: colors.surface,
    alignItems: 'center',
    justifyContent: 'center',
  },
  placeholderText: { color: colors.text, fontSize: 18, textAlign: 'center' },
  header: {
    flexDirection: 'row',
    justifyContent: 'space-between',
    paddingHorizontal: 16,
    gap: 12,
  },
  headerText: { flex: 1, alignItems: 'flex-start' },
  time: { color: colors.text, fontSize: 28, fontWeight: '800' },
  status: { color: colors.text, fontSize: 14, textShadowRadius: 4 },
  link: { color: colors.text, fontSize: 14, paddingVertical: 10 },
  preview: { width: 104, height: 156, borderRadius: 12, overflow: 'hidden' },
  fill: { flex: 1 },
  controls: { paddingHorizontal: 16, gap: 10 },
  row: { flexDirection: 'row', flexWrap: 'wrap', gap: 10 },
});
