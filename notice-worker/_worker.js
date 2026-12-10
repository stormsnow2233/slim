const ADMIN_HTML = `<!doctype html>
<html lang="zh-CN">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width,initial-scale=1" />
  <title>拾卷公告管理</title>
  <style>
    :root { --bg:#f7f7f7; --card:#fff; --text:#1a1a1a; --muted:#666; --accent:#3482ff; --border:#e5e7eb; --danger:#dc2626; }
    @media (prefers-color-scheme: dark) {
      :root { --bg:#111315; --card:#1b1e22; --text:#f3f4f6; --muted:#9ca3af; --accent:#4b91ff; --border:#2b3036; --danger:#f87171; }
    }
    * { box-sizing: border-box; }
    body { margin:0; font-family: system-ui, -apple-system, sans-serif; background:var(--bg); color:var(--text); }
    .wrap { max-width: 720px; margin: 32px auto; padding: 0 16px; }
    h1 { font-size: 22px; margin: 0 0 16px; }
    .card { background:var(--card); border:1px solid var(--border); border-radius: 14px; padding: 16px; margin-bottom: 16px; }
    .row { display:flex; gap:10px; align-items:center; flex-wrap:wrap; }
    input, textarea {
      width:100%; background:transparent; color:var(--text);
      border:1px solid var(--border); border-radius:10px; padding:10px 12px; font-size:14px; font-family:inherit;
    }
    textarea { min-height: 110px; resize: vertical; }
    button {
      background:var(--accent); color:#fff; border:0; border-radius:10px; padding:10px 18px;
      font-size:14px; font-weight:600; cursor:pointer;
    }
    button.ghost { background:transparent; color:var(--muted); border:1px solid var(--border); padding:6px 10px; font-size:12px; }
    button.danger { background:transparent; color:var(--danger); border:1px solid var(--border); padding:6px 10px; font-size:12px; }
    .item { border-top:1px solid var(--border); padding:12px 0; }
    .item:first-child { border-top:0; padding-top:0; }
    .meta { font-size:12px; color:var(--muted); margin-bottom:6px; display:flex; justify-content:space-between; align-items:center; gap:8px; }
    .content { white-space: pre-wrap; line-height: 1.55; font-size:14px; }
    .status { font-size:13px; color:var(--muted); margin-top:8px; }
  </style>
</head>
<body>
  <div class="wrap">
    <h1>拾卷公告管理</h1>
    <div class="card">
      <div class="row" style="margin-bottom:10px;">
        <input id="key" type="password" placeholder="管理密钥（保存在本地浏览器）" style="flex:1;min-width:200px;" />
      </div>
      <textarea id="editor" placeholder="输入公告内容…"></textarea>
      <div class="row" style="margin-top:10px;justify-content:space-between;">
        <span id="status" class="status"></span>
        <button id="sendBtn" onclick="sendNotice()">发送</button>
      </div>
    </div>
    <div class="card">
      <div class="meta" style="margin-bottom:10px;">
        <strong style="font-size:15px;color:var(--text);">历史公告</strong>
        <button class="ghost" onclick="loadNotices()">刷新</button>
      </div>
      <div id="list">加载中…</div>
    </div>
  </div>
  <script>
    const keyEl = document.getElementById('key');
    const editorEl = document.getElementById('editor');
    const statusEl = document.getElementById('status');
    const listEl = document.getElementById('list');
    keyEl.value = localStorage.getItem('shijuan_notice_key') || '';
    keyEl.addEventListener('input', () => localStorage.setItem('shijuan_notice_key', keyEl.value.trim()));

    async function loadNotices() {
      try {
        const res = await fetch('/api/notices');
        const data = await res.json();
        const arr = data.notices || [];
        if (!arr.length) { listEl.innerHTML = '<div class="status">暂无公告</div>'; return; }
        listEl.innerHTML = arr.map(n => \`
          <div class="item">
            <div class="meta">
              <span>\${new Date(n.createdAt).toLocaleString('zh-CN')} (\${n.id})</span>
              <span>
                <button class="ghost" onclick="fillEditor(\${JSON.stringify(n.content)})">复用</button>
                <button class="danger" onclick="delNotice('\${n.id}')">删除</button>
              </span>
            </div>
            <div class="content">\${escapeHtml(n.content)}</div>
          </div>
        \`).join('');
      } catch (e) {
        listEl.innerHTML = '<div class="status">加载失败: ' + e.message + '</div>';
      }
    }

    function fillEditor(text) { editorEl.value = text; editorEl.focus(); }
    function escapeHtml(s) {
      return String(s).replace(/[&<>"']/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
    }

    async function sendNotice() {
      const content = editorEl.value.trim();
      const key = keyEl.value.trim();
      if (!content) { statusEl.textContent = '请输入公告内容'; return; }
      if (!key) { statusEl.textContent = '请先填写管理密钥'; return; }
      statusEl.textContent = '发送中…';
      try {
        const res = await fetch('/api/notices?apikey=' + encodeURIComponent(key), {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ content })
        });
        const data = await res.json();
        if (!res.ok || !data.ok) { statusEl.textContent = '发送失败: ' + (data.error || res.status); return; }
        editorEl.value = '';
        statusEl.textContent = '已发送';
        loadNotices();
      } catch (e) {
        statusEl.textContent = '发送异常: ' + e.message;
      }
    }

    async function delNotice(id) {
      const key = keyEl.value.trim();
      if (!key) { statusEl.textContent = '请先填写管理密钥'; return; }
      const res = await fetch('/api/notices/' + encodeURIComponent(id) + '?apikey=' + encodeURIComponent(key), {
        method: 'DELETE'
      });
      if (res.ok) loadNotices();
      else statusEl.textContent = '删除失败 (' + res.status + ')';
    }

    loadNotices();
  </script>
</body>
</html>`;

