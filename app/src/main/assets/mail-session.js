(() => {
    if (window !== window.top) return;
    if (window.yamailObserved) { window.yamailReadConfig(); return; }
    window.yamailObserved = true;
    const report = value => {
        if (!value || typeof value !== 'object') return {};
        const out = {};
        for (const [source, target] of [['_uid', 'uid'], ['uid', 'uid'], ['_ckey', 'ckey'], ['ckey', 'ckey'], ['_service', 'service'], ['_version', 'version'], ['version', 'version']]) {
            if (typeof value[source] === 'string' || typeof value[source] === 'number') out[target] = String(value[source]);
        }
        if (Object.keys(out).length && window.yamailSession) window.yamailSession.postMessage(JSON.stringify(out));
        return out;
    };
    window.yamailReadConfig = () => {
        const source = window.yamailConfigSource || {};
        let metadata = {};
        const element = source.elementId && document.getElementById(source.elementId);
        const text = element && element.textContent;
        if (typeof text === 'string' && text.length <= 2 * 1024 * 1024) {
            try { metadata = report(JSON.parse(text)); } catch (_) { /* The configuration may still be loading. */ }
        }
        const global = source.globalName && window[source.globalName];
        if (global && typeof global === 'object') metadata = report(global);
        return metadata;
    };
    window.yamailReadConfig();
    document.addEventListener('DOMContentLoaded', window.yamailReadConfig, { once: true });
    window.addEventListener('load', window.yamailReadConfig, { once: true });
    const observe = value => {
        if (!value || !Array.isArray(value.models)) return;
        report(value);
        for (const model of value.models) {
            if (model.data && typeof model.data === 'object' && typeof model.data.ckey === 'string') report(model.data);
        }
    };
    const parse = value => {
        if (typeof value !== 'string' || value.length > 8 * 1024 * 1024) return;
        try { observe(JSON.parse(value)); } catch (_) { /* Non-JSON browser traffic. */ }
    };
    const originalFetch = window.fetch;
    window.fetch = function(input, init) {
        const url = new URL(input instanceof Request ? input.url : String(input), location.href);
        if (url.origin === location.origin && init) parse(init.body);
        return originalFetch.apply(this, arguments).then(response => {
            if (url.origin === location.origin && (response.headers.get('content-type') || '').includes('json')) response.clone().text().then(parse).catch(() => {});
            return response;
        });
    };
    const open = XMLHttpRequest.prototype.open;
    const send = XMLHttpRequest.prototype.send;
    const origins = new WeakMap();
    XMLHttpRequest.prototype.open = function(method, url) {
        origins.set(this, new URL(url, location.href).origin);
        return open.apply(this, arguments);
    };
    XMLHttpRequest.prototype.send = function(body) {
        if (origins.get(this) === location.origin) {
            parse(body);
            this.addEventListener('load', () => {
                if (this.responseType === 'json') observe(this.response);
                else if (!this.responseType || this.responseType === 'text') parse(this.responseText);
            });
        }
        return send.apply(this, arguments);
    };
})();
