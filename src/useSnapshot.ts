import { useEffect, useState } from 'react';

import { emptySnapshot } from './model';
import LocalLink, { type NativeSnapshot } from './native/NativeLocalLink';

/** Mirrors the Kotlin controller's state. JavaScript never edits it. */
export function useSnapshot(): NativeSnapshot {
  const [snapshot, setSnapshot] = useState(emptySnapshot);
  useEffect(() => {
    let live = true;
    let received = false;
    const subscription = LocalLink.onSnapshot(next => {
      received = true;
      setSnapshot(next);
    });
    LocalLink.getSnapshot().then(current => {
      // An event that arrived first is newer than this one-off read.
      if (live && !received) {
        setSnapshot(current);
      }
    });
    return () => {
      live = false;
      subscription.remove();
    };
  }, []);
  return snapshot;
}

/** Counts up locally between snapshots, anchored to the native elapsed time. */
export function useElapsed(activeForMs: number): number {
  const [elapsed, setElapsed] = useState(activeForMs);
  const live = activeForMs > 0;
  useEffect(() => {
    setElapsed(activeForMs);
    if (!live) {
      return;
    }
    const start = Date.now() - activeForMs;
    const timer = setInterval(() => setElapsed(Date.now() - start), 500);
    return () => clearInterval(timer);
  }, [activeForMs, live]);
  return elapsed;
}
