module.exports = {
  root: true,
  extends: '@react-native',
  rules: {
    // Paper's icon slots (List.Item left/right, Card.Title left) are render props.
    'react/no-unstable-nested-components': ['warn', {allowAsProps: true}],
  },
  ignorePatterns: ['sources/', 'smali/', 'resources/', 'android/', '.study/', 'node_modules/'],
};
