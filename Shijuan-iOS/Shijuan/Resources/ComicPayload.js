// Data parsers for the packed chapter manifests used by the Android sources.
function unzipComicText(input) {
    const alphabet = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';
    let bit = 0;
    function read(count) {
        let number = 0;
        for (let i = 0; i < count; i++, bit++) {
            const value = alphabet.indexOf(input[Math.floor(bit / 6)]);
            if (value < 0 || bit >= input.length * 6) throw Error('Incomplete dictionary');
            number += ((value >> (5 - bit % 6)) & 1) * (2 ** i);
        }
        return number;
    }
    const start = read(2);
    if (start > 1) return '';
    let last = String.fromCharCode(read(start === 0 ? 8 : 16));
    const words = ['', '', '', last], result = [last];
    let bits = 3, remaining = 4, length = 1;
    function grow() {
        if (--remaining === 0) { remaining = 2 ** bits; bits++; }
    }
    while (length < 4 * 1024 * 1024) {
        let n = read(bits);
        if (n === 2) return result.join('');
        if (n < 2) {
            words.push(String.fromCharCode(read(n === 0 ? 8 : 16)));
            n = words.length - 1;
            grow();
        }
        const next = n === words.length ? last + last[0] : words[n];
        if (!next) throw Error('Invalid dictionary index');
        result.push(next);
        length += next.length;
        words.push(last + next[0]);
        last = next;
        grow();
    }
    throw Error('Dictionary too large');
}

function comicImagePaths(html) {
    function unquote(s) {
        return s.replace(/\\(u[\da-f]{4}|x[\da-f]{2}|['"\\/])/gi, (_, ch) =>
            ch.length > 1 ? String.fromCharCode(parseInt(ch.slice(1), 16)) : ch);
    }
    function images(text) {
        const list = /\bnewImgs\s*=\s*\[([^\]]*)\]/.exec(text);
        if (list) return Array.from(list[1].matchAll(/(['"])(.*?)\1/g), m => unquote(m[2])).filter(s => /^(?:https?:)?\/\//.test(s));
        const manifest = /\(\s*(\{\s*"[\s\S]*?\})\s*\)/.exec(text);
        if (!manifest) return [];
        let obj;
        try { obj = JSON.parse(manifest[1]); } catch (_) { return []; }
        const files = obj.files || obj.b, sig = obj.sl || obj.v;
        if (!Array.isArray(files) || typeof obj.path !== 'string') return [];
        const query = sig && sig.e && sig.m ? '?e=' + encodeURIComponent(sig.e) + '&m=' + encodeURIComponent(sig.m) : '';
        return files.filter(f => typeof f === 'string').map(f => 'https://i.hamreus.com/' + [obj.path, f].map(s => s.replace(/^\/+|\/+$/g, '')).filter(Boolean).join('/') + query);
    }
    const direct = images(html);
    if (direct.length) return direct;
    const calls = /\}\s*\(\s*'((?:\\.|[^'\\])*)'\s*,\s*(\d+)\s*,\s*(\d+)\s*,\s*(['"])((?:\\.|(?!\4)[^\\])*)\4\s*(\.\s*split\s*\(|[.\[])/g;
    const alphabet = '0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ';
    for (const match of html.matchAll(calls)) {
        const radix = Number(match[2]), count = Number(match[3]);
        if (radix < 2 || radix > 62 || count > 65536) continue;
        const dictionary = (match[6].includes('split') ? unquote(match[5]) : unzipComicText(match[5])).split('|');
        const words = new Map();
        dictionary.slice(0, count).forEach((word, index) => {
            let key = '', n = index;
            do { key = alphabet[n % radix] + key; n = Math.floor(n / radix); } while (n);
            if (word) words.set(key, word);
        });
        const decoded = unquote(match[1]).replace(/\b[0-9a-zA-Z]+\b/g, token => words.get(token) || token);
        const paths = images(decoded);
        if (paths.length) return paths;
    }
    return [];
}

function baoziStateImages(html) {
    const urls = [];
    for (const match of html.matchAll(/<amp-state\b[^>]*\bid=["']chapter[^"']*Src["'][^>]*>\s*<script\b[^>]*>([\s\S]*?)<\/script>/gi)) {
        try {
            const state = JSON.parse(match[1]);
            if (typeof state.url === 'string') urls.push(state.url);
        } catch (_) { /* A broken placeholder does not invalidate the other images. */ }
    }
    return urls;
}
