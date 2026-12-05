// Cloudflare Pages advanced mode: place this file at the root of the deployed directory.
const upstreams = ["https://www.cdngwc.club", "https://www.cdngwc.net"];
const routes = new Set(["/setting", "/categories/filter", "/search", "/album", "/chapter"]);
const responseHeaders = {
  "Content-Type": "application/json; charset=utf-8",
  "Cache-Control": "no-store",
  "X-JM-Proxy": "shijuan-pages",
};

function errorResponse(status, message, details = {}) {
  return Response.json({ code: status, message, ...details }, { status, headers: responseHeaders });
}

async function forward(request, url, origin) {
  const target = new URL(url.pathname + url.search, origin);
  const headers = new Headers({ Accept: "application/json", Referer: origin + "/" });
  for (const name of ["User-Agent", "token", "tokenparam", "X-JM"]) {
    const value = request.headers.get(name);
    if (value !== null) headers.set(name, value);
  }

  const signal = AbortSignal.timeout(6000);
  try {
    const upstream = await fetch(target, { headers, signal, redirect: "manual", cf: { cacheTtl: -1 } });
    const status = upstream.status;
    const details = { upstream: target.host, upstreamStatus: status };
    if (upstream.headers.get("cf-mitigated") === "challenge") {
      return errorResponse(403, "上游要求访问验证", details);
    }
    const body = await upstream.text();
    let envelope;
    try {
      envelope = JSON.parse(body);
    } catch {
      // An nginx HTML 404 is a failed route; a JSON 404 may be a missing album.
    }
    const isApiResponse = envelope && typeof envelope === "object" && ("data" in envelope || "code" in envelope);
    if (isApiResponse && (upstream.ok || status >= 400)) {
      return new Response(body, { status, headers: responseHeaders });
    }
    const proxyStatus = status >= 400 && status < 500 && status !== 404 ? status : 502;
    return errorResponse(proxyStatus, "上游未返回 JM 接口 JSON", details);
  } catch {
    return errorResponse(signal.aborted ? 504 : 502, signal.aborted ? "上游超时" : "无法连接上游", {
      upstream: target.host,
    });
  }
}

export default {
  async fetch(request) {
    if (request.method !== "GET") {
      const response = errorResponse(405, "仅支持 GET");
      response.headers.set("Allow", "GET");
      return response;
    }
    const url = new URL(request.url);
    if (url.pathname === "/") {
      return Response.json({ service: "拾卷 JM API 反代", routes: [...routes] }, { headers: responseHeaders });
    }
    if (!routes.has(url.pathname)) return errorResponse(404, "不支持的接口路径");

    const primary = await forward(request, url, upstreams[0]);
    if (primary.status < 500) return primary;
    return forward(request, url, upstreams[1]);
  },
};
