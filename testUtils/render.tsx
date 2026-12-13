/** Small helpers shared by the App-level render tests. */
import React from 'react';
import {act, create} from 'react-test-renderer';
import type {ReactTestInstance, ReactTestRenderer} from 'react-test-renderer';
import App from '../App';
import {RecorderStatePhase as Phase} from '../src/types';
import type {RecorderState} from '../src/types';

export function makeState(
  phase: Phase,
  extra: Partial<RecorderState> & {requested?: string | null} = {},
): RecorderState {
  const {requested = null, ...rest} = extra;
  return {
    phase,
    engine: null,
    route: {
      requestedStableId: requested,
      communicationStableId: null,
      recorderRoutedStableId: null,
      verifiedOnRequestedDevice: phase === Phase.RECORDING,
      awaitingCommunicationConfirmation: false,
    },
    outputFilePath: null,
    elapsedMs: 0,
    errorCode: null,
    errorMessage: null,
    ...rest,
  };
}

export async function flush(): Promise<void> {
  await act(async () => {
    for (let i = 0; i < 10; i += 1) {
      await Promise.resolve();
    }
  });
}

export async function mountApp(): Promise<ReactTestRenderer> {
  let renderer!: ReactTestRenderer;
  await act(async () => {
    renderer = create(<App />);
  });
  await flush();
  return renderer;
}

/** Host + composite nodes carrying exactly this accessibilityLabel. */
export function byLabel(root: ReactTestInstance, label: string | RegExp): ReactTestInstance[] {
  return root.findAll(n => typeof n.props.accessibilityLabel === 'string' &&
    (typeof label === 'string' ? n.props.accessibilityLabel === label : label.test(n.props.accessibilityLabel)));
}

export function pressableByLabel(root: ReactTestInstance, label: string | RegExp): ReactTestInstance {
  const found = byLabel(root, label).find(n => typeof n.props.onPress === 'function');
  if (!found) {
    throw new Error(`no pressable labelled ${String(label)}`);
  }
  return found;
}

export function switchByLabel(root: ReactTestInstance, label: string | RegExp): ReactTestInstance {
  const found = byLabel(root, label).find(n => typeof n.props.onValueChange === 'function');
  if (!found) {
    throw new Error(`no switch labelled ${String(label)}`);
  }
  return found;
}

/** A control is disabled when Paper marks it so (accessibilityState / disabled prop on any node). */
export function isDisabled(root: ReactTestInstance, label: string): boolean {
  const nodes = byLabel(root, label);
  if (nodes.length === 0) {
    throw new Error(`no node labelled ${label}`);
  }
  return nodes.some(n => n.props.disabled === true || n.props.accessibilityState?.disabled === true);
}

export async function press(root: ReactTestInstance, label: string | RegExp): Promise<void> {
  const target = pressableByLabel(root, label);
  await act(async () => target.props.onPress());
  await flush();
}

/** All rendered text (document order). */
export function textDump(r: ReactTestRenderer): string {
  return r.root
    .findAll(n => (n.type as unknown) === 'Text')
    .flatMap(n => n.children.filter((c): c is string => typeof c === 'string'))
    .join('\n');
}

export async function emit(
  listeners: Record<string, Set<(payload: unknown) => void>>,
  event: string,
  payload: unknown,
): Promise<void> {
  await act(async () => {
    listeners[event]?.forEach(listener => listener(payload));
  });
  await flush();
}
