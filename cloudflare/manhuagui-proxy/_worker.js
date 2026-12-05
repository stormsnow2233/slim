// Cloudflare Pages advanced mode: reverse proxy for 漫画柜 (m.manhuagui.com).
const UPSTREAMS = ["https://m.manhuagui.com", "https://www.manhuagui.com"];

const PASS_HEADERS = [
  "content-type",
  "cache-control",
  "etag",
  "last-modified",
];

function isAllowedImageHost(host) {
  const h = (host || "").toLowerCase();
  return (
    h.endsWith("hamreus.com") ||
    h.endsWith("mhgui.com") ||
    h.endsWith("manhuagui.com")
  );
}

async function handleImageProxy(url) {
  const raw = url.searchParams.get("u") || "";
  let target;
  try {
    target = new URL(raw);
  } catch {
    return new Response("invalid url", { status: 400 });
  }
  if (!isAllowedImageHost(target.host)) {
    return new Response("forbidden host", { status: 403 });
  }
  const resp = await fetch(target.toString(), {
    headers: {
      "User-Agent":
        "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36",
      Referer: "https://m.manhuagui.com/",
      Accept: "image/avif,image/webp,image/apng,image/*,*/*;q=0.8",
    },
    signal: AbortSignal.timeout(12000),
    cf: { cacheTtl: 86400 },
  });
  const outHeaders = new Headers();
  for (const name of PASS_HEADERS) {
    const val = resp.headers.get(name);
    if (val) outHeaders.set(name, val);
  }
  outHeaders.set("Access-Control-Allow-Origin", "*");
  outHeaders.set("X-Manhuagui-Proxy", "shijuan-pages");
  return new Response(resp.body, { status: resp.status, headers: outHeaders });
}

async function forwardPage(request, url, origin) {
  const target = new URL(url.pathname + url.search, origin);
  const headers = new Headers({
    "User-Agent":
      "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36",
    Accept:
      "text/html,application/xhtml+xml,application/xml;q=0.9,image/webp,*/*;q=0.8",
    "Accept-Language": "zh-CN,zh;q=0.9,en;q=0.8",
    Referer: origin + "/",
  });
  const upstream = await fetch(target.toString(), {
    method: "GET",
    headers,
    signal: AbortSignal.timeout(10000),
    redirect: "follow",
    cf: { cacheTtl: 60 },
  });
  const outHeaders = new Headers();
  for (const name of PASS_HEADERS) {
    const val = upstream.headers.get(name);
    if (val) outHeaders.set(name, val);
  }
  outHeaders.set("Access-Control-Allow-Origin", "*");
  outHeaders.set("X-Manhuagui-Proxy", "shijuan-pages");
  outHeaders.set("X-Upstream", target.host);
  return new Response(upstream.body, {
    status: upstream.status,
    headers: outHeaders,
  });
}

export default {
  async fetch(request) {
    const url = new URL(request.url);
    if (request.method === "OPTIONS") {
      return new Response(null, {
        status: 204,
        headers: {
          "Access-Control-Allow-Origin": "*",
          "Access-Control-Allow-Methods": "GET, HEAD, OPTIONS",
          "Access-Control-Allow-Headers": "*",
        },
      });
    }
    if (url.pathname === "/_img") {
      return handleImageProxy(url);
    }

    let lastResp = null;
    let lastErr = null;
    for (const origin of UPSTREAMS) {
      try {
        const resp = await forwardPage(request, url, origin);
        if (resp.status < 500 && resp.status !== 403) {
          return resp;
        }
        lastResp = resp;
      } catch (err) {
        lastErr = err;
      }
    }
    if (lastResp) return lastResp;
    return new Response(
      JSON.stringify({
        error: "manhuagui upstreams unavailable",
        detail: String(lastErr || ""),
      }),
      {
        status: 502,
        headers: { "Content-Type": "application/json; charset=utf-8" },
      }
    );
  },
};
