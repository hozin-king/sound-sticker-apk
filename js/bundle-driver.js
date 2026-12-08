'use strict';

/**
 * Bundles the Android driver and its vendored Baileys modules into one
 * CommonJS file (dist/driver.cjs) that the app runs with the embedded Node.
 * Same idea as the bot's own bundle.js, but the entry is driver.js, so no
 * FFmpeg and no bot loop are pulled in: the app encodes, the driver only
 * links and sends.
 */

const path = require('node:path');
const esbuild = require('esbuild');

const root = __dirname;

esbuild.build({
    entryPoints: [path.join(root, 'driver.js')],
    outfile: path.join(root, 'dist', 'driver.cjs'),
    bundle: true,
    platform: 'node',
    format: 'cjs',
    target: 'node22',
    external: ['sharp', 'jimp', 'link-preview-js', 'audio-decode'],
    logLevel: 'warning'
}).then(() => console.log('Bundle written to dist/driver.cjs'))
    .catch(() => process.exit(1));
