const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');

const reported = [];
class Request { constructor(url) { this.url = url; } }
class XHR {
    open() {}
    send() { this.responseType = 'json'; this.response = this.responseValue; this.listener?.(); }
    addEventListener(name, callback) { this.listener = callback; }
}
const mail = 'https://mail.yandex.ru';
const listeners = {};
let configText = null;
const context = {
    URL, Request, XMLHttpRequest: XHR, WeakMap,
    location: { href: mail + '/', origin: mail },
    document: {
        getElementById: name => name === 'test-config' && configText !== null ? { textContent: configText } : null,
        addEventListener: (event, callback) => { listeners[event] = callback; },
    },
    addEventListener: (event, callback) => { listeners[event] = callback; },
    yamailConfigSource: { elementId: 'test-config', globalName: 'testConfig' },
    yamailSession: { postMessage: value => reported.push(JSON.parse(value)) },
    fetch: async () => ({ headers: { get: () => 'application/json' }, clone: () => ({ text: async () => JSON.stringify({ models: [{ data: { uid: '7', ckey: 'fresh-key', content: 'mail-body' } }], uid: '7' }) }) }),
};
context.window = context; context.top = context;
vm.createContext(context);
const script = fs.readFileSync('app/src/main/assets/mail-session.js', 'utf8');
vm.runInContext(script, context);
const input = JSON.stringify({ models: [], _uid: '7', _ckey: 'request-key', to: 'private@example.invalid', send: 'private-mail-body' });
const request = new XHR();
request.open('POST', mail + '/models');
request.responseValue = { models: [{ data: { uid: '7', ckey: 'response-key', body: 'mail-body' } }], uid: '7' };
request.send(input);
assert.equal(reported.length, 3);
assert.equal(reported[0].ckey, 'request-key');
assert.equal(reported[2].ckey, 'response-key');
assert(!JSON.stringify(reported).includes('mail-body'));
assert(!JSON.stringify(reported).includes('private@example.invalid'));
const count = reported.length;
const foreign = new XHR(); foreign.open('POST', 'https://other.invalid/models'); foreign.responseValue = request.responseValue; foreign.send(input);
assert.equal(reported.length, count);
const ordinary = new XHR(); ordinary.open('POST', mail + '/other'); ordinary.responseValue = { uid: '99', ckey: 'ignore' }; ordinary.send(JSON.stringify({ password: 'never-read' }));
assert.equal(reported.length, count);
configText = JSON.stringify({ uid: '7', ckey: 'inline-key', version: '1.0', email: 'private@example.invalid', body: 'mail-body', password: 'never-read' });
listeners.DOMContentLoaded();
assert.equal(reported.at(-1).ckey, 'inline-key');
assert.equal(reported.at(-1).version, '1.0');
assert(!JSON.stringify(reported).includes('mail-body'));
assert(!JSON.stringify(reported).includes('private@example.invalid'));
assert(!JSON.stringify(reported).includes('never-read'));
configText = null;
context.testConfig = { uid: '8', ckey: 'global-key' };
const wrappedFetch = context.fetch;
vm.runInContext(script, context);
assert.equal(reported.at(-1).uid, '8');
assert.equal(reported.at(-1).ckey, 'global-key');
assert.equal(context.fetch, wrappedFetch);
const returnedConfig = context.yamailReadConfig();
assert.equal(returnedConfig.uid, '8');
assert.equal(returnedConfig.ckey, 'global-key');
const bridge = context.yamailSession;
delete context.yamailSession;
assert.equal(context.yamailReadConfig().uid, '8');
context.yamailSession = bridge;
delete context.testConfig;
(async () => {
    await context.fetch(new Request(mail + '/models'), { body: input });
    await new Promise(resolve => setImmediate(resolve));
    assert.equal(reported.at(-1).ckey, 'fresh-key');
    const saved = reported.length;
    await context.fetch('https://other.invalid/models', { body: input });
    await new Promise(resolve => setImmediate(resolve));
    assert.equal(reported.length, saved);
    assert(!JSON.stringify(reported).includes('mail-body'));
    console.log('Session bridge: inline/global config without network, late injection, XHR/fetch, origin isolation and metadata-only transfer passed');
})().catch(error => { console.error(error); process.exitCode = 1; });
