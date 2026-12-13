import React from 'react';
import {StyleSheet, View} from 'react-native';
import {Card, List, RadioButton, Switch, Text, useTheme} from 'react-native-paper';
import {kindLabel} from '../deviceSelection';
import type {AudioDeviceIdentity} from '../types';

export function messageOf(value: unknown): string {
  return value instanceof Error ? value.message : String(value);
}

export function iconForKind(kind: string): string {
  switch (kind) {
    case 'Built-in':
      return 'cellphone';
    case 'Bluetooth':
    case 'Bluetooth LE':
      return 'bluetooth-audio';
    case 'USB':
      return 'usb';
    default:
      return 'headset';
  }
}

export function Section({title, icon, children, padded = true}: {
  title: string;
  icon: string;
  children: React.ReactNode;
  padded?: boolean;
}): React.JSX.Element {
  return (
    <Card mode="contained">
      <Card.Title
        title={title}
        titleVariant="titleMedium"
        titleNumberOfLines={2}
        left={props => <List.Icon {...props} icon={icon} />}
      />
      {padded ? <Card.Content style={shared.sectionBody}>{children}</Card.Content> : <View>{children}</View>}
    </Card>
  );
}

export function KeyValue({label, value}: {label: string; value: string}): React.JSX.Element {
  return (
    <List.Item
      title={label}
      description={value}
      descriptionNumberOfLines={4}
      descriptionStyle={shared.mono}
      style={shared.compactItem}
    />
  );
}

export function SwitchItem({label, value, onToggle}: {
  label: string;
  value: boolean;
  onToggle: () => void;
}): React.JSX.Element {
  return (
    <List.Item
      title={label}
      onPress={onToggle}
      right={() => <Switch value={value} onValueChange={onToggle} accessibilityLabel={label} />}
    />
  );
}

export function ChoiceAccordion<T extends string | number>({title, icon, values, active, choose}: {
  title: string;
  icon: string;
  values: readonly T[];
  active: T;
  choose: (value: T) => void;
}): React.JSX.Element {
  return (
    <List.Accordion
      title={title}
      titleNumberOfLines={2}
      description={String(active)}
      left={props => <List.Icon {...props} icon={icon} />}>
      <RadioButton.Group
        value={String(active)}
        onValueChange={next => {
          const match = values.find(value => String(value) === next);
          if (match !== undefined) {
            choose(match);
          }
        }}>
        {values.map(value => (
          <RadioButton.Item key={String(value)} label={String(value)} value={String(value)} />
        ))}
      </RadioButton.Group>
    </List.Accordion>
  );
}

export function DeviceLine({device}: {device: AudioDeviceIdentity}): React.JSX.Element {
  return (
    <List.Item
      title={device.productName}
      description={`${device.kind} \u2014 ${device.stableId}`}
      descriptionNumberOfLines={2}
      descriptionStyle={shared.mono}
      left={props => <List.Icon {...props} icon={iconForKind(kindLabel(device.kind))} />}
    />
  );
}

export function Hint({children}: {children: React.ReactNode}): React.JSX.Element {
  const theme = useTheme();
  return <Text variant="bodySmall" style={{color: theme.colors.onSurfaceVariant}}>{children}</Text>;
}

export const shared = StyleSheet.create({
  flex: {flex: 1},
  row: {flexDirection: 'row', flexWrap: 'wrap', gap: 8, alignItems: 'center', marginTop: 8},
  sectionBody: {gap: 4},
  sectionActions: {padding: 12, flexDirection: 'row'},
  accordionBody: {paddingHorizontal: 16, paddingBottom: 12},
  compactItem: {paddingVertical: 2},
  mono: {fontFamily: 'monospace', fontSize: 12},
});