const CORS_HEADERS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, POST, DELETE, OPTIONS",
  "Access-Control-Allow-Headers": "Content-Type, Authorization, X-Admin-Key",
  "Cache-Control": "no-store",
};

function jsonResp(obj, status = 200) {
  return new Response(JSON.stringify(obj), {
    status,
    headers: { "Content-Type": "application/json; charset=utf-8", ...CORS_HEADERS },
  });
}

function isAuthed(request, env, url) {
  const expected = (env.ADMIN_TOKEN || "").trim();
  if (!expected) return false;
  const auth = request.headers.get("Authorization") || "";
  const xKey = request.headers.get("X-Admin-Key") || "";
  const queryKey = url ? (url.searchParams.get("apikey") || "").trim() : "";
  const token = auth.startsWith("Bearer ") ? auth.slice(7).trim() : (xKey.trim() || queryKey);
  return token === expected;
}

async function readNotices(env) {
  const raw = await env.NOTICES_KV.get("notices");
  if (!raw) return [];
  try {
    const parsed = JSON.parse(raw);
    return Array.isArray(parsed) ? parsed : [];
  } catch {
    return [];
  }
}

export default {
  async fetch(request, env) {
    if (request.method === "OPTIONS") {
      return new Response(null, { status: 204, headers: CORS_HEADERS });
    }
    const url = new URL(request.url);
    const path = url.pathname;

    if (path === "/api/notices" && request.method === "GET") {
      const notices = await readNotices(env);
      return jsonResp({ ok: true, latest: notices[0] || null, notices });
    }

    if (path === "/api/notices" && request.method === "POST") {
      if (!isAuthed(request, env, url)) return jsonResp({ ok: false, error: "Unauthorized" }, 401);
      const body = await request.json().catch(() => ({}));
      const content = String(body.content || "").trim();
      if (!content) return jsonResp({ ok: false, error: "Empty content" }, 400);
      const notices = await readNotices(env);
      const now = Date.now();
      const id = String(body.id || now);
      const idx = notices.findIndex((n) => n.id === id);
      const item = { id, content, createdAt: idx >= 0 ? notices[idx].createdAt : now, updatedAt: now };
      if (idx >= 0) notices[idx] = item;
      else notices.unshift(item);
      const trimmed = notices.slice(0, 50);
      await env.NOTICES_KV.put("notices", JSON.stringify(trimmed));
      return jsonResp({ ok: true, notice: item, notices: trimmed });
    }

    if (path.startsWith("/api/notices/") && request.method === "DELETE") {
      if (!isAuthed(request, env, url)) return jsonResp({ ok: false, error: "Unauthorized" }, 401);
      const id = decodeURIComponent(path.slice("/api/notices/".length));
      const notices = (await readNotices(env)).filter((n) => n.id !== id);
      await env.NOTICES_KV.put("notices", JSON.stringify(notices));
      return jsonResp({ ok: true, notices });
    }

    return new Response(ADMIN_HTML, {
      headers: { "Content-Type": "text/html; charset=utf-8", "Cache-Control": "no-store" },
    });
  },
};
