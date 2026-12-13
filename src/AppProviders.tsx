import React from 'react';
import {StatusBar, useColorScheme} from 'react-native';
import {PaperProvider} from 'react-native-paper';
import {SafeAreaProvider} from 'react-native-safe-area-context';
import {themeFor} from './theme';

/**
 * Edge-to-edge shell: safe-area insets for every screen, the Material 3 theme
 * (light/dark follows the system) and a Paper portal host for modals/dialogs.
 * The status bar stays visible; its icon colour follows the theme.
 */
export function AppProviders({children}: {children: React.ReactNode}): React.JSX.Element {
  const scheme = useColorScheme();
  const theme = themeFor(scheme);
  return (
    <SafeAreaProvider>
      <PaperProvider theme={theme}>
        <StatusBar
          barStyle={theme.dark ? 'light-content' : 'dark-content'}
          backgroundColor="transparent"
          translucent
        />
        {children}
      </PaperProvider>
    </SafeAreaProvider>
  );
}
