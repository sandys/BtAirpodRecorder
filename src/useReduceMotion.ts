import {useEffect, useState} from 'react';
import {AccessibilityInfo} from 'react-native';

/** True when the system "remove animations" setting is on (live-updating). */
export function useReduceMotion(): boolean {
  const [reduce, setReduce] = useState(false);
  useEffect(() => {
    let alive = true;
    AccessibilityInfo.isReduceMotionEnabled?.()
      .then(value => alive && setReduce(value))
      .catch(() => undefined);
    const subscription = AccessibilityInfo.addEventListener?.('reduceMotionChanged', value => {
      if (alive) {
        setReduce(value);
      }
    });
    return () => {
      alive = false;
      subscription?.remove();
    };
  }, []);
  return reduce;
}
