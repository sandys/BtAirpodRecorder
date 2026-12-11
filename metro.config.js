const {getDefaultConfig, mergeConfig} = require('@react-native/metro-config');

/**
 * Metro configuration.
 * The decompiled evidence directories (sources/, smali/, resources/) are
 * excluded from the Metro file watcher so they are never bundled or crawled.
 *
 * https://reactnative.dev/docs/metro
 * @type {import('@react-native/metro-config').MetroConfig}
 */
const config = {
  resolver: {
    blockList: [
      /\/sources\/.*/,
      /\/smali\/.*/,
      /\/resources\/.*/,
      /\/\.study\/.*/,
    ],
  },
};

module.exports = mergeConfig(getDefaultConfig(__dirname), config);
