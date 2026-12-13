/* eslint-env jest */
// Official safe-area mock (zero insets, plain views).
jest.mock('react-native-safe-area-context', () =>
  require('react-native-safe-area-context/jest/mock').default,
);

// Paper resolves react-native-vector-icons/MaterialCommunityIcons at runtime. The real
// module is untranspiled ESM and needs the native font, so render the icon name as text.
jest.mock('react-native-vector-icons/MaterialCommunityIcons', () => {
  const {createElement} = require('react');
  const {Text} = require('react-native');
  const Icon = ({name}) => createElement(Text, {accessible: false}, `icon:${name}`);
  return {__esModule: true, default: Icon};
});
