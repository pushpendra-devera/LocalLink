import { useEffect, useState } from 'react';
import {
  BackHandler,
  KeyboardAvoidingView,
  Linking,
  Pressable,
  ScrollView,
  StatusBar,
  StyleSheet,
  View,
} from 'react-native';
import { SafeAreaProvider, SafeAreaView } from 'react-native-safe-area-context';

import { screenFor, type Screen } from './src/model';
import LocalLink, { type NativeSnapshot } from './src/native/NativeLocalLink';
import { requestCallPermissions } from './src/permissions';
import { ActiveCall, Incoming, Outgoing } from './src/screens/Call';
import { Client, Home, Host, Join } from './src/screens/Lobby';
import { Banner, Button, colors } from './src/ui';
import { useSnapshot } from './src/useSnapshot';

export default function App() {
  return (
    <SafeAreaProvider>
      <StatusBar barStyle="light-content" />
      <Root />
    </SafeAreaProvider>
  );
}

function Root() {
  const snapshot = useSnapshot();
  const [joinOpen, setJoinOpen] = useState(false);
  const [permission, setPermission] = useState<'denied' | 'blocked' | null>(
    null,
  );
  const screen = screenFor(snapshot, joinOpen);

  const openJoin = () => {
    setJoinOpen(true);
    LocalLink.startDiscovery();
  };
  const closeJoin = () => {
    setJoinOpen(false);
    LocalLink.stopDiscovery();
  };

  // Once the client role exists the join form is done with.
  useEffect(() => {
    if (snapshot.role !== 'NONE') {
      setJoinOpen(false);
    }
  }, [snapshot.role]);

  const withPermissions = async (action: () => void) => {
    const outcome = await requestCallPermissions();
    setPermission(outcome === 'granted' ? null : outcome);
    if (outcome === 'granted') {
      action();
    }
  };

  useBackButton(screen, closeJoin);

  if (screen === 'call') {
    return (
      <View style={styles.root}>
        <ActiveCall snapshot={snapshot} />
      </View>
    );
  }

  return (
    <SafeAreaView style={styles.root}>
      <KeyboardAvoidingView behavior="padding" style={styles.root}>
        <ScrollView
          keyboardShouldPersistTaps="handled"
          contentContainerStyle={styles.content}
        >
          <Messages snapshot={snapshot} />
          {permission && (
            <>
              <Banner
                tone="error"
                message={
                  permission === 'blocked'
                    ? 'Camera and microphone are blocked. Allow them in Settings, then try again.'
                    : 'Camera and microphone are needed for a call. Try again and tap Allow.'
                }
              />
              {permission === 'blocked' && (
                <Button
                  label="Open Settings"
                  tone="secondary"
                  onPress={() => Linking.openSettings()}
                />
              )}
            </>
          )}
          {screen === 'home' && <Home snapshot={snapshot} onJoin={openJoin} />}
          {screen === 'join' && <Join snapshot={snapshot} onBack={closeJoin} />}
          {screen === 'host' && <Host snapshot={snapshot} />}
          {screen === 'client' && (
            <Client
              snapshot={snapshot}
              onCall={() => withPermissions(() => LocalLink.startCall())}
            />
          )}
          {screen === 'incoming' && (
            <Incoming
              snapshot={snapshot}
              onAccept={() => withPermissions(() => LocalLink.acceptCall())}
            />
          )}
          {screen === 'outgoing' && <Outgoing />}
        </ScrollView>
      </KeyboardAvoidingView>
    </SafeAreaView>
  );
}

function Messages({ snapshot }: { snapshot: NativeSnapshot }) {
  if (!snapshot.error && !snapshot.notice) {
    return null;
  }
  return (
    <Pressable
      accessibilityHint="Dismisses the message"
      onPress={() => LocalLink.dismissNotice()}
      style={styles.messages}
    >
      {!!snapshot.error && <Banner tone="error" message={snapshot.error} />}
      {!!snapshot.notice && <Banner tone="info" message={snapshot.notice} />}
    </Pressable>
  );
}

/** Back never silently drops a live call, and never strands a running server. */
function useBackButton(screen: Screen, closeJoin: () => void) {
  useEffect(() => {
    const subscription = BackHandler.addEventListener(
      'hardwareBackPress',
      () => {
        switch (screen) {
          case 'home':
            return false;
          case 'join':
            closeJoin();
            break;
          case 'host':
            LocalLink.stopHost();
            break;
          case 'client':
            LocalLink.leave();
            break;
          case 'incoming':
            LocalLink.rejectCall();
            break;
          case 'outgoing':
            LocalLink.cancelCall();
            break;
          case 'call':
            break; // use Hang up
        }
        return true;
      },
    );
    return () => subscription.remove();
  });
}

const styles = StyleSheet.create({
  root: { flex: 1, backgroundColor: colors.background },
  messages: { gap: 8 },
  content: { flexGrow: 1, padding: 20, gap: 14 },
});
