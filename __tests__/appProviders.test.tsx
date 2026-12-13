/** AppProviders: status bar stays visible and its icon colour follows the system colour scheme. */
import React from 'react';
import {StatusBar, Text} from 'react-native';
import {act, create} from 'react-test-renderer';
import {AppProviders} from '../src/AppProviders';
import {darkTheme, lightTheme, themeFor} from '../src/theme';

jest.mock('react-native/Libraries/Utilities/useColorScheme', () => ({__esModule: true, default: jest.fn()}));

function statusBarProps(scheme: 'light' | 'dark'): {barStyle?: string; translucent?: boolean} {
  (jest.requireMock('react-native/Libraries/Utilities/useColorScheme') as {default: jest.Mock}).default
    .mockReturnValue(scheme);
  let renderer!: ReturnType<typeof create>;
  act(() => {
    renderer = create(<AppProviders><Text>child</Text></AppProviders>);
  });
  const props = {...renderer.root.findByType(StatusBar).props};
  act(() => renderer.unmount());
  return props;
}

describe('AppProviders', () => {
  it('uses dark icons on the light theme and light icons on the dark theme, keeping the bar visible', () => {
    expect(statusBarProps('light')).toMatchObject({barStyle: 'dark-content', translucent: true});
    expect(statusBarProps('dark')).toMatchObject({barStyle: 'light-content', translucent: true});
  });

  it('selects the Material 3 theme from the colour scheme', () => {
    expect(themeFor('dark')).toBe(darkTheme);
    expect(themeFor('light')).toBe(lightTheme);
    expect(themeFor(null)).toBe(lightTheme);
    expect(lightTheme.colors.primary).not.toBe(darkTheme.colors.primary);
  });
});
