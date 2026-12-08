'use strict';

/**
 * Driver for the Android app: a small CLI around the vendored Baileys modules.
 *
 * stdout carries ONLY JSON lines (one object per line) so the app can parse it.
 * Every other log goes to stderr.
 *
 * Modes:
 *   link-qr      --session <dir>                     print the QR string, wait until linked
 *   link-pairing --session <dir> --phone <digits>    print the pairing code, wait until linked
 *   send         --session <dir> --job <job.json>    send one sound sticker, print the result
 *   groups       --session <dir>                     list participating groups
 *   status       --session <dir>                     report link state
 *
 * Job file (send): { chatJid, webp, ogg, seconds, waveformB64 }.
 * waveformB64 is 64 bytes (0-100) computed by the app while encoding.
 */

const fs = require('node:fs');
const path = require('node:path');

// stdout is a machine channel: all human logs go to stderr.
const toStderr = (...args) => process.stderr.write(`${args.map(String).join(' ')}\n`);
console.log = toStderr;
console.info = toStderr;
console.warn = toStderr;
console.error = toStderr;

const { silenceSignalSessionDumps } = require('./driver-src/logger');
silenceSignalSessionDumps();

const { createConnection } = require('./driver-src/connection');
const { sendSoundSticker } = require('./driver-src/send');
const { describeError } = require('./driver-src/retry');

const emit = (obj) => process.stdout.write(`${JSON.stringify(obj)}\n`);
const fail = (message, code = 1) => { emit({ type: 'error', error: message }); process.exit(code); };

function parseArgs(argv) {
    const out = { _: [] };
    for (let i = 0; i < argv.length; i++) {
        const arg = argv[i];
        if (arg.startsWith('--')) {
            const key = arg.slice(2);
            out[key] = argv[i + 1] && !argv[i + 1].startsWith('--') ? argv[++i] : true;
        } else out._.push(arg);
    }
    return out;
}

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

/**
 * Waits until the connection reports open, gives up on a stopped connection.
 *
 * @param {ReturnType<typeof createConnection>} connection
 * @param {number} timeoutMs
 * @returns {Promise<string | null>} Own JID when open, else null.
 */
async function waitForLinked(connection, timeoutMs) {
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
        if (connection.isOpen) return connection.socket && connection.socket.user ? connection.socket.user.id : '';
        if (connection.status.state === 'stopped') return null;
        await sleep(500);
    }
    return null;
}

function requireSession(sessionDir) {
    if (!sessionDir) fail('missing --session <dir>');
    if (!fs.existsSync(path.join(sessionDir, 'creds.json'))) {
        emit({ type: 'error', error: 'not linked: no session yet, link the account first' });
        process.exit(3);
    }
}

async function main() {
    const args = parseArgs(process.argv.slice(2));
    const mode = args._[0];
    const sessionDir = args.session;
    if (!mode) fail('usage: driver.cjs <link-qr|link-pairing|send|groups|status> --session <dir> [...]');
    if (!sessionDir) fail('missing --session <dir>');

    if (mode === 'link-qr' || mode === 'link-pairing') {
        const phone = mode === 'link-pairing' ? String(args.phone || '').replace(/\D/g, '') : undefined;
        if (mode === 'link-pairing' && !phone) fail('missing --phone <digits> for pairing');
        const connection = createConnection({
            config: { sessionDir, pairingNumber: phone, command: '!a' },
            onMessages: () => { /* incoming messages are ignored: the app drives sends */ },
            onQr: (qr) => emit({ type: 'qr', qr }),
            onPairingCode: (code) => emit({ type: 'pairing', code })
        });
        await connection.start();
        const jid = await waitForLinked(connection, 180_000);
        if (!jid && connection.status.state === 'stopped') fail('connection stopped: logged out or forbidden, link again');
        if (jid === null) fail('timed out waiting for the account to link (180s)');
        emit({ type: 'linked', jid });
        connection.stop();
        process.exit(0);
    }

    if (mode === 'send') {
        requireSession(sessionDir);
        const jobPath = args.job;
        if (!jobPath || !fs.existsSync(jobPath)) fail('missing --job <job.json>');
        const job = JSON.parse(fs.readFileSync(jobPath, 'utf8'));
        for (const key of ['chatJid', 'webp', 'ogg', 'seconds', 'waveformB64']) {
            if (job[key] === undefined) fail(`job is missing "${key}"`);
        }
        const connection = createConnection({
            config: { sessionDir, command: '!a' },
            onMessages: () => { /* ignored */ }
        });
        await connection.start();
        try {
            const result = await sendSoundSticker(connection, job.chatJid, {
                webpPath: job.webp,
                oggPath: job.ogg,
                seconds: Number(job.seconds),
                waveform: Uint8Array.from(Buffer.from(job.waveformB64, 'base64'))
            });
            emit({ type: 'sent', id: result.sticker && result.sticker.fileSha256
                ? Buffer.from(result.sticker.fileSha256).toString('base64') : null });
        } catch (error) {
            fail(`send failed: ${describeError(error)}`);
        } finally {
            connection.stop();
        }
        process.exit(0);
    }

    if (mode === 'groups') {
        requireSession(sessionDir);
        const connection = createConnection({
            config: { sessionDir, command: '!a' },
            onMessages: () => { /* ignored */ }
        });
        await connection.start();
        try {
            const sock = await connection.waitForOpen(60_000);
            const all = await sock.groupFetchAllParticipating();
            const groups = Object.values(all || {}).map((g) => ({ id: g.id, subject: g.subject || '' }));
            emit({ type: 'groups', groups });
        } catch (error) {
            fail(`could not list groups: ${describeError(error)}`);
        } finally {
            connection.stop();
        }
        process.exit(0);
    }

    if (mode === 'status') {
        if (!fs.existsSync(path.join(sessionDir, 'creds.json'))) {
            emit({ type: 'status', state: 'unlinked' });
            process.exit(0);
        }
        const connection = createConnection({
            config: { sessionDir, command: '!a' },
            onMessages: () => { /* ignored */ }
        });
        await connection.start();
        const jid = await waitForLinked(connection, 30_000);
        emit({ type: 'status', state: jid === null ? 'offline' : 'open', jid: jid || undefined });
        connection.stop();
        process.exit(0);
    }

    fail(`unknown mode "${mode}"`);
}

main().catch((error) => fail(`driver crashed: ${describeError(error)}`));
