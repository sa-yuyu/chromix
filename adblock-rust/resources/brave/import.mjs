// Run with the pinned brave/adblock-resources and brave/uBlock checkout paths.
import { readFileSync, writeFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { pathToFileURL } from 'node:url';

const [brave, upstream] = process.argv.slice(2);
const { builtinScriptlets } = await import(pathToFileURL(resolve(upstream, 'src/js/resources/scriptlets.js')));
const entries = new Map(builtinScriptlets.map(entry => [entry.name, entry]));
const catalog = new Map();

// Fail on upstream source drift so these local adaptations get reviewed.
function replaceExpected(source, before, after, count = 1) {
    if (source.split(before).length !== count + 1) throw new Error('Unexpected source: ' + before);
    return source.replaceAll(before, after);
}

function include(entry) {
    if (catalog.has(entry.name)) return;
    const { name, aliases = [], dependencies = [], fn } = entry;
    const helper = name.endsWith('.fn');
    let source = fn.toString();
    if (name === 'webrtc-if.js') {
        source = replaceExpected(source, 'construct: function(target, args)', 'construct: function(target, args, newTarget)');
        source = replaceExpected(source, 'Reflect.construct(target)', 'Reflect.construct(target, [], newTarget)');
        source = replaceExpected(source, 'Reflect.construct(target, args)', 'Reflect.construct(target, args, newTarget)');
    }
    catalog.set(name, {
        name, aliases, dependencies,
        kind: { mime: helper ? 'fn/javascript' : 'application/javascript' },
        content: Buffer.from(source).toString('base64'),
        permission: Number(Boolean(entry.requiresTrust || name.startsWith('trusted-'))),
    });
    for (const dependency of dependencies) include(entries.get(dependency));
}

for (const entry of builtinScriptlets) {
    if (entry.name.endsWith('.js') && !entry.world && !entry.priority) include(entry);
}
const custom = JSON.parse(readFileSync(resolve(brave, 'dist/resources.json')));
const earlyLanguageReads = new Map([
    ['inmobi-reject.js', 1], ['onetrust-reject-unblock.js', 1],
    ['osano-reject.js', 2], ['zdconsent-reject.js', 1],
]);
for (const resource of custom) {
    // These standalone cookie-consent scripts run in Chrome without Brave APIs.
    if (!/-(?:reject|reject-unblock)\.js$/.test(resource.name)) continue;
    if (catalog.has(resource.name)) throw new Error(resource.name);
    if (earlyLanguageReads.has(resource.name)) {
        const source = Buffer.from(resource.content, 'base64').toString();
        resource.content = Buffer.from(replaceExpected(source, 'doc.documentElement.lang',
            'doc.documentElement?.lang', earlyLanguageReads.get(resource.name))).toString('base64');
    }
    catalog.set(resource.name, resource);
}
writeFileSync(new URL('scriptlets.json', import.meta.url), JSON.stringify([...catalog.values()], null, 2) + '\n');
