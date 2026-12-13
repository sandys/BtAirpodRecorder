import {MD3DarkTheme, MD3LightTheme} from 'react-native-paper';
import type {MD3Theme} from 'react-native-paper';
import type {RecorderEventSeverity} from './types';

/** Brand colour of the app (Material 3 primary). */
export const BRAND_PRIMARY_LIGHT = '#0B57D0';
export const BRAND_PRIMARY_DARK = '#A8C7FA';

export const lightTheme: MD3Theme = {
  ...MD3LightTheme,
  colors: {
    ...MD3LightTheme.colors,
    primary: BRAND_PRIMARY_LIGHT,
    onPrimary: '#FFFFFF',
    primaryContainer: '#D3E3FD',
    onPrimaryContainer: '#041E49',
    secondaryContainer: '#D3E3FD',
    onSecondaryContainer: '#041E49',
  },
};

export const darkTheme: MD3Theme = {
  ...MD3DarkTheme,
  colors: {
    ...MD3DarkTheme.colors,
    primary: BRAND_PRIMARY_DARK,
    onPrimary: '#062E6F',
    primaryContainer: '#0842A0',
    onPrimaryContainer: '#D3E3FD',
    secondaryContainer: '#0842A0',
    onSecondaryContainer: '#D3E3FD',
  },
};

export function themeFor(scheme: 'light' | 'dark' | null | undefined): MD3Theme {
  return scheme === 'dark' ? darkTheme : lightTheme;
}

/** Colour for an event severity, from the active theme (warning is amber in both modes). */
export function severityTone(theme: MD3Theme, severity: RecorderEventSeverity): string {
  switch (severity) {
    case 'error':
      return theme.colors.error;
    case 'warning':
      return theme.dark ? '#FDD663' : '#B26A00';
    default:
      return theme.colors.primary;
  }
}

/** Paper (MaterialCommunityIcons) icon name for an event severity. */
export function severityIconName(severity: RecorderEventSeverity): string {
  switch (severity) {
    case 'error':
      return 'alert-circle';
    case 'warning':
      return 'alert';
    default:
      return 'information';
  }
}
